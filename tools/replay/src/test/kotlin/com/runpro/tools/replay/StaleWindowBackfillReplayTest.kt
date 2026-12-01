package com.runpro.tools.replay

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.LocationSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.SourceId
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.SwitchReason
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RunPhase
import java.nio.file.Path
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

/**
 * Issue #145, field trace of 2026-12-01 (Galaxy Watch 5 Pro, 52 min run, screen mostly off, Polar H10).
 * Health Services delivers location in batches up to 180 s late while fused location stays live. Each time
 * Health Services goes quiet, the engine waits `staleAfter` before switching to fused location and dropped
 * every fused sample of that window: the watch delivered a position for 3 101 s, the FIT kept 2 100 (43
 * holes of ~16 s). A STALE takeover must keep the backup's samples since the old source fell silent (R4),
 * still record every switch (R5) and rebuild the same run from the journal (R2).
 */
class StaleWindowBackfillReplayTest {
    @Test
    fun `a stale takeover keeps the backup samples of the stale window`(@TempDir dir: Path) {
        val trace = Trace.read(Path.of(System.getProperty("runpro.traces"), TRACE))
        val file = dir.resolve("stale-window.journal")
        val start = trace.records.minOf { it.time }
        val session = RecordingSession(journal = JournalWriter.create(file))
        session.handle(EngineInput.Prepare(start))
        session.handle(EngineInput.Start(start))

        // File order is delivery order. A late record arrives right after the latest one seen so far; the
        // service ticks once a second in between.
        var arrival = start
        var clock = start
        fun deliverAt(time: Timestamp) {
            arrival = maxOf(arrival, time)
            while (clock + 1.seconds <= arrival) {
                clock += 1.seconds
                session.handle(EngineInput.Tick(clock))
            }
        }
        val listener = object : SensorListener {
            override fun onSample(sample: Sample) {
                deliverAt(sample.time)
                session.handle(EngineInput.SampleReceived(sample))
                assertEquals(RunPhase.RUNNING, session.state.phase)
            }

            override fun onEvent(event: SensorEvent) {
                deliverAt(event.time)
                session.handle(EngineInput.SensorReceived(event))
            }
        }
        val replayer = Replayer(trace)
        replayer.sources.forEach { it.start(listener) }
        val stop = trace.records.maxOf { it.time } + 1.seconds
        session.use {
            replayer.run()
            deliverAt(stop)
            session.handle(EngineInput.Stop(stop))
        }

        // The field hand-overs still happen and are recorded (R5).
        val switches = session.state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
        assertTrue(
            switches.count {
                it.metric == Metric.LOCATION && it.reason == SwitchReason.STALE
            } >= 20,
            "location switches: ${switches.filter { it.metric == Metric.LOCATION }.size}"
        )

        assertTrue(session.state.journalSaved)
        val recorded = RecordedRun.from(JournalReader.read(file))
        fun covered(type: KClass<out Sample>, samples: List<Sample>) = samples.filter {
            type.isInstance(it)
        }.map { it.time.elapsedSince(start).inWholeSeconds }.toSet()
        val recordedSamples = recorded.samples.map { it.sample }
        fun longestGap(seconds: Set<Long>) =
            seconds.sorted().zipWithNext { a, b -> b - a }.maxOrNull() ?: 0L

        // Before the fix: 2 111 s of positions, 38 holes of 15–17 s. Fused location alone skips about one
        // second in four (the late Health Services batch for those seconds stays out, ADR 0013), so the
        // track must cover at least what the live backup delivered and have no stale-window hole.
        val fused = trace.samples.filter { it.source == SourceId.FUSED_LOCATION }
        val fusedSeconds = covered(LocationSample::class, fused)
        val positions = covered(LocationSample::class, recordedSamples)
        assertTrue(
            positions.size >= fusedSeconds.size,
            "positions: ${positions.size} of ${fusedSeconds.size}"
        )
        assertTrue(
            longestGap(positions) <= MAX_GAP_SECONDS,
            "position gap ${longestGap(positions)} s"
        )
        val speeds = covered(SpeedSample::class, recordedSamples)
        assertTrue(longestGap(speeds) <= MAX_GAP_SECONDS, "speed gap ${longestGap(speeds)} s")

        // Recovery rebuilds the same totals from the journal (R2/R3), distance as in #134.
        assertEquals(session.state.totals, recorded.state.totals)
        assertEquals(
            8272.0,
            recorded.state.totals.distance.meters,
            8272.0 * 0.03,
            "recorded distance"
        )
    }

    private companion object {
        const val TRACE = "2026-12-01-stale-window-backup-dropped.jsonl.gz"
        const val MAX_GAP_SECONDS = 6L
    }
}
