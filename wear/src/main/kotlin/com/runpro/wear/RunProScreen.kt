package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.Distance
import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.StopReason
import com.runpro.core.recording.RunCalibration
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExerciseStatus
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

private enum class StopDecision { ASK, CONFIRM_DISCARD, CALIBRATE, SAVED, DISMISSED }

/**
 * The one screen of the app, by phase of the run: Home (or the setup checks it still needs), warm-up with GPS
 * and heart-rate readiness, run, stop confirmation, post-stop save/discard, summary. Every phase is a fixed
 * screen that fits the round display (#142); only the occasional setup and workout lists scroll. Only reads
 * the service state (R6) and sends commands; nothing here can stop a run without the confirmation.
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
    var stopDecision by rememberSaveable(runKey) { mutableStateOf(StopDecision.ASK) }
    var confirmingStop by rememberSaveable(runKey) { mutableStateOf(false) }
    // The treadmill distance the runner calibrated the run to (#219), shown by the summary.
    var calibratedMeters by rememberSaveable(runKey) { mutableStateOf<Double?>(null) }
    RunProTheme(theme = setup.workoutSettings.runSettings.theme) {
        RunProScaffold {
            when (state.phase) {
                RunPhase.IDLE -> HomeHost(setup, actions)

                RunPhase.PREPARING -> WarmUpScreen(
                    status,
                    state,
                    actions = actions,
                    countdownSeconds = setup.workoutSettings.runSettings.countdownSeconds,
                    strapPaired = setup.strapPaired,
                    footpodPaired = setup.footpodPaired
                )

                RunPhase.RUNNING, RunPhase.PAUSED -> if (confirmingStop) {
                    BackHandler { confirmingStop = false }
                    ConfirmStop(
                        state,
                        stop = {
                            confirmingStop = false
                            actions.command(ServiceCommand.STOP)
                        },
                        keepRunning = { confirmingStop = false }
                    )
                } else {
                    RunScreen(
                        state,
                        actions,
                        screens,
                        askToStop = { confirmingStop = true },
                        // The saved setting, not the run's copy: it can change mid-run (#251).
                        keepScreenOn = setup.workoutSettings.runSettings.keepScreenOn
                    )
                }

                RunPhase.STOPPED -> StoppedHost(
                    setup = setup,
                    state = state,
                    batteryUse = batteryUse,
                    actions = actions,
                    decision = stopDecision,
                    onDecision = { stopDecision = it },
                    calibratedMeters = calibratedMeters,
                    onCalibrated = { calibratedMeters = it }
                )
            }
            if (!confirmingStop) RunOverlays(state)
        }
    }
}

@Composable
private fun StoppedHost(
    setup: SetupState,
    state: RunState,
    batteryUse: BatteryUse?,
    actions: SetupActions,
    decision: StopDecision,
    onDecision: (StopDecision) -> Unit,
    calibratedMeters: Double? = null,
    onCalibrated: (Double) -> Unit = {}
) {
    // Leaving the summary lets the service reset the stopped run and stop (#213); until then it keeps it.
    val dismiss = {
        onDecision(StopDecision.DISMISSED)
        actions.command(ServiceCommand.DISMISS)
    }
    when {
        decision == StopDecision.DISMISSED -> HomeHost(setup, actions)

        state.journalFailed || isAutomaticStop(state) ->
            SummaryScreen(state, batteryUse, done = dismiss)

        decision == StopDecision.ASK -> SaveOrDiscardScreen(
            state = state,
            save = {
                actions.saveRun(state.run?.id)
                onDecision(StopDecision.SAVED)
            },
            discard = { onDecision(StopDecision.CONFIRM_DISCARD) },
            calibrate = if (RunCalibration.canCalibrate(state)) {
                { onDecision(StopDecision.CALIBRATE) }
            } else {
                null
            }
        )

        // #219: the calibration is appended to the journal before the run is sent to the phone.
        decision == StopDecision.CALIBRATE -> {
            BackHandler { onDecision(StopDecision.ASK) }
            CalibrateRunScreen(
                recorded = state.totals.distance,
                unit = state.workoutSettings.runSettings.units.distance,
                save = { target ->
                    state.run?.id?.let { actions.calibrateRun(it, target) }
                    onCalibrated(target.meters)
                    onDecision(StopDecision.SAVED)
                },
                cancel = { onDecision(StopDecision.ASK) }
            )
        }

        decision == StopDecision.CONFIRM_DISCARD -> {
            BackHandler { onDecision(StopDecision.ASK) }
            ConfirmDiscardScreen(
                keep = { onDecision(StopDecision.ASK) },
                discard = {
                    state.run?.id?.let(actions.discardRun)
                    dismiss()
                }
            )
        }

        decision == StopDecision.SAVED -> SummaryScreen(
            calibratedMeters?.let {
                state.copy(totals = state.totals.copy(distance = Distance(it)))
            } ?: state,
            batteryUse,
            done = dismiss,
            notice = suggestionNotice(setup.calibrationAdvice, state)
        )
    }
}

/** The GPS calibration suggestion this run made (#220), if any: a line on the summary, never a prompt. */
@Composable
private fun suggestionNotice(advice: CalibrationAdvice, state: RunState): String? {
    val runId = state.run?.id?.value
    val suggestion = advice.suggestions.firstOrNull { it.runId == runId } ?: return null
    return stringResource(
        if (suggestion.source == SourceId.HEALTH_SERVICES.value) {
            R.string.summary_watch_suggestion
        } else {
            R.string.summary_footpod_suggestion
        },
        calibrationFactorLabel(suggestion.factor)
    )
}

