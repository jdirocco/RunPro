package com.runpro.core.fit

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.ElevationSample
import com.runpro.core.model.LocationSample
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.JournalRecovery
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RecoveryMode
import com.runpro.tools.replay.SyntheticTraces
import com.runpro.tools.replay.Trace
import com.runpro.tools.replay.TraceRecord
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * Indoor (treadmill) runs, #218 and ADR 0037: the mode is snapshotted in the journal, survives crash recovery
 * (R2), and the verified FIT file (R3) says `running / treadmill` with no position.
 */
class IndoorExportTest {
    private val indoor = WorkoutSettings(
        autoLapMeters = null,
        runSettings = RunSettings(runMode = RunMode.INDOOR)
    )

    @Test
    fun `an indoor run exports a verified treadmill FIT file without coordinates`(
        @TempDir dir: Path
    ) {
        val journal = dir.resolve("indoor.journal")
        recordJournal(treadmill(), listOf(lap(600.0), stop(1200.0)), journal, settings = indoor)

        val start = JournalReader.read(journal).records.first() as JournalRecord.RunStarted
        assertEquals(RunMode.INDOOR, start.workout?.runSettings?.runMode)
        val export = FitExporter.export(journal, dir.resolve("indoor.fit"))
        val fit = FitDecoder.decode(Files.readAllBytes(export.fit))

        val session = assertNotNull(fit.session)
        assertEquals("RUNNING", session.sport)
        assertEquals("TREADMILL", session.subSport)
        assertTrue(fit.laps.all { it.subSport == "TREADMILL" })
        assertTrue(fit.records.isNotEmpty())
        assertTrue(fit.records.all { it.latitude == null && it.longitude == null })
        assertTrue(fit.records.any { it.distanceMeters != null })
        assertTrue(fit.isTreadmill)
        assertEquals(
            RecordedRun.from(JournalReader.read(journal)).state.totals.distance.meters,
            session.distanceMeters!!,
            0.05
        )
    }

    @Test
    fun `a FIT file that hides the treadmill is not verified`(@TempDir dir: Path) {
        val journal = dir.resolve("indoor.journal")
        recordJournal(treadmill(), listOf(lap(300.0), stop(600.0)), journal, settings = indoor)
        val run = RecordedRun.from(JournalReader.read(journal))
        val fit = FitDecoder.decode(FitEncoder.encode(run))
        assertTrue(ExportVerifier.verify(run, fit).isVerified)

        val outdoor = fit.copy(
            session = fit.session?.copy(subSport = "GENERIC"),
            laps = fit.laps.map { it.copy(subSport = null) }
        )
        val problems = ExportVerifier.verify(run, outdoor).problems
        assertTrue(problems.any { it.startsWith("session sub sport") }, problems.toString())
        assertTrue(problems.any { it.startsWith("lap 0 sub sport") }, problems.toString())
    }

    @Test
    fun `an outdoor run stays generic running`(@TempDir dir: Path) {
        val journal = dir.resolve("outdoor.journal")
        recordJournal(SyntheticTraces.easyRun(), listOf(stop(300.0)), journal)

        val export = FitExporter.export(journal, dir.resolve("outdoor.fit"))
        val fit = FitDecoder.decode(Files.readAllBytes(export.fit))

        assertEquals("GENERIC", fit.session?.subSport)
        assertTrue(!fit.isTreadmill)
        assertTrue(fit.records.any { it.latitude != null })
    }

    @Test
    fun `a crashed indoor run is restored as indoor and still exports as treadmill`(
        @TempDir dir: Path
    ) {
        val full = dir.resolve("full.journal")
        recordJournal(treadmill(), listOf(stop(1200.0)), full, settings = indoor)
        val contents = JournalReader.read(full)
        val journal = dir.resolve("crash.journal")
        // The process died before the stop was written.
        JournalWriter.create(journal).use { writer ->
            contents.records.dropLast(1).forEach(writer::append)
        }

        JournalRecovery.restore(journal, RecoveryMode.SAVE).use { session ->
            assertEquals(RunMode.INDOOR, session.state.workoutSettings.runSettings.runMode)
        }
        val fit = FitDecoder.decode(
            Files.readAllBytes(FitExporter.export(journal, dir.resolve("crash.fit")).fit)
        )
        assertEquals("TREADMILL", fit.session?.subSport)
    }

    /** The recorded easy run as a treadmill run: Health Services sends no location and no elevation. */
    private fun treadmill(): Trace = SyntheticTraces.easyRun().let { trace ->
        trace.copy(
            records = trace.records.filterNot {
                it is TraceRecord.SampleRecord &&
                    (it.sample is LocationSample || it.sample is ElevationSample)
            }
        )
    }
}
