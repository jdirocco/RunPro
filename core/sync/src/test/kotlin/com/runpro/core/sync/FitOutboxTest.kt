package com.runpro.core.sync

import com.runpro.core.fit.FitDecoder
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.RunId
import com.runpro.core.recording.RunCalibration
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** R3 on the watch: a journal is deleted only when the phone acknowledged its verified FIT file. */
class FitOutboxTest {
    @Test
    fun `without a phone nothing is deleted and the verified runs wait`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val files = (1..3).map { writeStoppedRun(journals, it) }
        val before = files.map(Files::readAllBytes)

        val report = FitOutbox(journals, dir.resolve("exports")).sync { null }

        assertFalse(report.phoneReachable)
        assertEquals(3, report.waiting)
        assertTrue(report.needsRetry)
        files.zip(before).forEach { (file, bytes) ->
            assertContentEquals(bytes, Files.readAllBytes(file))
        }
        assertEquals(
            listOf("run-01.fit", "run-02.fit", "run-03.fit"),
            dir.resolve("exports").listDirectoryEntries().map { it.name }.sorted()
        )
    }

    @Test
    fun `a run still recording is neither sent nor deleted`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val open = writeOpenRun(journals, "running")
        val link = FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE }

        val report = FitOutbox(journals, dir.resolve("exports")).sync(link)

        assertTrue(open.exists())
        assertEquals(0, report.waiting)
        assertEquals(emptyList(), link.outcomes)
    }

    @Test
    fun `a refused file or an ack for other content keeps the journal`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val journal = writeStoppedRun(journals, 1)
        val outbox = FitOutbox(journals, dir.resolve("exports"))
        val refused = FitAck("run-01", "00".repeat(32), stored = false, reason = "disk full")
        val otherContent = FitAck("run-01", "ab".repeat(32), stored = true)
        val otherRun = FitAck("run-02", "00".repeat(32), stored = true)

        for (ack in listOf(refused, otherContent, otherRun)) {
            val report = outbox.sync { answering(ack) }
            assertTrue(journal.exists(), "deleted after $ack")
            assertEquals(1, report.waiting)
            assertEquals(1, report.problems.size, report.problems.toString())
        }
    }

    @Test
    fun `a FIT file changed after verification keeps the journal and is exported again`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val journal = writeStoppedRun(journals, 1)
        val exports = dir.resolve("exports")
        val inbox = FitInbox(dir.resolve("phone"))
        val outbox = FitOutbox(journals, exports)
        val damaging = FaultyLink(inbox) { Fault.NONE }
        damaging.afterPhone = {
            val fit = exports.resolve("run-01.fit")
            val bytes = Files.readAllBytes(fit)
            bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
            Files.write(fit, bytes)
        }

        val first = outbox.sync(damaging)
        val second = outbox.sync(FaultyLink(inbox) { Fault.NONE })

        assertEquals(emptyList(), first.delivered)
        assertTrue(first.problems.single().contains("changed after verification"))
        assertEquals(listOf("run-01"), second.delivered)
        assertFalse(journal.exists())
        // The rewritten file is the same content the phone already had: stored once.
        assertContentEquals(
            Files.readAllBytes(exports.resolve("run-01.fit")),
            Files.readAllBytes(inbox.stored().single())
        )
    }

    @Test
    fun `a run calibrated after its export keeps the journal and is sent again calibrated`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val journal = writeStoppedRun(journals, 1)
        val exports = dir.resolve("exports")
        val inbox = FitInbox(dir.resolve("phone"))
        val outbox = FitOutbox(journals, exports)
        val calibrating = FaultyLink(inbox) { Fault.NONE }
        // The runner taps "Calibrate and save" while the uncalibrated file is on its way (#219).
        calibrating.afterPhone = {
            RunCalibration.calibrate(journal, Distance(200.0), DistanceCalibration())
        }

        val first = outbox.sync(calibrating)

        assertEquals(emptyList(), first.delivered)
        assertTrue(journal.exists())
        assertTrue(first.needsRetry)
        assertTrue(first.problems.single().contains("journal changed"), first.problems.toString())

        val second = outbox.sync(FaultyLink(inbox) { Fault.NONE })

        assertEquals(listOf("run-01"), second.delivered)
        assertFalse(journal.exists())
        val stored = FitDecoder.decode(Files.readAllBytes(inbox.stored().single()))
        assertEquals(200.0, stored.session!!.distanceMeters!!, 0.05)
    }

    @Test
    fun `after a restart the earlier FIT file is reused, not written again`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        writeStoppedRun(journals, 1)
        val exports = dir.resolve("exports")
        FitOutbox(journals, exports, utcOffsetSeconds = { 0 }).sync { null }
        val firstFile = Files.readAllBytes(exports.resolve("run-01.fit"))
        val inbox = FitInbox(dir.resolve("phone"))

        // Another time zone after the restart would give another file (local timestamps).
        val report = FitOutbox(journals, exports, utcOffsetSeconds = { 7200 })
            .sync(FaultyLink(inbox) { Fault.NONE })

        assertEquals(listOf("run-01"), report.delivered)
        assertContentEquals(firstFile, Files.readAllBytes(inbox.stored().single()))
    }

    @Test
    fun `the storage reserve beside a delivered journal goes with it`(@TempDir dir: Path) {
        val journals = dir.resolve("journals").createDirectories()
        val journal = writeStoppedRun(journals, 1)
        val reserve = journals.resolve("${journal.name}.reserve")
        Files.write(reserve, ByteArray(16))

        FitOutbox(journals, dir.resolve("exports")).sync(
            FaultyLink(FitInbox(dir.resolve("phone"))) {
                Fault.NONE
            }
        )

        assertEquals(emptyList(), journals.listDirectoryEntries())
    }

    @Test
    fun `the storage lock is free while a run is exported, so history lists meanwhile`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports")
        writeStoppedRun(journals, 1)
        val lock = Any()
        val history = RunHistoryStore(journals, exports, storageLock = lock)
        var lockHeld: Boolean? = null
        var listed: List<RunHistoryEntry>? = null
        val outbox = FitOutbox(
            journals,
            exports,
            // Called by the encoder, in the middle of the export.
            utcOffsetSeconds = {
                lockHeld = Thread.holdsLock(lock)
                listed = CompletableFuture.supplyAsync { history.list() }.get(5, TimeUnit.SECONDS)
                0
            },
            storageLock = lock
        )

        val report = outbox.sync(FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE })

        assertEquals(false, lockHeld)
        assertEquals(listOf(RunSyncState.PENDING_EXPORT), listed?.map { it.syncState })
        assertEquals(listOf("run-01"), report.delivered)
    }

    @Test
    fun `a run deleted on the watch during its export is neither kept nor sent`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports")
        writeStoppedRun(journals, 1)
        writeStoppedRun(journals, 2)
        val lock = Any()
        val history = RunHistoryStore(journals, exports, storageLock = lock)
        var exporting = 0
        val outbox = FitOutbox(
            journals,
            exports,
            utcOffsetSeconds = {
                // The user confirms Delete on run 1 while the outbox exports it.
                if (++exporting == 1) {
                    CompletableFuture.supplyAsync { history.delete(RunId("run-01")) }
                        .get(5, TimeUnit.SECONDS)
                }
                0
            },
            storageLock = lock
        )
        val link = FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE }

        val report = outbox.sync(link)

        assertEquals(listOf("run-02"), report.delivered)
        assertEquals(0, report.waiting)
        assertEquals(listOf("run-02.fit"), exports.listDirectoryEntries().map { it.name })
        assertEquals(listOf("run-02"), history.list().map { it.runId.value })
    }

    @Test
    fun `onExported notifies once per verified export before phone delivery completes`(
        @TempDir dir: Path
    ) {
        val journals = dir.resolve("journals").createDirectories()
        val exports = dir.resolve("exports")
        writeStoppedRun(journals, 1)
        val exported = mutableListOf<RunId>()
        val seenBeforeDeliver = mutableListOf<RunId>()
        val outbox = FitOutbox(journals, exports, onExported = { exported += it })

        // First pass: phone unreachable, but FIT export completes and notifies before delivery.
        val first = outbox.sync {
            seenBeforeDeliver += exported
            null
        }
        assertEquals(1, first.waiting)
        assertEquals(listOf(RunId("run-01")), exported)
        assertEquals(listOf(RunId("run-01")), seenBeforeDeliver)

        // Second pass reuses the in-memory verified export: no duplicate export notification.
        val second = outbox.sync(FaultyLink(FitInbox(dir.resolve("phone"))) { Fault.NONE })
        assertEquals(listOf("run-01"), second.delivered)
        assertEquals(listOf(RunId("run-01")), exported)
    }

    /** A phone that reads the offer and answers [ack] whatever it received. */
    private fun answering(ack: FitAck): SyncChannel = object : SyncChannel {
        private val sent = ByteArrayOutputStream()
        override val output: OutputStream = sent
        override val input: InputStream by lazy {
            ByteArrayInputStream(
                ByteArrayOutputStream().also {
                    SyncProtocol.writeAck(it, ack)
                }.toByteArray()
            )
        }
        override fun close() = Unit
    }
}
