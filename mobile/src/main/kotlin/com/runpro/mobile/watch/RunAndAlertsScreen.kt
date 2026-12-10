package com.runpro.mobile.watch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.runpro.core.model.AlertSettings
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.HeartRateZones
import com.runpro.core.model.PaceZones
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.sync.WatchConfig
import com.runpro.mobile.R
import kotlin.math.roundToInt

private val AUTO_LAP_PRESETS = listOf(null, 500.0, 1000.0, 2000.0)
private val COUNTDOWN_PRESETS = listOf(0, 3, 5, 10)
private val COOLDOWN_PRESETS = listOf(10, 15, 30, 60, 120)

/** Display units, run mode, auto-lap, auto-pause, countdown, and HR/pace/sensor/GPS alerts (#224). */
@Composable
internal fun RunAndAlertsScreen(
    config: WatchConfig,
    syncVersion: Long?,
    awaitingWatch: Boolean,
    onUpdate: ((WatchConfig) -> WatchConfig) -> Unit,
    onBack: () -> Unit
) {
    val editable = !awaitingWatch
    val settings = config.runSettings
    WatchSubScreenScaffold(
        title = stringResource(R.string.watch_section_run_alerts),
        awaitingWatch = awaitingWatch,
        onBack = onBack
    ) {
        RunSettingsCard(
            config = config,
            syncVersion = syncVersion,
            editable = editable,
            onUpdate = onUpdate
        )
        AlertsCard(
            settings = settings,
            syncVersion = syncVersion,
            editable = editable,
            onUpdateAlerts = { alerts ->
                onUpdate { it.copy(runSettings = it.runSettings.copy(alerts = alerts)) }
            }
        )
    }
}

@Composable
private fun RunSettingsCard(
    config: WatchConfig,
    syncVersion: Long?,
    editable: Boolean,
    onUpdate: ((WatchConfig) -> WatchConfig) -> Unit
) {
    val settings = config.runSettings
    var customAutoLap by remember(syncVersion, config.autoLapMeters) {
        mutableStateOf(config.autoLapMeters?.roundToInt()?.toString().orEmpty())
    }
    val autoLapValidation = remember(customAutoLap) { validateAutoLapMeters(customAutoLap) }

    WatchSectionCard(title = stringResource(R.string.watch_run_card_title)) {
        RunUnitsAndModeSection(settings = settings, editable = editable, onUpdate = onUpdate)
        AutoLapEditor(
            currentMeters = config.autoLapMeters,
            customInput = customAutoLap,
            validation = autoLapValidation,
            editable = editable,
            onCustomChange = { customAutoLap = it },
            onSelectMeters = { meters -> onUpdate { it.copy(autoLapMeters = meters) } }
        )
        SettingSwitchRow(
            title = stringResource(R.string.watch_auto_pause_label),
            subtitle = stringResource(R.string.watch_auto_pause_note),
            checked = settings.autoPause,
            enabled = editable,
            onCheckedChange = { autoPause ->
                onUpdate { it.copy(runSettings = it.runSettings.copy(autoPause = autoPause)) }
            },
            switchTag = "run-auto-pause"
        )
        CountdownEditor(
            seconds = settings.countdownSeconds,
            editable = editable,
            onSelect = { seconds ->
                onUpdate { it.copy(runSettings = it.runSettings.copy(countdownSeconds = seconds)) }
            }
        )
    }
}

