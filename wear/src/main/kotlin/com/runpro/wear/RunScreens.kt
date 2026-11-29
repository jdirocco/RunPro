package com.runpro.wear

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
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
import com.runpro.wear.theme.RunProTheme

/**
 * GPS and heart rate acquire; the runner starts when ready, or earlier, or goes back. The heart rate
 * source is the engine's, as during the run; a paired strap that is not the source yet is said so (#123).
 */
internal fun ScalingLazyListScope.warmUpItems(
    status: ExerciseStatus,
    state: RunState,
    actions: SetupActions,
    countdownSeconds: Int = 0,
    strapPaired: Boolean = false
) {
    item {
        Text(
            stringResource(R.string.warmup_title),
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
            color = RunProTheme.palette.labelMuted
        )
    }
    resourceItems(state, beforeStart = true)
    item { SensorLine(stringResource(R.string.warmup_gps), status.gps) }
    item { SensorLine(stringResource(R.string.warmup_heart_rate), status.heartRate) }
    item { HeartRateSource(state) }
    if (strapPaired && state.activeSources[Metric.HEART_RATE]?.isBle != true) {
        item { Paragraph(stringResource(R.string.warmup_strap_connecting)) }
    }
    warmUpNote(status)?.let { note -> item { Paragraph(stringResource(note)) } }
    if (state.journalFailed) {
        item {
            val palette = RunProTheme.palette
            StatusBanner(
                text = stringResource(R.string.summary_not_saved),
                accentColor = palette.danger,
                containerColor = palette.dangerContainer,
                contentColor = palette.onDangerContainer
            )
        }
    }
    item { StartCountdown(countdownSeconds) { actions.command(ServiceCommand.START) } }
    item {
        QuietButton(stringResource(R.string.warmup_cancel)) {
            actions.command(ServiceCommand.CANCEL)
        }
    }
    item { QuietButton(stringResource(R.string.diagnostics_title), actions.openDiagnostics) }
}

private fun warmUpNote(status: ExerciseStatus): Int? = when {
    status.otherAppActive -> R.string.warmup_other_app

    status.phase == ExercisePhase.UNAVAILABLE || status.phase == ExercisePhase.FAILED ->
        R.string.warmup_no_health_services

    else -> null
}

@Composable
private fun SensorLine(name: String, readiness: Readiness) {
    val palette = RunProTheme.palette
    val value = when (readiness) {
        Readiness.READY -> R.string.warmup_ready
        Readiness.WAITING -> R.string.warmup_waiting
        Readiness.UNAVAILABLE -> R.string.warmup_unavailable
        Readiness.NOT_REQUESTED -> R.string.warmup_not_used
    }
    val color = when (readiness) {
        Readiness.READY -> palette.positive
        Readiness.WAITING -> palette.warning
        Readiness.UNAVAILABLE -> palette.danger
        Readiness.NOT_REQUESTED -> palette.labelMuted
    }
    Text(
        "$name: ${stringResource(value)}",
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.titleMedium,
        color = color
    )
}

/** Configured pages with ergonomic, well-spaced lap, pause/resume and confirmed stop controls. */
internal fun ScalingLazyListScope.runItems(
    state: RunState,
    actions: SetupActions,
    screens: DataScreens,
    askToStop: () -> Unit
) {
    val paused = state.phase == RunPhase.PAUSED
    resourceItems(state, beforeStart = false)
    if (paused) {
        item {
            val palette = RunProTheme.palette
            StatusBanner(
                text = stringResource(R.string.run_paused),
                accentColor = palette.warning,
                containerColor = palette.warningContainer,
                contentColor = palette.onWarningContainer,
                tag = "paused-banner"
            )
        }
    }
    item { DataPage(state, screens) }
    if (state.workout != null) item { WorkoutCountdown(state) }
    item { HeartRateSource(state) }
    state.laps.lastOrNull()?.let { lap ->
        item {
            Text(
                text = stringResource(R.string.run_lap, lap.lap.index + 1, clock(lap.totals.timer)),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium,
                color = RunProTheme.palette.labelMuted
            )
        }
    }
    runControlItems(paused, actions, askToStop)
}

