package com.runpro.wear.ble

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.ScannedSensor
import com.runpro.core.ble.SensorCheckResult
import com.runpro.core.ble.SensorWarning
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.CalibrationSuggestion
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.SourcePriorities
import com.runpro.wear.browseTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w227dp-h227dp")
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
        compose.browseTo("Pair HR strap").performClick()
        compose.browseTo("Pair footpod").performClick()
        compose.browseTo("Pair Stryd").performClick()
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
        compose.browseTo("Stryd: Stryd 4").performClick()
        compose.onNodeWithText("Pair footpod").assertDoesNotExist()
        compose.onNodeWithText("Pair Stryd").assertDoesNotExist()
        compose.browseTo("Forget").performClick()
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
        compose.browseTo("Footpod: Pod")
        compose.onNodeWithText("Pair Stryd").assertDoesNotExist()
        compose.browseTo("Pair HR strap")
    }

    @Test
    fun `a foot sensor's calibration can be viewed, edited and reset (#219)`() {
        val footpod = PairedSensor("AA:BB:CC:DD:EE:02", BleSensorKind.FOOTPOD, "Pod")
        var state by mutableStateOf(
            SensorScreenState(
                paired = listOf(strap, footpod),
                bluetoothAllowed = true,
                calibration = DistanceCalibration().with(footpod.source, 0.98)
            )
        )
        compose.setContent {
            SensorScreen(
                state,
                SensorActions(updateCalibration = { state = state.copy(calibration = it) })
            )
        }
        compose.browseTo("Footpod: Pod").performClick()
        compose.browseTo("Calibration: ×0.980").performClick()
        compose.browseTo("Increase +").performClick()
        compose.browseTo("Increase +").performClick()
        compose.browseTo("Save").performClick()
        assertEquals(0.99, state.calibration.factorOf(footpod.source), 1e-9)
        compose.browseTo("Calibration: ×0.990").performClick()
        compose.browseTo("Reset ×1.000").performClick()
        assertEquals(DistanceCalibration(), state.calibration)
        compose.browseTo("Calibration: ×1.000").assertIsDisplayed()
    }

    @Test
    fun `a GPS suggestion for a foot sensor is shown, applied or dismissed (#220)`() {
        val footpod = PairedSensor("AA:BB:CC:DD:EE:02", BleSensorKind.FOOTPOD, "Pod")
        val suggestion = CalibrationSuggestion(footpod.source.value, 1.042, "run-1", 5210.0, 5000.0)
        var state by mutableStateOf(
            SensorScreenState(
                paired = listOf(strap, footpod),
                bluetoothAllowed = true,
                advice = CalibrationAdvice().with(suggestion)
            )
        )
        compose.setContent {
            SensorScreen(
                state,
                SensorActions(
                    updateCalibration = { state = state.copy(calibration = it) },
                    updateAdvice = { state = state.copy(advice = it) }
                )
            )
        }
        compose.browseTo("GPS suggests a new foot sensor calibration", substring = true)
        compose.browseTo("Footpod: Pod").performClick()
        compose.browseTo("Calibration: ×1.000 · GPS ×1.042").performClick()
        compose.browseTo("Dismiss GPS").performClick()
        assertEquals(CalibrationAdvice(), state.advice)
        assertEquals(DistanceCalibration(), state.calibration)
        compose.browseTo("Cancel").performClick()

        state = state.copy(advice = CalibrationAdvice().with(suggestion))
        compose.browseTo("Calibration: ×1.000 · GPS ×1.042").performClick()
        compose.browseTo("Apply GPS ×1.042").performClick()
        assertEquals(1.042, state.calibration.factorOf(footpod.source), 1e-9)
        assertEquals(CalibrationAdvice(), state.advice)
        compose.browseTo("Calibration: ×1.042").assertIsDisplayed()
    }

    @Test
    fun `a heart rate strap has no calibration`() {
        compose.setContent {
            SensorScreen(
                SensorScreenState(paired = listOf(strap), bluetoothAllowed = true),
                SensorActions()
            )
        }
        compose.browseTo("Strap: Polar H10").performClick()
        compose.browseTo("Rename")
        compose.onNodeWithText("Calibration", substring = true).assertDoesNotExist()
    }

    @Test
    fun `without the permission the screen asks for it before pairing`() {
        var asked = false
        compose.setContent {
            SensorScreen(SensorScreenState(), SensorActions(allowBluetooth = { asked = true }))
        }
        compose.browseTo("Pair HR strap").assertIsNotEnabled()
        compose.browseTo("Allow").performClick()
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
        compose.browseTo("Strap: Polar H10").performClick()
        compose.browseTo("Battery: 85%\nSignal: -64 dBm (Good)")
        compose.browseTo(
            "Warning: connected to another app on the watch. Disconnect it there."
        )
        compose.browseTo("Check battery & signal").performClick()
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
        compose.browseTo("Strap: Polar H10").performClick()
        compose.browseTo("Rename").performClick()
        compose.onNodeWithTag(SENSOR_RENAME_INPUT_TAG).performTextReplacement("Race Strap")
        compose.browseTo("Save").performClick()
        assertEquals(listOf(BleSensorKind.HEART_RATE to "Race Strap"), renames)

        // Reset clears the custom name.
        compose.browseTo("Rename").performClick()
        compose.browseTo("Reset name").performClick()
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
        compose.browseTo("Source priorities").performClick()
        compose.browseTo("HR: Strap → Wrist").performClick()
        compose.browseTo("Cadence: Footpod → Watch").performClick()
        compose.browseTo("Distance: Footpod → GPS").performClick()
        compose.browseTo("Pace: Footpod → GPS").performClick()
        assertEquals(SourcePreference.WATCH_FIRST, updates[0].heartRate)
        assertEquals(SourcePreference.WATCH_FIRST, updates[1].cadence)
        assertEquals(SourcePreference.WATCH_FIRST, updates[2].distance)
        assertEquals(SourcePreference.WATCH_FIRST, updates[3].speed)
    }

    @Test
    fun `long scan list can select the last result and stop after results shrink`() {
        val results = (1..20).map { index ->
            ScannedSensor(
                PairedSensor(
                    "AA:BB:CC:DD:EE:${index.toString(16).uppercase().padStart(2, '0')}",
                    BleSensorKind.HEART_RATE,
                    "Strap $index"
                )
            )
        }
        var state by mutableStateOf(
            SensorScreenState(
                bluetoothAllowed = true,
                searching = BleSensorKind.HEART_RATE,
                found = results
            )
        )
        val chosen = mutableListOf<PairedSensor>()
        var stops = 0
        compose.setContent {
            SensorScreen(state, SensorActions(choose = { chosen += it }, stopSearch = { stops++ }))
        }
        compose.onNodeWithTag("next-page").assertDoesNotExist()
        compose.browseTo("Strap 20").assertIsDisplayed().performClick()
        assertEquals(listOf(results.last().sensor), chosen)
        compose.runOnIdle { state = state.copy(found = results.take(1)) }
        compose.browseTo("Stop searching").performClick()
        assertEquals(1, stops)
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
        compose.browseTo("H10 · -58 dBm (Strong)").performClick()
        compose.browseTo("Warning: seems connected to another device", substring = true)
        assertEquals(listOf(found), chosen)
    }
}
