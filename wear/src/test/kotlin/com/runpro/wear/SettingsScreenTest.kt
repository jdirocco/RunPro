package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performRotaryScrollInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.wear.compose.material3.MaterialTheme
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.CalibrationSuggestion
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w227dp-h227dp")
class SettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val watchSuggestion = CalibrationSuggestion(
        SourceId.HEALTH_SERVICES.value,
        1.035,
        "run-indoor",
        5175.0,
        5000.0
    )

    @Test
    fun `the default run mode toggles between outdoor and indoor (#218)`() {
        var settings by mutableStateOf(RunSettings())
        compose.setContent { SettingsScreen(settings, { settings = it }, {}) }
        compose.browseTo("Run mode: Outdoor (GPS)").performClick()
        assertEquals(RunMode.INDOOR, settings.runMode)
        compose.browseTo("Run mode: Indoor (treadmill)").performClick()
        assertEquals(RunMode.OUTDOOR, settings.runMode)
    }

    @Test
    fun `the watch's indoor calibration can be viewed, edited and reset (#219)`() {
        var settings by mutableStateOf(RunSettings())
        compose.setContent { SettingsScreen(settings, { settings = it }, {}) }
        compose.browseTo("Indoor calibration: ×1.000").performClick()
        compose.browseTo("Decrease −").performClick()
        compose.browseTo("Save").performClick()
        assertEquals(0.995, settings.calibration.factorOf(SourceId.HEALTH_SERVICES), 1e-9)
        compose.browseTo("Indoor calibration: ×0.995").performClick()
        compose.browseTo("Increase +").performClick()
        compose.browseTo("Cancel").performClick()
        assertEquals(0.995, settings.calibration.factorOf(SourceId.HEALTH_SERVICES), 1e-9)
        compose.browseTo("Indoor calibration: ×0.995").performClick()
        compose.browseTo("Reset ×1.000").performClick()
        assertEquals(DistanceCalibration(), settings.calibration)
    }

    @Test
    fun `a GPS suggestion for the indoor calibration is applied or dismissed (#220)`() {
        var settings by mutableStateOf(RunSettings())
        var advice by mutableStateOf(CalibrationAdvice().with(watchSuggestion))
        compose.setContent {
            SettingsScreen(
                settings,
                { settings = it },
                {},
                advice = advice,
                updateAdvice = { advice = it }
            )
        }
        compose.browseTo("GPS suggests a new indoor calibration", substring = true)
        compose.browseTo("Indoor calibration: ×1.000 · GPS ×1.035").performClick()
        compose.browseTo(
            "A run with good GPS measured 5.17 km where this source measured 5.00 km",
            substring = true
        )
        compose.browseTo("Dismiss GPS").performClick()
        assertNull(advice.suggestionFor(SourceId.HEALTH_SERVICES))
        assertEquals(DistanceCalibration(), settings.calibration)
        compose.browseTo("Cancel").performClick()
        compose.browseTo("Indoor calibration: ×1.000").assertIsDisplayed()

        advice = CalibrationAdvice().with(watchSuggestion)
        compose.browseTo("Indoor calibration: ×1.000 · GPS ×1.035").performClick()
        compose.browseTo("Apply GPS ×1.035").performClick()
        assertEquals(1.035, settings.calibration.factorOf(SourceId.HEALTH_SERVICES), 1e-9)
        assertNull(advice.suggestionFor(SourceId.HEALTH_SERVICES))
        compose.browseTo("Indoor calibration: ×1.035").assertIsDisplayed()
    }

    @Test
    fun `preferences toggle and profile editing saves or cancels explicitly`() {
        var settings by mutableStateOf(RunSettings())
        compose.setContent { SettingsScreen(settings, { settings = it }, {}) }
        compose.browseTo("Units: Metric").performClick()
        assertEquals(DisplayUnits.IMPERIAL, settings.units)
        compose.browseTo("Auto-pause: Off").performClick()
        compose.browseTo("Debug trace: Off").performClick()
        compose.browseTo("Start countdown: Off").performClick()
        assertEquals(
            RunSettings(
                DisplayUnits.IMPERIAL,
                autoPause = true,
                countdownSeconds = 3,
                debugTrace = true
            ),
            settings
        )
        compose.browseTo("Max HR: Not set").performClick()
        compose.browseTo("Increase +").performClick()
        compose.browseTo("Save").performClick()
        assertEquals(191, settings.profile.maxHeartRate)
        compose.browseTo("Weight: Not set").performClick()
        compose.browseTo("Increase +").performClick()
        compose.browseTo("Cancel").performClick()
        assertNull(settings.profile.weightKg)
        compose.browseTo("Max HR: 191").performClick()
        compose.browseTo("Clear value").performClick()
        compose.browseTo("Max HR: Not set").assertIsDisplayed()
    }

    @Test
    fun `settings exposes a vertical list with reachable diagnostics and close`() {
        var diagnostics = 0
        var closes = 0
        compose.setContent {
            SettingsScreen(RunSettings(), {}, { closes++ }, { diagnostics++ })
        }
        compose.onNodeWithTag("next-page").assertDoesNotExist()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Diagnostics"))
        compose.onNodeWithText("Diagnostics").assertIsDisplayed().performClick()
        compose.browseTo("Back").performClick()
        assertEquals(1, diagnostics)
        assertEquals(1, closes)
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `settings list scrolls by bezel and touch in both themes`() {
        var settings by mutableStateOf(RunSettings())
        compose.setContent { SettingsScreen(settings, { settings = it }, {}) }
        val list = compose.onNode(hasScrollAction())
        fun position() =
            list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        DisplayTheme.entries.forEach { theme ->
            compose.runOnIdle { settings = settings.copy(theme = theme) }
            compose.browseTo("Theme: " + if (theme == DisplayTheme.DARK) "Dark" else "Light")
            val beforeRotary = position()
            compose.onNodeWithTag("scrolling-list").performRotaryScrollInput {
                rotateToScrollVertically(100f)
            }
            compose.waitForIdle()
            assertTrue("Bezel scroll in $theme", position() > beforeRotary)
            val beforeTouch = position()
            list.performTouchInput { swipeUp() }
            compose.waitForIdle()
            assertTrue("Touch scroll in $theme", position() > beforeTouch)
            compose.browseTo("Diagnostics").assertIsDisplayed()
        }
    }

    @Test
    fun `theme setting toggles between dark and light`() {
        var settings by mutableStateOf(RunSettings())
        compose.setContent { SettingsScreen(settings, { settings = it }, {}) }
        compose.browseTo("Theme: Dark").assertIsDisplayed().performClick()
        assertEquals(DisplayTheme.LIGHT, settings.theme)
        compose.browseTo("Theme: Light").assertIsDisplayed().performClick()
        assertEquals(DisplayTheme.DARK, settings.theme)
    }

    @Test
    fun `keep screen on setting toggles on and off`() {
        var settings by mutableStateOf(RunSettings())
        compose.setContent { SettingsScreen(settings, { settings = it }, {}) }
        compose.browseTo("Keep screen on: Off").assertIsDisplayed().performClick()
        assertTrue(settings.keepScreenOn)
        compose.browseTo("Keep screen on: On").assertIsDisplayed().performClick()
        assertEquals(false, settings.keepScreenOn)
    }

    @Test
    fun `countdown starts exactly once after expiry and can be cancelled`() {
        var starts = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { MaterialTheme { StartCountdown(3) { starts++ } } }
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        compose.browseTo("Start").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(1100)
        compose.waitForIdle()
        assertEquals(0, starts)
        compose.browseTo("Starting in 2 · Cancel").performClick()
        compose.mainClock.advanceTimeBy(5000)
        assertEquals(0, starts)
        compose.browseTo("Start").performClick()
        repeat(4) { compose.mainClock.advanceTimeBy(1100) }
        assertEquals(1, starts)
        compose.mainClock.advanceTimeBy(5000)
        assertEquals(1, starts)
    }
}
