package com.runpro.mobile.watch

import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.HeartRateZones
import com.runpro.core.model.HrZoneMethod
import com.runpro.core.model.Pace
import com.runpro.core.model.PaceZones
import java.util.Locale
import kotlin.math.roundToLong

private const val METERS_PER_KILOMETER = 1000.0
private const val POUNDS_PER_KG = 2.2046226218
private const val SECONDS_PER_MINUTE = 60
private const val MILLIS_PER_SECOND = 1000.0
private const val PACE_PARTS_COUNT = 2
private const val PACE_SECONDS_DIGITS = 2

internal data class HrZoneRow(
    val zone: Int,
    val percentRange: String,
    val lowBpm: Int,
    val highBpm: Int?
)

internal data class PaceZoneRow(
    val zone: Int,
    val percentRange: String,
    val fastest: Pace?,
    val slowest: Pace?
)

internal fun paceScale(units: DisplayUnits): Double = units.distance.meters / METERS_PER_KILOMETER

internal fun formatPace(pace: Pace, units: DisplayUnits): String {
    val perUnit = pace.per(units.distance)
    val totalSeconds = (perUnit.inWholeMilliseconds / MILLIS_PER_SECOND).roundToLong()
    val minutes = totalSeconds / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return "%d:%02d".format(Locale.US, minutes, seconds)
}

internal fun parsePace(raw: String, units: DisplayUnits): Pace? {
    val parts = raw.trim().split(":")
    val validParts = parts.takeIf {
        it.size == PACE_PARTS_COUNT && it[1].length == PACE_SECONDS_DIGITS
    }
    val minutes = validParts?.get(0)?.toIntOrNull()?.takeIf { it >= 0 }
    val seconds = validParts?.get(1)?.toIntOrNull()?.takeIf { it in 0 until SECONDS_PER_MINUTE }
    val totalDisplaySeconds = if (minutes != null && seconds != null) {
        minutes * SECONDS_PER_MINUTE + seconds
    } else {
        null
    }
    return totalDisplaySeconds?.takeIf { it > 0 }?.let { Pace(it / paceScale(units)) }
}

internal fun formatWeight(weightKg: Double, units: DisplayUnits): String {
    val display = if (units == DisplayUnits.IMPERIAL) weightKg * POUNDS_PER_KG else weightKg
    return "%.1f".format(Locale.US, display)
}

internal fun parseWeightKg(raw: String, units: DisplayUnits): Double? {
    val parsed = raw.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    return parsed?.let { if (units == DisplayUnits.IMPERIAL) it / POUNDS_PER_KG else it }
}

internal fun buildHrZoneRows(zones: HeartRateZones, method: HrZoneMethod): List<HrZoneRow> {
    val percents = if (method == HrZoneMethod.MAX_HR) MAX_HR_PERCENT_LABELS else LTHR_PERCENT_LABELS
    return (1..HeartRateZones.ZONE_COUNT).map { zone ->
        val range = zones.rangeFor(zone)
        HrZoneRow(
            zone = zone,
            percentRange = percents[zone - 1],
            lowBpm = range.first,
            highBpm = if (zone < HeartRateZones.ZONE_COUNT) range.last else null
        )
    }
}

internal fun buildPaceZoneRows(zones: PaceZones): List<PaceZoneRow> =
    (1..PaceZones.ZONE_COUNT).map { zone ->
        val range = zones.rangeFor(zone)
        PaceZoneRow(
            zone = zone,
            percentRange = PACE_PERCENT_LABELS[zone - 1],
            fastest = range.fastest,
            slowest = range.slowest
        )
    }

internal fun previewHrZones(validation: ProfileValidation, method: HrZoneMethod): HeartRateZones? =
    when (method) {
        HrZoneMethod.MAX_HR -> validation.previewMaxHr?.let(HeartRateZones::fromMaxHeartRate)
        HrZoneMethod.LTHR -> validation.previewLthr?.let(HeartRateZones::fromLactateThreshold)
    }

internal fun previewPaceZones(validation: ProfileValidation): PaceZones? =
    validation.previewThresholdPace?.let(PaceZones::fromThreshold)

private val MAX_HR_PERCENT_LABELS = listOf("50–59%", "60–69%", "70–79%", "80–89%", "90%+")
private val LTHR_PERCENT_LABELS = listOf("65–84%", "85–89%", "90–94%", "95–99%", "100%+")
private val PACE_PERCENT_LABELS = listOf(">129%", "114–129%", "106–114%", "99–106%", "<99%")
