package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performRotaryScrollInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.runpro.wear.theme.RunProTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class FixedPagesTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `swipe rotary and arrows change complete pages and shrink remains in bounds`() {
        var count by mutableIntStateOf(6)
        var selected = -1
        compose.setContent {
            RunProTheme {
                FixedPages("Settings", count, {}) {
                    selected = it
                    Paragraph("Content $it")
                }
            }
        }
        compose.onNodeWithTag("fixed-pages").performRotaryScrollInput {
            rotateToScrollVertically(20f)
        }
        compose.onNodeWithText("Content 1").assertIsDisplayed()
        compose.onNodeWithTag("fixed-pages").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Content 2").assertIsDisplayed()
        compose.onNodeWithTag("previous-page").performClick()
        compose.onNodeWithText("Content 1").assertIsDisplayed()
        compose.onNodeWithTag("previous-page").performClick()
        compose.onNodeWithTag("previous-page").performClick()
        compose.onNodeWithText("Content 5").assertIsDisplayed()
        count = 1
        compose.onNodeWithText("Content 0").assertIsDisplayed()
        assertEquals(0, selected)
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
    }

    @Test
    fun `radial choices disable both touch and accessibility and Back is always visible`() {
        var calls = 0
        var closes = 0
        compose.setContent {
            RunProTheme {
                PagedMenu(
                    "Editor",
                    listOf(
                        MenuChoice("Increase +") { calls++ },
                        MenuChoice("Decrease −", enabled = false) { calls++ },
                        MenuChoice("Save") { calls++ },
                        MenuChoice("Clear value") { calls++ }
                    ),
                    { closes++ },
                    perPage = 4
                )
            }
        }
        compose.onNodeWithText("Decrease −").assertIsNotEnabled().performClick()
        compose.onNodeWithText("Decrease −").performTouchInput { click() }
        assertEquals(0, calls)
        compose.onNodeWithText("Increase +").assertIsDisplayed().performClick()
        assertEquals(1, calls)
        compose.onNodeWithText("Save").assertIsDisplayed()
        compose.onNodeWithText("Clear value").assertIsDisplayed()
        compose.onNodeWithText("Back").assertIsDisplayed().performClick()
        assertEquals(1, closes)
    }
}
