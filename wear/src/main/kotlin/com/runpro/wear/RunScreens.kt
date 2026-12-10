package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunMode
import com.runpro.core.model.StopReason
import com.runpro.core.recording.ResourceState
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExercisePhase
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.service.BatteryUse
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme

// Every screen below fits the round display at once: no scrolling, content uses the whole circle (#142).

/**
 * GPS and heart rate acquire; the runner starts when ready, or earlier, or goes back. The heart rate
 * source is the engine's, as during the run; a paired strap that is not the source yet is said so (#123).
 * The GPS chip is the run mode toggle (#218, ADR 0037): one tap switches to indoor (treadmill, GPS off) and
 * back; the service applies the choice and the chip shows the engine's mode. Indoors the chip says where the
 * pace comes from (footpod, or the watch's steps) and when a paired footpod is still connecting: no extra
 * line, so the busiest warm-up still fits the small display.
 */
@Composable
internal fun WarmUpScreen(
    status: ExerciseStatus,
    state: RunState,
    actions: SetupActions,
    countdownSeconds: Int = 0,
    strapPaired: Boolean = false,
    footpodPaired: Boolean = false
) {
    val strapConnecting = strapPaired && state.activeSources[Metric.HEART_RATE]?.isBle != true
    val hasBanner = state.resources.lowBattery || state.resources.lowStorage || state.journalFailed
    val noticeLines = (if (state.workoutSettings.structuredWorkout != null) 1 else 0) +
        (if (strapConnecting) 1 else 0) +
        (if (warmUpNote(status) != null) 1 else 0)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight <= WARMUP_COMPACT_MAX_HEIGHT.dp || hasBanner || noticeLines >= 2
        val gap = if (compact) WARMUP_COMPACT_GAP.dp else RunProSpacing.xs
        val actionHeight =
            if (compact) WARMUP_COMPACT_ACTION_HEIGHT.dp else COMPACT_BUTTON_HEIGHT.dp
        Column(
            modifier = Modifier.fillMaxSize().padding(
                horizontal = (if (compact) WARMUP_COMPACT_SIDE else SCREEN_SIDE).dp,
                vertical = (if (compact) WARMUP_COMPACT_TOP else SCREEN_TOP).dp
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically)
        ) {
            WarmUpStatus(
                status = status,
                state = state,
                strapConnecting = strapConnecting,
                footpodPaired = footpodPaired,
                compact = compact,
                selectRunMode = actions.selectRunMode,
                modifier = Modifier.weight(1f, fill = false)
            )
            StartCountdown(countdownSeconds, compact = compact) {
                actions.command(ServiceCommand.START)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(RunProSpacing.xs)) {
                CompactButton(
                    stringResource(R.string.warmup_cancel),
                    Modifier.weight(1f),
                    height = actionHeight
                ) {
                    actions.command(ServiceCommand.CANCEL)
                }
                CompactButton(
                    stringResource(R.string.diagnostics_title),
                    Modifier.weight(1f),
                    height = actionHeight,
                    onClick = actions.openDiagnostics
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun WarmUpStatus(
    status: ExerciseStatus,
    state: RunState,
    strapConnecting: Boolean,
    footpodPaired: Boolean,
    compact: Boolean,
    selectRunMode: (RunMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val mode = state.workoutSettings.runSettings.runMode
    val gap = if (compact) WARMUP_COMPACT_GAP.dp else RunProSpacing.xs
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        ResourceNotices(state, beforeStart = true, dense = compact)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RunModeChip(mode, status.gps, indoorPace(state, footpodPaired), compact, selectRunMode)
            SensorChip(
                R.drawable.ic_heart,
                stringResource(R.string.warmup_heart_rate),
                status.heartRate,
                compact = compact
            )
        }
        HeartRateSource(state, compact = compact)
        state.workoutSettings.structuredWorkout?.let {
            Notice(stringResource(R.string.workout_mode, it.name), maxLines = 1)
        }
        if (strapConnecting) {
            Notice(stringResource(R.string.warmup_strap_connecting), maxLines = 1)
        }
        warmUpNote(status)?.let {
            Notice(
                stringResource(it),
                maxLines = if (compact) WARMUP_NOTE_MAX_LINES else Int.MAX_VALUE
            )
        }
        if (state.journalFailed) {
            val palette = RunProTheme.palette
            StatusBanner(
                text = stringResource(R.string.summary_not_saved),
                accentColor = palette.danger,
                containerColor = palette.dangerContainer,
                contentColor = palette.onDangerContainer,
                size = if (compact) BannerSize.DENSE else BannerSize.COMPACT
            )
        }
    }
}

private fun warmUpNote(status: ExerciseStatus): Int? = when {
    status.otherAppActive -> R.string.warmup_other_app

    status.phase == ExercisePhase.UNAVAILABLE || status.phase == ExercisePhase.FAILED ->
        R.string.warmup_no_health_services

    else -> null
}

/**
 * The run: the step page of a structured workout and data pages. The pages change by horizontal
 * swipe, rotary or arrows; the radial Pause / Lap / Stop controls open from any page with a swipe
 * up from the bottom and close with a swipe down or Back.
 */
@Composable
internal fun RunScreen(
    state: RunState,
    actions: SetupActions,
    screens: DataScreens,
    askToStop: () -> Unit
) {
    val paused = state.phase == RunPhase.PAUSED
    var controlsOpen by rememberSaveable(state.run?.id?.value.orEmpty()) { mutableStateOf(false) }
    BackHandler(enabled = controlsOpen) { controlsOpen = false }
    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(lapRingInset(state)),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ResourceNotices(state, beforeStart = false)
            if (paused) {
                val palette = RunProTheme.palette
                StatusBanner(
                    text = stringResource(R.string.run_paused),
                    accentColor = palette.warning,
                    containerColor = palette.warningContainer,
                    contentColor = palette.onWarningContainer,
                    tag = "paused-banner",
                    size = BannerSize.COMPACT
                )
            }
            state.laps.lastOrNull()?.let { lap ->
                Text(
                    text = stringResource(
                        R.string.run_lap,
                        lap.lap.index + 1,
                        clock(lap.totals.timer)
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = RunProTheme.palette.labelMuted
                )
            }
            DataPage(
                state = state,
                screens = screens,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                active = !controlsOpen,
                onOpenControls = { controlsOpen = true }
            )
        }
        LapProgressRing(state)
        androidx.compose.animation.AnimatedVisibility(
            visible = controlsOpen,
            enter = slideInVertically { it },
            exit = slideOutVertically { it }
        ) {
            RunControlsOverlay(
                paused = paused,
                actions = actions,
                askToStop = {
                    controlsOpen = false
                    askToStop()
                },
                nextStep = state.workout?.completed == false,
                alertsMuted = state.alertsMuted,
                close = { controlsOpen = false }
            )
        }
    }
}

/** Keeping the run is the first and default choice: a stray tap on Stop changes nothing. */
@Composable
internal fun ConfirmStopScreen(stop: () -> Unit, keepRunning: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(top = SCREEN_TOP.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.stop_question),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onBackground
        )
        RadialButtons(
            actions = listOf(
                RadialAction(
                    label = stringResource(R.string.stop_keep_running),
                    iconRes = R.drawable.ic_play,
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                    tag = "confirm-keep-running",
                    onClick = keepRunning
                ),
                RadialAction(
                    label = stringResource(R.string.stop_confirm),
                    iconRes = R.drawable.ic_stop,
                    containerColor = colors.error,
                    contentColor = colors.onError,
                    tag = "confirm-stop-save",
                    onClick = stop
                )
            ),
            modifier = Modifier.weight(1f).fillMaxWidth().padding(RunProSpacing.xs)
        )
    }
}

