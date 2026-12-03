package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.runpro.core.model.HeartRateZones
import com.runpro.core.model.HrZoneMethod
import com.runpro.core.model.PaceZones
import com.runpro.core.model.RunSettings

/** Pre-run zone preview and alert configuration, saved immediately into [RunSettings]. */
@Composable
internal fun ZonesAndAlertsScreen(
    settings: RunSettings,
    update: (RunSettings) -> Unit,
    close: () -> Unit
) {
    var editing by remember { mutableStateOf<AlertField?>(null) }
    val field = editing
    BackHandler { if (field == null) close() else editing = null }
    if (field != null) {
        AlertLimitEditor(settings, field, update) { editing = null }
        return
    }
    ListScreen(
        title = stringResource(R.string.zones_alerts_title),
        choices = zoneChoices(settings, update) { editing = it },
        close = close,
        notes = hrZoneNotes(settings) + paceZoneNotes(settings)
    )
}

@Composable
private fun zoneChoices(
    settings: RunSettings,
    update: (RunSettings) -> Unit,
    edit: (AlertField) -> Unit
): List<MenuChoice> {
    val alerts = settings.alerts
    return listOf(
        MenuChoice(
            stringResource(
                R.string.zones_hr_method,
                stringResource(methodLabel(settings.hrZoneMethod))
            )
        ) {
            update(
                settings.copy(
                    hrZoneMethod = if (settings.hrZoneMethod ==
                        HrZoneMethod.MAX_HR
                    ) {
                        HrZoneMethod.LTHR
                    } else {
                        HrZoneMethod.MAX_HR
                    }
                )
            )
        }
    ) +
        AlertField.entries.map { field ->
            MenuChoice(stringResource(field.label, alertFieldValue(settings, field))) {
                edit(field)
            }
        } +
        listOf(
            MenuChoice(stringResource(R.string.alert_sensor_setting, onOff(alerts.sensorAlerts))) {
                update(settings.copy(alerts = alerts.copy(sensorAlerts = !alerts.sensorAlerts)))
            },
            MenuChoice(stringResource(R.string.alert_gps_setting, onOff(alerts.gpsAlerts))) {
                update(settings.copy(alerts = alerts.copy(gpsAlerts = !alerts.gpsAlerts)))
            },
            MenuChoice(
                stringResource(
                    R.string.alert_cooldown_setting,
                    stringResource(R.string.settings_seconds, alerts.cooldownSeconds)
                )
            ) {
                val next = COOLDOWNS[
                    (COOLDOWNS.indexOf(alerts.cooldownSeconds) + 1) %
                        COOLDOWNS.size
                ]
                update(settings.copy(alerts = alerts.copy(cooldownSeconds = next)))
            }
        )
}

@Composable
private fun hrZoneNotes(settings: RunSettings): List<String> {
    val zones =
        settings.hrZones()
            ?: return listOf(
                stringResource(
                    if (settings.hrZoneMethod ==
                        HrZoneMethod.MAX_HR
                    ) {
                        R.string.zones_hr_missing_max
                    } else {
                        R.string.zones_hr_missing_lthr
                    }
                )
            )
    val heading =
        stringResource(
            R.string.zones_hr_heading,
            stringResource(methodLabel(settings.hrZoneMethod))
        )
    return (1..HeartRateZones.ZONE_COUNT).map { zone ->
        val range = zones.rangeFor(zone)
        val band = if (zone <
            HeartRateZones.ZONE_COUNT
        ) {
            stringResource(R.string.zones_hr_band, zone, range.first, range.last)
        } else {
            stringResource(R.string.zones_hr_band_open, zone, range.first)
        }
        "$heading\n$band"
    }
}

@Composable
private fun paceZoneNotes(settings: RunSettings): List<String> {
    val zones = settings.paceZones() ?: return listOf(stringResource(R.string.zones_pace_missing))
    val heading = stringResource(R.string.zones_pace_heading)
    val unit = settings.units.distance
    return (1..PaceZones.ZONE_COUNT).map { zone ->
        val range = zones.rangeFor(zone)
        val band = when {
            range.slowest == null -> stringResource(
                R.string.zones_pace_band_slow,
                zone,
                pace(range.fastest, unit)
            )

            range.fastest == null -> stringResource(
                R.string.zones_pace_band_fast,
                zone,
                pace(range.slowest, unit)
            )

            else -> stringResource(
                R.string.zones_pace_band,
                zone,
                pace(range.fastest, unit),
                pace(range.slowest, unit)
            )
        }
        "$heading\n$band"
    }
}

@Composable
private fun onOff(value: Boolean) =
    stringResource(if (value) R.string.settings_on else R.string.workout_off)

private fun methodLabel(method: HrZoneMethod) = when (method) {
    HrZoneMethod.MAX_HR -> R.string.zones_method_max_hr
    HrZoneMethod.LTHR -> R.string.zones_method_lthr
}

private val COOLDOWNS = listOf(10, 15, 30, 60, 120)
