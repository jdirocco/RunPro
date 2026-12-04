package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performRotaryScrollInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import com.runpro.core.model.DisplayTheme
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.recording.service.ServicePermissions
import com.runpro.wear.theme.RunProTheme
import kotlin.math.sqrt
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
class DataPageTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `cell callback reports duplicate metric slots in every layout`() {
        var theme by androidx.compose.runtime.mutableStateOf(DisplayTheme.DARK)
        var count by androidx.compose.runtime.mutableStateOf(1)
        val clicked = mutableListOf<Int>()
        compose.setContent {
            RunProTheme(theme) {
                DataGrid(List(count) { DataField.TIME }, RunState(), onFieldClick = clicked::add)
            }
        }
        DisplayTheme.entries.forEach { displayTheme ->
            theme = displayTheme
            (1..6).forEach { size ->
                count = size
                clicked.clear()
                compose.onAllNodesWithTag("data-cell-TIME").assertCountEquals(size)
                repeat(size) { slot ->
                    compose.onAllNodesWithTag("data-cell-TIME")[slot]
                        .assertIsDisplayed().performTouchInput { click(center) }
                }
                assertEquals((0 until size).toList(), clicked)
            }
        }
    }

    @Test
    fun `run grid cells have no edit click action by default`() {
        compose.setContent { RunProTheme { DataGrid(listOf(DataField.TIME), RunState()) } }
        compose.onNodeWithTag("data-cell-TIME").assertHasNoClickAction()
    }

    @Test
    fun `scope backgrounds are distinct for dark and sunlight themes even with unknown values`() {
        var theme by androidx.compose.runtime.mutableStateOf(DisplayTheme.DARK)
        val fields =
            listOf(
                DataField.TIME,
                DataField.LAP_TIME,
                DataField.PREVIOUS_LAP_TIME,
                DataField.SPLIT_TIME
            )
        var foreground = Color.Unspecified
        var previousBackground = Color.Unspecified
        var previousLabel = Color.Unspecified
        compose.setContent {
            RunProTheme(theme) {
                foreground = MaterialTheme.colorScheme.onBackground
                previousBackground = RunProTheme.palette.previousLapContainer
                previousLabel = RunProTheme.palette.onPreviousLapContainer
                DataGrid(fields, RunState())
            }
        }
        DisplayTheme.entries.forEach { displayTheme ->
            theme = displayTheme
            val colors = fields.map { field ->
                compose.onNodeWithTag("data-cell-${field.name}").captureToImage().toPixelMap()[2, 2]
            }
            assertEquals(4, colors.distinct().size)
            assertEquals(previousBackground, colors[2])
            colors.forEachIndexed { index, color ->
                colors.drop(index + 1).forEach { other ->
                    val dr = color.red - other.red
                    val dg = color.green - other.green
                    val db = color.blue - other.blue
                    val distance = sqrt(dr * dr + dg * dg + db * db)
                    assertTrue("Scope RGB separation $distance in $displayTheme", distance >= 0.1f)
                }
            }
            colors.forEach { color ->
                val contrast = (maxOf(foreground.luminance(), color.luminance()) + 0.05f) /
                    (minOf(foreground.luminance(), color.luminance()) + 0.05f)
                assertTrue("Metric contrast $contrast in $displayTheme", contrast >= 7f)
            }
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("Prev lap Time").performSemanticsAction(
                SemanticsActions.GetTextLayoutResult
            ) { it(layouts) }
            val labelColor = layouts.single().layoutInput.style.color
            assertEquals(previousLabel, labelColor)
            val contrast = (maxOf(labelColor.luminance(), colors[2].luminance()) + 0.05f) /
                (minOf(labelColor.luminance(), colors[2].luminance()) + 0.05f)
            assertTrue("Previous lap label contrast $contrast in $displayTheme", contrast >= 7f)
        }
    }

    @Test
    fun `rotary touch and buttons navigate complete pages including wraparound while paused`() {
        val screens =
            DataScreens(
                listOf(listOf(DataField.TIME), listOf(DataField.BATTERY), listOf(DataField.POWER))
            )
        compose.setContent {
            MaterialTheme { DataPage(RunState(phase = RunPhase.PAUSED), screens) }
        }
        compose.onNodeWithText("1 / 3").assertIsDisplayed()
        compose.onNodeWithTag("data-page").performRotaryScrollInput {
            rotateToScrollVertically(20f)
        }
        compose.onNodeWithText("2 / 3").assertIsDisplayed()
        compose.onNodeWithTag("data-page").performRotaryScrollInput {
            advanceEventTime(300)
            rotateToScrollVertically(-20f)
        }
        compose.onNodeWithText("1 / 3").assertIsDisplayed()
        compose.onNodeWithTag("previous-page").performClick()
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
        compose.onNodeWithTag("data-page").performTouchInput { swipeLeft() }
        compose.onNodeWithText("1 / 3").assertIsDisplayed()
        compose.onNodeWithTag("next-page").performClick()
        compose.onNodeWithText("2 / 3").assertIsDisplayed()
    }

    @Test
    fun `embedded pages receive rotary focus and swiping up opens run controls from any page`() {
        val commands = mutableListOf<ServiceCommand>()
        val setup = SetupState(ServicePermissions.readiness(emptySet()), emptyList(), false)
        compose.setContent {
            RunProScreen(
                setup,
                MutableStateFlow(RunState(phase = RunPhase.RUNNING)),
                MutableStateFlow(ExerciseStatus()),
                SetupActions({}, {}, {}, {}, commands::add)
            )
        }
        compose.onNodeWithTag("data-page").performRotaryScrollInput {
            rotateToScrollVertically(20f)
        }
        compose.onNodeWithText("2 / 3").assertIsDisplayed()
        compose.onNodeWithTag("data-page").performTouchInput { swipeUp() }
        compose.onNodeWithText("Pause").assertIsDisplayed().performClick()
        assertEquals(listOf(ServiceCommand.PAUSE), commands)
        compose.onNodeWithTag("run-controls-overlay").performTouchInput { swipeDown() }
        compose.onNodeWithText("Pause").assertDoesNotExist()
        compose.onNodeWithText("2 / 3").assertIsDisplayed()
        compose.onNodeWithTag("data-page").performRotaryScrollInput {
            advanceEventTime(300)
            rotateToScrollVertically(20f)
        }
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
    }

    @Test
    fun `swiping up opens controls from first and last pages and preserves page on dismiss`() {
        val setup = SetupState(ServicePermissions.readiness(emptySet()), emptyList(), false)
        compose.setContent {
            RunProScreen(
                setup,
                MutableStateFlow(RunState(phase = RunPhase.RUNNING)),
                MutableStateFlow(ExerciseStatus()),
                SetupActions({}, {}, {}, {}, {})
            )
        }
        compose.onNodeWithText("1 / 3").assertIsDisplayed()
        compose.onNodeWithTag("data-page").performTouchInput { swipeUp() }
        compose.onNodeWithTag("run-controls-overlay").assertIsDisplayed()
        compose.onNodeWithTag("close-controls").performClick()
        compose.onNodeWithTag("run-controls-overlay").assertDoesNotExist()
        compose.onNodeWithText("1 / 3").assertIsDisplayed()

        compose.onNodeWithTag("previous-page").performClick()
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
        compose.onNodeWithTag("open-controls").performClick()
        compose.onNodeWithTag("run-controls-overlay").assertIsDisplayed()
        compose.onNodeWithTag("run-controls-overlay").performTouchInput { swipeDown() }
        compose.onNodeWithTag("run-controls-overlay").assertDoesNotExist()
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
    }

    @Test
    fun `all five fields fit together on a small watch`() {
        val screens = DataScreens(
            listOf(
                listOf(
                    DataField.TIME,
                    DataField.DISTANCE,
                    DataField.CURRENT_PACE,
                    DataField.HEART_RATE,
                    DataField.CADENCE
                )
            )
        )
        val state = RunState(totals = com.runpro.core.recording.Totals(timer = 5000.seconds))
        compose.setContent { MaterialTheme { DataPage(state, screens) } }
        compose.onNodeWithText("Time").assertHeightIsAtLeast(10.dp)
        listOf("1:23:20", "Distance · km", "Pace · min/km", "HR · bpm", "Cadence · spm", "1 / 1")
            .forEach { compose.onNodeWithText(it).assertIsDisplayed() }
    }
}
