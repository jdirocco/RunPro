package com.runpro.wear.ble

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.ScannedSensor
import com.runpro.core.ble.SensorCheckResult
import com.runpro.core.ble.SensorWarning
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.SourcePriorities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w227dp-h2500dp")
class SensorScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val strap = PairedSensor("AA:BB:CC:DD:EE:01", BleSensorKind.HEART_RATE, "Polar H10")

    @Test
    fun `unpaired kinds offer pairing once Bluetooth is allowed`() {
        val asked = mutableListOf<BleSensorKind>()
        compose.setContent {
            SensorScreen(
                SensorScreenState(bluetoothAllowed = true),
                SensorActions(pair = { asked += it })
            )
        }
        compose.onNodeWithText("Pair HR strap").performScrollTo().performClick()
        compose.onNodeWithText("Pair footpod").performScrollTo().performClick()
        compose.onNodeWithText("Pair Stryd").performScrollTo().performClick()
        assertEquals(
            listOf(BleSensorKind.HEART_RATE, BleSensorKind.FOOTPOD, BleSensorKind.STRYD),
            asked
        )
    }

    @Test
    fun `a paired Stryd takes the foot slot, so no footpod is offered until it is forgotten`() {
        val forgotten = mutableListOf<BleSensorKind>()
        val stryd = PairedSensor("AA:BB:CC:DD:EE:03", BleSensorKind.STRYD, "Stryd 4")
        compose.setContent {
            SensorScreen(
                SensorScreenState(paired = listOf(strap, stryd), bluetoothAllowed = true),
                SensorActions(forget = { forgotten += it })
            )
        }
        compose.onNodeWithText("Stryd: Stryd 4").performScrollTo()
        compose.onNodeWithText("Pair footpod").assertDoesNotExist()
        compose.onNodeWithText("Pair Stryd").assertDoesNotExist()
        compose.onAllNodesWithText("Forget")[1].performScrollTo().performClick()
        assertEquals(listOf(BleSensorKind.STRYD), forgotten)
    }

    @Test
    fun `a paired footpod hides the Stryd pairing`() {
        val footpod = PairedSensor("AA:BB:CC:DD:EE:02", BleSensorKind.FOOTPOD, "Pod")
        compose.setContent {
            SensorScreen(
                SensorScreenState(paired = listOf(footpod), bluetoothAllowed = true),
                SensorActions()
            )
        }
        compose.onNodeWithText("Footpod: Pod").performScrollTo()
        compose.onNodeWithText("Pair Stryd").assertDoesNotExist()
        compose.onNodeWithText("Pair HR strap").performScrollTo()
    }

    @Test
    fun `without the permission the screen asks for it before pairing`() {
        var asked = false
        compose.setContent {
            SensorScreen(SensorScreenState(), SensorActions(allowBluetooth = { asked = true }))
        }
        compose.onNodeWithText("Pair HR strap").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Allow").performScrollTo().performClick()
        assertTrue(asked)
    }

    @Test
    fun `a paired strap shows battery, signal, conflict warning and check button`() {
        val checked = mutableListOf<PairedSensor>()
        compose.setContent {
            SensorScreen(
                SensorScreenState(
                    paired = listOf(strap),
                    bluetoothAllowed = true,
                    statuses = mapOf(
                        strap.address to SensorCheckResult(
                            batteryPercent = 85,
                            rssi = -64,
                            warning = SensorWarning.CONNECTED_TO_OTHER_APP
                        )
                    )
                ),
                SensorActions(check = { checked += it })
            )
        }
        compose.onNodeWithText("Strap: Polar H10").performScrollTo()
        compose.onNodeWithText("Battery: 85%\nSignal: -64 dBm (Good)").performScrollTo()
        compose.onNodeWithText(
            "Warning: connected to another app on the watch. Disconnect it there."
        ).performScrollTo()
        compose.onNodeWithText("Check battery & signal").performScrollTo().performClick()
        assertEquals(listOf(strap), checked)
    }

    @Test
    fun `renaming edits or resets a paired sensor name`() {
        val renames = mutableListOf<Pair<BleSensorKind, String?>>()
        compose.setContent {
            SensorScreen(
                SensorScreenState(paired = listOf(strap), bluetoothAllowed = true),
                SensorActions(rename = { kind, name -> renames += kind to name })
            )
        }
        compose.onNodeWithText("Rename").performScrollTo().performClick()
        compose.onNodeWithTag(SENSOR_RENAME_INPUT_TAG).performTextReplacement("Race Strap")
        compose.onNodeWithText("Save").performScrollTo().performClick()
        assertEquals(listOf(BleSensorKind.HEART_RATE to "Race Strap"), renames)

        // Reset clears the custom name.
        compose.onNodeWithText("Rename").performScrollTo().performClick()
        compose.onNodeWithText("Reset name").performScrollTo().performClick()
        assertEquals(BleSensorKind.HEART_RATE to null, renames.last())
    }

    @Test
    fun `source priorities screen toggles HR, cadence, distance and pace preferences`() {
        val updates = mutableListOf<SourcePriorities>()
        compose.setContent {
            SensorScreen(
                SensorScreenState(
                    paired = listOf(
                        strap,
                        PairedSensor("AA:BB:CC:DD:EE:02", BleSensorKind.FOOTPOD, "Pod")
                    ),
                    bluetoothAllowed = true
                ),
                SensorActions(updatePriorities = { updates += it })
            )
        }
        compose.onNodeWithText("Source priorities").performScrollTo().performClick()
        compose.onNodeWithText("HR: Strap → Wrist").performScrollTo().performClick()
        compose.onNodeWithText("Cadence: Footpod → Watch").performScrollTo().performClick()
        compose.onNodeWithText("Distance: Footpod → GPS").performScrollTo().performClick()
        compose.onNodeWithText("Pace: Footpod → GPS").performScrollTo().performClick()
        assertEquals(SourcePreference.WATCH_FIRST, updates[0].heartRate)
        assertEquals(SourcePreference.WATCH_FIRST, updates[1].cadence)
        assertEquals(SourcePreference.WATCH_FIRST, updates[2].distance)
        assertEquals(SourcePreference.WATCH_FIRST, updates[3].speed)
    }

    @Test
    fun `scan results show signal strength and non-connectable warning while searching`() {
        val chosen = mutableListOf<PairedSensor>()
        val found = PairedSensor("AA:BB:CC:DD:EE:05", BleSensorKind.HEART_RATE, "H10")
        val busy = PairedSensor("AA:BB:CC:DD:EE:06", BleSensorKind.HEART_RATE, "Busy Strap")
        compose.setContent {
            SensorScreen(
                SensorScreenState(
                    bluetoothAllowed = true,
                    searching = BleSensorKind.HEART_RATE,
                    found = listOf(
                        ScannedSensor(found, rssi = -58, connectable = true),
                        ScannedSensor(busy, rssi = -80, connectable = false)
                    )
                ),
                SensorActions(choose = { chosen += it })
            )
        }
        compose.onNodeWithText("Pair footpod").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("H10 · -58 dBm (Strong)").performScrollTo().performClick()
        compose.onNodeWithText(
            "Warning: seems connected to another device (not connectable)."
        ).performScrollTo()
        assertEquals(listOf(found), chosen)
    }
}
