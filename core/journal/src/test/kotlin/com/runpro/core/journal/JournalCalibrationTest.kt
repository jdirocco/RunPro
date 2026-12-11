package com.runpro.core.journal

import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.RunEvent
import com.runpro.core.model.StopReason
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** #219: the post-run calibration is one synced record after the stop; the closed prefix never changes (R3). */
class JournalCalibrationTest {
    private val calibration = JournalRecord.DistanceCalibrated(
        targetMeters = 5_230.0,
        factor = 1.046
    )

    @Test
    fun `a calibration round trips through the codec`() {
        assertEquals(calibration, JournalCodec.decode(JournalCodec.encode(calibration)))
    }

    @Test
    fun `a calibration needs a positive target and factor`() {
        assertFailsWith<IllegalArgumentException> { JournalRecord.DistanceCalibrated(0.0, 1.0) }
        assertFailsWith<IllegalArgumentException> { JournalRecord.DistanceCalibrated(100.0, 0.0) }
        assertFailsWith<IllegalArgumentException> {
            JournalRecord.DistanceCalibrated(Double.NaN, 1.0)
        }
    }

    @Test
    fun `it is appended after the stop and leaves the closed prefix byte for byte`(
        @TempDir dir: Path
    ) {
        val file = stoppedJournal(dir)
        val prefix = Files.readAllBytes(file)

        JournalWriter.appendAfterStop(file, calibration)

        val contents = JournalReader.read(file)
        assertEquals(JournalEnd.Clean, contents.end)
        assertEquals(calibration, contents.records.last())
        assertEquals(calibration, contents.distanceCalibration)
        assertTrue(contents.isStopped)
        assertEquals(
            JournalStatus(RUN_ID, isStopped = true, startedAtMillis = contents.startedAtMillis),
            JournalReader.status(file)
        )
        assertContentEquals(prefix, Files.readAllBytes(file).copyOf(prefix.size))
    }

    @Test
    fun `an uncalibrated journal has no calibration`(@TempDir dir: Path) {
        assertNull(JournalReader.read(stoppedJournal(dir)).distanceCalibration)
    }

    @Test
    fun `a cut tail after the stop is dropped, never the prefix`(@TempDir dir: Path) {
        val file = stoppedJournal(dir)
        val prefix = Files.readAllBytes(file)
        // A calibration cut off by a power loss.
        val cut = JournalFormat.frame(JournalCodec.encode(calibration)).copyOf(10)
        Files.write(file, cut, StandardOpenOption.APPEND)

        JournalWriter.appendAfterStop(file, calibration)

        val contents = JournalReader.read(file)
        assertEquals(JournalEnd.Clean, contents.end)
        assertEquals(calibration, contents.distanceCalibration)
        assertContentEquals(prefix, Files.readAllBytes(file).copyOf(prefix.size))
    }

    @Test
    fun `an unfinished, calibrated or unknown journal is refused unchanged`(@TempDir dir: Path) {
        val open = dir.resolve("open.journal")
        JournalWriter.create(open).use { it.append(started()) }
        val calibrated = stoppedJournal(dir, "calibrated.journal").also {
            JournalWriter.appendAfterStop(it, calibration)
        }
        val future = stoppedJournal(dir, "future.journal").also {
            Files.write(it, JournalFormat.frame(byteArrayOf(0x78, 0x01)), StandardOpenOption.APPEND)
        }
        for (file in listOf(open, calibrated, future)) {
            val before = Files.readAllBytes(file)
            assertFailsWith<IllegalArgumentException>(file.toString()) {
                JournalWriter.appendAfterStop(file, calibration)
            }
            assertContentEquals(before, Files.readAllBytes(file), file.toString())
        }
    }

    @Test
    fun `only a calibration can follow the stop`(@TempDir dir: Path) {
        val file = stoppedJournal(dir)
        val before = Files.readAllBytes(file)
        assertFailsWith<IllegalArgumentException> {
            JournalWriter.appendAfterStop(file, samples(hr(9, 150)))
        }
        assertContentEquals(before, Files.readAllBytes(file))
    }

    private fun stoppedJournal(dir: Path, name: String = "run.journal"): Path {
        val file = dir.resolve(name)
        JournalWriter.create(file).use {
            it.append(started())
            it.append(samples(DistanceSample(at(1), WATCH, Distance(5_000.0))))
            it.append(event(RunEvent.Stopped(at(2), StopReason.USER)))
        }
        return file
    }
}
