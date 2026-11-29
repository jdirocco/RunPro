package com.runpro.wear.ble

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.GattUuids
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.SensorCheckResult
import com.runpro.core.ble.SensorWarning
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BleSensorProbeTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val sensor = PairedSensor("AA:BB:CC:DD:EE:11", BleSensorKind.HEART_RATE, "Polar H10")
    private lateinit var probe: BleSensorProbe

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        probe = BleSensorProbe(app, requestRssi = { true }, requestRead = { _, _ -> true })
    }

    @Test
    fun `probe reads RSSI and battery level and closes GATT cleanly`() {
        val manager = app.getSystemService(BluetoothManager::class.java)
        val device = manager.adapter.getRemoteDevice(sensor.address)
        var result: SensorCheckResult? = null
        probe.check(sensor) { result = it }

        val gatt = shadowOf(device).bluetoothGatts.single()
        val shadowGatt = shadowOf(gatt)
        val callback = shadowGatt.gattCallback
        val service = BluetoothGattService(
            GattUuids.BATTERY_SERVICE,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        val battery = BluetoothGattCharacteristic(
            GattUuids.BATTERY_LEVEL,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        service.addCharacteristic(battery)
        shadowGatt.addDiscoverableService(service)

        callback.onConnectionStateChange(
            gatt,
            BluetoothGatt.GATT_SUCCESS,
            BluetoothProfile.STATE_CONNECTED
        )
        shadowOf(Looper.getMainLooper()).idle()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            callback.onCharacteristicRead(
                gatt,
                battery,
                byteArrayOf(78),
                BluetoothGatt.GATT_SUCCESS
            )
        } else {
            @Suppress("DEPRECATION")
            battery.value = byteArrayOf(78)
            @Suppress("DEPRECATION")
            callback.onCharacteristicRead(gatt, battery, BluetoothGatt.GATT_SUCCESS)
        }
        shadowOf(Looper.getMainLooper()).idle()

        callback.onReadRemoteRssi(gatt, -61, BluetoothGatt.GATT_SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(SensorCheckResult(batteryPercent = 78, rssi = -61, warning = null), result)
        assertTrue(shadowGatt.isClosed)
        assertNull(probe.probingAddress)
    }

    @Test
    fun `probe timeout reports unreachable warning and closes GATT`() {
        val manager = app.getSystemService(BluetoothManager::class.java)
        val device = manager.adapter.getRemoteDevice(sensor.address)
        var result: SensorCheckResult? = null
        probe.check(sensor) { result = it }

        val gatt = shadowOf(device).bluetoothGatts.single()
        shadowOf(Looper.getMainLooper()).idleFor(
            Duration.ofMillis(BleSensorProbe.PROBE_TIMEOUT_MILLIS + 100)
        )

        assertEquals(SensorWarning.UNREACHABLE, result?.warning)
        assertTrue(shadowOf(gatt).isClosed)
    }

    @Test
    fun `probe warns immediately when Bluetooth is off`() {
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(false)
        var result: SensorCheckResult? = null
        probe.check(sensor) { result = it }
        assertEquals(SensorWarning.UNREACHABLE, result?.warning)
    }
}
