package com.runpro.core.recording

import com.runpro.core.model.CadenceSample
import com.runpro.core.model.ElevationSample
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.Metric
import com.runpro.core.model.PowerSample
import com.runpro.core.model.Sample
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.Timestamp

/** Shared held-value accounting and bounded smoothing for run/lap/split accumulators. */
internal class SensorMetrics(
    config: EngineConfig,
    private val timeline: RunTimeline,
    private val accumulators: () -> List<TotalsAccumulator>
) {
    private val holds = listOf(
        Metric.HEART_RATE,
        Metric.CADENCE,
        Metric.SPEED,
        Metric.POWER,
        Metric.ELEVATION
    ).associateWith { HeldValue(config.maxSampleHold.inWholeNanoseconds) }
    private val rolling = listOf(Metric.SPEED, Metric.POWER)
        .associateWith { RollingMetric(config.maxSampleHold.inWholeNanoseconds) }

    fun onSample(sample: Sample) {
        val value = sample.value() ?: return
        val hold = holds.getValue(sample.metric)
        val time = sample.time.elapsedRealtimeNanos
        val timer = timeline.timerAt(time)
        advance(sample.metric, hold, timer)
        val positiveOnly = sample.metric == Metric.HEART_RATE || sample.metric == Metric.CADENCE
        val active = timeline.isActiveAt(time) && (!positiveOnly || value > 0)
        if (active) {
            hold.hold(value, timer)
            accumulators().forEach { it.sensors.getValue(sample.metric).observe(value) }
        } else {
            hold.clear()
        }
        rolling[sample.metric]?.sample(timer, value.takeIf { active })
    }

    fun sourceSwitched(metric: Metric, time: Timestamp) {
        holds[metric]?.let {
            advance(metric, it, timeline.timerAt(time.elapsedRealtimeNanos))
            it.clear()
        }
        rolling[metric]?.clear()
    }

    fun pause() = rolling.values.forEach(RollingMetric::clear)

    fun advanceTo(time: Timestamp) {
        val timer = timeline.timerAt(time.elapsedRealtimeNanos)
        holds.forEach { (metric, hold) -> advance(metric, hold, timer) }
    }

    fun pending(now: Timestamp): Map<Metric, Pair<Double, Long>> {
        val timer = timeline.timerAt(now.elapsedRealtimeNanos)
        return holds.mapNotNull { (metric, hold) ->
            hold.pendingAt(timer)?.let { metric to it }
        }.toMap()
    }

    fun smoothing(now: Timestamp, current: CurrentValues): SmoothedValues {
        val timer = timeline.timerAt(now.elapsedRealtimeNanos)
        return SmoothedValues(
            if (current.speed != null) rolling.getValue(Metric.SPEED).means(timer) else emptyMap(),
            if (current.power != null) rolling.getValue(Metric.POWER).means(timer) else emptyMap()
        )
    }

    private fun advance(metric: Metric, hold: HeldValue, timer: Long) {
        hold.advanceTo(timer) { value, nanos ->
            accumulators().forEach { it.sensors.getValue(metric).add(value, nanos) }
        }
    }
}

private fun Sample.value(): Double? = when (this) {
    is HeartRateSample -> heartRate.bpm.toDouble()
    is CadenceSample -> cadence.stepsPerMinute
    is PowerSample -> power.watts.toDouble()
    is SpeedSample -> speed.metersPerSecond
    is ElevationSample -> elevation.meters
    else -> null
}
