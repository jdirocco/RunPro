package com.runpro.core.sync

import com.runpro.core.fit.ExportVerificationException
import com.runpro.core.fit.FitActivity
import com.runpro.core.fit.FitDecoder
import com.runpro.core.fit.FitExporter
import com.runpro.core.fit.FitFormatException
import com.runpro.core.journal.JournalContents
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalStatus
import com.runpro.core.model.Cadence
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.Pace
import com.runpro.core.model.RunId
import com.runpro.core.recording.EngineConfig
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RunState
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration

/** Sync state of a finished run stored on the watch, derived from the files on disk. */
enum class RunSyncState {
    /** Stopped journal on disk; FIT file has not been exported yet. */
    PENDING_EXPORT,

    /** Stopped journal and FIT export on disk; waiting for the phone to acknowledge it. */
    PENDING_SYNC,

    /** Acknowledged by the phone; the FIT file stays on the watch and the journal was removed (R3). */
    SYNCED,

    /** Stopped journal could not be rebuilt or exported; kept untouched on disk. */
    EXPORT_FAILED
}

/** Totals shown on the watch history list and run detail screen. */
data class RunSummary(
    val timer: Duration,
    val elapsed: Duration,
    val distance: Distance,
    val averagePace: Pace?,
    val averageHeartRate: HeartRate?,
    val maxHeartRate: HeartRate?,
    val averageCadence: Cadence?,
    val ascent: Distance,
    val descent: Distance
)

/** Per-lap totals shown on the watch run detail screen. */
data class RunLapSummary(
    val index: Int,
    val timer: Duration,
    val distance: Distance,
    val averagePace: Pace?,
    val averageHeartRate: HeartRate?,
    val trigger: LapTrigger?
)

/** One finished run in watch history, built from its journal (if unsynced) or FIT file (if synced). */
data class RunHistoryEntry(
    val runId: RunId,
    val startedAtMillis: Long,
    val syncState: RunSyncState,
    val summary: RunSummary?,
    val laps: List<RunLapSummary>,
    val problem: String? = null
) {
    /** True while a journal remains on the watch and can be exported or synced again. */
    val canRetryExport: Boolean get() = syncState != RunSyncState.SYNCED

    /** True while the run has not been acknowledged by the phone yet. */
    val isUnsynced: Boolean get() = syncState != RunSyncState.SYNCED
}

/** Outcome of an explicit export retry for a run in history. */
sealed interface RetryExportResult {
    /** Verified FIT file is present on disk and ready to sync to the phone. */
    data class Exported(val runId: RunId, val fit: Path) : RetryExportResult

    /** Run is already synced (no journal left on disk). */
    data class AlreadySynced(val runId: RunId) : RetryExportResult

    /** No stopped journal or FIT file found for this run. */
    data class NotFound(val runId: RunId) : RetryExportResult

    /** Export or verification failed; the journal was left untouched on disk (R3). */
    data class Failed(val runId: RunId, val reason: String) : RetryExportResult
}

/**
 * Watch run history backed directly by [journals] and [exports]: no separate index or database that could
 * disagree with the files on disk. Disk work: call on a worker thread, never on the main or recording
 * thread (R6).
 */
