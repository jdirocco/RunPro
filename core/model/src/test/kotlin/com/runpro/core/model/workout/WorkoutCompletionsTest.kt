package com.runpro.core.model.workout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Caret completions of the phone editor (#226), the same cases as the removed HTML prototype's tests. */
class WorkoutCompletionsTest {
    private fun complete(text: String, caret: Int, choice: String): String {
        val context = assertNotNull(WorkoutCompletions.context(text, caret), text)
        assertTrue(
            choice in WorkoutCompletions.suggestions(context),
            "$text: ${WorkoutCompletions.suggestions(context)}"
        )
        return WorkoutCompletions.edit(text, context, choice).applyTo(text)
    }

    @Test
    fun `typing at the end of a token offers units, keywords and pace suffixes`() {
        listOf(
            Triple("- 10", "m", "- 10m"),
            Triple("- 1h2", "m", "- 1h2m"),
            Triple("- 1m Z2", "Z2 HR", "- 1m Z2 HR"),
            Triple("- 1m 90-95%", "% LTHR", "- 1m 90-95% LTHR"),
            Triple("- 1m 4:10", "/km Pace", "- 1m 4:10/km Pace"),
            Triple("- 1m 150", "bpm", "- 1m 150bpm"),
            Triple("- 1m 175", "spm", "- 1m 175spm"),
            Triple("- 1", "'", "- 1'"),
            Triple("- la", "lap", "- lap")
        ).forEach { (text, choice, expected) ->
            assertEquals(expected, complete(text, text.length, choice))
        }
    }

    @Test
    fun `a zone or percentage followed by a space offers only its target keywords`() {
        val zone = assertNotNull(WorkoutCompletions.context("- 1m Z2 ", 8))
        assertEquals(listOf("HR", "Pace"), WorkoutCompletions.suggestions(zone))
        val percent = assertNotNull(WorkoutCompletions.context("- 1m 90-95% ", 12))
        assertEquals(listOf("HR", "LTHR", "Pace"), WorkoutCompletions.suggestions(percent))
        val pace = assertNotNull(WorkoutCompletions.context("- 1m 4:10/km ", 13))
        assertEquals(listOf("Pace"), WorkoutCompletions.suggestions(pace))
        val partial = assertNotNull(WorkoutCompletions.context("- 1m Z2 H", 9))
        assertEquals(listOf("HR"), WorkoutCompletions.suggestions(partial))
    }

    @Test
    fun `choosing replaces the whole token, including text after the caret`() {
        listOf(
            listOf("- 10mi", 4, "mtr", "- 10mtr"),
            listOf("- 1m Z2 HR", 7, "Z3 Pace", "- 1m Z3 Pace"),
            listOf("- 1m Z2 H", 9, "HR", "- 1m Z2 HR"),
            listOf("- 1m 90-95% LTHR", 11, "% Pace", "- 1m 90-95% Pace"),
            listOf("- 1m 4:10/km Pace", 9, "/mi Pace", "- 1m 4:10/mi Pace")
        ).forEach { case ->
            val source = case[0] as String
            val context = assertNotNull(WorkoutCompletions.context(source, case[1] as Int))
            assertEquals(
                case[3],
                WorkoutCompletions.edit(source, context, case[2] as String).applyTo(source)
            )
        }
    }

    @Test
    fun `the edit reports the caret after the inserted text`() {
        val text = "- 10\n- 5m"
        val context = assertNotNull(WorkoutCompletions.context(text, 4))
        val edit = WorkoutCompletions.edit(text, context, "km")
        assertEquals("- 10km\n- 5m", edit.applyTo(text))
        assertEquals(6, edit.caret)
    }

    @Test
    fun `no completions outside step lines or before the bullet`() {
        assertNull(WorkoutCompletions.context("Warmup", 6))
        assertNull(WorkoutCompletions.context("name: Z2", 8))
        assertNull(WorkoutCompletions.context("- 10m", 0))
        assertNull(WorkoutCompletions.context("Warmup\n- 10", 3))
        assertNotNull(WorkoutCompletions.context("Warmup\n- 10", 11))
    }

    @Test
    fun `an empty prefix shows nothing unless all completions are requested`() {
        val context = assertNotNull(WorkoutCompletions.context("- ", 2))
        assertEquals(emptyList(), WorkoutCompletions.suggestions(context))
        assertEquals(
            WorkoutCompletions.ALL,
            WorkoutCompletions.suggestions(context, showAll = true)
        )
    }

    @Test
    fun `every completion example parses as part of a step`() {
        listOf(
            "- 1h2m30s",
            "- 1'30\"",
            "- 1m 4:10/km Pace",
            "- 1m 4:05/km-4:15/km Pace",
            "- 1m 5:00 Pace"
        )
            .forEach { assertTrue(WorkoutTextParser.parse(it) is WorkoutParseResult.Success, it) }
        listOf(
            "Z1 HR",
            "Z5 Pace",
            "Z2-Z3 HR",
            "<150bpm",
            ">170bpm",
            "150-160bpm",
            "175-185spm"
        ).forEach {
            assertTrue(it in WorkoutCompletions.ALL, it)
            assertTrue(WorkoutTextParser.parse("- 1m $it") is WorkoutParseResult.Success, it)
        }
    }
}
