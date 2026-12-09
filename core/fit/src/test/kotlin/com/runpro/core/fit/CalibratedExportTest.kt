package com.runpro.core.fit

import com.runpro.core.journal.JournalReader
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.ElevationSample
import com.runpro.core.model.LocationSample
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RunCalibration
import com.runpro.tools.replay.SyntheticTraces
import com.runpro.tools.replay.Trace
import com.runpro.tools.replay.TraceRecord
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * #219, ADR 0039: per-source factors and the post-run calibration reach the verified FIT file (R3): session, laps
 * and records carry the calibrated distance and speed, and a file that does not is never verified.
 */
class CalibratedExportTest {
    private fun indoor(calibration: DistanceCalibration = DistanceCalibration()) = WorkoutSettings(
        autoLapMeters = null,
        runSettings = RunSettings(runMode = RunMode.INDOOR, calibration = calibration)
    )

    private val commands = listOf(lap(600.0), stop(1200.0))

    @Test
    fun `the watch factor of an indoor run reaches every distance and speed of the FIT file`(
        @TempDir dir: Path
    ) {
        val plainJournal = dir.resolve("plain.journal")
        val journal = dir.resolve("calibrated.journal")
        recordJournal(treadmill(), commands, plainJournal, settings = indoor())
        recordJournal(
            treadmill(),
            commands,
            journal,
            settings = indoor(DistanceCalibration().with(SourceId.HEALTH_SERVICES, 1.05))
        )
        val plain = decode(FitExporter.export(plainJournal, dir.resolve("plain.fit")).fit)
        val calibrated = decode(FitExporter.export(journal, dir.resolve("calibrated.fit")).fit)

        val plainSession = assertNotNull(plain.session)
        val session = assertNotNull(calibrated.session)
        assertEquals(plainSession.distanceMeters!! * 1.05, session.distanceMeters!!, 0.05)
        assertEquals(
            plainSession.averageSpeedMetersPerSecond!! * 1.05,
            session.averageSpeedMetersPerSecond!!,
            0.002
        )
        plain.laps.zip(calibrated.laps).forEach { (before, after) ->
            assertEquals(before.distanceMeters!! * 1.05, after.distanceMeters!!, 0.05)
        }
        plain.records.zip(calibrated.records).forEach { (before, after) ->
            before.speedMetersPerSecond?.let {
                assertEquals(it * 1.05, after.speedMetersPerSecond!!, 0.002)
            }
        }
    }

    @Test
    fun `a calibrated run exports the treadmill's distance and an earlier file no longer verifies`(
        @TempDir dir: Path
    ) {
        val journal = dir.resolve("indoor.journal")
        recordJournal(treadmill(), commands, journal, settings = indoor())
        val recorded = RecordedRun.from(JournalReader.read(journal)).state.totals.distance
        val fit = dir.resolve("indoor.fit")
        // Exported before the runner calibrated (e.g. a sync pass at app start).
        FitExporter.export(journal, fit)
        val target = Distance(Math.round(recorded.meters * 1.04 / 10) * 10.0)

        val result = RunCalibration.calibrate(journal, target, DistanceCalibration())

        assertEquals(SourceId.HEALTH_SERVICES, result.source)
        assertFailsWith<ExportVerificationException> { FitExporter.verifyExisting(journal, fit) }
        assertFalse(Files.exists(fit))

        val export = FitExporter.export(journal, fit)
        val decoded = decode(export.fit)
        val session = assertNotNull(decoded.session)
        assertEquals(target.meters, session.distanceMeters!!, 0.05)
        assertEquals(target.meters, decoded.laps.sumOf { it.distanceMeters!! }, 0.1)
        assertEquals(target.meters, decoded.records.mapNotNull { it.distanceMeters }.last(), 0.05)
        assertEquals("TREADMILL", session.subSport)
    }

    @Test
    fun `a FIT file without the calibration is not verified`(@TempDir dir: Path) {
        val journal = dir.resolve("indoor.journal")
        recordJournal(treadmill(), commands, journal, settings = indoor())
        val uncalibrated = FitDecoder.decode(
            FitEncoder.encode(RecordedRun.from(JournalReader.read(journal)))
        )
        val recorded = uncalibrated.session!!.distanceMeters!!
        RunCalibration.calibrate(journal, Distance(recorded * 1.1), DistanceCalibration())
        val run = RecordedRun.from(JournalReader.read(journal))
        assertTrue(ExportVerifier.verify(run, FitDecoder.decode(FitEncoder.encode(run))).isVerified)

        val problems = ExportVerifier.verify(run, uncalibrated).problems
        assertTrue(
            problems.any {
                it.startsWith("session calibrated distance")
            },
            problems.toString()
        )
        assertTrue(problems.any { it.startsWith("session distance") }, problems.toString())
    }

    private fun decode(file: Path) = FitDecoder.decode(Files.readAllBytes(file))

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
