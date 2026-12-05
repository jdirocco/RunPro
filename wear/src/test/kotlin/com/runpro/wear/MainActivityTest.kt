package com.runpro.wear

import android.content.ComponentName
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.wear.ambient.AmbientLifecycleObserver
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class MainActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launcherDisplaysHome() {
        compose.onNodeWithText("Free run").assertIsDisplayed()
    }

    @Test
    fun unboundAmbientDoesNotMoveTaskToBack() {
        var moved = 0
        compose.activityRule.scenario.onActivity { activity ->
            activity.moveToBack = {
                moved++
                true
            }
            activity.ambientCallback.onEnterAmbient(
                AmbientLifecycleObserver.AmbientDetails(false, false)
            )
            val info = activity.packageManager.getActivityInfo(
                ComponentName(activity, MainActivity::class.java),
                0
            )
            assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
        }
        assertEquals(0, moved)
    }
}
