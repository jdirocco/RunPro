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
import com.runpro.core.recording.RecoveryEstimate
import com.runpro.core.recording.RecoveryMode
import com.runpro.core.recording.RestoreProgress
import com.runpro.core.recording.RunState
import com.runpro.wear.sync.WatchStorage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Startup UI state. While blocked no command may create a competing run. While [restoring], [progress] (0..1)
 * and [remainingSeconds] say how far the restore has got and roughly how long it still takes (#250).
 */
internal data class RunRecoveryState(
    val checking: Boolean = false,
    val pending: Boolean = false,
    val restoring: Boolean = false,
    val problem: String? = null,
    val progress: Float? = null,
    val remainingSeconds: Long? = null
) {
    val blocked: Boolean get() = checking || pending || restoring || problem != null

    /** A pending journal was found (or is being restored): only then the screen may say "interrupted". */
    val interrupted: Boolean get() = pending || restoring
}

/**
 * Android boot/ownership seam for ADR 0007, one per [RecordingService]. The scan itself and its result belong to
 * the process ([RecoveryScanner], #212): a service teardown only drops this instance's callbacks.
 */
internal class WatchRunRecovery(
    private val context: Context,
    private val main: Handler,
    private val requestSync: () -> Unit,
    private val finishExercise: () -> Unit = {},
    private val onScanFailure: (Throwable) -> Unit = {}
) : AutoCloseable {
    private val scanner = RecoveryScanner.of(context)
    private val view = MutableStateFlow(RunRecoveryState())
    val state: StateFlow<RunRecoveryState> = view
    private var selected: Path? = null
    private val shownPercent = AtomicInteger()

    // Written on the main thread before the restore is submitted to the engine, read there.
    @Volatile private var selectedBytes = 0L

    @Volatile private var restoreStartedAt = 0L
    private var whenReady: (() -> Unit)? = null
    private var sticky = false
    private var closed = false

    /** Called by the engine's factory before any RunStarted can be written/published (R1/R2). */
    fun createSession(): RecordingSession = scanner.createSession()

    /** Main thread, before a Start is submitted: its journal may exist before the engine publishes the run. */
    fun starting() = scanner.starting()

    /** Engine thread: tracks the journals this process leaves unstopped (never blocks, R6). */
    fun follow(state: RunState) = scanner.follow(state)

    /** Main thread. One scan per process; repeated binds reuse its result and never reopen a live writer. */
    fun check(
        automaticallyResume: Boolean = false,
        ready: (() -> Unit)? = null,
        resume: (Boolean) -> Unit
    ) {
        if (closed || view.value.restoring || view.value.problem != null) return
        val known = if (view.value.checking) null else scanner.known()
        if (known != null) {
            settle(known, automaticallyResume, ready, resume)
            return
        }
        sticky = sticky || automaticallyResume
        if (ready != null) whenReady = ready
        if (!view.value.checking) awaitScan(resume)
    }

    private fun awaitScan(resume: (Boolean) -> Unit) {
        view.value = RunRecoveryState(checking = true)
        scanner.scan(main) { result ->
            if (closed) return@scan
            result.fold(
                onSuccess = { settle(it, sticky, whenReady, resume) },
                onFailure = { error ->
                    failed(error)
                    onScanFailure(error)
                }
            )
            whenReady = null
        }
    }

    /** Main thread: publishes a scan result to this service and runs its pending side effects once. */
    private fun settle(
        found: ScanResult,
        automaticallyResume: Boolean,
        ready: (() -> Unit)?,
        resume: (Boolean) -> Unit
    ) {
        val effects = scanner.takeEffects()
        if (effects.sync) requestSync()
        if (effects.finishExercise) finishExercise()
        val candidate = found.candidate
        selected = candidate
        selectedBytes = found.bytes
        view.value = RunRecoveryState(pending = candidate != null)
        if (candidate == null) {
            ready?.invoke()
        } else if (automaticallyResume) {
            resume(true)
        }
    }

    /** Main thread: reserves the selected file against duplicate taps or sticky/bind races. */
    fun choose(): Path? {
        if (!state.value.pending || state.value.restoring) return null
        restoreStartedAt = SystemClock.elapsedRealtime()
        shownPercent.set(0)
        view.value = RunRecoveryState(
            restoring = true,
            progress = 0f,
            remainingSeconds = RecoveryEstimate.totalSeconds(selectedBytes)
        )
        return selected?.also(scanner::claim)
    }

    /**
     * Engine thread, while [JournalRecovery.restore] reads the chosen journal: publishes at most one state per
     * whole percent, so a long restore makes at most a hundred screen updates and no work per record (R6).
     */
    val progress = RestoreProgress { fraction ->
        val percent = (fraction * PERCENT).toInt().coerceIn(0, PERCENT)
        if (percent > shownPercent.getAndAccumulate(percent, ::maxOf)) {
            val remaining = RecoveryEstimate.remainingSeconds(
                selectedBytes,
                fraction,
                SystemClock.elapsedRealtime() - restoreStartedAt
            )
            view.update {
                if (it.restoring) {
                    it.copy(
                        progress = percent / PERCENT.toFloat(),
                        remainingSeconds = remaining
                    )
                } else {
                    it
                }
            }
        }
    }

    /** Engine thread, called only after the session has been restored (and SAVE has synced/closed). */
    fun restored() {
        view.value = RunRecoveryState()
    }

    fun failed(error: Throwable) {
        Log.e(TAG, "Recovery failed; journal retained", error)
        view.value = RunRecoveryState(problem = error.message ?: error.javaClass.simpleName)
    }

    /** Drops only this service's callbacks: a running scan finishes and its result stays for the next bind. */
    override fun close() {
        closed = true
    }

    companion object {
        private const val TAG = "RunRecovery"
        private const val PERCENT = 100
    }
}

/** Side effects of a scan that must run on a live service: phone sync, ending an orphaned exercise. */
internal data class ScanEffects(val sync: Boolean = false, val finishExercise: Boolean = false) {
    operator fun plus(other: ScanEffects) =
        ScanEffects(sync || other.sync, finishExercise || other.finishExercise)
}

/** The resumable same-boot journal found by the last scan, if any, and its size for the time estimate (#250). */
internal data class ScanResult(val candidate: Path?, val bytes: Long = 0)

/**
 * Process-scoped journal scan (#212). Services come and go with every screen-off after a run; the scan must not.
 *
 * - One worker per process, never shut down by a service: a teardown cannot interrupt a scan (R3).
 * - The result is reused until this process leaves a journal unstopped: a run started here and stopped with a
 *   saved journal never needs a new scan, while a run cut by an engine failure or a destroyed service, or a
 *   recovery that did not finish, makes the next check scan again (R1, R2).
 */
internal class RecoveryScanner private constructor(private val app: Context) {
    private val worker = ThreadPoolExecutor(
        1,
        1,
        IDLE_SECONDS,
        TimeUnit.SECONDS,
        LinkedBlockingQueue()
    ) { task -> Thread(task, "runpro-recovery").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }
    private val markers = app.getSharedPreferences("journal-boots", Context.MODE_PRIVATE)
    private val allocated = ConcurrentHashMap.newKeySet<String>()

    /** Journal files this process started (or claimed) and has not seen saved; engine and main threads. */
    private val unsettled = ConcurrentHashMap.newKeySet<String>()

    /** A Start was submitted and the engine has not published its run yet. */
    @Volatile private var startPending = false

    // Main thread only.
    private var result: ScanResult? = null
    private var effects = ScanEffects()
    private var waiting: MutableList<(Result<ScanResult>) -> Unit>? = null

    /** Scans started in this process; tests prove a bind reuses the result. */
    val scans = AtomicInteger()

    /** Test seam: runs on the worker before a scan reads the journals. */
    @Volatile var beforeScan: () -> Unit = {}

    @SuppressLint("UseKtx") // Check commit success before allowing Start.
    fun createSession(): RecordingSession {
        val id = RunId.random()
        allocated += "$id.journal"
        val boot = bootCount()
        if (boot != null && !markers.edit().putInt("$id.journal", boot).commit()) {
            throw IOException("Cannot persist journal boot identity")
        }
        return RecordingSession.create(
            WatchStorage.journals(app).toPath(),
            SystemClock::elapsedRealtimeNanos,
            runId = id
        )
    }

    fun starting() {
        startPending = true
    }

    /** Engine thread. A run's journal exists from its start; only a saved stop settles it. */
    fun follow(state: RunState) {
        val name = state.run?.id?.let { "$it.journal" } ?: return
        startPending = false
        if (state.journalSaved) {
            unsettled.remove(name)
        } else if (name !in unsettled) {
            unsettled.add(name)
        }
    }

    /** Main thread: the chosen journal is no longer pending, but it is not settled until saved again. */
    fun claim(file: Path) {
        unsettled.add(file.fileName.toString())
        result = ScanResult(candidate = null)
    }

    /** Main thread: the last result, while it still describes `files/journals`. */
    fun known(): ScanResult? = result?.takeIf { !startPending && unsettled.isEmpty() }

    fun takeEffects(): ScanEffects = effects.also { effects = ScanEffects() }

    /** Main thread: joins the running scan or starts one; [done] runs on [main]. */
    fun scan(main: Handler, done: (Result<ScanResult>) -> Unit) {
        waiting?.let {
            it += done
            return
        }
        val callbacks = mutableListOf(done)
        waiting = callbacks
        val covered = unsettled.toSet()
        val coveredStart = startPending
        scans.incrementAndGet()
        worker.execute {
            val outcome = runCatching {
                beforeScan()
                scan()
            }
            main.post {
                waiting = null
                outcome.onSuccess { (found, sideEffects) ->
                    effects += sideEffects
                    // The scan saw every journal this process had left unstopped when it started.
                    unsettled.removeAll(covered)
                    if (coveredStart) startPending = false
                    result = found
                }
                callbacks.forEach { it(outcome.map { (found, _) -> found }) }
            }
        }
    }

    /** Worker. Only journals marked in the verified current boot can be resumed. */
    private fun scan(): Pair<ScanResult, ScanEffects> {
        val scan = JournalRecovery.scan(WatchStorage.journals(app).toPath())
        scan.unreadable.forEach { (file, problem) -> Log.w(TAG, "$file: $problem; retained") }
        val boot = bootCount()
        val resumable = scan.pending.filter {
            boot != null &&
                markers.getInt(it.fileName.toString(), -1) == boot
        }
            .maxByOrNull { it.toFile().lastModified() }
        // Multiple interrupted runs remain separate: only the latest same-boot owner can resume.
        val saved = scan.pending.filter { it != resumable }
        saved.forEach { file -> JournalRecovery.restore(file, RecoveryMode.SAVE).use { } }
        val retainedMarkers = (scan.pending + scan.unreadable.keys).map {
            it.fileName.toString()
        }.toSet()
        val obsolete = markers.all.keys.filter { it !in retainedMarkers && it !in allocated }
        markers.edit { obsolete.forEach(::remove) }
        // The size only feeds the time estimate: a failed stat must not block the recovery itself.
        val bytes = resumable?.let { runCatching { Files.size(it) }.getOrDefault(0L) } ?: 0L
        return ScanResult(resumable, bytes) to ScanEffects(
            sync = saved.isNotEmpty(),
            finishExercise = resumable == null && scan.pending.isNotEmpty()
        )
    }

    private fun bootCount(): Int? =
        Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf {
            it >= 0
        }

    companion object {
        private const val TAG = "RunRecovery"
        private const val IDLE_SECONDS = 30L

        // Holds only the application context, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        private var current: RecoveryScanner? = null

        /** One per application object, i.e. per process (and per Robolectric test). */
        @Synchronized
        fun of(context: Context): RecoveryScanner {
            val app = context.applicationContext
            return current?.takeIf { it.app === app } ?: RecoveryScanner(app).also { current = it }
        }
    }
}
