package com.runpro.mobile.guide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
class PhoneGuideTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `tutorial navigates forward and backward across all four steps`() {
        var step by mutableStateOf(0)
        var finished = 0

        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) {
                TutorialDialog(
                    step = step,
                    onStepChange = { step = it },
                    onFinish = { finished++ }
                )
            }
        }

        compose.onNodeWithText("Step 1 of 4").assertIsDisplayed()
        compose.onNodeWithText("Watch + Phone").assertIsDisplayed()
        compose.onNodeWithTag("tutorial_back_button").assertDoesNotExist()

        compose.onNodeWithTag("tutorial_next_button").performClick()
        assertEquals(1, step)
        compose.onNodeWithText("Step 2 of 4").assertIsDisplayed()
        compose.onNodeWithText("Runs & Sync").assertIsDisplayed()

        compose.onNodeWithTag("tutorial_back_button").performClick()
        assertEquals(0, step)
        compose.onNodeWithText("Step 1 of 4").assertIsDisplayed()

        compose.onNodeWithTag("tutorial_next_button").performClick()
        compose.onNodeWithTag("tutorial_next_button").performClick()
        compose.onNodeWithText("Step 3 of 4").assertIsDisplayed()
        compose.onNodeWithText("Workouts").assertIsDisplayed()

        compose.onNodeWithTag("tutorial_next_button").performClick()
        compose.onNodeWithText("Step 4 of 4").assertIsDisplayed()
        compose.onNodeWithText("Watch Setup").assertIsDisplayed()

        compose.onNodeWithTag("tutorial_done_button").performClick()
        assertEquals(1, finished)
    }

    @Test
    fun `guide dialog closes and triggers tutorial replay in light theme`() {
        var dismissed = 0
        var replayed = 0

        compose.setContent {
            PhoneTheme(DisplayTheme.LIGHT) {
                GuideDialog(
                    onDismiss = { dismissed++ },
                    onReplayTutorial = { replayed++ }
                )
            }
        }

        compose.onNodeWithText("RunPro Guide").assertIsDisplayed()
        compose.onNodeWithText("Watch & Phone sync tips").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Workout syntax quick reference")
            .performScrollTo()
            .assertIsDisplayed()

        compose.onNodeWithTag("guide_replay_tutorial_button")
            .performScrollTo()
            .performClick()
        assertEquals(1, replayed)

        compose.onNodeWithTag("guide_close_button").performClick()
        assertEquals(1, dismissed)
    }

    @Test
    @Config(qualifiers = "it")
    fun `tutorial and guide render complete Italian copy`() {
        var showGuide by mutableStateOf(false)

        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) {
                if (showGuide) {
                    GuideDialog(onDismiss = {}, onReplayTutorial = {})
                } else {
                    TutorialDialog(step = 0, onStepChange = {}, onFinish = {})
                }
            }
        }

        compose.onNodeWithText("Passo 1 di 4").assertIsDisplayed()
        compose.onNodeWithText("Orologio + Telefono").assertIsDisplayed()
        compose.onNodeWithText("Salta").assertIsDisplayed()
        compose.onNodeWithText("Avanti").assertIsDisplayed()

        showGuide = true
        compose.waitForIdle()
        compose.onNodeWithText("Guida RunPro").assertIsDisplayed()
        compose.onNodeWithText("Consigli di sincronizzazione").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Riferimento rapido sintassi allenamenti")
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithTag("guide_replay_tutorial_button")
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("Chiudi").assertIsDisplayed()
    }
}
