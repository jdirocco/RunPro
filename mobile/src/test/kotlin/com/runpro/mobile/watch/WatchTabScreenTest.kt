package com.runpro.mobile.watch

import android.app.Application
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.runpro.core.model.AlertSettings
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.HrZoneMethod
import com.runpro.core.model.ImuMode
import com.runpro.core.model.Metric
import com.runpro.core.model.Pace
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.UserProfile
import com.runpro.core.sync.ConfigOrigin
import com.runpro.core.sync.WatchConfig
import com.runpro.core.sync.WatchConfigDecodeResult
import com.runpro.core.sync.WatchConfigSnapshot
import com.runpro.core.sync.WatchConfigSyncProtocol
import com.runpro.mobile.theme.PhoneTheme
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Robolectric Compose tests for the Watch tab, live zones, validation, and bidirectional sync (#224). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class WatchTabScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: Application = RuntimeEnvironment.getApplication()
    private val originalTransport = PhoneWatchConfigSyncer.transport
    private val originalClock = PhoneWatchConfigSyncer.clockMillis
    private var clock = 1_765_000_000_000L

    private class RecordingTransport : PhoneWatchConfigTransport {
        var nodes: List<WatchNode> = listOf(WatchNode("watch-1", "Galaxy Watch 5 Pro", true))
        var remotePayloads: List<ByteArray> = emptyList()
        val puts = Collections.synchronizedList(mutableListOf<WatchConfigSnapshot>())

        override fun connectedNodes(): List<WatchNode> = nodes

        override fun readAll(): List<ByteArray> = remotePayloads

        override fun put(payload: ByteArray) {
            val decoded = WatchConfigSyncProtocol.decode(payload) as WatchConfigDecodeResult.Valid
            puts += decoded.snapshot
        }
    }

    private lateinit var transport: RecordingTransport

    @Before
    fun setUp() {
        transport = RecordingTransport()
        PhoneWatchConfigSyncer.resetForTest(app)
        PhoneWatchConfigSyncer.transport = { transport }
        PhoneWatchConfigSyncer.clockMillis = {
            clock += 1_000L
            clock
        }
    }

    @After
    fun tearDown() {
        PhoneWatchConfigSyncer.resetForTest(app)
        PhoneWatchConfigSyncer.transport = originalTransport
        PhoneWatchConfigSyncer.clockMillis = originalClock
    }

    @Test
    fun `fresh phone shows bootstrap notice, disables edits, and never pushes defaults`() {
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) { WatchTabScreen(onTogglePhoneTheme = {}) }
        }
        awaitSync()

        compose.onNodeWithTag("watch-reachability")
            .assertTextContains("Galaxy Watch 5 Pro", substring = true)
        compose.onNodeWithText("Waiting for initial configuration", substring = true)
            .assertIsDisplayed()
        assertTrue(transport.puts.isEmpty())

        compose.onNodeWithTag("watch-sync-button").performClick()
        awaitSync()
        assertTrue(transport.puts.isEmpty())

        compose.onNodeWithTag("watch-nav-profile").performScrollTo().performClick()
        compose.onNodeWithTag("profile-max-hr").assertIsNotEnabled()
        compose.onNodeWithTag("profile-save").assertIsNotEnabled()
    }

    @Test
    fun `profile edits update live HR and pace zone previews, enforce bounds, and push to watch`() {
        seedWatchSnapshot(
            WatchConfig(
                runSettings = RunSettings(
                    profile = UserProfile(maxHeartRate = 180, lactateThresholdHeartRate = 165)
                )
            )
        )
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) { WatchTabScreen(onTogglePhoneTheme = {}) }
        }
        awaitSync()

        compose.onNodeWithTag("watch-last-sync").assertTextContains("Watch", substring = true)
        compose.onNodeWithTag("watch-nav-profile").performScrollTo().performClick()

        // Edit Max HR to 190 and Threshold pace to 4:10: live preview tables update immediately.
        compose.onNodeWithTag("profile-max-hr").performTextClearance()
        compose.onNodeWithTag("profile-max-hr").performTextInput("190")
        compose.onNodeWithTag("profile-resting-hr").performTextInput("48")
        compose.onNodeWithTag("profile-lthr").performTextClearance()
        compose.onNodeWithTag("profile-lthr").performTextInput("172")
        compose.onNodeWithTag("profile-threshold-pace").performScrollTo()
        compose.onNodeWithTag("profile-threshold-pace").performTextInput("4:10")
        compose.onNodeWithTag("profile-weight").performScrollTo()
        compose.onNodeWithTag("profile-weight").performTextInput("68.5")

        // Live 5 HR zones (Max HR = 190 -> Z1 95-113 bpm, Z5 171+ bpm)
        compose.onNodeWithTag("hr-zone-row-1").performScrollTo()
        compose.onNodeWithTag("hr-zone-row-1").assertTextContains("95–113 bpm", substring = true)
        compose.onNodeWithTag("hr-zone-row-5").performScrollTo()
        compose.onNodeWithTag("hr-zone-row-5").assertTextContains("171+ bpm", substring = true)

        // Live 5 Pace zones (4:10 /km -> Z1 slower than 5:23, Z5 faster than 4:08)
        compose.onNodeWithTag("pace-zone-row-1").performScrollTo()
        compose.onNodeWithTag("pace-zone-row-1").assertTextContains("5:23", substring = true)
        compose.onNodeWithTag("pace-zone-row-5").performScrollTo()
        compose.onNodeWithTag("pace-zone-row-5").assertTextContains("4:08", substring = true)

        // Out-of-bounds value blocks saving.
        compose.onNodeWithTag("profile-max-hr").performScrollTo()
        compose.onNodeWithTag("profile-max-hr").performTextClearance()
        compose.onNodeWithTag("profile-max-hr").performTextInput("300")
        compose.onNodeWithTag("profile-save").performScrollTo().assertIsNotEnabled()

        // Restore valid Max HR and save.
        compose.onNodeWithTag("profile-max-hr").performScrollTo()
        compose.onNodeWithTag("profile-max-hr").performTextClearance()
        compose.onNodeWithTag("profile-max-hr").performTextInput("190")
        compose.onNodeWithTag("profile-save").performScrollTo().assertIsEnabled().performClick()
        awaitSync()

        val pushed = transport.puts.last()
        assertEquals(ConfigOrigin.PHONE, pushed.origin)
        assertEquals(190, pushed.config.runSettings.profile.maxHeartRate)
        assertEquals(48, pushed.config.runSettings.profile.restingHeartRate)
        assertEquals(172, pushed.config.runSettings.profile.lactateThresholdHeartRate)
        assertEquals(
            250.0,
            pushed.config.runSettings.profile.thresholdPace!!.secondsPerKilometer,
            0.01
        )
        assertEquals(68.5, pushed.config.runSettings.profile.weightKg!!, 0.01)

        // Switching HR zone method to LTHR recalculates HR zones live and pushes.
        compose.onNodeWithTag("hr-method-LTHR").performScrollTo().performClick()
        awaitSync()
        assertEquals(HrZoneMethod.LTHR, transport.puts.last().config.runSettings.hrZoneMethod)
        compose.onNodeWithTag("hr-zone-row-5").performScrollTo()
        compose.onNodeWithTag("hr-zone-row-5").assertTextContains("172+ bpm", substring = true)
    }

    @Test
    fun `run settings push units, run mode, auto-lap, auto-pause, and countdown`() {
        seedWatchSnapshot(WatchConfig())
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) { WatchTabScreen(onTogglePhoneTheme = {}) }
        }
        awaitSync()

        compose.onNodeWithTag("watch-nav-run-alerts").performScrollTo().performClick()
        compose.onNodeWithTag("run-units-IMPERIAL").performScrollTo().performClick()
        awaitSync()
        assertEquals(DisplayUnits.IMPERIAL, transport.puts.last().config.runSettings.units)

        compose.onNodeWithTag("run-units-METRIC").performScrollTo().performClick()
        awaitSync()
        assertEquals(DisplayUnits.METRIC, transport.puts.last().config.runSettings.units)

        compose.onNodeWithTag("run-mode-INDOOR").performScrollTo().performClick()
        awaitSync()
        assertEquals(RunMode.INDOOR, transport.puts.last().config.runSettings.runMode)

        compose.onNodeWithTag("auto-lap-preset-null").performScrollTo().performClick()
        awaitSync()
        assertNull(transport.puts.last().config.autoLapMeters)

        compose.onNodeWithTag("auto-lap-custom").performScrollTo().performTextClearance()
        compose.onNodeWithTag("auto-lap-custom").performTextInput("400")
        compose.onNodeWithTag("auto-lap-apply").performScrollTo().assertIsEnabled().performClick()
        awaitSync()
        assertEquals(400.0, transport.puts.last().config.autoLapMeters!!, 0.01)

        compose.onNodeWithTag("run-auto-pause").performScrollTo().performClick()
        awaitSync()
        assertTrue(transport.puts.last().config.runSettings.autoPause)

        compose.onNodeWithTag("countdown-preset-5").performScrollTo().performClick()
        awaitSync()
        assertEquals(5, transport.puts.last().config.runSettings.countdownSeconds)

        compose.onNodeWithTag("countdown-increase").performScrollTo().performClick()
        awaitSync()
        assertEquals(6, transport.puts.last().config.runSettings.countdownSeconds)
    }

    @Test
    fun `alert limits, zone quick-copy, cooldown, and toggles push updated snapshots`() {
        seedWatchSnapshot(
            WatchConfig(
                runSettings = RunSettings(
                    profile = UserProfile(maxHeartRate = 190, thresholdPace = Pace(250.0))
                )
            )
        )
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) { WatchTabScreen(onTogglePhoneTheme = {}) }
        }
        awaitSync()

        compose.onNodeWithTag("watch-nav-run-alerts").performScrollTo().performClick()
        compose.onNodeWithTag("alert-copy-hr-z2").performScrollTo().performClick()
        awaitSync()
        assertEquals(114, transport.puts.last().config.runSettings.alerts.hrLowBpm)
        assertEquals(132, transport.puts.last().config.runSettings.alerts.hrHighBpm)

        compose.onNodeWithTag("alert-copy-pace-z2").performScrollTo().performClick()
        awaitSync()
        assertEquals(
            285.0,
            transport.puts.last().config.runSettings.alerts.paceFast!!.secondsPerKilometer,
            0.01
        )
        assertEquals(
            322.5,
            transport.puts.last().config.runSettings.alerts.paceSlow!!.secondsPerKilometer,
            0.01
        )

        compose.onNodeWithTag("alert-hr-low").performScrollTo().performTextClearance()
        compose.onNodeWithTag("alert-hr-low").performTextInput("120")
        compose.onNodeWithTag("alert-hr-high").performScrollTo().performTextClearance()
        compose.onNodeWithTag("alert-hr-high").performTextInput("175")
        compose.onNodeWithTag("alert-pace-fast").performScrollTo().performTextClearance()
        compose.onNodeWithTag("alert-pace-fast").performTextInput("4:00")
        compose.onNodeWithTag("alert-pace-slow").performScrollTo().performTextClearance()
        compose.onNodeWithTag("alert-pace-slow").performTextInput("5:30")
        compose.onNodeWithTag("alert-cooldown").performScrollTo().performTextClearance()
        compose.onNodeWithTag("alert-cooldown").performTextInput("60")
        compose.onNodeWithTag("alert-save").performScrollTo().assertIsEnabled().performClick()
        awaitSync()

        val savedAlerts = transport.puts.last().config.runSettings.alerts
        assertEquals(120, savedAlerts.hrLowBpm)
        assertEquals(175, savedAlerts.hrHighBpm)
        assertEquals(240.0, savedAlerts.paceFast!!.secondsPerKilometer, 0.01)
        assertEquals(330.0, savedAlerts.paceSlow!!.secondsPerKilometer, 0.01)
        assertEquals(60, savedAlerts.cooldownSeconds)

        compose.onNodeWithTag("alert-sensor-toggle").performScrollTo().performClick()
        awaitSync()
        assertFalse(transport.puts.last().config.runSettings.alerts.sensorAlerts)

        compose.onNodeWithTag("alert-gps-toggle").performScrollTo().performClick()
        awaitSync()
        assertFalse(transport.puts.last().config.runSettings.alerts.gpsAlerts)
    }

    @Test
    fun `sensor priorities and display settings push updated snapshots`() {
        seedWatchSnapshot(WatchConfig())
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) { WatchTabScreen(onTogglePhoneTheme = {}) }
        }
        awaitSync()

        compose.onNodeWithTag("watch-nav-priorities").performScrollTo().performClick()
        listOf(Metric.HEART_RATE, Metric.CADENCE, Metric.DISTANCE, Metric.SPEED).forEach { metric ->
            compose.onNodeWithTag("priority-${metric.name}-${SourcePreference.WATCH_FIRST}")
                .performScrollTo()
                .performClick()
            awaitSync()
            assertEquals(
                SourcePreference.WATCH_FIRST,
                transport.puts.last().config.runSettings.sourcePriorities.preferenceFor(metric)
            )
        }

        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithTag("watch-nav-display").performScrollTo().performClick()
        compose.onNodeWithTag("watch-theme-${DisplayTheme.LIGHT}").performScrollTo().performClick()
        awaitSync()
        assertEquals(DisplayTheme.LIGHT, transport.puts.last().config.runSettings.theme)

        compose.onNodeWithTag("watch-keep-screen-on").performScrollTo().performClick()
        awaitSync()
        assertTrue(transport.puts.last().config.runSettings.keepScreenOn)

        compose.onNodeWithTag("watch-imu-${ImuMode.ACCELEROMETER_AND_GYROSCOPE}")
            .performScrollTo()
            .performClick()
        awaitSync()
        assertEquals(ImuMode.ACCELEROMETER_AND_GYROSCOPE, transport.puts.last().config.imuMode)

        compose.onNodeWithTag("watch-debug-trace").performScrollTo().performClick()
        awaitSync()
        assertTrue(transport.puts.last().config.runSettings.debugTrace)
    }

    @Test
    fun `updates originating on the watch reflect live on the phone UI`() {
        seedWatchSnapshot(
            WatchConfig(
                runSettings = RunSettings(
                    profile = UserProfile(maxHeartRate = 180),
                    alerts = AlertSettings(cooldownSeconds = 30)
                )
            )
        )
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) { WatchTabScreen(onTogglePhoneTheme = {}) }
        }
        awaitSync()

        compose.onNodeWithTag("watch-nav-profile")
            .assertTextContains("Max 180 bpm", substring = true)

        // Watch pushes a newer configuration snapshot over DataClient.
        val fromWatch = WatchConfigSnapshot(
            config = WatchConfig(
                runSettings = RunSettings(
                    profile = UserProfile(maxHeartRate = 196, lactateThresholdHeartRate = 178),
                    theme = DisplayTheme.LIGHT
                ),
                imuMode = ImuMode.OFF
            ),
            updatedAtEpochMillis = clock + 50_000L,
            origin = ConfigOrigin.WATCH
        )
        PhoneWatchConfigListenerService.applyDataEvents(app, listOf(dataEvent(fromWatch)))
        awaitSync()

        compose.onNodeWithTag("watch-nav-profile")
            .assertTextContains("Max 196 bpm", substring = true)
        compose.onNodeWithTag("watch-nav-display")
            .assertTextContains("Sunlight Light", substring = true)
        compose.onNodeWithTag("watch-last-sync")
            .assertTextContains("Watch", substring = true)
    }

    private fun seedWatchSnapshot(config: WatchConfig) {
        val snapshot = WatchConfigSnapshot(
            config = config,
            updatedAtEpochMillis = 5_000L,
            origin = ConfigOrigin.WATCH
        )
        transport.remotePayloads = listOf(WatchConfigSyncProtocol.encode(snapshot))
    }

    private fun awaitSync() {
        PhoneWatchConfigSyncer.awaitIdle()
        compose.waitForIdle()
    }

    private fun dataEvent(snapshot: WatchConfigSnapshot): DataEvent {
        val payload = WatchConfigSyncProtocol.encode(snapshot)
        val uri = Uri.parse("wear://watch-1${WatchConfigSyncProtocol.PATH}")
        val item = object : DataItem {
            override fun getUri(): Uri = uri
            override fun getData(): ByteArray = payload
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
}
