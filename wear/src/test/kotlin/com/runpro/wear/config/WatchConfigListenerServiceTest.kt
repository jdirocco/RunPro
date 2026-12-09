package com.runpro.wear.config

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.DataField
import com.runpro.core.model.DataScreens
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunId
import com.runpro.core.model.RunSettings
import com.runpro.core.model.Timestamp
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.core.recording.RunPhase
import com.runpro.core.sync.ConfigOrigin
import com.runpro.core.sync.WatchConfig
import com.runpro.core.sync.WatchConfigDecodeResult
import com.runpro.core.sync.WatchConfigSnapshot
import com.runpro.core.sync.WatchConfigSync
import com.runpro.core.sync.WatchConfigSyncProtocol
import com.runpro.wear.DataScreenPreferences
import com.runpro.wear.WorkoutPreferences
import com.runpro.wear.clearRecoveryFiles
import com.runpro.wear.config.WatchConfigListenerService.Companion.applyDataEvents
import com.runpro.wear.imu.ImuPreferences
import com.runpro.wear.sync.WatchStorage
import com.runpro.wear.tile.RunTileState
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

/** Watch side of the configuration sync (#223, ADR 0038): R6 threading and active-run isolation (R1/R2/R4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchConfigListenerServiceTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val workout = StructuredWorkout(
        id = "tempo",
        name = "Tempo",
        items = listOf(WorkoutStep(end = StepEnd.Time(1200)))
    )
    private val fromPhone = WatchConfig(
        runSettings = RunSettings(
            units = DisplayUnits.IMPERIAL,
            profile = UserProfile(maxHeartRate = 188),
            countdownSeconds = 3
        ),
        autoLapMeters = null,
        dataScreens = DataScreens(listOf(listOf(DataField.HEART_RATE, DataField.HR_ZONE))),
        imuMode = ImuMode.OFF
    )

    private class Put(val snapshot: WatchConfigSnapshot, val onMain: Boolean)

    private val puts = Collections.synchronizedList(mutableListOf<Put>())
    private val persistedOnMain = Collections.synchronizedList(mutableListOf<Boolean>())
    private val originalTransport = WatchConfigSyncer.transport
    private val originalRunActive = WatchConfigSyncer.runActive
    private val originalClock = WatchConfigSyncer.clockMillis

    @Before
    fun setUp() {
        WatchConfigSyncer.awaitIdle()
        listOf("config_sync", "workout", "data_screens", "imu").forEach {
            app.getSharedPreferences(it, Application.MODE_PRIVATE).edit().clear().commit()
        }
        clearRecoveryFiles(app)
        RunTileState.phase = RunPhase.IDLE
        WatchConfigSyncer.transport = {
            WatchConfigTransport { payload ->
                val decoded = WatchConfigSyncProtocol.decode(
                    payload
                ) as WatchConfigDecodeResult.Valid
                puts += Put(decoded.snapshot, Looper.getMainLooper().isCurrentThread)
            }
        }
        WatchConfigSyncer.beforePersist =
            { persistedOnMain += Looper.getMainLooper().isCurrentThread }
        WatchConfigSyncer.clockMillis = { NOW }
        WorkoutPreferences.write(app, WorkoutSettings(structuredWorkout = workout), commit = true)
    }

    @After
    fun tearDown() {
        WatchConfigSyncer.awaitIdle()
        WatchConfigSyncer.transport = originalTransport
        WatchConfigSyncer.runActive = originalRunActive
        WatchConfigSyncer.clockMillis = originalClock
        WatchConfigSyncer.beforePersist = {}
        RunTileState.phase = RunPhase.IDLE
        clearRecoveryFiles(app)
    }

    @Test
    fun `manifest routes only the config path to WatchConfigListenerService`() {
        val pm = app.packageManager
        val config = Intent(DataClient.ACTION_DATA_CHANGED, Uri.parse("wear://phone$PATH"))
            .setPackage(app.packageName)
        assertEquals(
            WatchConfigListenerService::class.java.name,
            requireNotNull(pm.resolveService(config, 0)).serviceInfo.name
        )
        val workouts = Intent(
            DataClient.ACTION_DATA_CHANGED,
            Uri.parse("wear://phone/runpro/workouts/x")
        )
            .setPackage(app.packageName)
        assertFalse(
            requireNotNull(pm.resolveService(workouts, 0)).serviceInfo.name ==
                WatchConfigListenerService::class.java.name
        )
    }

    @Test
    fun `a phone snapshot is persisted off the main thread, keeps the workout, is mirrored`() {
        val outcomes =
            onDataLayerThread { applyDataEvents(app, listOf(event(snapshot(at = 5_000L)))) }

        assertEquals(listOf(WatchConfigSync.Outcome.Applied(snapshot(at = 5_000L))), outcomes)
        assertEquals(listOf(false), persistedOnMain)
        assertEquals(fromPhone, WatchConfigSyncer.load(app))
        assertEquals(workout, WorkoutPreferences.load(app).structuredWorkout)
        assertNull(WorkoutPreferences.load(app).autoLapMeters)

        // The watch's own item now carries the phone snapshot verbatim, written on the config thread.
        WatchConfigSyncer.awaitIdle()
        assertEquals(1, puts.size)
        assertEquals(snapshot(at = 5_000L), puts.single().snapshot)
        assertFalse(puts.single().onMain)

        // Re-delivery of the same item is stale: nothing is written again.
        val again = onDataLayerThread { applyDataEvents(app, listOf(event(snapshot(at = 5_000L)))) }
        assertTrue(again.single() is WatchConfigSync.Outcome.Stale)
        assertEquals(listOf(false), persistedOnMain)
    }

    @Test
    fun `a watch edit on the main thread publishes from the config thread`() {
        val screens = DataScreens(listOf(listOf(DataField.CLOCK)))
        DataScreenPreferences.save(app, screens)
        WatchConfigSyncer.awaitIdle()

        val put = puts.single()
        assertFalse(put.onMain)
        assertEquals(ConfigOrigin.WATCH, put.snapshot.origin)
        assertEquals(NOW, put.snapshot.updatedAtEpochMillis)
        assertEquals(screens, put.snapshot.config.dataScreens)

        // Saving a non-synced choice (the selected workout) publishes nothing new.
        WorkoutPreferences.save(app, WorkoutPreferences.load(app).copy(structuredWorkout = null))
        WatchConfigSyncer.awaitIdle()
        assertEquals(1, puts.size)
    }

    @Test
    fun `a failed publish is retried by the next pass`() {
        WatchConfigSyncer.transport =
            { WatchConfigTransport { throw IOException("no Play services") } }
        ImuPreferences.save(app, ImuMode.ACCELEROMETER_AND_GYROSCOPE)
        WatchConfigSyncer.awaitIdle()
        assertNull(WatchConfigSyncer.loadState(app).last)

        WatchConfigSyncer.transport = {
            WatchConfigTransport { payload ->
                val decoded = WatchConfigSyncProtocol.decode(
                    payload
                ) as WatchConfigDecodeResult.Valid
                puts += Put(decoded.snapshot, Looper.getMainLooper().isCurrentThread)
            }
        }
        WatchConfigSyncer.request(app)
        WatchConfigSyncer.awaitIdle()
        assertEquals(ImuMode.ACCELEROMETER_AND_GYROSCOPE, puts.single().snapshot.config.imuMode)
        assertTrue(WatchConfigSyncer.loadState(app).published)
    }

    @Test
    fun `during a run a phone snapshot waits and never reaches the run (R1, R2, R4)`() {
        val before = WatchConfigSyncer.load(app)
        val machine = RecordingStateMachine()
        machine.handle(EngineInput.ConfigureWorkout(WorkoutPreferences.load(app)))
        machine.handle(EngineInput.Prepare(Timestamp(0, 0)))
        machine.handle(EngineInput.Start(Timestamp(0, 0)))
        val started = machine.state.workoutSettings
        RunTileState.phase = RunPhase.RUNNING

        val outcomes =
            onDataLayerThread { applyDataEvents(app, listOf(event(snapshot(at = 5_000L)))) }

        assertEquals(listOf(WatchConfigSync.Outcome.Deferred(snapshot(at = 5_000L))), outcomes)
        assertEquals(before, WatchConfigSyncer.load(app))
        assertTrue(persistedOnMain.isEmpty())
        // A late configure from the service cannot alter the recording run either.
        machine.handle(
            EngineInput.ConfigureWorkout(fromPhone.applyTo(WorkoutPreferences.load(app)))
        )
        assertEquals(started, machine.state.workoutSettings)

        // Still running: a pass keeps waiting.
        WatchConfigSyncer.request(app)
        WatchConfigSyncer.awaitIdle()
        assertEquals(before, WatchConfigSyncer.load(app))

        // The run is over: the next pass applies and mirrors it.
        RunTileState.phase = RunPhase.STOPPED
        WatchConfigSyncer.request(app)
        WatchConfigSyncer.awaitIdle()
        assertEquals(fromPhone, WatchConfigSyncer.load(app))
        assertEquals(listOf(false), persistedOnMain)
        assertEquals(snapshot(at = 5_000L), puts.last().snapshot)
        assertNull(WatchConfigSyncer.loadState(app).pending)
    }

    @Test
    fun `the warm-up also defers a phone snapshot`() {
        RunTileState.phase = RunPhase.PREPARING
        val outcome =
            onDataLayerThread { applyDataEvents(app, listOf(event(snapshot(at = 5_000L)))) }
        assertTrue(outcome.single() is WatchConfigSync.Outcome.Deferred)
        assertEquals(WorkoutSettings(structuredWorkout = workout), WorkoutPreferences.load(app))
    }

    @Test
    fun `a journal waiting for recovery defers a phone snapshot after a process restart`() {
        val journals = WatchStorage.journals(app).toPath()
        journals.toFile().mkdirs()
        JournalWriter.create(journals.resolve("interrupted.journal")).use {
            it.append(JournalRecord.RunStarted(RunId("interrupted"), Timestamp(0, 1_000L)))
        }
        val before = WatchConfigSyncer.load(app)

        val outcome =
            onDataLayerThread { applyDataEvents(app, listOf(event(snapshot(at = 5_000L)))) }

        assertTrue(outcome.single() is WatchConfigSync.Outcome.Deferred)
        assertEquals(before, WatchConfigSyncer.load(app))
    }

    @Test
    fun `malformed and unknown-version payloads change nothing`() {
        val future = WatchConfigSyncProtocol.encode(snapshot(at = 5_000L)).toString(Charsets.UTF_8)
            .replace("\"schemaVersion\":1", "\"schemaVersion\":2")
            .toByteArray()
        val before = WatchConfigSyncer.load(app)

        val outcomes = onDataLayerThread {
            applyDataEvents(
                app,
                listOf(
                    event(payload = future),
                    event(payload = "{\"schemaVersion\":1}".toByteArray()),
                    event(payload = null),
                    event(snapshot(at = 6_000L), path = "/runpro/config/other")
                )
            )
        }

        assertEquals(3, outcomes.size)
        assertTrue(outcomes.all { it is WatchConfigSync.Outcome.Rejected })
        assertEquals(before, WatchConfigSyncer.load(app))
        assertNull(WatchConfigSyncer.loadState(app).last)
        assertTrue(persistedOnMain.isEmpty())
    }

    private fun snapshot(at: Long) = WatchConfigSnapshot(fromPhone, at, ConfigOrigin.PHONE)

    /** Play services delivers Data Layer events on a binder thread, never the main thread. */
    private fun <T> onDataLayerThread(block: () -> T): T {
        var result: Result<T>? = null
        thread(name = "data-layer") { result = runCatching(block) }.join()
        return requireNotNull(result).getOrThrow()
    }

    private fun event(
        snapshot: WatchConfigSnapshot? = null,
        payload: ByteArray? = snapshot?.let(WatchConfigSyncProtocol::encode),
        path: String = PATH
    ): DataEvent {
        val uri = Uri.parse("wear://phone-node$path")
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
        const val PATH = WatchConfigSyncProtocol.PATH
        const val NOW = 1_765_000_000_000L
    }
}
