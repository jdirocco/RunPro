package com.runpro.core.model.workout

import com.runpro.core.model.Pace
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Preview estimates and quick-insert snippets of the phone editor (#226). */
class WorkoutEstimateAndSnippetsTest {
    private fun parse(text: String): StructuredWorkout =
        assertIs<WorkoutParseResult.Success>(WorkoutTextParser.parse(text), text).workout

    private val workout = parse(
        "- 10m\n- 1km 4:00/km Pace\n- 10m Z3 Pace\n- lap\n\n2x\n- 400mtr 4:00/km Pace"
    )

    @Test
    fun `estimates use resolved pace midpoints and count steps they cannot size`() {
        val settings = RunSettings(profile = UserProfile(thresholdPace = Pace(300.0)))
        val estimate = workout.estimate(settings)
        assertEquals(600.0 + 240.0 + 600.0 + 2 * 96.0, estimate.seconds, 1e-9)
        // Z3 pace from 300 s/km threshold: 318..342 s/km, midpoint 330.
        assertEquals(1000.0 + 600.0 / 330.0 * 1000.0 + 800.0, estimate.meters, 1e-9)
        assertEquals(1, estimate.stepsWithoutTime)
        assertEquals(2, estimate.stepsWithoutDistance)
        assertTrue(estimate.timeEstimated)
        assertTrue(estimate.distanceEstimated)
    }

    @Test
    fun `without the profile reference zone steps stay unsized`() {
        val estimate = workout.estimate()
        assertEquals(1800.0, estimate.meters, 1e-9)
        assertEquals(3, estimate.stepsWithoutDistance)
        val plain = parse("- 10m\n- 2km").estimate()
        assertEquals(600.0, plain.seconds)
        assertEquals(2000.0, plain.meters)
        assertEquals(false, plain.timeEstimated)
        assertEquals(false, plain.distanceEstimated)
    }

    @Test
    fun `templates are valid workouts`() {
        WorkoutSnippet.TEMPLATES.forEach { parse(it.text) }
    }

    @Test
    fun `blocks insert after the caret line and keep the workout valid`() {
        val base = "name: Base\n- 10m\n\n3x\n- 1km\n- 2m\n\n- 5m"
        val caretPositions =
            listOf(0, 3, base.indexOf("- 10m") + 5, base.indexOf("- 1km") + 1, base.length)
        WorkoutSnippet.BLOCKS.forEach { block ->
            caretPositions.forEach { caret ->
                val edit = WorkoutSnippet.insert(base, caret, block)
                val text = edit.applyTo(base)
                assertTrue(
                    WorkoutTextParser.parse(text) is WorkoutParseResult.Success,
                    "$block at $caret:\n$text"
                )
                assertTrue(
                    text.substring(0, edit.caret).trimEnd().endsWith(block.text.trimEnd()),
                    text
                )
            }
        }
        assertEquals(
            "Warmup\n- 15m Z2 HR\n",
            WorkoutSnippet.insert("", 0, WorkoutSnippet.WARMUP).applyTo("")
        )
        assertEquals(
            "- 5m\n\nCooldown\n- 10m Z1 HR\n",
            WorkoutSnippet.insert("- 5m", 2, WorkoutSnippet.COOLDOWN).applyTo("- 5m")
        )
    }
}