private fun ScalingLazyListScope.runControlItems(
    paused: Boolean,
    actions: SetupActions,
    askToStop: () -> Unit
) {
    if (!paused) {
        item {
            ControlButton(
                label = stringResource(R.string.run_lap_button),
                iconRes = R.drawable.ic_lap,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                borderColor = MaterialTheme.colorScheme.outline,
                tag = "control-lap"
            ) { actions.command(ServiceCommand.LAP) }
        }
    }
    item {
        val palette = RunProTheme.palette
        if (paused) {
            ControlButton(
                label = stringResource(R.string.run_resume),
                iconRes = R.drawable.ic_play,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                tag = "control-resume"
            ) { actions.command(ServiceCommand.RESUME) }
        } else {
            ControlButton(
                label = stringResource(R.string.run_pause),
                iconRes = R.drawable.ic_pause,
                containerColor = palette.warningContainer,
                contentColor = palette.onWarningContainer,
                borderColor = palette.warning,
                tag = "control-pause"
            ) { actions.command(ServiceCommand.PAUSE) }
        }
    }
    item {
        val palette = RunProTheme.palette
        ControlButton(
            label = stringResource(R.string.run_stop),
            iconRes = R.drawable.ic_stop,
            containerColor = palette.dangerContainer,
            contentColor = palette.onDangerContainer,
            borderColor = palette.danger,
            tag = "control-stop",
            onClick = askToStop
        )
    }
    item { QuietButton(stringResource(R.string.diagnostics_title), actions.openDiagnostics) }
}

/** Keeping the run is the first and default choice: a stray tap on Stop changes nothing. */
internal fun ScalingLazyListScope.confirmStopItems(stop: () -> Unit, keepRunning: () -> Unit) {
    item {
        Text(
            text = stringResource(R.string.stop_question),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
    }
    item {
        ControlButton(
            label = stringResource(R.string.stop_keep_running),
            iconRes = R.drawable.ic_play,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            tag = "confirm-keep-running",
            onClick = keepRunning
        )
    }
    item {
        ControlButton(
            label = stringResource(R.string.stop_confirm),
            iconRes = R.drawable.ic_stop,
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            tag = "confirm-stop-save",
            onClick = stop
        )
    }
}

internal fun ScalingLazyListScope.summaryItems(
    state: RunState,
    battery: BatteryUse? = null,
    done: () -> Unit
) {
    val totals = state.totals
    val units = state.workoutSettings.runSettings.units
    val imperial = units == DisplayUnits.IMPERIAL
    item {
        Text(
            stringResource(R.string.summary_title),
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium,
            color = RunProTheme.palette.labelMuted
        )
    }
    summaryStopReason(state)?.let { reasonRes ->
        item { ResourceBanner(stringResource(reasonRes), critical = true) }
    }
    item {
        Text(
            clock(totals.timer),
            style = MaterialTheme.typography.displayMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
    }
    item {
        SummaryMetric(
            displayDistance(totals.distance, units.distance),
            stringResource(if (imperial) R.string.unit_mi else R.string.unit_km)
        )
    }
    item {
        SummaryMetric(
            pace(totals.averagePace, units.distance),
            stringResource(
                if (imperial) R.string.summary_average_pace_mi else R.string.summary_average_pace
            )
        )
    }
    item {
        SummaryMetric(
            heartRate(totals.averageHeartRate),
            stringResource(R.string.summary_average_hr)
        )
    }
    if (state.laps.size > 1) {
        item {
            Paragraph(
                pluralStringResource(R.plurals.summary_laps, state.laps.size, state.laps.size)
            )
        }
    }
    battery?.let { use -> item { Paragraph(batteryText(use)) } }
    item { SummarySaveStatus(state) }
    item { WideButton(stringResource(R.string.summary_done), done) }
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
        style = MaterialTheme.typography.titleSmall,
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
internal fun ScalingLazyListScope.resourceItems(state: RunState, beforeStart: Boolean) {
    val resources = state.resources
    if (resources.lowBattery) {
        val critical = beforeStart &&
            (resources.batteryPercent ?: Int.MAX_VALUE) <= ResourceState.BATTERY_STOP_PERCENT
        val text = if (critical) R.string.resource_start_battery else R.string.resource_low_battery
        item { ResourceBanner(stringResource(text), critical = critical) }
    }
    if (resources.lowStorage) {
        val critical = beforeStart && resources.availableBytes == 0L
        val text = if (critical) R.string.resource_start_storage else R.string.resource_low_storage
        item { ResourceBanner(stringResource(text), critical = critical) }
    }
}
