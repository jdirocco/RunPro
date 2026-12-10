package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.CalibrationSuggestion
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.LocationSample
import com.runpro.core.model.RunId
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.StopReason
import com.runpro.core.model.StrideReference
import com.runpro.core.model.WorkoutSettings
import com.runpro.tools.replay.SyntheticTraces as ReplayTraces
import com.runpro.tools.replay.TraceRecord
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * #220: footpod/Stryd and watch indoor calibration suggested from runs with healthy GPS. Every run is recorded
 * through a journaled [RecordingSession] and analysed from its journal, as the watch does after Save.
 */
class GpsCalibrationTest {
    @TempDir
    lateinit var dir: Path

    /**
     * 20 min outdoors at 3 m/s on the equator, a footpod measuring 4 % short (raw), 170 steps/min:
     *
     * - 360–420 s manual pause, standing still;
     * - 601–699 s GPS accuracy 25 m (too poor);
     * - 821–940 s multipath: the GPS runs 20 % long at a plausible speed, then jumps back at 941 s.
     *
     * Clean 2 min segments kept: 0–360, 420–600, 700–820, 941–1181 = 900 s, 2700 m of GPS.
     */
    private fun outdoorRun(
        name: String = "outdoor",
        calibration: DistanceCalibration = DistanceCalibration(),
        footpodResetAt: Int? = null,
        seconds: Int = 1200
    ): Path {
        val inputs = mutableListOf<EngineInput>()
        var resetOffset = 0.0
        for (s in 0..seconds) {
            val truth = truthAt(s)
            val gps = truth + if (s in 821..940) 0.6 * (s - 820) else 0.0
            val accuracy = if (s in 601..699) 25.0 else 5.0
            if (s == footpodResetAt) resetOffset = truth * FOOTPOD_SHORT
            inputs += location(s, gps, accuracy)
            inputs += dist(s, truth)
            inputs += dist(s, truth * FOOTPOD_SHORT - resetOffset, FOOTPOD)
            inputs += cad(s, if (s in PAUSE_FROM + 1 until PAUSE_TO) 0.0 else CADENCE, FOOTPOD)
            when (s) {
                PAUSE_FROM -> inputs += pause(s)
                PAUSE_TO -> inputs += resume(s)
                else -> inputs += tick(s)
            }
        }
        inputs += stop(seconds + 1)
        return record(name, RunMode.OUTDOOR, calibration, inputs)
    }

    /** Meters run by second [s]: 3 m/s, standing still during the pause. */
    private fun truthAt(s: Int): Double = when {
        s <= PAUSE_FROM -> 3.0 * s
        s <= PAUSE_TO -> 3.0 * PAUSE_FROM
        else -> 3.0 * (s - (PAUSE_TO - PAUSE_FROM))
    }

    /** 10 min on a treadmill at 3 m/s as the watch measures it, at [cadence] steps/min. */
    private fun indoorRun(name: String = "indoor", cadence: Double = CADENCE): Path {
        val inputs = mutableListOf<EngineInput>()
        for (s in 0..600) {
            inputs += dist(s, 3.0 * s)
            inputs += cad(s, cadence)
            inputs += tick(s)
        }
        inputs += stop(601)
        return record(name, RunMode.INDOOR, DistanceCalibration(), inputs)
    }

    private fun record(
        name: String,
        mode: RunMode,
        calibration: DistanceCalibration,
        inputs: List<EngineInput>
    ): Path {
        val file = dir.resolve("$name.journal")
        RecordingSession(
            runIds = { RunId("run-$name") },
            journal = JournalWriter.create(file)
        ).use { session ->
            listOf(
                EngineInput.ConfigureWorkout(
                    WorkoutSettings(
                        runSettings = RunSettings(runMode = mode, calibration = calibration)
                    )
                ),
                EngineInput.Resources(TestTime.at(-1), 80, 1_000_000_000L),
                prepare(-1),
                start(0)
            ).plus(inputs).forEach(session::handle)
        }
        return file
    }

    @Test
    fun `a footpod is compared with GPS on clean segments only`() {
        val analysis = assertNotNull(GpsCalibration.analyze(outdoorRun()))

        assertEquals(RunMode.OUTDOOR, analysis.mode)
        // Health Services' distance is GPS outdoors: only the footpod is compared.
        val footpod = analysis.sensors.single()
        assertEquals(FOOTPOD, footpod.source)
        assertEquals(8, footpod.segments)
        assertEquals(2700.0, footpod.reference.meters, 0.5)
        assertEquals(2700.0 * FOOTPOD_SHORT, footpod.measured.meters, 0.5)
        assertEquals(1 / FOOTPOD_SHORT, footpod.factor, 1e-3)
        assertEquals(900.0, footpod.duration.inWholeMilliseconds / 1000.0, 0.001)
        // The runner's stride: 2700 m over 900 s at 170 steps/min.
        val stride = assertNotNull(analysis.stride)
        assertEquals(CADENCE, stride.stepsPerMinute, 1e-6)
        assertEquals(2700.0 / (900 * CADENCE / 60), stride.metersPerStep, 1e-3)
    }

