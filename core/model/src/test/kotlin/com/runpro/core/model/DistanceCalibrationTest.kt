package com.runpro.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class DistanceCalibrationTest {
    private val footpod = SourceId.ble("11:22:33:44:55:66")
    private val watch = SourceId.HEALTH_SERVICES

    @Test
    fun `every source starts uncalibrated`() {
        val none = DistanceCalibration()
        assertEquals(1.0, none.factorOf(footpod))
        assertEquals(1.0, none.factorOf(watch))
        assertEquals(1.0, none.activeFactor(footpod, RunMode.OUTDOOR))
        assertEquals(1.0, none.activeFactor(watch, RunMode.INDOOR))
    }

    @Test
    fun `the watch factor applies only indoors, a footpod factor always`() {
        val calibration = DistanceCalibration()
            .with(watch, 1.08)
            .with(footpod, 0.97)
        assertEquals(1.08, calibration.activeFactor(watch, RunMode.INDOOR))
        assertEquals(1.0, calibration.activeFactor(watch, RunMode.OUTDOOR))
        assertEquals(0.97, calibration.activeFactor(footpod, RunMode.INDOOR))
        assertEquals(0.97, calibration.activeFactor(footpod, RunMode.OUTDOOR))
        assertEquals(1.0, calibration.activeFactor(SourceId.FUSED_LOCATION, RunMode.OUTDOOR))
    }

    @Test
    fun `factors are rounded to three decimals and kept within the limits`() {
        val calibration = DistanceCalibration()
        assertEquals(1.235, calibration.with(watch, 1.23456).factorOf(watch))
        assertEquals(1.3, calibration.with(watch, 1.9).factorOf(watch))
        assertEquals(0.7, calibration.with(watch, 0.2).factorOf(watch))
    }

    @Test
    fun `a factor of one or a reset removes the entry`() {
        val calibrated = DistanceCalibration().with(footpod, 1.05)
        assertEquals(DistanceCalibration(), calibrated.with(footpod, 1.0))
        assertEquals(DistanceCalibration(), calibrated.reset(footpod))
        assertEquals(1.0, calibrated.reset(footpod).factorOf(footpod))
    }

    @Test
    fun `a run correction multiplies the factor the run used`() {
        val calibration = DistanceCalibration().with(watch, 1.1)
        // The run used 1.1 and still read 5 % short: the next run uses 1.155.
        assertEquals(1.155, calibration.corrected(watch, 1.1, 1.05).factorOf(watch))
        // Never beyond the limits.
        assertEquals(1.3, calibration.corrected(watch, 1.1, 1.4).factorOf(watch))
    }

    @Test
    fun `the run factor is the target over the recorded distance`() {
        assertEquals(1.05, DistanceCalibration.runFactor(Distance(1000.0), Distance(1050.0)), 1e-12)
        assertTrue(DistanceCalibration.needsWarning(1.21))
        assertTrue(DistanceCalibration.needsWarning(0.79))
        assertFalse(DistanceCalibration.needsWarning(1.2))
        assertFalse(DistanceCalibration.needsWarning(0.8))
        assertTrue(DistanceCalibration.isValidRunFactor(0.5))
        assertTrue(DistanceCalibration.isValidRunFactor(1.5))
        assertFalse(DistanceCalibration.isValidRunFactor(1.51))
        assertFalse(DistanceCalibration.isValidRunFactor(Double.NaN))
    }

    @Test
    fun `only BLE sensors and the watch can be calibrated`() {
        assertTrue(DistanceCalibration.isCalibratable(footpod))
        assertTrue(DistanceCalibration.isCalibratable(watch))
        assertFalse(DistanceCalibration.isCalibratable(SourceId.FUSED_LOCATION))
        assertFailsWith<IllegalArgumentException> {
            DistanceCalibration(mapOf(SourceId.FUSED_LOCATION.value to 1.1))
        }
        assertFailsWith<IllegalArgumentException> {
            DistanceCalibration(mapOf(watch.value to 1.5))
        }
    }

    @Test
    fun `factors survive the settings snapshot and old settings have none`() {
        val settings = WorkoutSettings(
            runSettings = RunSettings(
                runMode = RunMode.INDOOR,
                calibration = DistanceCalibration().with(watch, 1.042).with(footpod, 0.988)
            )
        )
        val json = WorkoutJson.json.encodeToString(settings)
        assertTrue(json.contains("\"watch:health-services\":1.042"), json)
        assertEquals(settings, WorkoutJson.json.decodeFromString<WorkoutSettings>(json))
        val legacy = WorkoutJson.json.decodeFromString<RunSettings>("""{"runMode":"INDOOR"}""")
        assertEquals(DistanceCalibration(), legacy.calibration)
    }
}
