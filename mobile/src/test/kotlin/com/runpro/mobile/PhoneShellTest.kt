package com.runpro.mobile

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.runpro.core.model.DisplayTheme
import com.runpro.mobile.theme.PhoneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class PhoneShellTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `shell switches tabs and renders dark and light themes with elevated bar surface`() {
        var theme by mutableStateOf(DisplayTheme.DARK)
        var selected by mutableStateOf(PhoneTab.RUNS)
        var capturedBackground: Color? = null
        var capturedBarSurface: Color? = null

        compose.setContent {
            PhoneTheme(theme) {
                capturedBackground = MaterialTheme.colorScheme.background
                capturedBarSurface = MaterialTheme.colorScheme.surfaceContainer
                PhoneShell(
                    theme = theme,
                    selected = selected,
                    actions = PhoneShellActions(
                        onSelectTab = { selected = it },
                        onToggleTheme = {
                            theme = if (theme == DisplayTheme.DARK) {
                                DisplayTheme.LIGHT
                            } else {
                                DisplayTheme.DARK
                            }
                        }
                    )
                ) {
                    Text("Tab content: ${selected.name}")
                }
            }
        }

        compose.onNodeWithTag("phone_top_bar").assertIsDisplayed()
        compose.onNodeWithTag("phone_bottom_bar").assertIsDisplayed()
        compose.onNodeWithTag("phone_guide_button").assertDoesNotExist()
        compose.onNodeWithTag("phone_tab_runs").assertIsSelected()
        compose.onNodeWithTag("phone_tab_workouts").assertIsNotSelected()
        compose.onNodeWithTag("phone_tab_watch").assertIsNotSelected()
        compose.onNodeWithText("Tab content: RUNS").assertIsDisplayed()
        assertEquals(Color.Black, capturedBackground)
        assertEquals(Color(0xFF161A20), capturedBarSurface)

        compose.onNodeWithTag("phone_tab_workouts").performClick()
        compose.onNodeWithTag("phone_tab_workouts").assertIsSelected()
        compose.onNodeWithTag("phone_tab_runs").assertIsNotSelected()
        compose.onNodeWithText("Tab content: WORKOUTS").assertIsDisplayed()

        compose.onNodeWithTag("phone_tab_watch").performClick()
        compose.onNodeWithTag("phone_tab_watch").assertIsSelected()
        compose.onNodeWithText("Tab content: WATCH").assertIsDisplayed()

        compose.onNodeWithTag("phone_theme_toggle")
            .assertContentDescriptionEquals("Switch to light theme")
            .performClick()
        compose.waitForIdle()
        assertEquals(DisplayTheme.LIGHT, theme)
        assertEquals(Color.White, capturedBackground)
        assertEquals(Color(0xFFECEFF3), capturedBarSurface)
        compose.onNodeWithTag("phone_theme_toggle")
            .assertContentDescriptionEquals("Switch to dark theme")
    }

    @Test
    fun `top bar exposes guide action when hook is provided`() {
        var guideOpened = 0
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) {
                PhoneShell(
                    theme = DisplayTheme.DARK,
                    selected = PhoneTab.RUNS,
                    actions = PhoneShellActions(
                        onSelectTab = {},
                        onToggleTheme = {},
                        onOpenGuide = { guideOpened++ }
                    )
                ) {
                    Text("Body")
                }
            }
        }

        compose.onNodeWithTag("phone_guide_button")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Open guide")
            .performClick()
        assertEquals(1, guideOpened)
    }

    @Test
    @Config(qualifiers = "it")
    fun `guide action uses Italian content description`() {
        compose.setContent {
            PhoneTheme(DisplayTheme.LIGHT) {
                PhoneTopBar(
                    theme = DisplayTheme.LIGHT,
                    onToggleTheme = {},
                    onOpenGuide = {}
                )
            }
        }
        compose.onNodeWithContentDescription("Passa al tema scuro").assertIsDisplayed()
        compose.onNodeWithContentDescription("Apri guida").assertIsDisplayed()
    }

    @Test
    fun `shell keeps top and bottom bars visible with hideChromeOnIme when keyboard is closed`() {
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) {
                PhoneShell(
                    theme = DisplayTheme.DARK,
                    selected = PhoneTab.WORKOUTS,
                    actions = PhoneShellActions(
                        onSelectTab = {},
                        onToggleTheme = {}
                    ),
                    hideChromeOnIme = true
                ) {
                    Text("Editor body")
                }
            }
        }
        compose.onNodeWithTag("phone_top_bar").assertIsDisplayed()
        compose.onNodeWithTag("phone_bottom_bar").assertIsDisplayed()
        compose.onNodeWithText("Editor body").assertIsDisplayed()
    }
}
