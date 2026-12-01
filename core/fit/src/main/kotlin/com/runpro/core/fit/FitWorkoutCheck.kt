package com.runpro.core.fit

import com.garmin.fit.WorkoutMesg
import com.garmin.fit.WorkoutStepMesg
import com.runpro.core.model.WorkoutSettings

/**
 * Reads `workout` and `workout_step` messages for [FitDecoder] and checks them for [ExportVerifier] (R3):
 * the file must hold exactly the messages [FitWorkoutExport] builds from the run's settings snapshot, in
 * the same order, and none for free and legacy runs.
 */
internal object FitWorkoutCheck {
    fun decode(mesg: WorkoutMesg) = FitWorkout(mesg.wktName, mesg.sport?.name, mesg.numValidSteps)

    fun decode(mesg: WorkoutStepMesg) = FitWorkoutStep(
        messageIndex = mesg.messageIndex,
        name = mesg.wktStepName,
        durationType = mesg.durationType?.name,
        durationValue = mesg.durationValue,
        targetType = mesg.targetType?.name,
        targetValue = mesg.targetValue,
        targetLow = mesg.customTargetValueLow,
        targetHigh = mesg.customTargetValueHigh,
        intensity = mesg.intensity?.name,
        secondaryTargetType = mesg.secondaryTargetType?.name,
        secondaryTargetValue = mesg.secondaryTargetValue,
        secondaryTargetLow = mesg.secondaryCustomTargetValueLow,
        secondaryTargetHigh = mesg.secondaryCustomTargetValueHigh
    )

    fun problems(settings: WorkoutSettings, fit: FitActivity): List<String> = buildList {
        val expected = FitWorkoutExport.messages(settings)
        val workouts = expected.filterIsInstance<WorkoutMesg>().map(::decode)
        if (workouts != fit.workouts) add("workout: journal $workouts, FIT ${fit.workouts}")
        val steps = expected.filterIsInstance<WorkoutStepMesg>().map(::decode)
        if (steps.size != fit.workoutSteps.size) {
            add("workout step count: journal ${steps.size}, FIT ${fit.workoutSteps.size}")
        }
        steps.zip(fit.workoutSteps).forEachIndexed { i, (want, got) ->
            if (want != got) add("workout step $i: journal $want, FIT $got")
        }
    }
}
