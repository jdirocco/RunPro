package com.runpro.mobile.watch

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunSettings
import com.runpro.core.sync.WatchConfig
import com.runpro.mobile.R

/** Watch display theme, keep screen on, IMU capture mode, and debug trace (#224, ADR 0038). */
@Composable
internal fun DisplayAndAdvancedScreen(
    config: WatchConfig,
    awaitingWatch: Boolean,
    onUpdate: ((WatchConfig) -> WatchConfig) -> Unit,
    onBack: () -> Unit
) {
    val editable = !awaitingWatch
    WatchSubScreenScaffold(
        title = stringResource(R.string.watch_section_display_advanced),
        awaitingWatch = awaitingWatch,
        onBack = onBack
    ) {
        WatchDisplayCard(settings = config.runSettings, editable = editable, onUpdate = onUpdate)
        WatchAdvancedCard(config = config, editable = editable, onUpdate = onUpdate)
    }
}

@Composable
private fun WatchDisplayCard(
    settings: RunSettings,
    editable: Boolean,
    onUpdate: ((WatchConfig) -> WatchConfig) -> Unit
) {
    WatchSectionCard(title = stringResource(R.string.watch_display_card_title)) {
        Text(
            text = stringResource(R.string.watch_theme_label),
            style = MaterialTheme.typography.bodyLarge
        )
        ChoiceRow(
            options = listOf(
                DisplayTheme.DARK to stringResource(R.string.watch_theme_dark),
                DisplayTheme.LIGHT to stringResource(R.string.watch_theme_light)
            ),
            selected = settings.theme,
            enabled = editable,
            onSelect = { theme ->
                onUpdate { it.copy(runSettings = it.runSettings.copy(theme = theme)) }
            },
            tagPrefix = "watch-theme"
        )
        Text(
            text = stringResource(R.string.watch_theme_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
        )
        SettingSwitchRow(
            title = stringResource(R.string.watch_keep_screen_on),
            subtitle = stringResource(R.string.watch_keep_screen_on_note),
            checked = settings.keepScreenOn,
            enabled = editable,
            onCheckedChange = { keepOn ->
                onUpdate { it.copy(runSettings = it.runSettings.copy(keepScreenOn = keepOn)) }
            },
            switchTag = "watch-keep-screen-on"
        )
    }
}

@Composable
private fun WatchAdvancedCard(
    config: WatchConfig,
    editable: Boolean,
    onUpdate: ((WatchConfig) -> WatchConfig) -> Unit
) {
    WatchSectionCard(title = stringResource(R.string.watch_advanced_card_title)) {
        Text(
            text = stringResource(R.string.watch_imu_mode_label),
            style = MaterialTheme.typography.bodyLarge
        )
        ChoiceRow(
            options = listOf(
                ImuMode.OFF to stringResource(R.string.watch_imu_off),
                ImuMode.ACCELEROMETER to stringResource(R.string.watch_imu_accel),
                ImuMode.ACCELEROMETER_AND_GYROSCOPE to
                    stringResource(R.string.watch_imu_accel_gyro)
            ),
            selected = config.imuMode,
            enabled = editable,
            onSelect = { mode -> onUpdate { it.copy(imuMode = mode) } },
            tagPrefix = "watch-imu"
        )
        Text(
            text = stringResource(R.string.watch_imu_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
        )
        SettingSwitchRow(
            title = stringResource(R.string.watch_debug_trace),
            subtitle = stringResource(R.string.watch_debug_trace_note),
            checked = config.runSettings.debugTrace,
            enabled = editable,
            onCheckedChange = { enabled ->
                onUpdate { it.copy(runSettings = it.runSettings.copy(debugTrace = enabled)) }
            },
            switchTag = "watch-debug-trace"
        )
    }
}
