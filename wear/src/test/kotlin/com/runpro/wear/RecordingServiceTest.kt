package com.runpro.wear

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.wear.ongoing.OngoingActivity
import com.runpro.core.journal.JournalReader
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.recording.service.SummaryHold
import com.runpro.core.recording.service.WarmUpTimeout
import com.runpro.wear.sync.WatchStorage
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun grant(vararg permissions: String) = shadowOf(app).grantPermissions(*permissions)

    private fun grantAll() = grant(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.BODY_SENSORS,
        Manifest.permission.ACTIVITY_RECOGNITION,
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.POST_NOTIFICATIONS
    )

    private val services = mutableListOf<ServiceController<RecordingService>>()

    private fun service() = Robolectric.buildService(RecordingService::class.java).create().also {
        services +=
            it
    }

    @After
    fun destroyServices() {
        services.forEach { it.destroy() }
    }

    /** Waits for the engine thread, then runs what it posted to the main thread. */
    private fun RecordingService.awaitPhase(phase: RunPhase) {
        val binder = onBind(null) as RecordingService.LocalBinder
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (binder.state.value.phase != phase && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertEquals(phase, binder.state.value.phase)
        Thread.sleep(50)
        ShadowLooper.idleMainLooper()
    }

    private fun awaitMain(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue(condition())
    }

    @Test
    fun `service startup appends historical process exits to the sensor log`() {
        val manager = app.getSystemService(ActivityManager::class.java)
        shadowOf(manager).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(app.packageName)
                .setTimestamp(1_797_079_633_000L)
                .setReason(android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED)
                .setDescription("installPackageLI")
                .setImportance(100)
                .build()
        )
        service()
        val expected = "previous process exit 2026-12-12T12:47:13Z " +
            "reason=PACKAGE_UPDATED (installPackageLI) importance=100"
        awaitMain {
            WatchStorage.sensorLog(app).listFiles().orEmpty()
                .any { file -> file.readText().contains(expected) }
        }
    }

    @Test
    fun `mute survives activity unbind screen-off ticks and pause then resets on next start`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)
        val first = service.onBind(null) as RecordingService.LocalBinder
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.MUTE_ALERTS), 0, 2)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!first.state.value.alertsMuted && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(first.state.value.alertsMuted)
        service.onUnbind(null)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.PAUSE), 0, 3)
        service.awaitPhase(RunPhase.PAUSED)
        val rebound = service.onBind(null) as RecordingService.LocalBinder
        assertTrue(rebound.state.value.alertsMuted)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.UNMUTE_ALERTS), 0, 4)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.RESUME), 0, 5)
        service.awaitPhase(RunPhase.RUNNING)
        assertFalse(rebound.state.value.alertsMuted)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.MUTE_ALERTS), 0, 6)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 7)
        service.awaitPhase(RunPhase.STOPPED)
        assertTrue(rebound.state.value.alertsMuted)
        assertTrue(rebound.state.value.journalSaved)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 8)
        service.awaitPhase(RunPhase.RUNNING)
        assertFalse(rebound.state.value.alertsMuted)
    }

    @Test
    fun `saved settings apply to the next run and never mutate the active snapshot`() {
        grantAll()
        val selected =
            WorkoutSettings(runSettings = RunSettings(profile = UserProfile(190, 50, 72.5)))
        WorkoutPreferences.save(app, selected)
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)
        val binder = service.onBind(null) as RecordingService.LocalBinder
        assertEquals(selected, binder.state.value.workoutSettings)
        WorkoutPreferences.save(app, WorkoutSettings())
        assertEquals(selected, binder.state.value.workoutSettings)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        service.awaitPhase(RunPhase.STOPPED)
        val file = WatchStorage.journals(app).resolve("${binder.state.value.run!!.id}.journal")
        val start = JournalReader.read(file.toPath()).records.first() as
            com.runpro.core.journal.JournalRecord.RunStarted
        assertEquals(selected, start.workout)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 3)
        service.awaitPhase(RunPhase.RUNNING)
        assertEquals(WorkoutSettings(), binder.state.value.workoutSettings)
    }

    @Test
    fun `start enters the foreground with every granted type and records`() {
        grantAll()
        val service = service().get()

        val result = service.onStartCommand(
            RecordingService.intent(app, ServiceCommand.START),
            0,
            1
        )

        assertEquals(Service.START_STICKY, result)
        val shadow = shadowOf(service)
        assertNotNull(shadow.lastForegroundNotification)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            service.foregroundServiceType
        )
        service.awaitPhase(RunPhase.RUNNING)
        assertFalse(shadow.isStoppedBySelf)
    }

    @Test
    fun `a missing permission drops its type instead of crashing the service`() {
        grant(Manifest.permission.ACTIVITY_RECOGNITION)
        val service = service().get()

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)

        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH, service.foregroundServiceType)
        service.awaitPhase(RunPhase.RUNNING)
    }

    @Test
    fun `without any permission the run does not start and the service stops`() {
        val service = service().get()

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)

        assertNull(shadowOf(service).lastForegroundNotification)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(WatchStorage.journals(app).exists())
    }

    @Test
    fun `stop ends the run and leaves the foreground, but keeps the summary until it is left`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)

        service.awaitPhase(RunPhase.STOPPED)
        awaitMain { shadowOf(service).isForegroundStopped }
        // #213: an unbind (screen-off, ambient) must not take the summary with the service.
        assertFalse(shadowOf(service).isStoppedBySelf)
        val binder = service.onBind(null) as RecordingService.LocalBinder
        val file = WatchStorage.journals(app).resolve("${binder.state.value.run!!.id}.journal")

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.DISMISS), 0, 3)

        service.awaitPhase(RunPhase.IDLE)
        awaitMain { shadowOf(service).isStoppedBySelf }
        // R3: leaving the summary deletes nothing; only the runner's confirmed Discard does.
        assertTrue(JournalReader.read(file.toPath()).isStopped)
    }

    private fun runNotification(): Notification? {
        val manager = app.getSystemService(NotificationManager::class.java)
        return shadowOf(manager).getNotification(RunNotification.NOTIFICATION_ID)
    }

    private fun ongoingText() = OngoingActivity.recoverOngoingActivity(app)
        ?.status?.getText(app, 0L)?.toString()

    /** #311: without an Ongoing Activity One UI Watch goes to the watch face 20 s after the screen dims. */
    @Test
    fun `the summary keeps its Ongoing Activity until it is left`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        service.awaitPhase(RunPhase.STOPPED)
        awaitMain { shadowOf(service).isForegroundStopped }

        assertEquals(app.getString(R.string.run_stopped), ongoingText())
        val held = requireNotNull(runNotification())
        assertTrue(held.flags and Notification.FLAG_ONGOING_EVENT != 0)
        // If the process dies, the system removes it, but never before the summary itself ends.
        assertTrue(held.timeoutAfter > SummaryHold.DEFAULT_LIMIT.inWholeMilliseconds)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.DISMISS), 0, 3)
        service.awaitPhase(RunPhase.IDLE)
        awaitMain { shadowOf(service).isStoppedBySelf }
        assertNull(runNotification())
    }

    @Test
    fun `a new run from the summary takes over its notification without the timeout`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        service.awaitPhase(RunPhase.STOPPED)
        awaitMain { shadowOf(service).isForegroundStopped }

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 3)
        service.awaitPhase(RunPhase.RUNNING)

        assertFalse(shadowOf(service).isForegroundStopped)
        awaitMain { ongoingText()?.contains(app.getString(R.string.run_recording)) == true }
        assertEquals(0L, runNotification()?.timeoutAfter)
    }

    @Test
    fun `a summary notification left by a killed process is removed by the next service`() {
        grantAll()
        RunNotification(app).apply {
            createChannel()
            update(RunState(phase = RunPhase.STOPPED), SummaryHold.DEFAULT_LIMIT)
        }
        assertNotNull(runNotification())

        service()

        assertNull(runNotification())
    }

    @Test
    fun `a summary left alone is released after the limit and its journal is kept`() {
        grantAll()
        val service = service().get()
        service.summaryHold = SummaryHold(limit = 1.seconds)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)
        val binder = service.onBind(null) as RecordingService.LocalBinder
        val file = WatchStorage.journals(app).resolve("${binder.state.value.run!!.id}.journal")
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        service.awaitPhase(RunPhase.STOPPED)

        // Robolectric's boot clock stands still: move it on while the real ticker runs once a second.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (binder.state.value.phase == RunPhase.STOPPED && System.nanoTime() < deadline) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            ShadowLooper.idleMainLooper()
            Thread.sleep(50)
        }
        service.awaitPhase(RunPhase.IDLE)

        awaitMain { shadowOf(service).isStoppedBySelf }
        assertNull(runNotification())
        assertTrue(JournalReader.read(file.toPath()).isStopped)
    }

    @Test
    fun `a new run started from the summary keeps the service and the foreground`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        service.awaitPhase(RunPhase.STOPPED)
        awaitMain { shadowOf(service).isForegroundStopped }

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.PREPARE), 0, 3)

        service.awaitPhase(RunPhase.PREPARING)
        // The reset before the warm-up may publish IDLE when the engine wakes between inputs; it must not
        // end the new warm-up's service (RecordingService keeps it while a run is requested).
        repeat(5) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertFalse(shadowOf(service).isForegroundStopped)
        service.awaitPhase(RunPhase.PREPARING)
    }

    @Test
    fun `R1 - leaving a summary late never touches a recording run`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.DISMISS), 0, 2)

        service.awaitPhase(RunPhase.RUNNING)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `prepare warms up in the foreground and start begins the prepared run`() {
        grantAll()
        val service = service().get()

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.PREPARE), 0, 1)

        service.awaitPhase(RunPhase.PREPARING)
        assertNotNull(shadowOf(service).lastForegroundNotification)
        assertFalse(shadowOf(service).isStoppedBySelf)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 2)

        service.awaitPhase(RunPhase.RUNNING)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `cancel during the warm-up leaves the foreground without a run`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.PREPARE), 0, 1)
        service.awaitPhase(RunPhase.PREPARING)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.CANCEL), 0, 2)

        service.awaitPhase(RunPhase.IDLE)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
        val binder = service.onBind(null) as RecordingService.LocalBinder
        assertNull(binder.state.value.run)
    }

    @Test
    fun `a warm-up left alone ends on its own and leaves the foreground`() {
        grantAll()
        val service = service().get()
        service.warmUpTimeout = WarmUpTimeout(limit = 1.seconds)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.PREPARE), 0, 1)
        service.awaitPhase(RunPhase.PREPARING)

        // Robolectric's boot clock stands still: move it on while the real ticker runs once a second.
        val binder = service.onBind(null) as RecordingService.LocalBinder
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (binder.state.value.phase == RunPhase.PREPARING && System.nanoTime() < deadline) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            Thread.sleep(50)
        }
        service.awaitPhase(RunPhase.IDLE)

        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(binder.state.value.run)
        assertFalse(WatchStorage.journals(app).exists())
    }

    @Test
    fun `the warm-up timeout never ends a recording run`() {
        grantAll()
        val service = service().get()
        service.warmUpTimeout = WarmUpTimeout(limit = 1.seconds)
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)

        repeat(25) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            Thread.sleep(100)
        }

        service.awaitPhase(RunPhase.RUNNING)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `cancel during a run keeps recording`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        service.awaitPhase(RunPhase.RUNNING)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.CANCEL), 0, 2)

        service.awaitPhase(RunPhase.RUNNING)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `service writes a closed stopped journal to the phone outbox for each run`() {
        grantAll()
        val service = service().get()
        assertFalse(WatchStorage.journals(app).exists())
        repeat(2) { index ->
            service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
            service.awaitPhase(RunPhase.RUNNING)
            val binder = service.onBind(null) as RecordingService.LocalBinder
            val id = binder.state.value.run!!.id
            val file = WatchStorage.journals(app).resolve("$id.journal")
            assertEquals(id, JournalReader.read(file.toPath()).runId)
            service.onStartCommand(RecordingService.intent(app, ServiceCommand.PAUSE), 0, 2)
            service.awaitPhase(RunPhase.PAUSED)
            service.onStartCommand(RecordingService.intent(app, ServiceCommand.RESUME), 0, 3)
            service.awaitPhase(RunPhase.RUNNING)
            service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 4)
            service.awaitPhase(RunPhase.STOPPED)
            assertTrue(binder.state.value.journalSaved)
            assertFalse(binder.state.value.journalFailed)
            assertNull(binder.failure.value)
            val journal = JournalReader.read(file.toPath())
            assertEquals(binder.state.value.run!!.events, journal.runEvents)
            assertEquals(4, journal.runEvents.size)
            assertTrue(journal.runEvents.last() is RunEvent.Stopped)
            assertFalse(file.resolveSibling("${file.name}.reserve").exists())
            assertEquals(
                index + 1,
                WatchStorage.journals(app).listFiles()!!.count {
                    it.extension ==
                        "journal"
                }
            )
        }
    }

    @Test
    fun `a sticky restart with nothing to restore stops the service`() {
        grantAll()
        val service = service().get()
        service.onStartCommand(null, 0, 1)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!shadowOf(service).isStoppedBySelf && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(shadowOf(service).isForegroundStopped)
    }

    @Test
    fun `pause without a run does not leave a notification behind`() {
        grantAll()
        val service = service().get()

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.PAUSE), 0, 1)

        assertNull(shadowOf(service).lastForegroundNotification)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }
}
