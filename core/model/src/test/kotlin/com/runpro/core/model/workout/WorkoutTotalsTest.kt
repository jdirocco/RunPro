package com.runpro.core.model.workout

import kotlin.test.Test
import kotlin.test.assertEquals

/** The library list shows each workout's planned time and distance (#153). */
class WorkoutTotalsTest {
    @Test
    fun `time and distance add up over the expanded steps, repeats included`() {
        val workout = StructuredWorkout(
            "mixed",
            "Mixed",
            listOf(
                WorkoutStep(intensity = StepIntensity.WARMUP, end = StepEnd.Time(600)),
                WorkoutRepeat(
                    3,
                    listOf(
                        WorkoutStep(end = StepEnd.Distance(1000.0)),
                        WorkoutStep(intensity = StepIntensity.RECOVERY, end = StepEnd.Time(90))
                    )
                ),
                WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Lap)
            )
        )

        assertEquals(
            WorkoutTotals(steps = 8, seconds = 870, meters = 3000.0, lapSteps = 1),
            workout.totals()
        )
    }

    @Test
    fun `a workout of lap steps only has no planned time or distance`() {
        val workout = StructuredWorkout("open", "Open", listOf(WorkoutStep(end = StepEnd.Lap)))

        assertEquals(
            WorkoutTotals(steps = 1, seconds = 0, meters = 0.0, lapSteps = 1),
            workout.totals()
        )
    }
}