@Composable
internal fun SummaryScreen(
    state: RunState,
    battery: BatteryUse? = null,
    done: () -> Unit,
    notice: String? = null
) {
    val totals = state.totals
    val units = state.workoutSettings.runSettings.units
    val imperial = units == DisplayUnits.IMPERIAL
    Column(
        modifier = Modifier.fillMaxSize().padding(
            horizontal = SCREEN_SIDE.dp,
            vertical = SCREEN_TOP.dp
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RunProSpacing.xs, Alignment.CenterVertically)
    ) {
        Text(
            stringResource(R.string.summary_title),
            style = MaterialTheme.typography.labelMedium,
            color = RunProTheme.palette.labelMuted
        )
        summaryStopReason(state)?.let { reasonRes ->
            ResourceBanner(stringResource(reasonRes), critical = true, compact = true)
        }
        Text(
            clock(totals.timer),
            style = MaterialTheme.typography.displayMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            SummaryMetric(
                displayDistance(totals.distance, units.distance),
                stringResource(if (imperial) R.string.unit_mi else R.string.unit_km),
                Modifier.weight(1f)
            )
            val paceUnit =
                if (imperial) R.string.summary_average_pace_mi else R.string.summary_average_pace
            SummaryMetric(
                pace(totals.averagePace, units.distance),
                stringResource(paceUnit),
                Modifier.weight(1f)
            )
        }
        SummaryMetric(
            heartRate(totals.averageHeartRate),
            stringResource(R.string.summary_average_hr)
        )
        if (state.laps.size > 1) {
            Notice(pluralStringResource(R.plurals.summary_laps, state.laps.size, state.laps.size))
        }
        battery?.let { use -> Notice(batteryText(use)) }
        notice?.let { Notice(it) }
        SummarySaveStatus(state)
        CompactButton(
            stringResource(R.string.summary_done),
            Modifier.fillMaxWidth(),
            onClick = done
        )
    }
}

