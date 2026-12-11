package com.runpro.core.sync

import com.runpro.core.fit.FitActivity
import com.runpro.core.fit.FitDecoder
import com.runpro.core.fit.FitExporter
import com.runpro.core.fit.FitFormatException
import com.runpro.core.journal.JournalContents
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalStatus
import com.runpro.core.model.RunId
import com.runpro.core.recording.EngineConfig
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RunState
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlin.io.path.name

internal const val FIT_SUFFIX = ".fit"

/** What identifies one version of a file: a rewrite or an atomic replacement changes at least one. */
internal data class FileStamp(val size: Long, val modified: FileTime, val fileKey: Any?)

internal class JournalSummary(val stamp: FileStamp, val runId: RunId, val entry: RunHistoryEntry?)

/** Keeps only immutable summaries, never a decoded journal or its samples. Owned by the list worker. */
internal class JournalSummaryCache(
    private val config: EngineConfig,
    private val readJournal: (Path) -> JournalContents
) {
    private val byFile = mutableMapOf<Path, JournalSummary>()

    operator fun get(file: Path, stamp: FileStamp): JournalSummary? =
        cachedOrExported(file, stamp) ?: readJournalSummary(file, stamp)?.also { byFile[file] = it }

    /** Reuses a previously built summary or [FitExporter]'s latest verified export without replaying. */
    fun cachedOrExported(file: Path, stamp: FileStamp): JournalSummary? =
        byFile[file]?.takeIf { it.stamp == stamp }
            ?: FitExporter.cachedSummary(file, config)?.let { exported ->
                val runId = checkNotNull(exported.run).id
                JournalSummary(stamp, runId, entryFromState(runId, exported)).also {
                    byFile[file] = it
                }
            }

    fun retain(files: List<Path>) {
        byFile.keys.retainAll(files.toSet())
    }

    private fun readJournalSummary(file: Path, stamp: FileStamp): JournalSummary? {
        val contents = try {
            readJournal(file)
        } catch (_: IOException) {
            null
        }
        return contents?.runId?.let { runId ->
            JournalSummary(
                stamp,
                runId,
                if (contents.isStopped) entryFromJournal(runId, contents, config) else null
            )
        }
    }
}

/** Framed [JournalReader.status] results cached by file stamp; I/O runs outside its lock (#244). */
internal class JournalStatusCache {
    private class Cached(val stamp: FileStamp, val status: JournalStatus?)

    private val byFile = mutableMapOf<Path, Cached>()

    operator fun get(file: Path, stamp: FileStamp): JournalStatus? {
        val hit = synchronized(this) { byFile[file]?.takeIf { it.stamp == stamp } }
        if (hit != null) return hit.status
        val status = journalStatusOrNull(file)
        synchronized(this) { byFile[file] = Cached(stamp, status) }
        return status
    }

    @Synchronized
    fun retain(files: List<Path>) {
        byFile.keys.retainAll(files.toSet())
    }
}

/** Summary decodes of the FIT files by name, reused while a file keeps the same stamp (#172). */
internal class FitSummaryCache {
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

internal fun quickJournalEntry(
    runId: RunId,
    startedAtMillis: Long?,
    fitExists: Boolean,
    fitActivity: FitActivity?,
    failure: String?
): RunHistoryEntry {
    val session = if (fitExists) fitActivity?.session else null
    val summary = session?.let(::summaryFromFit)
    val laps = if (session != null && fitActivity != null) {
        fitActivity.laps.mapIndexed(::lapFromFit)
    } else {
        emptyList()
    }
    val started = startedAtMillis
        ?: session?.startMillis
        ?: fitActivity?.timeCreatedMillis
        ?: 0L
    return RunHistoryEntry(
        runId = runId,
        startedAtMillis = started,
        syncState = when {
            fitExists -> RunSyncState.PENDING_SYNC
            failure != null -> RunSyncState.EXPORT_FAILED
            else -> RunSyncState.PENDING_EXPORT
        },
        summary = summary,
        laps = laps,
        problem = failure
    )
}

internal fun entryFromJournal(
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

internal fun entryFromState(runId: RunId, state: RunState) = RunHistoryEntry(
    runId = runId,
    startedAtMillis = checkNotNull(state.run).startedAt.wallClockMillis,
    syncState = RunSyncState.PENDING_EXPORT,
    summary = summaryFromTotals(state.totals),
    laps = state.laps.map(::lapFromTotals)
)

internal fun entryFromExport(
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

@Suppress("SwallowedException")
internal fun stampOrNull(file: Path): FileStamp? = try {
    val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
    FileStamp(attributes.size(), attributes.lastModifiedTime(), attributes.fileKey())
} catch (e: IOException) {
    null
}

@Suppress("SwallowedException")
internal fun journalStatusOrNull(file: Path): JournalStatus? = try {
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
