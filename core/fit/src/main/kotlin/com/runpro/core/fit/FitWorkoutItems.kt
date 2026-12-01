package com.runpro.core.fit

import com.garmin.fit.Intensity
import com.garmin.fit.WktStepDuration
import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutStepMesg
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.WorkoutItem
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep

/** Builds FIT's backwards-referencing repeat markers into one-level model repeats. */
internal class FitWorkoutItems {
    private data class IndexedItem(val firstIndex: Int, val item: WorkoutItem)

    private val items = mutableListOf<IndexedItem>()

    fun values(): List<WorkoutItem> = items.map { it.item }

    fun add(message: WorkoutStepMesg) {
        require(
            message.secondaryTargetType == null || message.secondaryTargetType == WktStepTarget.OPEN
        ) {
            "Unsupported secondary target: ${message.secondaryTargetType}"
        }
        if (message.durationType == WktStepDuration.REPEAT_UNTIL_STEPS_CMPLT) {
            repeat(message)
        } else {
            val step = WorkoutStep(
                name = message.wktStepName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: message.notes?.trim()?.takeIf { it.isNotEmpty() },
                intensity = intensity(message.intensity),
                end = end(message)
            )
            items +=
                IndexedItem(
                    checkNotNull(message.messageIndex),
                    FitWorkoutTargets.apply(message, step)
                )
        }
    }

    private fun repeat(message: WorkoutStepMesg) {
        require(message.targetType == WktStepTarget.OPEN) {
            "Unsupported repeat target type: ${message.targetType}"
        }
        val start = message.durationValue
        val count = message.targetValue
        require(count != null && count in 1..WorkoutRepeat.MAX_COUNT.toLong()) {
            "Repeat count must be in 1..${WorkoutRepeat.MAX_COUNT}"
        }
        val position = items.indexOfFirst { it.firstIndex.toLong() == start }
        require(position >= 0) { "Invalid repeat step range starting at $start" }
        val body = items.drop(position)
        require(body.all { it.item is WorkoutStep }) { "Nested repeats are not supported" }
        val repeat = WorkoutRepeat(count.toInt(), body.map { it.item as WorkoutStep })
        items.subList(position, items.size).clear()
        items += IndexedItem(body.first().firstIndex, repeat)
    }

    private fun end(message: WorkoutStepMesg): StepEnd = when (message.durationType) {
        WktStepDuration.TIME -> {
            val millis = requireNotNull(message.durationValue) { "Missing duration_value for time" }
            require(millis % MILLIS_PER_SECOND == 0L) { "Step time must be whole seconds" }
            require(millis in MILLIS_PER_SECOND..StepEnd.MAX_SECONDS * MILLIS_PER_SECOND) {
                "Step time must be in 1..${StepEnd.MAX_SECONDS} s"
            }
            StepEnd.Time((millis / MILLIS_PER_SECOND).toInt())
        }

        WktStepDuration.DISTANCE -> {
            val centimeters =
                requireNotNull(message.durationValue) { "Missing duration_value for distance" }
            StepEnd.Distance(centimeters / CENTIMETERS_PER_METER)
        }

        WktStepDuration.OPEN -> StepEnd.Lap

        else -> throw IllegalArgumentException("Unsupported duration type: ${message.durationType}")
    }

    private fun intensity(value: Intensity?): StepIntensity = when (value) {
        Intensity.WARMUP -> StepIntensity.WARMUP
        Intensity.RECOVERY -> StepIntensity.RECOVERY
        Intensity.REST -> StepIntensity.REST
        Intensity.COOLDOWN -> StepIntensity.COOLDOWN
        else -> StepIntensity.ACTIVE
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
        const val CENTIMETERS_PER_METER = 100.0
    }
}
