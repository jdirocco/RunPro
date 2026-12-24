package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
private const val CANCEL_BUTTON_HEIGHT_DP = 36

/**
 * A fixed round-watch choice; Back cannot silently discard or replace the interrupted run. While only checking
 * the screen stays neutral: it says "Interrupted run" only once a pending (unstopped) journal was found (#212).
 */
@Composable
@Suppress("LongParameterList", "LongMethod")
internal fun RecoveryScreen(
    state: RunRecoveryState,
    resume: () -> Unit,
    save: () -> Unit,
    discard: () -> Unit = {},
    cancel: () -> Unit = {},
    retry: () -> Unit = {},
    dismissProblem: () -> Unit = {}
) {
    var confirmingDiscard by remember { mutableStateOf(false) }
    LaunchedEffect(state.pending, state.problem) {
        if (!state.pending && state.problem == null) confirmingDiscard = false
    }
    BackHandler(enabled = !confirmingDiscard) {
        if (state.restoring && !state.cancelling && state.problem == null) cancel()
    }
    var noticeDue by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(CHECKING_NOTICE_DELAY_MS)
        noticeDue = true
    }
    RunProTheme {
        RunProScaffold {
            if (confirmingDiscard) {
                BackHandler { confirmingDiscard = false }
                ConfirmDiscardScreen(
                    keep = { confirmingDiscard = false },
                    discard = {
                        confirmingDiscard = false
                        discard()
                    }
                )
            } else {
                RecoveryBody(
                    state = state,
                    noticeDue = noticeDue,
                    resume = resume,
                    save = save,
                    onDiscard = { confirmingDiscard = true },
                    cancel = cancel,
                    retry = retry,
                    dismissProblem = dismissProblem
                )
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun RecoveryBody(
    state: RunRecoveryState,
    noticeDue: Boolean,
    resume: () -> Unit,
    save: () -> Unit,
    onDiscard: () -> Unit,
    cancel: () -> Unit,
    retry: () -> Unit,
    dismissProblem: () -> Unit
) {
    val progress = state.progress
    if (state.restoring && progress != null) RestoreRing(progress)
    // Below the progress ring's arc when it is drawn (#250).
    val top = if (progress != null) 20.dp else 12.dp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screenSide = if (maxWidth < maxHeight) maxWidth else maxHeight
        Column(
            Modifier.fillMaxSize().padding(top = top, bottom = 12.dp).testTag("run-recovery"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (state.interrupted) {
                Text(
                    stringResource(R.string.recovery_title),
                    modifier = Modifier.widthIn(max = roundChordWidth(screenSide, top)),
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center,
                    maxLines = 2
                )
            }
            when {
                state.pending -> PendingChoice(
                    canResume = state.canResume,
                    resume = resume,
                    save = save,
                    discard = onDiscard,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )

                state.restoring && state.problem == null -> Restoring(state, cancel)

                state.discarding -> Text(
                    stringResource(R.string.recovery_discarding),
                    Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall
                )

                state.problem != null -> ProblemChoice(
                    hasCandidate = state.hasCandidate,
                    retry = retry,
                    discard = onDiscard,
                    dismiss = dismissProblem,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )

                !state.checking || noticeDue -> Text(
                    stringResource(R.string.recovery_checking),
                    Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun PendingChoice(
    canResume: Boolean,
    resume: () -> Unit,
    save: () -> Unit,
    discard: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Notice(stringResource(R.string.recovery_retained))
        val actions = if (canResume) {
            listOf(
                recoveryAction(
                    R.string.recovery_resume,
                    "recovery-resume",
                    colors.primary,
                    colors.onPrimary,
                    resume
                ),
                recoveryAction(
                    R.string.recovery_save,
                    "recovery-save",
                    colors.secondaryContainer,
                    colors.onSecondaryContainer,
                    save
                ),
                recoveryAction(
                    R.string.stop_discard,
                    "recovery-discard",
                    colors.error,
                    colors.onError,
                    discard
                )
            )
        } else {
            listOf(
                recoveryAction(
                    R.string.recovery_save,
                    "recovery-save",
                    colors.primary,
                    colors.onPrimary,
                    save
                ),
                recoveryAction(
                    R.string.stop_discard,
                    "recovery-discard",
                    colors.error,
                    colors.onError,
                    discard
                )
            )
        }
        RadialButtons(
            actions = actions,
            modifier = modifier,
            compactLabels = canResume
        )
    }
}

@Composable
private fun ProblemChoice(
    hasCandidate: Boolean,
    retry: () -> Unit,
    discard: () -> Unit,
    dismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            stringResource(R.string.recovery_failed),
            Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall
        )
        val secondary = if (hasCandidate) {
            recoveryAction(
                R.string.stop_discard,
                "recovery-discard",
                colors.error,
                colors.onError,
                discard
            )
        } else {
            recoveryAction(
                R.string.recovery_continue,
                "recovery-dismiss",
                colors.secondaryContainer,
                colors.onSecondaryContainer,
                dismiss
            )
        }
        RadialButtons(
            actions = listOf(
                recoveryAction(
                    R.string.recovery_retry,
                    "recovery-retry",
                    colors.primary,
                    colors.onPrimary,
                    retry
                ),
                secondary
            ),
            modifier = modifier,
            compactLabels = true
        )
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

/** Why the screen waits, how far the restore is, roughly how long it still takes, and Cancel (#250). */
@Composable
private fun Restoring(state: RunRecoveryState, cancel: () -> Unit) {
    Column(
        Modifier.padding(horizontal = 24.dp).padding(top = 4.dp),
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
                Modifier.padding(top = 4.dp).testTag("recovery-estimate"),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        CompactButton(
            label = stringResource(R.string.recovery_cancel),
            modifier = Modifier.padding(top = 6.dp).testTag("recovery-cancel"),
            height = CANCEL_BUTTON_HEIGHT_DP.dp,
            enabled = !state.cancelling,
            onClick = cancel
        )
    }
}

@Composable
private fun recoveryAction(
    label: Int,
    tag: String,
    containerColor: Color,
    contentColor: Color,
    click: () -> Unit
) = RadialAction(
    label = stringResource(label),
    iconRes = null,
    containerColor = containerColor,
    contentColor = contentColor,
    tag = tag,
    onClick = click
)
