package com.runpro.mobile.runs

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.runpro.core.fit.FitDecoder
import com.runpro.core.fit.FitTotals
import com.runpro.core.sync.RawDataClient
import com.runpro.core.sync.RawDataKind
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.mobile.R
import com.runpro.mobile.export.PhoneHistoryWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Selection, detail and file actions of the Runs tab. File operations use an independent serial history
 * worker; exporters handle a concurrently deleted phone copy as a read failure. Raw data uses its own worker.
 */
@Suppress("TooManyFunctions") // one cohesive screen state holder
internal class RunHistoryActions(
    private val host: ComponentActivity,
    private val scope: CoroutineScope,
    private val message: (String?) -> Unit,
    private val refresh: () -> Unit
) {
    /** The open run; [laps] is null while the FIT file is being decoded. */
    data class Detail(val fileName: String, val laps: List<FitTotals>? = null)

    private val files = PhoneRunFiles(host)

    /** File names chosen for delete; null outside multi-select mode. */
    var selection by mutableStateOf<Set<String>?>(null)
        private set
    var confirmingDelete by mutableStateOf(false)
        private set
    var deleting by mutableStateOf(false)
        private set
    var detail by mutableStateOf<Detail?>(null)
        private set
    var downloadingRaw by mutableStateOf(false)
        private set

    /** Forgets runs that are no longer on the phone. */
    fun retain(names: Set<String>) {
        selection = selection?.intersect(names)
        detail = detail?.takeIf { it.fileName in names }
    }

    fun startSelection(fileName: String? = null) {
        selection = setOfNotNull(fileName)
    }

    fun toggleSelected(fileName: String) {
        if (deleting) return
        selection = selection?.let { if (fileName in it) it - fileName else it + fileName }
    }

    fun cancelSelection() {
        selection = null
        confirmingDelete = false
    }

    fun askDelete() {
        confirmingDelete = !selection.isNullOrEmpty()
    }

    fun dismissDelete() {
        confirmingDelete = false
    }

    fun deleteSelected() {
        val names = selection.orEmpty()
        confirmingDelete = false
        if (names.isEmpty() || deleting) return
        deleting = true
        background({ files.delete(names) }, always = {
            deleting = false
            selection = null
            refresh()
        }) { failed ->
            val deleted = names.size - failed.size
            message(
                host.resources.getQuantityString(
                    R.plurals.runs_deleted,
                    deleted,
                    deleted,
                    failed.size
                )
            )
        }
    }

    /** Opens at once with the cached totals; laps follow when the worker has decoded the file. */
    fun openDetail(fileName: String) {
        message(null)
        detail = Detail(fileName)
        var laps = emptyList<FitTotals>()
        background({
            FitDecoder.decodeSummary(files.file(fileName).readBytes()).laps
        }, always = {
            if (detail?.fileName == fileName) detail = Detail(fileName, laps)
        }) { laps = it }
    }

    fun closeDetail() {
        detail = null
    }

    fun download(run: StravaRunStatus) = background({ files.download(run.fileName, run.summary) }) {
        message(host.getString(R.string.runs_downloaded))
    }

    fun share(run: StravaRunStatus) = background({ files.share(run.fileName, run.summary) }) {
        host.startActivity(Intent.createChooser(it, host.getString(R.string.runs_share)))
    }

    fun downloadRaw(run: StravaRunStatus, kind: RawDataKind) {
        if (downloadingRaw) return
        downloadingRaw = true
        message(
            host.getString(
                when (kind) {
                    RawDataKind.IMU -> R.string.runs_downloading_imu
                    RawDataKind.RUNPOD -> R.string.runs_downloading_runpod
                }
            )
        )
        scope.launch {
            try {
                val outcome = withContext(PhoneRawDataDownloader.dispatcher) {
                    PhoneRawDataDownloader.download(host, run.fileName, run.summary, kind)
                }
                message(formatRawOutcome(host, kind, outcome))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                message(
                    host.getString(R.string.runs_raw_download_failed, error.javaClass.simpleName)
                )
            } finally {
                downloadingRaw = false
            }
        }
    }

    private fun <T> background(work: () -> T, always: () -> Unit = {}, done: (T) -> Unit) {
        scope.launch {
            try {
                done(withContext(PhoneHistoryWorker.dispatcher) { work() })
                always()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                message(host.getString(R.string.runs_action_failed, error.javaClass.simpleName))
                always()
            }
        }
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
