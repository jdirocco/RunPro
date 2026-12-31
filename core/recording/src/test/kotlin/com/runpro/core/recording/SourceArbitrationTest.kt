package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.SwitchReason
import com.runpro.core.recording.TestTime.at
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

class SourceArbitrationTest {
    @Test
    fun `fresh strap wins then falls back and returns without recording commands`() {
        val machine = runningMachine()
        machine.feed(hr(0, 100), hr(0, 150, STRAP), hr(4, 101), tick(5))
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        assertEquals(RunPhase.RUNNING, machine.state.phase)
        machine.feed(hr(6, 102), hr(7, 151, STRAP))
        assertEquals(STRAP, machine.state.activeSources[Metric.HEART_RATE])
        assertEquals(HeartRate(151), machine.state.current.heartRate)
        assertEquals(
            listOf(null to WATCH, WATCH to STRAP, STRAP to WATCH, WATCH to STRAP),
            machine.state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>().map {
                it.from to it.to
            }
        )
        assertEquals(SwitchReason.STALE, machine.switches()[2].reason)
        assertEquals(SwitchReason.HIGHER_PRIORITY, machine.switches().last().reason)
    }

    @Test
    fun `no data clears the active source and value once even while paused`() {
        val machine = runningMachine()
        machine.feed(hr(0, 150, STRAP), pause(1), tick(5), tick(6))
        assertEquals(RunPhase.PAUSED, machine.state.phase)
        assertNull(machine.state.activeSources[Metric.HEART_RATE])
        assertNull(machine.state.current.heartRate)
        // The silent strap keeps the metric (#108): only the initial selection is a recorded switch.
        assertEquals(1, machine.switches().size)
        machine.feed(resume(7), hr(8, 140))
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        assertEquals(STRAP to WATCH, machine.switches().last().let { it.from to it.to })
        assertEquals(SwitchReason.STALE, machine.switches().last().reason)
        assertEquals(2.seconds, machine.state.totals.timer)
    }

    @Test
    fun `priority lists and timeouts are independent for each metric`() {
        val config = EngineConfig(
            sourcePolicy = SourcePolicy(
                mapOf(
                    Metric.HEART_RATE to MetricSourcePolicy(listOf(WATCH, STRAP), 20.seconds),
                    Metric.CADENCE to MetricSourcePolicy(listOf(FOOTPOD, WATCH), 2.seconds)
                )
            )
        )
        val machine = runningMachine(config)
        machine.feed(hr(0, 100), hr(0, 150, STRAP), cad(0, 170.0, FOOTPOD), cad(1, 160.0))
        machine.feed(tick(2))
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        assertEquals(WATCH, machine.state.activeSources[Metric.CADENCE])
        assertEquals(HeartRate(100), machine.state.current.heartRate)
    }

    @Test
    fun `disconnect and lost contact invalidate data but connect alone cannot restore it`() {
        val machine = runningMachine()
        machine.feed(hr(0, 100), hr(0, 150, STRAP))
        machine.handle(EngineInput.SensorReceived(SensorEvent.Disconnected(at(1), STRAP, 133)))
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        machine.handle(EngineInput.SensorReceived(SensorEvent.Connected(at(2), STRAP)))
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        machine.feed(hr(3, 151, STRAP), hr(4, 101))
        assertFalse(machine.handle(hr(4, 0, STRAP)))
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        assertTrue(machine.handle(hr(5, 152, STRAP)))
    }

    @Test
    fun `stale and out of order backup samples cannot reclaim a metric`() {
        val machine = runningMachine()
        machine.feed(hr(0, 150, STRAP), hr(5, 100), tick(6))
        assertFalse(machine.handle(hr(1, 160, STRAP)))
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        assertFalse(machine.handle(hr(4, 90)))
        assertEquals(HeartRate(100), machine.state.current.heartRate)
    }

    @Test
    fun `distance and elevation start new segments across switches with different offsets`() {
        val machine = runningMachine()
        machine.feed(
            dist(0, 1000.0, FOOTPOD), dist(1, 1003.0, FOOTPOD),
            dist(4, 5000.0), tick(6), dist(6, 5006.0), dist(7, 5009.0),
            dist(8, 2000.0, FOOTPOD), dist(9, 2003.0, FOOTPOD),
            elev(10, 100.0), elev(11, 103.0), elev(12, 1000.0, FOOTPOD),
            elev(13, 1003.0, FOOTPOD)
        )
        // Footpod 0-1 s (3 m); the watch from its own reading at 4 s, taken before the switch at 6 s, to 7 s
        // (9 m, #134); the footpod again 8-9 s (3 m): its jump from 1003 to 2000 m is no distance, so it
        // starts a new segment. No counter offset is ever added.
        assertEquals(15.0, machine.state.totals.distance.meters)
        assertEquals(6.0, machine.state.totals.ascent.meters)
    }

