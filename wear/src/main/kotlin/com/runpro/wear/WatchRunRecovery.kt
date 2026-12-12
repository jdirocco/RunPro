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
import java.util.concurrent.atomic.AtomicBoolean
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
    val canResume: Boolean = false,
    val restoring: Boolean = false,
    val cancelling: Boolean = false,
    val discarding: Boolean = false,
    val problem: String? = null,
    val hasCandidate: Boolean = false,
    val progress: Float? = null,
    val remainingSeconds: Long? = null
) {
    val blocked: Boolean get() = checking || pending || restoring || discarding || problem != null

    /** Busy or blocked by a settled error; a new check must wait until the user acts. */
    internal val busyOrFailed: Boolean get() = restoring || discarding || problem != null

    /** A pending journal was found (or is being restored/discarded): only then say "interrupted". */
    val interrupted: Boolean get() = pending || restoring || discarding
}

/**
 * Android boot/ownership seam for ADR 0007, one per [RecordingService]. The scan itself and its result belong to
 * the process ([RecoveryScanner], #212): a service teardown only drops this instance's callbacks.
 */
// State transitions for scan, resume/save, cancel, discard, and retry.
@Suppress("TooManyFunctions")
internal class WatchRunRecovery(
    private val context: Context,
    private val main: Handler,
    private val finishExercise: () -> Unit = {},
    private val onScanFailure: (Throwable) -> Unit = {},
    private val note: (String) -> Unit = {}
) : AutoCloseable {
    private val scanner = RecoveryScanner.of(context)
    private val view = MutableStateFlow(RunRecoveryState())
    val state: StateFlow<RunRecoveryState> = view
    private var selected: RecoveryCandidate? = null
    private val shownPercent = AtomicInteger()
    private val restoreCancelled = AtomicBoolean(false)
    val isRestoreCancelled: () -> Boolean = restoreCancelled::get

    // Written on the main thread before the restore is submitted to the engine, read there.
    @Volatile private var selectedBytes = 0L

    @Volatile private var restoreStartedAt = 0L
    private var whenReady: (() -> Unit)? = null
    private var whenPending: (() -> Unit)? = null
    private var sticky = false
    private var closed = false
    private var prompted: Path? = null
    private var promptAt = 0L
    private var screenJournal: Path? = null

    @Volatile private var workerStartedAt = 0L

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
        onPending: (() -> Unit)? = null,
        resume: (RecoveryMode, Boolean) -> Unit
    ) {
        val current = view.value
        if (closed || current.busyOrFailed) return
        val known = if (current.checking) null else scanner.known()
        if (known != null) {
            settle(known, automaticallyResume, ready, onPending, resume)
            return
        }
        sticky = sticky || automaticallyResume
        if (ready != null) whenReady = ready
        if (onPending != null) whenPending = onPending
        if (!current.checking) awaitScan(resume)
    }

    private fun awaitScan(resume: (RecoveryMode, Boolean) -> Unit) {
        view.value = RunRecoveryState(checking = true)
        scanner.scan(main) { result ->
            if (closed) return@scan
            val auto = sticky
            val ready = whenReady
            val onPending = whenPending
            sticky = false
            whenReady = null
            whenPending = null
            result.fold(
                onSuccess = { settle(it, auto, ready, onPending, resume) },
                onFailure = { error ->
                    failed(error, candidate = null)
                    onScanFailure(error)
                }
            )
        }
    }

    /** Main thread: publishes a scan result to this service without performing heavy restore I/O. */
    private fun settle(
        found: ScanResult,
        automaticallyResume: Boolean,
        ready: (() -> Unit)?,
        onPending: (() -> Unit)?,
        resume: (RecoveryMode, Boolean) -> Unit
    ) {
        val candidate = found.primary
        selected = candidate
        selectedBytes = candidate?.bytes ?: 0L
        view.value = RunRecoveryState(
            pending = candidate != null,
            canResume = candidate?.canResume == true,
            hasCandidate = candidate != null
        )
        if (candidate == null) {
            ready?.invoke()
        } else if (automaticallyResume) {
            val mode = if (candidate.canResume) RecoveryMode.RESUME_SAME_BOOT else RecoveryMode.SAVE
            resume(mode, true)
        } else {
            prompt(candidate)
            onPending?.invoke()
        }
    }

    private fun prompt(candidate: RecoveryCandidate) {
        if (prompted == candidate.file) return
        prompted = candidate.file
        promptAt = SystemClock.elapsedRealtime()
        note(
            "recovery prompt journal=${candidate.file.fileName} bytes=${candidate.bytes} " +
                "can_resume=${candidate.canResume}"
        )
    }

    /** Main thread: the activity rendered the choice, after the scan found a journal. */
    fun screenShown() {
        val candidate = selected?.takeIf { view.value.pending } ?: return
        if (screenJournal == candidate.file) return
        screenJournal = candidate.file
        note("recovery screen shown journal=${candidate.file.fileName}")
    }

    /** Engine thread: measured separately from the prompt and engine queue waits. */
    fun restoreStarted(candidate: RecoveryCandidate) {
        workerStartedAt = SystemClock.elapsedRealtime()
        note(
            "recovery restore started journal=${candidate.file.fileName} " +
                "bytes=${candidate.bytes} " +
                "queue_ms=${workerStartedAt - restoreStartedAt}"
        )
    }

    /** Main thread: reserves the selected file against duplicate taps or sticky/bind races. */
    fun choose(mode: RecoveryMode): RecoveryCandidate? {
        val current = state.value
        val candidate = selected?.takeIf {
            current.pending &&
                !current.restoring &&
                !current.discarding &&
                (mode != RecoveryMode.RESUME_SAME_BOOT || it.canResume)
        } ?: return null
        restoreCancelled.set(false)
        restoreStartedAt = SystemClock.elapsedRealtime()
        shownPercent.set(0)
        val wait = if (prompted == candidate.file) restoreStartedAt - promptAt else 0L
        note(
            "recovery choice=$mode journal=${candidate.file.fileName} " +
                "bytes=${candidate.bytes} wait_ms=$wait"
        )
        prompted = null
        screenJournal = null
        workerStartedAt = restoreStartedAt
        view.value = RunRecoveryState(
            restoring = true,
            canResume = candidate.canResume,
            hasCandidate = true,
            progress = 0f,
            remainingSeconds = RecoveryEstimate.totalSeconds(candidate.bytes)
        )
        scanner.claim(candidate.file)
        return candidate
    }

    /** Main thread: requests cancellation of an in-progress restore without touching the journal. */
    fun cancelRestore() {
        if (!view.value.restoring) return
        restoreCancelled.set(true)
        view.update { if (it.restoring) it.copy(cancelling = true) else it }
    }

    /** Main thread: restores the pending prompt after an in-progress restore was cancelled. */
    fun cancelled(candidate: RecoveryCandidate) {
        if (closed) return
        note(
            "recovery restore cancelled journal=${candidate.file.fileName} " +
                "duration_ms=${restoreDuration()}"
        )
        scanner.unclaim(candidate)
        selected = candidate
        prompt(candidate)
        selectedBytes = candidate.bytes
        view.value = RunRecoveryState(
            pending = true,
            canResume = candidate.canResume,
            hasCandidate = true
        )
    }

    /** Main thread: deletes the selected unfinished journal and its reserve off the main thread. */
    fun discard(onEmpty: () -> Unit = {}) {
        val current = view.value
        val candidate = selected?.takeIf {
            (current.pending || current.problem != null) &&
                !current.restoring &&
                !current.discarding
        } ?: return
        note("recovery choice=DISCARD journal=${candidate.file.fileName} bytes=${candidate.bytes}")
        prompted = null
        screenJournal = null
        val started = SystemClock.elapsedRealtime()
        view.value = RunRecoveryState(discarding = true, hasCandidate = true)
        scanner.discard(candidate.file, main) { result ->
            if (closed) return@discard
            result.fold(
                onSuccess = { next ->
                    note(
                        "recovery discard completed journal=${candidate.file.fileName} " +
                            "deleted=true " +
                            "duration_ms=${SystemClock.elapsedRealtime() - started}"
                    )
                    if (next.candidates.none { it.canResume }) finishExercise()
                    val primary = next.primary
                    selected = primary
                    selectedBytes = primary?.bytes ?: 0L
                    view.value = RunRecoveryState(
                        pending = primary != null,
                        canResume = primary?.canResume == true,
                        hasCandidate = primary != null
                    )
                    if (primary == null) onEmpty() else prompt(primary)
                },
                onFailure = { error -> failed(error, candidate) }
            )
        }
    }

    /** Main thread: retries after a restore or scan failure. */
    fun retry(resume: (RecoveryMode, Boolean) -> Unit) {
        if (closed || view.value.problem == null) return
        val candidate = selected
        if (candidate != null) {
            scanner.unclaim(candidate)
            selectedBytes = candidate.bytes
            prompt(candidate)
            view.value = RunRecoveryState(
                pending = true,
                canResume = candidate.canResume,
                hasCandidate = true
            )
        } else {
            scanner.invalidate()
            view.value = RunRecoveryState()
            awaitScan(resume)
        }
    }

    /** Main thread: dismisses a scan failure when no candidate journal is selected so Home is reachable. */
    fun dismissProblem() {
        val current = view.value
        if (closed || current.problem == null || current.hasCandidate) return
        scanner.invalidate()
        view.value = RunRecoveryState()
    }

    /**
     * Engine thread, while [JournalRecovery.restore] reads the chosen journal: publishes at most one state per
     * whole percent, so a long restore makes at most a hundred screen updates (R6).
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

    /** Called after restore is published; SAVE has already synced and closed the journal. */
    fun restored(journalSaved: Boolean = false) {
        note(
            "recovery restore completed journal=${selected?.file?.fileName} bytes=$selectedBytes " +
                "duration_ms=${restoreDuration()} " +
                "total_ms=${SystemClock.elapsedRealtime() - restoreStartedAt} " +
                "journal_saved=$journalSaved"
        )
        view.value = RunRecoveryState()
    }

    private fun restoreDuration() =
        (SystemClock.elapsedRealtime() - workerStartedAt).coerceAtLeast(0)

    fun failed(error: Throwable, candidate: RecoveryCandidate? = selected) {
        Log.e(TAG, "Recovery failed; journal retained", error)
        val operation = when {
            view.value.restoring -> "restore"
            view.value.discarding -> "discard"
            else -> "scan"
        }
        val duration = if (view.value.restoring) " duration_ms=${restoreDuration()}" else ""
        note(
            "recovery $operation failed journal=${candidate?.file?.fileName} retained=true" +
                "$duration error=${error.javaClass.simpleName}"
        )
        if (candidate != null) {
            selected = candidate
            selectedBytes = candidate.bytes
            main.post { if (!closed) scanner.unclaim(candidate) }
        }
        view.value = RunRecoveryState(
            problem = error.message ?: error.javaClass.simpleName,
            canResume = candidate?.canResume == true,
            hasCandidate = candidate != null
        )
    }

    /** Drops only this service's callbacks: a running scan finishes and its result stays for the next bind. */
    override fun close() {
        closed = true
        restoreCancelled.set(true)
    }

    companion object {
        private const val TAG = "RunRecovery"
        private const val PERCENT = 100
    }
}

