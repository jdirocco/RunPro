package com.runpro.wear

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.wear.ambient.AmbientLifecycleObserver
import com.runpro.core.journal.JournalReader
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.sync.WatchStorage
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class MainActivityRecoveryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val services = mutableListOf<ServiceController<RecordingService>>()

    @get:Rule val compose = createEmptyComposeRule()

    @Before
    fun setup() {
        clearRecoveryFiles(app)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
    }

    @After
    fun destroy() {
        services.forEach { it.destroy() }
    }

    private fun service() = Robolectric.buildService(RecordingService::class.java).create().also {
        services +=
            it
    }

    private fun interruptedRun(): String {
        // Use the real boot-marking factory. A force-stop retains its synced start and checkpoint.
        val recovery =
            WatchRunRecovery(
                app,
                android.os.Handler(
                    android.os.Looper.getMainLooper()
                )
            )
        val now = Timestamp(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())
        val id = recovery.createSession().use {
            it.handle(com.runpro.core.recording.EngineInput.Prepare(now))
            it.handle(com.runpro.core.recording.EngineInput.Start(now))
            it.state.run!!.id.toString()
        }
        recovery.close()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        return id
    }

    private fun bind(service: RecordingService): RecordingService.LocalBinder {
        val binder = service.onBind(null) as RecordingService.LocalBinder
        shadowOf(
            app
        ).setComponentNameAndServiceForBindService(
            ComponentName(app, RecordingService::class.java),
            binder
        )
        return binder
    }

    @Test
    fun `manual cold launch shows fixed recovery choice and Resume run restores the same run`() {
        val id = interruptedRun()
        val binder = bind(service().get())
        awaitRecovery("prompt ready") { binder.recovery.value.pending }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithTag("run-recovery").assertIsDisplayed()
            compose.onNodeWithText("Resume run").assertIsDisplayed()
            compose.onNodeWithText("Save and finish").assertIsDisplayed()
            compose.onNodeWithText("Discard").assertIsDisplayed()
            compose.onNodeWithTag("scrolling-list").assertDoesNotExist()
            var moved = false
            scenario.onActivity {
                it.moveToBack = {
                    moved = true
                    true
                }
                it.ambientCallback.onEnterAmbient(
                    AmbientLifecycleObserver.AmbientDetails(false, false)
                )
            }
            assertFalse(moved)
            compose.onNodeWithTag("recovery-resume").performClick()
            awaitRecovery("same run resumed") { binder.state.value.phase == RunPhase.RUNNING }
            compose.onNodeWithTag("data-page").assertIsDisplayed()
            compose.onNodeWithTag("run-recovery").assertDoesNotExist()
            assertEquals(id, binder.state.value.run!!.id.toString())
            assertTrue(
                generateSequence { shadowOf(app).nextStartedService }.any {
                    it.component?.className == RecordingService::class.java.name &&
                        it.action == null
                }
            )
        }
    }

    @Test
    fun `field reboot prompt keeps one binding through the observed service churn windows`() {
        interruptedRun()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 8)
        val binder = bind(service().get())
        awaitRecovery("prompt ready") { binder.recovery.value.pending }
        val schedule = JSONObject(
            Path.of(
                System.getProperty("runpro.traces"),
                "2026-12-12-reboot-recovery.json"
            ).toFile().readText()
        ).getJSONArray("windows")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val connection = shadowOf(app).boundServiceConnections.single()
            var stops = 0
            for (window in 0 until schedule.length()) {
                val events = schedule.getJSONObject(window).getJSONArray("events")
                var previous = events.getJSONObject(0).getLong("elapsed_ms")
                for (index in 0 until events.length()) {
                    val event = events.getJSONObject(index)
                    val elapsed = event.getLong("elapsed_ms")
                    ShadowSystemClock.advanceBy(Duration.ofMillis(elapsed - previous))
                    previous = elapsed
                    when (event.getString("message")) {
                        "service destroyed" -> {
                            scenario.moveToState(Lifecycle.State.CREATED)
                            stops++
                        }

                        "service started" -> scenario.moveToState(Lifecycle.State.RESUMED)
                    }
                    assertEquals(listOf(connection), shadowOf(app).boundServiceConnections)
                    assertTrue(binder.recovery.value.pending)
                }
            }
            assertEquals(6, stops)
            compose.onNodeWithTag("recovery-save").assertIsDisplayed()
            awaitRecovery("screen shown logged") {
                WatchStorage.sensorLog(app).listFiles().orEmpty().any {
                    "recovery screen shown journal=" in it.readText()
                }
            }
        }
        assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
    }

    @Test
    fun `a check never claims an interrupted run and shows Home when nothing is pending`() {
        val gate = CountDownLatch(1)
        RecoveryScanner.of(app).beforeScan = { gate.await() }
        val binder = bind(service().get())
        assertTrue(binder.recovery.value.checking)
        compose.mainClock.autoAdvance = false
        ActivityScenario.launch(MainActivity::class.java).use {
            // The activity binds on the main looper; a few frames stay well inside the notice delay.
            repeat(SETTLE_FRAMES) {
                ShadowLooper.idleMainLooper()
                compose.mainClock.advanceTimeByFrame()
            }
            compose.onNodeWithTag("run-recovery").assertExists()
            compose.onNodeWithText("Interrupted run").assertDoesNotExist()
            compose.onNodeWithText("Checking saved runs…").assertDoesNotExist()
            compose.mainClock.advanceTimeBy(CHECKING_NOTICE_DELAY_MS)
            compose.onNodeWithText("Checking saved runs…").assertIsDisplayed()
            compose.onNodeWithText("Interrupted run").assertDoesNotExist()
            gate.countDown()
            awaitRecovery("checked") { !binder.recovery.value.blocked }
            compose.mainClock.autoAdvance = true
            compose.onNodeWithTag("run-recovery").assertDoesNotExist()
            compose.onNodeWithTag("home").assertIsDisplayed()
        }
    }

    @Test
    fun `an empty scan releases the retained binding while the activity is stopped`() {
        val gate = CountDownLatch(1)
        RecoveryScanner.of(app).beforeScan = { gate.await() }
        val binder = bind(service().get())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(1, shadowOf(app).boundServiceConnections.size)
            gate.countDown()
            awaitRecovery("idle binding released without waking the screen") {
                !binder.recovery.value.blocked && shadowOf(app).boundServiceConnections.isEmpty()
            }
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithTag("home").assertIsDisplayed()
            assertEquals(1, shadowOf(app).boundServiceConnections.size)
        }
    }

    @Test
    fun `after a stopped run a new bind shows Home at once`() {
        val first = service()
        first.get().onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        val running = first.get().onBind(null) as RecordingService.LocalBinder
        awaitRecovery("running") { running.state.value.phase == RunPhase.RUNNING }
        first.get().onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        awaitRecovery("stopped") { running.state.value.journalSaved }
        first.destroy()
        services.remove(first)
        val binder = bind(service().get())
        assertFalse(binder.recovery.value.blocked)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithTag("run-recovery").assertDoesNotExist()
            compose.onNodeWithTag("home").assertIsDisplayed()
        }
    }

    @Test
    fun `Save and finish syncs the retained run and does not start a second journal`() {
        val id = interruptedRun()
        val binder = bind(service().get())
        awaitRecovery("prompt ready") { binder.recovery.value.pending }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithTag("recovery-save").performClick()
            awaitRecovery("saved") { binder.state.value.journalSaved }
            compose.onNodeWithTag("run-recovery").assertDoesNotExist()
            val file = WatchStorage.journals(app).resolve("$id.journal")
            assertTrue(JournalReader.read(file.toPath()).isStopped)
            assertEquals(
                1,
                WatchStorage.journals(app).listFiles()!!.count {
                    it.extension ==
                        "journal"
                }
            )
        }
    }

    @Test
    fun `reboot cold launch offers Save and Discard without Resume and Discard shows Home`() {
        val id = interruptedRun()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 8)
        val binder = bind(service().get())
        awaitRecovery("prompt ready") { binder.recovery.value.pending }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithTag("run-recovery").assertIsDisplayed()
            compose.onNodeWithText("Save and finish").assertIsDisplayed()
            compose.onNodeWithText("Discard").assertIsDisplayed()
            compose.onNodeWithTag("recovery-resume").assertDoesNotExist()
            var moved = false
            scenario.onActivity {
                it.moveToBack = {
                    moved = true
                    true
                }
                it.ambientCallback.onEnterAmbient(
                    AmbientLifecycleObserver.AmbientDetails(false, false)
                )
            }
            assertFalse(moved)

            compose.onNodeWithTag("recovery-discard").performClick()
            compose.onNodeWithText("Discard run permanently?").assertIsDisplayed()
            compose.onNodeWithTag("confirm-discard-keep").performClick()
            compose.onNodeWithTag("recovery-save").assertIsDisplayed()

            compose.onNodeWithTag("recovery-discard").performClick()
            compose.onNodeWithTag("confirm-discard-delete").performClick()
            awaitRecovery("discarded") { !binder.recovery.value.blocked }
            compose.onNodeWithTag("run-recovery").assertDoesNotExist()
            compose.onNodeWithTag("home").assertIsDisplayed()
            assertFalse(WatchStorage.journals(app).resolve("$id.journal").exists())
        }
    }

    companion object {
        private const val SETTLE_FRAMES = 5
    }
}
