package com.runpro.tools.replay

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RecordingSession
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

/**
 * Issue #302: on a treadmill with the screen off, Health Services is the only source of distance, speed and
 * cadence and delivers every 15-20 s. The active sources must not drop and return with every batch.
 */
class IndoorBatchReplayTest {
    @Test
    fun `batches without a backup do not flap the active sources`(@TempDir dir: Path) {
        val trace = Trace.read(
            Path.of(System.getProperty("runpro.traces"), IndoorBatchTrace.FILE)
        )
        val file = dir.resolve("indoor.journal")
        val start = trace.samples.minBy { it.time.elapsedRealtimeNanos }.time
        val session = RecordingSession(journal = JournalWriter.create(file))
        // Every distinct set of active sources in order: one sensor-log line each (`RunLogNotes`).
        val published = mutableListOf(emptyMap<Metric, SourceId>())
        fun handle(input: EngineInput): Boolean = session.handle(input).also {
            val active = session.state.activeSources
            if (active != published.last()) published += active
        }
        handle(EngineInput.Prepare(start))
        handle(EngineInput.Start(start))
        var clock = start

        fun tickUntil(time: Timestamp) {
            while (clock + 1.seconds <= time) {
                clock += 1.seconds
                handle(EngineInput.Tick(clock))
            }
        }
        val rejected = mutableListOf<Sample>()
        val replayer = Replayer(trace)
        val listener = object : SensorListener {
            override fun onSample(sample: Sample) {
                tickUntil(IndoorBatchTrace.deliveredAt(sample))
                if (!handle(EngineInput.SampleReceived(sample))) rejected += sample
            }

            override fun onEvent(event: SensorEvent) {
                handle(EngineInput.SensorReceived(event))
            }
        }
        replayer.sources.forEach { it.start(listener) }
        session.use {
            replayer.run()
            handle(EngineInput.Stop(clock))
        }

        val watch = SourceId.HEALTH_SERVICES
        val all = mapOf(
            Metric.HEART_RATE to SyntheticTraces.STRAP,
            Metric.DISTANCE to watch,
            Metric.SPEED to watch,
            Metric.CADENCE to watch
        )
        // Each metric appears once, with its first sample, and stays.
        assertEquals(all, published.last())
        assertEquals(listOf(0, 1, 2, 3, 4), published.map { it.size })

        // What is recorded does not change: every sample, one selection per metric, same recovery (R2/R5).
        assertEquals(emptyList(), rejected)
        val events = session.state.run!!.events
        assertEquals(all.size, events.filterIsInstance<RunEvent.SourceSwitched>().size)
        val recorded = RecordedRun.from(JournalReader.read(file))
        assertEquals(trace.samples.size, recorded.samples.size)
        assertEquals(events, recorded.run.events)
        assertEquals(session.state.totals, recorded.state.totals)
    }
}
