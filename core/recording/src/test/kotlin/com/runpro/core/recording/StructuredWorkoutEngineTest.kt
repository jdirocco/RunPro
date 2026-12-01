package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.AlertSettings
import com.runpro.core.model.IntervalTarget
import com.runpro.core.model.IntervalWorkout
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.Pace
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

/** Structured workouts in the engine (#152, ADR 0025). */
class StructuredWorkoutEngineTest {
    /** Warm-up 10 s, 2 x (100 m + 5 s recovery), an open lap step, cool-down 4 s. */
    private val workout = StructuredWorkout(
        id = "test",
        name = "Test",
        items = listOf(
            WorkoutStep(intensity = StepIntensity.WARMUP, end = StepEnd.Time(10)),
            WorkoutRepeat(
                2,
                listOf(
                    WorkoutStep(end = StepEnd.Distance(100.0)),
                    WorkoutStep(intensity = StepIntensity.RECOVERY, end = StepEnd.Time(5))
                )
            ),
            WorkoutStep(name = "Drills", intensity = StepIntensity.REST, end = StepEnd.Lap),
            WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Time(4))
        )
    )

    @Test
    fun `steps end on time distance and lap button and the run keeps recording afterwards`() {
        val machine = configured(workout)
        machine.feed(dist(0, 0.0), tick(10)) // Warm-up ends on time.
        assertEquals(1, machine.state.workout!!.stepIndex)
        machine.feed(dist(11, 60.0), dist(12, 101.0)) // First admitted sample past 100 m.
        machine.feed(tick(17), dist(18, 101.0), dist(30, 205.0), tick(35))
        val progress = machine.state.workout!!
        assertEquals(5, progress.stepIndex)
        assertEquals("Drills", progress.step.step.name)
        assertNull(progress.remainingTime)
        assertNull(progress.remainingMeters)
        machine.feed(tick(60)) // A lap step never ends by itself.
        assertEquals(5, machine.state.workout!!.stepIndex)
        assertTrue(machine.handle(lap(61)))
        machine.feed(tick(70))
        assertTrue(machine.state.workout!!.completed)
        assertEquals(RunPhase.RUNNING, machine.state.phase)
        machine.feed(dist(80, 5000.0), tick(90)) // No free-run auto-laps after completion.
        assertEquals(
            listOf(
                LapTrigger.TIME,
                LapTrigger.DISTANCE,
                LapTrigger.TIME,
                LapTrigger.DISTANCE,
                LapTrigger.TIME,
                LapTrigger.MANUAL,
                LapTrigger.TIME,
                null
            ),
            machine.state.laps.map { it.lap.trigger }
        )
        assertEquals(
            listOf(10, 2, 5, 13, 5, 26, 4, 25),
            machine.state.laps.map { it.totals.timer.inWholeSeconds.toInt() }
        )
        assertEquals(
            listOf(0, 1, 2, 3, 4, 5, 6, null),
            machine.state.laps.map { it.step?.index }
        )
        assertEquals(
            listOf(
                StepIntensity.WARMUP,
                StepIntensity.ACTIVE,
                StepIntensity.RECOVERY,
                StepIntensity.ACTIVE,
                StepIntensity.RECOVERY,
                StepIntensity.REST,
                StepIntensity.COOLDOWN,
                null
            ),
            machine.state.laps.map { it.step?.intensity }
        )
        // After the last step a manual lap is a plain split.
        assertTrue(machine.handle(lap(95)))
        assertEquals(9, machine.state.laps.size)
    }

    @Test
    fun `the lap button advances every step type`() {
        val machine = configured(workout)
        machine.feed(dist(0, 0.0), lap(3)) // Time step.
        assertEquals(1, machine.state.workout!!.stepIndex)
        machine.feed(dist(5, 40.0), lap(6)) // Distance step, 40 m of 100.
        assertEquals(2, machine.state.workout!!.stepIndex)
        machine.feed(tick(7))
        assertEquals(4.seconds, machine.state.workout!!.remainingTime)
        // The next distance step counts from its own start.
        machine.feed(lap(8), dist(9, 120.0))
        assertEquals(3, machine.state.workout!!.stepIndex)
        assertEquals(20.0, machine.state.workout!!.remainingMeters!!, 1e-9)
        assertEquals(
            listOf(LapTrigger.MANUAL, LapTrigger.MANUAL, LapTrigger.MANUAL, null),
            machine.state.laps.map { it.lap.trigger }
        )
        assertEquals(listOf(0, 1, 2, 3), machine.state.laps.map { it.step?.index })
    }

    @Test
    fun `a lap press right after an automatic step change does not skip the next step`() {
        val machine = configured(workout)
        machine.feed(dist(0, 0.0), tick(9))
        // The press arrives 0.5 s after the warm-up ended, before the next tick: it ends the warm-up only.
        assertFalse(machine.handle(lap(10.5)))
        assertEquals(1, machine.state.workout!!.stepIndex)
        assertEquals(listOf(LapTrigger.TIME, null), machine.state.laps.map { it.lap.trigger })
        // Two seconds later the press is a real step change.
        assertTrue(machine.handle(lap(12)))
        assertEquals(2, machine.state.workout!!.stepIndex)
    }

    @Test
    fun `progress exposes repetition next step and the countdown of time and distance steps`() {
        val machine = configured(workout)
        machine.feed(dist(0, 0.0), tick(6))
        var progress = machine.state.workout!!
        assertEquals("Test", progress.workoutName)
        assertEquals(7, progress.stepCount)
        assertEquals(WorkoutStage.WARM_UP, progress.stage)
        assertNull(progress.countdown)
        assertEquals(1, progress.next!!.index)
        assertEquals(StepEnd.Distance(100.0), progress.next!!.step.end)
        machine.feed(tick(7.5))
        assertEquals(3, machine.state.workout!!.countdown)
        machine.feed(tick(9.2))
        assertEquals(1, machine.state.workout!!.countdown)
        machine.feed(tick(10), dist(11, 50.0))
        progress = machine.state.workout!!
        assertEquals(WorkoutStage.WORK, progress.stage)
        assertEquals(1, progress.repetition)
        assertEquals(2, progress.repetitions)
        assertNull(progress.countdown)
        machine.feed(dist(12, 56.0))
        assertEquals(3, machine.state.workout!!.countdown) // 44 m left.
        machine.feed(dist(13, 71.0))
        assertEquals(2, machine.state.workout!!.countdown) // 29 m left.
        machine.feed(dist(14, 86.0))
        assertEquals(1, machine.state.workout!!.countdown) // 14 m left.
    }

    @Test
    fun `pauses do not count toward time steps and sparse distance gives one lap`() {
        val machine = configured(workout)
        machine.feed(dist(0, 0.0), tick(4), pause(4), tick(30), resume(40), tick(46))
        assertEquals(1, machine.state.laps.count { !it.lap.isOpen })
        assertEquals(10.seconds, machine.state.laps[0].totals.timer)
        // A distance gap far beyond two distance steps closes only the current one.
        machine.feed(dist(47, 0.0), dist(60, 900.0))
        assertEquals(2, machine.state.laps.count { !it.lap.isOpen })
        assertEquals(2, machine.state.workout!!.stepIndex)
    }

    @Test
    fun `step targets are resolved from the profile snapshot with in below and above state`() {
        val settings = RunSettings(
            profile = UserProfile(maxHeartRate = 200, thresholdPace = Pace(240.0))
        )
        val machine = configured(targetWorkout(), settings)
        machine.feed(hr(0, 120), cad(0, 160.0), tick(1))
        var progress = machine.state.workout!!
        assertEquals(ResolvedTarget.HeartRateBounds(140, 150), progress.target)
        assertEquals(TargetStatus.BELOW, progress.targetStatus)
        assertEquals(CadenceTarget(170, 180), progress.cadence)
        assertEquals(TargetStatus.BELOW, progress.cadenceStatus)
        machine.feed(hr(2, 145), cad(2, 175.0))
        assertEquals(TargetStatus.IN, machine.state.workout!!.targetStatus)
        assertEquals(TargetStatus.IN, machine.state.workout!!.cadenceStatus)
        machine.feed(hr(3, 151))
        assertEquals(TargetStatus.ABOVE, machine.state.workout!!.targetStatus)

        machine.feed(lap(5), speed(6, 1000.0 / 300)) // 5:00/km against 4:00-4:10/km.
        progress = machine.state.workout!!
        assertEquals(ResolvedTarget.PaceBounds(240.0, 250.0), progress.target)
        assertEquals(TargetStatus.BELOW, progress.targetStatus)
        machine.feed(speed(7, 1000.0 / 245))
        assertEquals(TargetStatus.IN, machine.state.workout!!.targetStatus)
        machine.feed(speed(8, 1000.0 / 200))
        assertEquals(TargetStatus.ABOVE, machine.state.workout!!.targetStatus)
    }

    @Test
    fun `a missing profile reference leaves the step without a target`() {
        val machine = configured(targetWorkout())
        machine.feed(hr(0, 190), tick(1))
        val progress = machine.state.workout!!
        assertEquals(ResolvedTarget.Unresolved(StepTarget.MISSING_MAX_HR), progress.target)
        assertNull(progress.targetStatus)
    }

    @Test
    fun `step targets override the global alert bounds and the global ones come back after`() {
        val settings = RunSettings(
            profile = UserProfile(maxHeartRate = 200),
            alerts = AlertSettings(
                hrHighBpm = 180,
                paceSlow = Pace(400.0),
                cooldownSeconds = 5
            )
        )
        val machine = configured(targetWorkout(), settings)
        // HR step 140-150 bpm: 160 bpm is high for the step, though below the global 180.
        machine.feed(hr(1, 160))
        assertEquals(listOf(AlertKind.HR_HIGH), machine.state.alerts.map { it.kind })
        // The global slow pace limit is off while a step target is active.
        machine.feed(speed(2, 1.0))
        assertEquals(1, machine.state.alerts.size)
        // No alerts while paused.
        machine.feed(pause(3), hr(10, 100), resume(11))
        assertEquals(1, machine.state.alerts.size)
        machine.feed(hr(12, 100))
        assertEquals(AlertKind.HR_LOW, machine.state.alerts.last().kind)
        // The pace step has no resolvable target without threshold pace: global bounds apply.
        machine.feed(lap(13), hr(20, 160), speed(20, 1.0))
        assertEquals(
            listOf(AlertKind.HR_HIGH, AlertKind.HR_LOW, AlertKind.PACE_TOO_SLOW),
            machine.state.alerts.map { it.kind }
        )
        // Completed workout: global bounds again.
        machine.feed(lap(21), hr(30, 185))
        assertEquals(AlertKind.HR_HIGH, machine.state.alerts.last().kind)
        assertEquals(4, machine.state.alerts.size)
    }

    @Test
    fun `recovery mid-step rebuilds the same step from journaled lap presses`(@TempDir dir: Path) {
        val file = dir.resolve("structured.journal")
        val settings = WorkoutSettings(structuredWorkout = workout)
        val before: RunState
        RecordingSession(journal = JournalWriter.create(file)).use { session ->
            session.handle(EngineInput.ConfigureWorkout(settings))
            listOf(
                prepare(0), start(0), dist(0, 0.0), lap(4), dist(5, 30.0), dist(8, 101.0),
                tick(13), lap(16), dist(17, 140.0)
            ).forEach(session::handle)
            before = session.state
            assertEquals(4, before.workout!!.stepIndex)
            assertEquals(4, before.laps.count { !it.lap.isOpen })
            session.abort() // Process death: unflushed samples are lost, synced lap events are not.
        }
        JournalRecovery.restore(file, RecoveryMode.RESUME_SAME_BOOT).use { session ->
            assertEquals(settings, session.state.workoutSettings)
            assertEquals(before.workout!!.stepIndex, session.state.workout!!.stepIndex)
            assertEquals(before.laps.dropLast(1), session.state.laps.dropLast(1))
            assertEquals(4, session.state.laps.last().step?.index)
            session.handle(tick(21)) // The recovery step (5 s from 16) ends on time.
            assertEquals(5, session.state.workout!!.stepIndex)
            session.handle(lap(25))
            session.handle(tick(29))
            assertTrue(session.state.workout!!.completed)
            session.handle(stop(30))
            val recorded = RecordedRun.from(JournalReader.read(file))
            assertEquals(session.state.run, recorded.state.run)
            assertEquals(session.state.laps, recorded.state.laps)
            assertEquals(
                listOf(0, 1, 2, 3, 4, 5, 6, null),
                recorded.state.laps.map { it.step?.index }
            )
        }
    }

    @Test
    fun `legacy interval journals keep manual laps as splits and carry no step on laps`(
        @TempDir dir: Path
    ) {
        val file = dir.resolve("legacy.journal")
        val legacy = WorkoutSettings(
            workout = IntervalWorkout(
                null,
                1,
                IntervalTarget(seconds = 10),
                IntervalTarget(seconds = 5),
                null
            )
        )
        RecordingSession(journal = JournalWriter.create(file)).use { session ->
            session.handle(EngineInput.ConfigureWorkout(legacy))
            listOf(prepare(0), start(0), dist(0, 0.0), lap(3), lap(3.5), tick(20), stop(21))
                .forEach(session::handle)
        }
        val recorded = RecordedRun.from(JournalReader.read(file))
        assertEquals(
            listOf(
                LapTrigger.MANUAL,
                LapTrigger.MANUAL,
                LapTrigger.TIME,
                LapTrigger.TIME,
                LapTrigger.STOP
            ),
            recorded.state.laps.map { it.lap.trigger }
        )
        assertEquals(
            listOf(3.0, 3.5, 10.0, 15.0),
            recorded.run.events.filterIsInstance<RunEvent.LapMarked>().map {
                it.time.elapsedSince(TestTime.at(0)).inWholeMilliseconds / 1000.0
            }
        )
        assertTrue(recorded.state.laps.all { it.step == null })
        assertTrue(recorded.state.workout!!.completed)
    }

    @Test
    fun `free runs keep manual laps as splits on the auto-lap grid`() {
        val machine = runningMachine()
        machine.feed(dist(0, 0.0), dist(5, 600.0), lap(5), dist(10, 1001.0))
        assertEquals(
            listOf(LapTrigger.MANUAL, LapTrigger.DISTANCE, null),
            machine.state.laps.map { it.lap.trigger }
        )
        assertNull(machine.state.workout)
        assertTrue(machine.state.laps.all { it.step == null })
    }

    private fun targetWorkout() = StructuredWorkout(
        id = "targets",
        name = "Targets",
        items = listOf(
            WorkoutStep(
                end = StepEnd.Lap,
                target = StepTarget.HeartRatePercentMax(70.0, 75.0),
                cadence = CadenceTarget(170, 180)
            ),
            // Resolved from threshold pace when set; unresolved otherwise.
            WorkoutStep(end = StepEnd.Lap, target = StepTarget.PacePercentThreshold(96.0, 100.0))
        )
    )

    private fun configured(
        workout: StructuredWorkout,
        runSettings: RunSettings = RunSettings()
    ): RecordingStateMachine = machine().also {
        it.handle(
            EngineInput.ConfigureWorkout(
                WorkoutSettings(structuredWorkout = workout, runSettings = runSettings)
            )
        )
        it.feed(prepare(0), start(0))
    }
}
