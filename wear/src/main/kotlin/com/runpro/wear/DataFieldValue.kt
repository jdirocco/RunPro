package com.runpro.wear

import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Distance
import com.runpro.core.model.Pace
import com.runpro.core.model.Speed
import com.runpro.core.recording.FieldKind
import com.runpro.core.recording.RunState
import com.runpro.core.recording.read
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/** Presentation only: use admitted engine values, including source silence and lap resets. */
internal fun fieldValue(
    field: DataField,
    state: RunState,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault()
): String {
    val settings = state.workoutSettings.runSettings
    return when (field.kind) {
        FieldKind.HR_ZONE -> hrZone(state)?.toString() ?: NO_VALUE
        FieldKind.PACE_ZONE -> paceZone(state)?.toString() ?: NO_VALUE
        FieldKind.CLOCK -> CLOCK_FORMAT.format(now.atZone(zone))
        FieldKind.BATTERY -> state.resources.batteryPercent?.let { "$it%" } ?: NO_VALUE
        else -> field.read(state)?.let { numericValue(field.kind, it, settings.units) } ?: NO_VALUE
    }
}

private fun numericValue(kind: FieldKind, value: Double, units: DisplayUnits): String =
    when (kind) {
        FieldKind.TIME, FieldKind.ELAPSED_TIME, FieldKind.MOVING_TIME -> clock(value.seconds)

        FieldKind.DISTANCE -> displayDistance(Distance(value), units.distance)

        FieldKind.PACE -> pace(Pace(value), units.distance)

        FieldKind.SPEED -> displaySpeed(Speed(value), units)

        FieldKind.ELEVATION, FieldKind.ASCENT, FieldKind.DESCENT ->
            (
                if (units ==
                    DisplayUnits.IMPERIAL
                ) {
                    value / METERS_PER_FOOT
                } else {
                    value
                }
                ).roundToInt().toString()

        else -> value.roundToInt().toString()
    }

private fun displaySpeed(speed: Speed, units: DisplayUnits): String = "%.1f".format(
    Locale.getDefault(),
    if (units == DisplayUnits.IMPERIAL) speed.milesPerHour else speed.kilometersPerHour
)

private const val METERS_PER_FOOT = 0.3048

/** Five HR zones from configured Max HR or LTHR; unknown profile or 0 bpm stays unknown. */
private fun hrZone(state: RunState): Int? {
    val heartRate = state.current.heartRate ?: return null
    return state.workoutSettings.runSettings.hrZones()?.zoneFor(heartRate)
}

/** Five pace zones from configured threshold pace; stopped or invalid pace stays unknown. */
private fun paceZone(state: RunState): Int? = state.current.pace
    ?.takeIf { it.secondsPerKilometer <= MAX_DISPLAY_PACE_SECONDS_PER_KM }
    ?.let { state.workoutSettings.runSettings.paceZones()?.zoneFor(it) }

/** Active 1..5 zone for a field when zones are configured and a live value exists, else null. */
internal fun fieldZone(field: DataField, state: RunState): Int? = when (field) {
    DataField.HEART_RATE, DataField.HR_ZONE -> hrZone(state)?.takeIf { it in 1..MAX_ZONE }
    DataField.CURRENT_PACE, DataField.PACE_ZONE -> paceZone(state)?.takeIf { it in 1..MAX_ZONE }
    else -> null
}

private const val MAX_ZONE = 5
private const val MAX_DISPLAY_PACE_SECONDS_PER_KM = 1800.0
private val CLOCK_FORMAT = DateTimeFormatter.ofPattern("HH:mm")
