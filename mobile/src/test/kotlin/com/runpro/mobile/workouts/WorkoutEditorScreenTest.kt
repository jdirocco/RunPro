package com.runpro.mobile.workouts

import android.content.ComponentName
import android.content.Context
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.workout.WorkoutParseResult
import com.runpro.core.model.workout.WorkoutTextParser
import com.runpro.mobile.MainActivity
import com.runpro.mobile.PhoneShell
import com.runpro.mobile.PhoneShellActions
import com.runpro.mobile.PhoneTab
import com.runpro.mobile.theme.PhoneTheme
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34], qualifiers = "w420dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkoutEditorScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()
    private val originalDispatcher = WorkoutSyncRunner.dispatcher

    @Before
    fun setUp() {
        WorkoutSyncRunner.dispatcher = Dispatchers.Unconfined
    }

    @After
    fun tearDown() {
        WorkoutSyncRunner.dispatcher = originalDispatcher
    }

    @Test
    fun `main activity resizes for the keyboard`() {
        val info = context.packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            0
        )
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, info.softInputMode)
    }

    @Test
    fun `rapid edits debounce parsing on a worker and never publish an obsolete result`() {
        var text by mutableStateOf("- 1m")
        val session = WorkoutsController.Session(null)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val sources = Collections.synchronizedList(mutableListOf<String>())
        val mainThread = Thread.currentThread()
        val parse: (String, String?) -> WorkoutParseResult = { source, id ->
            assertFalse(Thread.currentThread() === mainThread)
            sources += source
            if (source == "- 3m") {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            WorkoutTextParser.parse(source, id = id)
        }
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                val result by rememberWorkoutParse(text, session, parse)
                Text(if (result == null) "pending" else text)
            }
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle { text = "- 2m" }
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle { text = "- 3m" }
            compose.mainClock.advanceTimeBy(100)
            assertTrue(sources.isEmpty())
            compose.mainClock.advanceTimeBy(300)
            compose.waitUntil(5_000) { started.count == 0L }
            compose.runOnIdle { text = "- 4m 250W" }
            compose.mainClock.advanceTimeBy(64)
            release.countDown()
            compose.mainClock.advanceTimeBy(100)
            compose.onNodeWithText("pending").assertExists()
            compose.mainClock.advanceTimeBy(300)
            compose.waitUntil(5_000) { sources.size == 2 }
            compose.mainClock.autoAdvance = true
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("- 4m 250W").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf("- 3m", "- 4m 250W"), sources.toList())
        } finally {
            release.countDown()
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun `input and completions stay immediate while current validation is pending`() {
        val controller = WorkoutsController(context)
        controller.newWorkout()
        try {
            compose.setContent {
                PhoneTheme(DisplayTheme.DARK) {
                    WorkoutEditorScreen(controller, checkNotNull(controller.editor), {
                        Text("preview")
                    })
                }
            }
            compose.mainClock.autoAdvance = false
            compose.onNodeWithTag("workout_editor").performTextInput("name: Fast\n- 10")
            compose.mainClock.advanceTimeBy(64)
            assertEquals("name: Fast\n- 10", controller.editor?.value?.text)
            compose.onNodeWithText("km").performClick()
            compose.mainClock.advanceTimeBy(64)
            assertEquals("name: Fast\n- 10km", controller.editor?.value?.text)
            compose.onNodeWithText("Send to watch").assertIsNotEnabled()
            compose.onNodeWithText("Checking workout…").assertExists()
            compose.mainClock.autoAdvance = true
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("preview").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("workout_editor").performTextInput(" 250W")
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("workout_error").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Send to watch").assertIsNotEnabled()
            compose.onNodeWithText("preview").assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
            controller.close()
        }
    }

    @Test
    fun `cursor follows typing and selection as the keyboard viewport shrinks`() {
        val controller = WorkoutsController(context)
        controller.newWorkout()
        val text = "name: Long\n" + "Main 3x\n- 1km\n- 90s\n\n".repeat(12)
        controller.edit(TextFieldValue(text, TextRange(text.length)))
        var height by mutableStateOf(800.dp)
        try {
            compose.setContent {
                PhoneTheme(DisplayTheme.LIGHT) {
                    Box(Modifier.height(height)) {
                        WorkoutEditorScreen(controller, checkNotNull(controller.editor), {})
                    }
                }
            }
            compose.onNodeWithTag("workout_editor").performClick()
            compose.onNodeWithTag(
                "workout_editor"
            ).performTextInputSelection(TextRange(text.length))
            compose.onNodeWithTag("workout_editor").performTextInput("- 10")
            assertCursorVisible()
            compose.runOnIdle { height = 400.dp }
            compose.waitForIdle()
            assertCursorVisible()
            val viewport = compose.onNodeWithTag(
                "workout_editor_viewport"
            ).fetchSemanticsNode().boundsInRoot
            listOf("+ Cool-down", "km").forEach { label ->
                val bounds = compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot
                assertTrue("$label above viewport", bounds.bottom <= viewport.top)
                assertTrue("$label visible", bounds.top >= 0f)
            }
            compose.onNodeWithText("km").performClick()
            assertCursorVisible()
            compose.onNodeWithTag("workout_editor").performTextInputSelection(TextRange(0))
            assertCursorVisible()
        } finally {
            controller.close()
        }
    }

    @Test
    fun `editor inside PhoneShell keeps usable viewport and visible cursor when height shrinks`() {
        val controller = WorkoutsController(context)
        controller.newWorkout()
        val text = "name: Long\n" + "Main 3x\n- 1km\n- 90s\n\n".repeat(12)
        controller.edit(TextFieldValue(text, TextRange(text.length)))
        var height by mutableStateOf(800.dp)
        var minViewportPx = 0f
        try {
            compose.setContent {
                minViewportPx = with(LocalDensity.current) { 120.dp.toPx() }
                PhoneTheme(DisplayTheme.DARK) {
                    Box(Modifier.height(height)) {
                        PhoneShell(
                            theme = DisplayTheme.DARK,
                            selected = PhoneTab.WORKOUTS,
                            actions = PhoneShellActions(
                                onSelectTab = {},
                                onToggleTheme = {}
                            ),
                            hideChromeOnIme = true
                        ) { contentModifier ->
                            WorkoutEditorScreen(
                                controller,
                                checkNotNull(controller.editor),
                                {},
                                contentModifier
                            )
                        }
                    }
                }
            }
            compose.onNodeWithTag("workout_editor").performClick()
            compose.onNodeWithTag(
                "workout_editor"
            ).performTextInputSelection(TextRange(text.length))
            compose.onNodeWithTag("workout_editor").performTextInput("- 10")
            assertCursorVisible()
            compose.runOnIdle { height = 420.dp }
            compose.waitForIdle()
            val viewport = compose.onNodeWithTag(
                "workout_editor_viewport"
            ).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "viewport height ${viewport.height} must be >= $minViewportPx",
                viewport.height >= minViewportPx
            )
            assertCursorVisible()
            listOf("+ Cool-down", "km").forEach { label ->
                val bounds = compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot
                assertTrue("$label above viewport", bounds.bottom <= viewport.top)
                assertTrue("$label visible", bounds.top >= 0f)
            }
        } finally {
            controller.close()
        }
    }

    private fun assertCursorVisible() {
        compose.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(
            "workout_editor"
        ).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(layouts)
        }
        val field = compose.onNodeWithTag("workout_editor").fetchSemanticsNode()
        val selection = field.config[SemanticsProperties.TextSelectionRange]
        val cursor = layouts.single().getCursorRect(selection.end).translate(field.positionInRoot)
        val viewport = compose.onNodeWithTag(
            "workout_editor_viewport"
        ).fetchSemanticsNode().boundsInRoot
        assertTrue("cursor top $cursor within $viewport", cursor.top >= viewport.top)
        assertTrue("cursor bottom $cursor within $viewport", cursor.bottom <= viewport.bottom)
    }
}
