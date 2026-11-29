package com.runpro.wear

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.imu.ImuMode
import com.runpro.core.recording.location.LocationStatus
import com.runpro.core.recording.service.BatteryAdvice
import com.runpro.core.recording.service.BatteryUse
import com.runpro.core.recording.service.RunPermission
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The one screen of the app, by phase of the run: start (setup checks, then warm-up), warm-up with GPS and
 * heart-rate readiness, run, stop confirmation, summary. Only reads the service state (R6) and sends
 * commands; nothing here can stop a run without the confirmation.
 */
@Composable
fun RunProScreen(
    setup: SetupState,
    runState: StateFlow<RunState>,
    exercise: StateFlow<ExerciseStatus>,
    actions: SetupActions,
    location: StateFlow<LocationStatus> = MutableStateFlow(LocationStatus()),
    screens: DataScreens = DataScreens.DEFAULT,
    battery: StateFlow<BatteryUse?> = MutableStateFlow(null)
) {
    val state by runState.collectAsState()
    val exerciseStatus by exercise.collectAsState()
    val locationStatus by location.collectAsState()
    val batteryUse by battery.collectAsState()
    // GPS is ready when Health Services or the fused provider has a fix (ADR 0019).
    val status = exerciseStatus.withLocation(locationStatus.readiness)
    // Per run: a new run shows its own summary, and the stop confirmation never carries over.
    val runKey = state.run?.id?.value.orEmpty()
    var summaryDismissed by rememberSaveable(runKey) { mutableStateOf(false) }
    var confirmingStop by rememberSaveable(runKey) { mutableStateOf(false) }
    val screenKey = runScreenKey(state.phase, confirmingStop, summaryDismissed)
    val listState = key(runKey, screenKey) {
        rememberScalingLazyListState(initialCenterItemIndex = 0)
    }
    val itemGap = if (screenKey == "run" || screenKey == "confirm") {
        RunProSpacing.controlGap
    } else {
        RunProSpacing.sm
    }
    RunProTheme(theme = setup.workoutSettings.runSettings.theme) {
        RunProScaffold {
            ScalingLazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(itemGap),
                autoCentering = AutoCenteringParams(itemIndex = 0),
                rotaryScrollableBehavior = if (screenKey == "run") {
                    null
                } else {
                    RotaryScrollableDefaults.behavior(listState)
                }
            ) {
                phaseItems(
                    state = state,
                    status = status,
                    setup = setup,
                    actions = actions,
                    screens = screens,
                    batteryUse = batteryUse,
                    confirmingStop = confirmingStop,
                    summaryDismissed = summaryDismissed,
                    onConfirmStopChange = { confirmingStop = it },
                    onDismissSummary = { summaryDismissed = true }
                )
            }
            if (!confirmingStop) RunOverlays(state)
        }
    }
}

@Suppress("LongParameterList")
private fun ScalingLazyListScope.phaseItems(
    state: RunState,
    status: ExerciseStatus,
    setup: SetupState,
    actions: SetupActions,
    screens: DataScreens,
    batteryUse: BatteryUse?,
    confirmingStop: Boolean,
    summaryDismissed: Boolean,
    onConfirmStopChange: (Boolean) -> Unit,
    onDismissSummary: () -> Unit
) {
    when (state.phase) {
        RunPhase.IDLE -> startItems(setup, actions)

        RunPhase.PREPARING -> warmUpItems(
            status,
            state,
            actions = actions,
            strapPaired = setup.strapPaired,
            countdownSeconds = setup.workoutSettings.runSettings.countdownSeconds
        )

        RunPhase.RUNNING, RunPhase.PAUSED -> if (confirmingStop) {
            resourceItems(state, beforeStart = false)
            confirmStopItems(
                stop = {
                    onConfirmStopChange(false)
                    actions.command(ServiceCommand.STOP)
                },
                keepRunning = { onConfirmStopChange(false) }
            )
        } else {
            runItems(state, actions, screens, askToStop = { onConfirmStopChange(true) })
        }

        RunPhase.STOPPED -> if (summaryDismissed) {
            startItems(setup, actions)
        } else {
            summaryItems(state, batteryUse, done = onDismissSummary)
        }
    }
}

