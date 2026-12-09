package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.Speed
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.WorkoutSettings
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** #219 (ADR 0039): per-source factors at recording time and the post-run correction of a stopped run. */
class DistanceCalibrationRecordingTest {
    private val factors = DistanceCalibration().with(FOOTPOD, 0.9).with(WATCH, 1.1)

    private fun settings(mode: RunMode, calibration: DistanceCalibration = factors) =
        WorkoutSettings(runSettings = RunSettings(runMode = mode, calibration = calibration))

    /** Footpod 0-1 s, the watch 4-7 s after the footpod went stale, the footpod again 8-9 s (R5 switches). */
    private val switchingRun = listOf(
        dist(0, 1000.0, FOOTPOD),
        dist(1, 1003.0, FOOTPOD),
        dist(4, 5000.0),
        tick(6),
        dist(6, 5006.0),
        dist(7, 5009.0),
        dist(8, 2000.0, FOOTPOD),
        dist(9, 2003.0, FOOTPOD)
    )

    private fun calibratedMachine(mode: RunMode, calibration: DistanceCalibration = factors) =
        machine().also {
            it.feed(
                EngineInput.ConfigureWorkout(settings(mode, calibration)),
                prepare(-1),
                start(0)
            )
        }

    @Test
    fun `each segment counts with the factor of the source that measured it`() {
        val indoor = calibratedMachine(RunMode.INDOOR).feed(switchingRun)
        // 3 m x 0.9 + 9 m x 1.1 + 3 m x 0.9, no jump at either switch.
        assertEquals(15.3, indoor.totals.distance.meters, 1e-9)
        val switches = indoor.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
            .filter { it.metric == Metric.DISTANCE }
        assertEquals(
            listOf(null to FOOTPOD, FOOTPOD to WATCH, WATCH to FOOTPOD),
            switches.map {
                it.from to
                    it.to
            }
        )
    }

    @Test
    fun `outdoors the watch distance is not calibrated, a footpod still is`() {
        val outdoor = calibratedMachine(RunMode.OUTDOOR).feed(switchingRun)
        assertEquals(14.4, outdoor.totals.distance.meters, 1e-9)
    }

    @Test
    fun `without factors nothing changes`() {
        val plain = calibratedMachine(RunMode.INDOOR, DistanceCalibration()).feed(switchingRun)
        assertEquals(runningMachine().feed(switchingRun).totals, plain.totals)
    }

    @Test
    fun `speed is shown and averaged with the factor of its source`() {
        val state = calibratedMachine(RunMode.INDOOR).feed(
            speed(1, 3.0),
            speed(2, 3.0),
            tick(3)
        )
        assertEquals(3.3, state.current.speed!!.metersPerSecond, 1e-9)
        assertEquals(3.3, state.totals.statistics.getValue(Metric.SPEED).max!!, 1e-9)
        val footpod = calibratedMachine(RunMode.INDOOR).feed(speed(1, 4.0, FOOTPOD))
        assertEquals(3.6, footpod.current.speed!!.metersPerSecond, 1e-9)
    }

    @Test
    fun `the journal keeps raw samples and a rebuild or a recovery applies the snapshotted factors`(
        @TempDir dir: Path
    ) {
        val file = dir.resolve("indoor.journal")
        val inputs = listOf(
            EngineInput.ConfigureWorkout(settings(RunMode.INDOOR)),
            prepare(-1),
            start(0)
        ) + switchingRun + speed(9, 3.0)
        RecordingSession(runIds = {
            RunId("run-1")
        }, journal = JournalWriter.create(file)).use { live ->
            // No stop: the recovered run continues from the same calibrated totals (R2).
            inputs.forEach(live::handle)
        }
        val journaled = JournalReader.read(file).records.filterIsInstance<JournalRecord.Samples>()
            .flatMap { it.samples }
        assertTrue(journaled.contains(DistanceSample(TestTime.at(9), FOOTPOD, Distance(2003.0))))
        assertTrue(journaled.contains(SpeedSample(TestTime.at(9), WATCH, Speed(3.0))))

        val recovered = JournalRecovery.restore(file, RecoveryMode.SAVE)
        assertEquals(15.3, recovered.state.totals.distance.meters, 1e-9)
        val rebuilt = RecordedRun.from(JournalReader.read(file))
        assertEquals(15.3, rebuilt.state.totals.distance.meters, 1e-9)
        // The export sees the speed the runner saw.
        val speeds = rebuilt.samples.mapNotNull { it.sample as? SpeedSample }
        assertEquals(
            listOf(3.3),
            speeds.map { it.speed.metersPerSecond }.map {
                Math.round(it * 1e9) /
                    1e9
            }
        )
    }

