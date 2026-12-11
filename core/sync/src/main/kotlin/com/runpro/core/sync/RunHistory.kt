package com.runpro.core.sync

import com.runpro.core.fit.ExportVerificationException
import com.runpro.core.fit.FitExporter
import com.runpro.core.fit.FitFormatException
import com.runpro.core.journal.JournalContents
import com.runpro.core.journal.JournalReader
import com.runpro.core.model.Cadence
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.Pace
import com.runpro.core.model.RunId
import com.runpro.core.recording.EngineConfig
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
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
    private val journalStatuses = JournalStatusCache()

    /**
     * All finished runs, newest first. Open (recording or unrecovered) journals are excluded. FIT files are
     * read only for their summary and laps, and only when they changed since the last call. Journal
     * summaries also follow file stamps; no read, decode or replay holds the shared storage lock.
     */
    @Synchronized
    fun list(): List<RunHistoryEntry> = listAll(replayJournals = true)

    /**
     * Fast listing for the watch UI (#244): never decodes or replays unexported journals. Stopped journals
     * without a FIT file appear immediately as [RunSyncState.PENDING_EXPORT] (using cached or export-handoff
     * summaries when available), while exported and synced runs read their FIT summary cache.
     */
    @Synchronized
    fun listQuick(): List<RunHistoryEntry> = listAll(replayJournals = false)

    /**
     * Counts stopped journals that do not yet have a FIT export on disk, using only framed status checks
     * cached by file stamp (#244). Never holds [storageLock] during I/O and never replays journals (R6).
     */
    fun pendingExportCount(): Int {
        val files =
            synchronized(storageLock) { listFiles(journals, "*${FitOutbox.JOURNAL_SUFFIX}") }
        journalStatuses.retain(files)
        val seen = mutableSetOf<RunId>()
        var pending = 0
        files.forEach { file ->
            val stamp = stampOrNull(file) ?: return@forEach
            val status = journalStatuses[file, stamp] ?: return@forEach
            val runId = status.runId?.takeIf { status.isStopped } ?: return@forEach
            synchronized(storageLock) {
                val unchanged = stampOrNull(file) == stamp && seen.add(runId)
                val awaitingFit = !fitFile(exports, runId).isRegularFile() &&
                    runId !in exportFailures
                if (unchanged && awaitingFit) pending++
            }
        }
        return pending
    }

    private fun listAll(replayJournals: Boolean): List<RunHistoryEntry> {
        val entries = mutableListOf<RunHistoryEntry>()
        val seenRunIds = mutableSetOf<RunId>()
        val seenFitNames = mutableSetOf<String>()
        scanJournals(entries, seenRunIds, seenFitNames, replayJournals)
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
                exportJournal(exports, runId, lookup.path, config, utcOffsetSeconds())
            )

            JournalLookup.Absent -> synchronized(storageLock) {
                if (fitFile(exports, runId).isRegularFile()) {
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
        val fit = fitFile(exports, runId)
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
        seenFitNames: MutableSet<String>,
        replayJournals: Boolean
    ) {
        val files =
            synchronized(storageLock) { listFiles(journals, "*${FitOutbox.JOURNAL_SUFFIX}") }
        journalSummaries.retain(files)
        journalStatuses.retain(files)
        files.forEach { file ->
            val stamp = stampOrNull(file) ?: return@forEach
            val summary = if (replayJournals) {
                // Reading and rebuilding can take minutes on the watch. Neither holds storageLock (R6).
                journalSummaries[file, stamp]
            } else {
                journalSummaries.cachedOrExported(file, stamp)
            }
            if (summary != null) {
                synchronized(storageLock) {
                    // An ack/delete/calibration during the rebuild must not publish the stale summary.
                    if (stampOrNull(file) == stamp) {
                        seenRunIds += summary.runId
                        seenFitNames += RunFiles.fitName(summary.runId.value)
                        summary.entry?.let { entries += withSyncState(it) }
                    }
                }
            } else if (!replayJournals) {
                val status = journalStatuses[file, stamp] ?: return@forEach
                val runId = status.runId?.takeIf { status.isStopped } ?: return@forEach
                val fit = fitFile(exports, runId)
                val fitActivity = if (fit.isRegularFile()) fitSummaries[fit] else null
                synchronized(storageLock) {
                    if (stampOrNull(file) == stamp) {
                        seenRunIds += runId
                        seenFitNames += RunFiles.fitName(runId.value)
                        val fitExists = fit.isRegularFile()
                        val failure = currentFailure(exportFailures, runId, fitExists)
                        entries += quickJournalEntry(
                            runId,
                            status.startedAtMillis,
                            fitExists,
                            fitActivity,
                            failure
                        )
                    }
                }
            }
        }
    }

    /** Called only for a journal whose stamp still matches, under storageLock. */
    private fun withSyncState(entry: RunHistoryEntry): RunHistoryEntry {
        if (entry.summary == null) return entry
        val fitExists = fitFile(exports, entry.runId).isRegularFile()
        val failure = currentFailure(exportFailures, entry.runId, fitExists)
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
}

private fun currentFailure(
    exportFailures: MutableMap<RunId, String>,
    runId: RunId,
    fitExists: Boolean
): String? = if (fitExists) {
    exportFailures.remove(runId)
    null
} else {
    exportFailures[runId]
}

private fun exportJournal(
    exports: Path,
    runId: RunId,
    journal: Path,
    config: EngineConfig,
    utcOffsetSeconds: Int
): RetryExportResult {
    val fit = fitFile(exports, runId)
    return try {
        Files.createDirectories(exports)
        RetryExportResult.Exported(
            runId,
            exportOrVerify(journal, fit, config, utcOffsetSeconds).fit
        )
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

private fun exportOrVerify(journal: Path, fit: Path, config: EngineConfig, utcOffsetSeconds: Int) =
    if (fit.isRegularFile()) {
        try {
            FitExporter.verifyExisting(journal, fit, config)
        } catch (@Suppress("SwallowedException") e: ExportVerificationException) {
            FitExporter.export(journal, fit, config, utcOffsetSeconds)
        } catch (@Suppress("SwallowedException") e: FitFormatException) {
            FitExporter.export(journal, fit, config, utcOffsetSeconds)
        }
    } else {
        FitExporter.export(journal, fit, config, utcOffsetSeconds)
    }

private fun fitFile(exports: Path, runId: RunId): Path =
    exports.resolve(RunFiles.fitName(runId.value))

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

private fun listFiles(directory: Path, glob: String): List<Path> = try {
    directory.listDirectoryEntries(glob).filter { it.isRegularFile() }.sortedBy { it.name }
} catch (@Suppress("SwallowedException") e: IOException) {
    emptyList()
}
