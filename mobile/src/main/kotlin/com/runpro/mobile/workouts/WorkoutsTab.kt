package com.runpro.mobile.workouts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.runpro.core.model.RunSettings
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.estimate
import com.runpro.core.model.workout.expand
import com.runpro.core.sync.WorkoutSummaryFormatter
import com.runpro.mobile.R
import com.runpro.mobile.watch.PhoneWatchConfigSyncer
import kotlin.math.roundToInt

/** Workouts (`Allenamenti`) tab (#226, ADR 0038): the library, or the editor of one workout. */
@Composable
internal fun WorkoutsTab(controller: WorkoutsController, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val config by PhoneWatchConfigSyncer.state.collectAsState()
    LaunchedEffect(Unit) {
        PhoneWatchConfigSyncer.loadSaved(context)
        controller.refresh()
    }
    val editor = controller.editor
    if (editor == null) {
        BackHandler(enabled = controller.selection != null) { controller.cancelSelection() }
        WorkoutLibraryScreen(controller, modifier)
    } else {
        BackHandler { controller.closeEditor() }
        // Targets resolve with the profile synced from the watch (#224); never with invented values.
        val settings = config.syncState.last?.config?.runSettings
        WorkoutEditorScreen(controller, editor, { WorkoutPreview(it.workout, settings) }, modifier)
    }
}

@Composable
private fun WorkoutPreview(workout: StructuredWorkout, synced: RunSettings?) {
    val settings = synced ?: RunSettings()
    val estimate = remember(workout, settings) { workout.estimate(settings) }
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp).testTag("workout_preview")) {
        Text(
            stringResource(R.string.workouts_preview_title),
            style = MaterialTheme.typography.titleMedium
        )
        EstimateLine(
            label = if (estimate.timeEstimated) {
                R.string.workouts_estimate_time_estimated
            } else {
                R.string.workouts_estimate_time
            },
            value = WorkoutSummaryFormatter.formatDuration(estimate.seconds.roundToInt()),
            unknown = estimate.stepsWithoutTime,
            unknownLabel = R.plurals.workouts_estimate_unknown_time
        )
        EstimateLine(
            label = if (estimate.distanceEstimated) {
                R.string.workouts_estimate_distance_estimated
            } else {
                R.string.workouts_estimate_distance
            },
            value = WorkoutSummaryFormatter.formatDistance(estimate.meters),
            unknown = estimate.stepsWithoutDistance,
            unknownLabel = R.plurals.workouts_estimate_unknown_distance
        )
        Text(
            stringResource(R.string.workouts_estimate_note),
            style = MaterialTheme.typography.bodySmall
        )
        if (synced == null) {
            Text(
                stringResource(R.string.workouts_profile_missing),
                color = MaterialTheme.colorScheme.error
            )
        }
        PreviewSteps(workout, settings)
    }
}

@Composable
private fun EstimateLine(label: Int, value: String, unknown: Int, unknownLabel: Int) {
    val extra = if (unknown > 0) " " + pluralStringResource(unknownLabel, unknown, unknown) else ""
    Text(stringResource(label, value) + extra, fontWeight = FontWeight.Bold)
}

/** Every expanded step, with its target resolved against [settings] or the reason it cannot be. */
@Composable
private fun PreviewSteps(workout: StructuredWorkout, settings: RunSettings) {
    val steps = remember(workout) { workout.expand() }
    steps.forEach { expanded ->
        Text(WorkoutSummaryFormatter.formatStep(expanded), Modifier.padding(top = 6.dp))
        expanded.step.target?.resolve(settings)?.let { resolved ->
            Text(
                "→ " + WorkoutSummaryFormatter.formatResolved(resolved),
                Modifier.padding(start = 16.dp),
                color = if (resolved is ResolvedTarget.Unresolved) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
        }
    }
}
