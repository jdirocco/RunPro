package com.runpro.core.recording

import com.runpro.core.model.SourceId
import kotlin.math.abs

private const val NANOS_PER_SECOND = 1_000_000_000.0

/**
 * The last value of a metric (heart rate, cadence), held until the next sample for at most [maxHoldNanos] of
 * timer time. Averages weight each value by how long it was held, so sources with different sample rates
 * (strap 1 Hz, wrist every few seconds) give the same average.
 */
internal class HeldValue(private val maxHoldNanos: Long) {
    private var value: Double? = null

    /** Timer time up to which the value has been accounted for. */
    private var accountedUntil = 0L
    private var held = 0L

    /** Hands the held value and its duration up to [timer] to [add], then moves the accounting point. */
    fun advanceTo(timer: Long, add: (value: Double, nanos: Long) -> Unit) {
        val current = value ?: return
        val nanos = (timer - accountedUntil).coerceIn(0L, maxHoldNanos - held)
        if (nanos > 0) add(current, nanos)
        held += nanos
        accountedUntil = maxOf(accountedUntil, timer)
    }

    /** A read-only tail for a published snapshot; reading state never advances accounting. */
    fun pendingAt(timer: Long): Pair<Double, Long>? = value?.let { current ->
        val nanos = (timer - accountedUntil).coerceIn(0L, maxHoldNanos - held)
        (current to nanos).takeIf { nanos > 0 }
    }

    fun hold(value: Double, timer: Long) {
        this.value = value
        // A late sample (older than a lap mark already accounted for) must not count that time twice.
        accountedUntil = maxOf(accountedUntil, timer)
        held = 0L
    }

    fun clear() {
        value = null
    }
}

/** What one distance sample adds to the totals. */
internal data class DistanceStep(val meters: Double, val movingNanos: Long)

/**
 * Turns the cumulative distance of the active source into steps. Only intervals that are fully active count,
 * so distance covered during a pause is dropped (a footpod keeps counting while the runner walks). A decrease
 * means the source reset: the interval is dropped and a new segment starts from that sample.
 *
 * The other sources are [observe]d too. Each keeps an anchor: its last reading at or before the end of the
 * last counted step. When the metric switches to a source, its first step starts from that anchor and only
 * the part after the last counted step is kept, so a hand-over (a batched Health Services gap filled by fused
 * location and back, #134) costs no distance and counts none twice. A bridge faster than 12 m/s
 * means the counter jumped while the source was not in use (a footpod reconnecting with a new offset): it
 * starts a new segment instead.
 *
 * A step counts its source's calibration factor (#219): only the counted meters are scaled, never the readings,
 * so anchors and the plausibility of a bridge stay in the source's own units.
 */
internal class DistanceTracker(private val minMovingSpeed: Double) {
    private class Reading(val time: Long, val total: Double)

    private class Backup(var anchor: Reading?, var latest: Reading)

    private var active: SourceId? = null
    private var last: Reading? = null
    private var bridged = false
    private var countedUntil: Long? = null
    private val backups = mutableMapOf<SourceId, Backup>()

    /** A reading of [source] while it does not hold the metric. */
    fun observe(source: SourceId, time: Long, total: Double) {
        if (source == active) return
        val reading = Reading(time, total)
        val anchor = countedUntil.let { it == null || time <= it }
        val backup = backups[source]
        if (backup == null) {
            backups[source] = Backup(reading.takeIf { anchor }, reading)
        } else {
            if (anchor) backup.anchor = reading
            backup.latest = reading
        }
    }

    /** The metric now comes from [source]: continue from its anchor, keep the old source as a backup. */
    fun switchTo(source: SourceId?) {
        val previous = active
        val reading = last
        if (previous != null && reading != null) backups[previous] = Backup(reading, reading)
        active = source
        last = source?.let { backups.remove(it) }?.let { it.anchor ?: it.latest }
        bridged = last != null
    }

    fun update(
        time: Long,
        total: Double,
        timeline: RunTimeline,
        factor: Double = 1.0
    ): DistanceStep? {
        val previous = last
        val bridge = bridged
        last = Reading(time, total)
        bridged = false
        if (previous == null || !continues(previous, time, total, timeline, bridge)) return null
        val from = maxOf(previous.time, countedUntil ?: previous.time).coerceAtMost(time)
        val share = if (time >
            previous.time
        ) {
            (time - from).toDouble() / (time - previous.time)
        } else {
            1.0
        }
        val meters = (total - previous.total) * share * factor
        countedUntil = time
        backups.values.forEach { if (it.latest.time <= time) it.anchor = it.latest }
        val nanos = timeline.timerAt(time) - timeline.timerAt(from)
        val moving = nanos > 0 && meters / (nanos / NANOS_PER_SECOND) >= minMovingSpeed
        return DistanceStep(meters, if (moving) nanos else 0L)
    }

    /** False when the step starts a new segment: a reset, a pause in between, or an implausible bridge. */
    private fun continues(
        previous: Reading,
        time: Long,
        total: Double,
        timeline: RunTimeline,
        bridge: Boolean
    ): Boolean = total >= previous.total &&
        timeline.isActiveBetween(previous.time, time) &&
        (!bridge || plausible(previous, time, total))

    private fun plausible(from: Reading, time: Long, total: Double): Boolean {
        val seconds = (time - from.time) / NANOS_PER_SECOND
        return seconds > 0 && (total - from.total) / seconds <= MAX_BRIDGE_SPEED
    }

    private companion object {
        /** m/s, well above any running pace (a 100 m sprint world record averages about 10.4 m/s). */
        const val MAX_BRIDGE_SPEED = 12.0
    }
}

/**
 * Ascent and descent with hysteresis: a change counts once it reaches [threshold] from the last reference
 * elevation, which then moves to the new value. After a pause the reference restarts, so a climb during the
 * pause does not count.
 */
internal class ElevationTracker(private val threshold: Double) {
    private var lastTime: Long? = null
    private var reference: Double? = null

    fun reset() {
        lastTime = null
        reference = null
    }

    /** The counted change (positive ascent, negative descent), or 0 when nothing counts. */
    fun update(time: Long, elevation: Double, timeline: RunTimeline): Double {
        val previousTime = lastTime
        val base = reference
        lastTime = time
        val continuous = base != null &&
            previousTime != null &&
            timeline.isActiveBetween(previousTime, time)
        val change = if (continuous && base != null) elevation - base else 0.0
        val counted = abs(change) >= threshold
        reference = when {
            !timeline.isActiveAt(time) -> null
            !continuous || counted -> elevation
            else -> base
        }
        return if (counted) change else 0.0
    }
}
