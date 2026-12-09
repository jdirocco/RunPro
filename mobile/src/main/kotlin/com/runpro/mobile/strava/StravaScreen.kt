package com.runpro.mobile.strava

import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.net.toUri
import com.runpro.core.sync.strava.StravaAccount
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.core.sync.strava.StravaTokens
import com.runpro.core.sync.strava.StravaUploadStatus
import com.runpro.core.sync.strava.StravaUploader
import com.runpro.mobile.FitReceiverService
import com.runpro.mobile.R
import com.runpro.mobile.healthconnect.HealthConnectExportRunner
import com.runpro.mobile.runs.HealthConnectScreen
import com.runpro.mobile.runs.RunHistoryActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Existing Strava flow hosted in the phone shell; I/O stays on its bounded worker. */
@Suppress("TooManyFunctions")
internal class StravaScreen(
    private val host: ComponentActivity,
    private val onWorkouts: () -> Unit
) {
    private val context = ContextThemeWrapper(host, host.theme)
    val view: View = LayoutInflater.from(
        context
    ).inflate(R.layout.activity_strava, FrameLayout(context), false)

    private fun getString(id: Int, vararg args: Any?): String = context.getString(id, *args)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val statusText: TextView
    private val messageText: TextView
    private val connectButton: Button
    private val disconnectButton: Button
    private val autoUploadSwitch: Switch
    private val uploadButton: Button
    private val runsList: LinearLayout

    private val autoUploadListener = CompoundButton.OnCheckedChangeListener { _, checked ->
        runInBackground({ uploader().account.setAutoUpload(checked) }) { refresh() }
    }

    private val history: RunHistoryActions
    private val health: HealthConnectScreen

    private data class ScreenState(
        val configured: Boolean,
        val tokens: StravaTokens?,
        val autoUpload: Boolean,
        val runs: List<StravaRunStatus>,
        val healthExported: Set<String>
    )

    init {
        statusText = view.findViewById(R.id.strava_status)
        messageText = view.findViewById(R.id.strava_message)
        connectButton = view.findViewById(R.id.strava_connect_button)
        disconnectButton = view.findViewById(R.id.strava_disconnect_button)
        autoUploadSwitch = view.findViewById(R.id.strava_auto_upload_switch)
        uploadButton = view.findViewById(R.id.strava_upload_button)
        runsList = view.findViewById(R.id.strava_runs)

        connectButton.setOnClickListener { connect() }
        disconnectButton.setOnClickListener {
            runInBackground({ uploader().account.disconnect() }) { refresh() }
        }
        uploadButton.setOnClickListener { uploadPending() }
        view.findViewById<Button>(R.id.strava_workouts_button).setOnClickListener { onWorkouts() }
        history = RunHistoryActions(host, view, scope, ::showMessage, ::refresh)
        health = HealthConnectScreen(host, view, scope, ::refresh)
        refresh()
    }

    fun onResume() {
        refresh()
        health.refresh()
    }

    fun close() {
        history.close()
        scope.cancel()
    }

    fun completeOAuth(callback: Intent) {
        val uri = callback.data?.toString().orEmpty()
        showMessage(getString(R.string.strava_status_connecting))
        runInBackground({ uploader().account.completeOAuth(uri) }) { outcome ->
            showMessage(formatOAuth(outcome))
            refresh()
        }
    }

    private fun uploader(): StravaUploader = StravaUploadRunner.uploader(host)

    private fun connect() {
        runInBackground({ uploader().account.beginOAuth() }) { url ->
            if (url == null) {
                showMessage(getString(R.string.strava_status_not_configured))
            } else {
                try {
                    host.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                } catch (@Suppress("SwallowedException") e: ActivityNotFoundException) {
                    showMessage(getString(R.string.strava_status_no_browser))
                }
            }
        }
    }

    private fun uploadPending() {
        uploadButton.isEnabled = false
        showMessage(getString(R.string.strava_status_uploading))
        runInBackground({ uploader().uploadPending() }) { outcome ->
            showMessage(formatBatch(outcome))
            refresh()
        }
    }

    private fun refresh() {
        runInBackground({
            val uploader = uploader()
            val runs = uploader.listRuns()
            val health = HealthConnectExportRunner.exporter(host)
            ScreenState(
                configured = uploader.account.isConfigured,
                tokens = uploader.account.currentTokens(),
                autoUpload = uploader.account.preferences().autoUpload,
                runs = runs,
                healthExported = runs.filter {
                    health.isExported(FitReceiverService.runs(host).resolve(it.fileName).toPath())
                }.map { it.fileName }.toSet()
            )
        }) { render(it) }
    }

    private fun render(state: ScreenState) {
        val connected = state.configured && state.tokens != null
        statusText.text = when {
            !state.configured -> getString(R.string.strava_status_not_configured)
            state.tokens == null -> getString(R.string.strava_status_disconnected)
            state.tokens.athleteName.isNullOrBlank() -> getString(R.string.strava_status_connected)
            else -> getString(R.string.strava_status_connected_as, state.tokens.athleteName)
        }
        connectButton.isEnabled = state.configured
        connectButton.setText(
            if (connected) R.string.strava_reconnect else R.string.strava_connect
        )
        disconnectButton.isEnabled = connected
        uploadButton.isEnabled = connected
        autoUploadSwitch.setOnCheckedChangeListener(null)
        autoUploadSwitch.isChecked = state.autoUpload
        autoUploadSwitch.isEnabled = connected
        autoUploadSwitch.setOnCheckedChangeListener(autoUploadListener)
        renderRuns(state.runs, state.healthExported)
    }

    private fun renderRuns(runs: List<StravaRunStatus>, exported: Set<String>) {
        history.render(runs)
        runsList.removeAllViews()
        if (runs.isEmpty()) {
            runsList.addView(TextView(context).apply { setText(R.string.strava_runs_empty) })
            return
        }
        for (run in runs) {
            runsList.addView(
                buildRunRow(run).also {
                    history.attach(it, run, run.fileName in exported)
                }
            )
        }
    }

    private fun buildRunRow(run: StravaRunStatus): View {
        val row = LayoutInflater.from(context).inflate(R.layout.item_strava_run, runsList, false)
        val title = formatRunTitle(run)
        val workoutName = run.summary.workoutName
        val metrics = formatRunMetrics(run.summary)

        row.findViewById<TextView>(R.id.run_title).text = title
        row.findViewById<TextView>(R.id.run_workout_name).apply {
            if (workoutName != null) {
                text = workoutName
                visibility = View.VISIBLE
            }
        }
        row.findViewById<TextView>(R.id.run_metrics).apply {
            if (metrics != null) {
                text = metrics
                visibility = View.VISIBLE
            }
        }
        row.findViewById<TextView>(R.id.run_status).text = formatRunStatus(run)
        row.findViewById<TextView>(R.id.run_file_name).text = run.fileName

        val url = run.activityUrl
        if (url != null) {
            val accessibilityLabel = listOfNotNull(title, workoutName).joinToString(" — ")
            row.findViewById<Button>(R.id.run_open_strava_button).apply {
                visibility = View.VISIBLE
                contentDescription = getString(
                    R.string.strava_open_activity_for,
                    accessibilityLabel
                )
                setOnClickListener { openUrl(url) }
            }
        }
        return row
    }

    private fun openUrl(url: String) {
        try {
            host.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (@Suppress("SwallowedException") e: ActivityNotFoundException) {
            showMessage(getString(R.string.strava_status_no_browser))
        }
    }

    private fun showMessage(message: String) {
        messageText.text = message
    }

    private fun formatRunTitle(run: StravaRunStatus): String =
        run.startedAtEpochMillis?.let { formatRunDate(it) }
            ?: getString(R.string.strava_run_unknown_date)

    private fun formatRunStatus(run: StravaRunStatus): String = when (run.status) {
        StravaUploadStatus.PENDING -> getString(R.string.strava_run_pending)

        StravaUploadStatus.PROCESSING -> getString(R.string.strava_run_processing)

        StravaUploadStatus.UPLOADED -> getString(R.string.strava_run_uploaded)

        StravaUploadStatus.FAILED ->
            getString(R.string.strava_run_failed, run.error.orEmpty())
    }

    private fun formatOAuth(outcome: StravaAccount.OAuthCompletionOutcome): String =
        when (outcome) {
            is StravaAccount.OAuthCompletionOutcome.Connected -> getString(
                R.string.strava_result_connected
            )

            StravaAccount.OAuthCompletionOutcome.NotConfigured ->
                getString(R.string.strava_status_not_configured)

            is StravaAccount.OAuthCompletionOutcome.Denied -> getString(
                R.string.strava_result_denied
            )

            is StravaAccount.OAuthCompletionOutcome.Failed ->
                getString(R.string.strava_result_connect_failed, outcome.reason)
        }

    private fun formatBatch(outcome: StravaUploader.BatchOutcome): String {
        val summary = context.resources.getQuantityString(
            R.plurals.strava_result_batch,
            outcome.uploaded.size,
            outcome.uploaded.size,
            outcome.alreadyUploaded.size,
            outcome.processing.size,
            outcome.failed.size
        )
        return when {
            outcome.notConfigured -> getString(R.string.strava_status_not_configured)

            outcome.notConnected -> getString(R.string.strava_result_not_connected)

            outcome.authRequiredReason != null ->
                getString(R.string.strava_result_auth_required, summary)

            outcome.rateLimitedReason != null ->
                getString(R.string.strava_result_rate_limited, summary)

            else -> summary
        }
    }

    private fun <T> runInBackground(work: () -> T, onDone: (T) -> Unit) {
        scope.launch {
            @Suppress("TooGenericExceptionCaught")
            val result = try {
                Result.success(withContext(StravaUploadRunner.dispatcher) { work() })
            } catch (e: Exception) {
                Result.failure(e)
            }
            result.fold(onDone) { error ->
                showMessage(getString(R.string.strava_result_error, error.javaClass.simpleName))
            }
        }
    }
}
