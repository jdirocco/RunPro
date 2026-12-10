package com.runpro.mobile.watch

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.runpro.core.model.DataField
import com.runpro.core.model.DataScreens
import com.runpro.core.model.DisplayTheme
import com.runpro.mobile.theme.PhoneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataScreensEditorTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `page and field controls enforce bounds and render every layout`() {
        var screens by mutableStateOf(DataScreens(listOf(listOf(DataField.CLOCK))))
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) {
                DataScreensEditor(screens, true, { screens = it(screens) })
            }
        }
        compose.onNodeWithTag("delete-page-0").assertIsNotEnabled()
        compose.onNodeWithTag("move-up-0").assertIsNotEnabled()
        compose.onNodeWithTag("move-down-0").assertIsNotEnabled()
        compose.onNodeWithTag("less-fields-0").assertIsNotEnabled()
        repeat(4) { compose.onNodeWithTag("more-fields-0").performClick() }
        compose.onNodeWithTag("more-fields-0").assertIsNotEnabled()
        assertEquals(5, screens.pages.single().size)
        compose.onNodeWithTag("slot-0-4").assertIsEnabled()
        repeat(9) {
            compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("add-page"))
            compose.onNodeWithTag("add-page").performClick()
        }
        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("add-page"))
        compose.onNodeWithTag("add-page").assertIsNotEnabled()
        assertEquals(10, screens.pages.size)
        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("move-up-9"))
        compose.onNodeWithTag("move-up-9").performClick()
        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("delete-page-8"))
        compose.onNodeWithTag("delete-page-8").performClick()
        assertEquals(9, screens.pages.size)
        assertEquals(DataField.CLOCK, screens.pages.first().first())
    }

    @Test
    fun `guided picker filters by scope metric and statistic and cancel keeps slot`() {
        var screens by mutableStateOf(DataScreens(listOf(listOf(DataField.TIME))))
        compose.setContent {
            PhoneTheme(DisplayTheme.LIGHT) {
                DataScreensEditor(screens, true, { screens = it(screens) })
            }
        }
        compose.onNodeWithTag("slot-0-0").performClick()
        compose.onNodeWithText("Previous Lap").performClick()
        compose.onNodeWithText("Battery").assertDoesNotExist()
        compose.onNodeWithTag("picker-list").performScrollToNode(hasText("Power"))
        compose.onNodeWithText("Power").performClick()
        compose.onNodeWithText("Current").assertDoesNotExist()
        compose.onNodeWithText("5 s average").assertDoesNotExist()
        compose.onNodeWithText("Average").performClick()
        assertEquals(DataField.PREVIOUS_LAP_AVERAGE_POWER, screens.pages.single().single())
        compose.onNodeWithTag("slot-0-0").performClick()
        compose.onNodeWithText("Run").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(DataField.PREVIOUS_LAP_AVERAGE_POWER, screens.pages.single().single())
    }

    @Test
    fun `bootstrap disables every editor action`() {
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) {
                DataScreensEditor(DataScreens.DEFAULT, false, { error("Edit before bootstrap") })
            }
        }
        compose.onNodeWithTag("slot-0-0").assertIsNotEnabled()
        compose.onNodeWithTag("more-fields-0").assertIsNotEnabled()
        compose.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("add-page"))
        compose.onNodeWithTag("add-page").assertIsNotEnabled()
    }
}
