@file:Suppress("TooManyFunctions", "MagicNumber", "UnusedPrivateMember")

package com.runpro.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Pace
import com.runpro.core.model.RunSettings
import com.runpro.core.model.Speed
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.model.workout.expand
import com.runpro.core.recording.CurrentValues
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.TargetStatus
import com.runpro.core.recording.WorkoutProgress
import com.runpro.core.recording.service.PermissionReadiness
import com.runpro.core.recording.service.RunPermission
import com.runpro.core.recording.service.ServicePermissions
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme
import com.runpro.wear.workouts.WorkoutLibraryState
import kotlin.time.Duration.Companion.seconds

private const val WEAR_LARGE_ROUND = "id:wearos_large_round"
private const val DARK_BG = 0xFF000000L
private const val LIGHT_BG = 0xFFFFFFFFL

/** 15' warm-up, 3 x (2 km at threshold, 2' easy), cool-down until Next step. */
internal val PREVIEW_WORKOUT = StructuredWorkout(
    "threshold-3x2km",
    "Threshold 3x2km",
    listOf(
        WorkoutStep(
            intensity = StepIntensity.WARMUP,
            end = StepEnd.Time(900),
            target = StepTarget.HeartRateZone(1, 2)
        ),
        WorkoutRepeat(
            3,
            listOf(
                WorkoutStep(
                    "Threshold",
                    end = StepEnd.Distance(2000.0),
                    target = StepTarget.PaceZone(4)
                ),
                WorkoutStep(intensity = StepIntensity.RECOVERY, end = StepEnd.Time(120))
            )
        ),
        WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Lap)
    )
)

private val EASY_WORKOUT = StructuredWorkout(
    "easy-45",
    "Easy 45'",
    listOf(WorkoutStep(end = StepEnd.Time(2700), target = StepTarget.HeartRateZone(2)))
)

/** Max HR set, threshold pace missing: the pace steps show the "no target" warning. */
private val PREVIEW_SETTINGS = RunSettings(profile = UserProfile(maxHeartRate = 190))

internal fun previewLibrarySetup(
    library: WorkoutLibraryState = WorkoutLibraryState(
        loading = false,
        workouts = listOf(EASY_WORKOUT, PREVIEW_WORKOUT)
    ),
    readiness: PermissionReadiness = ServicePermissions.readiness(RunPermission.entries.toSet())
) = SetupState(
    readiness,
    advice = emptyList(),
    backgroundLocationSkipped = false,
    workoutSettings = WorkoutSettings(runSettings = PREVIEW_SETTINGS),
    library = library
)

/** A running structured workout at [stepIndex] of [PREVIEW_WORKOUT], or completed. */
internal fun previewWorkoutRun(
    stepIndex: Int = 1,
    status: TargetStatus? = TargetStatus.BELOW,
    completed: Boolean = false
): RunState {
    val settings = WorkoutSettings(
        runSettings = RunSettings(
            profile = UserProfile(maxHeartRate = 190, thresholdPace = Pace(270.0))
        ),
        structuredWorkout = PREVIEW_WORKOUT
    )
    val steps = PREVIEW_WORKOUT.expand()
    val step = steps[stepIndex]
    val target = step.step.target?.resolve(settings.runSettings)
    val progress = WorkoutProgress(
        workoutName = PREVIEW_WORKOUT.name,
        step = step,
        stepCount = steps.size,
        target = target.takeUnless { completed },
        targetStatus = status.takeIf { target != null && !completed },
        remainingTime = (step.step.end as? StepEnd.Time)?.let { 83.seconds },
        remainingMeters = (step.step.end as? StepEnd.Distance)?.let { 1240.0 },
        next = steps.getOrNull(stepIndex + 1).takeUnless { completed },
        completed = completed
    )
    return RunState(
        phase = RunPhase.RUNNING,
        current = CurrentValues(heartRate = HeartRate(158), speed = Speed(1000.0 / 262.0)),
        workoutSettings = settings,
        workout = progress
    )
}

@Composable
internal fun PreviewWorkoutList(theme: DisplayTheme) {
    RunProTheme(theme) {
        RunProScaffold {
            WorkoutListScreen(
                previewLibrarySetup(),
                SetupActions({}, {}, {}, {}, {}),
                open = {},
                back = {}
            )
        }
    }
}

@Composable
internal fun PreviewWorkoutPreview(theme: DisplayTheme) {
    RunProTheme(theme) {
        RunProScaffold {
            WorkoutPreviewScreen(PREVIEW_WORKOUT, PREVIEW_SETTINGS, start = {
            }, delete = {}, back = {})
        }
    }
}

@Composable
internal fun PreviewWorkoutPage(theme: DisplayTheme, state: RunState) {
    RunProTheme(theme) {
        RunProScaffold { StructuredWorkoutPage(state) }
    }
}

@Composable
internal fun PreviewNextStepControls(theme: DisplayTheme) {
    RunProTheme(theme) {
        RunProScaffold {
            RunControlsOverlay(
                paused = false,
                actions = SetupActions({}, {}, {}, {}, {}),
                askToStop = {},
                nextStep = true,
                close = {}
            )
        }
    }
}

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun WorkoutListDarkPreview() = PreviewWorkoutList(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun WorkoutListLightPreview() = PreviewWorkoutList(DisplayTheme.LIGHT)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun WorkoutPreviewDarkPreview() = PreviewWorkoutPreview(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun WorkoutPreviewLightPreview() = PreviewWorkoutPreview(DisplayTheme.LIGHT)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun WorkoutStepDarkPreview() = PreviewWorkoutPage(DisplayTheme.DARK, previewWorkoutRun())

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun WorkoutStepLightPreview() = PreviewWorkoutPage(DisplayTheme.LIGHT, previewWorkoutRun())

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun WorkoutLapStepDarkPreview() =
    PreviewWorkoutPage(DisplayTheme.DARK, previewWorkoutRun(stepIndex = 7, status = null))

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun WorkoutCompleteDarkPreview() =
    PreviewWorkoutPage(DisplayTheme.DARK, previewWorkoutRun(stepIndex = 7, completed = true))

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun NextStepControlsDarkPreview() = PreviewNextStepControls(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun NextStepControlsLightPreview() = PreviewNextStepControls(DisplayTheme.LIGHT)
