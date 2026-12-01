package com.runpro.core.model.workout

import com.runpro.core.model.ModelJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Conformance suite shared with the standalone HTML editor: every `testdata/workouts/<name>.txt`
 * parses into `<name>.json`, and every `errors/<name>.txt` fails with exactly the lines of
 * `errors/<name>.errors`. The fixture file name is the fallback workout name.
 */
class WorkoutFixturesTest {
    private val root = File(
        System.getProperty("runpro.workouts") ?: error("runpro.workouts system property is not set")
    )

    private fun texts(dir: File): List<File> =
        dir.listFiles { file -> file.extension == "txt" }.orEmpty().sortedBy { it.name }

    @Test
    fun `valid fixtures parse into their expected model`() {
        val fixtures = texts(root)
        assertTrue(fixtures.size >= MIN_VALID_FIXTURES, "Missing valid fixtures in $root")
        fixtures.forEach { text ->
            val expected = File(text.parentFile, "${text.nameWithoutExtension}.json")
            assertTrue(expected.isFile, "Missing ${expected.name}")
            val workout = when (
                val result = WorkoutTextParser.parse(
                    text.readText(),
                    text.nameWithoutExtension
                )
            ) {
                is WorkoutParseResult.Success -> result.workout
                is WorkoutParseResult.Failure -> fail("${text.name}: ${result.errors}")
            }
            assertEquals(
                ModelJson.json.decodeFromString(
                    StructuredWorkout.serializer(),
                    expected.readText()
                ),
                workout,
                text.name
            )
        }
    }

    @Test
    fun `error fixtures fail with their expected lines`() {
        val fixtures = texts(File(root, "errors"))
        assertTrue(fixtures.size >= MIN_ERROR_FIXTURES, "Missing error fixtures in $root/errors")
        fixtures.forEach { text ->
            val expected = File(text.parentFile, "${text.nameWithoutExtension}.errors")
            assertTrue(expected.isFile, "Missing ${expected.name}")
            when (
                val result = WorkoutTextParser.parse(
                    text.readText(),
                    text.nameWithoutExtension
                )
            ) {
                is WorkoutParseResult.Success -> fail("${text.name} parsed: ${result.workout}")

                is WorkoutParseResult.Failure -> assertEquals(
                    expected.readLines().filter { it.isNotBlank() },
                    result.errors.map { it.toString() },
                    text.name
                )
            }
        }
    }

    private companion object {
        const val MIN_VALID_FIXTURES = 6
        const val MIN_ERROR_FIXTURES = 10
    }
}
