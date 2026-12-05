package com.runpro.wear

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.edit
import com.runpro.core.model.RunId
import com.runpro.core.recording.JournalRecovery
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RecoveryMode
import com.runpro.wear.sync.WatchStorage
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Startup UI state. While blocked no command may create a competing run. */
internal data class RunRecoveryState(
    val checking: Boolean = false,
    val pending: Boolean = false,
    val restoring: Boolean = false,
    val problem: String? = null
) {
    val blocked: Boolean get() = checking || pending || restoring || problem != null
}

/** Android boot/ownership seam for ADR 0007. All journal and durable marker work runs on workers. */
internal class WatchRunRecovery(
    private val context: Context,
    private val main: Handler,
    private val requestSync: () -> Unit,
    private val finishExercise: () -> Unit = {},
    private val onScanFailure: (Throwable) -> Unit = {}
) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "runpro-recovery").apply { isDaemon = true }
    }
    private val view = MutableStateFlow(RunRecoveryState())
    val state: StateFlow<RunRecoveryState> = view
    private val markers = context.getSharedPreferences("journal-boots", Context.MODE_PRIVATE)
    private val allocated = ConcurrentHashMap.newKeySet<String>()
    private var checked = false
    private var selected: Path? = null
    private var whenReady: (() -> Unit)? = null
    private var sticky = false
    private var closed = false

    /** Called by the engine's factory before any RunStarted can be written/published (R1/R2). */
    @SuppressLint("UseKtx") // Check commit success before allowing Start.
    fun createSession(): RecordingSession {
        val id = RunId.random()
        allocated += "$id.journal"
        val boot = bootCount()
        if (boot != null && !markers.edit().putInt("$id.journal", boot).commit()) {
            throw IOException("Cannot persist journal boot identity")
        }
        return RecordingSession.create(
            WatchStorage.journals(context).toPath(),
            SystemClock::elapsedRealtimeNanos,
            runId = id
        )
    }

    /** Main thread. Scans once per service; repeated binds never reopen a live writer. */
    fun check(
        automaticallyResume: Boolean = false,
        ready: (() -> Unit)? = null,
        resume: (Boolean) -> Unit
    ) {
        if (checked) {
            if (state.value.pending && automaticallyResume) {
                resume(true)
            } else if (!state.value.blocked) {
                ready?.invoke()
            }
            return
        }
        sticky = sticky || automaticallyResume
        if (ready != null) whenReady = ready
        if (state.value.checking) return
        view.value = RunRecoveryState(checking = true)
        worker.execute {
            val result = runCatching { scan() }
            main.post {
                if (closed) return@post
                checked = true
                result.fold(
                    onSuccess = { candidate ->
                        selected = candidate
                        view.value = RunRecoveryState(pending = candidate != null)
                        if (candidate != null &&
                            sticky
                        ) {
                            resume(true)
                        } else if (candidate == null) {
                            whenReady?.invoke()
                        }
                    },
                    onFailure = { error ->
                        failed(error)
                        onScanFailure(error)
                    }
                )
                whenReady = null
            }
        }
    }

    /** Worker. Only journals marked by this service in the verified current boot can be resumed. */
    private fun scan(): Path? {
        val scan = JournalRecovery.scan(WatchStorage.journals(context).toPath())
        scan.unreadable.forEach { (file, problem) -> Log.w(TAG, "$file: $problem; retained") }
        val boot = bootCount()
        val resumable = scan.pending.filter {
            boot != null &&
                markers.getInt(it.fileName.toString(), -1) == boot
        }
            .maxByOrNull { it.toFile().lastModified() }
        // Multiple interrupted runs remain separate: only the latest same-boot owner can resume.
        scan.pending.filter { it != resumable }.forEach { file ->
            JournalRecovery.restore(file, RecoveryMode.SAVE).use { }
            requestSync()
        }
        if (resumable == null &&
            scan.pending.isNotEmpty()
        ) {
            main.post { if (!closed) finishExercise() }
        }
        val retainedMarkers = (scan.pending + scan.unreadable.keys).map {
            it.fileName.toString()
        }.toSet()
        val obsolete = markers.all.keys.filter { it !in retainedMarkers && it !in allocated }
        markers.edit { obsolete.forEach(::remove) }
        return resumable
    }

    /** Main thread: reserves the selected file against duplicate taps or sticky/bind races. */
    fun choose(): Path? {
        if (!state.value.pending || state.value.restoring) return null
        view.value = RunRecoveryState(restoring = true)
        return selected
    }

    /** Engine thread, called only after the session has been restored (and SAVE has synced/closed). */
    fun restored() {
        view.value = RunRecoveryState()
    }

    fun failed(error: Throwable) {
        Log.e(TAG, "Recovery failed; journal retained", error)
        view.value = RunRecoveryState(problem = error.message ?: error.javaClass.simpleName)
    }

    private fun bootCount(): Int? =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf {
            it >=
                0
        }

    override fun close() {
        closed = true
        worker.shutdownNow()
    }

    companion object {
        private const val TAG = "RunRecovery"
    }
}