@Composable
private fun RunUnitsAndModeSection(
    settings: RunSettings,
    editable: Boolean,
    onUpdate: ((WatchConfig) -> WatchConfig) -> Unit
) {
    Text(
        text = stringResource(R.string.watch_units_label),
        style = MaterialTheme.typography.bodyLarge
    )
    ChoiceRow(
        options = listOf(
            DisplayUnits.METRIC to stringResource(R.string.watch_units_metric),
            DisplayUnits.IMPERIAL to stringResource(R.string.watch_units_imperial)
        ),
        selected = settings.units,
        enabled = editable,
        onSelect = { units ->
            onUpdate { it.copy(runSettings = it.runSettings.copy(units = units)) }
        },
        tagPrefix = "run-units"
    )
    Text(
        text = stringResource(R.string.watch_run_mode_label),
        style = MaterialTheme.typography.bodyLarge
    )
    ChoiceRow(
        options = listOf(
            RunMode.OUTDOOR to stringResource(R.string.watch_run_mode_outdoor),
            RunMode.INDOOR to stringResource(R.string.watch_run_mode_indoor)
        ),
        selected = settings.runMode,
        enabled = editable,
        onSelect = { mode ->
            onUpdate { it.copy(runSettings = it.runSettings.copy(runMode = mode)) }
        },
        tagPrefix = "run-mode"
    )
}

@Composable
private fun AutoLapEditor(
    currentMeters: Double?,
    customInput: String,
    validation: AutoLapValidation,
    editable: Boolean,
    onCustomChange: (String) -> Unit,
    onSelectMeters: (Double?) -> Unit
) {
    Text(
        text = stringResource(R.string.watch_auto_lap_label),
        style = MaterialTheme.typography.bodyLarge
    )
    ChoiceRow(
        options = AUTO_LAP_PRESETS.map { preset ->
            preset to if (preset == null) {
                stringResource(R.string.watch_auto_lap_off)
            } else {
                stringResource(R.string.watch_auto_lap_meters, preset.roundToInt())
            }
        },
        selected = currentMeters,
        enabled = editable,
        onSelect = onSelectMeters,
        tagPrefix = "auto-lap-preset"
    )
    val errorText = when (validation) {
        is AutoLapValidation.Valid -> null

        is AutoLapValidation.Invalid -> stringResource(
            if (validation.error == ValidationError.OUT_OF_RANGE) {
                R.string.watch_err_auto_lap_range
            } else {
                R.string.watch_err_invalid_number
            }
        )
    }
    OutlinedTextField(
        value = customInput,
        onValueChange = onCustomChange,
        label = { Text(stringResource(R.string.watch_auto_lap_custom)) },
        enabled = editable,
        singleLine = true,
        isError = errorText != null,
        supportingText = errorText?.let { msg -> { Text(msg) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("auto-lap-custom")
    )
    val validMeters = (validation as? AutoLapValidation.Valid)?.meters
    OutlinedButton(
        onClick = { if (validation is AutoLapValidation.Valid) onSelectMeters(validMeters) },
        enabled = editable && validation is AutoLapValidation.Valid && validMeters != currentMeters,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("auto-lap-apply")
    ) {
        Text(stringResource(R.string.watch_auto_lap_apply))
    }
}

@Composable
private fun CountdownEditor(seconds: Int, editable: Boolean, onSelect: (Int) -> Unit) {
    Text(
        text = stringResource(R.string.watch_countdown_label),
        style = MaterialTheme.typography.bodyLarge
    )
    ChoiceRow(
        options = COUNTDOWN_PRESETS.map { preset ->
            preset to if (preset == 0) {
                stringResource(R.string.watch_countdown_off)
            } else {
                stringResource(R.string.watch_seconds_short, preset)
            }
        },
        selected = seconds,
        enabled = editable,
        onSelect = onSelect,
        tagPrefix = "countdown-preset"
    )
    val decreaseDescription = stringResource(R.string.watch_countdown_decrease)
    val increaseDescription = stringResource(R.string.watch_countdown_increase)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedButton(
            onClick = { onSelect((seconds - 1).coerceAtLeast(0)) },
            enabled = editable && seconds > 0,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = decreaseDescription }
                .testTag("countdown-decrease")
        ) {
            Text("−")
        }
        Text(
            text = if (seconds == 0) {
                stringResource(R.string.watch_countdown_off)
            } else {
                stringResource(R.string.watch_seconds_short, seconds)
            },
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("countdown-value")
        )
        OutlinedButton(
            onClick = {
                onSelect((seconds + 1).coerceAtMost(RunSettings.MAX_COUNTDOWN_SECONDS))
            },
            enabled = editable && seconds < RunSettings.MAX_COUNTDOWN_SECONDS,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = increaseDescription }
                .testTag("countdown-increase")
        ) {
            Text("+")
        }
    }
}

