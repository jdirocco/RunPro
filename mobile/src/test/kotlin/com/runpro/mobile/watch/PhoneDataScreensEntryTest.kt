package com.runpro.mobile.watch

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.runpro.core.model.DataField
import com.runpro.core.model.DataScreens
import com.runpro.core.sync.ConfigOrigin
import com.runpro.core.sync.WatchConfig
import com.runpro.core.sync.WatchConfigSnapshot
import com.runpro.core.sync.WatchConfigSyncProtocol
import com.runpro.mobile.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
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
class PhoneDataScreensEntryTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app: Application = RuntimeEnvironment.getApplication()
    private val originalTransport = PhoneWatchConfigSyncer.transport
    private val snapshot = WatchConfigSnapshot(
        WatchConfig(dataScreens = DataScreens(listOf(listOf(DataField.CLOCK)))),
        1000L,
        ConfigOrigin.WATCH
    )

    @Before
    fun setUp() {
        PhoneWatchConfigSyncer.resetForTest(app)
        PhoneWatchConfigSyncer.transport = {
            object : PhoneWatchConfigTransport {
                override fun connectedNodes(): List<WatchNode> = emptyList()
                override fun readAll(): List<ByteArray> =
                    listOf(WatchConfigSyncProtocol.encode(snapshot))
                override fun put(payload: ByteArray) = Unit
            }
        }
    }

    @After
    fun tearDown() {
        PhoneWatchConfigSyncer.resetForTest(app)
        PhoneWatchConfigSyncer.transport = originalTransport
    }

    @Test
    fun `Watch entry edits saved pages and restores editor after activity recreation`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithText("Watch").performClick()
        compose.onNodeWithTag("watch-nav-data-screens").performScrollTo().performClick()
        compose.waitForIdle()
        PhoneWatchConfigSyncer.awaitIdle()
        compose.onNodeWithTag("slot-0-0").performClick()
        compose.onNodeWithText("Run").performClick()
        compose.onNodeWithTag("picker-list").performScrollToNode(hasText("Power"))
        compose.onNodeWithText("Power").performClick()
        compose.onNodeWithText("5 s average").performClick()
        PhoneWatchConfigSyncer.awaitIdle()
        assertEquals(
            DataField.POWER_5S,
            PhoneWatchConfigSyncer.loadState(
                app
            ).last?.config?.dataScreens?.pages?.single()?.single()
        )
        activity.recreate()
        compose.waitForIdle()
        PhoneWatchConfigSyncer.awaitIdle()
        compose.onNodeWithTag("slot-0-0").assertIsDisplayed()
        compose.onNodeWithText("Run · Power · 5 s average").assertIsDisplayed()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Switch dark / light theme").performScrollTo().assertIsDisplayed()
        activity.destroy()
    }
}
