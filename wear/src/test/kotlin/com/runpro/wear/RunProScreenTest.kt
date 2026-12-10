package com.runpro.wear

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performRotaryScrollInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.CalibrationSuggestion
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Lap
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.Metric
import com.runpro.core.model.Run
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import com.runpro.core.model.Speed
import com.runpro.core.model.StopReason
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.CurrentValues
import com.runpro.core.recording.LapTotals
import com.runpro.core.recording.ResourceState
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.Totals
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.exercise.Readiness
import com.runpro.core.recording.location.LocationStatus
import com.runpro.core.recording.service.RunPermission
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.recording.service.ServicePermissions
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tall screen, so every item of the workout and setup lists is composed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2000dp")
class RunProScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val commands = mutableListOf<ServiceCommand>()
    private var historyOpened = 0
    private var dataScreensOpened = 0
    private var diagnosticsOpened = 0
    private var savedCount = 0
    private val savedRuns = mutableListOf<RunId?>()
    private var calibrationAdvice = CalibrationAdvice()
    private val discardedRuns = mutableListOf<RunId>()
    private val runState = MutableStateFlow(RunState())
    private val exercise = MutableStateFlow(ExerciseStatus())
    private var strapPaired = false
    private var footpodPaired = false
    private val selectedModes = mutableListOf<RunMode>()
    private val calibrations = mutableListOf<Pair<RunId, Distance>>()
    private val location = MutableStateFlow(LocationStatus())

    private fun show() {
        val setup = SetupState(
            ServicePermissions.readiness(RunPermission.entries.toSet()),
            advice = emptyList(),
            backgroundLocationSkipped = false,
            strapPaired = strapPaired,
            footpodPaired = footpodPaired,
            calibrationAdvice = calibrationAdvice
        )
        val actions = SetupActions(
            {},
            {},
            {},
            {},
            commands::add,
            openHistory = { historyOpened++ },
            openDataScreens = { dataScreensOpened++ },
            openDiagnostics = { diagnosticsOpened++ },
            saveRun = {
                savedCount++
                savedRuns += it
            },
            discardRun = discardedRuns::add,
            selectRunMode = selectedModes::add,
            calibrateRun = { id, target -> calibrations += id to target }
        )
        compose.setContent { RunProScreen(setup, runState, exercise, actions, location) }
    }

    private fun click(text: String) = compose.onNodeWithText(text).performClick()

    private fun shows(text: String) = compose.onNodeWithText(text).assertIsDisplayed()

    private fun sensor(description: String) =
        compose.onNodeWithContentDescription(description).assertIsDisplayed()

    /** The radial controls open from any page by swiping up from the bottom. */
    private fun controls() = compose.onNodeWithTag("data-page").performTouchInput { swipeUp() }

    @Test
    @Config(qualifiers = "w192dp-h192dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `run phases controls and post-stop choices remain non-scrolling`() {
        fun activate(text: String) = compose.onNodeWithText(text)
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        runState.value = RunState(phase = RunPhase.PREPARING)
        show()
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        runState.value = running()
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        runState.value = running().copy(phase = RunPhase.PAUSED)
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        controls()
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        activate("Stop")
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        activate("Keep running")
        runState.value = running().copy(phase = RunPhase.STOPPED, journalSaved = true)
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        activate("Discard")
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        activate("Keep")
        activate("Save")
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
    }

    @Test
    fun `data screen configuration is available before a run and absent while recording`() {
        show()
        click("Workouts")
        click("Data screens")
        assertEquals(1, dataScreensOpened)
        runState.value = running()
        compose.onNodeWithText("Data screens").assertDoesNotExist()
    }

    @Test
    fun `home is one circle with workouts, sensors, history and settings around free run`() {
        var sensors = 0
        var settings = 0
        val setup = SetupState(
            ServicePermissions.readiness(RunPermission.entries.toSet()),
            advice = emptyList(),
            backgroundLocationSkipped = false
        )
        val actions = SetupActions(
            {},
            {},
            {},
            {},
            commands::add,
            openHistory = { historyOpened++ },
            openSettings = { settings++ },
            openSensors = { sensors++ }
        )
        compose.setContent { RunProScreen(setup, runState, exercise, actions, location) }
        click("Sensors")
        click("History")
        click("Settings")
        assertEquals(listOf(1, 1, 1), listOf(sensors, historyOpened, settings))
        compose.onNodeWithContentDescription("Setup checks").assertDoesNotExist()
        click("Workouts")
        shows("Auto lap: 1000 m")
        click("Back")
        shows("Free run")
    }

    @Test
    fun `without the run permissions home shows only the setup checks`() {
        val setup = SetupState(
            ServicePermissions.readiness(emptySet()),
            advice = emptyList(),
            backgroundLocationSkipped = false
        )
        compose.setContent {
            RunProScreen(
                setup,
                runState,
                exercise,
                SetupActions({
                }, {}, {}, {}, commands::add),
                location
            )
        }
        shows("Allow")
        compose.onNodeWithText("Free run").assertDoesNotExist()
    }

    @Test
    fun `free run starts the warm-up, not the run`() {
        show()
        click("Free run")
        assertEquals(listOf(ServiceCommand.PREPARE), commands)
    }

    @Test
    fun `the warm-up GPS is ready when only the fused provider has a fix`() {
        runState.value = RunState(phase = RunPhase.PREPARING)
        exercise.value = ExerciseStatus(gps = Readiness.WAITING, heartRate = Readiness.READY)
        show()
        sensor("GPS: searching")
        location.value = LocationStatus(readiness = Readiness.READY)
        sensor("GPS: ready")
        location.value = LocationStatus(readiness = Readiness.WAITING)
        sensor("GPS: searching")
    }

    @Test
    fun `the warm-up shows GPS and heart-rate readiness and can start or go back`() {
        runState.value = RunState(phase = RunPhase.PREPARING)
        exercise.value = ExerciseStatus(gps = Readiness.WAITING, heartRate = Readiness.READY)
        show()

        sensor("GPS: searching")
        sensor("Heart rate: ready")
        exercise.value = exercise.value.copy(gps = Readiness.READY)
        sensor("GPS: ready")

        click("Start")
        click("Back")
        assertEquals(listOf(ServiceCommand.START, ServiceCommand.CANCEL), commands)
    }

    @Test
    fun `the GPS chip toggles indoor and outdoor in one tap (#218)`() {
        runState.value = RunState(phase = RunPhase.PREPARING)
        exercise.value = ExerciseStatus(gps = Readiness.WAITING, heartRate = Readiness.READY)
        show()

        compose.onNodeWithTag("run-mode").assertIsDisplayed().performClick()
        assertEquals(listOf(RunMode.INDOOR), selectedModes)

        // The service applies the choice; the chip follows the engine's settings.
        runState.value = indoorWarmUp()
        exercise.value = ExerciseStatus(heartRate = Readiness.READY)
        sensor("Indoor, GPS off. Pace: watch steps")
        shows("steps")
        compose.onNodeWithContentDescription("GPS: searching").assertDoesNotExist()
        compose.onNodeWithTag("run-mode").performClick()
        assertEquals(listOf(RunMode.INDOOR, RunMode.OUTDOOR), selectedModes)
        assertTrue(commands.isEmpty())
    }

    @Test
    fun `indoors the warm-up says the paired footpod is connecting, then that it gives the pace`() {
        footpodPaired = true
        runState.value = indoorWarmUp()
        show()

        sensor("Indoor, GPS off. Footpod: connecting")
        runState.value = indoorWarmUp().copy(
            activeSources = mapOf(Metric.SPEED to SourceId.ble("11:22:33:44:55:66"))
        )
        sensor("Indoor, GPS off. Pace: footpod")
        shows("footpod")
    }

    @Test
    fun `outdoors the warm-up shows no indoor pace source`() {
        footpodPaired = true
        runState.value = RunState(phase = RunPhase.PREPARING)
        show()

        sensor("GPS: off")
        compose.onNodeWithText("footpod…").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp")
    fun `the indoor pace source adds no line, so an indoor warm-up fits the small display`() {
        footpodPaired = true
        runState.value = indoorWarmUp().copy(
            activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES)
        )
        show()

        sensor("Indoor, GPS off. Footpod: connecting")
        compose.onNodeWithContentDescription("Wrist HR").assertIsDisplayed()
        shows("Start")
        shows("Back")
    }

    @Test
    @Config(qualifiers = "w227dp-h227dp")
    fun `the busiest indoor warm-up lays out exactly like the outdoor one`() {
        strapPaired = true
        footpodPaired = true
        val wrist = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES)
        runState.value = RunState(phase = RunPhase.PREPARING, activeSources = wrist)
        show()
        fun bounds(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
        val outdoor = listOf(bounds("HR strap: connecting"), bounds("Start"), bounds("Back"))

        runState.value = indoorWarmUp().copy(activeSources = wrist)
        sensor("Indoor, GPS off. Footpod: connecting")

        assertEquals(
            outdoor,
            listOf(bounds("HR strap: connecting"), bounds("Start"), bounds("Back"))
        )
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the busiest warm-up shows Start and Back on the 192 dp display (#227)`() {
        strapPaired = true
        runState.value = RunState(
            phase = RunPhase.PREPARING,
            current = CurrentValues(heartRate = HeartRate(72)),
            activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES),
            workoutSettings = WorkoutSettings(structuredWorkout = PREVIEW_WORKOUT),
            resources = ResourceState(batteryPercent = 15, availableBytes = 100_000_000)
        )
        exercise.value = ExerciseStatus(gps = Readiness.WAITING, heartRate = Readiness.READY)
        show()

        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (text in listOf(
            "Low battery: 15% or less.",
            "Workout: Threshold 3x2km",
            "HR strap: connecting",
            "Start",
            "Back",
            "Diagnostics"
        )) {
            val bounds = compose.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
                .boundsInRoot
            assertTrue("$text clipped top", bounds.top >= root.top)
            assertTrue("$text clipped bottom", bounds.bottom <= root.bottom)
        }
        click("Start")
        click("Back")
        assertEquals(listOf(ServiceCommand.START, ServiceCommand.CANCEL), commands)
    }

    private fun indoorWarmUp() = RunState(
        phase = RunPhase.PREPARING,
        workoutSettings = WorkoutSettings(runSettings = RunSettings(runMode = RunMode.INDOOR))
    )

    @Test
    fun `the warm-up says the paired strap is not streaming yet while the wrist is used`() {
        // #123: "Heart rate: ready" is the wrist; the runner could not tell the strap was in use.
        strapPaired = true
        runState.value = RunState(
            phase = RunPhase.PREPARING,
            current = CurrentValues(heartRate = HeartRate(72)),
            activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES)
        )
        exercise.value = ExerciseStatus(heartRate = Readiness.READY)
        show()

        compose.onNodeWithContentDescription("Wrist HR").assertIsDisplayed()
        shows("HR strap: connecting")

        runState.value = runState.value.copy(
            activeSources = mapOf(Metric.HEART_RATE to SourceId.ble("A0:9E:1A:D6:D2:10"))
        )
        compose.onNodeWithContentDescription("HR strap").assertIsDisplayed()
        compose.onNodeWithText("HR strap: connecting").assertDoesNotExist()
    }

    @Test
    fun `without a paired strap the warm-up shows only the heart rate source`() {
        runState.value = RunState(
            phase = RunPhase.PREPARING,
            activeSources = mapOf(Metric.HEART_RATE to SourceId.HEALTH_SERVICES)
        )
        show()
        compose.onNodeWithContentDescription("Wrist HR").assertIsDisplayed()
        compose.onNodeWithText("HR strap: connecting").assertDoesNotExist()
    }

    @Test
    fun `the run screen shows time, distance, pace and heart rate`() {
        runState.value = running()
        show()

        shows("25:00")
        shows("5.00")
        shows("5:00") // 3.333 m/s
        shows("150")
        shows("Lap 2 · 3:20")
    }

    @Test
    fun `lap and pause go to the service`() {
        runState.value = running()
        show()
        controls()
        click("Lap")
        click("Pause")
        assertEquals(listOf(ServiceCommand.LAP, ServiceCommand.PAUSE), commands)
        compose.onNodeWithContentDescription("Diagnostics").performClick()
        assertEquals(1, diagnosticsOpened)
    }

    @Test
    fun `a paused run resumes and its lap wedge does nothing`() {
        runState.value = running().copy(phase = RunPhase.PAUSED)
        show()
        shows("Paused")
        controls()
        click("Lap")
        assertEquals(emptyList<ServiceCommand>(), commands)
        click("Resume")
        assertEquals(listOf(ServiceCommand.RESUME), commands)
    }

    @Test
    fun `stop needs a confirmation and keep running sends nothing`() {
        runState.value = running()
        show()

        controls()
        click("Stop")
        shows("Stop the run?")
        assertEquals(emptyList<ServiceCommand>(), commands)

        click("Keep running")
        shows("25:00")
        controls()
        click("Stop")
        click("Stop run")
        assertEquals(listOf(ServiceCommand.STOP), commands)
    }

    @Test
    fun `only a saved indoor run of at least 500 m offers Calibrate and save (#219)`() {
        runState.value = stoppedIndoor(meters = 499.0)
        show()
        shows("Save this run?")
        compose.onNodeWithText("Calibrate & save").assertDoesNotExist()
        runState.value = stoppedIndoor(mode = RunMode.OUTDOOR)
        compose.onNodeWithText("Calibrate & save").assertDoesNotExist()
        runState.value = stoppedIndoor().copy(journalSaved = false)
        compose.onNodeWithText("Calibrate & save").assertDoesNotExist()
        runState.value = stoppedIndoor()
        shows("Calibrate & save")
    }

    @Test
    fun `Calibrate and save sets the treadmill distance with buttons and crown (#219)`() {
        runState.value = stoppedIndoor()
        show()
        click("Calibrate & save")
        shows("Treadmill distance")
        compose.onNodeWithTag("calibrate-target").assertTextEquals("5.00")
        repeat(3) { compose.onNodeWithTag("calibrate-plus").performClick() }
        compose.onNodeWithTag("calibrate-minus").performClick()
        compose.onNodeWithTag("calibrate-target").assertTextEquals("5.02")
        // The crown: 24 px a step.
        compose.onNodeWithTag("calibrate-run").performRotaryScrollInput {
            rotateToScrollVertically(24f * 10)
        }
        compose.onNodeWithTag("calibrate-target").assertTextEquals("5.12")
        compose.onNodeWithTag("calibrate-warning").assertDoesNotExist()
        compose.onNodeWithTag("calibrate-save").performClick()

        assertEquals(listOf(RunId("indoor-run") to Distance(5_120.0)), calibrations)
        // The calibration sends the run itself, after it is in the journal.
        assertEquals(0, savedCount)
        shows("Run done")
        shows("5.12")
    }

    @Test
    fun `a change over 20 percent warns, and Cancel goes back to the choice (#219)`() {
        runState.value = stoppedIndoor()
        show()
        click("Calibrate & save")
        compose.onNodeWithTag("calibrate-run").performRotaryScrollInput {
            rotateToScrollVertically(24f * 101)
        }
        compose.onNodeWithTag("calibrate-target").assertTextEquals("6.01")
        compose.onNodeWithTag("calibrate-warning").assertIsDisplayed()
        // Never beyond one and a half times the recorded distance.
        compose.onNodeWithTag("calibrate-run").performRotaryScrollInput {
            rotateToScrollVertically(24f * 1000)
        }
        compose.onNodeWithTag("calibrate-target").assertTextEquals("7.50")
        click("Cancel")
        shows("Save this run?")
        assertEquals(emptyList<Pair<RunId, Distance>>(), calibrations)
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the calibration choice and picker fit the round screen without scrolling (#219)`() {
        runState.value = stoppedIndoor()
        show()
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        compose.onNodeWithText("Calibrate & save")
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        compose.onNodeWithTag("calibrate-run").performRotaryScrollInput {
            rotateToScrollVertically(24f * 150)
        }
        compose.onNodeWithTag("calibrate-warning").assertIsDisplayed()
        compose.onNodeWithTag("calibrate-plus").assertIsDisplayed()
        compose.onNodeWithTag("calibrate-minus").assertIsDisplayed()
        compose.onNodeWithTag("calibrate-save").assertIsDisplayed()
        shows("Cancel")
    }

    @Test
    fun `the summary shows the totals and whether the run was saved`() {
        runState.value = running().copy(phase = RunPhase.STOPPED, journalSaved = true)
        show()

        shows("Save this run?")
        click("Save")
        assertEquals(1, savedCount)

        shows("Run done")
        shows("25:00")
        shows("5.00")
        shows("5:00") // 5 km in 25 min
        shows("148")
        shows("2 laps")
        shows("Saved")
        assertEquals(emptyList<ServiceCommand>(), commands)
        click("Done")
        // #213: only leaving the summary lets the service reset the stopped run.
        assertEquals(listOf(ServiceCommand.DISMISS), commands)
        shows("Free run")
        click("History")
        assertEquals(1, historyOpened)
    }

    @Test
    fun `Save sends the run id for review and the summary mentions its GPS suggestion (#220)`() {
        val id = RunId("run-gps")
        val footpod = SourceId.ble("11:22:33:44:55:66").value
        val watch = SourceId.HEALTH_SERVICES.value
        calibrationAdvice = CalibrationAdvice()
            .with(CalibrationSuggestion(footpod, 1.042, id.value, 5210.0, 5000.0))
            .with(CalibrationSuggestion(watch, 1.03, "older-run", 5150.0, 5000.0))
        runState.value = running().copy(
            phase = RunPhase.STOPPED,
            journalSaved = true,
            run = Run(id, listOf(RunEvent.Started(Timestamp(0, 0))))
        )
        show()

        click("Save")

        assertEquals(listOf<RunId?>(id), savedRuns)
        shows("GPS suggests foot sensor ×1.042 · Sensors")
        // Only this run's suggestion, and nothing to answer: Done still just closes the summary.
        compose.onNodeWithText("GPS suggests indoor", substring = true).assertDoesNotExist()
        click("Done")
        assertEquals(listOf(ServiceCommand.DISMISS), commands)
    }

    @Test
    fun `discard asks for a second confirmation and keep returns to save or discard`() {
        val time = Timestamp(0, 0)
        runState.value = running().copy(
            phase = RunPhase.STOPPED,
            run = Run(
                RunId("run-to-keep"),
                listOf(RunEvent.Started(time), RunEvent.Stopped(time, StopReason.USER))
            ),
            journalSaved = true
        )
        show()

        shows("Save this run?")
        click("Discard")
        shows("Discard run permanently?")
        assertEquals(emptyList<RunId>(), discardedRuns)

        click("Keep")
        shows("Save this run?")
        assertEquals(emptyList<RunId>(), discardedRuns)
        assertEquals(emptyList<ServiceCommand>(), commands)
    }

    @Test
    fun `confirming discard deletes the run and returns home without showing summary`() {
        val time = Timestamp(0, 0)
        val id = RunId("run-to-discard")
        runState.value = running().copy(
            phase = RunPhase.STOPPED,
            run = Run(id, listOf(RunEvent.Started(time), RunEvent.Stopped(time, StopReason.USER))),
            journalSaved = true
        )
        show()

        click("Discard")
        shows("Discard run permanently?")
        click("Discard")

        assertEquals(listOf(id), discardedRuns)
        assertEquals(listOf(ServiceCommand.DISMISS), commands)
        assertEquals(0, savedCount)
        shows("Free run")
        compose.onNodeWithText("Run done").assertDoesNotExist()
    }

    @Test
    fun `automatic stop skips save or discard and shows summary directly`() {
        val time = Timestamp(0, 0)
        runState.value = running().copy(
            phase = RunPhase.STOPPED,
            run = Run(
                RunId("auto-stop"),
                listOf(RunEvent.Started(time), RunEvent.Stopped(time, StopReason.LOW_BATTERY))
            ),
            journalSaved = true
        )
        show()

        shows("Run done")
        shows("Run stopped automatically: battery at 3% or less.")
        compose.onNodeWithText("Save this run?").assertDoesNotExist()
    }

    @Test
    fun `a failed journal is never shown as saved`() {
        runState.value = running().copy(phase = RunPhase.STOPPED, journalFailed = true)
        show()
        shows("Not saved: the run could not be written to the watch storage.")
        compose.onNodeWithText("Saved").assertDoesNotExist()
    }

    @Test
    fun `a failed journal during the warm-up explains why start could not save`() {
        runState.value = RunState(phase = RunPhase.PREPARING, journalFailed = true)
        show()
        shows("Not saved: the run could not be written to the watch storage.")
    }

    @Test
    fun `resource warnings remain visible during a paused run and clear on recovery`() {
        runState.value = running().copy(resources = ResourceState(15, 49_999_999))
        show()
        shows("Low battery: 15% or less.")
        shows("Low storage: less than 50 MB free.")
        runState.value = runState.value.copy(phase = RunPhase.PAUSED)
        shows("Low battery: 15% or less.")
        shows("Low storage: less than 50 MB free.")
        runState.value = runState.value.copy(resources = ResourceState(16, 50_000_000))
        compose.onNodeWithText("Low battery: 15% or less.").assertDoesNotExist()
        compose.onNodeWithText("Low storage: less than 50 MB free.").assertDoesNotExist()
    }

    @Test
    fun `warm-up explains critical resources that reject start`() {
        runState.value = RunState(
            phase = RunPhase.PREPARING,
            resources = ResourceState(3, 0)
        )
        show()
        shows("Cannot start: charge the watch above 3%.")
        shows("Cannot start: free some watch storage.")
    }

    @Test
    fun `an automatic stop explains its reason without claiming a failed save`() {
        val time = Timestamp(0, 0)
        runState.value = RunState(
            phase = RunPhase.STOPPED,
            run = Run(
                RunId("resource-stop"),
                listOf(RunEvent.Started(time), RunEvent.Stopped(time, StopReason.LOW_BATTERY))
            ),
            journalFailed = true
        )
        show()
        shows("Run stopped automatically: battery at 3% or less.")
        shows("Not saved: the run could not be written to the watch storage.")
        compose.onNodeWithText("Saved").assertDoesNotExist()
    }

    private fun stoppedIndoor(meters: Double = 5_000.0, mode: RunMode = RunMode.INDOOR): RunState {
        val time = Timestamp(0, 0)
        val base = running()
        return base.copy(
            phase = RunPhase.STOPPED,
            run = Run(
                RunId("indoor-run"),
                listOf(RunEvent.Started(time), RunEvent.Stopped(time, StopReason.USER))
            ),
            totals = base.totals.copy(distance = Distance(meters)),
            workoutSettings = WorkoutSettings(runSettings = RunSettings(runMode = mode)),
            journalSaved = true
        )
    }

    private fun running(): RunState {
        val start = Timestamp(0, 0)
        val totals = Totals(
            elapsed = 1500.seconds,
            timer = 1500.seconds,
            distance = Distance(5_000.0),
            averageHeartRate = HeartRate(148)
        )
        return RunState(
            phase = RunPhase.RUNNING,
            totals = totals,
            laps = listOf(
                LapTotals(Lap(0, start, start, LapTrigger.MANUAL), totals),
                LapTotals(Lap(1, start), Totals(timer = 200.seconds))
            ),
            current = CurrentValues(heartRate = HeartRate(150), speed = Speed(1000.0 / 300.0))
        )
    }
}
