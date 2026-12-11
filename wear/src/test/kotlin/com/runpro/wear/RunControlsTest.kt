package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.RunSettings
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.recording.service.ServicePermissions
import com.runpro.wear.theme.RunProTheme
import kotlin.math.hypot
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp-round")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RunControlsTest {
    @get:Rule
    val compose = createComposeRule()

    private val commands = mutableListOf<ServiceCommand>()
    private var diagnostics = 0
    private var keepScreenOnToggles = 0
    private val actions = SetupActions(
        {},
        {},
        {},
        {},
        commands::add,
        openDiagnostics = { diagnostics++ },
        toggleKeepScreenOn = { keepScreenOnToggles++ }
    )

    @Test
    fun `cancel preserves the data page and mute always reflects service state on reopening`() {
        val state = MutableStateFlow(RunState(phase = RunPhase.RUNNING))
        compose.setContent {
            RunProScreen(
                SetupState(ServicePermissions.readiness(emptySet()), emptyList(), false),
                state,
                MutableStateFlow(ExerciseStatus()),
                actions
            )
        }
        compose.onNodeWithTag("previous-page").performClick()
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
        compose.onNodeWithTag("open-controls").performClick()
        touch("control-cancel")
        compose.onNodeWithTag("run-controls-overlay").assertDoesNotExist()
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
        assertTrue(commands.isEmpty())
        compose.onNodeWithTag("open-controls").performClick()
        touch("control-mute-alerts")
        assertEquals(listOf(ServiceCommand.MUTE_ALERTS), commands)
        state.value = state.value.copy(alertsMuted = true)
        compose.onNodeWithText("Enable alerts").assertIsDisplayed()
        touch("control-cancel")
        compose.onNodeWithTag("open-controls").performClick()
        compose.onNodeWithText("Enable alerts").assertIsDisplayed()
        touch("control-mute-alerts")
        assertEquals(listOf(ServiceCommand.MUTE_ALERTS, ServiceCommand.UNMUTE_ALERTS), commands)
        state.value = state.value.copy(alertsMuted = false)
        compose.onNodeWithText("Mute alerts").assertIsDisplayed()
        touch("control-diagnostics")
        assertEquals(1, diagnostics)
        touch("control-stop")
        compose.onNodeWithText("Stop the run?").assertIsDisplayed()
        assertEquals(listOf(ServiceCommand.MUTE_ALERTS, ServiceCommand.UNMUTE_ALERTS), commands)
    }

    @Test
    fun `lap closes the controls and returns to the data page they were opened from`() {
        val state = MutableStateFlow(RunState(phase = RunPhase.RUNNING))
        compose.setContent {
            RunProScreen(
                SetupState(ServicePermissions.readiness(emptySet()), emptyList(), false),
                state,
                MutableStateFlow(ExerciseStatus()),
                actions
            )
        }
        compose.onNodeWithTag("previous-page").performClick()
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
        compose.onNodeWithTag("open-controls").performClick()
        touch("control-lap")
        assertEquals(listOf(ServiceCommand.LAP), commands)
        compose.onNodeWithTag("run-controls-overlay").assertDoesNotExist()
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
    }

    @Test
    fun `keep screen on toggles in place from the saved setting without a service command`() {
        val state = MutableStateFlow(RunState(phase = RunPhase.RUNNING))
        var keepScreenOn by mutableStateOf(false)
        val toggling = SetupActions(
            {},
            {},
            {},
            {},
            commands::add,
            toggleKeepScreenOn = { keepScreenOn = !keepScreenOn }
        )
        compose.setContent {
            RunProScreen(
                SetupState(
                    ServicePermissions.readiness(emptySet()),
                    emptyList(),
                    false,
                    WorkoutSettings(runSettings = RunSettings(keepScreenOn = keepScreenOn))
                ),
                state,
                MutableStateFlow(ExerciseStatus()),
                toggling
            )
        }
        compose.onNodeWithTag("open-controls").performClick()
        compose.onNodeWithTag("control-keep-screen-on").assertIsOff()
        touch("control-keep-screen-on")
        assertTrue(keepScreenOn)
        // The controls stay open and show the new state, like Mute alerts.
        compose.onNodeWithTag("run-controls-overlay").assertIsDisplayed()
        compose.onNodeWithTag("control-keep-screen-on").assertIsOn()
        state.value = state.value.copy(phase = RunPhase.PAUSED)
        touch("control-keep-screen-on")
        assertFalse(keepScreenOn)
        compose.onNodeWithTag("control-keep-screen-on").assertIsOff()
        touch("control-cancel")
        compose.onNodeWithTag("open-controls").performClick()
        compose.onNodeWithTag("control-keep-screen-on").assertIsOff()
        // Display only: nothing reaches the service.
        assertTrue(commands.isEmpty())
    }

    @Test
    fun `four fixed wedges and cancel fit the round screen with usable targets and full labels`() {
        checkLayout("Mute alerts", "Enable alerts", "Cancel")
    }

    @Test
    @Config(qualifiers = "it-w192dp-h192dp-round")
    fun `Italian labels fit the four wedges and centre button`() {
        checkLayout("Disattiva avvisi", "Attiva avvisi", "Annulla")
    }

    private fun checkLayout(muteLabel: String, unmuteLabel: String, cancelLabel: String) {
        var paused by mutableStateOf(false)
        var muted by mutableStateOf(false)
        var theme by mutableStateOf(DisplayTheme.DARK)
        var keepScreenOn by mutableStateOf(false)
        var closed = 0
        var stopped = 0
        compose.setContent {
            RunProTheme(theme) {
                RunControlsOverlay(
                    paused,
                    actions,
                    { stopped++ },
                    nextStep = true,
                    alertsMuted = muted,
                    keepScreenOn = keepScreenOn,
                    close = { closed++ }
                )
            }
        }
        val original = wedgeBounds()
        val centre = bounds("control-cancel")
        DisplayTheme.entries.forEach { displayTheme ->
            theme = displayTheme
            listOf(false, true).forEach { isPaused ->
                paused = isPaused
                muted = isPaused
                val tags = listOf(
                    if (isPaused) "control-resume" else "control-pause",
                    "control-stop",
                    "control-lap",
                    "control-mute-alerts",
                    "control-cancel"
                )
                tags.forEachIndexed { index, tag ->
                    assertTarget(tag, if (index < 4) original[index] else centre)
                    val rect = bounds(tag)
                    assertFalse("Overlapping Cancel: $tag", index < 4 && rect.overlaps(centre))
                }
                compose.onNodeWithText(if (muted) unmuteLabel else muteLabel).assertIsDisplayed()
                compose.onNodeWithText(cancelLabel).assertIsDisplayed()
                keepScreenOn = isPaused
                checkHeaderDots()
            }
        }
        touch("control-lap") // Still paused: physical and accessibility taps both do nothing.
        compose.onNodeWithTag("control-lap").performClick()
        assertTrue(commands.isEmpty())
        touch("control-resume")
        touch("control-mute-alerts")
        touch("control-stop")
        touch("control-cancel")
        touch("control-diagnostics")
        touch("control-keep-screen-on")
        assertEquals(listOf(ServiceCommand.RESUME, ServiceCommand.UNMUTE_ALERTS), commands)
        assertEquals(1, stopped)
        assertEquals(1, closed)
        assertEquals(1, diagnostics)
        assertEquals(1, keepScreenOnToggles)
    }

    /** Pause top, Stop right, Lap bottom, Mute alerts left, around Cancel. */
    private fun wedgeBounds(): List<Rect> {
        val wedges = listOf("control-pause", "control-stop", "control-lap", "control-mute-alerts")
            .map(::bounds)
        val centre = bounds("control-cancel")
        assertTrue(wedges[0].center.y < centre.top)
        assertTrue(wedges[1].center.x > centre.right)
        assertTrue(wedges[2].center.y > centre.bottom)
        assertTrue(wedges[3].center.x < centre.left)
        return wedges
    }

    /** Keep screen on mirrors Diagnostics across the top handle, inside the round screen (#251). */
    private fun checkHeaderDots() {
        val screen = bounds("run-controls-overlay")
        val keep = bounds("control-keep-screen-on")
        val diagnostics = bounds("control-diagnostics")
        val handle = bounds("close-controls")
        assertEquals(keep.width, diagnostics.width, 0.5f)
        assertEquals(keep.height, diagnostics.height, 0.5f)
        assertEquals(keep.top, diagnostics.top, 0.5f)
        assertEquals(keep.left - screen.left, screen.right - diagnostics.right, 0.5f)
        assertTrue(keep.right <= handle.left && handle.right <= diagnostics.left)
        listOf("control-pause", "control-resume").forEach { tag ->
            if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()) {
                assertFalse(bounds(tag).overlaps(keep.deflate(keep.width / 2)))
            }
        }
        // The icon, centred in the dot, stays on the round display.
        val radius = screen.width / 2
        val distance = hypot(keep.center.x - screen.center.x, keep.center.y - screen.center.y)
        assertTrue(distance + ICON_RADIUS_DP * density() <= radius)
    }

    private fun density(): Float = compose.density.density

    private fun assertTarget(tag: String, expected: Rect) {
        compose.onNodeWithTag(tag).assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val rect = bounds(tag)
        assertEquals(expected, rect)
        val screen = bounds("run-controls-overlay")
        val distance = hypot(rect.center.x - screen.center.x, rect.center.y - screen.center.y)
        assertTrue(distance < screen.width / 2)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(layouts)
        }
        assertTrue(layouts.isNotEmpty())
        assertTrue(layouts.none { it.hasVisualOverflow })
    }

    private fun bounds(tag: String): Rect =
        compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private companion object {
        const val ICON_RADIUS_DP = 11f
    }

    private fun touch(tag: String) = compose.onNodeWithTag(tag).performTouchInput {
        click(Offset(width / 2f, height / 2f))
    }
}
