package com.runpro.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class SourcePrioritiesTest {
    @Test
    fun `defaults prefer external sensors for all configurable metrics`() {
        val defaults = SourcePriorities()
        assertEquals(SourcePreference.EXTERNAL_FIRST, defaults.heartRate)
        assertEquals(SourcePreference.EXTERNAL_FIRST, defaults.cadence)
        assertEquals(SourcePreference.EXTERNAL_FIRST, defaults.distance)
        assertEquals(SourcePreference.EXTERNAL_FIRST, defaults.speed)
        assertEquals(SourcePreference.EXTERNAL_FIRST, defaults.preferenceFor(Metric.HEART_RATE))
        assertEquals(SourcePreference.EXTERNAL_FIRST, defaults.preferenceFor(Metric.CADENCE))
        assertEquals(SourcePreference.EXTERNAL_FIRST, defaults.preferenceFor(Metric.DISTANCE))
        assertEquals(SourcePreference.EXTERNAL_FIRST, defaults.preferenceFor(Metric.SPEED))
        assertNull(defaults.preferenceFor(Metric.LOCATION))
        assertNull(defaults.preferenceFor(Metric.ELEVATION))
        assertNull(defaults.preferenceFor(Metric.POWER))
    }

    @Test
    fun `withPreference updates only the requested metric`() {
        val updated = SourcePriorities()
            .withPreference(Metric.DISTANCE, SourcePreference.WATCH_FIRST)
            .withPreference(Metric.HEART_RATE, SourcePreference.WATCH_FIRST)
            .withPreference(Metric.LOCATION, SourcePreference.WATCH_FIRST)

        assertEquals(SourcePreference.WATCH_FIRST, updated.heartRate)
        assertEquals(SourcePreference.EXTERNAL_FIRST, updated.cadence)
        assertEquals(SourcePreference.WATCH_FIRST, updated.distance)
        assertEquals(SourcePreference.EXTERNAL_FIRST, updated.speed)
    }

    @Test
    fun `source priorities round trip in RunSettings and WorkoutSettings JSON`() {
        val priorities = SourcePriorities(
            heartRate = SourcePreference.WATCH_FIRST,
            cadence = SourcePreference.EXTERNAL_FIRST,
            distance = SourcePreference.WATCH_FIRST,
            speed = SourcePreference.WATCH_FIRST
        )
        val workout = WorkoutSettings(runSettings = RunSettings(sourcePriorities = priorities))
        val encoded = WorkoutJson.json.encodeToString(workout)
        val decoded = WorkoutJson.json.decodeFromString<WorkoutSettings>(encoded)
        assertEquals(priorities, decoded.runSettings.sourcePriorities)
    }

    @Test
    fun `legacy RunSettings JSON without sourcePriorities defaults to external first`() {
        val legacyJson = """{"units":"METRIC","autoPause":true,"countdownSeconds":3}"""
        val decoded = WorkoutJson.json.decodeFromString<RunSettings>(legacyJson)
        assertEquals(SourcePriorities(), decoded.sourcePriorities)
        assertEquals(true, decoded.autoPause)
        assertEquals(3, decoded.countdownSeconds)
    }
}
