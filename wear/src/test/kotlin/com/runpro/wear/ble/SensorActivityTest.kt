package com.runpro.wear.ble

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.pm.PackageManager
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.PairedSensor
import com.runpro.core.model.SourcePreference
import com.runpro.wear.WorkoutPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The activity saves what the runner pairs or forgets; the next warm-up reads it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w227dp-h2500dp")
class SensorActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<SensorActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `forgetting the strap removes it from the saved pairing`() {
        shadowOf(
            app
        ).grantPermissions(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        BlePreferences.save(
            app,
            listOf(PairedSensor("AA:BB:CC:DD:EE:01", BleSensorKind.HEART_RATE, "Polar H10"))
        )
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Strap: Polar H10").performScrollTo()
        compose.onNodeWithText("Forget").performScrollTo().performClick()
        compose.onNodeWithText("Pair HR strap").performScrollTo()
        assertTrue(BlePreferences.load(app).isEmpty())
    }

    @Test
    fun `a companion chooser that fails falls back to the scan`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        shadowOf(app.packageManager)
            .setSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP, true)
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        compose.activityRule.scenario.recreate()

        compose.onNodeWithText("Pair HR strap").performScrollTo().performClick()
        compose.waitForIdle()
        val companion = shadowOf(app.getSystemService(CompanionDeviceManager::class.java))
        val callback = companion.lastAssociationCallback
        assertNotNull(callback)
        assertTrue(shadowOf(adapter.bluetoothLeScanner).scanCallbacks.isEmpty())

        // On the Galaxy Watch 5 Pro the chooser closes at once (#115).
        compose.activityRule.scenario.onActivity { callback.onFailure("closed") }
        compose.waitForIdle()

        assertEquals(1, shadowOf(adapter.bluetoothLeScanner).scanCallbacks.size)
        compose.onNodeWithText("Stop searching").performScrollTo()
    }

    @Test
    fun `renaming sensors and prioritising sources persist across restarts`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        val strap = PairedSensor("AA:BB:CC:DD:EE:01", BleSensorKind.HEART_RATE, "Polar H10")
        val footpod = PairedSensor("AA:BB:CC:DD:EE:02", BleSensorKind.FOOTPOD, "Footpod")
        BlePreferences.save(app, listOf(strap, footpod))
        compose.activityRule.scenario.recreate()

        // Rename the strap.
        compose.onAllNodesWithText("Rename")[0].performScrollTo().performClick()
        compose.onNodeWithTag(SENSOR_RENAME_INPUT_TAG).performTextReplacement("Chest H10")
        compose.onNodeWithText("Save").performScrollTo().performClick()
        compose.onNodeWithText("Strap: Chest H10").performScrollTo()

        // Toggle HR and Distance priorities to watch-first.
        compose.onNodeWithText("Source priorities").performScrollTo().performClick()
        compose.onNodeWithText("HR: Strap → Wrist").performScrollTo().performClick()
        compose.onNodeWithText("Distance: Footpod → GPS").performScrollTo().performClick()
        compose.onNodeWithText("HR: Wrist → Strap").performScrollTo()
        compose.onNodeWithText("Distance: GPS → Footpod").performScrollTo()

        assertEquals("Chest H10", BlePreferences.load(app).first().name)
        val saved = WorkoutPreferences.load(app).runSettings.sourcePriorities
        assertEquals(SourcePreference.WATCH_FIRST, saved.heartRate)
        assertEquals(SourcePreference.EXTERNAL_FIRST, saved.cadence)
        assertEquals(SourcePreference.WATCH_FIRST, saved.distance)
    }

    @Test
    fun `a sensor bonded in system Bluetooth shows a conflict warning on resume`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        val address = "AA:BB:CC:DD:EE:09"
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        val device = adapter.getRemoteDevice(address)
        shadowOf(device).setBondState(BluetoothDevice.BOND_BONDED)
        BlePreferences.save(
            app,
            listOf(PairedSensor(address, BleSensorKind.HEART_RATE, "Polar H10"))
        )
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText(
            "Warning: bonded in watch Bluetooth settings. Another app or old keys may interfere."
        ).performScrollTo()
    }
}