@Composable
private fun AlertsCard(
    settings: RunSettings,
    syncVersion: Long?,
    editable: Boolean,
    onUpdateAlerts: (AlertSettings) -> Unit
) {
    val alerts = settings.alerts
    var draft by remember(syncVersion, settings.units, alerts) {
        mutableStateOf(AlertsDraft.from(alerts, settings.units))
    }
    val validation = remember(draft, alerts, settings.units) {
        validateAlerts(draft, alerts, settings.units)
    }

    WatchSectionCard(title = stringResource(R.string.watch_alerts_card_title)) {
        HrAlertsSection(
            draft = draft,
            validation = validation,
            settings = settings,
            editable = editable,
            onDraftChange = { draft = it },
            onUpdateAlerts = onUpdateAlerts
        )
        PaceAlertsSection(
            draft = draft,
            validation = validation,
            settings = settings,
            editable = editable,
            onDraftChange = { draft = it },
            onUpdateAlerts = onUpdateAlerts
        )
        CooldownAndTogglesSection(
            draft = draft,
            validation = validation,
            alerts = alerts,
            editable = editable,
            onDraftChange = { draft = it },
            onUpdateAlerts = onUpdateAlerts
        )
    }
}

@Composable
private fun HrAlertsSection(
    draft: AlertsDraft,
    validation: AlertsValidation,
    settings: RunSettings,
    editable: Boolean,
    onDraftChange: (AlertsDraft) -> Unit,
    onUpdateAlerts: (AlertSettings) -> Unit
) {
    val hrZones = remember(settings) { settings.hrZones() }
    AlertTextField(
        value = draft.hrLow,
        label = stringResource(R.string.watch_alert_hr_low),
        error = validation.errors[AlertFieldKey.HR_LOW]?.let {
            alertErrorMessage(AlertFieldKey.HR_LOW, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Number,
        testTag = "alert-hr-low",
        onValueChange = { onDraftChange(draft.copy(hrLow = it)) }
    )
    AlertTextField(
        value = draft.hrHigh,
        label = stringResource(R.string.watch_alert_hr_high),
        error = validation.errors[AlertFieldKey.HR_HIGH]?.let {
            alertErrorMessage(AlertFieldKey.HR_HIGH, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Number,
        testTag = "alert-hr-high",
        onValueChange = { onDraftChange(draft.copy(hrHigh = it)) }
    )
    if (hrZones != null) {
        ZoneQuickCopyRow(
            label = stringResource(R.string.watch_alert_copy_hr_zone),
            zoneCount = HeartRateZones.ZONE_COUNT,
            enabled = editable,
            tagPrefix = "alert-copy-hr-z",
            onPickZone = { zone -> onUpdateAlerts(settings.alerts.withHrZone(hrZones, zone)) }
        )
    }
}

@Composable
private fun PaceAlertsSection(
    draft: AlertsDraft,
    validation: AlertsValidation,
    settings: RunSettings,
    editable: Boolean,
    onDraftChange: (AlertsDraft) -> Unit,
    onUpdateAlerts: (AlertSettings) -> Unit
) {
    val paceZones = remember(settings) { settings.paceZones() }
    val paceUnit = paceUnitLabel(settings.units)
    AlertTextField(
        value = draft.paceFast,
        label = stringResource(R.string.watch_alert_pace_fast, paceUnit),
        placeholder = stringResource(R.string.watch_profile_pace_hint),
        error = validation.errors[AlertFieldKey.PACE_FAST]?.let {
            alertErrorMessage(AlertFieldKey.PACE_FAST, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Ascii,
        testTag = "alert-pace-fast",
        onValueChange = { onDraftChange(draft.copy(paceFast = it)) }
    )
    AlertTextField(
        value = draft.paceSlow,
        label = stringResource(R.string.watch_alert_pace_slow, paceUnit),
        placeholder = stringResource(R.string.watch_profile_pace_hint),
        error = validation.errors[AlertFieldKey.PACE_SLOW]?.let {
            alertErrorMessage(AlertFieldKey.PACE_SLOW, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Ascii,
        testTag = "alert-pace-slow",
        onValueChange = { onDraftChange(draft.copy(paceSlow = it)) }
    )
    if (paceZones != null) {
        ZoneQuickCopyRow(
            label = stringResource(R.string.watch_alert_copy_pace_zone),
            zoneCount = PaceZones.ZONE_COUNT,
            enabled = editable,
            tagPrefix = "alert-copy-pace-z",
            onPickZone = { zone -> onUpdateAlerts(settings.alerts.withPaceZone(paceZones, zone)) }
        )
    }
}

@Composable
private fun CooldownAndTogglesSection(
    draft: AlertsDraft,
    validation: AlertsValidation,
    alerts: AlertSettings,
    editable: Boolean,
    onDraftChange: (AlertsDraft) -> Unit,
    onUpdateAlerts: (AlertSettings) -> Unit
) {
    Text(
        text = stringResource(R.string.watch_alert_cooldown),
        style = MaterialTheme.typography.bodyLarge
    )
    ChoiceRow(
        options = COOLDOWN_PRESETS.map { preset ->
            preset to stringResource(R.string.watch_seconds_short, preset)
        },
        selected = alerts.cooldownSeconds,
        enabled = editable,
        onSelect = { cooldown -> onUpdateAlerts(alerts.copy(cooldownSeconds = cooldown)) },
        tagPrefix = "alert-cooldown-preset"
    )
    AlertTextField(
        value = draft.cooldownSeconds,
        label = stringResource(R.string.watch_alert_cooldown),
        error = validation.errors[AlertFieldKey.COOLDOWN]?.let {
            alertErrorMessage(AlertFieldKey.COOLDOWN, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Number,
        testTag = "alert-cooldown",
        onValueChange = { onDraftChange(draft.copy(cooldownSeconds = it)) }
    )
    val validAlerts = validation.alerts
    Button(
        onClick = { if (validAlerts != null) onUpdateAlerts(validAlerts) },
        enabled = editable && validAlerts != null && validAlerts != alerts,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("alert-save")
    ) {
        Text(stringResource(R.string.watch_alert_save))
    }
    SettingSwitchRow(
        title = stringResource(R.string.watch_alert_sensor_label),
        subtitle = stringResource(R.string.watch_alert_sensor_note),
        checked = alerts.sensorAlerts,
        enabled = editable,
        onCheckedChange = { enabled -> onUpdateAlerts(alerts.copy(sensorAlerts = enabled)) },
        switchTag = "alert-sensor-toggle"
    )
    SettingSwitchRow(
        title = stringResource(R.string.watch_alert_gps_label),
        subtitle = stringResource(R.string.watch_alert_gps_note),
        checked = alerts.gpsAlerts,
        enabled = editable,
        onCheckedChange = { enabled -> onUpdateAlerts(alerts.copy(gpsAlerts = enabled)) },
        switchTag = "alert-gps-toggle"
    )
}

@Composable
private fun ZoneQuickCopyRow(
    label: String,
    zoneCount: Int,
    enabled: Boolean,
    tagPrefix: String,
    onPickZone: (Int) -> Unit
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (zone in 1..zoneCount) {
            OutlinedButton(
                onClick = { onPickZone(zone) },
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("$tagPrefix$zone")
            ) {
                Text(stringResource(R.string.watch_zone_label, zone))
            }
        }
    }
}

@Composable
private fun AlertTextField(
    value: String,
    label: String,
    error: String?,
    enabled: Boolean,
    keyboardType: KeyboardType,
    testTag: String,
    onValueChange: (String) -> Unit,
    placeholder: String? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { hint -> { Text(hint) } },
        enabled = enabled,
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { msg -> { Text(msg) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    )
}