/** One unstopped journal found on startup, and whether its boot marker allows resuming it. */
internal data class RecoveryCandidate(val file: Path, val canResume: Boolean, val bytes: Long = 0)

/** Unstopped journals found by the last scan, ordered with the resumable same-boot candidate first. */
internal data class ScanResult(val candidates: List<RecoveryCandidate> = emptyList()) {
    val primary: RecoveryCandidate? get() = candidates.firstOrNull()
}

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
        result = result?.let { current ->
            current.copy(candidates = current.candidates.filterNot { it.file == file })
        }
    }

    /** Main thread: restores a claimed journal back to the pending list after cancellation or failure. */
    fun unclaim(candidate: RecoveryCandidate) {
        unsettled.remove(candidate.file.fileName.toString())
        val remaining = result?.candidates.orEmpty().filterNot { it.file == candidate.file }
        result = ScanResult(listOf(candidate) + remaining)
    }

    /** Main thread: clears the cached scan result so the next check scans disk again. */
    fun invalidate() {
        result = null
    }

    /** Main thread: the last result, while it still describes `files/journals`. */
    fun known(): ScanResult? = result?.takeIf { !startPending && unsettled.isEmpty() }

    /** Main thread: deletes an unfinished journal and its reserve on [worker], off the main thread (R6). */
    @SuppressLint("UseKtx") // Check commit success before updating cached scan state.
    fun discard(file: Path, main: Handler, done: (Result<ScanResult>) -> Unit) {
        val name = file.fileName.toString()
        unsettled.add(name)
        worker.execute {
            val outcome = runCatching {
                synchronized(WatchStorage.lock) {
                    Files.deleteIfExists(file)
                    Files.deleteIfExists(file.resolveSibling("$name.reserve"))
                }
                markers.edit().remove(name).commit()
            }
            main.post {
                unsettled.remove(name)
                if (outcome.isSuccess) {
                    val remaining = result?.candidates.orEmpty().filterNot { it.file == file }
                    val updated = ScanResult(remaining)
                    result = updated
                    done(Result.success(updated))
                } else {
                    done(Result.failure(outcome.exceptionOrNull()!!))
                }
            }
        }
    }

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
                outcome.onSuccess { found ->
                    // The scan saw every journal this process had left unstopped when it started.
                    unsettled.removeAll(covered)
                    if (coveredStart) startPending = false
                    result = found
                }
                callbacks.forEach { it(outcome) }
            }
        }
    }

    /**
     * Worker: fast scan only (`JournalReader.status`), never replaying or rewriting journals here so startup
     * stays immediate even after a reboot with a long run.
     */
    private fun scan(): ScanResult {
        val scan = JournalRecovery.scan(WatchStorage.journals(app).toPath())
        scan.unreadable.forEach { (file, problem) -> Log.w(TAG, "$file: $problem; retained") }
        val boot = bootCount()
        val resumable = scan.pending.filter {
            boot != null &&
                markers.getInt(it.fileName.toString(), -1) == boot
        }
            .maxByOrNull { it.toFile().lastModified() }
        // Multiple interrupted runs remain separate: only the latest same-boot owner can resume.
        val others = scan.pending.filter { it != resumable }
            .sortedByDescending { it.toFile().lastModified() }
        val ordered = listOfNotNull(resumable) + others
        val candidates = ordered.map { file ->
            // The size only feeds the time estimate: a failed stat must not block the recovery itself.
            val bytes = runCatching { Files.size(file) }.getOrDefault(0L)
            RecoveryCandidate(file, canResume = file == resumable, bytes = bytes)
        }
        val retainedMarkers = (scan.pending + scan.unreadable.keys).map {
            it.fileName.toString()
        }.toSet()
        val obsolete = markers.all.keys.filter { it !in retainedMarkers && it !in allocated }
        markers.edit { obsolete.forEach(::remove) }
        return ScanResult(candidates)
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
