package com.runpro.tools.replay

import com.runpro.core.ble.BleConnectionState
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
import com.runpro.core.recording.AlertKind
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RunAlert
import com.runpro.core.recording.RunPhase
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Issue #242, sensor log of 2026-12-11 (Galaxy Watch 5 Pro, 50m41s outdoor run, AOD on, Polar H10 and a
 * Zwift RunPod paired). The RunPod accepted 92 connections and their CCCD writes but never sent one RSC
 * notification; 136 more connects timed out. Every silent session reported `Connected` then `Disconnected`,
 * so the run raised a lost/back alert pair on each, and the 8 s capped backoff reconnected 229 times while
 * the battery drained 22.5 %/h.
 *
 * The committed log is the field evidence (no debug trace was recorded). Its RunPod sessions are replayed
 * through a [BleSensorLink] with the field's own connect, discovery and subscription latencies, in the
 * field's order, feeding a running [RecordingSession] (R4, R8).
 */
class SilentFootpodReplayTest {
    private val log = FieldLog.read(Path.of(System.getProperty("runpro.traces"), TRACE))

    @Test
    fun `the field log holds the silent footpod and its event stream spams sensor alerts`() {
        val sessions = log.sessions()
        // The issue counts 93 silent sessions: one more happened in a warm-up cancelled just before.
        assertEquals(229, sessions.size)
        assertEquals(92, sessions.count { it.silent })
        assertEquals(136, sessions.count { it.connectMillis == null })
        assertEquals(92, log.runPod.count { it.message == "sensor_connected" })
        assertEquals(92, log.runPod.count { it.message == "sensor_disconnected" })

        // What the engine heard from the old link: 55 lost and 54 back alerts, only rate limited.
        val alerts = AlertRun(log.start).use { run ->
            log.runPod.forEach { line ->
                val time = timestamp(line.millis)
                run.until(line.millis)
                when (line.message) {
                    "sensor_connected" -> run.event(SensorEvent.Connected(time, RUN_POD.source))

                    "sensor_disconnected" ->
                        run.event(SensorEvent.Disconnected(time, RUN_POD.source, null))
                }
            }
            run.until(log.stop)
            run.alerts
        }
        assertTrue(alerts.count { it.kind == AlertKind.SENSOR_LOST } >= 50, "${alerts.size} alerts")
    }

    @Test
    fun `a silent footpod raises no alert and its retries slow down during the field run`() {
        val field = log.sessions()
        val port = FieldPort(field)
        val transitions = mutableListOf<Transition>()
        val link = BleSensorLink(RUN_POD, port) { line ->
            transitions += Transition(line.atMillis, line.sessionId, line.message)
        }
        val events = mutableListOf<SensorEvent>()
        val alerts = AlertRun(log.start).use { run ->
            link.start(
                object : SensorListener {
                    override fun onSample(sample: Sample) = error("the field RunPod sent no sample")

                    override fun onEvent(event: SensorEvent) {
                        events += event
                        run.event(event)
                    }
                },
                timestamp(log.start)
            )
            var now = log.start
            while (now < log.stop) {
                now += TICK_MILLIS
                port.due(now)?.let { link.completed(it, 0, timestamp(now)) }
                link.tick(timestamp(now))
                run.until(now)
            }
            link.stop(timestamp(now))
            run.alerts
        }

        assertTrue(events.isEmpty(), "events: $events")
        val sensorAlerts = setOf(AlertKind.SENSOR_LOST, AlertKind.SENSOR_BACK)
        assertTrue(alerts.none { it.kind in sensorAlerts }, "alerts: $alerts")
        assertEquals(0, link.status.drops)

        val replayed = sessionsOf(transitions)
        val fieldRadio = field.sumOf { it.radioMillis }
        val replayRadio = replayed.sumOf { it.radioMillis }
        // Field: 229 sessions and 1 233 s with a GATT client open. Replayed: 53 sessions, 277 s.
        assertTrue(replayed.size * 4 <= field.size, "${replayed.size} sessions")
        assertTrue(replayRadio * 4 <= fieldRadio, "radio $replayRadio ms vs field $fieldRadio ms")
        assertTrue(replayed.count { it.silent } >= 3, "the replay must reach the silent pattern")
    }

    /** A running session fed by the replay, ticked once a second, collecting every alert it raised. */
    private class AlertRun(start: Long) : AutoCloseable {
        private val session = RecordingSession()
        private var clock = start
        private val seen = linkedMapOf<Long, RunAlert>()
        val alerts: List<RunAlert> get() = seen.values.toList()

        init {
            session.handle(EngineInput.Prepare(timestamp(start)))
            session.handle(EngineInput.Start(timestamp(start)))
        }

        fun until(millis: Long) {
            while (clock + 1_000 <= millis) {
                clock += 1_000
                session.handle(EngineInput.Tick(timestamp(clock)))
                collect()
            }
        }

        fun event(event: SensorEvent) {
            session.handle(EngineInput.SensorReceived(event))
            collect()
        }

