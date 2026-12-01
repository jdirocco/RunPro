package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w227dp-h227dp")
class DataScreenEditorTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `editor chooses fields changes layout and adds reorders and removes pages`() {
        var screens by mutableStateOf(DataScreens(listOf(listOf(DataField.TIME))))
        compose.setContent { DataScreenEditor(screens, { screens = it }, {}) }
        click("Page 1 · 1 field")
        compose.pageTo("Remove page").assertIsNotEnabled()
        compose.pageTo("Remove last field").assertIsNotEnabled()
        repeat(4) { click("Add field") }
        compose.pageTo("Add field").assertIsNotEnabled()
        click("Field 2: Time")
        click("Run")
        click("Power")
        click("Power")
        assertEquals(DataField.POWER, screens.pages[0][1])
        click("Remove last field")
        assertEquals(4, screens.pages[0].size)
        click("Back")
        click("Add page")
        click("Page 2 · 1 field")
        click("Move page earlier")
        assertEquals(listOf(DataField.TIME), screens.pages[0])
        click("Remove page")
        assertEquals(1, screens.pages.size)
        assertEquals(DataField.POWER, screens.pages[0][1])
    }

    @Test
    fun `editor can select a previous lap statistic from the expanded catalogue`() {
        var screens by mutableStateOf(DataScreens(listOf(listOf(DataField.TIME))))
        compose.setContent { DataScreenEditor(screens, { screens = it }, {}) }
        click("Page 1 · 1 field")
        click("Field 1: Time")
        click("Prev lap")
        click("Power")
        click("Prev lap Avg power")
        assertEquals(DataField.PREVIOUS_LAP_AVERAGE_POWER, screens.pages[0][0])
    }

    private fun click(text: String) = compose.pageTo(text).performClick()
}
