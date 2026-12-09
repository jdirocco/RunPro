package com.runpro.core.recording

import com.runpro.core.model.DataField
import com.runpro.core.model.FieldKind
import com.runpro.core.model.FieldScope
import com.runpro.core.model.FieldStatistic
import com.runpro.core.model.Metric
import kotlin.time.DurationUnit

/** Time-weighted statistics of admitted active readings; null means there was no known reading. */
data class SensorStatistics(
    val min: Double? = null,
    val average: Double? = null,
    val max: Double? = null,
    val minPositive: Double? = null
)

data class SmoothedValues(
    val speed: Map<Int, Double> = emptyMap(),
    val power: Map<Int, Double> = emptyMap()
)

/** Numeric fields in SI (pace in s/km); the watch adapter formats and resolves zones, clock and battery. */
fun DataField.read(state: RunState): Double? = when {
    statistic == FieldStatistic.CURRENT -> currentReading(state)
    smoothingSeconds() != null -> smoothedReading(state, requireNotNull(smoothingSeconds()))
    else -> scopedTotals(state)?.let(::totalReading)
}

private fun DataField.smoothedReading(state: RunState, seconds: Int): Double? = when (kind) {
    FieldKind.PACE -> state.smoothing.speed[seconds]?.takeIf { it > 0 }?.let { METERS_PER_KM / it }
    FieldKind.POWER -> state.smoothing.power[seconds]
    else -> null
}

private fun DataField.scopedTotals(state: RunState): Totals? = when (scope) {
    FieldScope.RUN -> state.totals
    FieldScope.LAP -> state.laps.lastOrNull()?.totals
    FieldScope.PREVIOUS_LAP -> state.laps.getOrNull(state.laps.lastIndex - 1)?.totals
    FieldScope.SPLIT -> state.split
}

private fun DataField.currentReading(state: RunState): Double? = when (kind) {
    FieldKind.PACE -> state.current.pace?.secondsPerKilometer
    FieldKind.SPEED -> state.current.speed?.metersPerSecond
    FieldKind.HEART_RATE -> state.current.heartRate?.bpm?.toDouble()
    FieldKind.CADENCE -> state.current.cadence?.stepsPerMinute
    FieldKind.POWER -> state.current.power?.watts?.toDouble()
    FieldKind.ELEVATION -> state.current.elevation?.meters
    else -> null
}

private fun DataField.totalReading(totals: Totals): Double? = when (kind) {
    FieldKind.TIME -> totals.timer.toDouble(DurationUnit.SECONDS)
    FieldKind.ELAPSED_TIME -> totals.elapsed.toDouble(DurationUnit.SECONDS)
    FieldKind.MOVING_TIME -> totals.moving.toDouble(DurationUnit.SECONDS)
    FieldKind.DISTANCE -> totals.distance.meters
    FieldKind.ASCENT -> totals.ascent.meters
    FieldKind.DESCENT -> totals.descent.meters
    FieldKind.STEPS -> totals.steps
    FieldKind.PACE -> paceReading(totals)
    FieldKind.SPEED -> speedReading(totals)
    else -> statistic.select(totals.statistics[kind.metric()])
}

private fun DataField.paceReading(totals: Totals): Double? =
    if (statistic == FieldStatistic.AVERAGE) {
        totals.averagePace?.secondsPerKilometer
    } else {
        val stats = totals.statistics[Metric.SPEED]
        // Fastest pace is the greatest speed; zeros cannot produce a finite pace.
        (if (statistic == FieldStatistic.MIN) stats?.max else stats?.minPositive)
            ?.takeIf { it > 0 }?.let { METERS_PER_KM / it }
    }

private fun DataField.speedReading(totals: Totals): Double? =
    if (statistic == FieldStatistic.AVERAGE) {
        totals.averageSpeed?.metersPerSecond
    } else {
        statistic.select(totals.statistics[Metric.SPEED])
    }

private fun FieldStatistic.select(stats: SensorStatistics?): Double? = when (this) {
    FieldStatistic.MIN -> stats?.min
    FieldStatistic.AVERAGE -> stats?.average
    FieldStatistic.MAX -> stats?.max
    else -> null
}

private fun FieldKind.metric(): Metric? = when (this) {
    FieldKind.HEART_RATE -> Metric.HEART_RATE
    FieldKind.CADENCE -> Metric.CADENCE
    FieldKind.POWER -> Metric.POWER
    FieldKind.ELEVATION -> Metric.ELEVATION
    else -> null
}

private fun DataField.smoothingSeconds(): Int? = when (statistic) {
    FieldStatistic.SMOOTHED_3S -> SHORT_WINDOW
    FieldStatistic.SMOOTHED_5S -> MEDIUM_WINDOW
    FieldStatistic.SMOOTHED_10S -> LONG_WINDOW
    else -> null
}

internal const val SHORT_WINDOW = 3
internal const val MEDIUM_WINDOW = 5
internal const val LONG_WINDOW = 10
private const val METERS_PER_KM = 1000.0
