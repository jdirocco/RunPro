package com.runpro.core.recording

import com.runpro.core.journal.JournalReadCancelledException
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.RunId
import com.runpro.core.model.SourceId
import com.runpro.core.recording.TestTime.at
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** #250: the recovery screen shows real restore progress and a time estimate without slowing the restore. */
class RecoveryProgressTest {
    @Test
    fun `restore reports one read and replay as rising sparse progress and recovers the same run`(
        @TempDir dir: Path
    ) {
        val file = longRun(dir.resolve("long.journal"))
        val plain = dir.resolve("plain.journal")
        Files.copy(file, plain)
        val reports = mutableListOf<Float>()
        val expected = JournalRecovery.restore(plain, RecoveryMode.RESUME_SAME_BOOT).use {
            it.state
        }
        JournalRecovery.restore(file, RecoveryMode.RESUME_SAME_BOOT, progress = {
            reports += it
        }).use {
            assertEquals(expected, it.state)
        }
        assertEquals(1f, reports.last())
        assertTrue(reports.any { it < 0.5f } && reports.any { it > 0.5f && it < 1f })
        reports.zipWithNext().forEach { (before, after) ->
            assertTrue(after >= before, "$before then $after")
        }
        // Sparse byte reads plus at most 50 replay updates and one synced completion.
        val maxReports = Files.size(plain) / JournalReader.PROGRESS_STEP_BYTES + 52
        assertTrue(reports.size <= maxReports, "${reports.size} reports")
    }

    @Test
    fun `cancelling restore mid-read or mid-replay leaves the journal unchanged`(
        @TempDir dir: Path
    ) {
        val file = longRun(dir.resolve("cancel.journal"))
        val original = Files.readAllBytes(file)

        // Cancel during pass 1 (JournalReader.read)
        val cancelPass1 = AtomicBoolean(false)
        assertFailsWith<JournalReadCancelledException> {
            JournalRecovery.restore(
                file,
                RecoveryMode.SAVE,
                progress = { if (it > 0.1f) cancelPass1.set(true) },
                cancelled = cancelPass1::get
            )
        }
        assertContentEquals(original, Files.readAllBytes(file))

        // Cancel while replaying the decoded history before opening the continuation
        val cancelPass2 = AtomicBoolean(false)
        assertFailsWith<JournalReadCancelledException> {
            JournalRecovery.restore(
                file,
                RecoveryMode.SAVE,
                progress = { if (it > 0.6f) cancelPass2.set(true) },
                cancelled = cancelPass2::get
            )
        }
        assertContentEquals(original, Files.readAllBytes(file))
    }

    @Test
    fun `SAVE reaches full progress only after the retained stop is durable`(@TempDir dir: Path) {
        val file = longRun(dir.resolve("saved.journal"))
        val before = Files.readAllBytes(file)
        var completed = false
        JournalRecovery.restore(file, RecoveryMode.SAVE, progress = { fraction ->
            if (fraction == 1f) {
                assertTrue(JournalReader.read(file).isStopped)
                completed = true
            }
        }).use { assertTrue(it.state.journalSaved) }
        assertTrue(completed)
        assertContentEquals(before, Files.readAllBytes(file).copyOf(before.size))
    }

    @Test
    fun `the first estimate follows the journal size, then the measured pace`() {
        val bytes = 2_600_000L
        assertEquals(130, RecoveryEstimate.totalSeconds(bytes))
        assertEquals(0, RecoveryEstimate.totalSeconds(0))
        assertEquals(1, RecoveryEstimate.totalSeconds(1))
        assertEquals(130, RecoveryEstimate.remainingSeconds(bytes, 0f, 0))
        // Too little done to measure: the size estimate, shrinking with progress.
        assertEquals(65, RecoveryEstimate.remainingSeconds(bytes, 0.5f, 1_000))
        assertEquals(128, RecoveryEstimate.remainingSeconds(bytes, 0.02f, 10_000))
        // A quarter in 60 s: three quarters left take 180 s, whatever the size said.
        assertEquals(180, RecoveryEstimate.remainingSeconds(bytes, 0.25f, 60_000))
        assertEquals(0, RecoveryEstimate.remainingSeconds(bytes, 1f, 120_000))
    }

    private fun longRun(file: Path): Path {
        JournalWriter.create(file).use {
            it.append(JournalRecord.RunStarted(RunId("long"), at(0)))
            for (second in 1..7_200) {
                val sample = HeartRateSample(at(second), SourceId.HEALTH_SERVICES, HeartRate(140))
                it.append(JournalRecord.Samples(listOf(sample)))
                if (second % 5 == 0) it.append(JournalRecord.Checkpoint(at(second)))
            }
        }
        return file
    }
}
