package com.runpro.wear

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.fit.FitExporter
import com.runpro.core.journal.JournalReader
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.StopReason
import com.runpro.core.recording.RecoveryMode
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.exercise.ExerciseReading
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.sync.FitOutbox
import com.runpro.core.sync.PhoneLink
import com.runpro.core.sync.RunHistoryStore
import com.runpro.tools.replay.Trace
import com.runpro.wear.sync.WatchStorage
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingServiceRecoveryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val services = mutableListOf<ServiceController<RecordingService>>()
    private val exercise = RecoveryExercise()
    private val syncPasses = AtomicInteger()
    private val syncWorker = Executors.newSingleThreadExecutor()

    @Before
    fun setup() {
        clearRecoveryFiles(app)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        shadowOf(app).grantPermissions(
            Manifest.permission.ACTIVITY_RECOGNITION,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS
        )
    }

    @After
    fun destroy() {
        services.forEach { it.destroy() }
        syncWorker.shutdownNow()
    }

    private fun service(): ServiceController<RecordingService> =
        Robolectric.buildService(RecordingService::class.java).also {
            it.get().createExercise = { exercise.controller(app) }
            it.get().requestPhoneSync = {
                syncWorker.execute {
                    FitOutbox(
                        WatchStorage.journals(app).toPath(),
                        WatchStorage.exports(app).toPath()
                    )
                        .sync(PhoneLink { null })
                    syncPasses.incrementAndGet()
                }
            }
            it.create()
            services += it
        }

    private fun RecordingService.binder() = onBind(null) as RecordingService.LocalBinder

    /** Real service journal killed without Stop after replaying the committed reconstruction. */
    private fun interruptedRun(paused: Boolean = false): Pair<RunId, ByteArray> {
        val trace = Trace.read(Path.of(System.getProperty("runpro.traces"), TRACE))
        val start = trace.records.first().time.elapsedRealtimeNanos
        ShadowSystemClock.advanceBy(Duration.ofNanos(start - SystemClock.elapsedRealtimeNanos()))
        val controller = service()
        val service = controller.get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        val binder = service.binder()
        awaitRecovery("running") {
            binder.state.value.phase == RunPhase.RUNNING &&
                exercise.updates != null
        }
        var previousDistance = 0.0
        trace.samples.forEach { sample ->
            ShadowSystemClock.advanceBy(
                Duration.ofNanos(
                    sample.time.elapsedRealtimeNanos - SystemClock.elapsedRealtimeNanos()
                )
            )
            val reading = when (sample) {
                is DistanceSample -> ExerciseReading.DistanceDelta(
                    sample.time.elapsedRealtimeNanos,
                    sample.time.elapsedRealtimeNanos,
                    sample.total.meters - previousDistance
                ).also { previousDistance = sample.total.meters }

                is SpeedSample -> ExerciseReading.Speed(
                    sample.time.elapsedRealtimeNanos,
                    sample.speed.metersPerSecond
                )

                else -> error("Unexpected reconstruction reading")
            }
            exercise.updates!!.onReadings(listOf(reading))
        }
        awaitRecovery("seven kilometres") { binder.state.value.totals.distance.meters >= 6999.9 }
        // A synced event makes the exact retained prefix deterministic, without stopping the run.
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.PAUSE), 0, 2)
        awaitRecovery("paused") { binder.state.value.phase == RunPhase.PAUSED }
        if (!paused) {
            service.onStartCommand(RecordingService.intent(app, ServiceCommand.RESUME), 0, 3)
            awaitRecovery("resumed") { binder.state.value.phase == RunPhase.RUNNING }
        }
        val id = binder.state.value.run!!.id
        val file = WatchStorage.journals(app).resolve("$id.journal")
        val prefix = file.readBytes()
        controller.destroy()
        services.remove(controller)
        // The worker abort closes the file without flushing its buffer.
        Thread.sleep(50)
        return id to prefix
    }

    @Test
    fun `sticky process restart resumes the real journal and adopts the surviving exercise`() {
        val (id, prefix) = interruptedRun()
        val service = service().get()
        service.onStartCommand(null, 0, 1)
        val binder = service.binder()
        awaitRecovery("restored") { binder.state.value.phase == RunPhase.RUNNING }
        assertEquals(id, binder.state.value.run!!.id)
        assertEquals(7000.0, binder.state.value.totals.distance.meters, 0.01)
        awaitRecovery("adopted") { exercise.registrations == 2 }
        assertEquals(1, exercise.starts)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            service.foregroundServiceType
        )
        val bytes = WatchStorage.journals(app).resolve("$id.journal").readBytes()
        assertArrayEquals(prefix, bytes.copyOf(prefix.size))
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        awaitRecovery("stopped") { binder.state.value.journalSaved }
        val contents = JournalReader.read(
            WatchStorage.journals(app).resolve("$id.journal").toPath()
        )
        assertEquals(1, contents.runEvents.count { it is RunEvent.Started })
        assertEquals(1, contents.runEvents.count { it is RunEvent.Stopped })
    }

    @Test
    fun `cold bind offers recovery once and resume preserves paused state and journal prefix`() {
        val (id, prefix) = interruptedRun(paused = true)
        val service = service().get()
        val binder = service.binder()
        awaitRecovery("choice") { binder.recovery.value.pending }
        assertEquals(RunPhase.IDLE, binder.state.value.phase)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        binder.recoverRun(RecoveryMode.RESUME_SAME_BOOT)
        binder.recoverRun(RecoveryMode.SAVE) // A duplicate tap cannot save the run being resumed.
        awaitRecovery("paused recovery") { binder.state.value.phase == RunPhase.PAUSED }
        assertEquals(id, binder.state.value.run!!.id)
        assertEquals(7000.0, binder.state.value.totals.distance.meters, 0.01)
        val bytes = WatchStorage.journals(app).resolve("$id.journal").readBytes()
        assertArrayEquals(prefix, bytes.copyOf(prefix.size))
        assertEquals(
            1,
            WatchStorage.journals(app).listFiles()!!.count {
                it.extension == "journal"
            }
        )
        assertFalse(binder.recovery.value.blocked)
        service.onStartCommand(Intent(app, RecordingService::class.java), 0, 2)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `an older journal without a boot marker is saved even when boot count is available`() {
        val (id, _) = interruptedRun()
        app.getSharedPreferences("journal-boots", Application.MODE_PRIVATE).edit().clear().commit()
        val revision = syncPasses.get()
        val binder = service().get().binder()
        awaitRecovery("legacy recovery") { !binder.recovery.value.blocked }
        assertEquals(RunPhase.IDLE, binder.state.value.phase)
        verifySaved(id, revision)
    }

    @Test
    fun `cold bind save closes at retained time exports verifies and queues phone sync`() {
        val (id, prefix) = interruptedRun()
        val service = service().get()
        val binder = service.binder()
        awaitRecovery("choice") { binder.recovery.value.pending }
        val revision = syncPasses.get()
        val file = WatchStorage.journals(app).resolve("$id.journal")
        val retained = JournalReader.read(file.toPath()).runEvents.last().time
        ShadowSystemClock.advanceBy(Duration.ofHours(1))
        binder.recoverRun(RecoveryMode.SAVE)
        awaitRecovery("saved") { binder.state.value.journalSaved }
        assertEquals(id, binder.state.value.run!!.id)
        assertEquals(retained, (binder.state.value.run!!.events.last() as RunEvent.Stopped).time)
        assertEquals(
            StopReason.RECOVERY,
            (binder.state.value.run!!.events.last() as RunEvent.Stopped).reason
        )
        assertArrayEquals(prefix, file.readBytes().copyOf(prefix.size))
        verifySaved(id, revision)
        awaitRecovery("surviving exercise ended") { !exercise.active }
        assertEquals(1, exercise.starts)
    }

    @Test
    fun `reboot cold launch automatically saves without comparing boot clocks`() {
        val (id, _) = interruptedRun()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 8)
        // Numerically larger new uptime still cannot prove the same boot.
        ShadowSystemClock.advanceBy(Duration.ofHours(10))
        val revision = syncPasses.get()
        val binder = service().get().binder()
        awaitRecovery("boot recovery") { !binder.recovery.value.blocked }
        assertEquals(RunPhase.IDLE, binder.state.value.phase)
        verifySaved(id, revision)
    }

    @Test
    fun `unknown boot identity automatically saves even on sticky restart`() {
        val (id, _) = interruptedRun()
        Settings.Global.putString(app.contentResolver, Settings.Global.BOOT_COUNT, null)
        val revision = syncPasses.get()
        val service = service().get()
        service.onStartCommand(null, 0, 1)
        awaitRecovery("saved unknown boot") { shadowOf(service).isStoppedBySelf }
        verifySaved(id, revision)
    }

    private fun verifySaved(id: RunId, revision: Int) {
        val journal = WatchStorage.journals(app).resolve("$id.journal").toPath()
        val fit = WatchStorage.exports(app).resolve("$id.fit").toPath()
        awaitRecovery("phone sync export") {
            fit.toFile().exists() &&
                syncPasses.get() > revision
        }
        assertTrue(JournalReader.read(journal).isStopped)
        FitExporter.verifyExisting(journal, fit)
        assertTrue(journal.toFile().exists()) // No phone ack: keep the journal (R3).
        val history = RunHistoryStore(journal.parent, fit.parent).list()
        assertEquals(id, history.single().runId)
        assertEquals(7000.0, history.single().summary!!.distance.meters, 0.01)
    }

    companion object {
        private const val TRACE = "2026-12-05-force-stop-recovery.jsonl.gz"
    }
}
