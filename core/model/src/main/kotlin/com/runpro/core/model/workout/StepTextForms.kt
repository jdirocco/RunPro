package com.runpro.core.model.workout

import com.runpro.core.model.DistanceUnit
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.math.roundToLong

/** Text forms of end conditions, targets and cadence for [WorkoutTextWriter] (`docs/WORKOUT_SYNTAX.md`). */
internal object StepTextForms {
    private const val SECONDS_PER_HOUR = 3600
    private const val SECONDS_PER_MINUTE = 60
    private const val METERS_PER_KM = 1000L
    private const val KM_DECIMALS = 3
    private const val TOLERANCE = 1e-6
    private val METERS_PER_MILE = DistanceUnit.MILE.meters
    private val MILE_DECIMAL = BigDecimal(METERS_PER_MILE.toString())

    fun end(end: StepEnd): String = when (end) {
        is StepEnd.Time -> duration(end.seconds)
        is StepEnd.Distance -> distance(end.meters)
        StepEnd.Lap -> "lap"
    }

    fun target(target: StepTarget): String = when (target) {
        is StepTarget.HeartRateZone -> range("Z${target.low}", "Z${target.high}") + " HR"

        is StepTarget.HeartRatePercentMax -> percents(target.low, target.high) + " HR"

        is StepTarget.HeartRatePercentLthr -> percents(target.low, target.high) + " LTHR"

        is StepTarget.HeartRateBpm -> bpm(target)

        is StepTarget.PaceZone -> range("Z${target.low}", "Z${target.high}") + " Pace"

        is StepTarget.PacePercentThreshold -> percents(target.low, target.high) + " Pace"

        is StepTarget.PaceAbsolute ->
            range(pace(target.fastestSecondsPerKm), pace(target.slowestSecondsPerKm)) + " Pace"
    }

    fun cadence(cadence: CadenceTarget): String =
        range(cadence.minSpm.toString(), cadence.maxSpm.toString()) + "spm"

    private fun duration(total: Int): String {
        val hours = total / SECONDS_PER_HOUR
        val minutes = total % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
        val seconds = total % SECONDS_PER_MINUTE
        return listOf(hours to "h", minutes to "m", seconds to "s")
            .filter { it.first > 0 }
            .joinToString("") { "${it.first}${it.second}" }
    }

    private fun distance(meters: Double): String {
        val miles = meters / METERS_PER_MILE
        val wholeMiles = miles.roundToLong()
        val wholeMeters = meters.roundToLong()
        val whole = wholeMeters.toDouble() == meters
        // Exactly what the parser computes for `<n>mi`, so the distance survives a round trip.
        val exactMiles = wholeMiles > 0 && abs(miles - wholeMiles) < TOLERANCE &&
            (BigDecimal(wholeMiles) * MILE_DECIMAL).toDouble() == meters
        return when {
            exactMiles -> "${wholeMiles}mi"
            whole && wholeMeters % METERS_PER_KM == 0L -> "${wholeMeters / METERS_PER_KM}km"
            whole -> "${wholeMeters}mtr"
            else -> plain(BigDecimal(meters.toString()).movePointLeft(KM_DECIMALS)) + "km"
        }
    }

    private fun bpm(target: StepTarget.HeartRateBpm): String {
        val min = target.min
        val max = target.max
        return when {
            min == null -> "<${max}bpm"
            max == null -> ">${min}bpm"
            else -> range(min.toString(), max.toString()) + "bpm"
        }
    }

    private fun percents(low: Double, high: Double): String =
        range(plain(BigDecimal(low.toString())), plain(BigDecimal(high.toString()))) + "%"

    private fun range(low: String, high: String): String = if (low == high) low else "$low-$high"

    private fun plain(value: BigDecimal): String = value.stripTrailingZeros().toPlainString()

    /** `m:ss/km`, or `m:ss/mi` when that is exact; otherwise the nearest whole second per km. */
    private fun pace(secondsPerKm: Double): String {
        val perMile = secondsPerKm * METERS_PER_MILE / METERS_PER_KM
        val wholePerKm = secondsPerKm.roundToLong()
        val wholePerMile = perMile.roundToLong()
        return when {
            abs(secondsPerKm - wholePerKm) < TOLERANCE -> clock(wholePerKm) + "/km"
            abs(perMile - wholePerMile) < TOLERANCE -> clock(wholePerMile) + "/mi"
            else -> clock(wholePerKm) + "/km"
        }
    }

    private fun clock(seconds: Long): String {
        val rest = (seconds % SECONDS_PER_MINUTE).toString().padStart(2, '0')
        return "${seconds / SECONDS_PER_MINUTE}:$rest"
    }
}
