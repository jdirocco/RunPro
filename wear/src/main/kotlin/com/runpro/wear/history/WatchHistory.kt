package com.runpro.wear.history

import android.content.Context
import android.util.Log
import com.runpro.core.model.RunId
import com.runpro.core.sync.RetryExportResult
import com.runpro.core.sync.RunHistoryEntry
import com.runpro.core.sync.RunHistoryStore
import com.runpro.core.sync.RunSyncState
import com.runpro.wear.sync.PhoneSync
import com.runpro.wear.sync.WatchStorage
import java.util.TimeZone
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** One-shot outcome shown on the run detail screen after tapping Retry export. */
sealed interface HistoryFeedback {
    data class Exported(val runId: RunId) : HistoryFeedback
    data class AlreadySynced(val runId: RunId) : HistoryFeedback
    data class ExportFailed(val runId: RunId, val reason: String) : HistoryFeedback
}

/**
 * UI state observed by the watch history screens.
 *
 * @property failed the last listing failed; [runs] keeps what was listed before, if anything.
 */
data class HistoryUiState(
    val loading: Boolean = true,
    val runs: List<RunHistoryEntry> = emptyList(),
    val busyRunId: RunId? = null,
    val feedback: HistoryFeedback? = null,
    val failed: Boolean = false,
    val pendingExports: Int = 0
)

/**
 * Coordinates watch history disk work on its own worker thread, never blocking the main or recording
 * thread (R6). Every task ends by clearing [HistoryUiState.loading] and [HistoryUiState.busyRunId], even
 * when the disk work fails (#172). Uses non-replaying quick listing (#244) so History opens immediately
 * while FIT export or calibration runs in the background.
 */
class WatchHistory(
    private val store: RunHistoryStore,
    private val requestSync: () -> Unit,
    private val executor: Executor,
    private val onClose: () -> Unit = {},
    private val listRuns: () -> List<RunHistoryEntry> = store::listQuick,
    private val countPendingExports: () -> Int = store::pendingExportCount
) : AutoCloseable {
    private val _state = MutableStateFlow(HistoryUiState())
    val state: StateFlow<HistoryUiState> = _state

    /** A refresh waits on the worker and has not started yet: another request joins it (#172). */
    private val refreshQueued = AtomicBoolean(false)

    /** Coalesces lightweight Home pending-export checks on the worker (#244). */
    private val pendingQueued = AtomicBoolean(false)

    fun refresh() {
        if (!refreshQueued.compareAndSet(false, true)) return
        try {
            executor.execute {
                refreshQueued.set(false)
                val runs = guarded("list") { listRuns() }
                _state.update { it.listed(runs) }
            }
        } catch (e: RejectedExecutionException) {
            refreshQueued.set(false)
            Log.w(TAG, "history refresh after close", e)
        }
    }

    /** Lightweight count of stopped journals not yet exported to FIT, for the Home indicator (#244). */
    fun refreshPendingExports() {
        if (!pendingQueued.compareAndSet(false, true)) return
        try {
            executor.execute {
                pendingQueued.set(false)
                val count = guarded("pending exports") { countPendingExports() }
                if (count != null) _state.update { it.copy(pendingExports = count) }
            }
        } catch (e: RejectedExecutionException) {
            pendingQueued.set(false)
            Log.w(TAG, "pending export check after close", e)
        }
    }

    fun retryExport(runId: RunId) {
        _state.update { it.copy(busyRunId = runId, feedback = null) }
        executor.execute {
            val result = guarded("retry export") { store.retryExport(runId) }
                ?: RetryExportResult.Failed(runId, "unexpected error")
            val feedback = when (result) {
                is RetryExportResult.Exported -> {
                    requestSync()
                    HistoryFeedback.Exported(runId)
                }

                is RetryExportResult.AlreadySynced -> HistoryFeedback.AlreadySynced(runId)

                is RetryExportResult.Failed -> HistoryFeedback.ExportFailed(runId, result.reason)

                is RetryExportResult.NotFound -> null
            }
            val runs = guarded("list") { listRuns() }
            _state.update { it.listed(runs).copy(busyRunId = null, feedback = feedback) }
        }
    }

    fun delete(runId: RunId) {
        _state.update { it.copy(busyRunId = runId, feedback = null) }
        executor.execute {
            guarded("delete") { store.delete(runId) }
            val runs = guarded("list") { listRuns() }
            _state.update { it.listed(runs).copy(busyRunId = null, feedback = null) }
        }
    }

    private fun HistoryUiState.listed(runs: List<RunHistoryEntry>?): HistoryUiState =
        if (runs == null) {
            copy(loading = false, failed = true)
        } else {
            copy(
                loading = false,
                failed = false,
                runs = runs,
                pendingExports = runs.count { it.syncState == RunSyncState.PENDING_EXPORT }
            )
        }

    // Whatever goes wrong on the worker must not leave the screen on "Loading" for ever (#172).
    @Suppress("TooGenericExceptionCaught")
    private fun <T> guarded(what: String, block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        Log.w(TAG, "history $what failed", e)
        null
    }

    fun clearFeedback() {
        _state.update { it.copy(feedback = null) }
    }

    override fun close() = onClose()

    companion object {
        private const val TAG = "RunProHistory"
        private const val MILLIS_PER_SECOND = 1000

        fun forContext(context: Context): WatchHistory {
            val app = context.applicationContext
            val worker = Executors.newSingleThreadExecutor { task ->
                Thread(task, "runpro-history").apply { isDaemon = true }
            }
            val store = RunHistoryStore(
                journals = WatchStorage.journals(app).toPath(),
                exports = WatchStorage.exports(app).toPath(),
                utcOffsetSeconds = {
                    TimeZone.getDefault().getOffset(System.currentTimeMillis()) / MILLIS_PER_SECOND
                },
                storageLock = WatchStorage.lock
            )
            return WatchHistory(
                store = store,
                requestSync = { PhoneSync.request(app) },
                executor = worker,
                onClose = worker::shutdown
            )
        }
    }
}
