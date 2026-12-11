package com.runpro.wear.history

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.runpro.core.model.RunId
import com.runpro.core.sync.RunHistoryEntry
import com.runpro.core.sync.RunLapSummary
import com.runpro.core.sync.RunSummary
import com.runpro.core.sync.RunSyncState
import com.runpro.wear.ListScreen
import com.runpro.wear.MenuChoice
import com.runpro.wear.R
import kotlin.math.roundToInt

@Composable
internal fun HistoryDetailScreen(
    entry: RunHistoryEntry,
    busy: Boolean,
    feedback: HistoryFeedback?,
    formatDate: (Long) -> String,
    onRetryExport: (RunId) -> Unit,
    onRequestDelete: (RunId) -> Unit,
    onBack: () -> Unit
) {
    val notes = buildList {
        add(syncStateText(entry.syncState))
        if (entry.summary == null && entry.syncState == RunSyncState.PENDING_EXPORT) {
            add(stringResource(R.string.history_finalizing_detail))
        }
        entry.problem?.let { add(it) }
        feedback?.let { add(feedbackText(it)) }
        entry.summary?.let { addAll(summaryNotes(it)) }
        entry.laps.forEach { lap ->
            add(stringResource(R.string.history_laps) + "\n" + lapText(lap))
        }
    }
    val choices = buildList {
        if (entry.canRetryExport) {
            add(
                MenuChoice(
                    stringResource(
                        if (busy) R.string.history_exporting else R.string.history_retry_export
                    ),
                    !busy
                ) {
                    onRetryExport(entry.runId)
                }
            )
        }
        add(
            MenuChoice(stringResource(R.string.history_delete), !busy) {
                onRequestDelete(entry.runId)
            }
        )
    }
    ListScreen(formatDate(entry.startedAtMillis), choices, onBack, notes, notesFirst = true)
}

@Composable
private fun summaryNotes(summary: RunSummary): List<String> = buildList {
    add(
        stringResource(
            R.string.history_summary_distance_time,
            formatDistance(summary.distance),
            formatDuration(summary.timer)
        )
    )
    summary.averagePace?.let { add(stringResource(R.string.history_summary_pace, formatPace(it))) }
    summary.averageHeartRate?.let {
        val maximum = summary.maxHeartRate
        add(
            if (maximum == null) {
                stringResource(R.string.history_summary_hr_avg, it.bpm)
            } else {
                stringResource(R.string.history_summary_hr_avg_max, it.bpm, maximum.bpm)
            }
        )
    }
    summary.averageCadence?.let {
        add(stringResource(R.string.history_summary_cadence, it.stepsPerMinute.roundToInt()))
    }
    if (summary.ascent.meters > 0.0 || summary.descent.meters > 0.0) {
        add(
            stringResource(
                R.string.history_summary_elevation,
                summary.ascent.meters.roundToInt(),
                summary.descent.meters.roundToInt()
            )
        )
    }
    if (summary.elapsed > summary.timer) {
        add(stringResource(R.string.history_summary_elapsed, formatDuration(summary.elapsed)))
    }
}

@Composable
internal fun DeleteConfirmScreen(
    entry: RunHistoryEntry,
    onConfirm: (RunId) -> Unit,
    onCancel: () -> Unit
) {
    ListScreen(
        title = stringResource(R.string.history_delete_confirm_title),
        choices = listOf(
            MenuChoice(stringResource(R.string.history_cancel), click = onCancel),
            MenuChoice(stringResource(R.string.history_delete_confirm_action)) {
                onConfirm(entry.runId)
            }
        ),
        close = onCancel,
        closeLabel = stringResource(R.string.history_cancel),
        notes = listOf(
            stringResource(
                if (entry.isUnsynced) {
                    R.string.history_delete_confirm_unsynced
                } else {
                    R.string.history_delete_confirm_synced
                }
            )
        ),
        notesFirst = true
    )
}

@Composable
private fun feedbackText(feedback: HistoryFeedback): String = when (feedback) {
    is HistoryFeedback.Exported -> stringResource(R.string.history_feedback_exported)

    is HistoryFeedback.AlreadySynced -> stringResource(R.string.history_feedback_already_synced)

    is HistoryFeedback.ExportFailed -> stringResource(
        R.string.history_feedback_export_failed,
        feedback.reason
    )
}

@Composable
private fun lapText(lap: RunLapSummary): String {
    val parts = mutableListOf(
        stringResource(
            R.string.history_lap_row,
            lap.index + 1,
            formatDistance(lap.distance),
            formatDuration(lap.timer)
        )
    )
    lap.averagePace?.let { parts += formatPace(it) }
    lap.averageHeartRate?.let { parts += stringResource(R.string.source_heart_rate, it.bpm) }
    return parts.joinToString(" · ")
}
