package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme
import kotlinx.coroutines.delay

/** How long a check may take before the screen says it is checking (#212); usually it ends well before. */
internal const val CHECKING_NOTICE_DELAY_MS = 500L

private const val PERCENT = 100
private const val SECONDS_PER_MINUTE = 60

/**
 * A fixed round-watch choice; Back cannot silently discard or replace the interrupted run. While only checking
 * the screen stays neutral: it says "Interrupted run" only once a pending (unstopped) journal was found (#212).
 */
@Composable
internal fun RecoveryScreen(state: RunRecoveryState, resume: () -> Unit, save: () -> Unit) {
    BackHandler { }
    var noticeDue by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(CHECKING_NOTICE_DELAY_MS)
        noticeDue = true
    }
    RunProTheme {
        RunProScaffold {
            val progress = state.progress
            if (state.restoring && progress != null) RestoreRing(progress)
            // Below the progress ring's arc when it is drawn (#250).
            val top = if (progress != null) 24.dp else 12.dp
            Column(
                Modifier.fillMaxSize().padding(top = top).testTag("run-recovery"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (state.interrupted) {
                    Text(
                        stringResource(R.string.recovery_title),
                        style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.Center
                    )
                }
                if (state.pending) {
                    Notice(stringResource(R.string.recovery_retained))
                    RadialButtons(
                        actions = listOf(
                            recoveryAction(R.string.recovery_resume, "recovery-resume", resume),
                            recoveryAction(R.string.recovery_save, "recovery-save", save)
                        ),
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                } else if (state.restoring && state.problem == null) {
                    Restoring(state)
                } else if (!state.checking || noticeDue) {
                    val message = when {
                        state.problem != null -> R.string.recovery_failed
                        else -> R.string.recovery_checking
                    }
                    Text(
                        stringResource(message),
                        Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

/** Around the round screen's edge: the real share of the journal restored so far (#250). */
@Composable
private fun RestoreRing(progress: Float) {
    CircularProgressIndicator(
        progress = { progress },
        modifier = Modifier
            .fillMaxSize()
            .padding(2.dp)
            .testTag("recovery-progress")
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) }
    )
}

/** Why the screen waits, how far the restore is and roughly how long it still takes (#250). */
@Composable
private fun Restoring(state: RunRecoveryState) {
    Column(
        Modifier.padding(horizontal = 28.dp).padding(top = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            stringResource(R.string.recovery_restoring),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall
        )
        val percent = ((state.progress ?: 0f) * PERCENT).toInt()
        val remaining = state.remainingSeconds
        if (state.progress != null && remaining != null) {
            val minutes = ((remaining + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE).toInt()
            Text(
                if (remaining < SECONDS_PER_MINUTE) {
                    stringResource(R.string.recovery_time_left_short, percent)
                } else {
                    stringResource(R.string.recovery_time_left, percent, minutes)
                },
                Modifier.padding(top = 8.dp).testTag("recovery-estimate"),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun recoveryAction(label: Int, tag: String, click: () -> Unit) = RadialAction(
    label = stringResource(label),
    iconRes = null,
    containerColor = MaterialTheme.colorScheme.primary,
    contentColor = MaterialTheme.colorScheme.onPrimary,
    tag = tag,
    onClick = click
)
