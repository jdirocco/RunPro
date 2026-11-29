package com.runpro.tools.replay

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.SourceId
import com.runpro.core.model.SwitchReason
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RunPhase
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

/**
 * Issue #134, field trace of 2026-11-29 (Galaxy Watch 5 Pro, screen mostly off, Polar H10). Health Services
 * delivers in batches when the screen turns on (4–27 s late), while fused location stays live. Distance and
 * speed go stale after 5 s, switch to fused location and back when the batch arrives. Every switch reset the
 * distance tracker and dropped the gap: 352 m recorded where each source alone measured 426–449 m (−13 %
 * over the 60 min run). The hand-overs must stay recorded (R5) and cost no distance.
 */
class BatchedSourceSwitchReplayTest {
    @Test
    fun `switching between a batched and a live distance source loses no distance`(
        @TempDir dir: Path
    ) {
        val trace = Trace.read(Path.of(System.getProperty("runpro.traces"), TRACE))
        val file = dir.resolve("batched.journal")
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

        // The field hand-overs still happen and are recorded.
        val switches = session.state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
            .filter { it.metric == Metric.DISTANCE }
        assertTrue(switches.count { it.reason == SwitchReason.STALE } >= 5, "switches: $switches")

        // Fused location alone covers the whole trace; both sources agree within 3 % with Gear Tracker.
        val fused = trace.samples.filterIsInstance<DistanceSample>()
            .filter { it.source == SourceId.FUSED_LOCATION }
        val fusedMeters = fused.last().total.meters - fused.first().total.meters
        val totals = session.state.totals
        assertEquals(fusedMeters, totals.distance.meters, fusedMeters * 0.03, "recorded distance")
        // The runner never stopped.
        assertTrue(
            totals.moving >= totals.timer * 0.95,
            "moving ${totals.moving} of ${totals.timer}"
        )

        // Recovery rebuilds the same totals from the journal (R2/R3).
        assertTrue(session.state.journalSaved)
        val recorded = RecordedRun.from(JournalReader.read(file))
        assertEquals(session.state.totals, recorded.state.totals)
    }

    private companion object {
        const val TRACE = "2026-11-29-hs-batch-source-switches.jsonl.gz"
    }
}
