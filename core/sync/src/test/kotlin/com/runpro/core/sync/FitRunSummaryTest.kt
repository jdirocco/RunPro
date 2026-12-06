package com.runpro.core.sync

import com.garmin.fit.BufferEncoder
import com.garmin.fit.DateTime
import com.garmin.fit.File
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.SessionMesg
import com.garmin.fit.Sport
import com.garmin.fit.WorkoutMesg
import com.runpro.core.fit.FitExporter
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.RunId
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingSession
import com.runpro.tools.replay.SyntheticTraces
import com.runpro.tools.replay.TraceRecord
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.Date
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

class FitRunSummaryTest {
    @Test
    fun `extracts start time, distance, duration, pace and HR from a real free-run FIT fixture`(
        @TempDir temp: Path
    ) {
        val fit = exportRealTrace(temp, "easy-run")

        val summary = FitRunSummaryExtractor.extract(fit)

        assertNotNull(summary.startedAtEpochMillis)
        assertNull(summary.workoutName)
        val distance = assertNotNull(summary.distance)
        val duration = assertNotNull(summary.duration)
        val pace = assertNotNull(summary.averagePace)
        val hr = assertNotNull(summary.averageHeartRate)
        assertTrue(distance.meters > 4_000.0, "expected >4 km, got ${distance.meters}")
        assertTrue(duration >= 1_700.seconds, "expected ~30 min, got $duration")
        assertTrue(pace.secondsPerKilometer in 200.0..450.0, "got ${pace.secondsPerKilometer}")
        assertTrue(hr.bpm in 120..190, "got ${hr.bpm}")
    }

    @Test
    fun `extracts structured workout name alongside session metrics from a real FIT fixture`(
        @TempDir temp: Path
    ) {
        val workout = StructuredWorkout(
            id = "threshold-6x3m",
            name = "Threshold 6x3m",
            items = listOf(
                WorkoutStep("Warm up", StepIntensity.WARMUP, StepEnd.Time(600)),
                WorkoutStep("Work", StepIntensity.ACTIVE, StepEnd.Time(180))
            )
        )
        val fit = exportRealTrace(
            temp,
            "threshold",
            settings = WorkoutSettings(structuredWorkout = workout)
        )

        val summary = FitRunSummaryExtractor.extract(fit)

        assertEquals("Threshold 6x3m", summary.workoutName)
        assertNotNull(summary.startedAtEpochMillis)
        assertNotNull(summary.distance)
        assertNotNull(summary.duration)
        assertNotNull(summary.averagePace)
        assertNotNull(summary.averageHeartRate)
    }

    @Test
    fun `missing session and creation timestamps fall back to file timestamp while keeping metrics`(
        @TempDir temp: Path
    ) {
        val file = temp.resolve("no-timestamps.fit")
        val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0)
        encoder.write(FileIdMesg().apply { setType(File.ACTIVITY) })
        encoder.write(
            WorkoutMesg().apply {
                setWktName("Lungo 15 km")
                setSport(Sport.RUNNING)
            }
        )
        encoder.write(
            SessionMesg().apply {
                setSport(Sport.RUNNING)
                setTotalDistance(15_020f)
                setTotalTimerTime(4_472f)
                setAvgHeartRate(152)
            }
        )
        Files.write(file, encoder.close())
        val mtimeMillis = 1_796_539_320_000L
        Files.setLastModifiedTime(file, FileTime.fromMillis(mtimeMillis))

        val summary = FitRunSummaryExtractor.extract(file)

