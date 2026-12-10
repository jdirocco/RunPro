package com.runpro.mobile.watch

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import com.runpro.core.sync.ConfigOrigin
import com.runpro.core.sync.WatchConfig
import com.runpro.core.sync.WatchConfigDecodeResult
import com.runpro.core.sync.WatchConfigSnapshot
import com.runpro.core.sync.WatchConfigSync
import com.runpro.core.sync.WatchConfigSyncProtocol
import java.io.IOException
import java.util.Collections
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Phone side of bidirectional watch config sync (#224, ADR 0038): bootstrap safety, LWW, and R6 threading. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class PhoneWatchConfigSyncTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val originalTransport = PhoneWatchConfigSyncer.transport
    private val originalClock = PhoneWatchConfigSyncer.clockMillis
    private val persistedOnMain = Collections.synchronizedList(mutableListOf<Boolean>())

    private class FakeTransport : PhoneWatchConfigTransport {
        var nodes: List<WatchNode> = listOf(WatchNode("watch-1", "Galaxy Watch 5 Pro", true))
        var remotePayloads: List<ByteArray> = emptyList()
        var failPut: Boolean = false
        val puts = Collections.synchronizedList(mutableListOf<PutRecord>())

        override fun connectedNodes(): List<WatchNode> = nodes

        override fun readAll(): List<ByteArray> = remotePayloads

        override fun put(payload: ByteArray) {
            if (failPut) throw IOException("DataClient unavailable")
            val decoded = WatchConfigSyncProtocol.decode(payload) as WatchConfigDecodeResult.Valid
            puts += PutRecord(decoded.snapshot, Looper.getMainLooper().isCurrentThread)
        }
    }

    private data class PutRecord(val snapshot: WatchConfigSnapshot, val onMain: Boolean)

    private lateinit var fakeTransport: FakeTransport

    @Before
    fun setUp() {
        fakeTransport = FakeTransport()
        PhoneWatchConfigSyncer.resetForTest(app)
        PhoneWatchConfigSyncer.transport = { fakeTransport }
        PhoneWatchConfigSyncer.clockMillis = { NOW }
        PhoneWatchConfigSyncer.beforePersist = {
            persistedOnMain += Looper.getMainLooper().isCurrentThread
        }
    }

    @After
    fun tearDown() {
        PhoneWatchConfigSyncer.resetForTest(app)
        PhoneWatchConfigSyncer.transport = originalTransport
        PhoneWatchConfigSyncer.clockMillis = originalClock
        PhoneWatchConfigSyncer.beforePersist = {}
    }

    @Test
    fun `manifest routes only the watch config path to PhoneWatchConfigListenerService`() {
        val pm = app.packageManager
        val configIntent = Intent(
            DataClient.ACTION_DATA_CHANGED,
            Uri.parse("wear://watch-1${WatchConfigSyncProtocol.PATH}")
        ).setPackage(app.packageName)
        assertEquals(
            PhoneWatchConfigListenerService::class.java.name,
            requireNotNull(pm.resolveService(configIntent, 0)).serviceInfo.name
        )
        val otherIntent = Intent(
            DataClient.ACTION_DATA_CHANGED,
            Uri.parse("wear://watch-1/runpro/workouts/easy")
        ).setPackage(app.packageName)
        assertNull(pm.resolveService(otherIntent, 0))
    }

    @Test
    fun `fresh phone respects watch-bootstrap safety and never pushes defaults`() {
        PhoneWatchConfigSyncer.refresh(app)
        PhoneWatchConfigSyncer.awaitIdle()

        val uiState = PhoneWatchConfigSyncer.state.value
        assertTrue(uiState.awaitingWatch)
        assertEquals(WatchConnectionStatus.CONNECTED, uiState.connectionStatus)
        assertEquals("Galaxy Watch 5 Pro", uiState.connectedNodes.single().displayName)
        assertTrue(fakeTransport.puts.isEmpty())

        // Even an explicit update attempt before watch bootstrap does not push phone defaults.
        PhoneWatchConfigSyncer.updateConfig(app) {
            it.copy(runSettings = it.runSettings.copy(autoPause = true))
        }
        PhoneWatchConfigSyncer.awaitIdle()
        assertTrue(fakeTransport.puts.isEmpty())
        assertTrue(PhoneWatchConfigSyncer.state.value.awaitingWatch)
    }

    @Test
    fun `refresh adopts watch snapshot, mirrors off main thread, and subsequent edits push`() {
        val watchConfig = WatchConfig(
            runSettings = RunSettings(
                units = DisplayUnits.METRIC,
                profile = UserProfile(maxHeartRate = 188, restingHeartRate = 48),
                theme = DisplayTheme.DARK
            ),
            autoLapMeters = 1000.0,
            imuMode = ImuMode.ACCELEROMETER
        )
        val watchSnapshot = WatchConfigSnapshot(
            config = watchConfig,
            updatedAtEpochMillis = 5_000L,
            origin = ConfigOrigin.WATCH
        )
        fakeTransport.remotePayloads = listOf(WatchConfigSyncProtocol.encode(watchSnapshot))

        PhoneWatchConfigSyncer.refresh(app)
        PhoneWatchConfigSyncer.awaitIdle()

        val adopted = PhoneWatchConfigSyncer.state.value
        assertFalse(adopted.awaitingWatch)
        assertEquals(watchSnapshot, adopted.syncState.last)
        assertTrue(adopted.syncState.published)
        // Mirrored verbatim on phone item off the main thread.
        assertEquals(1, fakeTransport.puts.size)
        assertEquals(watchSnapshot, fakeTransport.puts.single().snapshot)
        assertFalse(fakeTransport.puts.single().onMain)
        assertTrue(persistedOnMain.all { !it })

        // User edits a setting on the phone: stamps PHONE origin and pushes over DataClient.
        PhoneWatchConfigSyncer.updateConfig(app) {
            it.copy(
                runSettings = it.runSettings.copy(autoPause = true, theme = DisplayTheme.LIGHT),
                imuMode = ImuMode.ACCELEROMETER_AND_GYROSCOPE
            )
        }
        PhoneWatchConfigSyncer.awaitIdle()

        assertEquals(2, fakeTransport.puts.size)
        val pushed = fakeTransport.puts.last()
        assertFalse(pushed.onMain)
        assertEquals(ConfigOrigin.PHONE, pushed.snapshot.origin)
        assertEquals(NOW, pushed.snapshot.updatedAtEpochMillis)
        assertTrue(pushed.snapshot.config.runSettings.autoPause)
        assertEquals(DisplayTheme.LIGHT, pushed.snapshot.config.runSettings.theme)
        assertEquals(ImuMode.ACCELEROMETER_AND_GYROSCOPE, pushed.snapshot.config.imuMode)
        assertTrue(PhoneWatchConfigSyncer.state.value.syncState.published)
    }

    @Test
    fun `failed push retains local edit as pending and retries on next refresh`() {
        val watchSnapshot = WatchConfigSnapshot(WatchConfig(), 5_000L, ConfigOrigin.WATCH)
        fakeTransport.remotePayloads = listOf(WatchConfigSyncProtocol.encode(watchSnapshot))
        PhoneWatchConfigSyncer.refresh(app)
        PhoneWatchConfigSyncer.awaitIdle()

        fakeTransport.failPut = true
        PhoneWatchConfigSyncer.updateConfig(app) {
            it.copy(runSettings = it.runSettings.copy(debugTrace = true))
        }
        PhoneWatchConfigSyncer.awaitIdle()

        val pending = PhoneWatchConfigSyncer.state.value
        assertTrue(pending.config.runSettings.debugTrace)
        assertTrue(pending.hasPendingPush)
        assertTrue(pending.syncError != null)

        // Watch recovers: manual refresh pushes the pending phone snapshot without losing it.
        fakeTransport.failPut = false
        PhoneWatchConfigSyncer.refresh(app)
        PhoneWatchConfigSyncer.awaitIdle()

        val synced = PhoneWatchConfigSyncer.state.value
        assertFalse(synced.hasPendingPush)
        assertNull(synced.syncError)
        assertTrue(fakeTransport.puts.last().snapshot.config.runSettings.debugTrace)
        assertEquals(ConfigOrigin.PHONE, fakeTransport.puts.last().snapshot.origin)
    }

    @Test
    fun `incoming watch DataEvent updates phone off main thread and rejects stale or corrupt`() {
        val initial = WatchConfigSnapshot(
            WatchConfig(runSettings = RunSettings(countdownSeconds = 3)),
            10_000L,
            ConfigOrigin.WATCH
        )
        val outcomes = onDataLayerThread {
            PhoneWatchConfigListenerService.applyDataEvents(app, listOf(event(initial)))
        }
        assertEquals(listOf(WatchConfigSync.Outcome.Applied(initial)), outcomes)
        PhoneWatchConfigSyncer.awaitIdle()
        assertEquals(3, PhoneWatchConfigSyncer.state.value.config.runSettings.countdownSeconds)
        assertEquals(1, fakeTransport.puts.size)
        assertEquals(initial, fakeTransport.puts.single().snapshot)

        // Echo / tie and older snapshots are stale; malformed payloads are rejected.
        val older = WatchConfigSnapshot(
            WatchConfig(runSettings = RunSettings(countdownSeconds = 10)),
            9_000L,
            ConfigOrigin.WATCH
        )
        val ignored = onDataLayerThread {
            PhoneWatchConfigListenerService.applyDataEvents(
                app,
                listOf(
                    event(initial),
                    event(older),
                    event(payload = "{\"schemaVersion\":99}".toByteArray()),
                    event(initial, path = "/runpro/other")
                )
            )
        }
        assertTrue(ignored[0] is WatchConfigSync.Outcome.Stale)
        assertTrue(ignored[1] is WatchConfigSync.Outcome.Stale)
        assertTrue(ignored[2] is WatchConfigSync.Outcome.Rejected)
        assertEquals(3, ignored.size)
        assertEquals(3, PhoneWatchConfigSyncer.state.value.config.runSettings.countdownSeconds)
    }

    private fun <T> onDataLayerThread(block: () -> T): T {
        var result: Result<T>? = null
        thread(name = "data-layer") { result = runCatching(block) }.join()
        return requireNotNull(result).getOrThrow()
    }

    private fun event(
        snapshot: WatchConfigSnapshot? = null,
        payload: ByteArray? = snapshot?.let(WatchConfigSyncProtocol::encode),
        path: String = WatchConfigSyncProtocol.PATH
    ): DataEvent {
        val uri = Uri.parse("wear://watch-1$path")
        val item = object : DataItem {
            override fun getUri(): Uri = uri
            override fun getData(): ByteArray? = payload
            override fun setData(data: ByteArray?): DataItem = this
            override fun getAssets(): MutableMap<String, DataItemAsset> = mutableMapOf()
            override fun freeze(): DataItem = this
            override fun isDataValid(): Boolean = true
        }
        return object : DataEvent {
            override fun getDataItem(): DataItem = item
            override fun getType(): Int = DataEvent.TYPE_CHANGED
            override fun freeze(): DataEvent = this
            override fun isDataValid(): Boolean = true
        }
    }

    private companion object {
        const val NOW = 1_765_000_000_000L
    }
}
