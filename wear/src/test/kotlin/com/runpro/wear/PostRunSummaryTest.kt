package com.runpro.wear

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.wear.ambient.AmbientLifecycleObserver
import com.runpro.core.journal.JournalReader
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.ambient.AMBIENT_TAG
import com.runpro.wear.sync.WatchStorage
import java.io.File
import java.time.Duration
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
import org.robolectric.shadows.ShadowSystemClock

/**
 * #213 (field 2026-12-08): after Stop the summary and its Save/Discard choice lasted 7 s. Screen-off went to
 * ambient, ambient sent RunPro to the watch face, the unbind destroyed the service and the stopped run with it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class PostRunSummaryTest {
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
        services += it
    }.get()

    private fun RecordingService.binder() = onBind(null) as RecordingService.LocalBinder

    private fun bindTo(service: RecordingService) {
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, RecordingService::class.java),
            service.binder()
        )
    }

    /** A run stopped by the runner with its journal saved: the service holds the summary. */
    private fun stoppedRun(service: RecordingService): File {
        val binder = service.binder()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        awaitRecovery("running") { binder.state.value.phase == RunPhase.RUNNING }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(75))
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        awaitRecovery("stopped") { binder.state.value.journalSaved }
        awaitRecovery("foreground left") { shadowOf(service).isForegroundStopped }
        return WatchStorage.journals(app).resolve("${binder.state.value.run!!.id}.journal")
    }

    /** The activity's commands go through startService; deliver them to [service] like the system would. */
    private fun deliverCommands(service: RecordingService): List<String> {
        val actions = generateSequence { shadowOf(app).nextStartedService }
            .filter { it.action?.startsWith("com.runpro.wear.action.") == true }
            .toList()
        actions.forEach { service.onStartCommand(it, 0, 10) }
        return actions.map { it.action!!.substringAfterLast('.') }
    }

    @Test
    fun `screen-off after Stop keeps the summary, its totals and Discard`() {
        val service = service()
        val journal = stoppedRun(service)
        val timer = clock(service.binder().state.value.totals.timer)
        bindTo(service)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithText("Save this run?").assertIsDisplayed()
            compose.onNodeWithText(timer, substring = true).assertIsDisplayed()
            var movedToBack = 0
            scenario.onActivity {
                it.moveToBack = {
                    movedToBack++
                    true
                }
                it.ambientCallback.onEnterAmbient(
                    AmbientLifecycleObserver.AmbientDetails(true, false)
                )
            }

            // Ambient shows the summary dimmed instead of going to the watch face.
            assertEquals(0, movedToBack)
            compose.onNodeWithTag(AMBIENT_TAG).assertIsDisplayed()
            compose.onNodeWithText("Stopped").assertIsDisplayed()

            // The watch may still take the screen back: onStop unbinds, the started service keeps the run.
            scenario.onActivity { it.ambientCallback.onExitAmbient() }
            scenario.moveToState(Lifecycle.State.CREATED)
            assertFalse(shadowOf(service).isStoppedBySelf)
            assertEquals(RunPhase.STOPPED, service.binder().state.value.phase)
            scenario.moveToState(Lifecycle.State.RESUMED)

            compose.onNodeWithText("Save this run?").assertIsDisplayed()
            compose.onNodeWithText(timer, substring = true).assertIsDisplayed()
            compose.onNodeWithTag("run-recovery").assertDoesNotExist()

            // R3: Discard is still the runner's explicit, confirmed choice.
            compose.onNodeWithTag("stop-discard").performClick()
            compose.onNodeWithText("Discard run permanently?").assertIsDisplayed()
            assertTrue(journal.exists())
            compose.onNodeWithTag("confirm-discard-delete").performClick()
            awaitRecovery("discarded") { !journal.exists() }
            assertEquals(listOf("DISMISS"), deliverCommands(service))
            awaitRecovery("summary left") { service.binder().state.value.phase == RunPhase.IDLE }
            awaitRecovery("service stopped") { shadowOf(service).isStoppedBySelf }
            compose.onNodeWithTag("home").assertIsDisplayed()
        }
    }

    @Test
    fun `Done leaves the summary, keeps the saved run and gives ambient back to the watch face`() {
        val service = service()
        val journal = stoppedRun(service)
        bindTo(service)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithTag("stop-save").performClick()
            compose.onNodeWithText("Run done").assertIsDisplayed()
            // The 192 dp round screen clips the bottom of the summary in Robolectric: activate it directly.
            compose.onNodeWithText("Done").performSemanticsAction(SemanticsActions.OnClick) { it() }
            deliverCommands(service).let { assertTrue(it.toString(), it.contains("DISMISS")) }
            awaitRecovery("summary left") { service.binder().state.value.phase == RunPhase.IDLE }
            compose.onNodeWithTag("home").assertIsDisplayed()
            assertTrue(JournalReader.read(journal.toPath()).isStopped)

            var movedToBack = 0
            scenario.onActivity {
                it.moveToBack = {
                    movedToBack++
                    true
                }
                it.ambientCallback.onEnterAmbient(
                    AmbientLifecycleObserver.AmbientDetails(false, false)
                )
            }
            assertEquals(1, movedToBack)
        }
    }

    @Test
    fun `a summary that ends while always-on gives the screen back to the watch face`() {
        val service = service()
        stoppedRun(service)
        bindTo(service)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var movedToBack = 0
            scenario.onActivity {
                it.moveToBack = {
                    movedToBack++
                    true
                }
                it.ambientCallback.onEnterAmbient(
                    AmbientLifecycleObserver.AmbientDetails(false, false)
                )
            }
            compose.onNodeWithTag(AMBIENT_TAG).assertIsDisplayed()
            assertEquals(0, movedToBack)

            // The summary hold expired (or the runner left it on another surface): the engine resets.
            service.onStartCommand(RecordingService.intent(app, ServiceCommand.DISMISS), 0, 3)
            awaitRecovery("summary released") {
                service.binder().state.value.phase == RunPhase.IDLE
            }
            compose.waitForIdle()

            assertEquals(1, movedToBack)
        }
    }

    @Test
    fun `a cold launch after a stopped run shows Home, never the interrupted-run screen`() {
        // The process died with the run stopped and its journal closed (not exported yet).
        val recovery = WatchRunRecovery(
            app,
            android.os.Handler(android.os.Looper.getMainLooper()),
            requestSync = {}
        )
        val now = Timestamp(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())
        val id = recovery.createSession().use {
            it.handle(EngineInput.Prepare(now))
            it.handle(EngineInput.Start(now))
            it.handle(EngineInput.Stop(now))
            it.state.run!!.id
        }
        recovery.close()
        val journal = WatchStorage.journals(app).resolve("$id.journal")
        assertTrue(JournalReader.read(journal.toPath()).isStopped)

        val service = service()
        bindTo(service)
        val binder = service.binder()
        awaitRecovery("checked") { !binder.recovery.value.blocked }
        assertFalse(binder.recovery.value.interrupted)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithTag("run-recovery").assertDoesNotExist()
            compose.onNodeWithText("Interrupted run").assertDoesNotExist()
            compose.onNodeWithTag("home").assertIsDisplayed()
        }
        assertTrue(RecoveryScanner.of(app).scans.get() > 0)
        assertTrue(journal.exists())
    }
}
