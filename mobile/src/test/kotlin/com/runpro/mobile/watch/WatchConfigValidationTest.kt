package com.runpro.mobile.watch

import com.runpro.core.model.AlertSettings
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.HeartRateZones
import com.runpro.core.model.HrZoneMethod
import com.runpro.core.model.Pace
import com.runpro.core.model.PaceZones
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure unit tests for Watch tab input validation bounds and live HR/pace zone previews (#224). */
class WatchConfigValidationTest {

    @Test
    fun `profile validation accepts valid bounds and clears blank fields`() {
        val valid = validateProfile(
            ProfileDraft(
                maxHr = "190",
                restingHr = "48",
                lthr = "172",
                thresholdPace = "4:10",
                weight = "68,5"
            ),
            DisplayUnits.METRIC
        )
        assertTrue(valid.errors.isEmpty())
        val profile = requireNotNull(valid.profile)
        assertEquals(190, profile.maxHeartRate)
        assertEquals(48, profile.restingHeartRate)
        assertEquals(172, profile.lactateThresholdHeartRate)
        assertEquals(250.0, requireNotNull(profile.thresholdPace).secondsPerKilometer, 0.001)
        assertEquals(68.5, requireNotNull(profile.weightKg), 0.001)

        val cleared = validateProfile(ProfileDraft(), DisplayUnits.METRIC)
        assertTrue(cleared.errors.isEmpty())
        assertEquals(UserProfile(), cleared.profile)
    }

    @Test
    fun `profile validation rejects out-of-range values and cross-field inversions`() {
        val outOfRange = validateProfile(
            ProfileDraft(
                maxHr = "251",
                restingHr = "19",
                lthr = "59",
                thresholdPace = "1:59",
                weight = "301"
            ),
            DisplayUnits.METRIC
        )
        assertNull(outOfRange.profile)
        assertEquals(ValidationError.OUT_OF_RANGE, outOfRange.errors[ProfileFieldKey.MAX_HR])
        assertEquals(ValidationError.OUT_OF_RANGE, outOfRange.errors[ProfileFieldKey.RESTING_HR])
        assertEquals(ValidationError.OUT_OF_RANGE, outOfRange.errors[ProfileFieldKey.LTHR])
        assertEquals(
            ValidationError.OUT_OF_RANGE,
            outOfRange.errors[ProfileFieldKey.THRESHOLD_PACE]
        )
        assertEquals(ValidationError.OUT_OF_RANGE, outOfRange.errors[ProfileFieldKey.WEIGHT])

        val inverted = validateProfile(
            ProfileDraft(maxHr = "120", restingHr = "120", lthr = "120"),
            DisplayUnits.METRIC
        )
        assertNull(inverted.profile)
        assertEquals(
            ValidationError.RESTING_NOT_BELOW_LTHR,
            inverted.errors[ProfileFieldKey.RESTING_HR]
        )
        assertEquals(ValidationError.LTHR_NOT_BELOW_MAX, inverted.errors[ProfileFieldKey.LTHR])

        val restingAboveMax = validateProfile(
            ProfileDraft(maxHr = "120", restingHr = "125"),
            DisplayUnits.METRIC
        )
        assertNull(restingAboveMax.profile)
        assertEquals(
            ValidationError.RESTING_NOT_BELOW_MAX,
            restingAboveMax.errors[ProfileFieldKey.RESTING_HR]
        )

        val badPace = validateProfile(
            ProfileDraft(thresholdPace = "4:65"),
            DisplayUnits.METRIC
        )
        assertEquals(
            ValidationError.INVALID_PACE_FORMAT,
            badPace.errors[ProfileFieldKey.THRESHOLD_PACE]
        )
    }

    @Test
    fun `profile validation handles imperial pace and weight and preserves exact base`() {
        val base = UserProfile(
            thresholdPace = Pace(UserProfile.MIN_THRESHOLD_PACE_SEC),
            weightKg = 70.0
        )
        val draft = ProfileDraft.from(base, DisplayUnits.IMPERIAL)
        val validated = validateProfile(draft, DisplayUnits.IMPERIAL, base)
        assertTrue("Unexpected errors: ${validated.errors}", validated.errors.isEmpty())
        assertEquals(base, validated.profile)

        val edited = validateProfile(
            ProfileDraft(thresholdPace = "7:00", weight = "154.3"),
            DisplayUnits.IMPERIAL
        )
        assertTrue(edited.errors.isEmpty())
        val profile = requireNotNull(edited.profile)
        assertEquals(
            420.0 / paceScale(DisplayUnits.IMPERIAL),
            profile.thresholdPace!!.secondsPerKilometer,
            0.01
        )
        assertEquals(70.0, profile.weightKg!!, 0.05)
    }

    @Test
    fun `alerts validation enforces HR, pace and cooldown bounds and ordering`() {
        val valid = validateAlerts(
            AlertsDraft(
                hrLow = "120",
                hrHigh = "175",
                paceFast = "4:00",
                paceSlow = "5:30",
                cooldownSeconds = "60"
            ),
            AlertSettings(),
            DisplayUnits.METRIC
        )
        assertTrue(valid.errors.isEmpty())
        val alerts = requireNotNull(valid.alerts)
        assertEquals(120, alerts.hrLowBpm)
        assertEquals(175, alerts.hrHighBpm)
        assertEquals(240.0, alerts.paceFast!!.secondsPerKilometer, 0.001)
        assertEquals(330.0, alerts.paceSlow!!.secondsPerKilometer, 0.001)
        assertEquals(60, alerts.cooldownSeconds)

        val inverted = validateAlerts(
            AlertsDraft(
                hrLow = "175",
                hrHigh = "170",
                paceFast = "5:30",
                paceSlow = "4:30",
                cooldownSeconds = "4"
            ),
            AlertSettings(),
            DisplayUnits.METRIC
        )
        assertNull(inverted.alerts)
        assertEquals(ValidationError.HR_LOW_NOT_BELOW_HIGH, inverted.errors[AlertFieldKey.HR_LOW])
        assertEquals(
            ValidationError.PACE_FAST_NOT_FASTER_THAN_SLOW,
            inverted.errors[AlertFieldKey.PACE_FAST]
        )
        assertEquals(ValidationError.OUT_OF_RANGE, inverted.errors[AlertFieldKey.COOLDOWN])

        val tooHigh = validateAlerts(
            AlertsDraft(hrHigh = "251", paceSlow = "30:01", cooldownSeconds = "301"),
            AlertSettings(),
            DisplayUnits.METRIC
        )
        assertEquals(ValidationError.OUT_OF_RANGE, tooHigh.errors[AlertFieldKey.HR_HIGH])
        assertEquals(ValidationError.OUT_OF_RANGE, tooHigh.errors[AlertFieldKey.PACE_SLOW])
        assertEquals(ValidationError.OUT_OF_RANGE, tooHigh.errors[AlertFieldKey.COOLDOWN])
    }

    @Test
    fun `auto-lap and countdown bounds validate cleanly`() {
        assertEquals(AutoLapValidation.Valid(null), validateAutoLapMeters(""))
        assertEquals(AutoLapValidation.Valid(50.0), validateAutoLapMeters("50"))
        assertEquals(AutoLapValidation.Valid(1000.0), validateAutoLapMeters("1000"))
        assertEquals(AutoLapValidation.Valid(50_000.0), validateAutoLapMeters("50000"))
        assertEquals(
            AutoLapValidation.Invalid(ValidationError.OUT_OF_RANGE),
            validateAutoLapMeters("49")
        )
        assertEquals(
            AutoLapValidation.Invalid(ValidationError.OUT_OF_RANGE),
            validateAutoLapMeters("50001")
        )
        assertEquals(
            AutoLapValidation.Invalid(ValidationError.INVALID_NUMBER),
            validateAutoLapMeters("abc")
        )

        assertFalse(isValidCountdownSeconds(-1))
        assertTrue(isValidCountdownSeconds(0))
        assertTrue(isValidCountdownSeconds(RunSettings.MAX_COUNTDOWN_SECONDS))
        assertFalse(isValidCountdownSeconds(RunSettings.MAX_COUNTDOWN_SECONDS + 1))
    }

    @Test
    fun `HR and pace zone preview rows match core HeartRateZones and PaceZones`() {
        val maxZones = HeartRateZones.fromMaxHeartRate(190)
        val maxRows = buildHrZoneRows(maxZones, HrZoneMethod.MAX_HR)
        assertEquals(5, maxRows.size)
        assertEquals(HrZoneRow(1, "50–59%", 95, 113), maxRows[0])
        assertEquals(HrZoneRow(2, "60–69%", 114, 132), maxRows[1])
        assertEquals(HrZoneRow(3, "70–79%", 133, 151), maxRows[2])
        assertEquals(HrZoneRow(4, "80–89%", 152, 170), maxRows[3])
        assertEquals(HrZoneRow(5, "90%+", 171, null), maxRows[4])

        val lthrZones = HeartRateZones.fromLactateThreshold(170)
        val lthrRows = buildHrZoneRows(lthrZones, HrZoneMethod.LTHR)
        assertEquals(5, lthrRows.size)
        assertEquals("65–84%", lthrRows[0].percentRange)
        assertEquals(lthrZones.rangeFor(1).first, lthrRows[0].lowBpm)
        assertEquals(lthrZones.rangeFor(1).last, lthrRows[0].highBpm)
        assertEquals("100%+", lthrRows[4].percentRange)
        assertEquals(170, lthrRows[4].lowBpm)
        assertNull(lthrRows[4].highBpm)

        val paceZones = PaceZones.fromThreshold(Pace(250.0))
        val paceRows = buildPaceZoneRows(paceZones)
        assertEquals(5, paceRows.size)
        assertNull(paceRows[0].slowest)
        assertEquals("5:23", formatPace(paceRows[0].fastest!!, DisplayUnits.METRIC))
        assertEquals("4:45", formatPace(paceRows[1].fastest!!, DisplayUnits.METRIC))
        assertEquals("5:23", formatPace(paceRows[1].slowest!!, DisplayUnits.METRIC))
        assertEquals("4:08", formatPace(paceRows[4].slowest!!, DisplayUnits.METRIC))
        assertNull(paceRows[4].fastest)
        assertEquals("8:39", formatPace(paceRows[0].fastest!!, DisplayUnits.IMPERIAL))
    }

    @Test
    fun `live zone previews still compute from valid HR or pace while another field is invalid`() {
        val partial = validateProfile(
            ProfileDraft(maxHr = "200", lthr = "180", thresholdPace = "4:00", weight = "999"),
            DisplayUnits.METRIC
        )
        assertNull(partial.profile)
        assertNotNull(previewHrZones(partial, HrZoneMethod.MAX_HR))
        assertNotNull(previewHrZones(partial, HrZoneMethod.LTHR))
        assertNotNull(previewPaceZones(partial))
        assertEquals(100, previewHrZones(partial, HrZoneMethod.MAX_HR)!!.rangeFor(1).first)
    }
}
