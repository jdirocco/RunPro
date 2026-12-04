package com.runpro.wear.ble

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.pm.PackageManager
import android.util.TypedValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.PairedSensor
import com.runpro.core.model.SourcePreference
import com.runpro.wear.WorkoutPreferences
import com.runpro.wear.browseTo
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
@Config(sdk = [34], qualifiers = "w227dp-h227dp")
class SensorActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<SensorActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `sensor paging disables system swipe dismissal`() {
        val value = TypedValue()
        assertTrue(
            compose.activity.theme.resolveAttribute(
                android.R.attr.windowSwipeToDismiss,
                value,
                true
            )
        )
        assertEquals(0, value.data)
    }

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
        compose.browseTo("Strap: Polar H10").performClick()
        compose.browseTo("Forget").performClick()
        compose.browseTo("Pair HR strap")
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

        compose.browseTo("Pair HR strap").performClick()
        compose.waitForIdle()
        val companion = shadowOf(app.getSystemService(CompanionDeviceManager::class.java))
        val callback = companion.lastAssociationCallback
        assertNotNull(callback)
        assertTrue(shadowOf(adapter.bluetoothLeScanner).scanCallbacks.isEmpty())

        // On the Galaxy Watch 5 Pro the chooser closes at once (#115).
        compose.activityRule.scenario.onActivity { callback.onFailure("closed") }
        compose.waitForIdle()

        assertEquals(1, shadowOf(adapter.bluetoothLeScanner).scanCallbacks.size)
        compose.browseTo("Stop searching")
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
        compose.browseTo("Strap: Polar H10").performClick()
        compose.browseTo("Rename").performClick()
        compose.onNodeWithTag(SENSOR_RENAME_INPUT_TAG).performTextReplacement("Chest H10")
        compose.browseTo("Save").performClick()
        compose.browseTo("Strap: Chest H10")
        compose.browseTo("Back").performClick()

        // Toggle HR and Distance priorities to watch-first.
        compose.browseTo("Source priorities").performClick()
        compose.browseTo("HR: Strap → Wrist").performClick()
        compose.browseTo("Distance: Footpod → GPS").performClick()
        compose.browseTo("HR: Wrist → Strap")
        compose.browseTo("Distance: GPS → Footpod")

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
        compose.browseTo("Strap: Polar H10").performClick()
        compose.browseTo(
            "Warning: bonded in watch Bluetooth settings. Another app or old keys may interfere."
        )
    }
}
