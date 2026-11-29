package com.runpro.wear.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.runpro.core.ble.BatteryLevel
import com.runpro.core.ble.BondState
import com.runpro.core.ble.GattUuids
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.ParseResult
import com.runpro.core.ble.SensorCheckResult
import com.runpro.core.ble.SensorWarning
import com.runpro.core.ble.assessSensorWarning

/**
 * Inspects Android Bluetooth system state (active GATT connections and system bonds) for paired
 * sensors without opening a new GATT client (#18). Safe when permissions or Bluetooth are missing.
 */
@SuppressLint("MissingPermission")
internal object BleSystemInspection {
    fun inspect(context: Context, sensor: PairedSensor, runProStreaming: Boolean): SensorWarning? {
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return null
        val connectedExternally = isGattConnected(manager, sensor.address)
        val bond = bondStateOf(manager, sensor.address)
        return assessSensorWarning(
            connectedExternally = connectedExternally,
            runProStreaming = runProStreaming,
            bondState = bond
        )
    }

    fun bondStateOf(manager: BluetoothManager?, address: String): BondState {
        val device = runCatching { manager?.adapter?.getRemoteDevice(address) }.getOrNull()
            ?: return BondState.NONE
        return when (runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)) {
            BluetoothDevice.BOND_BONDING -> BondState.BONDING
            BluetoothDevice.BOND_BONDED -> BondState.BONDED
            else -> BondState.NONE
        }
    }

    fun isGattConnected(manager: BluetoothManager?, address: String): Boolean {
        val connected = runCatching {
            manager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrDefault(emptyList())
        return connected.any { it.address.equals(address, ignoreCase = true) }
    }
}

/**
 * Single-shot, bounded GATT probe used by [SensorActivity] outside a run to read battery level
 * (0x2A19) and RSSI of a paired sensor and warn if it is busy or unreachable (#18).
 *
 * Main thread only (GATT callbacks post back to the main looper). Always calls `close()` before
 * finishing or on [cancel], so it never leaves an open GATT client.
 */
@SuppressLint("MissingPermission")
internal class BleSensorProbe(
    private val context: Context,
    private val requestRssi: (BluetoothGatt) -> Boolean = { it.readRemoteRssi() },
    private val requestRead: (BluetoothGatt, BluetoothGattCharacteristic) -> Boolean = { g, c ->
        g.readCharacteristic(c)
    }
) {
    private val handler = Handler(Looper.getMainLooper())
    private var active: ProbeSession? = null

    val probingAddress: String? get() = active?.sensor?.address

    /**
     * Checks [sensor] and delivers one [SensorCheckResult] to [onResult]. Cancels any previous probe.
     */
    fun check(sensor: PairedSensor, onResult: (SensorCheckResult) -> Unit) {
        cancel()
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter?.takeIf { it.isEnabled }
        val device = adapter?.let { runCatching { it.getRemoteDevice(sensor.address) }.getOrNull() }
        val immediateWarning = when {
            device == null -> SensorWarning.UNREACHABLE

            BleSystemInspection.isGattConnected(manager, sensor.address) ->
                SensorWarning.CONNECTED_TO_OTHER_APP

            else -> null
        }
        if (immediateWarning != null) {
            onResult(SensorCheckResult(warning = immediateWarning))
            return
        }
        val bond = BleSystemInspection.bondStateOf(manager, sensor.address)
        val session = ProbeSession(sensor, bond, onResult)
        active = session
        val gatt = runCatching {
            checkNotNull(device).connectGatt(
                context.applicationContext,
                false,
                session.callback,
                BluetoothDevice.TRANSPORT_LE
            )
        }.getOrNull()
        if (gatt == null) {
            session.finish(unreachable = true)
        } else {
            session.gatt = gatt
            handler.postDelayed(session.timeout, PROBE_TIMEOUT_MILLIS)
        }
    }

    /** Stops and closes any in-flight probe without invoking its callback. */
    fun cancel() {
        val current = active ?: return
        active = null
        current.dispose()
    }

    private inner class ProbeSession(
        val sensor: PairedSensor,
        private val bond: BondState,
        private val onResult: (SensorCheckResult) -> Unit
    ) {
        var gatt: BluetoothGatt? = null
        private var closed = false
        private var connected = false
        private var rssi: Int? = null
        private var rssiDone = false
        private var battery: Int? = null
        private var batteryDone = false

        val timeout = Runnable { finish(unreachable = !connected) }

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                handler.post {
                    if (closed) return@post
                    if (newState == BluetoothProfile.STATE_CONNECTED &&
                        status == BluetoothGatt.GATT_SUCCESS
                    ) {
                        connected = true
                        if (!runCatching { gatt.discoverServices() }.getOrDefault(false)) {
                            batteryDone = true
                            requestRssiOrFinish(gatt)
                        }
                    } else {
                        finish(unreachable = !connected)
                    }
                }
            }

            override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
                handler.post {
                    if (closed) return@post
                    if (status == BluetoothGatt.GATT_SUCCESS) this@ProbeSession.rssi = rssi
                    rssiDone = true
                    maybeFinish()
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                handler.post {
                    if (closed) return@post
                    val characteristic = if (status == BluetoothGatt.GATT_SUCCESS) {
                        gatt.services.firstNotNullOfOrNull {
                            it.getCharacteristic(GattUuids.BATTERY_LEVEL)
                        }
                    } else {
                        null
                    }
                    if (characteristic == null ||
                        !runCatching { requestRead(gatt, characteristic) }.getOrDefault(false)
                    ) {
                        batteryDone = true
                        requestRssiOrFinish(gatt)
                    }
                }
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                val copy = value.copyOf()
                handler.post { onBatteryBytes(gatt, characteristic.uuid, copy, status) }
            }

            @Deprecated("Replaced by the value overload from API 33")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
                @Suppress("DEPRECATION")
                val copy = characteristic.value?.copyOf() ?: ByteArray(0)
                val uuid = characteristic.uuid
                handler.post { onBatteryBytes(gatt, uuid, copy, status) }
            }
        }

        private fun onBatteryBytes(
            gatt: BluetoothGatt,
            uuid: java.util.UUID,
            bytes: ByteArray,
            status: Int
        ) {
            if (closed) return
            if (status == BluetoothGatt.GATT_SUCCESS && uuid == GattUuids.BATTERY_LEVEL) {
                val parsed = BatteryLevel.parse(bytes) as? ParseResult.Parsed
                battery = parsed?.value?.percent
            }
            batteryDone = true
            requestRssiOrFinish(gatt)
        }

        private fun requestRssiOrFinish(gatt: BluetoothGatt) {
            if (!runCatching { requestRssi(gatt) }.getOrDefault(false)) {
                rssiDone = true
            }
            maybeFinish()
        }

        private fun maybeFinish() {
            if (rssiDone && batteryDone) finish(unreachable = false)
        }

        fun finish(unreachable: Boolean) {
            if (closed) return
            if (active === this) active = null
            dispose()
            val warning = assessSensorWarning(
                connectedExternally = false,
                runProStreaming = false,
                bondState = bond,
                probeUnreachable = unreachable
            )
            onResult(SensorCheckResult(batteryPercent = battery, rssi = rssi, warning = warning))
        }

        fun dispose() {
            closed = true
            handler.removeCallbacks(timeout)
            gatt?.let { client ->
                runCatching { client.disconnect() }
                runCatching { client.close() }
            }
            gatt = null
        }
    }

    companion object {
        const val PROBE_TIMEOUT_MILLIS = 6_000L
    }
}
