package com.runpro.wear

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Metric
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.CurrentValues
import com.runpro.core.recording.ResourceState
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.exercise.Readiness
import com.runpro.core.recording.service.RunPermission
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.recording.service.ServicePermissions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies the fixed 192 dp warm-up layout (#227) across indoor mode, two-line critical notices,
 * Italian strings and the default Robolectric graphics mode.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class WarmUpScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val commands = mutableListOf<ServiceCommand>()

    private fun show(
        state: RunState,
        status: ExerciseStatus =
            ExerciseStatus(gps = Readiness.WAITING, heartRate = Readiness.READY),
        strapPaired: Boolean = true,
        footpodPaired: Boolean = false
    ): MutableStateFlow<RunState> {
        val runState = MutableStateFlow(state)
        val setup = SetupState(
            ServicePermissions.readiness(RunPermission.entries.toSet()),
            advice = emptyList(),
            backgroundLocationSkipped = false,
            strapPaired = strapPaired,
            footpodPaired = footpodPaired
        )
        compose.setContent {
            RunProScreen(
                setup = setup,
                runState = runState,
                exercise = MutableStateFlow(status),
                actions = SetupActions({}, {}, {}, {}, commands::add)
            )
        }
        return runState
    }

    private fun assertFitsInRoot(vararg texts: String) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (text in texts) {
            val bounds = compose.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
                .boundsInRoot
            assertTrue("$text top ${bounds.top} < ${root.top}", bounds.top >= root.top)
            assertTrue(
                "$text bottom ${bounds.bottom} > ${root.bottom}",
                bounds.bottom <= root.bottom
            )
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `indoor busiest warm-up with critical 2-line resource notice fits 192 dp`() {
        show(
            state = RunState(
                phase = RunPhase.PREPARING,
                current = CurrentValues(heartRate = HeartRate(72)),
                activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES),
                workoutSettings = WorkoutSettings(
                    structuredWorkout = PREVIEW_WORKOUT,
                    runSettings = RunSettings(runMode = RunMode.INDOOR)
                ),
                resources = ResourceState(batteryPercent = 3, availableBytes = 100_000_000)
            ),
            footpodPaired = true
        )

        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        compose.onNodeWithContentDescription("Indoor, GPS off. Footpod: connecting")
            .assertIsDisplayed()
        compose.onNodeWithContentDescription("Wrist HR").assertIsDisplayed()
        assertFitsInRoot(
            "Cannot start: charge the watch above 3%.",
            "Workout: Threshold 3x2km",
            "HR strap: connecting",
            "Start",
            "Back",
            "Diagnostics"
        )
    }

    @Test
    @Config(qualifiers = "it-w192dp-h192dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `busiest warm-up fits 192 dp in Italian`() {
        show(
            state = RunState(
                phase = RunPhase.PREPARING,
                current = CurrentValues(heartRate = HeartRate(72)),
                activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES),
                workoutSettings = WorkoutSettings(structuredWorkout = PREVIEW_WORKOUT),
                resources = ResourceState(batteryPercent = 15, availableBytes = 100_000_000)
            )
        )

        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        assertFitsInRoot(
            "Batteria in riserva: 15% o meno.",
            "Allenamento: Threshold 3x2km",
            "Fascia: in collegamento",
            "Avvia",
            "Indietro",
            "Diagnostica"
        )
    }

    @Test
    fun `warm-up with strap notice shows Start and Back in default Robolectric mode`() {
        show(
            state = RunState(
                phase = RunPhase.PREPARING,
                activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES)
            )
        )

        compose.onNodeWithText("HR strap: connecting").assertIsDisplayed()
        compose.onNodeWithText("Start").assertIsDisplayed()
        compose.onNodeWithText("Back").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the busiest warm-up shows Start and Back on the 192 dp display (#227)`() {
        show(
            state = RunState(
                phase = RunPhase.PREPARING,
                current = CurrentValues(heartRate = HeartRate(72)),
                activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES),
                workoutSettings = WorkoutSettings(structuredWorkout = PREVIEW_WORKOUT),
                resources = ResourceState(batteryPercent = 15, availableBytes = 100_000_000)
            )
        )

        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        assertFitsInRoot(
            "Low battery: 15% or less.",
            "Workout: Threshold 3x2km",
            "HR strap: connecting",
            "Start",
            "Back",
            "Diagnostics"
        )
        compose.onNodeWithText("Start").performClick()
        compose.onNodeWithText("Back").performClick()
        assertEquals(listOf(ServiceCommand.START, ServiceCommand.CANCEL), commands)
    }

    @Test
    fun `the warm-up says the paired strap is not streaming yet while the wrist is used`() {
        val runState = show(
            state = RunState(
                phase = RunPhase.PREPARING,
                current = CurrentValues(heartRate = HeartRate(72)),
                activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES)
            ),
            status = ExerciseStatus(heartRate = Readiness.READY)
        )

        compose.onNodeWithContentDescription("Wrist HR").assertIsDisplayed()
        compose.onNodeWithText("HR strap: connecting").assertIsDisplayed()

        runState.value = runState.value.copy(
            activeSources = mapOf(Metric.HEART_RATE to SourceId.ble("A0:9E:1A:D6:D2:10"))
        )
        compose.onNodeWithContentDescription("HR strap").assertIsDisplayed()
        compose.onNodeWithText("HR strap: connecting").assertDoesNotExist()
    }

    @Test
    fun `without a paired strap the warm-up shows only the heart rate source`() {
        show(
            state = RunState(
                phase = RunPhase.PREPARING,
                activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES)
            ),
            strapPaired = false
        )
        compose.onNodeWithContentDescription("Wrist HR").assertIsDisplayed()
        compose.onNodeWithText("HR strap: connecting").assertDoesNotExist()
    }
}
