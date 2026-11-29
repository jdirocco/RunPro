package com.runpro.core.ble

/** A BLE sensor seen during a pairing scan (#18). */
data class ScannedSensor(
    val sensor: PairedSensor,
    val rssi: Int? = null,
    val connectable: Boolean = true
)

/** Coarse signal bucket derived from RSSI in dBm for the watch UI (#18). */
enum class SignalStrength { STRONG, GOOD, FAIR, WEAK }

/** Classifies a BLE RSSI reading (dBm, closer to 0 is stronger). */
fun signalStrength(rssi: Int): SignalStrength = when {
    rssi >= RSSI_STRONG -> SignalStrength.STRONG
    rssi >= RSSI_GOOD -> SignalStrength.GOOD
    rssi >= RSSI_FAIR -> SignalStrength.FAIR
    else -> SignalStrength.WEAK
}

private const val RSSI_STRONG = -60
private const val RSSI_GOOD = -75
private const val RSSI_FAIR = -88

/**
 * Why a paired or discovered BLE sensor may fail to connect to RunPro (#18).
 * Most running straps and footpods accept only one active BLE connection.
 */
enum class SensorWarning {
    /** Another app on the watch (e.g. Samsung Health or Gear Tracker) holds a GATT link to it. */
    CONNECTED_TO_OTHER_APP,

    /** Scan advertisement indicates the device is not connectable (likely connected elsewhere). */
    NOT_CONNECTABLE,

    /** Status probe could not connect: the sensor is asleep or connected to another device (phone). */
    UNREACHABLE,

    /** Watch system Bluetooth holds a bond; another app or stale keys may interfere (#117). */
    BONDED_IN_SYSTEM
}

/** Snapshot of an on-demand or live inspection for one paired sensor (#18). */
data class SensorCheckResult(
    val batteryPercent: Int? = null,
    val rssi: Int? = null,
    val warning: SensorWarning? = null
)

/**
 * Picks the highest-severity conflict warning for a BLE sensor (#18).
 * When [runProStreaming] is true, [connectedExternally] reflects RunPro's own GATT connection.
 */
fun assessSensorWarning(
    connectedExternally: Boolean,
    runProStreaming: Boolean,
    bondState: BondState,
    probeUnreachable: Boolean = false,
    connectable: Boolean = true
): SensorWarning? = when {
    !runProStreaming && connectedExternally -> SensorWarning.CONNECTED_TO_OTHER_APP
    !connectable -> SensorWarning.NOT_CONNECTABLE
    probeUnreachable -> SensorWarning.UNREACHABLE
    bondState == BondState.BONDED -> SensorWarning.BONDED_IN_SYSTEM
    else -> null
}
