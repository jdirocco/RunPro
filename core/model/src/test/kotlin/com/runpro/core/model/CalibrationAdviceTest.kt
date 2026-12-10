package com.runpro.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.serialization.encodeToString

/** #220: pending GPS-assisted calibration suggestions, reviewed by the runner. */
class CalibrationAdviceTest {
    private val footpod = SourceId.ble("11:22:33:44:55:66")
    private val suggestion = CalibrationSuggestion(
        source = footpod.value,
        factor = 1.042,
        runId = "run-1",
        referenceMeters = 5210.0,
        measuredMeters = 5000.0
    )
    private val advice = CalibrationAdvice(listOf(suggestion))

    @Test
    fun `a suggestion is found by its source and replaced by a newer one`() {
        assertEquals(suggestion, advice.suggestionFor(footpod))
        assertNull(advice.suggestionFor(SourceId.HEALTH_SERVICES))
        val newer = suggestion.copy(factor = 1.03, runId = "run-2")
        assertEquals(listOf(newer), advice.with(newer).suggestions)
    }

    @Test
    fun `applying sets the factor and clears the suggestion, dismissing only clears it`() {
        val (calibration, after) = advice.apply(footpod, DistanceCalibration())!!
        assertEquals(1.042, calibration.factorOf(footpod))
        assertNull(after.suggestionFor(footpod))
        assertNull(advice.apply(SourceId.HEALTH_SERVICES, DistanceCalibration()))

        val dismissed = advice.dismiss(footpod)
        assertNull(dismissed.suggestionFor(footpod))
    }

    @Test
    fun `a suggestion the saved factor already matches is no longer pending`() {
        assertEquals(advice, advice.pending(DistanceCalibration()))
        assertNull(
            advice.pending(DistanceCalibration().with(footpod, 1.042)).suggestionFor(footpod)
        )
    }

    @Test
    fun `factors are validated and the advice survives a JSON round trip`() {
        assertFailsWith<IllegalArgumentException> { suggestion.copy(factor = 1.5) }
        assertFailsWith<IllegalArgumentException> { suggestion.copy(source = "gps") }
        assertFailsWith<IllegalArgumentException> { StrideReference(0.0, 170.0, "run-1") }
        val full = advice.copy(stride = StrideReference(1.05, 172.0, "run-1"))
        val json = ModelJson.json.encodeToString(full)
        assertEquals(full, ModelJson.json.decodeFromString<CalibrationAdvice>(json))
        assertEquals(CalibrationAdvice(), ModelJson.json.decodeFromString<CalibrationAdvice>("{}"))
    }
}
