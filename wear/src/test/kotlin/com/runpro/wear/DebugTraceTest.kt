package com.runpro.wear

import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.ModelJson
import com.runpro.core.model.RunSettings
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.tools.replay.Trace
import com.runpro.tools.replay.TraceReport
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class DebugTraceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `disabled tracing creates no files and enabled tracing writes raw samples`() {
        val directory = File(temporary.root, "traces")
        val machine = started(false)
        DebugTrace(directory).use {
            it.follow(machine.state)
            it.onSample(sample())
        }
        assertFalse(directory.exists())
        val enabled = started(true)
        DebugTrace(directory).use {
            it.follow(enabled.state)
            it.onSample(sample())
            enabled.handle(EngineInput.Stop(Timestamp(2_000_000_000, 2000)))
            it.follow(enabled.state)
        }
        val deadline = System.nanoTime() + 5_000_000_000
        var lines = emptyList<String>()
        while (System.nanoTime() < deadline) {
            lines = directory.listFiles()?.singleOrNull()?.readLines().orEmpty()
            if (lines.size == 2) break
            Thread.sleep(10)
        }
        assertEquals(2, lines.size)
        assertTrue(lines.first().contains("trace_header"))
        assertEquals(sample(), ModelJson.json.decodeFromString(Sample.serializer(), lines[1]))
    }

    @Test
    fun `a debug trace of a run plays back with the replay tools`() {
        // Done-when of #20: a field run produces a trace that :tools:replay can play back.
        val directory = File(temporary.root, "traces")
        val machine = started(true)
        val strap = SourceId.ble("AA:BB:CC:DD:EE:01")
        DebugTrace(directory).use {
            it.follow(machine.state)
            it.onEvent(SensorEvent.Connected(Timestamp(500_000_000, 500), strap))
            it.onSample(sample())
            it.onSample(HeartRateSample(Timestamp(1_500_000_000, 1500), strap, HeartRate(151)))
            it.onEvent(SensorEvent.Disconnected(Timestamp(1_800_000_000, 1800), strap, 133))
            machine.handle(EngineInput.Stop(Timestamp(2_000_000_000, 2000)))
            it.follow(machine.state)
        }
        val file = awaitLines(directory, 5)
        val trace = Trace.read(file.toPath())
        assertEquals(machine.state.run!!.id.value, trace.header.name)
        assertFalse(trace.truncated)
        val playback = TraceReport.play(trace)
        assertEquals(4, playback.delivered)
        assertEquals(mapOf(SourceId.HEALTH_SERVICES to 1, strap to 1), playback.samplesBySource)
        assertEquals(
            mapOf(strap to mapOf("sensor_connected" to 1, "sensor_disconnected status=133" to 1)),
            playback.eventsBySource
        )
    }

    @Test
    fun `unwritable trace destination never prevents a run from saving`() {
        val file = temporary.newFile("not-a-directory")
        val machine = started(true)
        val notes = CopyOnWriteArrayList<String>()
        DebugTrace(file, log = { notes.add(it) }).use {
            it.follow(machine.state)
            it.onSample(sample())
            machine.handle(EngineInput.Stop(Timestamp(2_000_000_000, 2000)))
            it.follow(machine.state)
        }
        assertTrue(machine.state.run!!.isStopped)
        awaitNotes(notes) { list -> list.any { it.startsWith("debug trace stopped:") } }
    }

    @Test
    fun `a Health Services batch after screen-off does not overflow queue or end trace`() {
        val directory = File(temporary.root, "traces")
        val machine = started(true)
        val notes = CopyOnWriteArrayList<String>()
        DebugTrace(directory, log = { notes.add(it) }).use { trace ->
            trace.follow(machine.state)
            // Screen turned on after 70 s off: 490 samples in one batch (#135)
            val strap = SourceId.HEALTH_SERVICES
            for (i in 0 until 490) {
                trace.onSample(
                    HeartRateSample(
                        Timestamp(i * 1_000_000_000L, i * 1000L),
                        strap,
                        HeartRate(140 + (i % 20))
                    )
                )
            }
            machine.handle(EngineInput.Stop(Timestamp(500_000_000_000L, 500_000L)))
            trace.follow(machine.state)
        }
        val file = awaitLines(directory, 491)
        val trace = Trace.read(file.toPath())
        assertEquals(490, trace.records.size)
        assertFalse(trace.truncated)
        assertTrue("No samples should be dropped: $notes", notes.none { it.contains("dropped") })
        assertTrue("Trace should not have stopped: $notes", notes.none { it.contains("stopped") })
    }

    @Test
    fun `queue overflow drops and counts samples without disabling the trace`() {
        val directory = File(temporary.root, "traces")
        val machine = started(true)
        val notes = CopyOnWriteArrayList<String>()
        val capacity = 4
        // A small queue capacity forces overflow under a burst
        DebugTrace(directory, log = { notes.add(it) }, queueCapacity = capacity).use { trace ->
            trace.follow(machine.state)
            val strap = SourceId.HEALTH_SERVICES
            for (i in 0 until 100) {
                trace.onSample(
                    HeartRateSample(
                        Timestamp(i * 1_000_000_000L, i * 1000L),
                        strap,
                        HeartRate(150)
                    )
                )
            }
            // Allow worker to drain
            Thread.sleep(150)
            // Send another sample after drain: it must be accepted and written (trace not disabled)
            trace.onSample(
                HeartRateSample(
                    Timestamp(200_000_000_000L, 200_000L),
                    strap,
                    HeartRate(160)
                )
            )
            machine.handle(EngineInput.Stop(Timestamp(201_000_000_000L, 201_000L)))
            trace.follow(machine.state)
        }
        val file = directory.listFiles()?.singleOrNull()
        assertTrue("Trace file should exist", file != null && file.exists())
        val trace = Trace.read(file!!.toPath())
        assertTrue("Trace should contain records", trace.records.isNotEmpty())
        awaitNotes(notes) { list ->
            list.any { it.matches(Regex("debug trace: \\d+ samples dropped")) }
        }
        assertTrue(
            "Trace should not have stopped: $notes",
            notes.none {
                it.contains("debug trace stopped:")
            }
        )
    }

    @Test
    fun `size limit reached closes writer and logs debug trace stopped`() {
        val directory = File(temporary.root, "traces")
        val machine = started(true)
        val notes = CopyOnWriteArrayList<String>()
        DebugTrace(directory, log = { notes.add(it) }, maxTraceBytes = 500L).use { trace ->
            trace.follow(machine.state)
            val strap = SourceId.HEALTH_SERVICES
            for (i in 0 until 50) {
                trace.onSample(
                    HeartRateSample(
                        Timestamp(i * 1_000_000_000L, i * 1000L),
                        strap,
                        HeartRate(150)
                    )
                )
            }
            machine.handle(EngineInput.Stop(Timestamp(100_000_000_000L, 100_000L)))
            trace.follow(machine.state)
        }
        awaitNotes(notes) { list ->
            list.any { it.contains("debug trace stopped: size limit reached") }
        }
    }

    @Test
    fun `low disk space stops trace and logs to sensor log`() {
        val directory = File(temporary.root, "traces")
        val machine = started(true)
        val notes = CopyOnWriteArrayList<String>()
        // Require a huge minFreeBytes that exceeds available space
        DebugTrace(directory, log = { notes.add(it) }, minFreeBytes = Long.MAX_VALUE).use { trace ->
            trace.follow(machine.state)
            trace.onSample(sample())
            machine.handle(EngineInput.Stop(Timestamp(100_000_000_000L, 100_000L)))
            trace.follow(machine.state)
        }
        awaitNotes(notes) { list -> list.any { it.contains("debug trace stopped: free space <") } }
    }

    private fun awaitLines(directory: File, count: Int): File {
        val deadline = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < deadline) {
            val file = directory.listFiles()?.singleOrNull()
            if (file != null && file.readLines().size == count) return file
            Thread.sleep(10)
        }
        error("no trace with $count lines in $directory")
    }

    private fun awaitNotes(notes: List<String>, predicate: (List<String>) -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < deadline) {
            if (predicate(notes)) return
            Thread.sleep(10)
        }
        error("notes condition not satisfied within timeout: $notes")
    }

    private fun started(trace: Boolean) = RecordingStateMachine().also {
        it.handle(
            EngineInput.ConfigureWorkout(
                WorkoutSettings(runSettings = RunSettings(debugTrace = trace))
            )
        )
        it.handle(EngineInput.Prepare(Timestamp(0, 0)))
        it.handle(EngineInput.Start(Timestamp(0, 0)))
    }

    private fun sample(): Sample =
        HeartRateSample(Timestamp(1_000_000_000, 1000), SourceId.HEALTH_SERVICES, HeartRate(150))
}
