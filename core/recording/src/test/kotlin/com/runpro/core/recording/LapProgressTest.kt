package com.runpro.core.recording

import com.runpro.core.model.Distance
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.ExpandedStep
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.WorkoutStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class LapProgressTest {
    @Test
    fun `time step progress is the elapsed share of the step`() {
        assertEquals(0f, workout(StepEnd.Time(240), remainingTime = 240.seconds).lapProgress())
        assertEquals(0.25f, workout(StepEnd.Time(240), remainingTime = 180.seconds).lapProgress())
        assertEquals(1f, workout(StepEnd.Time(240), remainingTime = Duration.ZERO).lapProgress())
    }

    @Test
    fun `distance step progress is the covered share of the step`() {
        assertEquals(0f, workout(StepEnd.Distance(400.0), remainingMeters = 400.0).lapProgress())
        assertEquals(0.75f, workout(StepEnd.Distance(400.0), remainingMeters = 100.0).lapProgress())
        assertEquals(1f, workout(StepEnd.Distance(400.0), remainingMeters = 0.0).lapProgress())
    }

    @Test
    fun `progress is clamped to the ring`() {
        assertEquals(0f, workout(StepEnd.Time(60), remainingTime = 90.seconds).lapProgress())
        assertEquals(1f, workout(StepEnd.Distance(400.0), remainingMeters = -5.0).lapProgress())
    }

    @Test
    fun `open lap steps and steps without remaining values have no ring`() {
        assertNull(workout(StepEnd.Lap).lapProgress())
        assertNull(workout(StepEnd.Time(60)).lapProgress())
        assertNull(workout(StepEnd.Distance(400.0)).lapProgress())
    }

    @Test
    fun `completed workouts have no ring even with auto lap`() {
        val state = workout(StepEnd.Time(60), remainingTime = Duration.ZERO, completed = true)
        assertNull(state.copy(totals = Totals(distance = Distance(500.0))).lapProgress())
    }

    @Test
    fun `free run auto lap progress follows the auto lap distance grid`() {
        val settings = WorkoutSettings(autoLapMeters = 1000.0)
        assertEquals(0f, freeRun(settings, 0.0).lapProgress())
        assertEquals(0.25f, freeRun(settings, 250.0).lapProgress())
        assertEquals(0.5f, freeRun(settings, 2500.0).lapProgress())
        assertEquals(0f, freeRun(settings, 3000.0).lapProgress())
    }

    @Test
    fun `free run without auto lap has no ring`() {
        assertNull(freeRun(WorkoutSettings(autoLapMeters = null), 250.0).lapProgress())
    }

    @Test
    fun `engine published auto lap progress restarts with every auto lap`() {
        val machine = runningMachine()
        machine.feed(dist(0, 0.0), dist(10, 600.0))
        assertEquals(0.6f, machine.state.lapProgress())
        machine.feed(dist(20, 1100.0))
        assertEquals(2, machine.state.laps.size)
        assertEquals(0.1f, machine.state.lapProgress()!!, 1e-6f)
    }

    private fun workout(
        end: StepEnd,
        remainingTime: Duration? = null,
        remainingMeters: Double? = null,
        completed: Boolean = false
    ) = RunState(
        phase = RunPhase.RUNNING,
        workout = WorkoutProgress(
            workoutName = "Intervals",
            step = ExpandedStep(0, WorkoutStep(end = end), 0),
            stepCount = 1,
            remainingTime = remainingTime,
            remainingMeters = remainingMeters,
            completed = completed
        )
    )

    private fun freeRun(settings: WorkoutSettings, meters: Double) = RunState(
        phase = RunPhase.RUNNING,
        workoutSettings = settings,
        totals = Totals(distance = Distance(meters))
    )
}
