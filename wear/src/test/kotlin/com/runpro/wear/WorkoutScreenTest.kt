package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material3.MaterialTheme
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.DistanceUnit
import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.Lap
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.LapTotals
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.core.recording.Totals
import com.runpro.core.recording.imu.ImuMode
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class WorkoutScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `pre-run auto lap cycles from the default kilometer to two kilometers`() {
        var settings by mutableStateOf(WorkoutSettings())
        compose.setContent {
            MaterialTheme {
                ScalingLazyColumn { item { AutoLapButton(settings) { settings = it } } }
            }
        }
        compose.onNodeWithText("Auto lap: 1000 m").performClick()
        compose.onNodeWithText("Auto lap: 2000 m").assertIsDisplayed()
    }

    @Test
    fun `the IMU setting cycles accelerometer, accelerometer and gyroscope, off`() {
        var mode by mutableStateOf(ImuMode.ACCELEROMETER)
        compose.setContent {
            MaterialTheme {
                ScalingLazyColumn { item { ImuButton(mode) { mode = it } } }
            }
        }
        compose.onNodeWithText("IMU: accelerometer").performClick()
        compose.onNodeWithText("IMU: accel + gyro").performClick()
        compose.onNodeWithText("IMU: Off").performClick()
        compose.onNodeWithText("IMU: accelerometer").assertIsDisplayed()
    }

    @Test
    fun `lap popup shows time, distance, pace, min hr, avg hr and dismisses after 5s`() {
        val machine = RecordingStateMachine()
        machine.handle(EngineInput.Prepare(at(0)))
        machine.handle(EngineInput.Start(at(0)))
        machine.handle(distance(0, 0.0))
        machine.handle(hr(0, 142))
        machine.handle(hr(150, 160))
        var state by mutableStateOf(machine.state)
        compose.setContent { MaterialTheme { LapSummaryPopup(state) } }
        compose.onNodeWithTag("lap-popup").assertDoesNotExist()

        machine.handle(distance(300, 1000.0))
        state = machine.state
        compose.onNodeWithTag("lap-popup").assertIsDisplayed()
        compose.onNodeWithText("Lap 1", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("lap-summary-time", useUnmergedTree = true)
            .assertTextEquals("5:00")
        assertMetric(
            "lap-summary-distance",
            displayDistance(Distance(1000.0), DistanceUnit.KILOMETER),
            "km"
        )
        assertMetric("lap-summary-pace", "5:00", "min/km")
        assertMetric("lap-summary-min-hr", "142", "Min HR")
        assertMetric("lap-summary-avg-hr", "151", "Avg HR")

        machine.handle(EngineInput.Tick(at(304)))
        state = machine.state
        compose.onNodeWithTag("lap-popup").assertIsDisplayed()

        machine.handle(EngineInput.Tick(at(305)))
        state = machine.state
        compose.onNodeWithTag("lap-popup").assertDoesNotExist()
    }

    @Test
    fun `lap popup shows dashes without heart rate and honours imperial units`() {
        val start = at(0)
        val lap = LapTotals(
            Lap(1, start, start + 300.seconds, LapTrigger.MANUAL),
            Totals(timer = 300.seconds, distance = Distance(1609.344))
        )
        compose.setContent {
            MaterialTheme {
                LapSummaryOverlayCard(
                    lap = lap,
                    units = DisplayUnits.IMPERIAL,
                    onDismiss = {}
                )
            }
        }
        compose.onNodeWithText("Lap 2", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("lap-summary-time", useUnmergedTree = true)
            .assertTextEquals("5:00")
        assertMetric(
            "lap-summary-distance",
            displayDistance(Distance(1609.344), DistanceUnit.MILE),
            "mi"
        )
        assertMetric("lap-summary-pace", "5:00", "min/mi")
        assertMetric("lap-summary-min-hr", NO_VALUE, "Min HR")
        assertMetric("lap-summary-avg-hr", NO_VALUE, "Avg HR")
    }

    @Test
    fun `tapping the lap popup dismisses it`() {
        val machine = RecordingStateMachine()
        machine.handle(EngineInput.Prepare(at(0)))
        machine.handle(EngineInput.Start(at(0)))
        machine.handle(distance(0, 0.0))
        machine.handle(distance(10, 1000.0))
        compose.setContent { MaterialTheme { LapSummaryPopup(machine.state) } }
        compose.onNodeWithTag("lap-popup").performClick()
        compose.onNodeWithTag("lap-popup").assertDoesNotExist()
    }

    private fun assertMetric(tag: String, value: String, label: String) {
        compose.onNodeWithTag(tag, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText(value)))
            .assert(hasAnyDescendant(hasText(label)))
    }

    private fun distance(seconds: Int, meters: Double) = EngineInput.SampleReceived(
        DistanceSample(at(seconds), SourceId.HEALTH_SERVICES, Distance(meters))
    )

    private fun hr(seconds: Int, bpm: Int) = EngineInput.SampleReceived(
        HeartRateSample(at(seconds), SourceId.HEALTH_SERVICES, HeartRate(bpm))
    )

    private fun at(seconds: Int) = Timestamp(seconds * 1_000_000_000L, seconds * 1000L)
}
