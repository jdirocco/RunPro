package com.runpro.core.fit

import com.garmin.fit.Mesg
import com.garmin.fit.Sport
import com.garmin.fit.WktStepDuration
import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutMesg
import com.garmin.fit.WorkoutStepMesg
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep
import kotlin.math.roundToLong

/**
 * The `workout` and `workout_step` messages of a structured run (#160, ADR 0025), built from the run's
 * settings snapshot only: targets are the ranges resolved at the start, as the engine ran them. The step
 * order is the FIT layout of [RunProFit.workoutStepIndexes], so the laps' `wkt_step_index` points here.
 * Free and legacy runs have none. [FitEncoder] writes these messages and [ExportVerifier] compares the file
 * with them, so both always agree on the layout.
 */
internal object FitWorkoutExport {
    // Raw FIT units: time in ms, distance in cm, speed in mm/s, heart rate in bpm + 100.
    private const val MILLIS_PER_SECOND = 1000L
    private const val CENTIMETERS_PER_METER = 100.0
    private const val SPEED_NUMERATOR = 1_000_000.0
    private const val HR_OFFSET = 100L
    private const val CUSTOM_TARGET = 0L

    fun messages(settings: WorkoutSettings): List<Mesg> {
        val workout = settings.structuredWorkout ?: return emptyList()
        val steps = steps(workout, settings)
        return listOf(header(workout, steps.size)) + steps
    }

    private fun header(workout: StructuredWorkout, stepCount: Int) = WorkoutMesg().apply {
        setWktName(fitString(workout.name))
        setSport(Sport.RUNNING)
        setNumValidSteps(stepCount)
    }

    private fun steps(
        workout: StructuredWorkout,
        settings: WorkoutSettings
    ): List<WorkoutStepMesg> {
        val result = mutableListOf<WorkoutStepMesg>()
        for (item in workout.items) {
            when (item) {
                is WorkoutStep -> result += step(result.size, item, settings)

                is WorkoutRepeat -> {
                    val first = result.size
                    item.steps.forEach { result += step(result.size, it, settings) }
                    result += repeat(result.size, first, item.count)
                }
            }
        }
        return result
    }

    private fun repeat(index: Int, firstStep: Int, count: Int) = WorkoutStepMesg().apply {
        setMessageIndex(index)
        setDurationType(WktStepDuration.REPEAT_UNTIL_STEPS_CMPLT)
        setDurationValue(firstStep.toLong())
        setTargetType(WktStepTarget.OPEN)
        setTargetValue(count.toLong())
    }

    private fun step(index: Int, step: WorkoutStep, settings: WorkoutSettings) =
        WorkoutStepMesg().apply {
            setMessageIndex(index)
            step.name?.let { setWktStepName(fitString(it)) }
            setIntensity(RunProFit.fitIntensity(step.intensity))
            when (val end = step.end) {
                is StepEnd.Time -> {
                    setDurationType(WktStepDuration.TIME)
                    setDurationValue(end.seconds * MILLIS_PER_SECOND)
                }

                is StepEnd.Distance -> {
                    setDurationType(WktStepDuration.DISTANCE)
                    setDurationValue((end.meters * CENTIMETERS_PER_METER).roundToLong())
                }

                StepEnd.Lap -> {
                    setDurationType(WktStepDuration.OPEN)
                    setDurationValue(0L)
                }
            }
            val primary = step.target?.resolve(settings.runSettings)?.let(::target)
            val cadence = step.cadence?.let(::cadence)
            when {
                primary != null -> {
                    primary.writePrimary(this)
                    cadence?.writeSecondary(this)
                }

                cadence != null -> cadence.writePrimary(this)

                else -> setTargetType(WktStepTarget.OPEN)
            }
        }

    private fun target(resolved: ResolvedTarget): Target? = when (resolved) {
        is ResolvedTarget.HeartRateBounds -> Target(
            WktStepTarget.HEART_RATE,
            resolved.minBpm?.let { it + HR_OFFSET },
            resolved.maxBpm?.let { it + HR_OFFSET }
        )

        // The slowest pace is the lowest speed.
        is ResolvedTarget.PaceBounds -> Target(
            WktStepTarget.SPEED,
            resolved.slowestSecondsPerKm?.let(::speed),
            resolved.fastestSecondsPerKm?.let(::speed)
        )

        // The engine ran the step without a target (ADR 0025).
        is ResolvedTarget.Unresolved -> null
    }

    private fun cadence(cadence: CadenceTarget) =
        Target(WktStepTarget.CADENCE, cadence.minSpm.toLong(), cadence.maxSpm.toLong())

    private fun speed(secondsPerKm: Double): Long = (SPEED_NUMERATOR / secondsPerKm).roundToLong()

    /** A custom range; a null bound is open and left out of the message. */
    private class Target(val type: WktStepTarget, val low: Long?, val high: Long?) {
        fun writePrimary(message: WorkoutStepMesg) {
            message.setTargetType(type)
            message.setTargetValue(CUSTOM_TARGET)
            low?.let(message::setCustomTargetValueLow)
            high?.let(message::setCustomTargetValueHigh)
        }

        fun writeSecondary(message: WorkoutStepMesg) {
            message.setSecondaryTargetType(type)
            message.setSecondaryTargetValue(CUSTOM_TARGET)
            low?.let(message::setSecondaryCustomTargetValueLow)
            high?.let(message::setSecondaryCustomTargetValueHigh)
        }
    }

    /** Cuts [value] to the longest prefix of whole characters that fits a FIT string field. */
    private fun fitString(value: String): String {
        var end = value.length
        while (value.substring(0, end).toByteArray(Charsets.UTF_8).size >
            RunProFit.MAX_STRING_BYTES
        ) {
            end--
            if (end > 0 && Character.isLowSurrogate(value[end])) end--
        }
        return value.substring(0, end)
    }
}
