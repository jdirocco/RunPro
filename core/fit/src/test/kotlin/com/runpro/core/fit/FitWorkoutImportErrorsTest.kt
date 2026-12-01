package com.runpro.core.fit

import com.garmin.fit.File
import com.garmin.fit.Sport
import com.garmin.fit.WktStepDuration
import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutMesg
import com.garmin.fit.WorkoutStepMesg
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FitWorkoutImportErrorsTest {
    @Test
    fun `all unsupported duration types report the step and reject the entire workout`() {
        val supported = setOf(
            WktStepDuration.TIME,
            WktStepDuration.DISTANCE,
            WktStepDuration.OPEN,
            WktStepDuration.REPEAT_UNTIL_STEPS_CMPLT
        )
        for (type in WktStepDuration.values().filter { it !in supported }) {
            stepError(fitStep(7) { durationType = type }, "duration")
        }
        stepError(
            fitStep(7) {
                removeField(getField(WorkoutStepMesg.DurationTypeFieldNum))
            },
            "duration"
        )
    }

    @Test
    fun `unsupported target types and invalid zone values reject the whole workout`() {
        val supported = setOf(
            WktStepTarget.SPEED,
            WktStepTarget.HEART_RATE,
            WktStepTarget.CADENCE,
            WktStepTarget.OPEN
        )
        for (type in WktStepTarget.values().filter { it !in supported }) {
            stepError(fitStep(7) { targetType = type }, "target")
        }
        for (type in listOf(WktStepTarget.SPEED, WktStepTarget.HEART_RATE, WktStepTarget.CADENCE)) {
            stepError(
                fitStep(7) {
                    targetType = type
                    targetValue = 6L
                },
                "zone"
            )
            stepError(fitStep(7) { targetType = type }, "target_value")
        }
        stepError(
            fitStep(7) {
                targetType = WktStepTarget.CADENCE
                targetValue = 1L
            },
            "cadence"
        )
        stepError(
            fitStep(7) {
                removeField(getField(WorkoutStepMesg.TargetTypeFieldNum))
            },
            "target"
        )
        stepError(fitStep(7) { secondaryTargetType = WktStepTarget.POWER }, "secondary")
    }

    @Test
    fun `missing zero and unrepresentable durations are clear errors`() {
        val cases: List<Pair<String, WorkoutStepMesg.() -> Unit>> = listOf(
            "duration" to { removeField(getField(WorkoutStepMesg.DurationValueFieldNum)) },
            "time" to { durationValue = 0L },
            "whole seconds" to { durationValue = 1500L },
            "time" to { durationValue = 86_401_000L },
            "distance" to {
                durationType = WktStepDuration.DISTANCE
                durationValue = 0L
            },
            "distance" to {
                durationType = WktStepDuration.DISTANCE
                durationValue = 100_000_001L
            }
        )
        for ((message, edit) in cases) stepError(fitStep(7, edit), message)
    }

    @Test
    fun `missing reversed and zero custom targets are clear errors`() {
        val cases: List<Pair<String, WorkoutStepMesg.() -> Unit>> = listOf(
            "speed" to {
                targetType = WktStepTarget.SPEED
                targetValue = 0L
                customTargetSpeedLow = 4f
                customTargetSpeedHigh = 3f
            },
            "speed" to {
                targetType = WktStepTarget.SPEED
                targetValue = 0L
                customTargetSpeedLow = 0f
                customTargetSpeedHigh = 3f
            },
            "custom" to {
                targetType = WktStepTarget.SPEED
                targetValue = 0L
            },
            "heart rate" to {
                targetType = WktStepTarget.HEART_RATE
                targetValue = 0L
                customTargetHeartRateLow = 270L
                customTargetHeartRateHigh = 250L
            },
            "mixed" to {
                targetType = WktStepTarget.HEART_RATE
                targetValue = 0L
                customTargetHeartRateLow = 80L
                customTargetHeartRateHigh = 260L
            },
            "heart rate" to {
                targetType = WktStepTarget.HEART_RATE
                targetValue = 0L
                customTargetHeartRateLow = 0L
                customTargetHeartRateHigh = 90L
            },
            "cadence" to {
                targetType = WktStepTarget.CADENCE
                targetValue = 0L
                customTargetCadenceLow = 185L
                customTargetCadenceHigh = 175L
            },
            "cadence" to {
                targetType = WktStepTarget.CADENCE
                targetValue = 0L
                customTargetCadenceLow = 0L
                customTargetCadenceHigh = 175L
            }
        )
        for ((message, edit) in cases) stepError(fitStep(7, edit), message)
    }

    @Test
    fun `every custom target requires both bounds`() {
        for (type in listOf(WktStepTarget.SPEED, WktStepTarget.HEART_RATE, WktStepTarget.CADENCE)) {
            for (missing in listOf(
                WorkoutStepMesg.CustomTargetValueLowFieldNum,
                WorkoutStepMesg.CustomTargetValueHighFieldNum
            )) {
                stepError(
                    fitStep(7) {
                        targetType = type
                        targetValue = 0L
                        customTargetValueLow = 175L
                        customTargetValueHigh = 185L
                        removeField(getField(missing))
                    },
                    "custom"
                )
            }
        }
    }

    @Test
    fun `invalid repeat ranges counts and nesting identify the repeat index`() {
        for (count in listOf(0L, 101L)) {
            failure(fitWorkout(listOf(fitStep(0), fitRepeat(7, 0, count))), 7, "count")
        }
        for (start in listOf(1L, 7L, 8L)) {
            failure(fitWorkout(listOf(fitStep(0), fitRepeat(7, start, 3))), 7, "range")
        }
        failure(
            fitWorkout(listOf(fitStep(0), fitRepeat(1, 0, 3), fitRepeat(7, 0, 2))),
            7,
            "Nested"
        )
        failure(
            fitWorkout(listOf(fitStep(0), fitRepeat(1, 0, 3), fitStep(2), fitRepeat(7, 1, 2))),
            7,
            "range"
        )
    }

    @Test
    fun `repeat markers require counts references and open targets`() {
        failure(
            fitWorkout(
                listOf(
                    fitStep(0),
                    fitRepeat(7, 0, 3).apply {
                        removeField(getField(WorkoutStepMesg.TargetValueFieldNum))
                    }
                )
            ),
            7,
            "count"
        )
        failure(
            fitWorkout(
                listOf(
                    fitStep(0),
                    fitRepeat(7, 0, 3).apply {
                        removeField(getField(WorkoutStepMesg.DurationValueFieldNum))
                    }
                )
            ),
            7,
            "range"
        )
        failure(
            fitWorkout(
                listOf(
                    fitStep(0),
                    fitRepeat(7, 0, 3).apply {
                        targetType =
                            WktStepTarget.POWER
                    }
                )
            ),
            7,
            "target"
        )
    }

    @Test
    fun `duplicate or missing indexes are rejected with all errors and no partial result`() {
        failure(fitWorkout(listOf(fitStep(7), fitStep(7))), 7, "Duplicate")
        failure(
            fitWorkout(
                listOf(
                    fitStep(0) {
                        removeField(getField(WorkoutStepMesg.MessageIndexFieldNum))
                    }
                )
            ),
            null,
            "message_index"
        )
        val result = assertIs<FitWorkoutImportResult.Failure>(
            FitWorkoutImporter.parse(
                fitWorkout(
                    listOf(
                        fitStep(0),
                        fitStep(7) { durationType = WktStepDuration.CALORIES },
                        fitStep(8) { targetType = WktStepTarget.POWER }
                    )
                )
            )
        )
        assertEquals(listOf(7, 8), result.errors.map { it.messageIndex })
        assertTrue(result.errors.first().toString().contains("7"))
    }

    @Test
    fun `file type sport missing metadata step count and damaged files are rejected`() {
        failure(fitWorkout(fileType = File.ACTIVITY), null, "WORKOUT")
        failure(fitWorkout(fileType = null), null, "WORKOUT")
        failure(fitWorkout(workout = null), null, "workout message")
        failure(fitWorkout(extra = listOf(WorkoutMesg())), null, "workout message")
        failure(fitWorkout(steps = emptyList()), null, "no steps")
        failure(
            fitWorkout(
                workout = WorkoutMesg().apply {
                    numValidSteps = 2
                }
            ),
            null,
            "num_valid_steps"
        )
        failure(fitWorkout(workout = WorkoutMesg().apply { sport = Sport.CYCLING }), null, "sport")
        failure(
            fitWorkout(
                workout = WorkoutMesg().apply {
                    setFieldValue(WorkoutMesg.SportFieldNum, 254.toShort())
                }
            ),
            null,
            "sport"
        )
        failure(byteArrayOf(), null, "FIT")
        failure("not FIT".toByteArray(), null, "FIT")
        val bytes = fitWorkout()
        failure(bytes.copyOf(bytes.size - 1), null, "FIT")
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        failure(bytes, null, "FIT")
    }

    private fun stepError(step: WorkoutStepMesg, message: String) =
        failure(fitWorkout(listOf(fitStep(0), step)), 7, message)

    private fun failure(bytes: ByteArray, index: Int?, message: String) {
        val result = assertIs<FitWorkoutImportResult.Failure>(FitWorkoutImporter.parse(bytes))
        assertTrue(
            result.errors.any {
                it.messageIndex == index &&
                    it.message.contains(message, ignoreCase = true)
            },
            "Expected index=$index and '$message', got ${result.errors}"
        )
    }
}
