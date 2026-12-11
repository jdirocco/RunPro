package com.runpro.core.sync

import com.runpro.core.fit.FitDecoder
import com.runpro.core.fit.FitExporter
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Cadence
import com.runpro.core.model.CadenceSample
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.Elevation
import com.runpro.core.model.ElevationSample
import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.PauseReason
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.SourceId
import com.runpro.core.model.StopReason
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

class RunHistoryStoreTest {
    @Test
    fun `missing directories return an empty history list`(@TempDir dir: Path) {
        val store = RunHistoryStore(dir.resolve("journals"), dir.resolve("exports"))

        assertEquals(emptyList(), store.list())
    }

    @Test
    fun `runs are listed newest first with exact sync states`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val inbox = FitInbox(dir.resolve("phone"))
        val outbox = FitOutbox(journals, exports)

        // Run 3 (newest): exported and acknowledged by the phone -> SYNCED.
        writeStoppedRun(journals, run = 3)
        assertEquals(listOf("run-03"), outbox.sync(FaultyLink(inbox) { Fault.NONE }).delivered)

        // Run 2 (middle): exported, phone unreachable -> PENDING_SYNC.
        writeStoppedRun(journals, run = 2)
        assertEquals(1, outbox.sync { null }.waiting)

        // Run 1 (oldest): stopped journal not exported yet -> PENDING_EXPORT.
        writeStoppedRun(journals, run = 1)

        val entries = RunHistoryStore(journals, exports).list()