class RunHistoryStore(
    private val journals: Path,
    private val exports: Path,
    private val config: EngineConfig = EngineConfig(),
    private val utcOffsetSeconds: () -> Int = { 0 },
    private val storageLock: Any = Any(),
    private val readJournal: (Path) -> JournalContents = JournalReader::read
) {
    private val exportFailures = mutableMapOf<RunId, String>()

    private val fitSummaries = FitSummaryCache()
    private val journalSummaries = JournalSummaryCache(config, readJournal)

    /**
     * All finished runs, newest first. Open (recording or unrecovered) journals are excluded. FIT files are
     * read only for their summary and laps, and only when they changed since the last call. Journal
     * summaries also follow file stamps; no read, decode or replay holds the shared storage lock.
     */
    @Synchronized
    fun list(): List<RunHistoryEntry> {
        val entries = mutableListOf<RunHistoryEntry>()
        val seenRunIds = mutableSetOf<RunId>()
        val seenFitNames = mutableSetOf<String>()
        scanJournals(entries, seenRunIds, seenFitNames)
        scanExports(entries, seenRunIds, seenFitNames)
        return entries.sortedWith(
            compareByDescending<RunHistoryEntry> { it.startedAtMillis }
                .thenByDescending { it.runId.value }
        )
    }

    /** Looks up a single finished run by [runId], or null when absent or still open. */
    fun get(runId: RunId): RunHistoryEntry? = list().firstOrNull { it.runId == runId }

    /**
     * Exports (or re-verifies) the stopped journal of [runId] into [exports]. Never modifies or deletes
     * the journal (R3). [storageLock] is not held during the export itself (#172); a run deleted meanwhile
     * leaves no FIT file and gives [RetryExportResult.NotFound].
     */
    fun retryExport(runId: RunId): RetryExportResult {
        val lookup = synchronized(storageLock) { findJournal(journals, runId) }
        return when (lookup) {
            is JournalLookup.Open -> RetryExportResult.NotFound(runId)

            is JournalLookup.Stopped -> handOver(
                runId,
                lookup.path,
                exportJournal(runId, lookup.path)
            )

            JournalLookup.Absent -> synchronized(storageLock) {
                if (fitFile(runId).isRegularFile()) {
                    exportFailures.remove(runId)
                    RetryExportResult.AlreadySynced(runId)
                } else {
                    RetryExportResult.NotFound(runId)
                }
            }
        }
    }

    /** Records the outcome of an export done outside the lock, unless the run was deleted meanwhile. */
    private fun handOver(
        runId: RunId,
        journal: Path,
        result: RetryExportResult
    ): RetryExportResult = synchronized(storageLock) {
        if (journal.isRegularFile()) {
            if (result is RetryExportResult.Failed) {
                exportFailures[runId] = result.reason
            } else {
                exportFailures.remove(runId)
            }
            result
        } else {
            exportFailures.remove(runId)
            if (result is RetryExportResult.Exported && Files.deleteIfExists(result.fit)) {
                syncDirectory(exports)
            }
            RetryExportResult.NotFound(runId)
        }
    }

    /**
     * Deletes a finished run from the watch after explicit user confirmation. Refuses to delete an open
     * (recording or unrecovered) journal. Returns true when at least one file was removed.
     */
    fun delete(runId: RunId): Boolean = synchronized(storageLock) {
        val journalState = findJournal(journals, runId)
        if (journalState is JournalLookup.Open) return false

        var deleted = false
        if (journalState is JournalLookup.Stopped) {
            val journal = journalState.path
            Files.deleteIfExists(journal.resolveSibling(journal.name + FitOutbox.RESERVE_SUFFIX))
            deleted = Files.deleteIfExists(journal) || deleted
            syncDirectory(journals)
        }
        val fit = fitFile(runId)
        if (Files.deleteIfExists(fit)) {
            deleted = true
            if (Files.isDirectory(exports)) syncDirectory(exports)
        }
        exportFailures.remove(runId)
        deleted
    }

    private fun scanJournals(
        entries: MutableList<RunHistoryEntry>,
        seenRunIds: MutableSet<RunId>,
        seenFitNames: MutableSet<String>
    ) {
        val files =
            synchronized(storageLock) { listFiles(journals, "*${FitOutbox.JOURNAL_SUFFIX}") }
        journalSummaries.retain(files)
        files.forEach { file ->
            val stamp = stampOrNull(file) ?: return@forEach
            // Reading and rebuilding can take minutes on the watch. Neither holds storageLock (R6).
            val summary = journalSummaries[file, stamp] ?: return@forEach
            synchronized(storageLock) {
                // An ack/delete/calibration during the rebuild must not publish the stale summary.
                if (stampOrNull(file) == stamp) {
                    seenRunIds += summary.runId
                    seenFitNames += RunFiles.fitName(summary.runId.value)
                    summary.entry?.let { entries += withSyncState(it) }
                }
            }
        }
    }

    /** Called only for a journal whose stamp still matches, under storageLock. */
    private fun withSyncState(entry: RunHistoryEntry): RunHistoryEntry {
        if (entry.summary == null) return entry
        val fitExists = fitFile(entry.runId).isRegularFile()
        val failure = if (fitExists) {
            exportFailures.remove(entry.runId)
            null
        } else {
            exportFailures[entry.runId]
        }
        return entry.copy(
            syncState = when {
                fitExists -> RunSyncState.PENDING_SYNC
                failure != null -> RunSyncState.EXPORT_FAILED
                else -> RunSyncState.PENDING_EXPORT
            },
            problem = failure
        )
    }

    private fun scanExports(
        entries: MutableList<RunHistoryEntry>,
        seenRunIds: MutableSet<RunId>,
        seenFitNames: MutableSet<String>
    ) {
        val files = synchronized(storageLock) { listFiles(exports, "*$FIT_SUFFIX") }
        fitSummaries.retain(files)
        files.filter { it.name !in seenFitNames }
            .forEach { file ->
                val stamp = stampOrNull(file)
                val entry = entryFromExport(file, fitSummaries[file], seenRunIds)
                synchronized(storageLock) {
                    if (entry != null && stamp != null && stampOrNull(file) == stamp) {
                        exportFailures.remove(entry.runId)
                        entries += entry
                    }
                }
            }
    }

    private fun exportJournal(runId: RunId, journal: Path): RetryExportResult {
        val fit = fitFile(runId)
        return try {
            Files.createDirectories(exports)
            RetryExportResult.Exported(runId, exportOrVerify(journal, fit).fit)
        } catch (e: IOException) {
            RetryExportResult.Failed(runId, e.message ?: "I/O error")
        } catch (e: IllegalArgumentException) {
            RetryExportResult.Failed(runId, e.message ?: "Not exportable")
        } catch (e: ExportVerificationException) {
            RetryExportResult.Failed(
                runId,
                e.problems.firstOrNull() ?: "Export verification failed"
            )
        } catch (e: FitFormatException) {
            RetryExportResult.Failed(runId, e.message ?: "FIT format error")
        }
    }

    private fun exportOrVerify(journal: Path, fit: Path) = if (fit.isRegularFile()) {
        try {
            FitExporter.verifyExisting(journal, fit, config)
        } catch (@Suppress("SwallowedException") e: ExportVerificationException) {
            FitExporter.export(journal, fit, config, utcOffsetSeconds())
        } catch (@Suppress("SwallowedException") e: FitFormatException) {
            FitExporter.export(journal, fit, config, utcOffsetSeconds())
        }
    } else {
        FitExporter.export(journal, fit, config, utcOffsetSeconds())
    }

    private fun fitFile(runId: RunId): Path = exports.resolve(RunFiles.fitName(runId.value))
}