    @Test
    fun `the advice suggests the measured factor and keeps the outdoor stride`() {
        val advice = CalibrationAdvisor.advise(
            assertNotNull(GpsCalibration.analyze(outdoorRun())),
            DistanceCalibration(),
            CalibrationAdvice()
        )

        val suggestion = assertNotNull(advice.suggestionFor(FOOTPOD))
        assertEquals(1.042, suggestion.factor)
        assertEquals("run-outdoor", suggestion.runId)
        assertEquals(2700.0, suggestion.referenceMeters, 0.5)
        assertNull(advice.suggestionFor(WATCH))
        assertEquals(1.0588, assertNotNull(advice.stride).metersPerStep, 1e-3)
    }

    @Test
    fun `the factor is raw, whatever the run applied, and the journal is not changed`() {
        val file = outdoorRun(calibration = DistanceCalibration().with(FOOTPOD, 0.9))
        val before = Files.readAllBytes(file)

        val saved = DistanceCalibration().with(FOOTPOD, 0.9)
        val advice = CalibrationAdvisor.review(file, saved, CalibrationAdvice())

        assertEquals(1.042, advice.suggestionFor(FOOTPOD)?.factor)
        assertContentEquals(before, Files.readAllBytes(file))
    }

    @Test
    fun `a factor already saved within 1 percent withdraws the suggestion`() {
        val analysis = assertNotNull(GpsCalibration.analyze(outdoorRun()))
        val older = CalibrationAdvice().with(
            CalibrationSuggestion(FOOTPOD.value, 1.1, "run-old", 1100.0, 1000.0)
        )

        for (factor in listOf(1.042, 1.035, 1.05)) {
            val advice = CalibrationAdvisor.advise(
                analysis,
                DistanceCalibration().with(FOOTPOD, factor),
                older
            )
            assertNull(advice.suggestionFor(FOOTPOD), "saved $factor")
        }
        val off = CalibrationAdvisor.advise(
            analysis,
            DistanceCalibration().with(FOOTPOD, 1.03),
            older
        )
        assertEquals(1.042, off.suggestionFor(FOOTPOD)?.factor)
    }

    @Test
    fun `an implausible factor is not suggested and keeps what was pending`() {
        val analysis = assertNotNull(GpsCalibration.analyze(outdoorRun()))
        val broken = analysis.copy(
            sensors = analysis.sensors.map {
                it.copy(measured = Distance(it.reference.meters / 1.6))
            }
        )
        val pending = CalibrationAdvice().with(
            CalibrationSuggestion(FOOTPOD.value, 1.1, "run-old", 1100.0, 1000.0)
        )

        val advice = CalibrationAdvisor.advise(broken, DistanceCalibration(), pending)

        assertEquals(pending.suggestions, advice.suggestions)
    }

    @Test
    fun `segments across a footpod reset are left out`() {
        val analysis = assertNotNull(GpsCalibration.analyze(outdoorRun(footpodResetAt = 1000)))

        val footpod = analysis.sensors.single()
        // 941-1061 spans the reset; the other seven segments still count.
        assertEquals(7, footpod.segments)
        assertEquals(2340.0, footpod.reference.meters, 0.5)
        assertEquals(1 / FOOTPOD_SHORT, footpod.factor, 1e-3)
    }

    @Test
    fun `too little clean running makes no comparison`() {
        // 300 s of clean running, 900 m: below the 1 km and 5 min minimum.
        val analysis = assertNotNull(GpsCalibration.analyze(outdoorRun("short", seconds = 300)))

        assertTrue(analysis.sensors.isEmpty())
        assertNull(analysis.stride)
        assertEquals(
            CalibrationAdvice(),
            CalibrationAdvisor.advise(analysis, DistanceCalibration(), CalibrationAdvice())
        )
    }

    @Test
    fun `an unfinished run is not analysed`() {
        val file = dir.resolve("open.journal")
        val session = RecordingSession(
            runIds = { RunId("run-open") },
            journal = JournalWriter.create(file)
        )
        listOf(
            EngineInput.Resources(TestTime.at(-1), 80, 1_000_000_000L),
            prepare(-1),
            start(0),
            dist(1, 3.0)
        ).forEach(session::handle)

        assertNull(GpsCalibration.analyze(file))
        assertEquals(
            CalibrationAdvice(),
            CalibrationAdvisor.review(file, DistanceCalibration(), CalibrationAdvice())
        )
    }

