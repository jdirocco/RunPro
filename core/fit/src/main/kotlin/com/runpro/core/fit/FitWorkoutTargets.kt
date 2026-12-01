package com.runpro.core.fit

import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutStepMesg
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.WorkoutStep

/** Target subfields use FIT raw integers, preserving speed resolution and the HR +100 rule. */
internal object FitWorkoutTargets {
    fun apply(message: WorkoutStepMesg, step: WorkoutStep): WorkoutStep =
        when (message.targetType) {
            WktStepTarget.OPEN -> step
            WktStepTarget.SPEED -> step.copy(target = speed(message))
            WktStepTarget.HEART_RATE -> step.copy(target = heartRate(message))
            WktStepTarget.CADENCE -> step.copy(cadence = cadence(message))
            else -> throw IllegalArgumentException("Unsupported target type: ${message.targetType}")
        }

    private fun zone(message: WorkoutStepMesg): Int {
        val value = requireNotNull(message.targetValue) { "Missing target_value" }
        require(value in 0..MAX_ZONE) { "Target zone must be 1..$MAX_ZONE or 0 for custom bounds" }
        return value.toInt()
    }

    private fun bounds(message: WorkoutStepMesg): Pair<Long, Long> {
        val low = requireNotNull(message.customTargetValueLow) { "Missing custom target low bound" }
        val high =
            requireNotNull(message.customTargetValueHigh) { "Missing custom target high bound" }
        return low to high
    }

    private fun speed(message: WorkoutStepMesg): StepTarget {
        val zone = zone(message)
        if (zone > 0) return StepTarget.PaceZone(zone)
        val (low, high) = bounds(message)
        require(low > 0 && high >= low) { "Invalid custom speed range" }
        return StepTarget.PaceAbsolute(PACE_NUMERATOR / high, PACE_NUMERATOR / low)
    }

    private fun heartRate(message: WorkoutStepMesg): StepTarget {
        val zone = zone(message)
        if (zone > 0) return StepTarget.HeartRateZone(zone)
        val (low, high) = bounds(message)
        require(low > 0 && high >= low) { "Invalid custom heart rate range" }
        require((low > HR_OFFSET) == (high > HR_OFFSET)) {
            "Mixed percent and bpm heart rate bounds are not supported"
        }
        return if (low > HR_OFFSET) {
            require(high - HR_OFFSET <= Int.MAX_VALUE) { "Invalid custom heart rate bpm" }
            StepTarget.HeartRateBpm((low - HR_OFFSET).toInt(), (high - HR_OFFSET).toInt())
        } else {
            StepTarget.HeartRatePercentMax(low.toDouble(), high.toDouble())
        }
    }

    private fun cadence(message: WorkoutStepMesg): CadenceTarget {
        require(zone(message) == 0) { "Cadence zones are not supported; use custom cadence bounds" }
        val (low, high) = bounds(message)
        require(low > 0 && high >= low && high <= Int.MAX_VALUE) { "Invalid custom cadence range" }
        return CadenceTarget(low.toInt(), high.toInt())
    }

    private const val MAX_ZONE = 5L
    private const val HR_OFFSET = 100L

    // Raw FIT speed is mm/s; pace is seconds per km.
    private const val PACE_NUMERATOR = 1_000_000.0
}
