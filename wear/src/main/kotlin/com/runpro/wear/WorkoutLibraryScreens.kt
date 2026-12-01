package com.runpro.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.RunSettings
import com.runpro.core.model.workout.ExpandedStep
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.expand
import com.runpro.core.model.workout.totals
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme
import com.runpro.wear.workouts.WorkoutLibraryState

/**
 * **Workouts** (#153): the library, each with its planned time and distance, then the options of every run
 * (auto-lap for free runs, IMU, data screens). Workouts arrive from the phone; there is no editor here.
 */
@Composable
internal fun WorkoutListScreen(
    setup: SetupState,
    actions: SetupActions,
    open: (StructuredWorkout) -> Unit,
    back: () -> Unit
) {
    val library = setup.library
    val units = setup.workoutSettings.runSettings.units
    ListScreen(back = back) {
        item { Title(stringResource(R.string.home_workout)) }
        if (!library.loading && library.workouts.isEmpty()) {
            item { Paragraph(stringResource(R.string.workouts_empty)) }
        }
        library.workouts.forEach { workout ->
            item(key = workout.id) { WorkoutEntry(workout, units) { open(workout) } }
        }
        if (library.skipped.isNotEmpty()) {
            item {
                Notice(
                    pluralStringResource(
                        R.plurals.workouts_skipped,
                        library.skipped.size,
                        library.skipped.size
                    )
                )
            }
        }
        item { Notice(stringResource(R.string.workouts_options)) }
        item { AutoLapButton(setup.workoutSettings, actions.configureWorkout) }
        item { ImuButton(setup.imuMode, actions.configureImu) }
        item { QuietButton(stringResource(R.string.data_screens_title), actions.openDataScreens) }
    }
}

@Composable
private fun WorkoutEntry(workout: StructuredWorkout, units: DisplayUnits, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = RunProSpacing.minTouchTarget)
            .testTag("workout-${workout.id}"),
        colors = ButtonDefaults.filledTonalButtonColors()
    ) {
        Column {
            Text(
                workout.name,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                totalsText(workout.totals(), units),
                style = MaterialTheme.typography.labelSmall,
                color = RunProTheme.palette.labelMuted,
                maxLines = 2
            )
        }
    }
}

/**
 * The preview of one workout: every step in run order with its intensity colour, end condition and the
 * target resolved against the current profile, or why it has none. **Start** gets ready for the run;
 * **Delete** asks first.
 */
@Composable
internal fun WorkoutPreviewScreen(
    workout: StructuredWorkout,
    settings: RunSettings,
    start: () -> Unit,
    delete: () -> Unit,
    back: () -> Unit
) {
    var confirmingDelete by rememberSaveable(workout.id) { mutableStateOf(false) }
    if (confirmingDelete) {
        ConfirmDelete(workout, delete = delete, keep = { confirmingDelete = false })
        return
    }
    val steps = workout.expand()
    val targets = steps.map { it.step.target?.resolve(settings) }
    val missing = targets.filterIsInstance<ResolvedTarget.Unresolved>().distinct()
    ListScreen(back = back) {
        item { Title(workout.name) }
        item { Notice(totalsText(workout.totals(), settings.units)) }
        missing.forEach { target ->
            item {
                ResourceBanner(
                    stringResource(R.string.workout_targets_missing, missingReference(target)),
                    critical = false,
                    compact = true
                )
            }
        }
        item {
            ControlButton(
                label = stringResource(R.string.run_start),
                iconRes = R.drawable.ic_play,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                tag = "workout-start",
                onClick = start
            )
        }
        steps.forEachIndexed { index, step ->
            item { StepRow(step, steps.size, targets[index], settings.units) }
        }
        item { QuietButton(stringResource(R.string.workout_delete)) { confirmingDelete = true } }
    }
}

@Composable
private fun StepRow(step: ExpandedStep, count: Int, target: ResolvedTarget?, units: DisplayUnits) {
    val palette = RunProTheme.palette
    val header = listOfNotNull(
        "${step.index + 1}/$count",
        stepLabel(step.step),
        step.repeat?.let { stringResource(R.string.workout_repeat_of, it.iteration, it.count) }
    ).joinToString(" · ")
    val detail = listOfNotNull(
        endText(step.step.end, units),
        target?.let { targetText(it, units) },
        step.step.cadence?.let { cadenceText(it) }
    ).joinToString(" · ")
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(horizontal = RunProSpacing.md)
            .semantics(mergeDescendants = true) {}
            .testTag("workout-step-${step.index}")
    ) {
        Box(
            Modifier
                .width(STEP_BAR_WIDTH)
                .fillMaxHeight()
                .background(
                    palette.intensityColor(step.step.intensity),
                    RoundedCornerShape(STEP_BAR_WIDTH)
                )
        )
        Column(Modifier.padding(start = RunProSpacing.sm)) {
            Text(
                header,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(detail, style = MaterialTheme.typography.labelSmall, color = palette.labelMuted)
            if (target is ResolvedTarget.Unresolved) {
                Text(
                    stringResource(R.string.workout_no_target, missingReference(target)),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.warning
                )
            }
        }
    }
}

/** Keeping the workout is the first choice; deleting never touches a run in progress (R2). */
@Composable
private fun ConfirmDelete(workout: StructuredWorkout, delete: () -> Unit, keep: () -> Unit) {
    ListScreen(back = null) {
        item { Paragraph(stringResource(R.string.workout_delete_question, workout.name)) }
        item { WideButton(stringResource(R.string.workout_keep), keep) }
        item {
            ControlButton(
                label = stringResource(R.string.workout_delete),
                iconRes = R.drawable.ic_stop,
                containerColor = RunProTheme.palette.dangerContainer,
                contentColor = RunProTheme.palette.onDangerContainer,
                tag = "workout-delete-confirm",
                onClick = delete
            )
        }
    }
}

@Composable
private fun Title(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center
    )
}

private val STEP_BAR_WIDTH = RunProSpacing.xs
