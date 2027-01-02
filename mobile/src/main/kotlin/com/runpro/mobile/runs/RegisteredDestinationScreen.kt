package com.runpro.mobile.runs

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.runpro.core.sync.export.ExportConfiguration
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.ExportRunState
import com.runpro.core.sync.export.UploadStatus
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.mobile.R
import com.runpro.mobile.export.ExportRegistration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Default UI for a registered destination: no changes needed in sheets, cards or receiver. */
internal class RegisteredDestinationScreen(
    private val registration: ExportRegistration,
    private val host: ComponentActivity,
    private val scope: CoroutineScope,
    private val openUrl: (String) -> Unit,
    private val onConfigure: (() -> Unit)? = registration.configure?.let { fn -> { fn(host) } }
) : DestinationUi {
    private val files = PhoneRunFiles(host)
    private var runs = emptyList<StravaRunStatus>()
    private var configuration by mutableStateOf<ExportConfiguration?>(null)
    private var states by mutableStateOf<Map<String, ExportRunState>>(emptyMap())
    private var uploading by mutableStateOf<Set<String>>(emptySet())
    private var batch by mutableStateOf(false)
    private var message by mutableStateOf<String?>(null)

    internal val isReady: Boolean
        get() = configuration?.ready == true

    internal fun refreshCurrent() = refresh(runs)

    override fun refresh(runs: List<StravaRunStatus>) {
        this.runs = runs
        execute({ destination ->
            destination.configuration() to runs.associate { run ->
                run.fileName to destination.runState(files.file(run.fileName).toPath())
            }
        }) { (config, loaded) ->
            configuration = config
            states = loaded
        }
    }

    @Composable override fun ServiceBadge() {
        StatusBadge(
            stringResource(
                if (configuration?.ready ==
                    true
                ) {
                    R.string.export_connected
                } else {
                    R.string.export_not_connected
                },
                registration.title
            ),
            if (configuration?.ready == true) BadgeTone.DONE else BadgeTone.NEUTRAL
        )
    }

    @Composable override fun Settings() {
        Text(registration.title, style = MaterialTheme.typography.titleMedium)
        ServiceBadge()
        message?.let { SheetMessage(it, "${registration.id}_message") }
        if (configuration?.supportsAutoUpload != false) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.export_auto_upload), Modifier.weight(1f))
                Switch(
                    checked = configuration?.autoUpload == true,
                    enabled = configuration?.ready == true,
                    onCheckedChange = { enabled ->
                        execute({ it.setAutoUpload(enabled) }) { refresh(runs) }
                    },
                    modifier = Modifier.testTag("${registration.id}_auto_upload")
                )
            }
        }
        Button(
            onClick = ::uploadPending,
            enabled = configuration?.ready == true && !batch,
            modifier = Modifier.testTag("${registration.id}_upload_pending")
        ) { Text(stringResource(R.string.export_upload_pending)) }
        onConfigure?.let { configure ->
            OutlinedButton(
                onClick = configure,
                modifier = Modifier.testTag("${registration.id}_configure")
            ) { Text(stringResource(R.string.export_configure)) }
        }
    }

    @Composable override fun RunBadge(run: StravaRunStatus) {
        val state = states[run.fileName] ?: ExportRunState()
        StatusBadge(
            stringResource(statusLabel(state.status), registration.title),
            when (state.status) {
                UploadStatus.UPLOADED -> BadgeTone.DONE
                UploadStatus.PROCESSING -> BadgeTone.ACTIVE
                UploadStatus.FAILED -> BadgeTone.FAILED
                UploadStatus.PENDING -> BadgeTone.NEUTRAL
            }
        )
    }

    @Composable override fun RunAction(run: StravaRunStatus, place: String) {
        val state = states[run.fileName] ?: ExportRunState()
        val url = state.activityUrl
        if (state.status == UploadStatus.UPLOADED && url == null) return
        if (place == "card" && configuration?.ready != true && url == null) return
        val busy = run.fileName in uploading || batch
        val label = stringResource(actionLabel(state, busy), registration.title)
        val description = "$label, ${runTitle(run)}"
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { if (url != null) openUrl(url) else uploadRun(run.fileName) },
                enabled = url != null || (configuration?.ready == true && !busy),
                modifier = Modifier.testTag("${place}_${registration.id}_${run.fileName}")
                    .semantics { contentDescription = description }
            ) { Text(label) }
        }
    }

    @Composable override fun RunHint(run: StravaRunStatus) {
        states[run.fileName]?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    private fun uploadRun(fileName: String) {
        if (fileName in uploading) return
        uploading = uploading + fileName
        execute({ it.uploadFile(files.file(fileName).toPath()) }, always = {
            uploading = uploading - fileName
            refresh(runs)
        }) { message = describe(listOf(it)) }
    }

    private fun uploadPending() {
        if (batch) return
        batch = true
        execute({ it.uploadPending() }, always = {
            batch = false
            refresh(runs)
        }) { message = describe(it) }
    }

    private fun describe(results: List<ExportResult>): String {
        val deferred = results.filterIsInstance<ExportResult.Deferred>().firstOrNull()
        return deferred?.reason ?: host.getString(
            R.string.export_result,
            results.count { it is ExportResult.Complete },
            results.count { it is ExportResult.Processing },
            results.count { it is ExportResult.Failed }
        )
    }

    private fun <T> execute(
        work: suspend (com.runpro.core.sync.export.ExportDestination) -> T,
        always: () -> Unit = {},
        done: (T) -> Unit
    ) {
        scope.launch {
            try {
                done(
                    registration.run(host.applicationContext, work)
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                message = host.getString(R.string.runs_action_failed, error.javaClass.simpleName)
            } finally {
                always()
            }
        }
    }
}

private fun statusLabel(status: UploadStatus): Int = when (status) {
    UploadStatus.PENDING -> R.string.export_pending
    UploadStatus.PROCESSING -> R.string.export_processing
    UploadStatus.UPLOADED -> R.string.export_uploaded
    UploadStatus.FAILED -> R.string.export_failed
}

private fun actionLabel(state: ExportRunState, busy: Boolean): Int = when {
    state.activityUrl != null -> R.string.export_open
    busy -> R.string.export_uploading
    state.status == UploadStatus.FAILED -> R.string.export_retry
    state.status == UploadStatus.PROCESSING -> R.string.export_check
    else -> R.string.export_upload
}
