package com.runpro.wear

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.recording.RunState
import com.runpro.core.recording.WorkoutProgress
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme
import com.runpro.wear.theme.metricValueStyle
import kotlin.math.ceil
import kotlin.time.Duration.Companion.seconds

/**
 * The first run page of a structured workout (#153): the step and its position, what is left of it (or that
 * Next step ends it), the target with an in/below/above word, and the next step. Fits the round screen; it
 * only reads the published state (R6).
 */
@Composable
internal fun StructuredWorkoutPage(state: RunState, modifier: Modifier = Modifier) {
    val progress = state.workout ?: return
    val units = state.workoutSettings.runSettings.units
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = PAGE_SIDE.dp)
            .testTag("workout-page"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RunProSpacing.xs, Alignment.CenterVertically)
    ) {
        if (progress.completed) {
            CompletedWorkout(progress)
        } else {
            ActiveStep(progress, units)
        }
    }
}

@Composable
private fun ActiveStep(progress: WorkoutProgress, units: DisplayUnits) {
    val palette = RunProTheme.palette
    val step = progress.step
    val position = listOfNotNull(
        stringResource(R.string.workout_step_of, step.index + 1, progress.stepCount),
        step.repeat?.let { stringResource(R.string.workout_repeat_of, it.iteration, it.count) }
    ).joinToString(" · ")
    Text(position, style = MaterialTheme.typography.labelSmall, color = palette.labelMuted)
    Text(
        stepLabel(step.step),
        modifier = Modifier.testTag("workout-step-name"),
        style = MaterialTheme.typography.titleMedium,
        color = palette.intensityColor(step.step.intensity),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
    val remaining = remainingText(progress, units)
    if (remaining == null) {
        Text(
            stringResource(R.string.workout_lap_to_continue),
            modifier = Modifier.testTag("workout-remaining"),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
    } else {
        Text(
            remaining,
            modifier = Modifier.testTag("workout-remaining"),
            style = metricValueStyle(REMAINING_SIZE),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1
        )
    }
    TargetLine(progress, units)
    progress.next?.let { next ->
        Text(
            stringResource(
                R.string.workout_next,
                "${stepLabel(next.step)} · ${endText(next.step.end, units)}"
            ),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.labelSmall,
            color = palette.labelMuted,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** The target range and whether the runner is in it; "no target" when the profile lacks the reference. */
@Composable
private fun TargetLine(progress: WorkoutProgress, units: DisplayUnits) {
    val palette = RunProTheme.palette
    val target = progress.target
    val range = target?.let { targetText(it, units) }
    if (target is ResolvedTarget.Unresolved) {
        Text(
            stringResource(R.string.workout_no_target, missingReference(target)),
            style = MaterialTheme.typography.labelSmall,
            color = palette.warning,
            textAlign = TextAlign.Center
        )
    } else if (range != null) {
        Text(
            range,
            modifier = Modifier.testTag("workout-target"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        progress.targetStatus?.let { status ->
            Text(
                statusText(status, target),
                modifier = Modifier.testTag("workout-target-status"),
                style = MaterialTheme.typography.labelMedium,
                color = palette.statusColor(status)
            )
        }
    }
}

@Composable
private fun CompletedWorkout(progress: WorkoutProgress) {
    Text(
        progress.workoutName,
        style = MaterialTheme.typography.labelSmall,
        color = RunProTheme.palette.labelMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
    Text(
        stringResource(R.string.workout_complete),
        modifier = Modifier.testTag("workout-complete"),
        style = MaterialTheme.typography.titleMedium,
        color = RunProTheme.palette.positive,
        textAlign = TextAlign.Center
    )
}

/** Time left rounded up (a step never shows 0:00 before it ends), or distance left; null for lap steps. */
@Composable
internal fun remainingText(progress: WorkoutProgress, units: DisplayUnits): String? =
    progress.remainingTime?.let {
        clock(ceil(it.inWholeMilliseconds / MILLIS_PER_SECOND).toInt().seconds)
    } ?: progress.remainingMeters?.let { distanceText(ceil(it), units) }

private const val PAGE_SIDE = 22
private const val REMAINING_SIZE = 40
private const val MILLIS_PER_SECOND = 1000.0