    @Test
    fun `a fresh backup slightly older than the last strap reading is eligible on disconnect`() {
        val machine = runningMachine()
        machine.feed(hr(1, 100), hr(1.25, 150, STRAP))
        machine.handle(EngineInput.SensorReceived(SensorEvent.Disconnected(at(1.5), STRAP)))
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
    }

    @Test
    fun `old disconnect reports do not invalidate newer measurements`() {
        val machine = runningMachine()
        machine.feed(hr(1, 100), hr(2, 150, STRAP))
        machine.handle(EngineInput.SensorReceived(SensorEvent.Disconnected(at(1), STRAP)))
        assertEquals(STRAP, machine.state.activeSources[Metric.HEART_RATE])
    }

    @Test
    fun `a late batch from the only source fills the screen-off gap (#108)`() {
        val machine = runningMachine()
        machine.feed(hr(0, 100), dist(0, 0.0), dist(1, 1.5))
        // Screen off: the service keeps ticking, Health Services holds its updates back.
        (2..60).forEach { machine.handle(tick(it)) }
        assertNull(machine.state.activeSources[Metric.HEART_RATE])
        assertNull(machine.state.activeSources[Metric.DISTANCE])
        assertNull(machine.state.current.heartRate)
        // Screen on: the batch arrives with its original measurement times.
        (2..60).forEach { second ->
            assertTrue(machine.handle(hr(second, 100 + second)), "hr at $second")
        }
        (2..60).forEach { second ->
            assertTrue(machine.handle(dist(second, 1.5 * second)), "distance at $second")
        }
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        assertEquals(HeartRate(160), machine.state.current.heartRate)
        assertEquals(90.0, machine.state.totals.distance.meters, 1e-9)
        assertEquals(60.seconds, machine.state.totals.moving)
        assertEquals(HeartRate(160), machine.state.totals.maxHeartRate)
        // Each value held until the next one: 100 for 2 s, then 102..159 for 1 s each.
        assertEquals(129.5, machine.state.totals.averageHeartRate!!.bpm.toDouble(), 1.0)
        // Silence of the only source is not a source switch: no decision blocks the batch (R5).
        assertEquals(
            listOf(null to WATCH),
            machine.switches().filter { it.metric == Metric.HEART_RATE }.map { it.from to it.to }
        )
        assertEquals(RunPhase.RUNNING, machine.state.phase)
    }

    @Test
    fun `distance covered while the only source was silent counts when it reports again`() {
        val machine = runningMachine()
        machine.feed(dist(0, 0.0), dist(1, 1.5))
        (2..40).forEach { machine.handle(tick(it)) }
        assertTrue(machine.handle(dist(40, 60.0)))
        assertEquals(60.0, machine.state.totals.distance.meters, 1e-9)
    }

    @Test
    fun `a late batch from a source that a backup replaced stays out`() {
        val machine = runningMachine()
        machine.feed(hr(0, 150, STRAP), hr(0, 100))
        (1..10).forEach { second -> machine.feed(tick(second), hr(second, 100)) }
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        assertFalse(machine.handle(hr(6, 155, STRAP)))
        assertEquals(HeartRate(100), machine.state.current.heartRate)
    }

    @Test
    fun `a batching watch without a backup stays the active source between batches (#302)`() {
        val machine = runningMachine()
        machine.feed(speed(0, 3.0))
        for (delivery in 20..200 step 20) {
            (delivery - 19..delivery).forEach { second ->
                machine.feed(tick(second))
                assertEquals(WATCH, machine.state.activeSources[Metric.SPEED], "at $second s")
            }
            // Only a fresh reading is shown: the value still clears at the stale timeout.
            assertNull(machine.state.current.speed)
            (delivery - 19..delivery).forEach { assertTrue(machine.handle(speed(it, 3.0))) }
            assertEquals(3.0, machine.state.current.speed?.metersPerSecond)
        }
        assertEquals(1, machine.switches().size)
    }

    @Test
    fun `a silent watch leaves the active sources after the batch window (#302)`() {
        val machine = runningMachine()
        machine.feed(speed(0, 3.0), tick(29))
        assertEquals(WATCH, machine.state.activeSources[Metric.SPEED])
        machine.feed(tick(30))
        assertNull(machine.state.activeSources[Metric.SPEED])
        machine.feed(speed(31, 3.0))
        assertEquals(WATCH, machine.state.activeSources[Metric.SPEED])
    }

    @Test
    fun `a silent BLE sensor without a backup still leaves at the stale timeout (#302)`() {
        val machine = runningMachine()
        machine.feed(hr(0, 150, STRAP), speed(0, 3.0, FOOTPOD), tick(4))
        assertEquals(
            mapOf(Metric.HEART_RATE to STRAP, Metric.SPEED to FOOTPOD),
            machine.state.activeSources
        )
        machine.feed(tick(5))
        assertEquals(emptyMap(), machine.state.activeSources)
    }

    @Test
    fun `a backup still replaces a batching watch at the stale timeout (#302)`() {
        val machine = runningMachine()
        machine.feed(speed(0, 3.0), speed(4, 3.1, SourceId.FUSED_LOCATION), tick(5))
        assertEquals(SourceId.FUSED_LOCATION, machine.state.activeSources[Metric.SPEED])
        assertEquals(SwitchReason.STALE, machine.switches().last().reason)
    }

