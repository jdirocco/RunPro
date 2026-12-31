package com.runpro.core.recording

import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.SwitchReason
import com.runpro.core.model.Timestamp
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The decisions of one arbitration: switches to record, metrics whose only source fell silent, and per switched
 * metric the backup samples of the stale window that the new source brings with it (#145).
 */
internal data class Arbitration(
    val switches: List<RunEvent.SourceSwitched>,
    val silenced: List<Metric>,
    val silencedSources: Set<SourceId> = emptySet(),
    val backfill: Map<Metric, List<Sample>> = emptyMap()
)

/**
 * Per-metric arbitration. Only measurement timestamps establish liveness, never connection reports.
 *
 * When the active source goes stale and no other source can take over, the source keeps the metric but is
 * marked silent: its value is not shown and no switch is recorded. A platform source that batches its
 * data (Health Services with the screen off, #108) then delivers the gap late and every sample still counts.
 * Health Services also stays in [activeSources] for [BATCH_WINDOW] after its last reading, so batches do not
 * make it drop and return (#302, ADR 0046); any other silent source leaves [activeSources] at once.
 *
 * When a backup takes over a stale source, the switch is dated at the backup's first held sample after the
 * metric's last admitted one, and those held samples count (#145, ADR 0024): the stale window is not lost.
 */
internal class SampleGate(internal var policy: SourcePolicy) {
    private val sources = mutableMapOf<Metric, SourceId?>()
    private val readings = mutableMapOf<Pair<Metric, SourceId>, Sample>()
    private val lastTimes = mutableMapOf<Pair<Metric, SourceId>, Timestamp>()
    private val admittedTimes = mutableMapOf<Metric, Timestamp>()
    private val switchedAt = mutableMapOf<Metric, Timestamp>()
    private val silent = mutableSetOf<Metric>()

    /** The [silent] metrics whose source is probably only between two batches. */
    private val batching = mutableSetOf<Metric>()
    private val held = mutableMapOf<Metric, ArrayDeque<Sample>>()

    /** The sources to report: the live ones and those between two batches. */
    val activeSources: Map<Metric, SourceId>
        get() = sources.held().filterKeys { it !in silent || it in batching }

    /** The active sources that are not silent. */
    val liveSources: Map<Metric, SourceId> get() = sources.held().filterKeys { it !in silent }

    /** True when [metric] has an active source that is not silent. */
    fun isLive(metric: Metric): Boolean = sources[metric] != null && metric !in silent

    fun observe(sample: Sample): Boolean {
        val key = sample.metric to sample.source
        val previous = lastTimes[key]
        val oldForSource = previous != null && sample.time <= previous
        val oldForMetric = admittedTimes[sample.metric]?.let { sample.time < it } == true
        val beforeSwitch = switchedAt[sample.metric]?.let { sample.time < it } == true
        if (oldForSource || oldForMetric || beforeSwitch) return false
        lastTimes[key] = sample.time
        if (sample is HeartRateSample && sample.heartRate.bpm == 0) {
            readings.remove(key)
        } else {
            readings[key] = sample
        }
        return true
    }

    /**
     * Keeps an observed sample that was not admitted, so a later STALE takeover by its source can count it.
     * Cumulative and differential metrics are bridged by their trackers instead (ADR 0028).
     */
    fun hold(sample: Sample) {
        if (sample.metric !in BACKFILL_METRICS || sources[sample.metric] == sample.source) return
        val queue = held.getOrPut(sample.metric) { ArrayDeque() }
        val window = policy.forMetric(sample.metric).staleAfter * 2
        queue.addLast(sample)
        while (queue.size > MAX_HELD || sample.time.elapsedSince(queue.first().time) > window) {
            queue.removeFirst()
        }
    }

    fun sensor(event: SensorEvent) {
        val affected = when (event) {
            is SensorEvent.Disconnected -> Metric.entries.toSet()

            is SensorEvent.GpsLost -> setOf(
                Metric.LOCATION,
                Metric.DISTANCE,
                Metric.SPEED,
                Metric.ELEVATION
            )

            else -> emptySet()
        }
        readings.entries.removeAll { (key, reading) ->
            key.second == event.source && key.first in affected && reading.time <= event.time
        }
        // A delayed measurement from before a loss cannot resurrect the source.
        affected.forEach { metric ->
            val key = metric to event.source
            lastTimes[key] = maxOf(lastTimes[key] ?: event.time, event.time)
        }
    }

    fun switches(time: Timestamp, metrics: Iterable<Metric> = Metric.entries): Arbitration {
        val switches = mutableListOf<RunEvent.SourceSwitched>()
        val silenced = mutableListOf<Metric>()
        val silencedSources = mutableSetOf<SourceId>()
        val backfill = mutableMapOf<Metric, List<Sample>>()
        for (metric in metrics) {
            val rule = policy.forMetric(metric)
            val from = sources[metric]
            val candidates = readings.freshCandidates(metric, time, rule.staleAfter)
            // Keep the current source on a priority tie, avoiding oscillation between equal devices.
            val to = selectSource(candidates, from, rule)
            when {
                // Nothing can take over: the silent source keeps the metric, so its late data counts.
                to == null && from != null -> {
                    if (silent.add(metric)) {
                        silenced += metric
                        silencedSources += from
                    }
                    if (readings.betweenBatches(metric, from, time, BATCH_WINDOW)) {
                        batching += metric
                    } else {
                        batching -= metric
                    }
                }

                from == null && to == null -> {
                    adoptFirstBatch(metric, time, rule.staleAfter)?.let { switches += it }
                }

                from == to -> {
                    silent.remove(metric)
                    batching.remove(metric)
                }

                else -> {
                    val stale = from != null && candidates.none { it.source == from }
                    val takeover = to?.takeIf { stale }
                    val window = takeover?.let { staleWindow(metric, it, time) }.orEmpty()
                    switches += switchTo(metric, from, to, stale, window, time, rule.staleAfter)
                    if (window.isNotEmpty()) backfill[metric] = window
                }
            }
        }
        return Arbitration(switches, silenced, silencedSources, backfill)
    }

    /**
     * Adopts Health Services as the initial source when its first delivery is a late batch (#304),
     * keeping the metric silent until a fresh sample arrives.
     */
    private fun adoptFirstBatch(
        metric: Metric,
        time: Timestamp,
        staleAfter: Duration
    ): RunEvent.SourceSwitched? {
        val batched = readings[metric to SourceId.HEALTH_SERVICES]?.takeIf { it.time <= time }
        if (batched == null) {
            silent.remove(metric)
            batching.remove(metric)
            return null
        }
        val event = switchTo(
            metric,
            from = null,
            to = SourceId.HEALTH_SERVICES,
            stale = false,
            window = emptyList(),
            time = batched.time,
            staleAfter = staleAfter
        )
        if (time.elapsedSince(batched.time) >= staleAfter) {
            silent += metric
            if (readings.betweenBatches(metric, SourceId.HEALTH_SERVICES, time, BATCH_WINDOW)) {
                batching += metric
            }
        }
        return event
    }

    /**
     * A takeover is dated when the old source fell silent, so a later backfill of another metric is not pushed
     * after it by event order: at the first [window] sample, or for a timeout just after the last admitted
     * sample and not before the metric's last switch. A loss reported earlier (GPS lost, disconnect) keeps
     * [time], the moment it was reported.
     */
    @Suppress("LongParameterList")
    private fun switchTo(
        metric: Metric,
        from: SourceId?,
        to: SourceId?,
        stale: Boolean,
        window: List<Sample>,
        time: Timestamp,
        staleAfter: Duration
    ): RunEvent.SourceSwitched {
        val admitted = admittedTimes[metric]
        val timedOut = stale && admitted != null && time.elapsedSince(admitted) >= staleAfter
        val at = when {
            window.isNotEmpty() -> window.first().time

            timedOut -> minOf(
                listOfNotNull(admitted!! + 1.milliseconds, switchedAt[metric]).max(),
                time
            )

            else -> time
        }
        val reason = if (stale) SwitchReason.STALE else SwitchReason.HIGHER_PRIORITY
        return RunEvent.SourceSwitched(at, metric, from, to, reason).also(::restore)
    }

    /** Held samples of [to] measured after the last admitted sample of [metric] and not after [time]. */
    private fun staleWindow(metric: Metric, to: SourceId, time: Timestamp): List<Sample> {
        val admitted = admittedTimes[metric]
        val boundary = switchedAt[metric]
        return held[metric].orEmpty().filter {
            it.source == to && it.time <= time &&
                (admitted == null || it.time > admitted) &&
                (boundary == null || it.time >= boundary)
        }.distinctBy { it.time }
    }

    fun admit(sample: Sample): Boolean {
        val last = admittedTimes[sample.metric]
        val boundary = switchedAt[sample.metric]
        val admitted = sources[sample.metric] == sample.source &&
            (last == null || sample.time >= last) &&
            (boundary == null || sample.time >= boundary)
        if (admitted) admittedTimes[sample.metric] = sample.time
        return admitted
    }

    fun restore(event: RunEvent.SourceSwitched) {
        if (event.reason == SwitchReason.STALE && event.from != null) {
            readings.remove(event.metric to event.from)
        }
        sources[event.metric] = event.to
        if (event.from != null || event.to != SourceId.HEALTH_SERVICES) {
            switchedAt[event.metric] = event.time
        }
        silent.remove(event.metric)
        batching.remove(event.metric)
        held.remove(event.metric)
    }

    private companion object {
        /** Metrics whose samples stand alone; distance and elevation are bridged by their trackers. */
        val BACKFILL_METRICS = Metric.entries.toSet() - setOf(Metric.DISTANCE, Metric.ELEVATION)

        /** Longer than the 15-20 s between Health Services deliveries with the screen off (#302). */
        val BATCH_WINDOW = 30.seconds

        /** At 1 Hz this is well over the longest window (2 × 15 s for location). */
        const val MAX_HELD = 64
    }

    /** How a journal sample is restored: as live, a sample that was observed but not admitted is a backup. */
    enum class Restored { ADMITTED, OBSERVED, REJECTED }

    /** Old journals without switch events retain their original first-source semantics. */
    fun restoreSample(sample: Sample): Restored {
        if (!sources.containsKey(sample.metric)) sources[sample.metric] = sample.source
        val observed = observe(sample)
        return when {
            admit(sample) -> Restored.ADMITTED
            observed -> Restored.OBSERVED
            else -> Restored.REJECTED
        }
    }
}

/** The metrics that have a source, silent or not. */
private fun Map<Metric, SourceId?>.held(): Map<Metric, SourceId> =
    mapNotNull { (metric, source) -> source?.let { metric to it } }.toMap()

private fun Map<Pair<Metric, SourceId>, Sample>.freshCandidates(
    metric: Metric,
    time: Timestamp,
    staleAfter: Duration
): List<Sample> = values.filter {
    it.metric == metric && it.time <= time && time.elapsedSince(it.time) < staleAfter
}

private fun selectSource(
    candidates: List<Sample>,
    from: SourceId?,
    rule: MetricSourcePolicy
): SourceId? = candidates.minWithOrNull(
    compareBy<Sample> { rule.rank(it.source) }
        .thenBy { it.source != from }
        .thenBy { it.source.value }
)?.source

/** A reported loss (GPS lost, no skin contact) removes the reading, so it ends the window at once. */
private fun Map<Pair<Metric, SourceId>, Sample>.betweenBatches(
    metric: Metric,
    source: SourceId,
    time: Timestamp,
    window: Duration
): Boolean = source == SourceId.HEALTH_SERVICES &&
    this[metric to source]?.let { time.elapsedSince(it.time) < window } == true
