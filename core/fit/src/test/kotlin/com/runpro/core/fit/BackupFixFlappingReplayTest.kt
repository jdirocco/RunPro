package com.runpro.core.fit

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.AlertKind
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RunState
import com.runpro.tools.replay.Replayer
import com.runpro.tools.replay.Trace
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

/**
 * #207, long run of 2026-12-06 (Galaxy Watch 5 Pro, run c7a35e57, 1:37, Zwift RunPod). Health Services held
 * LOCATION for the whole run except the 86 s pause, while the backup `watch:fused-location` reported 115
 * lost/acquired pairs: 230 of the 269 FIT event messages. The trace is the journal window 2990–3200 s: the
 * runner pauses at 3061.9 s, the RunPod disconnects, fused location takes LOCATION over, the run resumes at
 * 3148.3 s and Health Services takes it back. The backup's fix changes while Health Services holds LOCATION
 * stay in the journal (R1, R2) but not in the FIT; the RunPod's events and fused location's own while it
 * holds LOCATION stay in both.
 */
class BackupFixFlappingReplayTest {
    @Test
    fun `backup fused location flapping is journaled but not exported to the FIT`(
        @TempDir dir: Path
    ) {
        val trace = Trace.read(Path.of(System.getProperty("runpro.traces"), TRACE))
        val journal = dir.resolve("long-run.journal")
        val state = replay(trace, journal)
        assertTrue(state.journalSaved)

        // The backup's flapping alerts nothing. The one GPS alert is the run's own location: fused location,
        // holding LOCATION in the pause, loses its fix at 3144.8 s and Health Services takes LOCATION back
        // after the resume.
        val location = state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
            .filter { it.metric == Metric.LOCATION }
        val handBack = location.single { it.from == FUSED }
        assertEquals(
            listOf(AlertKind.GPS_BACK to handBack.time),
            state.alerts.filter {
                it.kind == AlertKind.GPS_LOST || it.kind == AlertKind.GPS_BACK
            }.map { it.kind to it.time },
            "alerts: ${state.alerts}"
        )

        // The journal keeps every adapter report and recovery rebuilds the run the runner saw (R1, R2).
        val contents = JournalReader.read(journal)
        assertEquals(
            trace.events,
            contents.records.filterIsInstance<JournalRecord.Sensor>().map { it.event }
        )
        val recorded = RecordedRun.from(contents)
        assertEquals(state.totals, recorded.state.totals)
        assertEquals(state.run, recorded.state.run)

        val export = FitExporter.export(journal, dir.resolve("long-run.fit"))
        val fit = FitDecoder.decode(Files.readAllBytes(export.fit))
        val exported = fit.events.mapNotNull { it.sensorEvent }
        assertEquals(recorded.sensorEvents, exported)
        // Every RunPod report is in the FIT, as before.
        assertEquals(
            trace.events.filter { it.source.isBle },
            exported.filter { it.source.isBle }
        )
        // Fused location's fix changes are exported only while it holds LOCATION: 4 of its 10.
        val fusedHeld = location.single { it.to == FUSED }.time..handBack.time
        val fusedEvents = exported.filter { it.source == FUSED }
        assertTrue(fusedEvents.all { it.time in fusedHeld }, "fused events: $fusedEvents")
        assertEquals(
            trace.events.count {
                it.source == FUSED && it.time in fusedHeld
            },
            fusedEvents.size
        )
        assertEquals(10, trace.events.count { it.source == FUSED })
        // Before #207 the FIT held all 14 sensor events of the window.
        assertEquals(8, exported.size)
    }

    /** Replays [trace] into a journal at [journal] with the runner's field pauses and resumes. */
    private fun replay(trace: Trace, journal: Path): RunState {
        val start = trace.records.first().time
        fun runTime(nanos: Long): Timestamp =
            start + (nanos - start.elapsedRealtimeNanos).nanoseconds
        val commands = ArrayDeque(
            FIELD_COMMANDS.map { (nanos, paused) ->
                val time = runTime(nanos)
                if (paused) EngineInput.Pause(time) else EngineInput.Resume(time)
            }
        )
        val session = RecordingSession(journal = JournalWriter.create(journal))
        session.handle(EngineInput.Prepare(start))
        session.handle(EngineInput.Start(start))

        // File order is journal order. A late record arrives right after the latest one seen so far; the
        // service ticks once a second in between and the runner's commands apply at their field times.
        var arrival = start
        var clock = start
        fun deliverAt(time: Timestamp) {
            arrival = maxOf(arrival, time)
            while (clock + 1.seconds <= arrival) {
                clock += 1.seconds
                while (commands.firstOrNull()?.let { it.time <= clock } == true) {
                    session.handle(commands.removeFirst())
                }
                session.handle(EngineInput.Tick(clock))
            }
        }
        val replayer = Replayer(trace)
        replayer.sources.forEach { source ->
            source.start(object : SensorListener {
                override fun onSample(sample: Sample) {
                    deliverAt(sample.time)
                    session.handle(EngineInput.SampleReceived(sample))
                }

                override fun onEvent(event: SensorEvent) {
                    deliverAt(event.time)
                    session.handle(EngineInput.SensorReceived(event))
                }
            })
        }
        val stop = trace.records.maxOf { it.time } + 1.seconds
        session.use {
            replayer.run()
            deliverAt(stop)
            session.handle(EngineInput.Stop(stop))
        }
        assertTrue(commands.isEmpty())
        return session.state
    }

    private companion object {
        const val TRACE = "2026-12-06-backup-fused-gps-flapping.jsonl.gz"
        val FUSED = SourceId.FUSED_LOCATION

        /** The runner's pauses (true) and resumes (false) of run c7a35e57, in elapsed realtime nanos. */
        val FIELD_COMMANDS = listOf(
            238_540_851_344_033L to true,
            238_627_258_091_587L to false,
            238_636_678_115_888L to true,
            238_639_994_137_270L to false,
            238_643_876_267_729L to true,
            238_645_972_792_458L to false
        )
    }
}
