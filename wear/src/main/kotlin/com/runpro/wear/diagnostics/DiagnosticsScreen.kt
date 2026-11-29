package com.runpro.wear.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import com.runpro.core.ble.SourceDiagnostic
import com.runpro.core.ble.SourceState
import com.runpro.core.model.DisplayTheme
import com.runpro.wear.Paragraph
import com.runpro.wear.QuietButton
import com.runpro.wear.R
import com.runpro.wear.WideButton
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow

/**
 * The live view of every source (#20): link state, RSSI, drops and reconnects of each paired sensor, the
 * age of the last sample of every source. Reads the service's once-a-second snapshot only; nothing here
 * reaches the recording. [onExport] is null while a run is in progress: export runs from Settings.
 */
@Composable
internal fun DiagnosticsScreen(
    rows: StateFlow<List<SourceDiagnostic>>,
    export: StateFlow<ExportStatus>,
    onExport: (() -> Unit)?,
    theme: DisplayTheme = DisplayTheme.DARK,
    close: () -> Unit
) {
    val sources by rows.collectAsState()
    val status by export.collectAsState()
    BackHandler(onBack = close)
    RunProTheme(theme) {
        RunProScaffold {
            ScalingLazyColumn {
                item { Paragraph(stringResource(R.string.diagnostics_title)) }
                if (sources.isEmpty()) item { Paragraph(stringResource(R.string.diagnostics_none)) }
                sources.forEach { row -> item(key = row.source.value) { SourceRow(row) } }
                if (onExport != null) {
                    item { Paragraph(stringResource(R.string.diagnostics_export_note)) }
                    item {
                        WideButton(
                            stringResource(R.string.diagnostics_export),
                            enabled = status != ExportStatus.Working,
                            onClick = onExport
                        )
                    }
                    if (status != ExportStatus.Idle) item { ExportText(status) }
                } else {
                    item { Paragraph(stringResource(R.string.diagnostics_export_after_run)) }
                }
                item { QuietButton(stringResource(R.string.history_back), close) }
            }
        }
    }
}

@Composable
private fun SourceRow(row: SourceDiagnostic) {
    val lines = buildList {
        add(listOfNotNull(row.name, row.source.value).joinToString("\n"))
        row.link?.let {
            add(stringResource(R.string.diagnostics_link, it.name.lowercase(Locale.ROOT)))
        }
        row.rssi?.let { add(stringResource(R.string.diagnostics_rssi, it)) }
        row.batteryPercent?.let { add(stringResource(R.string.diagnostics_battery, it)) }
        if (row.link != null) {
            add(stringResource(R.string.diagnostics_reconnects, row.drops, row.reconnects))
        }
        add(stringResource(stateText(row.state)))
        add(
            row.lastSampleAgeMillis?.let {
                stringResource(R.string.diagnostics_last_sample, seconds(it), row.samples)
            } ?: stringResource(R.string.diagnostics_no_sample)
        )
        row.gpsFix?.let {
            add(
                stringResource(
                    if (it) R.string.diagnostics_gps_fix else R.string.diagnostics_gps_no_fix
                )
            )
        }
        row.lastEvent?.let { add(stringResource(R.string.diagnostics_last_event, it)) }
    }
    Paragraph(lines.joinToString("\n"))
}

private fun stateText(state: SourceState): Int = when (state) {
    SourceState.RECEIVING -> R.string.diagnostics_receiving
    SourceState.SILENT -> R.string.diagnostics_silent
    SourceState.NO_DATA -> R.string.diagnostics_no_data
}

@Composable
private fun ExportText(status: ExportStatus) {
    val text = when (status) {
        ExportStatus.Idle -> return
        ExportStatus.Working -> stringResource(R.string.diagnostics_exporting)
        is ExportStatus.Delivered -> stringResource(R.string.diagnostics_exported, status.location)
        ExportStatus.PhoneUnreachable -> stringResource(R.string.diagnostics_no_phone)
        is ExportStatus.Failed -> stringResource(R.string.diagnostics_export_failed, status.reason)
    }
    Paragraph(text)
}

/** Tenths of a second, e.g. `0.8`. */
internal fun seconds(millis: Long): String = String.format(
    Locale.getDefault(),
    "%.1f",
    millis / MILLIS_PER_SECOND
)

private const val MILLIS_PER_SECOND = 1_000.0