    @Test
    fun `a post-run calibration scales distances, laps and speeds of the rebuilt run`(
        @TempDir dir: Path
    ) {
        val file = indoorRun(dir)
        val plain = RecordedRun.from(JournalReader.read(file))
        assertEquals(1000.0, plain.state.totals.distance.meters, 1e-9)
        JournalWriter.appendAfterStop(file, JournalRecord.DistanceCalibrated(1050.0, 1.05))

        val calibrated = RecordedRun.from(JournalReader.read(file))
        assertEquals(1050.0, calibrated.state.totals.distance.meters, 1e-9)
        assertEquals(
            plain.state.laps.map { it.totals.distance.meters * 1.05 },
            calibrated.state.laps.map { it.totals.distance.meters }
        )
        assertEquals(
            plain.state.totals.averageSpeed!!.metersPerSecond * 1.05,
            calibrated.state.totals.averageSpeed!!.metersPerSecond,
            1e-9
        )
        assertEquals(
            plain.samples.map { it.distance.meters * 1.05 },
            calibrated.samples.map { it.distance.meters }
        )
        val speeds = { run: RecordedRun ->
            run.samples.mapNotNull { (it.sample as? SpeedSample)?.speed?.metersPerSecond }
        }
        assertEquals(speeds(plain).map { it * 1.05 }, speeds(calibrated))
        assertEquals(plain.state.run, calibrated.state.run)
        assertEquals(plain.state.totals.timer, calibrated.state.totals.timer)
    }

    @Test
    fun `calibrating a stopped run appends the record and corrects the dominant source`(
        @TempDir dir: Path
    ) {
        val file = indoorRun(dir, DistanceCalibration().with(WATCH, 1.1))
        val prefix = Files.readAllBytes(file)
        val saved = DistanceCalibration().with(WATCH, 1.1).with(FOOTPOD, 0.95)

        val result = RunCalibration.calibrate(file, Distance(1050.0), saved)

        assertEquals(1050.0, result.record.targetMeters)
        assertEquals(1.05, result.record.factor, 1e-9)
        assertEquals(WATCH, result.source)
        // 1.1 used by the run x 1.05 measured short = 1.155; the footpod keeps its own.
        assertEquals(1.155, result.calibration.factorOf(WATCH))
        assertEquals(0.95, result.calibration.factorOf(FOOTPOD))
        val contents = JournalReader.read(file)
        assertEquals(result.record, contents.distanceCalibration)
        assertContentEquals(prefix, Files.readAllBytes(file).copyOf(prefix.size))
        assertEquals(1050.0, RecordedRun.from(contents).state.totals.distance.meters, 1e-9)
        // Only once.
        assertFailsWith<IllegalArgumentException> {
            RunCalibration.calibrate(file, Distance(1000.0), saved)
        }
    }

    @Test
    fun `an implausible target is refused and leaves the journal unchanged`(@TempDir dir: Path) {
        val file = indoorRun(dir)
        val before = Files.readAllBytes(file)
        for (target in listOf(400.0, 1600.0, 0.0)) {
            assertFailsWith<IllegalArgumentException>("$target") {
                RunCalibration.calibrate(file, Distance(target), DistanceCalibration())
            }
        }
        assertContentEquals(before, Files.readAllBytes(file))
        assertNull(JournalReader.read(file).distanceCalibration)
    }

    @Test
    fun `only a saved indoor run of at least 500 m can be calibrated`(@TempDir dir: Path) {
        fun stopped(mode: RunMode, meters: Double): RunState {
            val session = RecordingSession(
                runIds = { RunId("run-$mode-$meters") },
                journal = JournalWriter.create(dir.resolve("$mode-$meters.journal"))
            )
            session.use {
                listOf(
                    EngineInput.ConfigureWorkout(settings(mode, DistanceCalibration())),
                    EngineInput.Resources(TestTime.at(-1), 80, 1_000_000_000L),
                    prepare(-1),
                    start(0),
                    dist(0, 0.0),
                    dist(100, meters),
                    stop(101)
                ).forEach(it::handle)
            }
            return session.state
        }
        assertTrue(RunCalibration.canCalibrate(stopped(RunMode.INDOOR, 500.0)))
        assertFalse(RunCalibration.canCalibrate(stopped(RunMode.INDOOR, 499.0)))
        assertFalse(RunCalibration.canCalibrate(stopped(RunMode.OUTDOOR, 5000.0)))
        assertFalse(
            RunCalibration.canCalibrate(runningMachine().feed(dist(0, 0.0), dist(100, 800.0)))
        )
    }

    /** A stopped indoor run of 1000 m on the watch (after [calibration]) with a lap at 500 m. */
    private fun indoorRun(
        dir: Path,
        calibration: DistanceCalibration = DistanceCalibration()
    ): Path {
        val file = dir.resolve("run.journal")
        val factor = calibration.activeFactor(WATCH, RunMode.INDOOR)
        RecordingSession(runIds = {
            RunId("run-1")
        }, journal = JournalWriter.create(file)).use { live ->
            val inputs = mutableListOf(
                EngineInput.ConfigureWorkout(settings(RunMode.INDOOR, calibration)),
                EngineInput.Resources(TestTime.at(-1), 80, 1_000_000_000L),
                prepare(-1),
                start(0)
            )
            for (s in 0..200) {
                inputs += dist(s, 5.0 * s / factor)
                inputs += speed(s, 5.0 / factor)
                if (s == 100) inputs += lap(s)
            }
            inputs += stop(201)
            inputs.forEach(live::handle)
        }
        return file
    }
}
