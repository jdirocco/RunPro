package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme

/** A fixed round-watch choice; Back cannot silently discard or replace the interrupted run. */
@Composable
internal fun RecoveryScreen(state: RunRecoveryState, resume: () -> Unit, save: () -> Unit) {
    BackHandler { }
    RunProTheme {
        RunProScaffold {
            Column(
                Modifier.fillMaxSize().padding(top = 12.dp).testTag("run-recovery"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    stringResource(R.string.recovery_title),
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center
                )
                if (state.pending) {
                    Notice(stringResource(R.string.recovery_retained))
                    RadialButtons(
                        actions = listOf(
                            recoveryAction(R.string.recovery_resume, "recovery-resume", resume),
                            recoveryAction(R.string.recovery_save, "recovery-save", save)
                        ),
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                } else {
                    Text(
                        stringResource(
                            when {
                                state.problem != null -> R.string.recovery_failed
                                state.restoring -> R.string.recovery_restoring
                                else -> R.string.recovery_checking
                            }
                        ),
                        Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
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
