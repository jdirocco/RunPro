package com.runpro.wear

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.RunId
import com.runpro.core.recording.LapTotals
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Main-thread feedback observes snapshots; it never calls back into or waits on the recording path. */
internal class WorkoutFeedback(context: Context) {
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var runId: RunId? = null
    private var closedLaps = 0
    private var lastAlertId = 0L
    private var countdown: Pair<Int, Int>? = null

    fun update(state: RunState) {
        val id = state.run?.id ?: return
        val closed = state.laps.count { !it.lap.isOpen }
        val latestAlert = state.alerts.lastOrNull()
        if (id != runId) {
            runId = id
            closedLaps = closed
            lastAlertId = latestAlert?.id ?: 0L
            countdown = null
            return
        }
        val lapChanged = closed > closedLaps
        closedLaps = closed
        val newAlert = latestAlert?.takeIf { it.id > lastAlertId }
        if (latestAlert != null) lastAlertId = latestAlert.id
        // 3-2-1 in the last seconds of a time step and the last 45 m of a distance step (ADR 0025).
        val remaining = state.workout?.countdown
        val key = closed to (remaining ?: 0)
        if (state.phase == RunPhase.RUNNING) {
            if (lapChanged) {
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(
                        longArrayOf(0, LAP_PULSE, LAP_GAP, LAP_PULSE),
                        -1
                    )
                )
            } else if (newAlert != null) {
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(AlertFeedback.waveform(newAlert.kind), -1)
                )
            } else if (remaining != null && key != countdown) {
                vibrator?.vibrate(
                    VibrationEffect.createOneShot(
                        COUNTDOWN_PULSE,
                        VibrationEffect.DEFAULT_AMPLITUDE
                    )
                )
            }
        }
        countdown = key
    }

    private companion object {
        const val COUNTDOWN_PULSE = 60L
        const val LAP_PULSE = 200L
        const val LAP_GAP = 100L
    }
}

/** One line above the data pages of a structured workout (#153): step, repetition and what is left. */
@Composable
internal fun WorkoutCountdown(state: RunState) {
    val progress = state.workout ?: return
    val palette = RunProTheme.palette
    val text = if (progress.completed) {
        stringResource(R.string.workout_complete)
    } else {
        val label = stepLabel(progress.step.step)
        val remaining = remainingText(progress, state.workoutSettings.runSettings.units)
        when {
            remaining == null -> stringResource(R.string.workout_lap_step, label)

            progress.step.repeat == null ->
                stringResource(R.string.workout_step_progress, label, remaining)

            else -> stringResource(
                R.string.workout_progress,
                label,
                progress.repetition,
                progress.repetitions,
                remaining
            )
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.infoContainer, MaterialTheme.shapes.medium)
            .border(RunProSpacing.hairline, palette.info, MaterialTheme.shapes.medium)
            .padding(horizontal = RunProSpacing.md, vertical = RunProSpacing.xs),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            modifier = Modifier.testTag("workout-strip"),
            style = MaterialTheme.typography.labelMedium,
            color = palette.onInfoContainer,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Shows the last closed lap for [LAP_POPUP] of run time after it closed. The engine clock (advanced by
 * the service's 1 s ticks) drives the dismissal, so reopening the app later shows no stale summary.
 */
@Composable
internal fun LapSummaryPopup(state: RunState) {
    val lap = lapToSummarize(state)
    var dismissed by remember(state.run?.id) { mutableStateOf<Int?>(null) }
    if (lap == null || lap.lap.index == dismissed) return
    LapSummaryOverlayCard(
        lap = lap,
        units = state.workoutSettings.runSettings.units,
        onDismiss = { dismissed = lap.lap.index }
    )
}

@Composable
internal fun LapSummaryOverlayCard(
    lap: LapTotals,
    units: DisplayUnits = DisplayUnits.METRIC,
    onDismiss: () -> Unit
) {
    val accent = RunProTheme.palette.info
    val totals = lap.totals
    val imperial = units == DisplayUnits.IMPERIAL
    // An in-tree overlay instead of a dialog window: always on top of the run screen, tap dismisses.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .border(RunProSpacing.overlayAccentBar, accent, CircleShape)
            .testTag("lap-popup")
            .clickable(onClick = onDismiss)
            .padding(
                horizontal = LAP_OVERLAY_HORIZONTAL_PADDING.dp,
                vertical = LAP_OVERLAY_VERTICAL_PADDING.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RunProSpacing.xs)
        ) {
            LapSummaryHeader(lapIndex = lap.lap.index, accent = accent)
            Text(
                text = clock(totals.timer),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                modifier = Modifier.testTag("lap-summary-time")
            )
            LapSummaryRow(
                left = LapMetric(
                    displayDistance(totals.distance, units.distance),
                    stringResource(if (imperial) R.string.unit_mi else R.string.unit_km),
                    "lap-summary-distance"
                ),
                right = LapMetric(
                    pace(totals.averagePace, units.distance),
                    stringResource(if (imperial) R.string.unit_pace_mi else R.string.unit_pace),
                    "lap-summary-pace"
                )
            )
            LapSummaryRow(
                left = LapMetric(
                    heartRate(totals.minHeartRate),
                    stringResource(R.string.field_min_heart_rate),
                    "lap-summary-min-hr"
                ),
                right = LapMetric(
                    heartRate(totals.averageHeartRate),
                    stringResource(R.string.field_average_heart_rate),
                    "lap-summary-avg-hr"
                )
            )
        }
    }
}

@Composable
private fun LapSummaryHeader(lapIndex: Int, accent: Color) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(RunProSpacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            painter = painterResource(R.drawable.ic_lap),
            contentDescription = null,
            colorFilter = ColorFilter.tint(accent),
            modifier = Modifier.size(LAP_ICON_SIZE.dp)
        )
        Text(
            text = stringResource(R.string.workout_lap_summary, lapIndex + 1),
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            maxLines = 1
        )
    }
}

@Composable
private fun LapSummaryRow(left: LapMetric, right: LapMetric) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        SummaryMetric(left.value, left.label, Modifier.weight(1f).testTag(left.tag))
        SummaryMetric(right.value, right.label, Modifier.weight(1f).testTag(right.tag))
    }
}

private data class LapMetric(val value: String, val label: String, val tag: String)

internal fun lapToSummarize(state: RunState): LapTotals? {
    val run = state.run?.takeIf { state.phase == RunPhase.RUNNING } ?: return null
    val now = run.startedAt + state.totals.elapsed
    return state.laps.lastOrNull { !it.lap.isOpen }?.takeIf { closed ->
        val age = closed.lap.end?.let(now::elapsedSince)
        age != null && age >= Duration.ZERO && age < LAP_POPUP
    }
}

private val LAP_POPUP = 5.seconds
private const val LAP_OVERLAY_HORIZONTAL_PADDING = 20
private const val LAP_OVERLAY_VERTICAL_PADDING = 14
private const val LAP_ICON_SIZE = 16
