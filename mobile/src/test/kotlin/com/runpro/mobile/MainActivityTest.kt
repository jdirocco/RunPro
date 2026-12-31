package com.runpro.mobile

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.widget.TextView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.runpro.mobile.strava.StravaUploadRunner
import com.runpro.mobile.watch.PhoneWatchConfigSyncer
import com.runpro.mobile.watch.PhoneWatchConfigTransport
import com.runpro.mobile.watch.WatchNode
import com.runpro.mobile.workouts.WorkoutSyncRunner
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class MainActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val stravaDispatcher = StravaUploadRunner.dispatcher
    private val workoutDispatcher = WorkoutSyncRunner.dispatcher
    private val originalWatchTransport = PhoneWatchConfigSyncer.transport
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        StravaUploadRunner.dispatcher = Dispatchers.Unconfined
        WorkoutSyncRunner.dispatcher = Dispatchers.Unconfined
        PhoneWatchConfigSyncer.transport = {
            object : PhoneWatchConfigTransport {
                override fun connectedNodes(): List<WatchNode> = emptyList()
                override fun readAll(): List<ByteArray> = emptyList()
                override fun put(payload: ByteArray) = Unit
            }
        }
        PhoneWatchConfigSyncer.resetForTest(context)
        context.getSharedPreferences(MainActivity::class.java.name, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putBoolean(MainActivity.TUTORIAL_COMPLETED, true)
            .commit()
        WorkoutSyncRunner.libraryDir(context).deleteRecursively()
    }

    @After
    fun tearDown() {
        PhoneWatchConfigSyncer.resetForTest(context)
        PhoneWatchConfigSyncer.transport = originalWatchTransport
        StravaUploadRunner.dispatcher = stravaDispatcher
        WorkoutSyncRunner.dispatcher = workoutDispatcher
    }

    @Test
    fun `launcher displays three selectable tabs and restores Watch after recreation`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithText("Runs").assertIsSelected()
        compose.onNodeWithText("Workouts").assertIsDisplayed().performClick()
        compose.onNodeWithText("Workouts").assertIsSelected()
        compose.onNodeWithText("Watch").assertIsDisplayed().performClick()
        controller.recreate()
        compose.onNodeWithText("Watch").assertIsSelected()
        val info = context.packageManager.getActivityInfo(controller.get().componentName, 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
        controller.destroy()
    }

    @Test
    fun `new share selects Workouts and the editor survives tab changes and recreation`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithText("Watch").performClick()
        controller.newIntent(share("Tempo"))
        compose.onNodeWithText("Workouts").assertIsSelected()
        compose.onNodeWithText("Runs").performClick()
        compose.onNodeWithText("Workouts").performClick()
        controller.recreate()
        compose.onNodeWithText("Workouts").assertIsSelected()
        compose.waitForIdle()
        val editor = compose.onNodeWithTag("workout_editor").fetchSemanticsNode()
        assertEquals(
            "name: Tempo\n- 20m Z2 HR",
            editor.config[SemanticsProperties.EditableText].text
        )
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(
                "Valid workout · ready to send"
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Send to watch").assertIsEnabled()
        controller.destroy()
    }

    @Test
    fun `OAuth callback takes precedence over workout VIEW on cold and warm launch`() {
        val callback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                "runpro://${BuildConfig.STRAVA_CALLBACK_HOST}/oauth/callback?error=access_denied"
            )
        )
        val controller = Robolectric.buildActivity(MainActivity::class.java, callback).setup()
        compose.onNodeWithText("Runs").assertIsSelected()
        compose.waitForIdle()
        assertFalse(controller.get().findViewById<TextView>(R.id.strava_message).text.isEmpty())
        controller.newIntent(share("Easy"))
        compose.onNodeWithText("Workouts").assertIsSelected()
        controller.newIntent(callback)
        compose.onNodeWithText("Runs").assertIsSelected()
        controller.destroy()
    }

    @Test
    fun `top bar toggles dark and light themes across recreation while keeping NavigationBar`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithTag("phone_top_bar").assertIsDisplayed()
        compose.onNodeWithTag("phone_bottom_bar").assertIsDisplayed()
        compose.onNodeWithText("RunPro").assertIsDisplayed()
        compose.onNodeWithTag("phone_tab_runs").assertIsSelected()
        compose.onNodeWithTag("phone_tab_workouts").assertIsNotSelected()
        compose.onNodeWithTag("phone_tab_watch").assertIsNotSelected()
        compose.onNodeWithTag("phone_theme_toggle")
            .assertContentDescriptionEquals("Switch to light theme")
            .performClick()
        controller.recreate()
        compose.onNodeWithTag("phone_theme_toggle")
            .assertContentDescriptionEquals("Switch to dark theme")
        compose.onNodeWithTag("phone_tab_watch").performClick()
        compose.onNodeWithTag("phone_tab_watch").assertIsSelected()
        compose.onNodeWithTag("phone_tab_runs").assertIsNotSelected()
        controller.destroy()
    }

    @Test
    @Config(qualifiers = "it")
    fun `Italian labels are available for all three tabs and top bar controls`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithText("Corse").assertIsSelected()
        compose.onNodeWithText("Allenamenti").assertIsDisplayed()
        compose.onNodeWithText("Orologio").assertIsDisplayed()
        compose.onNodeWithContentDescription("Passa al tema chiaro").assertIsDisplayed()
        compose.onNodeWithContentDescription("Apri guida").assertIsDisplayed()
        controller.destroy()
    }

    @Test
    fun `fresh launch shows skippable tutorial once and subsequent launches skip it`() {
        val prefs = context.getSharedPreferences(
            MainActivity::class.java.name,
            Context.MODE_PRIVATE
        )
        prefs.edit().remove(MainActivity.TUTORIAL_COMPLETED).commit()

        val firstLaunch = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithTag("tutorial_dialog").assertIsDisplayed()
        compose.onNodeWithTag("tutorial_step_indicator").assertIsDisplayed()
        compose.onNodeWithText("Step 1 of 4").assertIsDisplayed()
        compose.onNodeWithTag("tutorial_step_title").assertTextEquals("Watch + Phone")

        compose.onNodeWithTag("tutorial_skip_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tutorial_dialog").assertDoesNotExist()
        assertEquals(true, prefs.getBoolean(MainActivity.TUTORIAL_COMPLETED, false))
        firstLaunch.destroy()

        val secondLaunch = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithTag("tutorial_dialog").assertDoesNotExist()
        compose.onNodeWithTag("phone_tab_runs").assertIsSelected()
        secondLaunch.destroy()
    }

    @Test
    fun `completing all 4 tutorial steps persists completion and survives recreation`() {
        val prefs = context.getSharedPreferences(
            MainActivity::class.java.name,
            Context.MODE_PRIVATE
        )
        prefs.edit().remove(MainActivity.TUTORIAL_COMPLETED).commit()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithTag("tutorial_step_title").assertTextEquals("Watch + Phone")
        compose.onNodeWithTag("tutorial_back_button").assertDoesNotExist()

        compose.onNodeWithTag("tutorial_next_button").performClick()
        compose.onNodeWithText("Step 2 of 4").assertIsDisplayed()
        compose.onNodeWithTag("tutorial_step_title").assertTextEquals("Runs & Sync")

        controller.recreate()
        compose.onNodeWithText("Step 2 of 4").assertIsDisplayed()
        compose.onNodeWithTag("tutorial_step_title").assertTextEquals("Runs & Sync")

        compose.onNodeWithTag("tutorial_next_button").performClick()
        compose.onNodeWithText("Step 3 of 4").assertIsDisplayed()
        compose.onNodeWithTag("tutorial_step_title").assertTextEquals("Workouts")

        compose.onNodeWithTag("tutorial_next_button").performClick()
        compose.onNodeWithText("Step 4 of 4").assertIsDisplayed()
        compose.onNodeWithTag("tutorial_step_title").assertTextEquals("Watch Setup")

        compose.onNodeWithTag("tutorial_done_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tutorial_dialog").assertDoesNotExist()
        assertEquals(true, prefs.getBoolean(MainActivity.TUTORIAL_COMPLETED, false))
        controller.destroy()
    }

    @Test
    fun `top bar guide button opens quick reference and replays tutorial`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithTag("tutorial_dialog").assertDoesNotExist()

        compose.onNodeWithTag("phone_guide_button").performClick()
        compose.onNodeWithTag("guide_dialog").assertIsDisplayed()
        compose.onNodeWithText("RunPro Guide").assertIsDisplayed()
        compose.onNodeWithText("Watch & Phone sync tips").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Workout syntax quick reference")
            .performScrollTo()
            .assertIsDisplayed()

        compose.onNodeWithTag("guide_replay_tutorial_button")
            .performScrollTo()
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("guide_dialog").assertDoesNotExist()
        compose.onNodeWithTag("tutorial_dialog").assertIsDisplayed()
        compose.onNodeWithText("Step 1 of 4").assertIsDisplayed()

        compose.onNodeWithTag("tutorial_skip_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tutorial_dialog").assertDoesNotExist()
        controller.destroy()
    }

    private fun share(name: String) = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "name: $name\n- 20m Z2 HR")
    }
}
