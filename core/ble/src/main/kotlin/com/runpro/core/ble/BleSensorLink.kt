package com.runpro.core.ble

import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import java.util.UUID

/** The bond state of the device, as the platform reports it. */
enum class BondState { NONE, BONDING, BONDED }

/**
 * A [GattPort] with the platform checks [BleSensorLink] needs between connect and discovery. Both
 * return promptly; a throw is treated as a rejected request.
 */
interface GattDevicePort : GattPort {
    /** Drops the platform's cached services of [sessionId]'s device; false when that is unsupported. */
    fun refreshServiceCache(sessionId: Long): Boolean

    fun bondState(): BondState

    /** Drops the platform bond with the device; false when it cannot (unsupported or refused). */
    fun removeBond(): Boolean

    /**
     * Asks for the signal strength of [sessionId]'s connection, reported later to
     * [BleSensorLink.rssi]; false when the platform refuses. For the diagnostics screen only (#20).
     */
    fun readRssi(sessionId: Long): Boolean = false

    /**
     * Asks for the Battery Level characteristic (0x2A19) of [sessionId]'s device, reported later to
     * [BleSensorLink.battery]; false when absent or refused. Best-effort only (R4, R8, #18).
     */
    fun readBattery(sessionId: Long): Boolean = false
}

/**
 * What the diagnostics and sensors screens show of one link (#20, #18): its [state], the last [rssi]
 * (dBm) and [batteryPercent] of the current connection, how often a streaming link dropped and how
 * often it streamed again.
 */
data class BleLinkStatus(
    val sensor: PairedSensor,
    val state: BleConnectionState,
    val rssi: Int? = null,
    val drops: Int = 0,
    val reconnects: Int = 0,
    val batteryPercent: Int? = null
)

/** One line of the sensor log (#20 persists and exports it). */
data class BleLogLine(
    val atMillis: Long,
    val source: SourceId,
    val sessionId: Long,
    val message: String
) {
    override fun toString(): String = "$atMillis $source session=$sessionId $message"
}

/**
 * One raw BLE notification received while a [BleSensorLink] is streaming, together with its parsed
 * measurement or parse error when RunPro knows the characteristic.
 */
data class BleRawNotification(
    val time: Timestamp,
    val sensor: PairedSensor,
    val sessionId: Long,
    val characteristic: UUID,
    val rawBytes: ByteArray,
    val parsed: ParseResult<BleMeasurement>?
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BleRawNotification) return false
        return time == other.time &&
            sensor == other.sensor &&
            sessionId == other.sessionId &&
            characteristic == other.characteristic &&
            rawBytes.contentEquals(other.rawBytes) &&
            parsed == other.parsed
    }

    override fun hashCode(): Int {
        var result = time.hashCode()
        result = 31 * result + sensor.hashCode()
        result = 31 * result + sessionId.hashCode()
        result = 31 * result + characteristic.hashCode()
        result = 31 * result + rawBytes.contentHashCode()
        result = 31 * result + (parsed?.hashCode() ?: 0)
        return result
    }
}

/**
 * The link to one paired sensor: the [BleConnectionStateMachine] over the platform [GattDevicePort],
 * plus what the adapter adds around it (ADR 0018):
 *
 * - measurement bytes are parsed and delivered as samples only while the link streams, from the
 *   current session ([BleSamples] drops what the model cannot hold);
 * - [SensorEvent.Connected] with the first sample of a session, [SensorEvent.Disconnected] (with the
 *   GATT status of a disconnect) when such a session closes. Neither is a recording command (R4). A
 *   session that subscribes but never delivers a sample reports neither: a paired sensor that is
 *   reachable but silent must not raise a lost/back alert pair on every retry (#242);
 * - [CACHE_REFRESH_AFTER] consecutive sessions that fail before streaming, or stream nothing, refresh
 *   the platform GATT cache before the next discovery;
 * - discovery waits while the device is bonding, within its normal deadline;
 * - a session of a bonded device that drops before streaming with an authentication or encryption
 *   status ([STALE_BOND_STATUSES]) removes the bond once per link: the sensor has forgotten the keys
 *   the platform still holds, and every encrypted reconnect would fail the same way (#117).
 *
 * Not thread safe: the owner calls everything on one serial dispatcher, off the recording/UI thread,
 * ticks at [nextDeadlineMillis] (or earlier), and passes times of one boot. [log] must be prompt and never
 * throw.
 */
