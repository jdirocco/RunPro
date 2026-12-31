package com.runpro.wear

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.ongoing.OngoingActivity
import com.runpro.core.model.RunSettings
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.ambient.AMBIENT_TAG
import com.runpro.wear.sync.WatchStorage
import com.runpro.wear.tile.RunTile
import com.runpro.wear.tile.RunTileState
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

        await("ongoing activity") {
            OngoingActivity.recoverOngoingActivity(app)?.status
                ?.getText(app, 0L)?.toString()?.contains("Recording") == true
        }
        val ongoing = requireNotNull(OngoingActivity.recoverOngoingActivity(app))
        assertEquals(RunNotification.NOTIFICATION_ID, ongoing.notificationId)
        assertEquals(NotificationCompat.CATEGORY_WORKOUT, ongoing.category)
        assertEquals(app.getString(R.string.app_name), ongoing.title)
        assertNotNull(ongoing.staticIcon)
        assertNotNull(ongoing.animatedIcon)
        val touch = shadowOf(ongoing.touchIntent).savedIntent
        assertEquals(MainActivity::class.java.name, touch.component?.className)
        assertTrue(touch.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertEquals(0, touch.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val status = requireNotNull(ongoing.status)
        assertTrue(status.templates.any { it.toString() == "#timer#" })

        val manager = app.getSystemService(NotificationManager::class.java)
        val active = shadowOf(manager).getNotification(RunNotification.NOTIFICATION_ID)
        assertNotNull(active)
        assertEquals(NotificationCompat.CATEGORY_WORKOUT, active.category)
        assertEquals(NotificationCompat.VISIBILITY_PUBLIC, active.visibility)
        assertTrue(active.flags and Notification.FLAG_ONGOING_EVENT != 0)

        val info = app.packageManager.getActivityInfo(
            ComponentName(app, MainActivity::class.java),
            0
        )
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.PAUSE), 0, 2)
        await("paused") { service.binder().state.value.phase == RunPhase.PAUSED }
        await("paused ongoing") {
            OngoingActivity.recoverOngoingActivity(app)?.status
                ?.getText(app, 0L)?.toString()?.contains("Paused") == true
        }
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
            compose.onNodeWithText("Free run").assertIsDisplayed()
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
            compose.onNodeWithTag(AMBIENT_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun `unbound activity never sends itself to the watch face on ambient race`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithText("Free run").assertIsDisplayed()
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

            assertEquals(0, movedToBack)
            compose.onNodeWithTag(AMBIENT_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun `ambient entered before bind applies once connected to an active run`() {
        val service = service()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running") { service.binder().state.value.phase == RunPhase.RUNNING }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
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
            assertEquals(0, movedToBack)

            // Deliver the pending bind now: the activity enters ambient instead of going to the watch face.
            val connection = shadowOf(app).boundServiceConnections.last()
            connection.onServiceConnected(
                ComponentName(app, RecordingService::class.java),
                service.binder()
            )
            compose.waitForIdle()

            assertEquals(0, movedToBack)
            compose.onNodeWithTag(AMBIENT_TAG).assertIsDisplayed()
        }
    }

    @Test
    fun `keep screen on flag applies only during active phases when enabled`() {
        WorkoutPreferences.save(
            app,
            WorkoutSettings(runSettings = RunSettings(keepScreenOn = true))
        )
        val service = service()
        bindTo(service)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            scenario.onActivity {
                assertFalse(hasKeepScreenOn(it))
            }

            service.onStartCommand(RecordingService.intent(app, ServiceCommand.PREPARE), 0, 1)
            await("preparing") { service.binder().state.value.phase == RunPhase.PREPARING }
            compose.waitForIdle()
            scenario.onActivity {
                assertTrue(hasKeepScreenOn(it))
            }

            service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 2)
            await("running") { service.binder().state.value.phase == RunPhase.RUNNING }
            compose.waitForIdle()
            scenario.onActivity {
                assertTrue(hasKeepScreenOn(it))
            }

            service.onStartCommand(RecordingService.intent(app, ServiceCommand.PAUSE), 0, 3)
            await("paused") { service.binder().state.value.phase == RunPhase.PAUSED }
            compose.waitForIdle()
            scenario.onActivity {
                assertTrue(hasKeepScreenOn(it))
            }

            service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 4)
            await("stopped") { service.binder().state.value.phase == RunPhase.STOPPED }
            compose.waitForIdle()
            scenario.onActivity {
                assertFalse(hasKeepScreenOn(it))
            }
        }
    }

    @Test
    fun `keep screen on flag stays off during a run when disabled`() {
        WorkoutPreferences.save(
            app,
            WorkoutSettings(runSettings = RunSettings(keepScreenOn = false))
        )
        val service = service()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running") { service.binder().state.value.phase == RunPhase.RUNNING }
        bindTo(service)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            scenario.onActivity {
                assertFalse(hasKeepScreenOn(it))
            }
        }
    }

    @Test
    fun `controls toggle keep screen on mid-run without touching the recording`() {
        WorkoutPreferences.save(
            app,
            WorkoutSettings(runSettings = RunSettings(keepScreenOn = false))
        )
        val service = service()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running") { service.binder().state.value.phase == RunPhase.RUNNING }
        val run = service.binder().state.value.run
        bindTo(service)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            scenario.onActivity { assertFalse(hasKeepScreenOn(it)) }

            compose.onNodeWithTag("open-controls").performClick()
            compose.onNodeWithTag("control-keep-screen-on").performClick()
            compose.waitForIdle()
            scenario.onActivity { assertTrue(hasKeepScreenOn(it)) }
            assertTrue(WorkoutPreferences.load(app).runSettings.keepScreenOn)
            compose.onNodeWithTag("run-controls-overlay").assertIsDisplayed()

            service.onStartCommand(RecordingService.intent(app, ServiceCommand.PAUSE), 0, 2)
            await("paused") { service.binder().state.value.phase == RunPhase.PAUSED }
            compose.waitForIdle()
            scenario.onActivity { assertTrue(hasKeepScreenOn(it)) }

            compose.onNodeWithTag("control-keep-screen-on").performClick()
            compose.waitForIdle()
            scenario.onActivity { assertFalse(hasKeepScreenOn(it)) }
            assertFalse(WorkoutPreferences.load(app).runSettings.keepScreenOn)

            compose.onNodeWithTag("control-keep-screen-on").performClick()
            compose.waitForIdle()
            scenario.onActivity { assertTrue(hasKeepScreenOn(it)) }

            // Display only (R1, R2, R6): same run, only its start and the pause, its copy of the settings unchanged.
            val state = service.binder().state.value
            assertEquals(run?.id, state.run?.id)
            assertEquals(
                listOf("Started", "Paused"),
                state.run?.events?.map { it::class.simpleName }
            )
            assertEquals(RunPhase.PAUSED, state.phase)
            assertFalse(state.workoutSettings.runSettings.keepScreenOn)

            service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 3)
            await("stopped") { service.binder().state.value.phase == RunPhase.STOPPED }
            compose.waitForIdle()
            scenario.onActivity { assertFalse(hasKeepScreenOn(it)) }

            val log = WatchStorage.sensorLog(app)
            val transitions = listOf(
                "keep screen on: false -> true",
                "keep screen on: true -> false",
                "keep screen on: false -> true"
            )
            await("keep screen on toggles logged") {
                val logged = log.listFiles().orEmpty().sortedBy { it.name }
                    .flatMap { it.readLines() }
                    .mapNotNull { line ->
                        val index = line.indexOf("keep screen on:")
                        if (index >= 0) line.substring(index) else null
                    }
                logged == transitions
            }
        }
    }

    private fun hasKeepScreenOn(activity: MainActivity): Boolean =
        activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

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
