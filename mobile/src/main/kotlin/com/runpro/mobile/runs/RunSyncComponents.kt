package com.runpro.mobile.runs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.core.sync.strava.StravaUploadStatus
import com.runpro.mobile.R
import com.runpro.mobile.strava.StravaScreen
import com.runpro.mobile.strava.formatRunDate

private val BadgeShape = RoundedCornerShape(8.dp)

internal enum class BadgeTone { DONE, ACTIVE, FAILED, NEUTRAL }

@Composable
internal fun StatusBadge(label: String, tone: BadgeTone, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (tone) {
        BadgeTone.DONE -> scheme.primaryContainer to scheme.onPrimaryContainer
        BadgeTone.ACTIVE -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        BadgeTone.FAILED -> scheme.errorContainer to scheme.onErrorContainer
        BadgeTone.NEUTRAL -> scheme.surfaceContainerHighest to scheme.onSurface
    }
    Surface(modifier, shape = BadgeShape, color = container, contentColor = content) {
        Text(
            label,
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
internal fun StravaRunBadge(run: StravaRunStatus) {
    val (label, tone) = when (run.status) {
        StravaUploadStatus.PENDING -> R.string.strava_run_pending to BadgeTone.NEUTRAL
        StravaUploadStatus.PROCESSING -> R.string.strava_run_processing to BadgeTone.ACTIVE
        StravaUploadStatus.UPLOADED -> R.string.strava_run_uploaded to BadgeTone.DONE
        StravaUploadStatus.FAILED -> R.string.runs_strava_failed to BadgeTone.FAILED
    }
    StatusBadge(stringResource(label), tone)
}

@Composable
internal fun HealthRunBadge(exported: Boolean) {
    StatusBadge(
        stringResource(
            if (exported) R.string.runs_health_exported else R.string.runs_health_pending
        ),
        if (exported) BadgeTone.DONE else BadgeTone.NEUTRAL
    )
}

@Composable
internal fun RunBadges(screen: StravaScreen, run: StravaRunStatus) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        screen.destinations.forEach { it.RunBadge(run) }
    }
}

@Composable
internal fun runTitle(run: StravaRunStatus): String =
    run.startedAtEpochMillis?.let { formatRunDate(it) }
        ?: stringResource(R.string.strava_run_unknown_date)

/** Upload, retry, check or open one run on Strava, depending on its ledger status. */
@Composable
internal fun StravaRunButton(screen: StravaScreen, run: StravaRunStatus, place: String) {
    val url = run.activityUrl
    val uploading = run.fileName in screen.uploading
    val label = when {
        url != null -> R.string.strava_open_activity
        uploading -> R.string.runs_strava_uploading
        run.status == StravaUploadStatus.FAILED -> R.string.runs_strava_retry
        run.status == StravaUploadStatus.PROCESSING -> R.string.runs_strava_check
        else -> R.string.runs_strava_upload
    }
    RunButton(
        label = stringResource(label),
        run = run,
        tag = "${place}_strava_${run.fileName}",
        enabled = url != null || (screen.state?.connected == true && !uploading)
    ) {
        if (url != null) screen.openUrl(url) else screen.uploadRun(run.fileName)
    }
}

@Composable
internal fun HealthRunButton(screen: StravaScreen, run: StravaRunStatus, place: String) {
    val exporting = run.fileName in screen.health.exporting
    RunButton(
        label = stringResource(
            if (exporting) R.string.runs_health_exporting else R.string.runs_health_export
        ),
        run = run,
        tag = "${place}_health_${run.fileName}",
        enabled = screen.health.available && !exporting
    ) { screen.health.exportRun(run.fileName) }
}

/** The accessibility label adds the run, because every card repeats the same visible label. */
@Composable
private fun RunButton(
    label: String,
    run: StravaRunStatus,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val description = "$label, ${runTitle(run)}"
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = Modifier.testTag(tag).semantics { contentDescription = description }
    ) { Text(label) }
}