private fun runScreenKey(
    phase: RunPhase,
    confirmingStop: Boolean,
    summaryDismissed: Boolean
): String = when {
    confirmingStop -> "confirm"
    summaryDismissed -> "setup"
    phase == RunPhase.RUNNING || phase == RunPhase.PAUSED -> "run"
    else -> phase.name
}

private fun ScalingLazyListScope.startItems(setup: SetupState, actions: SetupActions) {
    item {
        Text(
            stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
    }
    permissionItems(setup, actions)
    batteryItems(setup.advice, actions)
    workoutSetup(setup.workoutSettings, actions.configureWorkout)
    item { ImuButton(setup.imuMode, actions.configureImu) }
    if (setup.readiness.canStart) {
        item {
            WideButton(stringResource(R.string.run_get_ready)) {
                actions.command(ServiceCommand.PREPARE)
            }
        }
    }
    item { QuietButton(stringResource(R.string.data_screens_title), actions.openDataScreens) }
    item { QuietButton(stringResource(R.string.settings_title), actions.openSettings) }
    item { QuietButton(stringResource(R.string.sensors_open), actions.openSensors) }
    item { QuietButton(stringResource(R.string.history_title), actions.openHistory) }
}

private fun ScalingLazyListScope.permissionItems(setup: SetupState, actions: SetupActions) {
    val readiness = setup.readiness
    if (readiness.missingForeground.isNotEmpty()) {
        item { Paragraph(stringResource(R.string.setup_permissions_intro)) }
        readiness.missingForeground.forEach { permission ->
            item { Paragraph(stringResource(permissionText(permission))) }
        }
        item { WideButton(stringResource(R.string.setup_allow), actions.askForeground) }
    } else if (readiness.canAskBackgroundLocation && !setup.backgroundLocationSkipped) {
        item { Paragraph(stringResource(R.string.setup_background_location)) }
        item {
            WideButton(
                stringResource(R.string.setup_allow_all_the_time),
                actions.askBackgroundLocation
            )
        }
        item { WideButton(stringResource(R.string.setup_not_now), actions.skipBackgroundLocation) }
    }
}

private fun ScalingLazyListScope.batteryItems(advice: List<BatteryAdvice>, actions: SetupActions) {
    if (BatteryAdvice.ALLOW_UNRESTRICTED_BATTERY in advice) {
        // No button: the watch has no settings screen for this (field bug #10), only adb.
        item { Paragraph(stringResource(R.string.setup_battery_unrestricted)) }
        item { Paragraph(BATTERY_EXEMPTION_COMMAND) }
    }
    if (BatteryAdvice.REMOVE_FROM_SLEEPING_APPS in advice) {
        item { Paragraph(stringResource(R.string.setup_sleeping_apps)) }
        item { WideButton(stringResource(R.string.setup_checked), actions.confirmSleepingApps) }
    }
}

/** Cycles the IMU capture setting (ADR 0012): accelerometer, accelerometer + gyroscope, off. */
@Composable
internal fun ImuButton(mode: ImuMode, change: (ImuMode) -> Unit) {
    val text = stringResource(
        when (mode) {
            ImuMode.OFF -> R.string.workout_off
            ImuMode.ACCELEROMETER -> R.string.imu_accelerometer
            ImuMode.ACCELEROMETER_AND_GYROSCOPE -> R.string.imu_accelerometer_gyroscope
        }
    )
    WideButton(stringResource(R.string.imu_mode, text)) {
        change(ImuMode.entries[(mode.ordinal + 1) % ImuMode.entries.size])
    }
}

private fun permissionText(permission: RunPermission): Int = when (permission) {
    RunPermission.LOCATION -> R.string.permission_location
    RunPermission.HEART_RATE -> R.string.permission_heart_rate
    RunPermission.ACTIVITY_RECOGNITION -> R.string.permission_activity
    RunPermission.BLUETOOTH -> R.string.permission_bluetooth
    RunPermission.NOTIFICATIONS -> R.string.permission_notifications
    RunPermission.BACKGROUND_LOCATION -> R.string.setup_background_location
}

/** Exempts RunPro from battery optimisation; the watch offers no settings screen for it. */
internal const val BATTERY_EXEMPTION_COMMAND =
    "adb shell dumpsys deviceidle whitelist +com.runpro.wear"
