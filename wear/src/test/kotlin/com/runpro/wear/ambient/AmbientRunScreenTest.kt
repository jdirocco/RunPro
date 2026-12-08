package com.runpro.wear.ambient

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Metric
import com.runpro.core.model.RunSettings
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.CurrentValues
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.SensorStatistics
import com.runpro.core.recording.Totals
import com.runpro.wear.theme.RunProTheme
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class AmbientRunScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private fun running(timerSeconds: Int, meters: Double = 0.0, bpm: Int? = null) = RunState(
        phase = RunPhase.RUNNING,
        totals = Totals(
            elapsed = timerSeconds.seconds,
            timer = timerSeconds.seconds,
            distance = Distance(meters)
        ),
        current = CurrentValues(heartRate = bpm?.let { HeartRate(it) })
    )

    @Test
    fun `the always-on screen shows minutes and the main values without any control`() {
        compose.setContent {
            AmbientRunScreen(running(65 * 60 + 42, 10_456.0, 152), AmbientDisplay())
        }

        compose.onNodeWithText("Recording").assertIsDisplayed()
        compose.onNodeWithText("1:05").assertIsDisplayed()
        compose.onNodeWithText("h:min").assertIsDisplayed()
        compose.onNodeWithText("10.45 km").assertIsDisplayed()
        compose.onNodeWithText("152 bpm").assertIsDisplayed()
        compose.onNodeWithText("-- min/km").assertIsDisplayed()
        // Nothing to tap: a tap only wakes the watch into the normal run screen.
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun `a stopped run shows its summary dimmed - averages, not the last live values (#213)`() {
        val stopped = running(50 * 60, 10_000.0, 171).copy(
            phase = RunPhase.STOPPED,
            totals = Totals(
                elapsed = 50.minutes,
                timer = 50.minutes,
                distance = Distance(10_000.0),
                statistics = mapOf(Metric.HEART_RATE to SensorStatistics(average = 148.0))
            )
        )
        compose.setContent { AmbientRunScreen(stopped, AmbientDisplay()) }

        compose.onNodeWithText("Stopped").assertIsDisplayed()
        compose.onNodeWithText("0:50").assertIsDisplayed()
        compose.onNodeWithText("10.00 km").assertIsDisplayed()
        compose.onNodeWithText("5:00 min/km").assertIsDisplayed()
        compose.onNodeWithText("148 bpm").assertIsDisplayed()
        compose.onNodeWithText("171 bpm").assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun `the always-on screen redraws at most every ten seconds, not with every state`() {
        val clock = AtomicLong(0)
        val flow = MutableStateFlow(running(0))
        compose.setContent { AmbientRunHost(flow, AmbientDisplay(), nowNanos = clock::get) }
        compose.onNodeWithText("0.00 km").assertIsDisplayed()

        (1..9).forEach { second ->
            clock.set(second.seconds.inWholeNanoseconds)
            flow.value = running(second, meters = second * 3.0)
            compose.waitForIdle()
        }
        compose.onNodeWithText("0.00 km").assertIsDisplayed()

        clock.set(10.seconds.inWholeNanoseconds)
        flow.value = running(10, meters = 30.0)
        compose.onNodeWithText("0.03 km").assertIsDisplayed()
    }

    @Test
    fun `a pause shows at once, and so does the system's ambient update`() {
        val clock = AtomicLong(0)
        val flow = MutableStateFlow(running(0))
        var display by mutableStateOf(AmbientDisplay())
        compose.setContent { AmbientRunHost(flow, display, nowNanos = clock::get) }

        clock.set(2.seconds.inWholeNanoseconds)
        flow.value = running(2).copy(phase = RunPhase.PAUSED)
        compose.onNodeWithText("Paused").assertIsDisplayed()

        clock.set(3.seconds.inWholeNanoseconds)
        flow.value = running(3, meters = 20.0).copy(phase = RunPhase.PAUSED)
        compose.waitForIdle()
        compose.onNodeWithText("0.00 km").assertIsDisplayed()
        display = display.copy(updates = 1)
        compose.onNodeWithText("0.02 km").assertIsDisplayed()
    }

    @Test
    fun `burn-in protection moves the content at each ambient update, otherwise it stays`() {
        assertEquals(0 to 0, burnInShift(AmbientDisplay(burnInProtection = false, updates = 3)))
        val shifts = (0..5).map {
            burnInShift(AmbientDisplay(burnInProtection = true, updates = it))
        }
        assertEquals(0 to 0, shifts[0])
        assertEquals(shifts[0], shifts[5])
        assertEquals(5, shifts.take(5).toSet().size)
        shifts.forEach { (x, y) -> assert(kotlin.math.abs(x) <= 4 && kotlin.math.abs(y) <= 4) }
    }

    @Test
    fun `the ambient clock has hours and minutes only`() {
        assertEquals("0:00", ambientClock(59.seconds))
        assertEquals("0:23", ambientClock(23.minutes + 40.seconds))
        assertEquals("2:01", ambientClock(121.minutes))
    }

    @Test
    fun `low-bit screens are drawn too`() {
        compose.setContent { AmbientRunScreen(running(60), AmbientDisplay(lowBit = true)) }
        compose.onNodeWithTag(AMBIENT_TAG).assertIsDisplayed()
        compose.onNodeWithText("0:01").assertIsDisplayed()
    }

    @Test
    fun `ambient mode stays dark even when interactive light theme is selected`() {
        val lightRun = running(120, 2_000.0, 145).copy(
            workoutSettings = WorkoutSettings(runSettings = RunSettings(theme = DisplayTheme.LIGHT))
        )
        var observedTheme: DisplayTheme? = null
        compose.setContent {
            RunProTheme(DisplayTheme.LIGHT) {
                AmbientRunScreen(lightRun, AmbientDisplay())
                observedTheme = RunProTheme.displayTheme
            }
        }
        assertEquals(DisplayTheme.LIGHT, observedTheme)
        compose.onNodeWithTag(AMBIENT_TAG).assertIsDisplayed()
        compose.onNodeWithText("0:02").assertIsDisplayed()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }
}
