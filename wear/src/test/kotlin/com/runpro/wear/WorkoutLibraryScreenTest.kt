package com.runpro.wear

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.TargetStatus
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.location.LocationStatus
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.sync.WorkoutLibrary
import com.runpro.wear.workouts.WorkoutLibraryState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Workout list, preview and the run page of a structured workout (#153), on a tall screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2000dp")
class WorkoutLibraryScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val commands = mutableListOf<ServiceCommand>()
    private val configured = mutableListOf<WorkoutSettings>()
    private val deleted = mutableListOf<String>()
    private var refreshes = 0
    private val runState = MutableStateFlow(RunState())

    private fun show(setup: SetupState = previewLibrarySetup()) {
        val actions = SetupActions(
            {},
            {},
            {},
            {},
            commands::add,
            configureWorkout = configured::add,
            refreshWorkouts = { refreshes++ },
            deleteWorkout = deleted::add
        )
        compose.setContent {
            RunProScreen(
                setup,
                runState,
                MutableStateFlow(ExerciseStatus()),
                actions,
                MutableStateFlow(LocationStatus())
            )
        }
    }

    private fun click(text: String) = compose.onNodeWithText(text).performClick()

    private fun shows(text: String) = compose.onNodeWithText(text).assertIsDisplayed()

    private fun absent(text: String) = compose.onNodeWithText(text).assertDoesNotExist()

    @Test
    fun `the list shows each workout with its planned time and distance`() {
        show()
        click("Workouts")

        shows("Easy 45'")
        assertEquals(1, refreshes)
        shows("45:00 · 1 step")
        shows("Threshold 3x2km")
        shows("21:00 · 6.00 km · 1 open step · 8 steps")
        shows("Auto lap: 1000 m")
    }

    @Test
    fun `an empty library says where workouts come from and unreadable files are reported`() {
        val library = WorkoutLibraryState(
            loading = false,
            skipped = listOf(WorkoutLibrary.Skipped("broken.json", "not a workout"))
        )
        show(previewLibrarySetup(library))
        click("Workouts")

        shows("No workouts on the watch yet: they arrive from the phone.")
        shows("1 workout file could not be read: see Diagnostics.")
    }

    @Test
    fun `the preview expands the steps with their resolved targets or a no-target warning`() {
        show()
        click("Workouts")
        click("Threshold 3x2km")

        // Max HR is set, threshold pace is not (previewLibrarySetup).
        shows("Threshold pace is not set: those steps run without a target.")
        compose.onNodeWithTag(
            "workout-step-0"
        ).assertTextContains("1/8 · Warm-up").assertTextContains(
            "15:00 · ",
            substring = true
        )
        compose.onNodeWithTag("workout-step-0").assertTextContains("bpm", substring = true)
        compose.onNodeWithTag("workout-step-1").assertTextContains("2/8 · Threshold · rep 1/3")
        compose.onNodeWithTag("workout-step-1").assertTextContains("2.00 km")
        assertEquals(
            3,
            compose.onAllNodesWithText(
                "No target: Threshold pace is not set"
            ).fetchSemanticsNodes().size
        )
        compose.onNodeWithTag("workout-step-7").assertTextContains("8/8 · Cool-down")
        compose.onNodeWithTag("workout-step-7").assertTextContains("Until Next step")
    }

    @Test
    fun `start saves the workout for the next run and gets ready`() {
        show()
        click("Workouts")
        click("Threshold 3x2km")
        compose.onNodeWithTag("workout-start").performClick()

        assertEquals(PREVIEW_WORKOUT, configured.single().structuredWorkout)
        assertNull(configured.single().workout)
        assertEquals(listOf(ServiceCommand.PREPARE), commands)
    }

    @Test
    fun `free run clears the selected workout and gets ready`() {
        val setup = previewLibrarySetup().let {
            it.copy(workoutSettings = it.workoutSettings.copy(structuredWorkout = PREVIEW_WORKOUT))
        }
        show(setup)
        click("Free run")

        assertNull(configured.single().structuredWorkout)
        assertEquals(listOf(ServiceCommand.PREPARE), commands)
    }

    @Test
    fun `delete asks first, keep changes nothing`() {
        show()
        click("Workouts")
        click("Threshold 3x2km")
        click("Delete")
        shows("Delete Threshold 3x2km from the watch?")
        click("Keep")
        assertEquals(emptyList<String>(), deleted)

        click("Delete")
        compose.onNodeWithTag("workout-delete-confirm").performClick()
        assertEquals(listOf(PREVIEW_WORKOUT.id), deleted)
        shows("Easy 45'")
        assertEquals(emptyList<ServiceCommand>(), commands)
    }

    @Test
    fun `a workout deleted while previewed goes back to the list`() {
        var setup by mutableStateOf(previewLibrarySetup())
        val actions = SetupActions({}, {}, {}, {}, commands::add)
        compose.setContent {
            RunProScreen(
                setup,
                runState,
                MutableStateFlow(ExerciseStatus()),
                actions,
                MutableStateFlow(LocationStatus())
            )
        }
        click("Workouts")
        click("Threshold 3x2km")
        setup = setup.copy(
            library = setup.library.copy(workouts = setup.library.workouts - PREVIEW_WORKOUT)
        )
        shows("Easy 45'")
        absent("Threshold 3x2km")
    }

    @Test
    fun `the run opens on the step page with remaining distance, target status and next step`() {
        runState.value = previewWorkoutRun(stepIndex = 1, status = TargetStatus.BELOW)
        show()

        shows("Step 2/8 · rep 1/3")
        compose.onNodeWithTag("workout-step-name").assertTextContains("Threshold")
        compose.onNodeWithTag("workout-remaining").assertTextContains("1.24 km")
        compose.onNodeWithTag("workout-target").assertTextContains("min/km", substring = true)
        compose.onNodeWithTag("workout-target-status").assertTextContains("Too slow")
        shows("Next: Recovery · 2:00")
    }

    @Test
    fun `a time step counts down and heart rate status reads low or high`() {
        runState.value = previewWorkoutRun(stepIndex = 0, status = TargetStatus.ABOVE)
        show()

        compose.onNodeWithTag("workout-remaining").assertTextContains("1:23")
        compose.onNodeWithTag("workout-target").assertTextContains("bpm", substring = true)
        compose.onNodeWithTag("workout-target-status").assertTextContains("Too high")
        shows("Next: Threshold · 2.00 km")
    }

    @Test
    fun `a lap step waits for Next step and the last step has no next`() {
        runState.value = previewWorkoutRun(stepIndex = 7, status = null)
        show()

        compose.onNodeWithTag("workout-step-name").assertTextContains("Cool-down")
        compose.onNodeWithTag("workout-remaining").assertTextContains("Tap Next step to continue")
        compose.onNodeWithTag("workout-target").assertDoesNotExist()
        compose.onNodeWithText("Next:", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the data pages keep a one-line step strip`() {
        runState.value = previewWorkoutRun(stepIndex = 1)
        show()
        compose.onNodeWithContentDescription("Next page").performClick()

        compose.onNodeWithTag(
            "workout-strip"
        ).assertTextContains("Threshold 1/3 · 1.24 km remaining")
        compose.onNodeWithTag("workout-page").assertDoesNotExist()
    }

    @Test
    fun `the lap control is Next step while steps remain and sends a lap`() {
        runState.value = previewWorkoutRun(stepIndex = 1)
        show()
        compose.onNodeWithTag("data-page").performTouchInput { swipeUp() }

        absent("Lap")
        click("Next step")
        assertEquals(listOf(ServiceCommand.LAP), commands)
    }

    @Test
    fun `after the last step the workout is complete and the control is a plain lap again`() {
        runState.value = previewWorkoutRun(stepIndex = 7, completed = true)
        show()
        compose.onNodeWithTag("workout-complete").assertTextContains(
            "Workout complete — recording continues"
        )
        compose.onNodeWithTag("data-page").performTouchInput { swipeUp() }

        absent("Next step")
        click("Lap")
        assertEquals(listOf(ServiceCommand.LAP), commands)
    }

    @Test
    fun `a paused workout keeps its Next step wedge disabled`() {
        runState.value = previewWorkoutRun(stepIndex = 1).copy(phase = RunPhase.PAUSED)
        show()
        compose.onNodeWithTag("data-page").performTouchInput { swipeUp() }

        click("Next step")
        assertEquals(emptyList<ServiceCommand>(), commands)
    }

    @Test
    fun `the warm-up names the selected workout`() {
        runState.value = RunState(
            phase = RunPhase.PREPARING,
            workoutSettings = WorkoutSettings(structuredWorkout = PREVIEW_WORKOUT)
        )
        show()
        shows("Workout: Threshold 3x2km")
    }

    @Test
    fun `every workout preview renders in both themes`() {
        val previews: List<@Composable (DisplayTheme) -> Unit> = listOf(
            { PreviewWorkoutList(it) },
            { PreviewWorkoutPreview(it) },
            { PreviewWorkoutPage(it, previewWorkoutRun()) },
            { PreviewWorkoutPage(it, previewWorkoutRun(stepIndex = 7, status = null)) },
            { PreviewWorkoutPage(it, previewWorkoutRun(stepIndex = 7, completed = true)) },
            { PreviewNextStepControls(it) }
        )
        var shown by mutableStateOf(0 to DisplayTheme.DARK)
        compose.setContent { previews[shown.first](shown.second) }
        for (index in previews.indices) {
            for (theme in DisplayTheme.entries) {
                shown = index to theme
                compose.waitForIdle()
            }
        }
        shows("Next step")
    }
}
