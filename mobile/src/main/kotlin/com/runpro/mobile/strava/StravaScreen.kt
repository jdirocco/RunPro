package com.runpro.mobile.strava

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import com.runpro.core.sync.export.DeferralKind
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.strava.StravaAccount
import com.runpro.core.sync.strava.StravaExportDestination
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.core.sync.strava.StravaUploader
import com.runpro.mobile.FitReceiverService
import com.runpro.mobile.R
import com.runpro.mobile.export.ExportRegistry
import com.runpro.mobile.export.PhoneHistoryWorker
import com.runpro.mobile.healthconnect.HealthConnectExportRunner
import com.runpro.mobile.runs.HealthConnectScreen
import com.runpro.mobile.runs.PhoneRunFiles
import com.runpro.mobile.runs.RunHistoryActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State and Strava actions behind the Compose Runs tab (#295), rendered by `RunsTabScreen`. All disk and
 * network work runs on isolated export workers; history has its own worker. State changes happen on Main.
 */
@Suppress("TooManyFunctions") // one cohesive screen state holder
internal class StravaScreen(private val host: ComponentActivity, val onWorkouts: () -> Unit) {
    /** What the worker last read from the ledgers and `files/runs`. */
    data class State(
        val configured: Boolean,
        val connected: Boolean,
        val athleteName: String?,
        val autoUpload: Boolean,
        val runs: List<StravaRunStatus>,
        val healthExported: Set<String>
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val files = PhoneRunFiles(host)

    /** Null until the first read finishes. */
    var state by mutableStateOf<State?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var servicesOpen by mutableStateOf(false)
        private set
    var uploadingPending by mutableStateOf(false)
        private set

    /** File names of the single-run uploads queued or running. */
    var uploading by mutableStateOf<Set<String>>(emptySet())
        private set

    val history = RunHistoryActions(host, scope, ::showMessage, ::refresh)
    val health = HealthConnectScreen(host, scope, ::showMessage) { exported ->
        // Show the badge at once; the independent history worker will confirm it from disk.
        state = state?.let { it.copy(healthExported = it.healthExported + exported) }
        refresh()
    }

    val destinations = ExportRegistry.screens(this, host, scope)

    init {
        refresh()
    }

    fun onResume() {
        refresh()
        health.refresh()
    }

    fun close() {
        scope.cancel()
    }

    fun openServices() {
        message = null
        servicesOpen = true
    }

    fun closeServices() {
        servicesOpen = false
    }

    fun dismissMessage() {
        message = null
    }

    fun completeOAuth(callback: Intent) {
        val uri = callback.data?.toString().orEmpty()
        showMessage(host.getString(R.string.strava_status_connecting))
        runInBackground({ uploader().account.completeOAuth(uri) }) { outcome ->
            showMessage(formatOAuth(outcome))
            refresh()
        }
    }

    fun connect() {
        runInBackground({ uploader().account.beginOAuth() }) { url ->
            if (url == null) {
                showMessage(host.getString(R.string.strava_status_not_configured))
            } else {
                openUrl(url)
            }
        }
    }

    fun disconnect() = runInBackground({ uploader().account.disconnect() }) { refresh() }

    fun setAutoUpload(enabled: Boolean) {
        state = state?.copy(autoUpload = enabled)
        runInBackground(
            { uploader().account.setAutoUpload(enabled) },
            always = ::refresh
        ) {}
    }

    fun uploadPending() {
        if (uploadingPending) return
        uploadingPending = true
        showMessage(host.getString(R.string.strava_status_uploading))
        runInBackground({ StravaExportDestination(uploader()).uploadPending() }, always = {
            uploadingPending = false
            refresh()
        }) { outcome -> showMessage(formatBatch(outcome)) }
    }

    /** Uploads, retries, or checks one run; the ledger makes a repeated request harmless. */
    fun uploadRun(fileName: String) {
        if (fileName in uploading) return
        uploading = uploading + fileName
        showMessage(host.getString(R.string.strava_status_uploading))
        runInBackground({
            StravaExportDestination(uploader()).uploadFile(files.file(fileName).toPath())
        }, always = {
            uploading = uploading - fileName
            refresh()
        }) { outcome -> showMessage(formatFile(outcome)) }
    }

    fun openUrl(url: String) {
        try {
            host.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (@Suppress("SwallowedException") e: ActivityNotFoundException) {
            showMessage(host.getString(R.string.strava_status_no_browser))
        }
    }

    fun refresh() {
        runInBackground({
            val uploader = uploader()
            val tokens = uploader.account.currentTokens()
            val runs = uploader.listRuns()
            val exporter = HealthConnectExportRunner.exporter(host)
            State(
                configured = uploader.account.isConfigured,
                connected = uploader.account.isConfigured && tokens != null,
                athleteName = tokens?.athleteName?.takeIf { it.isNotBlank() },
                autoUpload = uploader.account.preferences().autoUpload,
                runs = runs,
                healthExported = runs.map { it.fileName }.filterTo(mutableSetOf()) {
                    exporter.isExported(FitReceiverService.runs(host).resolve(it).toPath())
                }
            )
        }, dispatcher = PhoneHistoryWorker.dispatcher) { loaded ->
            state = loaded
            history.retain(loaded.runs.map { it.fileName }.toSet())
            destinations.forEach { it.refresh(loaded.runs) }
        }
    }

    private fun uploader(): StravaUploader = StravaUploadRunner.uploader(host)

    private fun showMessage(value: String?) {
        message = value
    }

    private fun formatOAuth(outcome: StravaAccount.OAuthCompletionOutcome): String =
        when (outcome) {
            is StravaAccount.OAuthCompletionOutcome.Connected ->
                host.getString(R.string.strava_result_connected)

            StravaAccount.OAuthCompletionOutcome.NotConfigured ->
                host.getString(R.string.strava_status_not_configured)

            is StravaAccount.OAuthCompletionOutcome.Denied ->
                host.getString(R.string.strava_result_denied)

            is StravaAccount.OAuthCompletionOutcome.Failed ->
                host.getString(R.string.strava_result_connect_failed, outcome.reason)
        }

    private fun formatFile(outcome: ExportResult): String = when (outcome) {
        is ExportResult.Complete -> host.getString(
            if (outcome.alreadyUploaded) {
                R.string.strava_run_uploaded
            } else {
                R.string.runs_strava_upload_done
            }
        )

        is ExportResult.Processing -> host.getString(R.string.strava_run_processing)

        is ExportResult.Failed -> host.getString(R.string.strava_run_failed, outcome.reason)

        is ExportResult.Deferred -> formatDeferral(outcome, "").trim()

        ExportResult.Skipped -> host.getString(R.string.strava_result_not_connected)
    }

    private fun formatBatch(outcomes: List<ExportResult>): String {
        val uploaded = outcomes.filterIsInstance<ExportResult.Complete>()
        val count = uploaded.count { !it.alreadyUploaded }
        val summary = host.resources.getQuantityString(
            R.plurals.strava_result_batch,
            count,
            count,
            uploaded.count { it.alreadyUploaded },
            outcomes.count { it is ExportResult.Processing },
            outcomes.count { it is ExportResult.Failed }
        )
        return outcomes.filterIsInstance<ExportResult.Deferred>().firstOrNull()
            ?.let { formatDeferral(it, summary) } ?: summary
    }

    private fun formatDeferral(result: ExportResult.Deferred, summary: String): String =
        when (result.kind) {
            DeferralKind.NOT_CONFIGURED -> host.getString(R.string.strava_status_not_configured)

            DeferralKind.NOT_CONNECTED -> host.getString(R.string.strava_result_not_connected)

            DeferralKind.AUTH_REQUIRED -> host.getString(
                R.string.strava_result_auth_required,
                summary
            )

            DeferralKind.RATE_LIMITED -> host.getString(
                R.string.strava_result_rate_limited,
                summary
            )

            DeferralKind.UNAVAILABLE -> result.reason
        }

    private fun <T> runInBackground(
        work: suspend () -> T,
        always: () -> Unit = {},
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = StravaUploadRunner.dispatcher,
        onDone: (T) -> Unit
    ) {
        scope.launch {
            try {
                onDone(withContext(dispatcher) { work() })
                always()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                showMessage(
                    host.getString(R.string.strava_result_error, error.javaClass.simpleName)
                )
                always()
            }
        }
    }
}
