package com.runpro.core.recording

import com.runpro.core.journal.JournalPolicy
import com.runpro.core.journal.JournalReadCancelledException
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.journal.MonotonicClock
import com.runpro.core.journal.ReadProgress
import com.runpro.core.model.StopReason
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.ClosedByInterruptException
import java.nio.file.Files
import java.nio.file.Path

/** Resume requires the service to have verified that the journal belongs to the current boot. */
enum class RecoveryMode {
    RESUME_SAME_BOOT,

    /** Offer to save on ordinary app launch, after reboot, or when boot continuity is unknown. */
    SAVE
}

/**
 * How far [JournalRecovery.restore] has got, as a fraction in `0..1` (#250), on the restoring thread. A restore
 * reads the journal twice (to rebuild the run, then to find the prefix the writer continues): the first read
 * covers `0..0.5`, the second `0.5..1`. Calls are as sparse as [ReadProgress] and never go backwards.
 */
fun interface RestoreProgress {
    fun restored(fraction: Float)
}

data class RecoveryScan(val pending: List<Path>, val unreadable: Map<Path, String>)

/** Startup/recovery disk work; invoke on a worker, e.g. RecordingEngine's sessionFactory. Never deletes files. */
object JournalRecovery {
    private fun interrupted(cause: Throwable?) =
        InterruptedIOException("Journal scan interrupted").apply { initCause(cause) }

    /**
     * Finds .journal files with a start and no stop, isolating invalid/newer files for diagnostics.
     *
     * @throws InterruptedIOException when the calling thread is interrupted: no file is reported unreadable
     *   because its read was cut short.
     */
    fun scan(directory: Path): RecoveryScan {
        if (!Files.exists(directory)) return RecoveryScan(emptyList(), emptyMap())
        val pending = mutableListOf<Path>()
        val unreadable = linkedMapOf<Path, String>()
        Files.list(directory).use { files ->
            files.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".journal") }
                .sorted().forEach { file ->
                    if (Thread.currentThread().isInterrupted) throw interrupted(null)
                    try {
                        // Only the start and stop are decoded: a stopped long run waiting for the phone is
                        // scanned on every start (#202).
                        val status = JournalReader.status(file)
                        if (status.runId != null && !status.isStopped) pending.add(file)
                    } catch (e: ClosedByInterruptException) {
                        // The caller is shutting down (#202): the file was not read, so it is not unreadable.
                        throw interrupted(e)
                    } catch (e: IOException) {
                        unreadable[file] = e.message ?: e.javaClass.simpleName
                    }
                }
        }
        return RecoveryScan(pending, unreadable)
    }

    /**
     * Replays intact records without writing them again, then continues after the valid prefix. SAVE
     * closes at the latest retained timestamp, never at a timestamp from the new boot or the wall clock.
     * No writer may be using [file]. Unknown records are refused before any mutation. [progress] only observes.
     */
    @Suppress("LongParameterList")
    fun restore(
        file: Path,
        mode: RecoveryMode = RecoveryMode.SAVE,
        config: EngineConfig = EngineConfig(),
        clock: MonotonicClock = MonotonicClock.SYSTEM,
        policy: JournalPolicy = JournalPolicy(),
        progress: RestoreProgress? = null,
        cancelled: () -> Boolean = { false }
    ): RecordingSession {
        val total = if (progress == null) 0L else Files.size(file)
        val contents = JournalReader.read(
            file,
            cancelled = cancelled,
            progress = progress?.let { pass(it, total, first = true) }
        )
        require(contents.skippedRecords == 0) { "Cannot recover a journal with unknown records" }
        require(!contents.isStopped) { "The run is already stopped" }
        val start = contents.records.firstOrNull() as? JournalRecord.RunStarted
        requireNotNull(start) { "The journal must begin with a run start" }
        // Validate/rebuild before opening for writes so invalid histories remain untouched.
        val rebuilt = startedMachine(start, config)
        val last = replayJournal(contents, rebuilt, cancelled = cancelled)
        rebuilt.automaticLaps = mode == RecoveryMode.RESUME_SAME_BOOT
        val prefixProgress = progress?.let { pass(it, total, first = false) }
        val writer = JournalWriter.resume(file, clock, policy, prefixProgress, cancelled)
        val session = RecordingSession(rebuilt, writer)
        if (cancelled()) {
            session.abort()
            throw JournalReadCancelledException()
        }
        if (mode == RecoveryMode.SAVE) finishSave(session, last)
        return session
    }

    private fun finishSave(session: RecordingSession, last: com.runpro.core.model.Timestamp) {
        try {
            session.handle(EngineInput.Stop(last, StopReason.RECOVERY))
            session.failure?.let { throw it }
        } catch (e: IOException) {
            session.abort()
            throw e
        }
    }

    /** One of the two reads of a restore, as half of its [RestoreProgress]. */
    private fun pass(progress: RestoreProgress, total: Long, first: Boolean) =
        ReadProgress { bytes ->
            val read = if (total <= 0) 1f else (bytes.toFloat() / total).coerceIn(0f, 1f)
            progress.restored(if (first) read / 2 else HALF + read / 2)
        }

    private const val HALF = 0.5f
}
