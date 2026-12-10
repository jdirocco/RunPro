package com.runpro.core.model.workout

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Workout to text (#226): FIT imports and previously sent workouts open in the text editor. */
class WorkoutTextWriterTest {
    private val root = File(
        System.getProperty("runpro.workouts") ?: error("runpro.workouts system property is not set")
    )

    private fun reparse(workout: StructuredWorkout): StructuredWorkout {
        val text = WorkoutTextWriter.write(workout)
        val result = WorkoutTextParser.parse(text, id = workout.id)
        return assertIs<WorkoutParseResult.Success>(result, text).workout
    }

    @Test
    fun `every valid fixture survives text, parse, text`() {
        root.listFiles { file -> file.extension == "txt" }.orEmpty().forEach { file ->
            val parsed = WorkoutTextParser.parse(file.readText(), file.nameWithoutExtension)
            val workout = assertIs<WorkoutParseResult.Success>(parsed, file.name).workout
            assertEquals(workout, reparse(workout), file.name)
        }
    }

    @Test
    fun `writes the canonical forms`() {
        val workout = StructuredWorkout(
            id = "tempo",
            name = "Tempo",
            items = listOf(
                WorkoutStep(
                    intensity = StepIntensity.WARMUP,
                    end = StepEnd.Time(900),
                    target = StepTarget.HeartRateZone(2)
                ),
                WorkoutRepeat(
                    3,
                    listOf(
                        WorkoutStep(
                            end = StepEnd.Distance(1000.0),
                            target = StepTarget.PaceAbsolute(245.0, 255.0)
                        ),
                        WorkoutStep(intensity = StepIntensity.RECOVERY, end = StepEnd.Time(90))
                    )
                ),
                WorkoutStep(
                    name = "Strides",
                    end = StepEnd.Time(20),
                    target = StepTarget.HeartRateBpm(min = 170),
                    cadence = CadenceTarget(180, 180)
                ),
                WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Lap)
            )
        )
        assertEquals(
            """
            name: Tempo

            Warmup
            - 15m Z2 HR

            3x
            - 1km 4:05/km-4:15/km Pace
            - Recovery 1m30s

            - Strides 20s >170bpm 180spm

            Cooldown
            - lap

            """.trimIndent(),
            WorkoutTextWriter.write(workout)
        )
    }

    @Test
    fun `intensity without a cue keyword survives inside repeats`() {
        val workout = StructuredWorkout(
            "fit",
            "From FIT",
            listOf(
                WorkoutRepeat(
                    2,
                    listOf(
                        WorkoutStep(intensity = StepIntensity.REST, end = StepEnd.Time(30)),
                        WorkoutStep(end = StepEnd.Distance(400.0)),
                        WorkoutStep(
                            name = "jog",
                            intensity = StepIntensity.RECOVERY,
                            end = StepEnd.Time(60)
                        )
                    )
                )
            )
        )
        val back = reparse(workout)
        val steps = (back.items.single() as WorkoutRepeat).steps
        assertEquals(
            listOf(StepIntensity.REST, StepIntensity.ACTIVE, StepIntensity.RECOVERY),
            steps.map { it.intensity }
        )
        assertEquals(listOf("Rest", null, "Recovery jog"), steps.map { it.name })
    }

    @Test
    fun `numbers that text cannot hold exactly are written to the nearest form`() {
        val workout = StructuredWorkout(
            "odd",
            "Odd\nname",
            listOf(
                WorkoutStep(
                    end = StepEnd.Distance(1234.5),
                    target = StepTarget.PaceAbsolute(250.4, 250.4)
                ),
                WorkoutStep(
                    end = StepEnd.Distance(1609.344 * 2),
                    target = StepTarget.PacePercentThreshold(97.5, 102.0)
                ),
                WorkoutStep(
                    end = StepEnd.Time(3600),
                    target = StepTarget.HeartRatePercentLthr(90.0, 90.0)
                )
            )
        )
        val text = WorkoutTextWriter.write(workout)
        assertEquals(
            listOf(
                "name: Odd name",
                "",
                "- 1.2345km 4:10/km Pace",
                "- 2mi 97.5-102% Pace",
                "- 1h 90% LTHR"
            ),
            text.lines().dropLast(1)
        )
        val back = reparse(workout)
        assertEquals(1234.5, ((back.items[0] as WorkoutStep).end as StepEnd.Distance).meters)
        assertEquals(StepTarget.PaceAbsolute(250.0, 250.0), (back.items[0] as WorkoutStep).target)
    }
}
