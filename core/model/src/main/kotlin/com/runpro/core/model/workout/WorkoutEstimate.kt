package com.runpro.core.model.workout

import com.runpro.core.model.RunSettings

/**
 * Estimated size of a workout for the phone preview (#226). Time steps add their time, distance steps their
 * distance; a step whose target resolves to a closed pace range also adds the other quantity at the range
 * midpoint ([timeEstimated], [distanceEstimated]). Steps nothing can size are counted, never guessed.
 */
data class WorkoutEstimate(
    val seconds: Double,
    val meters: Double,
    val stepsWithoutTime: Int,
    val stepsWithoutDistance: Int,
    val timeEstimated: Boolean,
    val distanceEstimated: Boolean
)

private const val METERS_PER_KM = 1000.0

/** [WorkoutEstimate] over the expanded steps, with targets resolved against [settings]. */
fun StructuredWorkout.estimate(settings: RunSettings = RunSettings()): WorkoutEstimate {
    var seconds = 0.0
    var meters = 0.0
    var withoutTime = 0
    var withoutDistance = 0
    var timeEstimated = false
    var distanceEstimated = false
    expand().forEach { expanded ->
        val pace = expanded.step.target?.let { midpointPace(it.resolve(settings)) }
        when (val end = expanded.step.end) {
            is StepEnd.Time -> {
                seconds += end.seconds
                if (pace != null) {
                    meters += end.seconds / pace * METERS_PER_KM
                    distanceEstimated = true
                } else {
                    withoutDistance++
                }
            }

            is StepEnd.Distance -> {
                meters += end.meters
                if (pace != null) {
                    seconds += end.meters / METERS_PER_KM * pace
                    timeEstimated = true
                } else {
                    withoutTime++
                }
            }

            StepEnd.Lap -> {
                withoutTime++
                withoutDistance++
            }
        }
    }
    return WorkoutEstimate(
        seconds,
        meters,
        withoutTime,
        withoutDistance,
        timeEstimated,
        distanceEstimated
    )
}

private fun midpointPace(resolved: ResolvedTarget): Double? {
    val bounds = resolved as? ResolvedTarget.PaceBounds
    val fastest = bounds?.fastestSecondsPerKm
    val slowest = bounds?.slowestSecondsPerKm
    return if (fastest != null && slowest != null) (fastest + slowest) / 2 else null
}
