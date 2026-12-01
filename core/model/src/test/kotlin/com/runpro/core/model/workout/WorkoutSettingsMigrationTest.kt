package com.runpro.core.model.workout

import com.runpro.core.model.IntervalTarget
import com.runpro.core.model.IntervalWorkout
import com.runpro.core.model.WorkoutJson
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.migrateLegacyWorkout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class WorkoutSettingsMigrationTest {
    private val legacy = IntervalWorkout(
        IntervalTarget(seconds = 600),
        6,
        IntervalTarget(seconds = 180),
        IntervalTarget(meters = 400.0),
        IntervalTarget(seconds = 300)
    )

    private val structured = StructuredWorkout(
        id = "easy",
        name = "Easy",
        items = listOf(WorkoutStep(end = StepEnd.Lap))
    )

    @Test
    fun `saved legacy interval settings become a structured workout`() {
        val saved = WorkoutSettings(autoLapMeters = 500.0, workout = legacy)

        val migrated = saved.migrateLegacyWorkout()

        assertNull(migrated.workout)
        assertEquals(legacy.toStructuredWorkout(), migrated.structuredWorkout)
        assertEquals(500.0, migrated.autoLapMeters)
        assertEquals(saved.runSettings, migrated.runSettings)
    }

    @Test
    fun `free runs and structured settings are unchanged by the migration`() {
        val free = WorkoutSettings(autoLapMeters = null)
        assertSame(free, free.migrateLegacyWorkout())
        val selected = WorkoutSettings(structuredWorkout = structured)
        assertSame(selected, selected.migrateLegacyWorkout())
    }

    @Test
    fun `a run has at most one kind of workout`() {
        assertFailsWith<IllegalArgumentException> {
            WorkoutSettings(workout = legacy, structuredWorkout = structured)
        }
    }

    @Test
    fun `the structured workout snapshot is additive JSON and legacy settings still decode`() {
        val settings = WorkoutSettings(structuredWorkout = structured)
        val json = WorkoutJson.json.encodeToString(WorkoutSettings.serializer(), settings)
        assertEquals(
            settings,
            WorkoutJson.json.decodeFromString(WorkoutSettings.serializer(), json)
        )

        // A #24 journal snapshot: no structuredWorkout property at all.
        val old = """{"autoLapMeters":1000.0,"workout":{"warmUp":null,"repetitions":2,""" +
            """"work":{"seconds":60,"meters":null},"recovery":{"seconds":30,"meters":null},""" +
            """"coolDown":null}}"""
        val decoded = WorkoutJson.json.decodeFromString(WorkoutSettings.serializer(), old)
        assertEquals(2, decoded.workout?.repetitions)
        assertNull(decoded.structuredWorkout)
    }
}