    @Test
    fun `a reported loss or lost contact ends the batch window at once (#302)`() {
        val machine = runningMachine()
        machine.feed(speed(0, 3.0), hr(0, 100), tick(6))
        assertEquals(setOf(Metric.SPEED, Metric.HEART_RATE), machine.state.activeSources.keys)
        machine.handle(EngineInput.SensorReceived(SensorEvent.GpsLost(at(7), WATCH)))
        assertEquals(setOf(Metric.HEART_RATE), machine.state.activeSources.keys)
        machine.handle(hr(8, 0))
        assertEquals(emptyMap(), machine.state.activeSources)
    }

    @Test
    fun `a first Health Services batch delivered 18 s after start is recorded and recovered (#304)`(
        @TempDir dir: Path
    ) {
        val file = dir.resolve("first-late-batch.journal")
        val session = RecordingSession(journal = JournalWriter.create(file))
        session.use {
            session.handle(prepare(-10))
            session.handle(start(0))
            // A preferred strap starts at 10 s, clamping any later switch event time to >= 10 s.
            (1..18).forEach { second ->
                if (second >= 10) assertTrue(session.handle(hr(second, 150, STRAP)))
                session.handle(tick(second))
            }
            // First Health Services batch arrives at 18 s with 0..18 s distance and speed samples.
            (0..18).forEach { second ->
                assertTrue(
                    session.handle(dist(second, second * 1.5)),
                    "distance at $second s"
                )
                assertTrue(
                    session.handle(speed(second, 1.5)),
                    "speed at $second s"
                )
            }
            session.handle(stop(19))
        }

        assertEquals(27.0, session.state.totals.distance.meters, 1e-9)
        assertEquals(18.seconds, session.state.totals.moving)
        val switches = session.state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
        assertEquals(
            listOf(
                Metric.HEART_RATE to STRAP,
                Metric.DISTANCE to WATCH,
                Metric.SPEED to WATCH
            ),
            switches.map { it.metric to it.to }
        )

        assertTrue(session.state.journalSaved)
        val recovered = RecordedRun.from(JournalReader.read(file))
        // 9 HR samples (10..18 s) + 19 distance samples (0..18 s) + 19 speed samples (0..18 s).
        assertEquals(9 + 19 + 19, recovered.samples.size)
        assertEquals(session.state.run!!.events, recovered.run.events)
        assertEquals(session.state.totals, recovered.state.totals)
    }

    @Test
    fun `a stale first Health Services batch counts without showing stale values (#304)`() {
        val machine = runningMachine()
        (1..16).forEach { machine.handle(tick(it)) }
        (0..10).forEach { second ->
            assertTrue(machine.handle(hr(second, 120 + second)), "hr at $second s")
            assertTrue(machine.handle(dist(second, second * 2.0)), "distance at $second s")
        }
        assertNull(machine.state.current.heartRate)
        assertEquals(WATCH, machine.state.activeSources[Metric.HEART_RATE])
        assertEquals(WATCH, machine.state.activeSources[Metric.DISTANCE])
        assertEquals(20.0, machine.state.totals.distance.meters, 1e-9)
        assertEquals(HeartRate(130), machine.state.totals.maxHeartRate)
    }

    @Test
    fun `a live preferred or backup source wins over a late first Health Services batch (#304)`() {
        val machine = runningMachine()
        (0..15).forEach { second ->
            assertTrue(machine.handle(hr(second, 150, STRAP)))
            assertTrue(machine.handle(dist(second, second * 2.0, SourceId.FUSED_LOCATION)))
            machine.handle(tick(second))
        }
        // Health Services delivers its first batch at 15 s (0..15 s).
        // Preferred STRAP keeps HR and rejects all late Health Services HR samples.
        (0..15).forEach { second ->
            assertFalse(machine.handle(hr(second, 110)), "hs hr at $second s")
        }
        assertEquals(STRAP, machine.state.activeSources[Metric.HEART_RATE])
        assertEquals(
            listOf(null to STRAP),
            machine.switches().filter { it.metric == Metric.HEART_RATE }.map { it.from to it.to }
        )

        // Live backup FUSED_LOCATION keeps distance for 0..14 s; Health Services only wins once at 15 s.
        (0..14).forEach { second ->
            assertFalse(machine.handle(dist(second, second * 1.5)), "hs dist at $second s")
        }
        assertTrue(machine.handle(dist(15, 22.5)))
        assertEquals(WATCH, machine.state.activeSources[Metric.DISTANCE])
        assertEquals(
            listOf(null to SourceId.FUSED_LOCATION, SourceId.FUSED_LOCATION to WATCH),
            machine.switches().filter { it.metric == Metric.DISTANCE }.map { it.from to it.to }
        )
    }

    private fun RecordingStateMachine.switches() =
        state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
}