        assertEquals(listOf("run-03", "run-02", "run-01"), entries.map { it.runId.value })
        assertEquals(
            listOf(RunSyncState.SYNCED, RunSyncState.PENDING_SYNC, RunSyncState.PENDING_EXPORT),
            entries.map { it.syncState }
        )
        assertFalse(entries[0].canRetryExport)
        assertFalse(entries[0].isUnsynced)
        assertTrue(entries[1].canRetryExport)
        assertTrue(entries[1].isUnsynced)
        assertTrue(entries[2].canRetryExport)
        assertTrue(entries[2].isUnsynced)
    }

    @Test
    fun `open journal is excluded from history and cannot be exported or deleted`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val openFile = writeOpenRun(journals, "active-run")
        val before = Files.readAllBytes(openFile)
        val store = RunHistoryStore(journals, exports)

        assertEquals(emptyList(), store.list())
        assertIs<RetryExportResult.NotFound>(store.retryExport(RunId("active-run")))
        assertFalse(store.delete(RunId("active-run")))
        assertTrue(openFile.exists())
        assertContentEquals(before, Files.readAllBytes(openFile))
    }

    @Test
    fun `summary and laps match between unsynced journal and synced FIT file`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val runId = RunId("multi-lap")
        writeMultiLapRun(journals, runId)

        val store = RunHistoryStore(journals, exports)
        val beforeSync = store.list().single()
        assertEquals(RunSyncState.PENDING_EXPORT, beforeSync.syncState)
        assertEquals(2, beforeSync.laps.size)

        val inbox = FitInbox(dir.resolve("phone"))
        val report = FitOutbox(journals, exports).sync(FaultyLink(inbox) { Fault.NONE })
        assertEquals(listOf(runId.value), report.delivered)

        val afterSync = store.list().single()
        assertEquals(RunSyncState.SYNCED, afterSync.syncState)
        assertEquals(beforeSync.startedAtMillis / 1000L, afterSync.startedAtMillis / 1000L)

        val beforeSummary = assertNotNull(beforeSync.summary)
        val afterSummary = assertNotNull(afterSync.summary)
        assertEquals(beforeSummary.timer, afterSummary.timer)
        assertEquals(beforeSummary.elapsed, afterSummary.elapsed)
        assertTrue(abs(beforeSummary.distance.meters - afterSummary.distance.meters) < 0.5)
        assertEquals(beforeSummary.averageHeartRate, afterSummary.averageHeartRate)
        assertEquals(beforeSummary.maxHeartRate, afterSummary.maxHeartRate)
        assertNotNull(afterSummary.averagePace)
        assertNotNull(afterSummary.averageCadence)
        assertTrue(abs(beforeSummary.ascent.meters - afterSummary.ascent.meters) <= 1.0)
        assertTrue(abs(beforeSummary.descent.meters - afterSummary.descent.meters) <= 1.0)

        assertEquals(beforeSync.laps.size, afterSync.laps.size)
        beforeSync.laps.zip(afterSync.laps).forEach { (expected, actual) ->
            assertEquals(expected.index, actual.index)
            assertEquals(expected.timer, actual.timer)
            assertTrue(abs(expected.distance.meters - actual.distance.meters) < 0.5)
            assertEquals(expected.averageHeartRate, actual.averageHeartRate)
            assertEquals(expected.trigger, actual.trigger)
        }
    }

    @Test
    fun `retryExport writes verified FIT file, moves to PENDING_SYNC, and keeps journal`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        val before = Files.readAllBytes(journal)
        val store = RunHistoryStore(journals, exports)

        assertEquals(RunSyncState.PENDING_EXPORT, store.list().single().syncState)

        val result = store.retryExport(RunId("run-01"))
        val exported = assertIs<RetryExportResult.Exported>(result)
        assertTrue(exported.fit.exists())
        assertEquals("run-01", FitDecoder.decode(Files.readAllBytes(exported.fit)).runId)
        // R3: exporting never deletes the journal.
        assertTrue(journal.exists())
        assertContentEquals(before, Files.readAllBytes(journal))
        assertEquals(RunSyncState.PENDING_SYNC, store.list().single().syncState)
    }

    @Test
    fun `retryExport replaces a damaged FIT file while keeping the journal`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        val fit = exports.resolve("run-01.fit")
        Files.write(fit, byteArrayOf(1, 2, 3, 4))

        val store = RunHistoryStore(journals, exports)
        val result = store.retryExport(RunId("run-01"))

        val exported = assertIs<RetryExportResult.Exported>(result)
        assertEquals("run-01", FitDecoder.decode(Files.readAllBytes(exported.fit)).runId)
        assertTrue(journal.exists())
    }

    @Test
    fun `unexportable stopped journal appears as EXPORT_FAILED and stays untouched on retry`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRunWithUnknownRecord(journals, "future-run")
        val before = Files.readAllBytes(journal)
        val store = RunHistoryStore(journals, exports)

        val entry = store.list().single()
        assertEquals(RunId("future-run"), entry.runId)
        assertEquals(RunSyncState.EXPORT_FAILED, entry.syncState)
        assertNotNull(entry.problem)
        assertTrue(entry.canRetryExport)

        val retry = store.retryExport(RunId("future-run"))
        assertIs<RetryExportResult.Failed>(retry)
        assertTrue(journal.exists())
        assertContentEquals(before, Files.readAllBytes(journal))
    }

    @Test
    fun `retryExport returns AlreadySynced when only the FIT file remains`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        writeStoppedRun(journals, run = 1)
        FitOutbox(journals, exports).sync(FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE })

        val result = RunHistoryStore(journals, exports).retryExport(RunId("run-01"))

        assertIs<RetryExportResult.AlreadySynced>(result)
    }

    @Test
    fun `delete removes a synced run FIT file without touching other runs`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        writeStoppedRun(journals, run = 1)
        writeStoppedRun(journals, run = 2)
        FitOutbox(journals, exports).sync(FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE })

        val store = RunHistoryStore(journals, exports)
        assertTrue(store.delete(RunId("run-01")))
        assertFalse(exports.resolve("run-01.fit").exists())
        assertTrue(exports.resolve("run-02.fit").exists())
        assertEquals(listOf(RunId("run-02")), store.list().map { it.runId })
    }

    @Test
    fun `delete removes an unsynced run journal, reserve, and FIT export`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        val reserve = journals.resolve("${journal.fileName}.reserve")
        Files.write(reserve, ByteArray(16))
        writeStoppedRun(journals, run = 2)
        FitOutbox(journals, exports).sync { null }

        val store = RunHistoryStore(journals, exports)
        assertTrue(store.delete(RunId("run-01")))
        assertFalse(journal.exists())
        assertFalse(reserve.exists())
        assertFalse(exports.resolve("run-01.fit").exists())
        assertEquals(listOf(RunId("run-02")), store.list().map { it.runId })
    }

    @Test
    fun `corrupt FIT files and temporary artifacts are ignored while valid runs still list`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        writeStoppedRun(journals, run = 1)
        FitOutbox(journals, exports).sync(FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE })
        Files.write(exports.resolve("corrupt.fit"), byteArrayOf(0, 1, 2, 3))
        Files.write(exports.resolve("partial.fit.tmp"), byteArrayOf(9, 8, 7))
        Files.write(journals.resolve("orphan.journal.reserve"), ByteArray(8))
        Files.write(journals.resolve("bad.journal"), byteArrayOf(1, 2, 3))

        val entries = RunHistoryStore(journals, exports).list()

        assertEquals(listOf(RunId("run-01")), entries.map { it.runId })
        assertEquals(RunSyncState.SYNCED, entries.single().syncState)
    }

    @Test
    fun `a FIT file changed after it was listed is read again`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        writeStoppedRun(journals, run = 1)
        writeStoppedRun(journals, run = 2)
        FitOutbox(journals, exports).sync(FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE })
        val store = RunHistoryStore(journals, exports)
        assertEquals(listOf("run-02", "run-01"), store.list().map { it.runId.value })

        val fit = exports.resolve("run-01.fit")
        val bytes = Files.readAllBytes(fit)
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
        Files.write(fit, bytes)
        Files.setLastModifiedTime(
            fit,
            FileTime.fromMillis(Files.getLastModifiedTime(fit).toMillis() + 2_000)
        )

        assertEquals(listOf("run-02"), store.list().map { it.runId.value })
        Files.delete(exports.resolve("run-02.fit"))
        assertEquals(emptyList(), store.list())
    }

    @Test
    fun `retryExport does not hold the storage lock while it exports`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        val lock = Any()
        var lockHeld: Boolean? = null
        val store = RunHistoryStore(
            journals,
            exports,
            utcOffsetSeconds = {
                lockHeld = Thread.holdsLock(lock)
                0
            },
            storageLock = lock
        )

        assertIs<RetryExportResult.Exported>(store.retryExport(RunId("run-01")))
        assertEquals(false, lockHeld)
        assertTrue(journal.exists())
    }

    @Test
    fun `retryExport of a run deleted during the export leaves no FIT file`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        val store = RunHistoryStore(
            journals,
            exports,
            utcOffsetSeconds = {
                Files.delete(journal)
                0
            }
        )

        assertIs<RetryExportResult.NotFound>(store.retryExport(RunId("run-01")))
        assertFalse(exports.resolve("run-01.fit").exists())
        assertEquals(emptyList(), store.list())
    }

    @Test
    fun `run id needing a hashed filename transitions and deletes cleanly`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val runId = RunId("morning run / 1")
        val file = journals.resolve("hashed.journal")
        JournalWriter.create(file).use { writer ->
            writer.append(JournalRecord.RunStarted(runId, at(1, 0)))
            writer.append(
                JournalRecord.Samples(
                    listOf(
                        DistanceSample(at(1, 0), SourceId.HEALTH_SERVICES, Distance.ZERO),
                        DistanceSample(at(1, 30), SourceId.HEALTH_SERVICES, Distance(100.0))
                    )
                )
            )
            writer.append(JournalRecord.Event(RunEvent.Stopped(at(1, 30), StopReason.USER)))
        }

        val store = RunHistoryStore(journals, exports)
        assertEquals(RunSyncState.PENDING_EXPORT, store.list().single().syncState)

        assertIs<RetryExportResult.Exported>(store.retryExport(runId))
        assertEquals(RunSyncState.PENDING_SYNC, store.list().single().syncState)

        FitOutbox(journals, exports).sync(FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE })
        assertEquals(RunSyncState.SYNCED, store.list().single().syncState)

        assertTrue(store.delete(runId))
        assertEquals(emptyList(), store.list())
    }

    @Test
    fun `journal summaries are reused until the file stamp changes`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        var reads = 0
        val store = RunHistoryStore(journals, dir.resolve("exports"), readJournal = {
            reads++
            JournalReader.read(it)
        })
        val first = store.list()
        assertEquals(first, store.list())
        assertEquals(1, reads)

        Files.setLastModifiedTime(
            journal,
            FileTime.fromMillis(Files.getLastModifiedTime(journal).toMillis() + 2000)
        )
        assertEquals(first, store.list())
        assertEquals(2, reads)
        Files.delete(journal)
        assertTrue(store.list().isEmpty())
        writeStoppedRun(journals, run = 1)
        assertEquals(first, store.list())
        assertEquals(3, reads)
    }

    @Test
    fun `outbox can acknowledge a run while history reads its journal`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        val lock = Any()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val store = RunHistoryStore(journals, exports, storageLock = lock, readJournal = {
            assertFalse(Thread.holdsLock(lock))
            val contents = JournalReader.read(it)
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            contents
        })
        val listing = worker.submit<List<RunHistoryEntry>> { store.list() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val report = FitOutbox(journals, exports, storageLock = lock)
                .sync(FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE })
            assertEquals(listOf("run-01"), report.delivered)
            assertFalse(journal.exists())
        } finally {
            release.countDown()
            worker.shutdown()
        }
        // The stale PENDING_EXPORT summary must not survive the ack during replay.
        assertEquals(RunSyncState.SYNCED, listing.get(5, TimeUnit.SECONDS).single().syncState)
    }

    @Test
    fun `history reuses the export summary without another journal replay`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        val expected = RunHistoryStore(journals, exports).list().single()
        FitExporter.export(journal, exports.resolve("run-01.fit"))
        val store =
            RunHistoryStore(journals, exports, readJournal = { error("redundant journal replay") })
        assertEquals(expected.copy(syncState = RunSyncState.PENDING_SYNC), store.list().single())
    }

    @Test
    fun `post-run calibration invalidates cached export and history summaries`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        FitExporter.export(journal, exports.resolve("run-01.fit"))
        val store = RunHistoryStore(journals, exports)
        val before = assertNotNull(store.list().single().summary).distance.meters
        JournalWriter.appendAfterStop(journal, JournalRecord.DistanceCalibrated(before * 1.1, 1.1))
        assertEquals(
            before * 1.1,
            assertNotNull(store.list().single().summary).distance.meters,
            1e-6
        )
    }

    @Test
    fun `atomic replacement with equal size and mtime invalidates journal summary`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val journal = writeStoppedRun(journals, run = 1)
        val store = RunHistoryStore(journals, dir.resolve("exports"))
        assertEquals("run-01", store.list().single().runId.value)
        val modified = Files.getLastModifiedTime(journal)
        val replacement = writeStoppedRun(journals, run = 2, seconds = 67)
        assertEquals(Files.size(journal), Files.size(replacement))
        Files.setLastModifiedTime(replacement, modified)
        Files.move(replacement, journal, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        assertEquals("run-02", store.list().single().runId.value)
    }

    @Test
    fun `listQuick lists finalizing, pending-sync and synced runs without replaying journals`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val inbox = FitInbox(dir.resolve("phone"))
        val outbox = FitOutbox(journals, exports)

        // Run 1: synced (only FIT remains).
        writeStoppedRun(journals, run = 1)
        assertEquals(listOf("run-01"), outbox.sync(FaultyLink(inbox) { Fault.NONE }).delivered)

        // Run 2: exported, phone unreachable -> PENDING_SYNC.
        writeStoppedRun(journals, run = 2)
        assertEquals(1, outbox.sync { null }.waiting)

        // Run 3: stopped journal not yet exported -> PENDING_EXPORT.
        writeStoppedRun(journals, run = 3)

        // Open journal must stay hidden.
        writeOpenRun(journals, "open-run")

        val store = RunHistoryStore(
            journals,
            exports,
            readJournal = { error("listQuick must not decode or replay journals") }
        )
        val entries = store.listQuick()

        assertEquals(listOf("run-03", "run-02", "run-01"), entries.map { it.runId.value })
        assertEquals(
            listOf(RunSyncState.PENDING_EXPORT, RunSyncState.PENDING_SYNC, RunSyncState.SYNCED),
            entries.map { it.syncState }
        )
        assertEquals(at(3, 0).wallClockMillis, entries[0].startedAtMillis)
        assertEquals(null, entries[0].summary)
        assertEquals(emptyList(), entries[0].laps)
        assertNotNull(entries[1].summary)
        assertNotNull(entries[2].summary)
        assertEquals(1, store.pendingExportCount())
    }

    @Test
    fun `listQuick opens immediately while FitOutbox exports and upgrades once FIT is written`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val lock = Any()
        val inbox = FitInbox(dir.resolve("phone"))

        // Existing synced run.
        writeStoppedRun(journals, run = 1)
        assertEquals(
            listOf("run-01"),
            FitOutbox(journals, exports, storageLock = lock)
                .sync(FaultyLink(inbox) { Fault.NONE })
                .delivered
        )

        // New stopped run being exported in the background.
        writeStoppedRun(journals, run = 2)
        val exportStarted = CountDownLatch(1)
        val releaseExport = CountDownLatch(1)
        val exportedRun = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val outbox = FitOutbox(
            journals,
            exports,
            utcOffsetSeconds = {
                exportStarted.countDown()
                check(releaseExport.await(10, TimeUnit.SECONDS))
                0
            },
            storageLock = lock,
            onExported = { exportedRun.countDown() }
        )
        val store = RunHistoryStore(
            journals,
            exports,
            storageLock = lock,
            readJournal = { error("listQuick must not replay while exporting") }
        )

        val syncTask = worker.submit<FitOutbox.Report> { outbox.sync { null } }
        try {
            assertTrue(exportStarted.await(5, TimeUnit.SECONDS))
            val duringExport = store.listQuick()
            assertEquals(listOf("run-02", "run-01"), duringExport.map { it.runId.value })
            assertEquals(RunSyncState.PENDING_EXPORT, duringExport[0].syncState)
            assertEquals(null, duringExport[0].summary)
            assertEquals(RunSyncState.SYNCED, duringExport[1].syncState)
            assertEquals(1, store.pendingExportCount())

            releaseExport.countDown()
            assertTrue(exportedRun.await(5, TimeUnit.SECONDS))
            assertEquals(1, syncTask.get(5, TimeUnit.SECONDS).waiting)

            val afterExport = store.listQuick()
            assertEquals(RunSyncState.PENDING_SYNC, afterExport[0].syncState)
            assertNotNull(afterExport[0].summary)
            assertEquals(0, store.pendingExportCount())
        } finally {
            releaseExport.countDown()
            worker.shutdown()
        }
    }

    @Test
    fun `pendingExportCount ignores open, synced, pending-sync and corrupt files`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports").createDirectories()
        val lock = Any()
        val store = RunHistoryStore(
            journals,
            exports,
            storageLock = lock,
            readJournal = { error("pendingExportCount must not replay journals") }
        )

        assertEquals(0, store.pendingExportCount())
        writeOpenRun(journals, "open-run")
        Files.write(journals.resolve("corrupt.journal"), byteArrayOf(1, 2, 3))
        assertEquals(0, store.pendingExportCount())

        writeStoppedRun(journals, run = 1)
        writeStoppedRun(journals, run = 2)
        assertEquals(2, store.pendingExportCount())

        assertIs<RetryExportResult.Exported>(store.retryExport(RunId("run-01")))
        assertEquals(1, store.pendingExportCount())

        assertTrue(store.delete(RunId("run-02")))
        assertEquals(0, store.pendingExportCount())
    }

    private fun writeMultiLapRun(journals: Path, runId: RunId): Path {
        val file = journals.resolve("${runId.value}${FitOutbox.JOURNAL_SUFFIX}")
        JournalWriter.create(file).use { writer ->
            writer.append(JournalRecord.RunStarted(runId, at(1, 0)))
            for (s in 0..120) {
                if (s == 50) {
                    writer.append(
                        JournalRecord.Event(RunEvent.Paused(at(1, 50), PauseReason.MANUAL))
                    )
                }
                if (s == 60) {
                    writer.append(JournalRecord.Event(RunEvent.Resumed(at(1, 60))))
                }
                if (s == 70) {
                    writer.append(
                        JournalRecord.Event(RunEvent.LapMarked(at(1, 70), LapTrigger.MANUAL))
                    )
                }
                val active = when {
                    s < 50 -> s
                    s < 60 -> 50
                    else -> s - 10
                }
                val elevation = if (active <= 55) {
                    100.0 + active * 0.4
                } else {
                    122.0 - (active - 55) * 0.3
                }
                writer.append(
                    JournalRecord.Samples(
                        listOf(
                            HeartRateSample(
                                at(1, s),
                                SourceId.HEALTH_SERVICES,
                                HeartRate(140 + (s % 15))
                            ),
                            CadenceSample(
                                at(1, s),
                                SourceId.HEALTH_SERVICES,
                                Cadence(172.0)
                            ),
                            DistanceSample(
                                at(1, s),
                                SourceId.HEALTH_SERVICES,
                                Distance(active * 3.2)
                            ),
                            ElevationSample(
                                at(1, s),
                                SourceId.HEALTH_SERVICES,
                                Elevation(elevation)
                            )
                        )
                    )
                )
            }
            writer.append(JournalRecord.Event(RunEvent.Stopped(at(1, 120), StopReason.USER)))
        }
        return file
    }

    private fun writeStoppedRunWithUnknownRecord(journals: Path, id: String): Path {
        val file = journals.resolve("$id${FitOutbox.JOURNAL_SUFFIX}")
        JournalWriter.create(file).use { writer ->
            writer.append(JournalRecord.RunStarted(RunId(id), at(1, 0)))
            writer.append(JournalRecord.Event(RunEvent.Stopped(at(1, 10), StopReason.USER)))
        }
        val raw = Files.readAllBytes(file)
        // Header is 8 bytes ("RPJN" + int32 version); first record length is at offset 8.
        val firstRecordLen = ByteBuffer.wrap(raw, 8, 4).int
        val split = 8 + 8 + firstRecordLen
        // Intact framed record with an unknown protobuf field number (simulating a newer writer).
        val unknownPayload = byteArrayOf(0x78, 0x01)
        val crc = CRC32().apply { update(unknownPayload) }.value.toInt()
        val unknown = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).apply {
                writeInt(unknownPayload.size)
                writeInt(crc)
                write(unknownPayload)
            }
        }.toByteArray()
        Files.write(file, raw.copyOfRange(0, split) + unknown + raw.copyOfRange(split, raw.size))
        return file
    }
}
