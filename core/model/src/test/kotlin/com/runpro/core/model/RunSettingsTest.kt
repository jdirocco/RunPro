package com.runpro.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class RunSettingsTest {
    @Test
    fun `defaults preserve existing runs and settings round trip`() {
        val old = WorkoutJson.json.decodeFromString<WorkoutSettings>("{}")
        assertEquals(RunSettings(), old.runSettings)
        assertEquals(DisplayTheme.DARK, old.runSettings.theme)
        assertFalse(old.runSettings.autoPause)
        assertFalse(old.runSettings.debugTrace)
        assertFalse(old.runSettings.keepScreenOn)
        val settings = RunSettings(
            DisplayUnits.IMPERIAL,
            UserProfile(190, 50, 72.5),
            true,
            5,
            true,
            theme = DisplayTheme.LIGHT,
            keepScreenOn = true,
            runMode = RunMode.INDOOR
        )
        assertEquals(
            settings,
            WorkoutJson.json.decodeFromString<RunSettings>(
                WorkoutJson.json.encodeToString(settings)
            )
        )
    }

    @Test
    fun `legacy settings json without theme or keepScreenOn uses safe defaults`() {
        val legacy = """{"units":"METRIC","autoPause":false}"""
        val decoded = WorkoutJson.json.decodeFromString<RunSettings>(legacy)
        assertEquals(DisplayTheme.DARK, decoded.theme)
        assertFalse(decoded.keepScreenOn)
        assertEquals(RunMode.OUTDOOR, decoded.runMode)
    }

    @Test
    fun `an indoor run mode survives the workout snapshot and defaults to outdoor`() {
        assertEquals(RunMode.OUTDOOR, RunSettings().runMode)
        val indoor = WorkoutSettings(runSettings = RunSettings(runMode = RunMode.INDOOR))
        val json = WorkoutJson.json.encodeToString(indoor)
        assertTrue(json.contains("\"runMode\":\"INDOOR\""))
        assertEquals(indoor, WorkoutJson.json.decodeFromString<WorkoutSettings>(json))
    }

    @Test
    fun `profile rejects impossible values and inverted heart rates`() {
        assertFailsWith<IllegalArgumentException> { UserProfile(maxHeartRate = 301) }
        assertFailsWith<IllegalArgumentException> { UserProfile(restingHeartRate = 0) }
        assertFailsWith<IllegalArgumentException> { UserProfile(100, 100) }
        assertFailsWith<IllegalArgumentException> { UserProfile(weightKg = Double.NaN) }
        assertFailsWith<IllegalArgumentException> { UserProfile(weightKg = -1.0) }
        assertFailsWith<IllegalArgumentException> { RunSettings(countdownSeconds = -1) }
    }
}
