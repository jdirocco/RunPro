package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme

/** Pre-run settings, saved immediately by the host. Numeric editors commit only on Save. */
@Composable
internal fun SettingsScreen(
    settings: RunSettings,
    update: (RunSettings) -> Unit,
    close: () -> Unit,
    openDiagnostics: () -> Unit = {}
) {
    var editing by remember { mutableStateOf<ProfileField?>(null) }
    var showingZonesAlerts by remember { mutableStateOf(false) }
    var editingCalibration by remember { mutableStateOf(false) }
    val field = editing
    BackHandler {
        when {
            field != null -> editing = null
            showingZonesAlerts -> showingZonesAlerts = false
            editingCalibration -> editingCalibration = false
            else -> close()
        }
    }
    RunProTheme(theme = settings.theme) {
        RunProScaffold {
            if (field != null) {
                ProfileEditor(settings, field, update) { editing = null }
            } else if (showingZonesAlerts) {
                ZonesAndAlertsScreen(settings, update) { showingZonesAlerts = false }
            } else if (editingCalibration) {
                // The watch's own (step-based) distance, applied only to indoor runs (#219).
                CalibrationFactorEditor(
                    title = { stringResource(R.string.settings_indoor_calibration, it) },
                    factor = settings.calibration.factorOf(SourceId.HEALTH_SERVICES),
                    save = {
                        update(
                            settings.copy(
                                calibration = settings.calibration.with(
                                    SourceId.HEALTH_SERVICES,
                                    it
                                )
                            )
                        )
                    },
                    close = { editingCalibration = false }
                )
            } else {
                ListScreen(
                    title = stringResource(R.string.settings_title),
                    choices = settingsChoices(settings, update, { editing = it }, {
                        showingZonesAlerts = true
                    }, { editingCalibration = true }, openDiagnostics),
                    close = close,
                    notes = listOf(
                        stringResource(R.string.settings_next_run),
                        stringResource(R.string.settings_run_mode_note),
                        stringResource(R.string.settings_indoor_calibration_note),
                        stringResource(R.string.settings_keep_screen_on_note),
                        stringResource(R.string.settings_auto_pause_note),
                        stringResource(R.string.settings_trace_note)
                    )
                )
            }
        }
    }
}

@Composable
private fun settingsChoices(
    settings: RunSettings,
    update: (RunSettings) -> Unit,
    edit: (ProfileField) -> Unit,
    zones: () -> Unit,
    calibration: () -> Unit,
    diagnostics: () -> Unit
): List<MenuChoice> = buildList {
    val dark = settings.theme == DisplayTheme.DARK
    val themeName =
        stringResource(if (dark) R.string.settings_theme_dark else R.string.settings_theme_light)
    add(
        MenuChoice(stringResource(R.string.settings_theme, themeName)) {
            update(settings.copy(theme = if (dark) DisplayTheme.LIGHT else DisplayTheme.DARK))
        }
    )
    add(
        MenuChoice(
            stringResource(R.string.settings_keep_screen_on, onOff(settings.keepScreenOn))
        ) {
            update(settings.copy(keepScreenOn = !settings.keepScreenOn))
        }
    )
    add(runModeChoice(settings, update))
    add(indoorCalibrationChoice(settings, calibration))
    add(unitsChoice(settings, update))
    ProfileField.entries.forEach { field ->
        add(MenuChoice(stringResource(field.label, profileValue(settings, field))) { edit(field) })
    }
    add(MenuChoice(stringResource(R.string.zones_alerts_title), click = zones))
    add(
        MenuChoice(stringResource(R.string.settings_auto_pause, onOff(settings.autoPause))) {
            update(settings.copy(autoPause = !settings.autoPause))
        }
    )
    add(countdownChoice(settings, update))
    add(
        MenuChoice(stringResource(R.string.settings_debug_trace, onOff(settings.debugTrace))) {
            update(settings.copy(debugTrace = !settings.debugTrace))
        }
    )
    add(MenuChoice(stringResource(R.string.diagnostics_title), click = diagnostics))
}

@Composable
private fun unitsChoice(settings: RunSettings, update: (RunSettings) -> Unit): MenuChoice {
    val metric = settings.units == DisplayUnits.METRIC
    val unitName =
        stringResource(if (metric) R.string.settings_metric else R.string.settings_imperial)
    return MenuChoice(stringResource(R.string.settings_units, unitName)) {
        update(
            settings.copy(units = if (metric) DisplayUnits.IMPERIAL else DisplayUnits.METRIC)
        )
    }
}

@Composable
private fun countdownChoice(settings: RunSettings, update: (RunSettings) -> Unit): MenuChoice {
    val countdown = if (settings.countdownSeconds == 0) {
        stringResource(R.string.workout_off)
    } else {
        stringResource(R.string.settings_seconds, settings.countdownSeconds)
    }
    return MenuChoice(stringResource(R.string.settings_countdown, countdown)) {
        val next = COUNTDOWNS[(COUNTDOWNS.indexOf(settings.countdownSeconds) + 1) % COUNTDOWNS.size]
        update(settings.copy(countdownSeconds = next))
    }
}

/** The default mode of the next run (#218); the warm-up toggle saves its last choice here too. */
@Composable
private fun runModeChoice(settings: RunSettings, update: (RunSettings) -> Unit): MenuChoice {
    val indoor = settings.runMode == RunMode.INDOOR
    val modeName = stringResource(
        if (indoor) R.string.settings_run_mode_indoor else R.string.settings_run_mode_outdoor
    )
    return MenuChoice(stringResource(R.string.settings_run_mode, modeName)) {
        update(settings.copy(runMode = if (indoor) RunMode.OUTDOOR else RunMode.INDOOR))
    }
}

/** The watch's own distance factor for indoor runs (#219, ADR 0039). */
@Composable
private fun indoorCalibrationChoice(settings: RunSettings, edit: () -> Unit): MenuChoice {
    val factor = settings.calibration.factorOf(SourceId.HEALTH_SERVICES)
    return MenuChoice(
        stringResource(R.string.settings_indoor_calibration, calibrationFactorLabel(factor)),
        click = edit
    )
}

@Composable
private fun onOff(enabled: Boolean) =
    stringResource(if (enabled) R.string.settings_on else R.string.workout_off)

@Composable
private fun profileValue(settings: RunSettings, field: ProfileField): String {
    val profile = settings.profile
    return when (field) {
        ProfileField.MAX_HR -> profile.maxHeartRate?.toString()

        ProfileField.LTHR -> profile.lactateThresholdHeartRate?.toString()

        ProfileField.RESTING_HR -> profile.restingHeartRate?.toString()

        ProfileField.THRESHOLD_PACE -> profile.thresholdPace?.let {
            paceWithUnit(it, settings.units)
        }

        ProfileField.WEIGHT -> profile.weightKg?.let { weightLabel(it, settings.units) }
    } ?: stringResource(R.string.settings_not_set)
}

private val COUNTDOWNS = listOf(0, 3, 5, 10)
