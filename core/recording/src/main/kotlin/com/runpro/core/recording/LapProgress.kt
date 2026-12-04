package com.runpro.core.recording

import com.runpro.core.model.workout.StepEnd
import kotlin.time.DurationUnit

/**
 * How far the runner is through the current lap, in `0f..1f`, for the run screen progress ring (#192);
 * null when the lap has no bounded end. A pure read of the published state (R6).
 *
 * - Active structured step: the elapsed share of a time step or the covered share of a distance step;
 *   null for a step that the lap button ends.
 * - Completed workout: null, the remaining laps are open.
 * - Free run: the position on the auto-lap distance grid, as `WorkoutController` marks it (manual laps
 *   do not move the grid); null without auto-lap.
 */
fun RunState.lapProgress(): Float? {
    val activeWorkout = workout
    val autoLap = workoutSettings.autoLapMeters
    return when {
        activeWorkout != null -> if (activeWorkout.completed) null else stepProgress(activeWorkout)
        autoLap != null -> clamp((totals.distance.meters % autoLap) / autoLap)
        else -> null
    }
}

private fun stepProgress(workout: WorkoutProgress): Float? =
    when (val end = workout.step.step.end) {
        is StepEnd.Time -> workout.remainingTime?.let {
            clamp(1.0 - it.toDouble(DurationUnit.SECONDS) / end.seconds)
        }

        is StepEnd.Distance -> workout.remainingMeters?.let { clamp(1.0 - it / end.meters) }

        StepEnd.Lap -> null
    }

private fun clamp(fraction: Double): Float = fraction.toFloat().coerceIn(0f, 1f)