private const val FIT_SUFFIX = ".fit"

/** What identifies one version of a file: a rewrite or an atomic replacement changes at least one. */
private data class FileStamp(val size: Long, val modified: FileTime, val fileKey: Any?)

private class JournalSummary(val stamp: FileStamp, val runId: RunId, val entry: RunHistoryEntry?)

/** Keeps only immutable summaries, never a decoded journal or its samples. Owned by the list worker. */
private class JournalSummaryCache(
    private val config: EngineConfig,
    private val readJournal: (Path) -> JournalContents
) {
    private val byFile = mutableMapOf<Path, JournalSummary>()

    operator fun get(file: Path, stamp: FileStamp): JournalSummary? =
        byFile[file]?.takeIf { it.stamp == stamp }
            ?: readSummary(file, stamp)?.also { byFile[file] = it }

    fun retain(files: List<Path>) {
        byFile.keys.retainAll(files.toSet())
    }

    private fun readSummary(file: Path, stamp: FileStamp): JournalSummary? {
        val exported = FitExporter.cachedSummary(file, config)
        return if (exported != null) {
            val runId = checkNotNull(exported.run).id
            JournalSummary(stamp, runId, entryFromState(runId, exported))
        } else {
            val contents = try {
                readJournal(file)
            } catch (_: IOException) {
                null
            }
            contents?.runId?.let { runId ->
                JournalSummary(
                    stamp,
                    runId,
                    if (contents.isStopped) entryFromJournal(runId, contents, config) else null
                )
            }
        }
    }
}

