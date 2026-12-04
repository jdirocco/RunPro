package com.runpro.wear.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Pace
import com.runpro.core.model.RunSettings
import com.runpro.core.model.Speed
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.CurrentValues
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.Totals
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.service.ServicePermissions
import com.runpro.wear.DataField
import com.runpro.wear.DataGrid
import com.runpro.wear.DataPage
import com.runpro.wear.DataScreens
import com.runpro.wear.PreviewAlertOverlay
import com.runpro.wear.PreviewDataLayout
import com.runpro.wear.PreviewLapOverlay
import com.runpro.wear.PreviewPausedControls
import com.runpro.wear.PreviewStopConfirmation
import com.runpro.wear.RunProScreen
import com.runpro.wear.SetupActions
import com.runpro.wear.SetupState
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.minutes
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

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class RunProThemeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `dark and light palettes meet WCAG AAA for primary values and AA for labels and zones`() {
        assertEquals(Color.Black, RunProDarkColorScheme.background)
        assertEquals(Color.White, RunProLightColorScheme.background)
        assertThemeContrast("dark", RunProDarkColorScheme, RunProDarkPalette)
        assertThemeContrast("light", RunProLightColorScheme, RunProLightPalette)
    }

    private fun assertThemeContrast(name: String, scheme: ColorScheme, palette: RunProPalette) {
        val primaryPairs = listOf(
            "onBackground/background" to (scheme.onBackground to scheme.background),
            "onSurface/surfaceContainer" to (scheme.onSurface to scheme.surfaceContainer),
            "onSurface/surfaceContainerHigh" to (scheme.onSurface to scheme.surfaceContainerHigh),
            "onPrimary/primary" to (scheme.onPrimary to scheme.primary),
            "onError/error" to (scheme.onError to scheme.error),
            "onWarningContainer/warningContainer" to
                (palette.onWarningContainer to palette.warningContainer),
            "onDangerContainer/dangerContainer" to
                (palette.onDangerContainer to palette.dangerContainer),
            "onInfoContainer/infoContainer" to (palette.onInfoContainer to palette.infoContainer),
            "onBackground/previousLapContainer" to
                (scheme.onBackground to palette.previousLapContainer),
            "onPreviousLapContainer/previousLapContainer" to
                (palette.onPreviousLapContainer to palette.previousLapContainer)
        )
        primaryPairs.forEach { (label, pair) ->
            assertContrastAtLeast("$name $label", pair.first, pair.second, 7.0)
        }
        val labelAndAccentPairs = listOf(
            "labelMuted/background" to (palette.labelMuted to scheme.background),
            "onSurfaceVariant/surfaceContainer" to
                (scheme.onSurfaceVariant to scheme.surfaceContainer),
            "positive/background" to (palette.positive to scheme.background),
            "warning/background" to (palette.warning to scheme.background),
            "danger/background" to (palette.danger to scheme.background),
            "info/background" to (palette.info to scheme.background)
        )
        labelAndAccentPairs.forEach { (label, pair) ->
            assertContrastAtLeast("$name $label", pair.first, pair.second, 4.5)
        }
        assertEquals(5, palette.zones.size)
        palette.zones.forEachIndexed { index, color ->
            assertContrastAtLeast(
                "$name zone ${index + 1}/background",
                color,
                scheme.background,
                4.5
            )
        }
        for (i in palette.zones.indices) {
            for (j in i + 1 until palette.zones.size) {
                val dist = rgbDistance(palette.zones[i], palette.zones[j])
                assertTrue(
                    "$name zones ${i + 1} and ${j + 1} must stay distinct (dist=$dist)",
                    dist >= 0.25
                )
            }
        }
    }

    @Test
    fun `scope containers stay separated with a dedicated violet previous lap in both themes`() {
        listOf(
            Triple("dark", RunProDarkColorScheme, RunProDarkPalette),
            Triple("light", RunProLightColorScheme, RunProLightPalette)
        ).forEach { (name, scheme, palette) ->
            val previous = palette.previousLapContainer
            assertTrue("$name previous lap must stay violet", previous.blue > previous.red)
            assertTrue("$name previous lap must stay violet", previous.red > previous.green)
            val backgrounds = listOf(
                scheme.background,
                palette.infoContainer,
                previous,
                palette.warningContainer
            )
            backgrounds.forEachIndexed { index, color ->
                backgrounds.drop(index + 1).forEach { other ->
                    val distance = rgbDistance(color, other)
                    assertTrue("$name scope RGB separation $distance", distance >= 0.1)
                }
            }
        }
    }

    @Test
    fun `tabular figures keep timer and pace bounds fixed across narrow and wide digits`() {
        val screens = DataScreens(listOf(listOf(DataField.TIME, DataField.CURRENT_PACE)))
        var state by mutableStateOf(
            RunState(
                phase = RunPhase.RUNNING,
                totals = Totals(timer = 1.minutes + 11.seconds),
                current = CurrentValues(speed = Speed(1000.0 / 251.0)) // 4:11 /km
            )
        )
        compose.setContent {
            RunProTheme(DisplayTheme.DARK) {
                DataPage(state, screens)
            }
        }
        compose.onNodeWithText("1:11").assertIsDisplayed()
        compose.onNodeWithText("4:11").assertIsDisplayed()
        val narrowTimeBounds = compose.onNodeWithTag("data-value-TIME").getUnclippedBoundsInRoot()
        val narrowPaceBounds =
            compose.onNodeWithTag("data-value-CURRENT_PACE").getUnclippedBoundsInRoot()

        state = state.copy(
            totals = Totals(timer = 8.minutes + 58.seconds), // 8:58 (wide digits)
            current = CurrentValues(speed = Speed(1000.0 / 478.0)) // 7:58 /km
        )
        compose.onNodeWithText("8:58").assertIsDisplayed()
        compose.onNodeWithText("7:58").assertIsDisplayed()
        val wideTimeBounds = compose.onNodeWithTag("data-value-TIME").getUnclippedBoundsInRoot()
        val widePaceBounds =
            compose.onNodeWithTag("data-value-CURRENT_PACE").getUnclippedBoundsInRoot()

        assertTrue(
            "Timer width jittered: 1:11=${narrowTimeBounds.width} vs 8:58=${wideTimeBounds.width}",
            abs((wideTimeBounds.width - narrowTimeBounds.width).value) <= 0.5f
        )
        assertTrue(
            "Pace width jittered: 4:11=${narrowPaceBounds.width} vs 8:58=${widePaceBounds.width}",
            abs((widePaceBounds.width - narrowPaceBounds.width).value) <= 0.5f
        )
    }

    @Test
    fun `tabular metric value style has identical bounds for 1-11 and 8-88`() {
        var text by mutableStateOf("1:11")
        compose.setContent {
            RunProTheme(DisplayTheme.LIGHT) {
                Text(
                    text = text,
                    style = metricValueStyle(34),
                    modifier = Modifier.testTag("tabular-probe")
                )
            }
        }
        compose.onNodeWithText("1:11").assertIsDisplayed()
        val b111 = compose.onNodeWithTag("tabular-probe").getUnclippedBoundsInRoot()
        text = "8:88"
        compose.onNodeWithText("8:88").assertIsDisplayed()
        val b888 = compose.onNodeWithTag("tabular-probe").getUnclippedBoundsInRoot()
        assertTrue(
            "Tabular 1:11 (${b111.width}) and 8:88 (${b888.width}) must share the same width",
            abs((b888.width - b111.width).value) <= 0.5f
        )
    }

    @Test
    fun `six fields fit cleanly on a 192dp round watch in both dark and light themes`() {
        val sixFields = listOf(
            DataField.TIME,
            DataField.DISTANCE,
            DataField.CURRENT_PACE,
            DataField.HEART_RATE,
            DataField.CADENCE,
            DataField.POWER
        )
        val state = RunState(
            phase = RunPhase.RUNNING,
            totals = Totals(timer = 34.minutes + 18.seconds),
            current = CurrentValues(heartRate = HeartRate(162), speed = Speed(1000.0 / 285.0)),
            workoutSettings = WorkoutSettings(
                runSettings = RunSettings(
                    profile = UserProfile(maxHeartRate = 190, thresholdPace = Pace(270.0))
                )
            )
        )
        var theme by mutableStateOf(DisplayTheme.DARK)
        compose.setContent {
            RunProTheme(theme) {
                RunProScaffold {
                    DataGrid(sixFields, state)
                }
            }
        }
        DisplayTheme.entries.forEach { current ->
            theme = current
            sixFields.forEach { field ->
                compose.onNodeWithTag("data-value-${field.name}").assertIsDisplayed()
            }
            compose.onNodeWithTag("zone-bar-HEART_RATE").assertIsDisplayed()
            compose.onNodeWithTag("zone-bar-CURRENT_PACE").assertIsDisplayed()
        }
    }

    @Test
    fun `zone indicator bars stay hidden when profile zones are not configured`() {
        val state = RunState(
            phase = RunPhase.RUNNING,
            current = CurrentValues(heartRate = HeartRate(150), speed = Speed(1000.0 / 300.0))
        )
        compose.setContent {
            RunProTheme(DisplayTheme.DARK) {
                DataGrid(listOf(DataField.HEART_RATE, DataField.CURRENT_PACE), state)
            }
        }
        compose.onNodeWithTag("zone-bar-HEART_RATE").assertDoesNotExist()
        compose.onNodeWithTag("zone-bar-CURRENT_PACE").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w227dp-h1200dp")
    fun `essential run controls are three large wedges that never overlap`() {
        val setup = SetupState(
            ServicePermissions.readiness(emptySet()),
            emptyList(),
            false,
            workoutSettings = WorkoutSettings(runSettings = RunSettings(theme = DisplayTheme.LIGHT))
        )
        compose.setContent {
            RunProScreen(
                setup = setup,
                runState = MutableStateFlow(RunState(phase = RunPhase.RUNNING)),
                exercise = MutableStateFlow(ExerciseStatus()),
                actions = SetupActions({}, {}, {}, {}, {})
            )
        }
        compose.onNodeWithTag("data-page").performTouchInput { swipeUp() }
        val bounds = listOf("control-pause", "control-stop", "control-lap").map {
            compose.onNodeWithTag(it).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        }
        // Wedge labels sit in different thirds of the circle: no two targets touch.
        bounds.forEachIndexed { i, one ->
            bounds.drop(i + 1).forEach { other ->
                val apart = one.bottom <= other.top || other.bottom <= one.top ||
                    one.right <= other.left || other.right <= one.left
                assertTrue("Controls must not overlap: $one / $other", apart)
            }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w227dp-h1200dp")
    fun `stop confirmation actions meet 48dp touch targets and are spaced apart`() {
        compose.setContent { PreviewStopConfirmation(DisplayTheme.DARK) }
        val keep = compose.onNodeWithTag("confirm-keep-running").assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        val confirm = compose.onNodeWithTag("confirm-stop-save").assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Gap between Keep running and Stop and save must prevent stray taps",
            confirm.top - keep.bottom >= 8.dp
        )
    }

    @Test
    fun `all 1-to-6 field layouts and critical state previews compose in both themes`() {
        val sampleFields = listOf(
            DataField.TIME,
            DataField.DISTANCE,
            DataField.CURRENT_PACE,
            DataField.HEART_RATE,
            DataField.CADENCE,
            DataField.POWER
        )
        var theme by mutableStateOf(DisplayTheme.DARK)
        var mode by mutableIntStateOf(1) // 1..6 = field counts, 7=paused, 8=stop, 9=alert, 10=lap
        compose.setContent {
            when (mode) {
                in 1..6 -> PreviewDataLayout(sampleFields.take(mode), theme)
                7 -> PreviewPausedControls(theme)
                8 -> PreviewStopConfirmation(theme)
                9 -> PreviewAlertOverlay(theme)
                else -> PreviewLapOverlay(theme)
            }
        }
        DisplayTheme.entries.forEach { current ->
            theme = current
            (1..6).forEach { count ->
                mode = count
                compose.onNodeWithTag("data-value-TIME").assertIsDisplayed()
            }
            mode = 7
            compose.onNodeWithTag("paused-banner").assertIsDisplayed()
            mode = 8
            compose.onNodeWithTag("confirm-keep-running").assertIsDisplayed()
            mode = 9
            compose.onNodeWithTag("alert-popup").assertIsDisplayed()
            mode = 10
            compose.onNodeWithTag("lap-popup").assertIsDisplayed()
        }
    }

    private fun assertContrastAtLeast(label: String, fg: Color, bg: Color, minRatio: Double) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label contrast must be >= $minRatio:1 (was ${"%.2f".format(ratio)}:1)",
            ratio >= minRatio
        )
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(c: Color): Double {
        fun channel(v: Float): Double =
            if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    }

    private fun rgbDistance(a: Color, b: Color): Double {
        val dr = (a.red - b.red).toDouble()
        val dg = (a.green - b.green).toDouble()
        val db = (a.blue - b.blue).toDouble()
        return sqrt(dr * dr + dg * dg + db * db)
    }
}
