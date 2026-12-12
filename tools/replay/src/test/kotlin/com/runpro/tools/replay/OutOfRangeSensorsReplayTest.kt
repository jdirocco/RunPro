package com.runpro.tools.replay

import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.BleSensorLink
import com.runpro.core.ble.BondState
import com.runpro.core.ble.GattDevicePort
import com.runpro.core.ble.GattOperation
import com.runpro.core.ble.GattRequest
import com.runpro.core.ble.PairedSensor
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RunPhase
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** #259: original F3/F4 log, including restarts and two reboots; no debug trace was captured. */
class OutOfRangeSensorsReplayTest {
    @Test
    fun `absent paired sensors retry slowly without changing recording R4`() {
        val path = Path.of(System.getProperty("runpro.traces"), TRACE)
        val reader = GZIPInputStream(Files.newInputStream(path)).bufferedReader()
        val lines = reader.use { it.readLines() }
        for (sensor in SENSORS) {
            val windows = mutableListOf<MutableList<Line>>()
            lines.forEach { raw ->
                val (_, monotonic, message) = raw.split(" ", limit = 3)
                if (!message.startsWith("${sensor.source.value} session=")) return@forEach
                val line = Line(Math.round(monotonic.drop(1).toDouble() * 1_000), message)
                if ("session=1 " in message && "-> CONNECTING:" in message) {
                    windows += mutableListOf<Line>()
                }
                windows.last() += line
            }
            // Never combine session ids or monotonic clocks across boots.
            assertEquals(5, windows.size)
            val observed = windows.flatten()
            assertEquals(39, observed.count { "-> CONNECTING:" in it.message })
            assertEquals(38, observed.count { "CONNECT timeout" in it.message })
            assertTrue(observed.none { "-> DISCOVERING_SERVICES:" in it.message })

            val attempts = windows.sumOf { replay(sensor, it) }
            // Same observed windows: 22 requests instead of 39, with no connection callbacks at all.
            assertEquals(22, attempts, sensor.name)
        }
    }

    private fun replay(sensor: PairedSensor, window: List<Line>): Int {
        val port = AbsentPort()
        val backoffs = mutableListOf<String>()
        val link = BleSensorLink(sensor, port) { line ->
            if ("-> BACKOFF:" in line.message) backoffs += line.message
        }
        val events = mutableListOf<SensorEvent>()
        RecordingSession().use { run ->
            val start = window.first().millis
            val end = window.last().millis
            run.handle(EngineInput.Prepare(timestamp(start)))
            run.handle(EngineInput.Start(timestamp(start)))
            link.start(
                object : SensorListener {
                    override fun onSample(sample: Sample) = error("absent sensor sent a sample")

                    override fun onEvent(event: SensorEvent) {
                        events += event
                        run.handle(EngineInput.SensorReceived(event))
                    }
                },
                timestamp(start)
            )
            var now = start
            while (now < end) {
                now = minOf(now + 100, end)
                link.tick(timestamp(now))
                run.handle(EngineInput.Tick(timestamp(now)))
                assertEquals(RunPhase.RUNNING, run.state.phase)
                assertTrue(run.state.alerts.isEmpty())
            }
            link.stop(timestamp(end))
            assertEquals(RunPhase.RUNNING, run.state.phase)
            assertEquals((end - start) * 1_000_000, run.state.totals.elapsed.inWholeNanoseconds)
        }
        assertTrue(events.isEmpty())
        assertTrue(backoffs.any { "15000 ms after 3 consecutive connect timeouts" in it })
        assertEquals(0, link.status.drops)
        assertEquals(0, link.status.reconnects)
        assertTrue(port.open == null, "stop must close even an in-flight connect")
        return port.attempts
    }

    /** The field never completed CONNECT; every new client must follow a close. */
    private class AbsentPort : GattDevicePort {
        var attempts = 0
        var open: Long? = null

        override fun execute(request: GattRequest) {
            assertEquals(GattOperation.CONNECT, request.operation)
            assertEquals(null, open)
            assertEquals(attempts > 0, request.autoConnect)
            attempts++
            open = request.sessionId
        }

        override fun close(sessionId: Long) {
            assertEquals(open, sessionId)
            open = null
        }

        override fun refreshServiceCache(sessionId: Long) = error("no connection")

        override fun bondState() = BondState.NONE

        override fun removeBond() = false
    }

    private data class Line(val millis: Long, val message: String)

    private companion object {
        const val TRACE = "2026-12-12-out-of-range-sensors.sensor.log.gz"
        val SENSORS = listOf(
            PairedSensor.of("A0:9E:1A:D6:D2:10", BleSensorKind.HEART_RATE, "Polar H10"),
            PairedSensor.of("3C:E4:B0:73:DD:0B", BleSensorKind.FOOTPOD, "Zwift RunPod")
        )

        fun timestamp(millis: Long) = Timestamp(millis * 1_000_000, 1_765_300_000_000L + millis)
    }
}
