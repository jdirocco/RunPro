package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.StopReason
import com.runpro.core.recording.ResourceState
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExercisePhase
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.exercise.Readiness
import com.runpro.core.recording.service.BatteryUse
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme

// Every screen below fits the round display at once: no scrolling, content uses the whole circle (#142).

/**
 * GPS and heart rate acquire; the runner starts when ready, or earlier, or goes back. The heart rate
 * source is the engine's, as during the run; a paired strap that is not the source yet is said so (#123).
 */
@Composable
internal fun WarmUpScreen(
    status: ExerciseStatus,
    state: RunState,
    actions: SetupActions,
    countdownSeconds: Int = 0,
    strapPaired: Boolean = false
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(
            horizontal = SCREEN_SIDE.dp,
            vertical = SCREEN_TOP.dp
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RunProSpacing.xs, Alignment.CenterVertically)
    ) {
        ResourceNotices(state, beforeStart = true)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SensorChip(R.drawable.ic_gps, stringResource(R.string.warmup_gps), status.gps)
            SensorChip(
                R.drawable.ic_heart,
                stringResource(R.string.warmup_heart_rate),
                status.heartRate
            )
        }
        HeartRateSource(state)
        state.workoutSettings.structuredWorkout?.let {
            Notice(stringResource(R.string.workout_mode, it.name))
        }
        if (strapPaired && state.activeSources[Metric.HEART_RATE]?.isBle != true) {
            Notice(stringResource(R.string.warmup_strap_connecting))
        }
        warmUpNote(status)?.let { Notice(stringResource(it)) }
        if (state.journalFailed) {
            val palette = RunProTheme.palette
            StatusBanner(
                text = stringResource(R.string.summary_not_saved),
                accentColor = palette.danger,
                containerColor = palette.dangerContainer,
                contentColor = palette.onDangerContainer,
                compact = true
            )
        }
        StartCountdown(countdownSeconds) { actions.command(ServiceCommand.START) }
        Row(horizontalArrangement = Arrangement.spacedBy(RunProSpacing.xs)) {
            CompactButton(stringResource(R.string.warmup_cancel), Modifier.weight(1f)) {
                actions.command(ServiceCommand.CANCEL)
            }
            CompactButton(
                stringResource(R.string.diagnostics_title),
                Modifier.weight(1f),
                actions.openDiagnostics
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

/** A sensor as an icon in a ring coloured by its readiness, with the readiness in one word below. */
@Composable
private fun SensorChip(@DrawableRes icon: Int, name: String, readiness: Readiness) {
    val palette = RunProTheme.palette
    val (word, color) = when (readiness) {
        Readiness.READY -> R.string.warmup_ready to palette.positive
        Readiness.WAITING -> R.string.warmup_waiting to palette.warning
        Readiness.UNAVAILABLE -> R.string.warmup_unavailable to palette.danger
        Readiness.NOT_REQUESTED -> R.string.warmup_not_used to palette.labelMuted
    }
    val text = stringResource(word)
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "$name: $text"
        },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.size(
                CHIP_SIZE.dp
            ).border(RunProSpacing.accentBorder, color, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(color),
                modifier = Modifier.size(CHIP_ICON_SIZE.dp)
            )
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }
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
                    compact = true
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
internal fun SummaryScreen(state: RunState, battery: BatteryUse? = null, done: () -> Unit) {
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
        SummarySaveStatus(state)
        CompactButton(stringResource(R.string.summary_done), Modifier.fillMaxWidth(), done)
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
internal fun ResourceNotices(state: RunState, beforeStart: Boolean) {
    val resources = state.resources
    if (resources.lowBattery) {
        val critical = beforeStart &&
            (resources.batteryPercent ?: Int.MAX_VALUE) <= ResourceState.BATTERY_STOP_PERCENT
        val text = if (critical) R.string.resource_start_battery else R.string.resource_low_battery
        ResourceBanner(stringResource(text), critical = critical, compact = true)
    }
    if (resources.lowStorage) {
        val critical = beforeStart && resources.availableBytes == 0L
        val text = if (critical) R.string.resource_start_storage else R.string.resource_low_storage
        ResourceBanner(stringResource(text), critical = critical, compact = true)
    }
}

/** A short line of secondary information, centred and quiet. */
@Composable
internal fun Notice(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth().testTag("notice"),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelSmall,
        color = RunProTheme.palette.labelMuted
    )
}

private const val SCREEN_SIDE = 18
private const val SCREEN_TOP = 8
private const val CHIP_SIZE = 40
private const val CHIP_ICON_SIZE = 22
