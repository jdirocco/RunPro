package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Distance
import com.runpro.core.model.LocationSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.SwitchReason
import com.runpro.core.recording.TestTime.at
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

/**
 * Issue #96 (ADR 0019): `watch:fused-location` backs up `watch:health-services` for location, distance and
 * speed. Health Services wins while it reports; every hand-over is a recorded switch (R5) and never pauses
 * the run (R4); distance continues from the new source's reading at the last counted step, so a hand-over
 * neither loses nor double counts distance (#134).
 */
class FusedLocationArbitrationTest {
    @Test
    fun `default priority is BLE, then Health Services, then fused location, then the IMU`() {
        val rule = SourcePolicy().forMetric(Metric.DISTANCE)
        val ranked = listOf(
            SourceId.DERIVED,
            SourceId.WATCH_IMU,
            FUSED,
            WATCH,
            FOOTPOD
        ).sortedBy(rule::rank)
        assertEquals(listOf(FOOTPOD, WATCH, FUSED, SourceId.WATCH_IMU, SourceId.DERIVED), ranked)
    }

    @Test
    fun `fused covers Health Services acquiring, hands over on its fix and takes back on loss`() {
        val machine = runningMachine()
        // 0-10 s: Health Services still acquiring (urban canyon); only the fused source reports.
        (0..10).forEach { s -> machine.feed(loc(s, FUSED), dist(s, 3.0 * s, FUSED)) }
        assertEquals(FUSED, machine.state.activeSources[Metric.LOCATION])
        assertEquals(FUSED, machine.state.activeSources[Metric.DISTANCE])
        // 10-20 s: Health Services gets its fix; both report, Health Services wins.
        (10..20).forEach { s ->
            if (s > 10) machine.feed(loc(s, FUSED), dist(s, 3.0 * s, FUSED))
            machine.feed(loc(s), dist(s, 500.0 + 3.0 * (s - 10)), tick(s))
        }
        assertEquals(WATCH, machine.state.activeSources[Metric.LOCATION])
        assertEquals(WATCH, machine.state.activeSources[Metric.DISTANCE])
        // 20.5 s: Health Services loses the fix; the fused source, still fresh, takes over at once.
        machine.handle(EngineInput.SensorReceived(SensorEvent.GpsLost(at(20.5), WATCH)))
        (21..30).forEach { s -> machine.feed(loc(s, FUSED), dist(s, 3.0 * s, FUSED), tick(s)) }
        assertEquals(FUSED, machine.state.activeSources[Metric.LOCATION])
        assertEquals(RunPhase.RUNNING, machine.state.phase)

        val distanceSwitches = machine.switches(Metric.DISTANCE)
        assertEquals(
            listOf(
                Triple(null, FUSED, SwitchReason.HIGHER_PRIORITY),
                Triple(FUSED, WATCH, SwitchReason.HIGHER_PRIORITY),
                Triple(WATCH, FUSED, SwitchReason.STALE)
            ),
            distanceSwitches.map { Triple(it.from, it.to, it.reason) }
        )
        assertEquals(listOf(at(0), at(10), at(20.5)), distanceSwitches.map { it.time })
        assertEquals(
            distanceSwitches.map { it.from to it.to },
            machine.switches(Metric.LOCATION).map { it.from to it.to }
        )
        // Fused 0-10 s (30 m), Health Services 10-20 s (30 m), fused 20-30 s (30 m): each counter counts
        // only its own increments, never the other's offset. The hand-over at 20.5 s continues from the fused
        // reading at 20 s, the end of the last counted step, so the second 20-21 s is not lost (#134).
        assertEquals(90.0, machine.state.totals.distance.meters, 1e-9)
        assertTrue(machine.state.run!!.events.none { it is RunEvent.Paused })
    }

    @Test
    fun `a screen-off batch round trip through fused location loses no distance (#134)`() {
        val machine = runningMachine()

        // 2.5 m/s throughout; the two counters have different offsets.
        fun hs(s: Int) = dist(s, 1000.0 + 2.5 * s)
        fun fused(s: Int) = dist(s, 2.5 * s, FUSED)
        (0..10).forEach { s -> machine.feed(hs(s), fused(s), tick(s)) }
        // Screen off 11-30 s: Health Services holds its data back, fused location stays live.
        (11..30).forEach { s -> machine.feed(fused(s), tick(s)) }
        assertEquals(FUSED, machine.state.activeSources[Metric.DISTANCE])
        // Screen on at 31 s: the batch arrives with its measurement times, then live data again.
        (11..30).forEach { s -> machine.feed(hs(s)) }
        (31..40).forEach { s -> machine.feed(hs(s), fused(s), tick(s)) }
        assertEquals(WATCH, machine.state.activeSources[Metric.DISTANCE])

        assertEquals(
            listOf(null to WATCH, WATCH to FUSED, FUSED to WATCH),
            machine.switches(Metric.DISTANCE).map { it.from to it.to }
        )
        assertEquals(100.0, machine.state.totals.distance.meters, 1e-9)
        assertEquals(40.seconds, machine.state.totals.moving)
    }