// The link's callbacks and its tick/deadline pair belong together; the parsing lives in BleSamples.
@Suppress("TooManyFunctions")
class BleSensorLink(
    val sensor: PairedSensor,
    private val port: GattDevicePort,
    private val log: (BleLogLine) -> Unit
) {
    private var onRawNotification: (BleRawNotification) -> Unit = {}

    constructor(
        sensor: PairedSensor,
        port: GattDevicePort,
        log: (BleLogLine) -> Unit,
        onRawNotification: (BleRawNotification) -> Unit
    ) : this(sensor, port, log) {
        this.onRawNotification = onRawNotification
    }
    private val gate = Gate()
    private val machine = BleConnectionStateMachine(gate, sensor.kind.measurements, ::transition)
    private var listener: SensorListener? = null
    private var now = Timestamp(0, 0)
    private var session = 0L
    private var connected = false
    private var announced = false
    private var disconnectStatus: Int? = null
    private var setupFailures = 0
    private var held: GattRequest? = null
    private var malformed = 0
    private var bondRemoved = false
    private var rssi: Int? = null
    private var rssiRequestedAt = 0L
    private var batteryPercent: Int? = null
    private var batteryRequestedSession = 0L
    private var batteryRequestedAt = 0L
    private var drops = 0
    private var streamed = false
    private var reconnects = 0

    private val nowMillis: Long get() = now.elapsedRealtimeNanos / NANOS_PER_MILLI

    val state: BleConnectionState get() = machine.state

    /**
     * True while a screen shows the live links (diagnostics, sensors): the RSSI is then read every
     * [RSSI_WATCHED_INTERVAL_MILLIS] instead of every [RSSI_INTERVAL_MILLIS] (#273). Turning it on makes
     * the next read due at once. Same thread as [tick].
     */
    var rssiWatched = false

    private val rssiInterval: Long
        get() = if (rssiWatched) RSSI_WATCHED_INTERVAL_MILLIS else RSSI_INTERVAL_MILLIS

    val status: BleLinkStatus get() =
        BleLinkStatus(sensor, state, rssi, drops, reconnects, batteryPercent)

    fun start(listener: SensorListener, time: Timestamp) {
        now = time
        if (this.listener != null) return
        this.listener = listener
        machine.start(nowMillis)
    }

    /** Closes the session; nothing reaches the listener afterwards. */
    fun stop(time: Timestamp) {
        now = time
        listener = null
        connected = false
        announced = false
        rssi = null
        batteryPercent = null
        batteryRequestedSession = 0L
        machine.stop(nowMillis)
    }

    // A held request is executed here, outside the controller: report a platform throw as a failure.
    @Suppress("TooGenericExceptionCaught")
    fun tick(time: Timestamp) {
        now = time
        held?.let { request ->
            try {
                if (port.bondState() == BondState.BONDING) return@let
                held = null
                note(request.sessionId, "bonding finished, discovering services")
                port.execute(request)
            } catch (error: Exception) {
                held = null
                note(request.sessionId, "discovery rejected: ${error.message}")
                machine.completed(request.id, STATUS_REJECTED, nowMillis)
            }
        }
        machine.tick(nowMillis)
        // Only while streaming: never next to a resubscription's CCCD writes.
        val streaming = connected && machine.state == BleConnectionState.STREAMING
        if (streaming && nowMillis - rssiRequestedAt >= rssiInterval) {
            rssiRequestedAt = nowMillis
            port.readRssiQuietly(session)
        }
        if (streaming &&
            (
                batteryRequestedSession != session ||
                    nowMillis - batteryRequestedAt >= BATTERY_INTERVAL_MILLIS
                )
        ) {
            batteryRequestedSession = session
            batteryRequestedAt = nowMillis
            port.readBatteryQuietly(session)
        }
    }

    /**
     * The earliest time at which [tick] has something to do: the controller's next deadline, the bonding poll
     * of a held discovery, and the RSSI and battery reads of a streaming link (#272). Null when only a
     * callback can move the link on; it can lie in the past.
     */
    fun nextDeadlineMillis(): Long? {
        val deadlines = mutableListOf<Long>()
        machine.nextDeadlineMillis()?.let(deadlines::add)
        if (held != null) deadlines += nowMillis + BOND_POLL_MILLIS
        if (connected && machine.state == BleConnectionState.STREAMING) {
            deadlines += rssiRequestedAt + rssiInterval
            deadlines += if (batteryRequestedSession != session) {
                nowMillis
            } else {
                batteryRequestedAt + BATTERY_INTERVAL_MILLIS
            }
        }
        return deadlines.minOrNull()
    }

    /** The platform's answer to [GattDevicePort.readRssi]; only the current connection counts. */
    fun rssi(sessionId: Long, value: Int, time: Timestamp) {
        now = time
        if (sessionId == session && connected) rssi = value
    }

    /** The platform's answer to [GattDevicePort.readBattery]; only the current connection counts. */
    fun battery(sessionId: Long, value: ByteArray, time: Timestamp) {
        now = time
        if (sessionId != session || !connected) return
        val parsed = BatteryLevel.parse(value) as? ParseResult.Parsed ?: return
        batteryPercent = parsed.value.percent
    }

    fun completed(requestId: Long, status: Int, time: Timestamp) {
        now = time
        machine.completed(requestId, status, nowMillis)
    }

    fun disconnected(sessionId: Long, status: Int, time: Timestamp) {
        now = time
        disconnectStatus = status
        machine.disconnected(sessionId, status, nowMillis)
        disconnectStatus = null
    }

    fun notified(sessionId: Long, characteristic: UUID, value: ByteArray, time: Timestamp) {
        now = time
        if (value.isEmpty() || listener == null) return
        if (characteristic in sensor.kind.measurements) {
            machine.notification(sessionId, characteristic, nowMillis)
        }
        // The controller may just have closed a link whose resubscription expired.
        val target = listener?.takeIf { sessionId == session && connected } ?: return
        val result = GattParsers.parse(characteristic, value)
        notifyRaw(sessionId, characteristic, value, result)
        when (result) {
            is ParseResult.Parsed -> {
                val measurement = result.value
                if (measurement is BatteryLevel) batteryPercent = measurement.percent
                val samples = BleSamples.from(measurement, now, sensor.source)
                if (samples.isNotEmpty() && !announced) {
                    // The first sample of a session: the sensor really streams (#242).
                    announced = true
                    setupFailures = 0
                    if (streamed) reconnects++
                    streamed = true
                    target.onEvent(SensorEvent.Connected(now, sensor.source))
                }
                samples.forEach(target::onSample)
            }

            is ParseResult.Malformed -> if (malformed++ < MALFORMED_LOG_LIMIT) {
                note(sessionId, "malformed $characteristic: ${result.reason}")
            }

            null -> Unit
        }
    }

    // Raw capture must never disrupt BLE streaming (R4, R8).
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun notifyRaw(
        sessionId: Long,
        characteristic: UUID,
        value: ByteArray,
        result: ParseResult<BleMeasurement>?
    ) {
        try {
            onRawNotification(
                BleRawNotification(now, sensor, sessionId, characteristic, value.copyOf(), result)
            )
        } catch (_: Exception) {
        }
    }

    private fun transition(change: BleTransition) {
        session = change.sessionId
        note(change.sessionId, "${change.from} -> ${change.to}: ${change.reason}")
        val target = listener
        when {
            change.to == BleConnectionState.STREAMING && !connected -> {
                connected = true
                malformed = 0
                rssiRequestedAt = nowMillis
                batteryRequestedSession = change.sessionId
                batteryRequestedAt = nowMillis
                port.readBatteryQuietly(change.sessionId)
            }

            change.to != BleConnectionState.CLOSING ||
                change.from == BleConnectionState.CLOSING -> Unit

            connected -> {
                val reported = announced
                connected = false
                announced = false
                rssi = null
                batteryPercent = null
                if (reported) {
                    drops++
                    target?.onEvent(SensorEvent.Disconnected(now, sensor.source, disconnectStatus))
                } else if (target != null) {
                    // Subscribed but silent (#242): no event, and a candidate for a cache refresh.
                    setupFailures++
                }
            }

            target != null -> {
                setupFailures++
                disconnectStatus?.takeIf { it in STALE_BOND_STATUSES }
                    ?.let { dropStaleBond(change.sessionId, it) }
            }
        }
    }

    // A platform throw is a refused removal; the link keeps retrying as before.
    @Suppress("TooGenericExceptionCaught")
    private fun dropStaleBond(sessionId: Long, status: Int) {
        if (bondRemoved) return
        val removed = try {
            if (port.bondState() != BondState.BONDED) return
            bondRemoved = true
            port.removeBond()
        } catch (error: Exception) {
            note(sessionId, "bond check failed: ${error.message}")
            false
        }
        if (removed) {
            note(sessionId, "removed the stale bond (status=$status)")
        } else {
            note(
                sessionId,
                "cannot remove the stale bond (status=$status): forget the sensor in the " +
                    "watch Bluetooth settings"
            )
        }
    }

    private fun note(sessionId: Long, message: String) {
        log(BleLogLine(nowMillis, sensor.source, sessionId, message))
    }

    /** Adds the cache refresh and bond check in front of discovery; everything else passes through. */
    private inner class Gate : GattPort {
        override fun execute(request: GattRequest) {
            if (request.operation == GattOperation.DISCOVER_SERVICES) {
                if (setupFailures >= CACHE_REFRESH_AFTER) {
                    setupFailures = 0
                    val refreshed = port.refreshServiceCache(request.sessionId)
                    val outcome = if (refreshed) "refreshed" else "cannot refresh"
                    note(request.sessionId, "$outcome the GATT cache")
                }
                val bond = port.bondState()
                note(request.sessionId, "bond=$bond")
                if (bond == BondState.BONDING) {
                    held = request
                    note(request.sessionId, "discovery waits for bonding")
                    return
                }
            }
            port.execute(request)
        }

        override fun close(sessionId: Long) {
            held = null
            port.close(sessionId)
        }
    }

    companion object {
        /** The status a held request reports when the platform rejects it. */
        const val STATUS_REJECTED = -1

        /** Consecutive sessions failing before streaming that trigger a GATT cache refresh. */
        const val CACHE_REFRESH_AFTER = 2

        /**
         * Disconnect statuses of a failed encryption: 5 authentication failure / insufficient
         * authentication (seen with a forgotten key, #117), 6 key missing, 61 MIC failure, 137
         * GATT_AUTH_FAIL.
         */
        val STALE_BOND_STATUSES = setOf(5, 6, 61, 137)

        /** How often a streaming link reads its RSSI when no screen shows it (sensor log only). */
        const val RSSI_INTERVAL_MILLIS = 60_000L

        /** How often a streaming link reads its RSSI while [rssiWatched]. */
        const val RSSI_WATCHED_INTERVAL_MILLIS = 5_000L

        /** How often a streaming link refreshes the optional Battery Level characteristic. */
        const val BATTERY_INTERVAL_MILLIS = 300_000L

        /** How often a held discovery checks whether bonding finished. */
        const val BOND_POLL_MILLIS = 100L

        private const val MALFORMED_LOG_LIMIT = 5
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

// Diagnostics only: a platform throw must never reach the link (R8). No RSSI; the next try is one
// interval later.
@Suppress("TooGenericExceptionCaught", "SwallowedException")
private fun GattDevicePort.readRssiQuietly(sessionId: Long) {
    try {
        readRssi(sessionId)
    } catch (error: Exception) {
        // Reported as no RSSI.
    }
}

// Optional battery read: a missing service or platform throw must never affect streaming (R4, R8).
@Suppress("TooGenericExceptionCaught", "SwallowedException")
private fun GattDevicePort.readBatteryQuietly(sessionId: Long) {
    try {
        readBattery(sessionId)
    } catch (error: Exception) {
        // Reported as unknown battery.
    }
}
