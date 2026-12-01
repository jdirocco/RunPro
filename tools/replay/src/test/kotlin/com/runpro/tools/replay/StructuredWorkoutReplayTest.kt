package com.runpro.tools.replay

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.journal.MonotonicClock
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.Pace
import com.runpro.core.model.RunSettings
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.Timestamp
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.JournalRecovery
import com.runpro.core.recording.LapTotals
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RecordingEngine
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.core.recording.RecoveryMode
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.io.TempDir

/** #152: the committed structured workout trace through real engines and journals, with and without crashes. */
class StructuredWorkoutReplayTest {
    private val trace = Trace.read(
        Path.of(System.getProperty("runpro.traces")).resolve(SyntheticTraces.STRUCTURED)
    )
    private val start = trace.records.first().time
    private val settings = WorkoutSettings(
        structuredWorkout = SyntheticTraces.structuredWorkout,
        runSettings = RunSettings(
            profile = UserProfile(maxHeartRate = 190, thresholdPace = Pace(250.0))
        )
    )

    @Test
    fun `the structured trace produces the expected laps intensities and steps`(
        @TempDir dir: Path
    ) {
        val state = record(dir.resolve("run.journal"))

        assertEquals(RunPhase.STOPPED, state.phase)
        assertEquals(
            listOf(LapTrigger.TIME) +
                List(4) { listOf(LapTrigger.DISTANCE, LapTrigger.TIME) }.flatten() +
                listOf(LapTrigger.MANUAL, LapTrigger.TIME, LapTrigger.STOP),
            state.laps.map { it.lap.trigger }
        )
        assertEquals(
            listOf(StepIntensity.WARMUP) +
                List(4) { listOf(StepIntensity.ACTIVE, StepIntensity.RECOVERY) }.flatten() +
                listOf(StepIntensity.REST, StepIntensity.COOLDOWN, null),
            state.laps.map { it.step?.intensity }
        )
        assertEquals((0..10).toList() + listOf(null), state.laps.map { it.step?.index })
        // Time steps close exactly on the active timer.
        val timers = state.laps.map { it.totals.timer.inWholeSeconds.toInt() }
        assertEquals(600, timers[0])
        assertEquals(List(4) { 120 }, listOf(2, 4, 6, 8).map(timers::get))
        assertEquals(300, timers[10])
        // Distance steps close at the first sample past 1 km, one second of running at most later.
        listOf(1, 3, 5, 7).forEach { lap ->
            val meters = state.laps[lap].totals.distance.meters
            assertTrue(meters >= 1000.0 && meters < 1005.0, "lap $lap: $meters m")
            assertTrue(timers[lap] in 235..260, "lap $lap: ${timers[lap]} s")
        }
        // The lap press ended the drills step.
        assertEquals(
            start + SyntheticTraces.STRUCTURED_LAP_PRESS_SECONDS.seconds,
            state.laps[9].lap.end
        )
        assertEquals(2640.seconds, state.totals.timer)
    }

    @Test
    fun `targets are resolved at start from the profile snapshot`() {
        val workout = SyntheticTraces.structuredWorkout
        val machine = RecordingStateMachine()
        machine.handle(EngineInput.ConfigureWorkout(settings))
        machine.handle(EngineInput.Prepare(start))
        machine.handle(EngineInput.Start(start))
        assertEquals(workout.name, machine.state.workout!!.workoutName)
        assertEquals(11, machine.state.workout!!.stepCount)
        // Z2 of max HR 190: from 60% (114) up to one below the 70% zone 3 bound (133).
        assertEquals(ResolvedTarget.HeartRateBounds(114, 132), machine.state.workout!!.target)
    }

    @Test
    fun `crashes mid-step rebuild the same steps laps and intensities`(@TempDir dir: Path) {
        val baseline = record(dir.resolve("baseline.journal"))
        // Mid warm-up, mid first 1 km, mid second recovery, during the drills, mid cool-down.
        val deaths = listOf(300.4, 720.7, 1250.2, 2150.9, 2400.3).map { start + it.seconds }
        val file = dir.resolve("chaos.journal")
        val crashed = record(file, deaths)

        assertEquals(baseline.laps.size, crashed.laps.size)
        assertEquals(baseline.laps.map(::shape), crashed.laps.map(::shape))
        baseline.laps.zip(crashed.laps).forEachIndexed { i, (want, got) ->
            val drift = (want.totals.timer - got.totals.timer).absoluteValue
            assertTrue(
                drift <= 1.seconds,
                "lap $i timer ${want.totals.timer} vs ${got.totals.timer}"
            )
        }
        assertEquals(baseline.totals.timer, crashed.totals.timer)
        assertEquals(baseline.totals.distance.meters, crashed.totals.distance.meters, 0.01)
        // Export rebuilds the very same laps from the journal.
        val exported = RecordedRun.from(JournalReader.read(file))
        assertEquals(crashed.laps, exported.state.laps)
    }

    private fun shape(lap: LapTotals) =
        Triple(lap.lap.trigger, lap.step?.index, lap.step?.intensity)

    /** Records the trace into [file] with the lap press and stop, killing the process at each of [deaths]. */
    private fun record(file: Path, deaths: List<Timestamp> = emptyList()): RunState {
        var now = start.elapsedRealtimeNanos
        val clock = MonotonicClock { now }
        fun engine(factory: () -> RecordingSession) =
            RecordingEngine(dispatcher = Dispatchers.Unconfined, sessionFactory = factory)
        var engine = engine { RecordingSession(journal = JournalWriter.create(file, clock)) }
        engine.submit(EngineInput.ConfigureWorkout(settings))
        engine.submit(EngineInput.Prepare(start))
        engine.submit(EngineInput.Start(start))
        val press = start + SyntheticTraces.STRUCTURED_LAP_PRESS_SECONDS.seconds
        var pressed = false
        val pendingDeaths = ArrayDeque(deaths)
        val listener = object : SensorListener {
            override fun onSample(sample: Sample) {
                now = maxOf(now, sample.time.elapsedRealtimeNanos)
                while (pendingDeaths.isNotEmpty() && sample.time >= pendingDeaths.first()) {
                    pendingDeaths.removeFirst()
                    engine.close() // Abort: unflushed samples are lost.
                    engine = engine {
                        JournalRecovery.restore(file, RecoveryMode.RESUME_SAME_BOOT, clock = clock)
                    }
                }
                if (!pressed && sample.time >= press) {
                    pressed = true
                    assertTrue(engine.submit(EngineInput.MarkLap(press)))
                }
                engine.submit(EngineInput.SampleReceived(sample))
                engine.submit(EngineInput.Tick(sample.time))
            }

            override fun onEvent(event: SensorEvent) = Unit
        }
        val replayer = Replayer(trace)
        replayer.sources.forEach { it.start(listener) }
        replayer.run()
        assertTrue(engine.submit(EngineInput.Stop(start + 2640.seconds)))
        val state = engine.state.value
        engine.close()
        return state
    }
}
