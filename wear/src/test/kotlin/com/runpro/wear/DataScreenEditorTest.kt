package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.runpro.core.model.DisplayTheme
import com.runpro.core.recording.RunState
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class DataScreenEditorTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `cell replacement and page options preserve limits and page order`() {
        var screens by mutableStateOf(DataScreens(listOf(listOf(DataField.TIME))))
        compose.setContent { DataScreenEditor(screens, { screens = it }, {}) }
        click("Page 1 · 1 field")
        options()
        compose.browseTo("Remove page").assertIsNotEnabled()
        compose.browseTo("Remove last field").assertIsNotEnabled()
        compose.browseTo("Move page earlier").assertIsNotEnabled()
        compose.browseTo("Move page later").assertIsNotEnabled()
        repeat(DataScreens.MAX_FIELDS - 1) { click("Add field") }
        compose.browseTo("Add field").assertIsNotEnabled()
        click("Back")
        compose.onAllNodesWithTag("data-cell-TIME")[1].performClick()
        click("Run")
        click("Power")
        click("Power")
        assertEquals(DataField.POWER, screens.pages[0][1])
        compose.onNodeWithTag("data-cell-POWER").assertIsDisplayed()
        compose.onAllNodesWithTag("data-cell-TIME").assertCountEquals(DataScreens.MAX_FIELDS - 1)
        options()
        click("Remove last field")
        assertEquals(DataScreens.MAX_FIELDS - 1, screens.pages[0].size)
        click("Back")
        previewBack()
        click("Add page")
        click("Page 2 · 1 field")
        options()
        compose.browseTo("Move page later").assertIsNotEnabled()
        click("Move page earlier")
        assertEquals(listOf(DataField.TIME), screens.pages[0])
        click("Back")
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        options()
        click("Move page later")
        click("Back")
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        options()
        click("Remove page")
        assertEquals(1, screens.pages.size)
        assertEquals(DataField.POWER, screens.pages[0][1])
        compose.onNodeWithTag("data-editor-preview").assertDoesNotExist()
    }

    @Test
    fun `page list scrolls to its limit and field picker scrolls without page arrows`() {
        var screens by mutableStateOf(
            DataScreens(List(DataScreens.MAX_PAGES) { listOf(DataField.TIME) })
        )
        compose.setContent { DataScreenEditor(screens, { screens = it }, {}) }
        compose.onNodeWithTag("next-page").assertDoesNotExist()
        compose.browseTo("Add page").assertIsNotEnabled()
        click("Page ${DataScreens.MAX_PAGES} · 1 field")
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
        compose.onNodeWithTag("data-cell-TIME").performClick()
        compose.onNodeWithTag("next-page").assertDoesNotExist()
        click("Run")
        compose.onNodeWithTag("next-page").assertDoesNotExist()
        click("Power")
        compose.onNodeWithTag("next-page").assertDoesNotExist()
        click("Power")
        assertEquals(DataField.POWER, screens.pages.last()[0])
    }

    @Test
    fun `editor can select a previous lap statistic from the expanded catalogue`() {
        var screens by mutableStateOf(DataScreens(listOf(listOf(DataField.TIME))))
        compose.setContent { DataScreenEditor(screens, { screens = it }, {}) }
        click("Page 1 · 1 field")
        compose.onNodeWithTag("data-cell-TIME").performClick()
        click("Prev lap")
        click("Power")
        click("Prev lap Avg power")
        assertEquals(DataField.PREVIOUS_LAP_AVERAGE_POWER, screens.pages[0][0])
        compose.onNodeWithTag("data-cell-PREVIOUS_LAP_AVERAGE_POWER").assertIsDisplayed()
    }

    @Test
    fun `picker back cancels each level without changing the page and editor back closes`() {
        var closed = false
        val screens = DataScreens(listOf(listOf(DataField.TIME)))
        compose.setContent {
            DataScreenEditor(screens, { error("Unexpected edit") }, { closed = true })
        }
        click("Page 1 · 1 field")
        compose.onNodeWithTag("data-cell-TIME").performClick()
        click("Run")
        click("Power")
        repeat(3) { click("Back") }
        compose.onNodeWithTag("data-cell-TIME").assertIsDisplayed()
        previewBack()
        click("Back")
        assertEquals(true, closed)
    }

    @Test
    fun `preview fits all editable field counts in both themes and opens every slot`() {
        var theme by mutableStateOf(DisplayTheme.DARK)
        var screens by mutableStateOf(DataScreens(listOf(listOf(DataField.TIME))))
        compose.setContent { DataScreenEditor(screens, { screens = it }, {}, theme) }
        click("Page 1 · 1 field")
        DisplayTheme.entries.forEach { displayTheme ->
            theme = displayTheme
            (1..DataScreens.MAX_FIELDS).forEach { count ->
                screens = DataScreens(listOf(List(count) { DataField.TIME }))
                compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
                compose.onAllNodesWithTag("data-cell-TIME").assertCountEquals(count)
                repeat(count) { slot ->
                    compose.onAllNodesWithTag(
                        "data-cell-TIME"
                    )[slot].assertIsDisplayed().performClick()
                    compose.onNodeWithText("Scope").assertIsDisplayed()
                    click("Back")
                }
                compose.onNodeWithContentDescription("Page options").assertIsDisplayed()
                compose.onNodeWithContentDescription("Back").assertIsDisplayed()
            }
        }
    }

    @Test
    fun `preview cells occupy exactly the same bounds as the active run grid`() {
        var editing by mutableStateOf(false)
        val fields = listOf(
            DataField.TIME,
            DataField.LAP_TIME,
            DataField.PREVIOUS_LAP_TIME,
            DataField.SPLIT_TIME,
            DataField.HEART_RATE
        )
        compose.setContent {
            RunProTheme {
                RunProScaffold {
                    if (editing) {
                        DataScreenPageEditor(fields, 0, 1, {}, {}, {})
                    } else {
                        DataPage(RunState(), DataScreens(listOf(fields)))
                    }
                }
            }
        }
        val runBounds = fields.map {
            compose.onNodeWithTag("data-cell-${it.name}").fetchSemanticsNode().boundsInRoot
        }
        editing = true
        val editorBounds = fields.map {
            compose.onNodeWithTag("data-cell-${it.name}").fetchSemanticsNode().boundsInRoot
        }
        assertEquals(runBounds, editorBounds)
    }

    private fun options() = compose.onNodeWithContentDescription("Page options").performClick()

    private fun previewBack() = compose.onNodeWithContentDescription("Back").performClick()

    private fun click(text: String) = compose.browseTo(text).performClick()
}
