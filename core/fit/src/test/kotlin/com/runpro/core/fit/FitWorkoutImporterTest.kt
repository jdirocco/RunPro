package com.runpro.core.fit

import com.garmin.fit.Intensity
import com.garmin.fit.Sport
import com.garmin.fit.WktStepDuration
import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutMesg
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.model.workout.expand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class FitWorkoutImporterTest {
    @Test
    fun `names durations intensities and out of order messages map to the model`() {
        val intensities = listOf(
            Intensity.WARMUP,
            Intensity.ACTIVE,
            Intensity.INTERVAL,
            Intensity.RECOVERY,
            Intensity.REST,
            Intensity.COOLDOWN,
            Intensity.OTHER
        )
        val steps = intensities.mapIndexed { index, value ->
            fitStep(index) {
                intensity = value
                wktStepName = if (index == 0) "Start easy" else " "
                notes = "Cue $index"
                if (index == 1) {
                    durationType = WktStepDuration.DISTANCE
                    durationValue = 40_025L // centimetres
                }
                if (index == 2) durationType = WktStepDuration.OPEN
            }
        }
        val result = success(fitWorkout(steps.reversed()))
        val expectedIntensity = listOf(
            StepIntensity.WARMUP,
            StepIntensity.ACTIVE,
            StepIntensity.ACTIVE,
            StepIntensity.RECOVERY,
            StepIntensity.REST,
            StepIntensity.COOLDOWN,
            StepIntensity.ACTIVE
        )
        assertEquals(
            StructuredWorkout(
                "track-session",
                "Track session",
                expectedIntensity.mapIndexed { index, intensity ->
                    WorkoutStep(
                        name = if (index == 0) "Start easy" else "Cue $index",
                        intensity = intensity,
                        end = when (index) {
                            1 -> StepEnd.Distance(400.25)
                            2 -> StepEnd.Lap
                            else -> StepEnd.Time(60)
                        }
                    )
                }
            ),
            result
        )
    }

    @Test
    fun `every zone stays symbolic and custom speed bounds invert to pace`() {
        val steps = (1..5).flatMap { zone ->
            listOf(
                fitStep((zone - 1) * 2) {
                    targetType = WktStepTarget.SPEED
                    targetValue = zone.toLong()
                },
                fitStep((zone - 1) * 2 + 1) {
                    targetType = WktStepTarget.HEART_RATE
                    targetValue = zone.toLong()
                }
            )
        } + fitStep(10) {
            targetType = WktStepTarget.SPEED
            targetValue = 0L
            customTargetSpeedLow = 2.5f
            customTargetSpeedHigh = 4f
        }
        val targets = success(fitWorkout(steps)).items.map { (it as WorkoutStep).target }
        assertEquals(
            (1..5).flatMap { listOf(StepTarget.PaceZone(it), StepTarget.HeartRateZone(it)) } +
                StepTarget.PaceAbsolute(250.0, 400.0),
            targets
        )
    }

    @Test
    fun `custom HR distinguishes max HR percent from bpm offset and cadence is spm`() {
        val steps = listOf(
            fitStep(0) {
                targetType = WktStepTarget.HEART_RATE
                targetValue = 0L
                customTargetHeartRateLow = 250L
                customTargetHeartRateHigh = 270L
            },
            fitStep(1) {
                targetType = WktStepTarget.HEART_RATE
                targetValue = 0L
                customTargetHeartRateLow = 75L
                customTargetHeartRateHigh = 100L
            },
            fitStep(2) {
                targetType = WktStepTarget.CADENCE
                targetValue = 0L
                customTargetCadenceLow = 175L
                customTargetCadenceHigh = 185L
            }
        )
        assertEquals(
            listOf(
                WorkoutStep(end = StepEnd.Time(60), target = StepTarget.HeartRateBpm(150, 170)),
                WorkoutStep(
                    end = StepEnd.Time(60),
                    target = StepTarget.HeartRatePercentMax(75.0, 100.0)
                ),
                WorkoutStep(end = StepEnd.Time(60), cadence = CadenceTarget(175, 185))
            ),
            success(fitWorkout(steps)).items
        )
    }

    @Test
    fun `repeat replaces referenced suffix with total count and keeps surrounding steps`() {
        val steps = listOf(
            fitStep(0),
            fitStep(1),
            fitStep(2) { durationType = WktStepDuration.OPEN },
            fitRepeat(3, 1, 4),
            fitStep(4),
            fitRepeat(5, 4, 2),
            fitStep(6)
        )
        val minute = WorkoutStep(end = StepEnd.Time(60))
        val workout = success(fitWorkout(steps))
        assertEquals(
            listOf(
                minute,
                WorkoutRepeat(4, listOf(minute, WorkoutStep(end = StepEnd.Lap))),
                WorkoutRepeat(2, listOf(minute)),
                minute
            ),
            workout.items
        )
        assertEquals(12, workout.expand().size)
    }

    @Test
    fun `generic or missing sport names and intensity use fallbacks with explicit identity`() {
        for (sport in listOf(Sport.GENERIC, Sport.INVALID, null)) {
            val bytes = fitWorkout(
                workout = WorkoutMesg().apply {
                    if (sport !=
                        null
                    ) {
                        this.sport = sport
                    }
                }
            )
            val result = assertIs<FitWorkoutImportResult.Success>(
                FitWorkoutImporter.parse(bytes, fallbackName = " Shared run ", id = "library-42")
            ).workout
            assertEquals("Shared run", result.name)
            assertEquals("library-42", result.id)
            assertEquals(listOf(WorkoutStep(end = StepEnd.Time(60))), result.items)
        }
        assertEquals("Workout", success(fitWorkout(workout = WorkoutMesg())).name)
    }

    private fun success(bytes: ByteArray): StructuredWorkout =
        assertIs<FitWorkoutImportResult.Success>(FitWorkoutImporter.parse(bytes)).workout
}