    @Test
    fun `an indoor run compares the watch stride with the outdoor one at a similar cadence`() {
        val analysis = assertNotNull(GpsCalibration.analyze(indoorRun()))
        assertTrue(analysis.sensors.isEmpty())
        val watch = assertNotNull(analysis.stride)
        // The watch says 3 m/s at 170 steps/min.
        assertEquals(3.0 / (CADENCE / 60), watch.metersPerStep, 1e-6)

        // Outdoors the runner covers 5 % more per step at 174 steps/min.
        val outdoor = StrideReference(watch.metersPerStep * 1.05, 174.0, "run-outdoor")
        val advice = CalibrationAdvisor.advise(
            analysis,
            DistanceCalibration(),
            CalibrationAdvice(stride = outdoor)
        )

        val suggestion = assertNotNull(advice.suggestionFor(WATCH))
        assertEquals(1.05, suggestion.factor)
        assertEquals("run-indoor", suggestion.runId)
        assertEquals(outdoor, advice.stride)
    }

    @Test
    fun `no watch suggestion without a comparable stride or after a treadmill calibration`() {
        val analysis = assertNotNull(GpsCalibration.analyze(indoorRun()))
        val watchStride = analysis.stride!!.metersPerStep
        val farCadence = StrideReference(watchStride * 1.05, 180.0, "run-outdoor")

        assertNull(
            CalibrationAdvisor.advise(analysis, DistanceCalibration(), CalibrationAdvice())
                .suggestionFor(WATCH)
        )
        assertNull(
            CalibrationAdvisor.advise(
                analysis,
                DistanceCalibration(),
                CalibrationAdvice(stride = farCadence)
            ).suggestionFor(WATCH)
        )

        val file = indoorRun("treadmill")
        RunCalibration.calibrate(file, Distance(1850.0), DistanceCalibration())
        val calibrated = assertNotNull(GpsCalibration.analyze(file))
        assertTrue(calibrated.calibratedOnTreadmill)
        val near = StrideReference(watchStride * 1.05, 172.0, "run-outdoor")
        assertNull(
            CalibrationAdvisor.advise(
                calibrated,
                DistanceCalibration(),
                CalibrationAdvice(stride = near)
            ).suggestionFor(WATCH)
        )
        assertNotNull(JournalReader.read(file).distanceCalibration)
    }

    @Test
    fun `the easy run trace with a footpod 5 percent short suggests its factor`() {
        val trace = ReplayTraces.easyRun()
        val file = dir.resolve("easy.journal")
        var gps = 0.0
        var last: LocationSample? = null
        RecordingSession(
            runIds = { RunId("run-easy") },
            journal = JournalWriter.create(file)
        ).use { session ->
            val first = trace.records.first().time
            session.handle(EngineInput.Resources(first, 80, 1_000_000_000L))
            session.handle(EngineInput.Prepare(first))
            session.handle(EngineInput.Start(first))
            for (record in trace.records) {
                if (record !is TraceRecord.SampleRecord) continue
                val sample = record.sample
                session.handle(EngineInput.SampleReceived(sample))
                if (sample is LocationSample) {
                    // The footpod measures 95 % of the GPS track, one reading per fix.
                    last?.let { gps += haversine(it, sample) }
                    last = sample
                    session.handle(
                        EngineInput.SampleReceived(
                            DistanceSample(sample.time, FOOTPOD, Distance(gps * 0.95))
                        )
                    )
                }
                session.handle(EngineInput.Tick(record.time))
            }
            session.handle(EngineInput.Stop(trace.records.last().time, StopReason.USER))
        }

        val contents = JournalReader.read(file)
        assertTrue(contents.records.any { it is JournalRecord.Samples })
        val analysis = assertNotNull(GpsCalibration.analyze(contents))
        val footpod = analysis.sensors.single()
        assertTrue(footpod.reference.meters > 4000.0, "${footpod.reference}")
        val advice = CalibrationAdvisor.advise(analysis, DistanceCalibration(), CalibrationAdvice())
        assertEquals(1.053, advice.suggestionFor(FOOTPOD)?.factor)
        assertFalse(analysis.calibratedOnTreadmill)
    }

    private fun location(seconds: Int, meters: Double, accuracy: Double) =
        EngineInput.SampleReceived(
            LocationSample(
                TestTime.at(seconds),
                WATCH,
                latitude = 0.0,
                longitude = meters / METERS_PER_DEGREE,
                horizontalAccuracy = Distance(accuracy)
            )
        )

    private fun haversine(a: LocationSample, b: LocationSample): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 2 * EARTH_RADIUS * Math.asin(Math.min(1.0, Math.sqrt(h)))
    }

    private companion object {
        const val FOOTPOD_SHORT = 0.96
        const val CADENCE = 170.0
        const val PAUSE_FROM = 360
        const val PAUSE_TO = 420
        const val EARTH_RADIUS = 6_371_008.8
        const val METERS_PER_DEGREE = 2 * Math.PI * EARTH_RADIUS / 360
    }
}
