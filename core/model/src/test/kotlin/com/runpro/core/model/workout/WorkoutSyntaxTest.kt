package com.runpro.core.model.workout

import com.runpro.core.model.workout.SyntaxKind.BULLET
import com.runpro.core.model.workout.SyntaxKind.CADENCE
import com.runpro.core.model.workout.SyntaxKind.CUE
import com.runpro.core.model.workout.SyntaxKind.END
import com.runpro.core.model.workout.SyntaxKind.HEADER
import com.runpro.core.model.workout.SyntaxKind.NAME
import com.runpro.core.model.workout.SyntaxKind.REPEAT
import com.runpro.core.model.workout.SyntaxKind.TARGET
import com.runpro.core.model.workout.SyntaxKind.UNKNOWN
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Syntax highlighting tokens of the phone editor (#226), checked against `testdata/workouts/`. */
class WorkoutSyntaxTest {
    private val root = File(
        System.getProperty("runpro.workouts") ?: error("runpro.workouts system property is not set")
    )

    private fun kinds(text: String): List<Pair<String, SyntaxKind>> =
        WorkoutSyntax.tokenize(text).map { text.substring(it.start, it.end) to it.kind }

    @Test
    fun `step tokens are bullet, cue, end, target and cadence`() {
        assertEquals(
            listOf(
                "-" to BULLET,
                "Hill" to CUE,
                "sprint" to CUE,
                "30s" to END,
                "Z5" to TARGET,
                "HR" to TARGET,
                "180-190spm" to CADENCE
            ),
            kinds("  - Hill sprint 30s Z5 HR 180-190spm")
        )
        assertEquals(
            listOf("-" to BULLET, "Easy" to CUE, "10m" to END, "<140bpm" to TARGET),
            kinds("- Easy 10m <140bpm")
        )
        assertEquals(
            listOf("-" to BULLET, "1km" to END, "4:05-4:15/km" to TARGET, "Pace" to TARGET),
            kinds("- 1km 4:05-4:15/km Pace")
        )
    }

    @Test
    fun `name, headers and repeats are whole lines`() {
        assertEquals(
            listOf(
                "name: Threshold" to NAME,
                "Warmup" to HEADER,
                "Main Set 3x" to REPEAT,
                "4x" to REPEAT
            ),
            kinds("name: Threshold\n\nWarmup\nMain Set 3x\n  4x  ")
        )
    }

    @Test
    fun `unknown text after the end condition and steps without an end are marked`() {
        assertEquals(
            listOf("-" to BULLET, "10m" to END, "250W" to UNKNOWN, "Z2" to UNKNOWN),
            kinds("- 10m 250W Z2")
        )
        assertEquals(listOf("-" to BULLET, "Easy" to CUE, "run" to CUE), kinds("- Easy run"))
        // An end condition with an invalid value is still the end condition (the parser reports it).
        assertEquals(listOf("-" to BULLET, "0m" to END), kinds("- 0m"))
        assertEquals(
            listOf("-" to BULLET, "1m" to END, "Z9" to TARGET, "HR" to TARGET),
            kinds("- 1m Z9 HR")
        )
    }

    @Test
    fun `offsets follow every line terminator like the parser`() {
        val text = "Warmup\r\n- 10m\r- lap\n4x"
        assertEquals(
            listOf(
                "Warmup" to HEADER,
                "-" to BULLET,
                "10m" to END,
                "-" to BULLET,
                "lap" to END,
                "4x" to REPEAT
            ),
            kinds(text)
        )
        val lines = WorkoutSyntax.lines(text)
        assertEquals(4, lines.size)
        assertEquals(
            listOf("Warmup", "- 10m", "- lap", "4x"),
            lines.map {
                text.substring(it.start, it.end)
            }
        )
        assertEquals(listOf(1, 2, 3, 4), lines.map { it.number })
        assertEquals(3, WorkoutSyntax.lineAt(text, text.indexOf("lap")))
        assertEquals(1, WorkoutSyntax.lines("").size)
        assertEquals(3, WorkoutSyntax.lines("a\n\n").size)
    }

    @Test
    fun `valid fixtures have no unknown tokens and every non-blank character is classified`() {
        val fixtures = root.listFiles { file -> file.extension == "txt" }.orEmpty()
        assertTrue(fixtures.isNotEmpty())
        fixtures.forEach { file ->
            val text = file.readText()
            val tokens = WorkoutSyntax.tokenize(text)
            assertTrue(tokens.none { it.kind == UNKNOWN }, "${file.name}: $tokens")
            val covered = BooleanArray(text.length)
            tokens.forEach { token -> for (i in token.start until token.end) covered[i] = true }
            text.forEachIndexed { i, c ->
                assertTrue(c.isWhitespace() || covered[i], "${file.name} offset $i '$c'")
            }
            val steps = text.lines().count { it.trim().startsWith("-") }
            assertEquals(steps, tokens.count { it.kind == END }, file.name)
        }
    }

    @Test
    fun `error fixture lines map to source line ranges`() {
        val fixtures = File(root, "errors").listFiles { file -> file.extension == "txt" }.orEmpty()
        assertTrue(fixtures.isNotEmpty())
        fixtures.forEach { file ->
            val text = file.readText()
            val result = WorkoutTextParser.parse(text, file.nameWithoutExtension)
            val lines = WorkoutSyntax.lines(text)
            (result as WorkoutParseResult.Failure).errors.forEach { error ->
                assertTrue(error.line in 1..lines.size, "${file.name}: $error")
            }
        }
    }
}