private fun entryFromJournal(
    runId: RunId,
    contents: JournalContents,
    config: EngineConfig
): RunHistoryEntry {
    val rebuilt = try {
        RecordedRun.from(contents, config)
    } catch (e: IllegalArgumentException) {
        val started = (contents.records.firstOrNull() as? JournalRecord.RunStarted)
            ?.time?.wallClockMillis ?: 0L
        return RunHistoryEntry(
            runId = runId,
            startedAtMillis = started,
            syncState = RunSyncState.EXPORT_FAILED,
            summary = null,
            laps = emptyList(),
            problem = e.message ?: e.javaClass.simpleName
        )
    }
    return entryFromState(runId, rebuilt.state)
}

private fun entryFromState(runId: RunId, state: RunState) = RunHistoryEntry(
    runId = runId,
    startedAtMillis = checkNotNull(state.run).startedAt.wallClockMillis,
    syncState = RunSyncState.PENDING_EXPORT,
    summary = summaryFromTotals(state.totals),
    laps = state.laps.map(::lapFromTotals)
)

/** Summary decodes of the FIT files by name, reused while a file keeps the same stamp (#172). */
private class FitSummaryCache {
    private class Cached(val stamp: FileStamp, val activity: FitActivity?)

    private val byName = mutableMapOf<String, Cached>()

    /** The summary of [file], or null when it cannot be read or decoded. */
    operator fun get(file: Path): FitActivity? = stampOrNull(file)?.let { stamp ->
        val cached = byName[file.name]
        if (cached != null && cached.stamp == stamp) {
            cached.activity
        } else {
            decodeSummaryOrNull(file).also { byName[file.name] = Cached(stamp, it) }
        }
    }

    /** Forgets the files that are gone. */
    fun retain(files: List<Path>) {
        byName.keys.retainAll(files.map { it.name }.toSet())
    }
}

@Suppress("SwallowedException")
private fun stampOrNull(file: Path): FileStamp? = try {
    val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
    FileStamp(attributes.size(), attributes.lastModifiedTime(), attributes.fileKey())
} catch (e: IOException) {
    null
}

private sealed interface JournalLookup {
    data object Absent : JournalLookup
    data class Open(val path: Path) : JournalLookup
    data class Stopped(val path: Path) : JournalLookup
}

private fun findJournal(journals: Path, runId: RunId): JournalLookup {
    if (!Files.isDirectory(journals)) return JournalLookup.Absent
    val matches = listFiles(journals, "*${FitOutbox.JOURNAL_SUFFIX}").mapNotNull { file ->
        val contents = journalStatusOrNull(file)
        if (contents?.runId == runId) file to contents else null
    }
    val open = matches.firstOrNull { !it.second.isStopped }
    return when {
        open != null -> JournalLookup.Open(open.first)
        matches.isNotEmpty() -> JournalLookup.Stopped(matches.last().first)
        else -> JournalLookup.Absent
    }
}

private fun entryFromExport(
    file: Path,
    activity: FitActivity?,
    seenRunIds: MutableSet<RunId>
): RunHistoryEntry? {
    val session = activity?.session
    val runId = activity?.runId?.takeIf { it.isNotBlank() }?.let(::RunId)
        ?: RunId(file.name.removeSuffix(FIT_SUFFIX))
    return if (activity == null || session == null || !seenRunIds.add(runId)) {
        null
    } else {
        RunHistoryEntry(
            runId = runId,
            startedAtMillis = session.startMillis ?: activity.timeCreatedMillis ?: 0L,
            syncState = RunSyncState.SYNCED,
            summary = summaryFromFit(session),
            laps = activity.laps.mapIndexed(::lapFromFit)
        )
    }
}

private fun listFiles(directory: Path, glob: String): List<Path> = try {
    directory.listDirectoryEntries(glob).filter { it.isRegularFile() }.sortedBy { it.name }
} catch (@Suppress("SwallowedException") e: IOException) {
    emptyList()
}

@Suppress("SwallowedException")
private fun journalStatusOrNull(file: Path): JournalStatus? = try {
    JournalReader.status(file)
} catch (e: IOException) {
    null
}

@Suppress("SwallowedException")
private fun decodeSummaryOrNull(file: Path): FitActivity? = try {
    FitDecoder.decodeSummary(Files.readAllBytes(file))
} catch (e: IOException) {
    null
} catch (e: FitFormatException) {
    null
}