    @Test
    fun `fused location never displaces a footpod for distance`() {
        val machine = runningMachine()
        (0..10).forEach { s ->
            machine.feed(dist(s, 3.1 * s, FOOTPOD), dist(s, 3.0 * s, FUSED), tick(s))
        }
        assertEquals(FOOTPOD, machine.state.activeSources[Metric.DISTANCE])
        assertEquals(
            listOf(null to FOOTPOD),
            machine.switches(Metric.DISTANCE).map {
                it.from to
                    it.to
            }
        )
        assertEquals(31.0, machine.state.totals.distance.meters, 1e-9)
    }

    @Test
    fun `a silent fused source with no replacement records no switch and no distance`() {
        val machine = runningMachine()
        (0..5).forEach { s -> machine.feed(loc(s, FUSED), dist(s, 3.0 * s, FUSED)) }
        // Coarse fixes are rejected by the gate, so nothing arrives for 30 s.
        (6..36).forEach { s -> machine.feed(tick(s)) }
        assertEquals(null, machine.state.activeSources[Metric.DISTANCE])
        assertEquals(1, machine.switches(Metric.DISTANCE).size)
        assertEquals(15.0, machine.state.totals.distance.meters, 1e-9)
        assertEquals(RunPhase.RUNNING, machine.state.phase)
    }

    @Test
    fun `a stale takeover keeps the fused positions of the stale window (#145)`(
        @TempDir dir: Path
    ) {
        val file = dir.resolve("stale-window.journal")
        val session =
            RecordingSession(journal = JournalWriter.create(file), runIds = {
                RunId("stale-window")
            })
        listOf(prepare(0), start(0)).forEach(session::handle)
        // Health Services reports until 10 s, then batches with the screen off; fused location stays live.
        (0..40).forEach { s ->
            session.handle(tick(s))
            if (s <= 10) session.handle(loc(s))
            session.handle(loc(s, FUSED))
        }
        val switch = session.state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
            .last { it.metric == Metric.LOCATION }
        assertEquals(WATCH to FUSED, switch.from to switch.to)
        assertEquals(SwitchReason.STALE, switch.reason)
        // Dated at the first fused position after the last Health Services one, not when the timeout fired.
        assertEquals(at(11.0), switch.time)
        // The batch of the replaced source arrives late and stays out (ADR 0013).
        (11..20).forEach { s -> assertFalse(session.handle(loc(s))) }
        session.handle(stop(41))
        assertTrue(session.state.journalSaved)

        // Every second has a position, and recovery admits the same samples (R2, R4).
        val recorded = RecordedRun.from(JournalReader.read(file))
        val seconds = recorded.samples.map { it.sample }.filterIsInstance<LocationSample>()
            .map { it.time.elapsedSince(at(0.0)).inWholeSeconds }
        assertEquals((0L..40L).toList(), seconds.distinct().sorted())
        assertEquals(session.state.totals, recorded.state.totals)
    }

    @Test
    fun `held backup samples older than the last admitted one are not replayed`() {
        val machine = runningMachine()
        // Fused reports first, Health Services takes over at 5 s and stays live until 12 s.
        (0..4).forEach { s -> machine.feed(tick(s), loc(s, FUSED)) }
        (5..12).forEach { s -> machine.feed(tick(s), loc(s, FUSED), loc(s)) }
        (13..30).forEach { s -> machine.feed(tick(s), loc(s, FUSED)) }
        val back = machine.switches(Metric.LOCATION).last()
        assertEquals(WATCH to FUSED, back.from to back.to)
        assertEquals(at(13.0), back.time)
    }

    private fun loc(seconds: Number, source: SourceId = WATCH) = EngineInput.SampleReceived(
        LocationSample(
            TestTime.at(seconds.toDouble()),
            source,
            latitude = 45.47 + seconds.toDouble() * 1e-5,
            longitude = 9.18,
            horizontalAccuracy = Distance(5.0)
        )
    )

    private fun RecordingStateMachine.switches(metric: Metric) =
        state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>().filter {
            it.metric == metric
        }

    private companion object {
        val FUSED = SourceId.FUSED_LOCATION
    }
}
