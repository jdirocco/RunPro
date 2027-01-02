package com.runpro.mobile.runalyze

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.runpro.core.sync.runalyze.RunalyzeCredentials
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.mobile.R
import com.runpro.mobile.export.ExportRegistration
import com.runpro.mobile.runs.DestinationUi
import com.runpro.mobile.runs.RegisteredDestinationScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Reuses [RegisteredDestinationScreen] for all Runalyze badges, upload/retry/batch/link controls,
 * and adds an inline masked Personal API token configuration form inside the Services & Sync sheet,
 * confined to the Runalyze serial worker (R6).
 */
internal class RunalyzeDestinationUi(
    private val registration: ExportRegistration,
    private val host: ComponentActivity,
    private val scope: CoroutineScope,
    openUrl: (String) -> Unit
) : DestinationUi {
    private var editing by mutableStateOf(false)
    private var tokenInput by mutableStateOf("")
    private var saving by mutableStateOf(false)
    private var formError by mutableStateOf<String?>(null)

    private val delegate = RegisteredDestinationScreen(
        registration = registration,
        host = host,
        scope = scope,
        openUrl = openUrl,
        onConfigure = ::openForm
    )

    @Composable override fun ServiceBadge() = delegate.ServiceBadge()

    @Composable override fun RunBadge(run: StravaRunStatus) = delegate.RunBadge(run)

    @Composable override fun RunAction(run: StravaRunStatus, place: String) = delegate.RunAction(
        run,
        place
    )

    @Composable override fun RunHint(run: StravaRunStatus) = delegate.RunHint(run)

    override fun refresh(runs: List<StravaRunStatus>) = delegate.refresh(runs)

    @Composable override fun Settings() {
        delegate.Settings()
        if (editing) {
            RunalyzeTokenForm(
                connected = delegate.isReady,
                token = tokenInput,
                saving = saving,
                error = formError,
                onTokenChange = {
                    tokenInput = it
                    formError = null
                },
                onSave = ::saveToken,
                onDisconnect = ::clearToken,
                onCancel = ::closeForm
            )
        }
    }

    private fun openForm() {
        tokenInput = ""
        formError = null
        editing = true
    }

    private fun closeForm() {
        if (saving) return
        tokenInput = ""
        formError = null
        editing = false
    }

    private fun saveToken() {
        val trimmed = tokenInput.trim()
        if (trimmed.isEmpty() || saving) return
        saving = true
        formError = null
        scope.launch {
            try {
                registration.onWorker {
                    RunalyzeExportRunner.tokenStore(host.applicationContext)
                        .save(RunalyzeCredentials(trimmed))
                }
                tokenInput = ""
                editing = false
                delegate.refreshCurrent()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                formError = host.getString(R.string.runs_action_failed, error.javaClass.simpleName)
            } finally {
                saving = false
            }
        }
    }

    private fun clearToken() {
        if (saving) return
        saving = true
        formError = null
        scope.launch {
            try {
                registration.onWorker {
                    RunalyzeExportRunner.tokenStore(host.applicationContext).clear()
                }
                tokenInput = ""
                editing = false
                delegate.refreshCurrent()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                formError = host.getString(R.string.runs_action_failed, error.javaClass.simpleName)
            } finally {
                saving = false
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun RunalyzeTokenForm(
    connected: Boolean,
    token: String,
    saving: Boolean,
    error: String?,
    onTokenChange: (String) -> Unit,
    onSave: () -> Unit,
    onDisconnect: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("runalyze_config_form"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                stringResource(R.string.runalyze_configure_title),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                stringResource(R.string.runalyze_configure_body),
                style = MaterialTheme.typography.bodySmall
            )
            if (connected) {
                Text(
                    stringResource(R.string.runalyze_configure_connected_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedTextField(
                value = token,
                onValueChange = onTokenChange,
                label = { Text(stringResource(R.string.runalyze_token_label)) },
                singleLine = true,
                enabled = !saving,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false
                ),
                modifier = Modifier.fillMaxWidth().testTag("runalyze_token_input")
            )
            error?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("runalyze_token_error")
                )
            }
            RunalyzeTokenFormActions(
                connected = connected,
                canSave = token.isNotBlank() && !saving,
                saving = saving,
                onSave = onSave,
                onDisconnect = onDisconnect,
                onCancel = onCancel
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun RunalyzeTokenFormActions(
    connected: Boolean,
    canSave: Boolean,
    saving: Boolean,
    onSave: () -> Unit,
    onDisconnect: () -> Unit,
    onCancel: () -> Unit
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onSave,
            enabled = canSave,
            modifier = Modifier.testTag("runalyze_token_save")
        ) { Text(stringResource(R.string.runalyze_token_save)) }
        if (connected) {
            OutlinedButton(
                onClick = onDisconnect,
                enabled = !saving,
                modifier = Modifier.testTag("runalyze_disconnect")
            ) { Text(stringResource(R.string.runalyze_disconnect)) }
        }
        TextButton(
            onClick = onCancel,
            enabled = !saving,
            modifier = Modifier.testTag("runalyze_token_cancel")
        ) { Text(stringResource(android.R.string.cancel)) }
    }
}
