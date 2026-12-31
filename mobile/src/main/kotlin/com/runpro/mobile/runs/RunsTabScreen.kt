package com.runpro.mobile.runs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.runpro.core.sync.FitRunSummary
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.mobile.R
import com.runpro.mobile.strava.StravaScreen
import com.runpro.mobile.strava.formatRunDistance
import com.runpro.mobile.strava.formatRunDuration
import com.runpro.mobile.strava.formatRunHeartRate
import com.runpro.mobile.strava.formatRunPace

private val CardShape = RoundedCornerShape(12.dp)

/** Runs tab (#295): the run list first; services and per-run details open in bottom sheets. */
@Composable
internal fun RunsTabScreen(screen: StravaScreen, modifier: Modifier = Modifier) {
    val history = screen.history
    val state = screen.state
    val runs = state?.runs.orEmpty()
    BackHandler(enabled = history.selection != null, onBack = history::cancelSelection)
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        RunsHeader(screen, hasRuns = runs.isNotEmpty())
        screen.message?.let { MessageBanner(it, screen::dismissMessage) }
        LazyColumn(
            modifier = Modifier.weight(1f).testTag("runs_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            item(key = "services") { ServicesStrip(screen) }
            if (runs.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(
                            if (state == null) R.string.runs_loading else R.string.strava_runs_empty
                        ),
                        Modifier.padding(vertical = 16.dp),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
            items(runs, key = { "run:${it.fileName}" }) { run -> RunCard(screen, run) }
        }
    }
    if (history.confirmingDelete) DeleteDialog(history)
    if (screen.servicesOpen) ServicesSheet(screen)
    val detail = history.detail
    val detailRun = runs.firstOrNull { it.fileName == detail?.fileName }
    if (detail != null && detailRun != null) RunDetailSheet(screen, detailRun, detail.laps)
}

@Composable
private fun RunsHeader(screen: StravaScreen, hasRuns: Boolean) {
    val history = screen.history
    val selection = history.selection
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (selection == null) {
            Text(
                stringResource(R.string.strava_runs_title),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge
            )
            IconButton(onClick = screen::refresh, modifier = Modifier.testTag("runs_refresh")) {
                Icon(
                    painterResource(R.drawable.ic_refresh),
                    contentDescription = stringResource(R.string.runs_refresh)
                )
            }
            OutlinedButton(
                onClick = { history.startSelection() },
                enabled = hasRuns,
                modifier = Modifier.testTag("runs_select")
            ) { Text(stringResource(R.string.runs_select)) }
        } else {
            OutlinedButton(
                onClick = history::cancelSelection,
                modifier = Modifier.testTag("runs_select_cancel")
            ) { Text(stringResource(android.R.string.cancel)) }
            Button(
                onClick = history::askDelete,
                enabled = selection.isNotEmpty() && !history.deleting,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.weight(1f).testTag("runs_delete")
            ) { Text(stringResource(R.string.runs_delete_count, selection.size)) }
        }
    }
}

@Composable
private fun MessageBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            Modifier.padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                message,
                Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("runs_message"),
                style = MaterialTheme.typography.bodyMedium
            )
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RunCard(screen: StravaScreen, run: StravaRunStatus) {
    val history = screen.history
    val selected = history.selection?.contains(run.fileName)
    val title = runTitle(run)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("run_card_${run.fileName}")
            .clip(CardShape)
            .combinedClickable(
                role = if (selected == null) Role.Button else Role.Checkbox,
                onClickLabel = if (selected == null) {
                    stringResource(R.string.runs_detail)
                } else {
                    stringResource(R.string.runs_select_run, title)
                },
                onClick = {
                    if (selected == null) {
                        history.openDetail(run.fileName)
                    } else {
                        history.toggleSelected(run.fileName)
                    }
                },
                onLongClick = { if (selected == null) history.startSelection(run.fileName) }
            )
            .semantics { if (selected != null) toggleableState = ToggleableState(selected) },
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selected != null) Checkbox(checked = selected, onCheckedChange = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    run.summary.workoutName?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                RunMetrics(run.summary)
                RunBadges(run, exported = run.fileName in screen.state?.healthExported.orEmpty())
                if (selected == null) CardSyncActions(screen, run)
            }
        }
    }
}

@Composable
private fun RunMetrics(summary: FitRunSummary) {
    val metrics = listOfNotNull(
        summary.distance?.let { R.string.runs_distance to formatRunDistance(it) },
        summary.duration?.let { R.string.runs_duration to formatRunDuration(it) },
        summary.averagePace?.let(::formatRunPace)?.let { R.string.runs_pace to it },
        summary.averageHeartRate?.let { R.string.runs_hr to formatRunHeartRate(it) }
    )
    if (metrics.isEmpty()) {
        Text(
            stringResource(R.string.runs_no_totals),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        metrics.forEach { (label, value) ->
            Column {
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    value,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

/** Only actions that can work now, so a synced run (or an unused service) adds no buttons. */
@Composable
private fun CardSyncActions(screen: StravaScreen, run: StravaRunStatus) {
    val state = screen.state ?: return
    val strava = run.activityUrl != null || state.connected
    val health = screen.health.available && run.fileName !in state.healthExported
    if (!strava && !health) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (strava) StravaRunButton(screen, run, "card")
        if (health) HealthRunButton(screen, run, "card")
    }
}

@Composable
private fun DeleteDialog(history: RunHistoryActions) {
    AlertDialog(
        onDismissRequest = history::dismissDelete,
        title = {
            Text(stringResource(R.string.runs_delete_count, history.selection.orEmpty().size))
        },
        text = { Text(stringResource(R.string.runs_delete_confirmation)) },
        confirmButton = {
            TextButton(
                onClick = history::deleteSelected,
                modifier = Modifier.testTag("runs_delete_confirm")
            ) { Text(stringResource(R.string.runs_delete)) }
        },
        dismissButton = {
            TextButton(
                onClick = history::dismissDelete,
                modifier = Modifier.testTag("runs_delete_cancel")
            ) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
