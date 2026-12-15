package com.runpro.mobile.runs

import android.app.AlertDialog
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.runpro.core.fit.FitDecoder
import com.runpro.core.fit.FitTotals
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Pace
import com.runpro.core.sync.RawDataClient
import com.runpro.core.sync.RawDataKind
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.mobile.R
import com.runpro.mobile.strava.StravaUploadRunner
import com.runpro.mobile.strava.formatRunDate
import com.runpro.mobile.strava.formatRunDistance
import com.runpro.mobile.strava.formatRunDuration
import com.runpro.mobile.strava.formatRunHeartRate
import com.runpro.mobile.strava.formatRunMetrics
import com.runpro.mobile.strava.formatRunPace
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Selection and detail UI. All file operations use the same serial worker as Strava uploads. */
internal class RunHistoryActions(
    private val host: ComponentActivity,
    view: View,
    private val scope: CoroutineScope,
    private val message: (String) -> Unit,
    private val refresh: () -> Unit
) {
    private val files = PhoneRunFiles(host)
    private var selecting = false
    private val selected = linkedSetOf<String>()
    private val select = view.findViewById<Button>(R.id.runs_select)
    private val delete = view.findViewById<Button>(R.id.runs_delete)
    private var detail: AlertDialog? = null

    init {
        select.setOnClickListener {
            selecting = !selecting
            selected.clear()
            refresh()
        }
        delete.setOnClickListener { confirmDelete() }
        view.findViewById<Button>(R.id.runs_refresh).setOnClickListener { refresh() }
    }

    fun render(runs: List<StravaRunStatus>) {
        selected.retainAll(runs.map { it.fileName }.toSet())
        select.setText(if (selecting) android.R.string.cancel else R.string.runs_select)
        delete.visibility = if (selecting) View.VISIBLE else View.GONE
        updateDelete()
    }

    fun attach(row: View, run: StravaRunStatus, exported: Boolean) {
        row.findViewById<TextView>(R.id.run_health_connect).setText(
            if (exported) R.string.runs_health_exported else R.string.runs_health_pending
        )
        row.findViewById<CheckBox>(R.id.run_selected).apply {
            visibility = if (selecting) View.VISIBLE else View.GONE
            text = host.getString(R.string.runs_select_run, run.fileName)
            isChecked = run.fileName in selected
            setOnCheckedChangeListener { _, checked ->
                if (checked) selected += run.fileName else selected -= run.fileName
                updateDelete()
            }
        }
        row.findViewById<Button>(R.id.run_detail).apply {
            isEnabled = !selecting
            setOnClickListener { showDetail(run) }
        }
    }

    fun close() {
        detail?.dismiss()
    }

    private fun updateDelete() {
        delete.isEnabled = selected.isNotEmpty()
        delete.text = host.getString(R.string.runs_delete_count, selected.size)
    }

    private fun confirmDelete() {
        val names = selected.toSet()
        AlertDialog.Builder(host)
            .setTitle(host.getString(R.string.runs_delete_count, names.size))
            .setMessage(R.string.runs_delete_confirmation)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.runs_delete) { _, _ ->
                delete.isEnabled = false
                background({ files.delete(names) }) { failed ->
                    selected.clear()
                    selecting = false
                    message(
                        host.resources.getQuantityString(
                            R.plurals.runs_deleted,
                            names.size - failed.size,
                            names.size - failed.size,
                            failed.size
                        )
                    )
                    refresh()
                }
            }.show()
    }

    private fun showDetail(run: StravaRunStatus) {
        background({
            FitDecoder.decodeSummary(files.file(run.fileName).readBytes()).laps
        }) { laps ->
            val content = LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 16, 24, 16)
                addView(text(run.summary.workoutName ?: host.getString(R.string.phone_runs)))
                addView(text(run.startedAtEpochMillis?.let { formatRunDate(it) }.orEmpty()))
                addView(
                    text(formatRunMetrics(run.summary) ?: host.getString(R.string.runs_no_totals))
                )
                addView(text("").apply { id = R.id.run_action_status })
                addView(rawDownloadRow(host, scope, run, ::report))
                addView(text(host.getString(R.string.runs_laps)))
                addView(HorizontalScrollView(host).apply { addView(lapTable(laps)) })
            }
            detail?.dismiss()
            detail = AlertDialog.Builder(host)
                .setTitle(R.string.runs_detail)
                .setView(ScrollView(host).apply { addView(content) })
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.runs_download, null)
                .setNegativeButton(R.string.runs_share, null)
                .create().also { dialog ->
                    dialog.show()
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        background({ files.download(run.fileName, run.summary) }) {
                            report(host.getString(R.string.runs_downloaded))
                        }
                    }
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                        background({ files.share(run.fileName, run.summary) }) {
                            host.startActivity(
                                Intent.createChooser(it, host.getString(R.string.runs_share))
                            )
                        }
                    }
                }
        }
    }

    private fun lapTable(laps: List<FitTotals>): TableLayout = TableLayout(host).apply {
        id = R.id.run_laps
        addView(
            TableRow(host).apply {
                listOf(
                    R.string.runs_lap,
                    R.string.runs_distance,
                    R.string.runs_duration,
                    R.string.runs_pace,
                    R.string.runs_hr
                ).forEach { addView(text(host.getString(it))) }
            }
        )
        laps.forEachIndexed { index, lap ->
            addView(
                TableRow(host).apply {
                    lapCells(index, lap).forEach { addView(text(it ?: "—")) }
                }
            )
        }
    }

    private fun lapCells(index: Int, lap: FitTotals): List<String?> {
        val duration = (lap.timerSeconds ?: lap.elapsedSeconds)?.takeIf {
            it.isFinite() &&
                it >= 0
        }
        val distance = lap.distanceMeters?.takeIf { it.isFinite() && it >= 0 }
        val pace = if (duration != null && distance != null && distance > 0) {
            formatRunPace(Pace(duration / distance * 1000))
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
        )
    }

    private fun text(value: String) = TextView(host).apply {
        text = value
        textSize = CELL_TEXT_SP
        fontFeatureSettings = "tnum"
        setPadding(CELL_PADDING, CELL_PADDING, CELL_GAP, CELL_PADDING)
    }

    private fun report(value: String) {
        message(value)
        detail?.findViewById<TextView>(R.id.run_action_status)?.text = value
    }

    private fun <T> background(work: () -> T, done: (T) -> Unit) {
        scope.launch {
            try {
                done(withContext(StravaUploadRunner.dispatcher) { work() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                report(host.getString(R.string.runs_action_failed, error.javaClass.simpleName))
            }
        }
    }
    private companion object {
        const val CELL_TEXT_SP = 16f
        const val CELL_PADDING = 8
        const val CELL_GAP = 16
    }
}

private fun rawDownloadRow(
    host: ComponentActivity,
    scope: CoroutineScope,
    run: StravaRunStatus,
    report: (String) -> Unit
): LinearLayout {
    val imuButton = Button(host).apply {
        id = R.id.run_download_imu
        setText(R.string.runs_download_imu)
    }
    val runpodButton = Button(host).apply {
        id = R.id.run_download_runpod
        setText(R.string.runs_download_runpod)
    }
    fun startDownload(kind: RawDataKind) {
        imuButton.isEnabled = false
        runpodButton.isEnabled = false
        val progressRes = when (kind) {
            RawDataKind.IMU -> R.string.runs_downloading_imu
            RawDataKind.RUNPOD -> R.string.runs_downloading_runpod
        }
        report(host.getString(progressRes))
        scope.launch {
            try {
                val outcome = withContext(PhoneRawDataDownloader.dispatcher) {
                    PhoneRawDataDownloader.download(host, run.fileName, run.summary, kind)
                }
                report(formatRawOutcome(host, kind, outcome))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                report(
                    host.getString(R.string.runs_raw_download_failed, error.javaClass.simpleName)
                )
            } finally {
                imuButton.isEnabled = true
                runpodButton.isEnabled = true
            }
        }
    }
    imuButton.setOnClickListener { startDownload(RawDataKind.IMU) }
    runpodButton.setOnClickListener { startDownload(RawDataKind.RUNPOD) }
    val buttonParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
    return LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(imuButton, buttonParams)
        addView(runpodButton, LinearLayout.LayoutParams(buttonParams))
    }
}

private fun formatRawOutcome(
    host: ComponentActivity,
    kind: RawDataKind,
    outcome: RawDataClient.Outcome
): String = when (outcome) {
    is RawDataClient.Outcome.Downloaded -> {
        val plural = when (kind) {
            RawDataKind.IMU -> R.plurals.runs_imu_downloaded
            RawDataKind.RUNPOD -> R.plurals.runs_runpod_downloaded
        }
        host.resources.getQuantityString(plural, outcome.locations.size, outcome.locations.size)
    }

    is RawDataClient.Outcome.NotFound -> host.getString(
        when (kind) {
            RawDataKind.IMU -> R.string.runs_imu_not_found
            RawDataKind.RUNPOD -> R.string.runs_runpod_not_found
        }
    )

    RawDataClient.Outcome.WatchUnreachable ->
        host.getString(R.string.runs_raw_watch_unreachable)

    RawDataClient.Outcome.WatchUpdateRequired ->
        host.getString(R.string.runs_raw_watch_update_required)

    is RawDataClient.Outcome.Failed ->
        host.getString(R.string.runs_raw_download_failed, outcome.reason)
}