private fun isAutomaticStop(state: RunState): Boolean {
    val reason = (state.run?.events?.lastOrNull() as? RunEvent.Stopped)?.reason
    return reason != null && reason != StopReason.USER
}

@Composable
private fun ConfirmStop(state: RunState, stop: () -> Unit, keepRunning: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        ResourceNotices(state, beforeStart = false)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ConfirmStopScreen(stop = stop, keepRunning = keepRunning)
        }
    }
}

/** Setup and browsing lists support touch and rotary scrolling; run-phase screens stay fixed. */
@Composable
internal fun ListScreen(
    back: (() -> Unit)?,
    title: String? = null,
    closeLabel: String = stringResource(R.string.warmup_cancel),
    items: ScalingLazyListScope.() -> Unit
) {
    val firstItem = if (title == null) 0 else 1
    val listState = rememberScalingLazyListState(initialCenterItemIndex = firstItem)
    ScalingLazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("scrolling-list"),
        verticalArrangement = Arrangement.spacedBy(RunProSpacing.sm),
        autoCentering = AutoCenteringParams(itemIndex = firstItem),
        rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(listState)
    ) {
        if (title != null) {
            item {
                Text(
                    title,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).semantics {
                        heading()
                    },
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center
                )
            }
        }
        items()
        if (back != null) item { QuietButton(closeLabel, back) }
    }
}

/** Shared Material 3 menu for pre-run configuration and history, in the host's RunProTheme. */
@Composable
internal fun ListScreen(
    title: String,
    choices: List<MenuChoice>,
    close: () -> Unit,
    notes: List<String> = emptyList(),
    closeLabel: String = stringResource(R.string.history_back),
    notesFirst: Boolean = false
) {
    ListScreen(back = close, title = title, closeLabel = closeLabel) {
        if (notesFirst) notes.forEach { note -> item { Paragraph(note) } }
        choices.forEach { choice ->
            item { WideButton(choice.label, choice.enabled, choice.click) }
        }
        if (!notesFirst) notes.forEach { note -> item { Paragraph(note) } }
    }
}

internal fun ScalingLazyListScope.permissionItems(setup: SetupState, actions: SetupActions) {
    val readiness = setup.readiness
    if (readiness.missingForeground.isNotEmpty()) {
        if (RunPermission.NOTIFICATIONS in readiness.missingForeground) {
            item {
                ResourceBanner(
                    stringResource(R.string.setup_notifications_warning),
                    critical = false,
                    compact = true
                )
            }
        }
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

internal fun ScalingLazyListScope.batteryItems(advice: List<BatteryAdvice>, actions: SetupActions) {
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
