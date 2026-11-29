package com.runpro.wear.diagnostics

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.runpro.core.ble.BleConnectionState
import com.runpro.core.ble.SourceDiagnostic
import com.runpro.core.ble.SourceState
import com.runpro.core.model.SourceId
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w227dp-h2000dp")
class DiagnosticsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val strap = SourceDiagnostic(
        SourceId.ble("AA:BB:CC:DD:EE:01"),
        "Strap",
        SourceState.RECEIVING,
        lastSampleAgeMillis = 800,
        samples = 1_200,
        link = BleConnectionState.STREAMING,
        rssi = -64,
        drops = 2,
        reconnects = 2
    )
    private val wrist = SourceDiagnostic(
        SourceId.HEALTH_SERVICES,
        null,
        SourceState.SILENT,
        lastSampleAgeMillis = 7_300,
        samples = 30,
        lastEvent = "gps_lost",
        gpsFix = false
    )

    @Test
    fun `every source shows its link, RSSI, reconnects and last sample age`() {
        val rows = MutableStateFlow(listOf(strap, wrist))
        compose.setContent { DiagnosticsScreen(rows, MutableStateFlow(ExportStatus.Idle), null) {} }
        compose.onNodeWithText("Link: streaming", substring = true).assertIsDisplayed()
        compose.onNodeWithText("RSSI: -64 dBm", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Drops 2 · reconnects 2", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Last sample 0.8 s ago (1200)", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Silent", substring = true).assertIsDisplayed()
        compose.onNodeWithText("No GPS fix", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Last event: gps_lost", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Export the logs from Settings after the run.").assertIsDisplayed()
    }

    @Test
    fun `outside a run the logs can be exported and the result is shown`() {
        val status = MutableStateFlow<ExportStatus>(ExportStatus.Idle)
        var exports = 0
        compose.setContent {
            DiagnosticsScreen(MutableStateFlow(emptyList()), status, { exports++ }) {}
        }
        compose.onNodeWithText("No sensor data yet", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Export logs").performClick()
        assertEquals(1, exports)
        status.value = ExportStatus.Delivered("Download/RunPro/runpro-diagnostics-1.zip")
        compose.onNodeWithText("Saved on the phone: Download/RunPro/runpro-diagnostics-1.zip")
            .assertIsDisplayed()
        status.value = ExportStatus.PhoneUnreachable
        compose.onNodeWithText("Phone not reachable", substring = true).assertIsDisplayed()
    }
}