        private fun collect() {
            assertEquals(RunPhase.RUNNING, session.state.phase)
            session.state.alerts.forEach { seen[it.id] = it }
        }

        override fun close() = session.close()
    }

    /** A GATT that answers each connect like the field session of the same rank did. */
    private class FieldPort(private val field: List<FieldSession>) : GattDevicePort {
        private var attempt = -1
        private var pending: GattRequest? = null
        private var dueAt = Long.MAX_VALUE
        private var issuedAt = 0L
        private var lastTick = 0L

        fun due(now: Long): Long? {
            lastTick = now
            val request = pending?.takeIf { now >= dueAt } ?: return null
            pending = null
            return request.id
        }

        override fun execute(request: GattRequest) {
            if (request.operation == GattOperation.CONNECT) attempt++
            val session = field[attempt % field.size]
            val latency = when (request.operation) {
                GattOperation.CONNECT -> session.connectMillis
                GattOperation.DISCOVER_SERVICES -> session.discoverMillis
                GattOperation.SUBSCRIBE -> session.subscribeMillis
            }
            pending = request
            issuedAt = lastTick
            dueAt = latency?.let { issuedAt + it } ?: Long.MAX_VALUE
        }

        override fun close(sessionId: Long) {
            pending = null
        }

        override fun refreshServiceCache(sessionId: Long) = true

        override fun bondState() = BondState.NONE

        override fun removeBond() = false
    }

    private data class Line(val millis: Long, val message: String)

    private data class Transition(val millis: Long, val session: Long, val message: String)

    /**
     * One RunPod GATT session: how long each setup step took (null: it never completed), whether it
     * reached streaming without a notification and how long a GATT client was open.
     */
    private data class FieldSession(
        val connectMillis: Long?,
        val discoverMillis: Long?,
        val subscribeMillis: Long?,
        val silent: Boolean,
        val radioMillis: Long
    )

    /** The RunPod lines of the run in the committed sensor log, from Prepare to Stop. */
    private class FieldLog(val start: Long, val stop: Long, val runPod: List<Line>) {
        fun sessions(): List<FieldSession> = sessionsOf(
            runPod.mapNotNull { line ->
                val session = SESSION.find(line.message) ?: return@mapNotNull null
                Transition(line.millis, session.groupValues[1].toLong(), session.groupValues[2])
            }
        )

        companion object {
            fun read(path: Path): FieldLog {
                val reader = GZIPInputStream(Files.newInputStream(path)).bufferedReader()
                val lines = reader.useLines { text ->
                    text.map { raw ->
                        val (_, monotonic, message) = raw.split(" ", limit = 3)
                        Line(Math.round(monotonic.removePrefix("+").toDouble() * 1_000), message)
                    }.toList()
                }
                val stop = lines.last { it.message == "phase RUNNING -> STOPPED" }
                val start = lines.last {
                    it.message == "phase IDLE -> PREPARING" && it.millis < stop.millis
                }
                val runPod = lines
                    .filter { it.millis in start.millis..stop.millis }
                    .filter { it.message.startsWith(RUN_POD_PREFIX) }
                    .map { it.copy(message = it.message.removePrefix(RUN_POD_PREFIX)) }
                return FieldLog(start.millis, stop.millis, runPod)
            }
        }
    }

    private companion object {
        const val TRACE = "2026-12-11-silent-runpod.sensor.log.gz"
        const val TICK_MILLIS = 100L
        const val WALL_OFFSET = 1_765_300_000_000L
        val RUN_POD = PairedSensor.of("3C:E4:B0:73:DD:0B", BleSensorKind.FOOTPOD, "Zwift RunPod 0B")
        val RUN_POD_PREFIX = "${RUN_POD.source.value} "
        val SESSION = Regex("""^session=(\d+) (.*)$""")

        fun timestamp(millis: Long) = Timestamp(millis * 1_000_000, WALL_OFFSET + millis)

        /** Groups transitions (`FROM -> TO: reason`) by session, in order of their first transition. */
        fun sessionsOf(transitions: List<Transition>): List<FieldSession> =
            transitions.groupBy { it.session }.values.mapNotNull { steps ->
                fun at(to: BleConnectionState) =
                    steps.firstOrNull { it.message.substringBefore(":").endsWith("-> $to") }?.millis
                val connecting = at(BleConnectionState.CONNECTING) ?: return@mapNotNull null
                val discovering = at(BleConnectionState.DISCOVERING_SERVICES)
                val subscribing = at(BleConnectionState.SUBSCRIBING)
                val streaming = at(BleConnectionState.STREAMING)
                val closing = at(BleConnectionState.CLOSING) ?: steps.last().millis
                FieldSession(
                    connectMillis = discovering?.minus(connecting),
                    discoverMillis = subscribing?.let { it - discovering!! },
                    subscribeMillis = streaming?.let { it - subscribing!! },
                    silent = streaming != null &&
                        steps.none { "notifications restored" in it.message },
                    radioMillis = closing - connecting
                )
            }
    }
}
