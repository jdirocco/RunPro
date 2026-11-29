package com.runpro.core.ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SensorInspectionTest {
    @Test
    fun `signal strength classifies RSSI thresholds`() {
        assertEquals(SignalStrength.STRONG, signalStrength(-45))
        assertEquals(SignalStrength.STRONG, signalStrength(-60))
        assertEquals(SignalStrength.GOOD, signalStrength(-61))
        assertEquals(SignalStrength.GOOD, signalStrength(-75))
        assertEquals(SignalStrength.FAIR, signalStrength(-76))
        assertEquals(SignalStrength.FAIR, signalStrength(-88))
        assertEquals(SignalStrength.WEAK, signalStrength(-89))
        assertEquals(SignalStrength.WEAK, signalStrength(-105))
    }

    @Test
    fun `connected externally while RunPro is not streaming warns of another app`() {
        assertEquals(
            SensorWarning.CONNECTED_TO_OTHER_APP,
            assessSensorWarning(
                connectedExternally = true,
                runProStreaming = false,
                bondState = BondState.BONDED,
                probeUnreachable = true,
                connectable = false
            )
        )
    }

    @Test
    fun `external GATT connection is not a conflict when RunPro itself is streaming`() {
        assertNull(
            assessSensorWarning(
                connectedExternally = true,
                runProStreaming = true,
                bondState = BondState.NONE
            )
        )
    }

    @Test
    fun `non-connectable advertisement warns before unreachable or bonded`() {
        assertEquals(
            SensorWarning.NOT_CONNECTABLE,
            assessSensorWarning(
                connectedExternally = false,
                runProStreaming = false,
                bondState = BondState.BONDED,
                probeUnreachable = true,
                connectable = false
            )
        )
    }

    @Test
    fun `unreachable probe warns that sensor may be asleep or connected elsewhere`() {
        assertEquals(
            SensorWarning.UNREACHABLE,
            assessSensorWarning(
                connectedExternally = false,
                runProStreaming = false,
                bondState = BondState.BONDED,
                probeUnreachable = true,
                connectable = true
            )
        )
    }

    @Test
    fun `system bond alone gives an advisory warning and clean state gives none`() {
        assertEquals(
            SensorWarning.BONDED_IN_SYSTEM,
            assessSensorWarning(
                connectedExternally = false,
                runProStreaming = false,
                bondState = BondState.BONDED
            )
        )
        assertNull(
            assessSensorWarning(
                connectedExternally = false,
                runProStreaming = false,
                bondState = BondState.NONE
            )
        )
        assertNull(
            assessSensorWarning(
                connectedExternally = false,
                runProStreaming = false,
                bondState = BondState.BONDING
            )
        )
    }
}
