package com.runpro.wear

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.ongoing.OngoingActivity
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.ambient.AMBIENT_TAG
import com.runpro.wear.sync.WatchStorage
import com.runpro.wear.tile.RunTile
import com.runpro.wear.tile.RunTileState
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

/** The service side of #26: Ongoing Activity, tile state, battery budget, and the tile's Get ready. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlwaysOnTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val services = mutableListOf<ServiceController<RecordingService>>()

    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun grantAll() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BODY_SENSORS,
            Manifest.permission.ACTIVITY_RECOGNITION,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.POST_NOTIFICATIONS
        )
        WatchStorage.sensorLog(app).deleteRecursively()
    }

    @After
    fun destroy() {
        services.forEach { it.destroy() }
        RunTileState.phase = RunPhase.IDLE
    }

    private fun service(): RecordingService =
        Robolectric.buildService(RecordingService::class.java).create().also {
            services += it
        }.get()

    private fun RecordingService.binder() = onBind(null) as RecordingService.LocalBinder

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue("timed out: $what", condition())
    }

    @Test
    fun `a run shows its Ongoing Activity, which brings the runner back to RunPro`() {
        val service = service()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running") { service.binder().state.value.phase == RunPhase.RUNNING }

        await("ongoing activity") { OngoingActivity.recoverOngoingActivity(app) != null }
        val ongoing = requireNotNull(OngoingActivity.recoverOngoingActivity(app))
        assertEquals(RunNotification.NOTIFICATION_ID, ongoing.notificationId)
        val touch = shadowOf(ongoing.touchIntent).savedIntent
        assertEquals(MainActivity::class.java.name, touch.component?.className)
        assertNotNull(ongoing.status)
    }

    @Test
    fun `the tile follows the phase of the run`() {
        val service = service()
        assertEquals(RunPhase.IDLE, RunTileState.phase)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("tile running") { RunTileState.phase == RunPhase.RUNNING }
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        await("tile stopped") { RunTileState.phase == RunPhase.STOPPED }
    }

    @Test
    fun `the battery use of the run is published and written to the sensor log at the stop`() {
        @Suppress("DEPRECATION") // the sticky battery broadcast is what the watch sends
        app.sendStickyBroadcast(battery(81))
        val service = service()
        val binder = service.binder()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("measured from the start") { binder.battery.value?.startPercent == 81 }

        app.sendBroadcast(battery(80))
        await("new reading") { binder.battery.value?.percent == 80 }
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        await("stopped") { binder.state.value.phase == RunPhase.STOPPED }

        assertEquals(1, binder.battery.value?.usedPercent)
        val log = WatchStorage.sensorLog(app)
        await("battery logged") {
            log.listFiles().orEmpty().flatMap { it.readLines() }
                .any { it.contains("battery 81% -> 80% in 0:00:") && it.contains("no rate before") }
        }
    }

    @Test
    fun `the tile's Get ready warms up a run once the activity is bound`() {
        val service = service()
        bindTo(service)

        val activity = Robolectric.buildActivity(MainActivity::class.java, tileIntent()).setup()
        ShadowLooper.idleMainLooper()

        assertEquals(RecordingService.actionOf(ServiceCommand.PREPARE), startedActions().single())
        activity.pause().stop().destroy()
    }

    @Test
    fun `the tile never sends Get ready during a run`() {
        val service = service()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running") { service.binder().state.value.phase == RunPhase.RUNNING }
        bindTo(service)
        startedActions()

        val activity = Robolectric.buildActivity(MainActivity::class.java, tileIntent()).setup()
        ShadowLooper.idleMainLooper()

        startedActions().let { assertTrue(it.toString(), it.isEmpty()) }
        activity.pause().stop().destroy()
    }

    @Test
    fun `opening RunPro from the launcher sends nothing`() {
        bindTo(service())

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.idleMainLooper()

        startedActions().let { assertTrue(it.toString(), it.isEmpty()) }
        activity.pause().stop().destroy()
    }

    @Test
    fun `during a run the always-on screen replaces the run screen and gives it back`() {
        val service = service()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running") { service.binder().state.value.phase == RunPhase.RUNNING }
        bindTo(service)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithTag("data-page").assertIsDisplayed()

            scenario.onActivity {
                it.ambientCallback.onEnterAmbient(
                    AmbientLifecycleObserver.AmbientDetails(true, false)
                )
            }
            compose.onNodeWithTag(AMBIENT_TAG).assertIsDisplayed()
            compose.onNodeWithText("Recording").assertIsDisplayed()
            compose.onNodeWithTag("data-page").assertDoesNotExist()
            scenario.onActivity { it.ambientCallback.onUpdateAmbient() }
            compose.onNodeWithTag(AMBIENT_TAG).assertIsDisplayed()

            scenario.onActivity { it.ambientCallback.onExitAmbient() }
            compose.onNodeWithTag("data-page").assertIsDisplayed()
            compose.onNodeWithTag(AMBIENT_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun `without a run RunPro leaves the always-on screen to the watch face`() {
        bindTo(service())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithText("Get ready").assertIsDisplayed()

            scenario.onActivity {
                it.ambientCallback.onEnterAmbient(
                    AmbientLifecycleObserver.AmbientDetails(false, false)
                )
            }

            compose.onNodeWithTag(AMBIENT_TAG).assertDoesNotExist()
        }
    }

    private fun bindTo(service: RecordingService) {
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, RecordingService::class.java),
            service.binder()
        )
    }

    private fun tileIntent() = Intent(app, MainActivity::class.java)
        .putExtra(RunTile.EXTRA_ACTION, RunTile.ACTION_GET_READY)

    /** Drains the services started so far and returns RunPro's commands (not bind intents). */
    private fun startedActions(): List<String> = generateSequence {
        shadowOf(app).nextStartedService
    }
        .mapNotNull { it.action }
        .filter { it.startsWith("com.runpro.wear.action.") }
        .toList()
}