        assertEquals(mtimeMillis, summary.startedAtEpochMillis)
        assertEquals("Lungo 15 km", summary.workoutName)
        assertTrue(abs(assertNotNull(summary.distance).meters - 15_020.0) < 1.0)
        assertEquals(4_472.seconds, summary.duration)
        assertNotNull(summary.averagePace)
        assertEquals(152, summary.averageHeartRate?.bpm)
    }

    @Test
    fun `missing session timestamp falls back to FIT creation time when present`(
        @TempDir temp: Path
    ) {
        val createdMillis = 1_796_195_520_000L
        val file = temp.resolve("created-only.fit")
        val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0)
        encoder.write(
            FileIdMesg().apply {
                setType(File.ACTIVITY)
                setTimeCreated(DateTime(Date(createdMillis)))
            }
        )
        encoder.write(
            SessionMesg().apply {
                setSport(Sport.RUNNING)
                setTotalDistance(5_000f)
                setTotalTimerTime(1_500f)
            }
        )
        Files.write(file, encoder.close())
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_700_000_000_000L))

        val summary = FitRunSummaryExtractor.extract(file)

        assertEquals(createdMillis, summary.startedAtEpochMillis)
        assertTrue(abs(assertNotNull(summary.distance).meters - 5_000.0) < 1.0)
        assertEquals(1_500.seconds, summary.duration)
        assertEquals(300.0, assertNotNull(summary.averagePace).secondsPerKilometer, 0.5)
        assertNull(summary.averageHeartRate)
    }

    @Test
    fun `relative zero FIT timestamp is ignored in favour of file timestamp`(@TempDir temp: Path) {
        val file = temp.resolve("relative-ts.fit")
        val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0)
        encoder.write(
            FileIdMesg().apply {
                setType(File.ACTIVITY)
                setTimeCreated(DateTime(0L))
            }
        )
        encoder.write(
            SessionMesg().apply {
                setStartTime(DateTime(0L))
                setTotalDistance(2_000f)
                setTotalTimerTime(600f)
            }
        )
        Files.write(file, encoder.close())
        val mtimeMillis = 1_796_539_320_000L
        Files.setLastModifiedTime(file, FileTime.fromMillis(mtimeMillis))

        val summary = FitRunSummaryExtractor.extract(file)

        assertEquals(mtimeMillis, summary.startedAtEpochMillis)
        assertTrue(abs(assertNotNull(summary.distance).meters - 2_000.0) < 1.0)
    }

    @Test
    fun `unreadable non-FIT file falls back to file timestamp without failing`(
        @TempDir temp: Path
    ) {
        val file = temp.resolve("corrupt.fit")
        Files.write(file, byteArrayOf(1, 2, 3, 4))
        val mtimeMillis = 1_796_539_320_000L
        Files.setLastModifiedTime(file, FileTime.fromMillis(mtimeMillis))

        val summary = FitRunSummaryExtractor.extract(file)

        assertEquals(mtimeMillis, summary.startedAtEpochMillis)
        assertNull(summary.workoutName)
        assertNull(summary.distance)
        assertNull(summary.duration)
        assertNull(summary.averagePace)
        assertNull(summary.averageHeartRate)
    }

    @Test
    fun `cache avoids reparsing unchanged files across calls and restarts and invalidates edits`(
        @TempDir temp: Path
    ) {
        val runs = temp.resolve("runs").also(Files::createDirectories)
        val stateDir = temp.resolve("strava")
        val fit1 = exportRealTrace(temp, "run1", target = runs.resolve("a.fit"))
        val fit2 = exportRealTrace(temp, "run2", target = runs.resolve("b.fit"))

        var parseCount = 0
        val cache1 = FitRunSummaryCache(stateDir = stateDir) { path ->
            parseCount++
            FitRunSummaryExtractor.extract(path)
        }

        val first = cache1.resolveAll(listOf(fit1, fit2))
        assertEquals(2, parseCount)
        assertEquals(2, first.size)

        // Second call on the same cache does zero decodes.
        val second = cache1.resolveAll(listOf(fit1, fit2))
        assertEquals(2, parseCount)
        assertEquals(first, second)

        // Fresh cache instance backed by the same stateDir (app restart / new uploader) does zero decodes.
        var restartedParseCount = 0
        val cache2 = FitRunSummaryCache(stateDir = stateDir) { path ->
            restartedParseCount++
            FitRunSummaryExtractor.extract(path)
        }
        val afterRestart = cache2.resolveAll(listOf(fit1, fit2))
        assertEquals(0, restartedParseCount)
        assertEquals(first, afterRestart)

        // Modifying fit1 (new mtime) reparses only fit1.
        Files.setLastModifiedTime(
            fit1,
            FileTime.fromMillis(Files.getLastModifiedTime(fit1).toMillis() + 5_000L)
        )
        cache2.resolveAll(listOf(fit1, fit2))
        assertEquals(1, restartedParseCount)

        // Removing fit2 prunes it from the persisted cache without reparsing fit1.
        Files.delete(fit2)
        val remaining = cache2.resolveAll(listOf(fit1))
        assertEquals(1, restartedParseCount)
        assertEquals(setOf("a.fit"), remaining.keys)
    }

    @Test
    fun `corrupt persisted cache file is ignored and rebuilt cleanly`(@TempDir temp: Path) {
        val runs = temp.resolve("runs").also(Files::createDirectories)
        val stateDir = temp.resolve("strava").also(Files::createDirectories)
        val fit = exportRealTrace(temp, "run1", target = runs.resolve("a.fit"))
        Files.writeString(stateDir.resolve("run-summaries.json"), "{broken json")

        var parseCount = 0
        val cache = FitRunSummaryCache(stateDir = stateDir) { path ->
            parseCount++
            FitRunSummaryExtractor.extract(path)
        }
        val first = cache.resolveAll(listOf(fit))
        assertEquals(1, parseCount)
        assertNotNull(first["a.fit"]?.distance)

        // Rebuilt cache is valid JSON and serves subsequent restarts without reparsing.
        var secondParseCount = 0
        val restarted = FitRunSummaryCache(stateDir = stateDir) { path ->
            secondParseCount++
            FitRunSummaryExtractor.extract(path)
        }
        val second = restarted.resolveAll(listOf(fit))
        assertEquals(0, secondParseCount)
        assertEquals(first, second)
    }

    private fun exportRealTrace(
        temp: Path,
        name: String,
        settings: WorkoutSettings = WorkoutSettings(autoLapMeters = null),
        target: Path = temp.resolve("$name.fit")
    ): Path {
        val trace = SyntheticTraces.easyRun()
        val journal = temp.resolve("$name.journal")
        val start = trace.records.first().time
        RecordingSession(
            runIds = { RunId(name) },
            journal = JournalWriter.create(journal)
        ).use { session ->
            session.handle(EngineInput.ConfigureWorkout(settings))
            check(session.handle(EngineInput.Prepare(start)))
            check(session.handle(EngineInput.Start(start)))
            for (record in trace.records) {
                if (record is TraceRecord.SampleRecord) {
                    session.handle(EngineInput.SampleReceived(record.sample))
                }
                session.handle(EngineInput.Tick(record.time))
            }
            check(session.handle(EngineInput.Stop(trace.records.last().time)))
        }
        return FitExporter.export(journal, target).fit
    }
}
