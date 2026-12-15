package com.runpro.wear.ble

import com.runpro.core.ble.BondState
import com.runpro.core.ble.GattDevicePort
import com.runpro.core.ble.GattRequest
import com.runpro.core.ble.GattUuids
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** A GATT that completes every request on the BLE thread, as a working strap does. Thread safe. */
internal class FakeGattPort(private val events: GattEvents, private val post: (Runnable) -> Unit) :
    GattDevicePort {
    val requests: MutableList<GattRequest> = CopyOnWriteArrayList()
    val closed: MutableList<Long> = CopyOnWriteArrayList()

    override fun execute(request: GattRequest) {
        requests += request
        post { events.completed(request.id, 0) }
    }

    override fun close(sessionId: Long) {
        closed += sessionId
    }

    override fun refreshServiceCache(sessionId: Long) = false

    override fun bondState() = BondState.NONE

    override fun removeBond() = false

    /** A strap at a fixed distance. */
    override fun readRssi(sessionId: Long): Boolean {
        post { events.rssi(sessionId, -64) }
        return true
    }

    /** A strap at a known battery level. */
    override fun readBattery(sessionId: Long): Boolean {
        post { events.characteristicRead(sessionId, GattUuids.BATTERY_LEVEL, byteArrayOf(82)) }
        return true
    }

    fun notify(value: ByteArray, characteristic: UUID = GattUuids.HEART_RATE_MEASUREMENT) {
        val session = requests.last().sessionId
        post { events.notified(session, characteristic, value) }
    }

    fun drop(status: Int) {
        val session = requests.last().sessionId
        post { events.disconnected(session, status) }
    }
}
