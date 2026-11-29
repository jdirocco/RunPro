package com.runpro.tools.replay

import com.runpro.core.model.ModelJson
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.tools.replay.Fixtures.strap
import com.runpro.tools.replay.Fixtures.watch
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** A field trace as the watch writes it ("Record debug trace", #20) plays back with `:tools:replay`. */
class TraceReportTest {
    @TempDir
    lateinit var dir: Path

    /** The exact lines the watch's DebugTrace writes: plain JSONL, its own header, model JSON records. */
    private fun watchTrace(cut: Boolean = false): Path {
        val lines = buildList {
            add("""{"type":"trace_header","version":1,"name":"run-1","device":"Wear OS"}""")
            Fixtures.trace.records.forEach { record ->
                add(
                    when (record) {
                        is TraceRecord.SampleRecord ->
                            ModelJson.json.encodeToString(Sample.serializer(), record.sample)

                        is TraceRecord.EventRecord ->
                            ModelJson.json.encodeToString(SensorEvent.serializer(), record.event)

                        is TraceRecord.ImuRecord -> error("no IMU in the watch trace")
                    }
                )
            }
        }
        val text = lines.joinToString("\n", postfix = "\n") + if (cut) """{"type":"spe""" else ""
        return dir.resolve("run-1-123.jsonl").also { it.writeText(text) }
    }

    @Test
    fun `a watch trace plays back every record to its sources`() {
        val playback = TraceReport.play(Trace.read(watchTrace()))
        assertEquals(8, playback.delivered)
        assertEquals(mapOf(strap to 2, watch to 4), playback.samplesBySource)
        assertEquals(
            mapOf(strap to mapOf("sensor_connected" to 1, "sensor_disconnected status=133" to 1)),
            playback.eventsBySource
        )
        val text = TraceReport.describe("run-1-123.jsonl", playback)
        assertTrue(
            text.startsWith("run-1-123.jsonl: trace 'run-1' from Wear OS, 8 records over 3s"),
            text
        )
        assertTrue(text.contains("played back 8 of 8 records"), text)
        assertTrue(
            text.contains(
                "$strap: 2 samples, sensor_connected ×1, sensor_disconnected status=133 ×1"
            ),
            text
        )
    }

    @Test
    fun `a trace cut by a killed watch still plays back and says so`() {
        val playback = TraceReport.play(Trace.read(watchTrace(cut = true)))
        assertEquals(8, playback.delivered)
        assertTrue(TraceReport.describe("cut.jsonl", playback).contains("truncated"))
    }

    @Test
    fun `the command line compresses a field trace for testdata`() {
        val source = watchTrace()
        val out = dir.resolve("out")
        TraceReport.runCommandLine(arrayOf(source.toString(), "--gzip", out.toString()))
        val compressed = out.resolve("run-1-123.jsonl.gz")
        assertTrue(compressed.exists())
        assertEquals(Trace.read(source), Trace.read(compressed))
    }
}
