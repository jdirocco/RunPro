package com.runpro.mobile.watch

import android.app.Application
import android.os.Looper
import com.runpro.core.model.DataField
import com.runpro.core.model.DataScreens
import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import com.runpro.core.sync.ConfigOrigin
import com.runpro.core.sync.WatchConfig
import com.runpro.core.sync.WatchConfigSnapshot
import com.runpro.core.sync.WatchConfigSync
import com.runpro.core.sync.WatchConfigSyncProtocol
import com.runpro.core.sync.WatchConfigSyncState
import java.io.IOException
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataScreensSyncTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val originalTransport = PhoneWatchConfigSyncer.transport
    private val originalClock = PhoneWatchConfigSyncer.clockMillis
    private val watch = WatchConfigSync(ConfigOrigin.WATCH)
    private val initial = WatchConfigSnapshot(
        WatchConfig(
            runSettings = RunSettings(profile = UserProfile(maxHeartRate = 190), autoPause = true),
            autoLapMeters = 1609.344,
            imuMode = ImuMode.OFF,
            dataScreens = DataScreens(listOf(listOf(DataField.TIME)))
        ),
        1000L,
        ConfigOrigin.WATCH
    )
    private var watchState = WatchConfigSyncState(last = initial, published = true)
    private var failPut = false
    private var runActive = false

    @Before
    fun setUp() {
        PhoneWatchConfigSyncer.resetForTest(app)
        PhoneWatchConfigSyncer.clockMillis = { 2000L }
        PhoneWatchConfigSyncer.transport = {
            object : PhoneWatchConfigTransport {
                override fun connectedNodes(): List<WatchNode> = emptyList()
                override fun readAll(): List<ByteArray> =
                    listOf(WatchConfigSyncProtocol.encode(initial))
                override fun put(payload: ByteArray) {
                    assertFalse(Looper.getMainLooper().isCurrentThread)
                    if (failPut) throw IOException("offline")
                    watchState = watch.receive(watchState, payload, runActive).state
                }
            }
        }
        PhoneWatchConfigSyncer.refresh(app)
        PhoneWatchConfigSyncer.awaitIdle()
    }

    @After
    fun tearDown() {
        PhoneWatchConfigSyncer.resetForTest(app)
        PhoneWatchConfigSyncer.transport = originalTransport
        PhoneWatchConfigSyncer.clockMillis = originalClock
    }

    @Test
    fun `queued page edits preserve other settings survive reload and reach next watch run`() {
        runActive = true
        PhoneWatchConfigSyncer.updateConfig(app) { it.copy(dataScreens = it.dataScreens.addPage()) }
        PhoneWatchConfigSyncer.updateConfig(app) {
            it.copy(dataScreens = it.dataScreens.resizePage(1, 5))
        }
        PhoneWatchConfigSyncer.updateConfig(app) {
            it.copy(
                dataScreens = it.dataScreens.replaceField(1, 4, DataField.POWER_5S).movePage(1, 0)
            )
        }
        PhoneWatchConfigSyncer.awaitIdle()
        val expected = initial.config.copy(
            dataScreens = DataScreens(
                listOf(
                    listOf(
                        DataField.TIME,
                        DataField.TIME,
                        DataField.TIME,
                        DataField.TIME,
                        DataField.POWER_5S
                    ),
                    listOf(DataField.TIME)
                )
            )
        )
        assertEquals(initial, watchState.last)
        assertEquals(expected, watchState.pending?.config)
        PhoneWatchConfigSyncer.loadSaved(app)
        PhoneWatchConfigSyncer.awaitIdle()
        assertEquals(expected, PhoneWatchConfigSyncer.state.value.config)
        assertEquals(expected, PhoneWatchConfigSyncer.loadState(app).last?.config)
        watchState = requireNotNull(watch.resumePending(watchState, runActive = false)).state
        assertEquals(expected, watchState.last?.config)

        // The watch edits its pages again. Its newer snapshot replaces the phone pages via the listener.
        val changedOnWatch = expected.copy(
            dataScreens = DataScreens(listOf(listOf(DataField.SPLIT_TIME)))
        )
        val publish = watch.localChange(
            watchState,
            changedOnWatch,
            5000L
        ) as WatchConfigSync.Publish.Snapshot
        thread {
            PhoneWatchConfigSyncer.receive(app, WatchConfigSyncProtocol.encode(publish.snapshot))
        }.join()
        PhoneWatchConfigSyncer.awaitIdle()
        assertEquals(changedOnWatch, PhoneWatchConfigSyncer.state.value.config)
    }

    @Test
    fun `offline page edits stay durable and retry with ordering intact`() {
        failPut = true
        PhoneWatchConfigSyncer.updateConfig(app) {
            it.copy(
                dataScreens = it.dataScreens.resizePage(0, 3).replaceField(0, 1, DataField.LAP_PACE)
            )
        }
        PhoneWatchConfigSyncer.awaitIdle()
        val pending = PhoneWatchConfigSyncer.loadState(app)
        assertFalse(pending.published)
        assertEquals(
            listOf(DataField.TIME, DataField.LAP_PACE, DataField.TIME),
            pending.last?.config?.dataScreens?.pages?.single()
        )
        failPut = false
        PhoneWatchConfigSyncer.refresh(app)
        PhoneWatchConfigSyncer.awaitIdle()
        assertTrue(PhoneWatchConfigSyncer.state.value.syncState.published)
        assertEquals(pending.last?.config, watchState.last?.config)
    }
}
