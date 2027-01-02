package com.runpro.mobile.runs

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.runpro.core.fit.FitTotals
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Pace
import com.runpro.core.sync.RawDataKind
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.core.sync.strava.StravaUploadStatus
import com.runpro.mobile.R
import com.runpro.mobile.strava.StravaScreen
import com.runpro.mobile.strava.formatRunDistance
import com.runpro.mobile.strava.formatRunDuration
import com.runpro.mobile.strava.formatRunHeartRate
import com.runpro.mobile.strava.formatRunMetrics
import com.runpro.mobile.strava.formatRunPace
import kotlin.time.Duration.Companion.seconds

private const val METERS_PER_KILOMETER = 1000
private val LAP_COLUMN = 80.sp
private val LAP_NUMBER_COLUMN = 48.sp

/** Totals, laps, single-run sync and file actions of one run; [laps] is null while decoding. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RunDetailSheet(screen: StravaScreen, run: StravaRunStatus, laps: List<FitTotals>?) {
    ModalBottomSheet(
        onDismissRequest = screen.history::closeDetail,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
        )
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .testTag("run_detail")
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                run.summary.workoutName ?: stringResource(R.string.runs_detail),
                style = MaterialTheme.typography.headlineSmall
            )
            Text(runTitle(run), style = MaterialTheme.typography.bodyLarge)
            Text(
                formatRunMetrics(run.summary) ?: stringResource(R.string.runs_no_totals),
                style = MaterialTheme.typography.titleMedium
            )
            screen.message?.let { SheetMessage(it, "run_action_status") }
            SyncSection(screen, run)
            HorizontalDivider()
            FileSection(screen.history, run)
            HorizontalDivider()
            LapSection(laps)
            Text(
                run.fileName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SyncSection(screen: StravaScreen, run: StravaRunStatus) {
    RunBadges(screen, run)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        screen.destinations.forEach { it.RunAction(run, "detail") }
    }
    screen.destinations.forEach { it.RunHint(run) }
}

@Composable
internal fun BuiltinRunHint(screen: StravaScreen, run: StravaRunStatus, id: String) {
    val state = screen.state ?: return
    if (id == "strava") {
        if (run.status == StravaUploadStatus.FAILED) {
            Hint(stringResource(R.string.strava_run_failed, run.error.orEmpty()))
        }
        if (run.activityUrl == null &&
            !state.connected
        ) {
            Hint(stringResource(R.string.strava_result_not_connected))
        }
    } else if (run.fileName !in state.healthExported && !screen.health.available) {
        Hint(screen.health.status)
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun FileSection(history: RunHistoryActions, run: StravaRunStatus) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { history.download(run) },
            modifier = Modifier.testTag("run_download")
        ) { Text(stringResource(R.string.runs_download)) }
        Button(
            onClick = { history.share(run) },
            modifier = Modifier.testTag("run_share")
        ) { Text(stringResource(R.string.runs_share)) }
        OutlinedButton(
            onClick = { history.downloadRaw(run, RawDataKind.IMU) },
            enabled = !history.downloadingRaw,
            modifier = Modifier.testTag("run_download_imu")
        ) { Text(stringResource(R.string.runs_download_imu)) }
        OutlinedButton(
            onClick = { history.downloadRaw(run, RawDataKind.RUNPOD) },
            enabled = !history.downloadingRaw,
            modifier = Modifier.testTag("run_download_runpod")
        ) { Text(stringResource(R.string.runs_download_runpod)) }
    }
}

@Composable
private fun LapSection(laps: List<FitTotals>?) {
    if (laps == null) {
        Hint(stringResource(R.string.runs_loading))
        return
    }
    if (laps.isEmpty()) return
    Text(stringResource(R.string.runs_laps), style = MaterialTheme.typography.titleMedium)
    Column(
        Modifier.horizontalScroll(rememberScrollState()).testTag("run_laps"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LapRow(
            listOf(
                stringResource(R.string.runs_lap),
                stringResource(R.string.runs_distance),
                stringResource(R.string.runs_duration),
                stringResource(R.string.runs_pace),
                stringResource(R.string.runs_hr)
            ),
            FontWeight.SemiBold
        )
        laps.forEachIndexed { index, lap -> LapRow(lapCells(index, lap), FontWeight.Normal) }
    }
}

/** Columns grow with the font size and the table scrolls sideways; a screen reader hears whole rows. */
@Composable
private fun LapRow(cells: List<String>, weight: FontWeight) {
    val (number, column) = with(LocalDensity.current) {
        LAP_NUMBER_COLUMN.toDp() to LAP_COLUMN.toDp()
    }
    Row(Modifier.semantics(mergeDescendants = true) {}) {
        cells.forEachIndexed { index, cell ->
            Text(
                cell,
                Modifier.width(if (index == 0) number else column),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = weight
            )
        }
    }
}

private fun lapCells(index: Int, lap: FitTotals): List<String> {
    val duration = (lap.timerSeconds ?: lap.elapsedSeconds)?.takeIf { it.isFinite() && it >= 0 }
    val distance = lap.distanceMeters?.takeIf { it.isFinite() && it >= 0 }
    val pace = if (duration != null && distance != null && distance > 0) {
        formatRunPace(Pace(duration / distance * METERS_PER_KILOMETER))
    } else {
        null
    }
    return listOf(
        (index + 1).toString(),
        distance?.let { formatRunDistance(Distance(it)) },
        duration?.let { formatRunDuration(it.seconds) },
        pace,
        lap.averageHeartRateBpm?.takeIf { it in 1..HeartRate.MAX_BPM }
            ?.let { formatRunHeartRate(HeartRate(it)) }
    ).map { it ?: "—" }
}
