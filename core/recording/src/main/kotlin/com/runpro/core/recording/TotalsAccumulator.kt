package com.runpro.core.recording

import com.runpro.core.model.Cadence
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Metric
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/** Time-weighted mean, integral and extrema of known active readings. */
internal class WeightedStats {
    private var weightedSum = 0.0
    private var weight = 0L

    var min: Double? = null
        private set

    private var minPositive: Double? = null
    private var rangeMax: Double? = null

    /** Existing FIT/summary maximum counts samples in the interval, preserving legacy exports. */
    var max: Double? = null
        private set

    val integral: Double get() = weightedSum / NANOS_PER_SECOND

    val mean: Double? get() = if (weight > 0) weightedSum / weight else null

    fun add(value: Double, nanos: Long) {
        // A held reading also belongs to an interval with no new sample before its end.
        observeRange(value)
        weightedSum += value * nanos
        weight += nanos
    }

    fun summary(pending: Pair<Double, Long>?): SensorStatistics {
        val value = pending?.first
        val nanos = pending?.second ?: 0L
        val totalWeight = weight + nanos
        return SensorStatistics(
            if (value == null) min else minOf(min ?: value, value),
            if (totalWeight > 0) (weightedSum + (value ?: 0.0) * nanos) / totalWeight else null,
            if (value == null) rangeMax else maxOf(rangeMax ?: value, value),
            if (value != null && value > 0) minOf(minPositive ?: value, value) else minPositive
        )
    }

    fun observe(value: Double) {
        observeRange(value)
        max = maxOf(max ?: value, value)
    }

    private fun observeRange(value: Double) {
        if (value > 0) minPositive = minOf(minPositive ?: value, value)
        min = minOf(min ?: value, value)
        rangeMax = maxOf(rangeMax ?: value, value)
    }
}

/** The running sums behind one [Totals] (the run or one lap). Time spans come from the [RunTimeline]. */
internal class TotalsAccumulator {
    var meters = 0.0
    var movingNanos = 0L
    var ascent = 0.0
    var descent = 0.0
    val sensors = listOf(
        Metric.HEART_RATE,
        Metric.CADENCE,
        Metric.SPEED,
        Metric.POWER,
        Metric.ELEVATION
    )
        .associateWith { WeightedStats() }
    val heartRate get() = sensors.getValue(Metric.HEART_RATE)
    val cadence get() = sensors.getValue(Metric.CADENCE)

    fun totals(
        elapsed: Duration,
        timer: Duration,
        pending: Map<Metric, Pair<Double, Long>> = emptyMap()
    ): Totals = Totals(
        elapsed = elapsed,
        timer = timer,
        moving = movingNanos.nanoseconds,
        distance = Distance(meters),
        minHeartRate = heartRate.min?.let { HeartRate(it.roundToInt()) },
        averageHeartRate = heartRate.mean?.let { HeartRate(it.roundToInt()) },
        maxHeartRate = heartRate.max?.let { HeartRate(it.roundToInt()) },
        averageCadence = cadence.mean?.let(::Cadence),
        maxCadence = cadence.max?.let(::Cadence),
        ascent = Distance(ascent),
        descent = Distance(descent),
        statistics = sensors.mapValues { (metric, stats) ->
            stats.summary(pending[metric])
        },
        steps = (cadence.min ?: pending[Metric.CADENCE]?.first)?.let {
            val tail = pending[Metric.CADENCE]
            (cadence.integral + (tail?.first ?: 0.0) * (tail?.second ?: 0L) / NANOS_PER_SECOND) /
                SECONDS_PER_MINUTE
        }
    )
}

private const val NANOS_PER_SECOND = 1_000_000_000.0
private const val SECONDS_PER_MINUTE = 60.0