private fun summaryStopReason(state: RunState): Int? =
    when ((state.run?.events?.lastOrNull() as? RunEvent.Stopped)?.reason) {
        StopReason.LOW_BATTERY -> R.string.resource_stopped_battery
        StopReason.STORAGE_FULL -> R.string.resource_stopped_storage
        else -> null
    }

@Composable
private fun SummarySaveStatus(state: RunState) {
    val palette = RunProTheme.palette
    val (textRes, color) = when {
        state.journalFailed -> R.string.summary_not_saved to palette.danger
        state.journalSaved -> R.string.summary_saved to palette.positive
        else -> R.string.summary_saving to palette.labelMuted
    }
    Text(
        text = stringResource(textRes),
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelMedium,
        color = color
    )
}

/** Battery used by the run, with the rate once measurable (#26, budget 8 %/h). */
@Composable
private fun batteryText(use: BatteryUse): String {
    val rate = use.percentPerHour
    return if (rate == null) {
        stringResource(R.string.summary_battery, use.startPercent, use.percent)
    } else {
        // The resource formats the rate in the screen's locale.
        stringResource(R.string.summary_battery_rate, use.startPercent, use.percent, rate)
    }
}

/** Resource policy belongs to the engine; these messages only explain its published state. */
@Composable
internal fun ResourceNotices(state: RunState, beforeStart: Boolean, dense: Boolean = false) {
    val resources = state.resources
    if (resources.lowBattery) {
        val critical = beforeStart &&
            (resources.batteryPercent ?: Int.MAX_VALUE) <= ResourceState.BATTERY_STOP_PERCENT
        val text = if (critical) R.string.resource_start_battery else R.string.resource_low_battery
        ResourceBanner(stringResource(text), critical = critical, compact = true, dense = dense)
    }
    if (resources.lowStorage) {
        val critical = beforeStart && resources.availableBytes == 0L
        val text = if (critical) R.string.resource_start_storage else R.string.resource_low_storage
        ResourceBanner(stringResource(text), critical = critical, compact = true, dense = dense)
    }
}

/** A short line of secondary information, centred and quiet. */
@Composable
internal fun Notice(text: String, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth().testTag("notice"),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelSmall,
        color = RunProTheme.palette.labelMuted,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

private const val SCREEN_SIDE = 18
private const val SCREEN_TOP = 8
private const val WARMUP_COMPACT_MAX_HEIGHT = 210
private const val WARMUP_COMPACT_SIDE = 16
private const val WARMUP_COMPACT_TOP = 4
private const val WARMUP_COMPACT_GAP = 2
private const val WARMUP_COMPACT_ACTION_HEIGHT = 32
private const val WARMUP_NOTE_MAX_LINES = 2
