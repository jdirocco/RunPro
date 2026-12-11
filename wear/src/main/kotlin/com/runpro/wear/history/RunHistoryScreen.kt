package com.runpro.wear.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ProgressIndicatorDefaults
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.RunId
import com.runpro.core.sync.RunHistoryEntry
import com.runpro.core.sync.RunSyncState
import com.runpro.wear.ListScreen
import com.runpro.wear.R
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme
import kotlinx.coroutines.flow.StateFlow

private sealed interface HistoryRoute {
    data object List : HistoryRoute
    data class Detail(val runId: RunId) : HistoryRoute
    data class ConfirmDelete(val runId: RunId) : HistoryRoute
}

@Composable
fun RunHistoryHost(
    historyState: StateFlow<HistoryUiState>,
    onRetryExport: (RunId) -> Unit,
    onDelete: (RunId) -> Unit,
    onClearFeedback: () -> Unit,
    onClose: () -> Unit,
    formatDate: (Long) -> String = ::formatRunDate,
    theme: DisplayTheme = DisplayTheme.DARK
) {
    val state by historyState.collectAsState()
    var route by remember { mutableStateOf<HistoryRoute>(HistoryRoute.List) }
    val selectedId = when (val current = route) {
        HistoryRoute.List -> null
        is HistoryRoute.Detail -> current.runId
        is HistoryRoute.ConfirmDelete -> current.runId
    }
    val selectedEntry = selectedId?.let { id -> state.runs.firstOrNull { it.runId == id } }
    val effectiveRoute = if (selectedId != null && selectedEntry == null) {
        HistoryRoute.List
    } else {
        route
    }

    BackHandler {
        when (effectiveRoute) {
            HistoryRoute.List -> onClose()

            is HistoryRoute.Detail -> {
                onClearFeedback()
                route = HistoryRoute.List
            }

            is HistoryRoute.ConfirmDelete -> route = HistoryRoute.Detail(effectiveRoute.runId)
        }
    }

    RunProTheme(theme) {
        RunProScaffold {
            when (effectiveRoute) {
                HistoryRoute.List -> HistoryListScreen(
                    state = state,
                    formatDate = formatDate,
                    onOpenRun = { id ->
                        onClearFeedback()
                        route = HistoryRoute.Detail(id)
                    },
                    onClose = onClose
                )

                is HistoryRoute.Detail -> HistoryDetailScreen(
                    entry = requireNotNull(selectedEntry),
                    busy = state.busyRunId == selectedEntry.runId,
                    feedback = state.feedback?.takeIf { it.matches(selectedEntry.runId) },
                    formatDate = formatDate,
                    onRetryExport = onRetryExport,
                    onRequestDelete = { route = HistoryRoute.ConfirmDelete(it) },
                    onBack = {
                        onClearFeedback()
                        route = HistoryRoute.List
                    }
                )

                is HistoryRoute.ConfirmDelete -> DeleteConfirmScreen(
                    entry = requireNotNull(selectedEntry),
                    onConfirm = { id ->
                        onDelete(id)
                        route = HistoryRoute.List
                    },
                    onCancel = { route = HistoryRoute.Detail(effectiveRoute.runId) }
                )
            }
        }
    }
}

@Composable
private fun HistoryListScreen(
    state: HistoryUiState,
    formatDate: (Long) -> String,
    onOpenRun: (RunId) -> Unit,
    onClose: () -> Unit
) {
    if (state.runs.isEmpty()) {
        ListScreen(
            title = stringResource(R.string.history_title),
            choices = emptyList(),
            close = onClose,
            notes = listOf(
                stringResource(
                    when {
                        state.failed -> R.string.history_failed
                        state.loading -> R.string.history_loading
                        else -> R.string.history_empty
                    }
                )
            )
        )
    } else {
        val pendingExportCount = state.runs.count { it.syncState == RunSyncState.PENDING_EXPORT }
        ListScreen(
            back = onClose,
            title = stringResource(R.string.history_title),
            closeLabel = stringResource(R.string.history_back)
        ) {
            if (pendingExportCount > 0) {
                item(key = "finalizing-banner") {
                    HistoryFinalizingBanner(pendingExportCount)
                }
            }
            items(state.runs.size, key = { state.runs[it].runId.value }) { index ->
                val entry = state.runs[index]
                HistoryRunRow(entry, formatDate, onOpenRun)
            }
        }
    }
}

@Composable
private fun HistoryFinalizingBanner(count: Int) {
    val palette = RunProTheme.palette
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.infoContainer, shape)
            .border(RunProSpacing.hairline, palette.info, shape)
            .padding(horizontal = RunProSpacing.sm, vertical = RunProSpacing.xs)
            .testTag("history-finalizing-banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RunProSpacing.xs, Alignment.CenterHorizontally)
    ) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(BANNER_SPINNER_SIZE.dp)
                .testTag("history-finalizing-progress"),
            colors = ProgressIndicatorDefaults.colors(
                indicatorColor = palette.info,
                trackColor = palette.info.copy(alpha = SPINNER_TRACK_ALPHA)
            ),
            strokeWidth = BANNER_SPINNER_STROKE.dp
        )
        Text(
            text = pluralStringResource(R.plurals.history_finalizing_banner, count, count),
            style = MaterialTheme.typography.labelSmall,
            color = palette.onInfoContainer,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun HistoryRunRow(
    entry: RunHistoryEntry,
    formatDate: (Long) -> String,
    onOpenRun: (RunId) -> Unit
) {
    val summary = entry.summary
    val metrics = when {
        summary != null -> stringResource(
            R.string.history_row_metrics,
            formatDistance(summary.distance),
            formatDuration(summary.timer)
        )

        entry.syncState == RunSyncState.PENDING_EXPORT ->
            stringResource(R.string.history_finalizing_saved)

        else -> entry.runId.value
    }
    Button(onClick = { onOpenRun(entry.runId) }, modifier = Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (entry.startedAtMillis > 0L) {
                Text(formatDate(entry.startedAtMillis), textAlign = TextAlign.Center)
            }
            Text(metrics, textAlign = TextAlign.Center)
            if (entry.syncState == RunSyncState.PENDING_EXPORT) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RunProSpacing.xs)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(ROW_SPINNER_SIZE.dp)
                            .testTag("history-row-finalizing-progress"),
                        strokeWidth = ROW_SPINNER_STROKE.dp
                    )
                    Text(syncStateText(entry.syncState), textAlign = TextAlign.Center)
                }
            } else {
                Text(syncStateText(entry.syncState), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun CenteredText(text: String) {
    Text(text, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
}

@Composable
internal fun syncStateText(state: RunSyncState): String = stringResource(
    when (state) {
        RunSyncState.PENDING_EXPORT -> R.string.history_sync_pending_export
        RunSyncState.PENDING_SYNC -> R.string.history_sync_waiting_phone
        RunSyncState.SYNCED -> R.string.history_sync_synced
        RunSyncState.EXPORT_FAILED -> R.string.history_sync_export_failed
    }
)

private fun HistoryFeedback.matches(runId: RunId): Boolean = when (this) {
    is HistoryFeedback.Exported -> this.runId == runId
    is HistoryFeedback.AlreadySynced -> this.runId == runId
    is HistoryFeedback.ExportFailed -> this.runId == runId
}

private const val BANNER_SPINNER_SIZE = 14
private const val BANNER_SPINNER_STROKE = 2f
private const val ROW_SPINNER_SIZE = 12
private const val ROW_SPINNER_STROKE = 1.5f
private const val SPINNER_TRACK_ALPHA = 0.25f
