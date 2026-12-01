package com.runpro.core.fit

import com.garmin.fit.BufferEncoder
import com.garmin.fit.File
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.Mesg
import com.garmin.fit.Sport
import com.garmin.fit.WktStepDuration
import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutMesg
import com.garmin.fit.WorkoutStepMesg

internal fun fitStep(index: Int, edit: WorkoutStepMesg.() -> Unit = {}) = WorkoutStepMesg().apply {
    messageIndex = index
    durationType = WktStepDuration.TIME
    durationValue = 60_000L
    targetType = WktStepTarget.OPEN
    edit()
}

internal fun fitRepeat(index: Int, start: Long, count: Long) = fitStep(index) {
    durationType = WktStepDuration.REPEAT_UNTIL_STEPS_CMPLT
    durationValue = start
    targetValue = count
}

internal fun fitWorkout(
    steps: List<WorkoutStepMesg> = listOf(fitStep(0)),
    fileType: File? = File.WORKOUT,
    workout: WorkoutMesg? = WorkoutMesg().apply {
        wktName = "Track session"
        sport = Sport.RUNNING
        numValidSteps = steps.size
    },
    extra: List<Mesg> = emptyList()
): ByteArray = BufferEncoder(Fit.ProtocolVersion.V2_0).run {
    fileType?.let { write(FileIdMesg().apply { type = it }) }
    workout?.let { write(it) }
    steps.forEach { write(it) }
    extra.forEach { write(it) }
    close()
}
