package com.runpro.mobile.watch

import com.runpro.core.model.AlertSettings
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Pace
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile

internal const val MIN_AUTO_LAP_METERS = 50.0
internal const val MAX_AUTO_LAP_METERS = 50_000.0

internal enum class ProfileFieldKey {
    MAX_HR,
    RESTING_HR,
    LTHR,
    THRESHOLD_PACE,
    WEIGHT
}

internal enum class AlertFieldKey {
    HR_LOW,
    HR_HIGH,
    PACE_FAST,
    PACE_SLOW,
    COOLDOWN
}

internal enum class ValidationError {
    INVALID_NUMBER,
    OUT_OF_RANGE,
    RESTING_NOT_BELOW_MAX,
    RESTING_NOT_BELOW_LTHR,
    LTHR_NOT_BELOW_MAX,
    HR_LOW_NOT_BELOW_HIGH,
    PACE_FAST_NOT_FASTER_THAN_SLOW,
    INVALID_PACE_FORMAT
}

internal data class ProfileDraft(
    val maxHr: String = "",
    val restingHr: String = "",
    val lthr: String = "",
    val thresholdPace: String = "",
    val weight: String = ""
) {
    companion object {
        fun from(profile: UserProfile, units: DisplayUnits): ProfileDraft = ProfileDraft(
            maxHr = profile.maxHeartRate?.toString().orEmpty(),
            restingHr = profile.restingHeartRate?.toString().orEmpty(),
            lthr = profile.lactateThresholdHeartRate?.toString().orEmpty(),
            thresholdPace = profile.thresholdPace?.let { formatPace(it, units) }.orEmpty(),
            weight = profile.weightKg?.let { formatWeight(it, units) }.orEmpty()
        )
    }
}

internal data class ProfileValidation(
    val profile: UserProfile?,
    val errors: Map<ProfileFieldKey, ValidationError>,
    val previewMaxHr: Int?,
    val previewLthr: Int?,
    val previewThresholdPace: Pace?
)

internal data class AlertsDraft(
    val hrLow: String = "",
    val hrHigh: String = "",
    val paceFast: String = "",
    val paceSlow: String = "",
    val cooldownSeconds: String = AlertSettings.DEFAULT_COOLDOWN_SECONDS.toString()
) {
    companion object {
        fun from(alerts: AlertSettings, units: DisplayUnits): AlertsDraft = AlertsDraft(
            hrLow = alerts.hrLowBpm?.toString().orEmpty(),
            hrHigh = alerts.hrHighBpm?.toString().orEmpty(),
            paceFast = alerts.paceFast?.let { formatPace(it, units) }.orEmpty(),
            paceSlow = alerts.paceSlow?.let { formatPace(it, units) }.orEmpty(),
            cooldownSeconds = alerts.cooldownSeconds.toString()
        )
    }
}

internal data class AlertsValidation(
    val alerts: AlertSettings?,
    val errors: Map<AlertFieldKey, ValidationError>
)

internal sealed interface AutoLapValidation {
    data class Valid(val meters: Double?) : AutoLapValidation

    data class Invalid(val error: ValidationError) : AutoLapValidation
}

internal fun validateProfile(
    draft: ProfileDraft,
    units: DisplayUnits,
    base: UserProfile = UserProfile()
): ProfileValidation {
    val errors = linkedMapOf<ProfileFieldKey, ValidationError>()

    val maxHr = parseOptionalIntInRange(
        raw = draft.maxHr,
        range = UserProfile.MIN_MAX_HR..UserProfile.MAX_HR,
        onError = { errors[ProfileFieldKey.MAX_HR] = it }
    )
    val restingHr = parseOptionalIntInRange(
        raw = draft.restingHr,
        range = UserProfile.MIN_RESTING_HR..UserProfile.MAX_RESTING_HR,
        onError = { errors[ProfileFieldKey.RESTING_HR] = it }
    )
    val lthr = parseOptionalIntInRange(
        raw = draft.lthr,
        range = UserProfile.MIN_LTHR..UserProfile.MAX_HR,
        onError = { errors[ProfileFieldKey.LTHR] = it }
    )
    val thresholdPace = parseOptionalPaceInRange(
        raw = draft.thresholdPace,
        units = units,
        base = base.thresholdPace,
        range = UserProfile.MIN_THRESHOLD_PACE_SEC..UserProfile.MAX_THRESHOLD_PACE_SEC,
        onError = { errors[ProfileFieldKey.THRESHOLD_PACE] = it }
    )
    val weightKg = parseOptionalWeightInRange(
        raw = draft.weight,
        units = units,
        base = base.weightKg,
        onError = { errors[ProfileFieldKey.WEIGHT] = it }
    )

    checkProfileRelationships(maxHr, restingHr, lthr, errors)

    val profile = if (errors.isEmpty()) {
        UserProfile(
            maxHeartRate = maxHr,
            restingHeartRate = restingHr,
            weightKg = weightKg,
            lactateThresholdHeartRate = lthr,
            thresholdPace = thresholdPace
        )
    } else {
        null
    }
    return ProfileValidation(
        profile = profile,
        errors = errors,
        previewMaxHr = maxHr,
        previewLthr = lthr,
        previewThresholdPace = thresholdPace
    )
}

internal fun validateAlerts(
    draft: AlertsDraft,
    current: AlertSettings,
    units: DisplayUnits
): AlertsValidation {
    val errors = linkedMapOf<AlertFieldKey, ValidationError>()

    val hrLow = parseOptionalIntInRange(
        raw = draft.hrLow,
        range = AlertSettings.MIN_HR_ALERT..AlertSettings.MAX_HR_ALERT,
        onError = { errors[AlertFieldKey.HR_LOW] = it }
    )
    val hrHigh = parseOptionalIntInRange(
        raw = draft.hrHigh,
        range = AlertSettings.MIN_HR_ALERT..AlertSettings.MAX_HR_ALERT,
        onError = { errors[AlertFieldKey.HR_HIGH] = it }
    )
    if (hrLow != null && hrHigh != null && hrLow >= hrHigh) {
        errors[AlertFieldKey.HR_LOW] = ValidationError.HR_LOW_NOT_BELOW_HIGH
        errors[AlertFieldKey.HR_HIGH] = ValidationError.HR_LOW_NOT_BELOW_HIGH
    }

    val paceFast = parseOptionalPaceInRange(
        raw = draft.paceFast,
        units = units,
        base = current.paceFast,
        range = AlertSettings.MIN_PACE_SEC..AlertSettings.MAX_PACE_SEC,
        onError = { errors[AlertFieldKey.PACE_FAST] = it }
    )
    val paceSlow = parseOptionalPaceInRange(
        raw = draft.paceSlow,
        units = units,
        base = current.paceSlow,
        range = AlertSettings.MIN_PACE_SEC..AlertSettings.MAX_PACE_SEC,
        onError = { errors[AlertFieldKey.PACE_SLOW] = it }
    )
    if (paceFast != null && paceSlow != null && paceFast >= paceSlow) {
        errors[AlertFieldKey.PACE_FAST] = ValidationError.PACE_FAST_NOT_FASTER_THAN_SLOW
        errors[AlertFieldKey.PACE_SLOW] = ValidationError.PACE_FAST_NOT_FASTER_THAN_SLOW
    }

    val cooldown = parseRequiredIntInRange(
        raw = draft.cooldownSeconds,
        range = AlertSettings.MIN_COOLDOWN_SECONDS..AlertSettings.MAX_COOLDOWN_SECONDS,
        onError = { errors[AlertFieldKey.COOLDOWN] = it }
    )

    val validated = if (errors.isEmpty() && cooldown != null) {
        current.copy(
            hrLowBpm = hrLow,
            hrHighBpm = hrHigh,
            paceFast = paceFast,
            paceSlow = paceSlow,
            cooldownSeconds = cooldown
        )
    } else {
        null
    }
    return AlertsValidation(alerts = validated, errors = errors)
}

internal fun validateAutoLapMeters(raw: String): AutoLapValidation {
    val trimmed = raw.trim()
    val parsed = trimmed.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    return when {
        trimmed.isEmpty() -> AutoLapValidation.Valid(null)
        parsed == null -> AutoLapValidation.Invalid(ValidationError.INVALID_NUMBER)
        parsed in MIN_AUTO_LAP_METERS..MAX_AUTO_LAP_METERS -> AutoLapValidation.Valid(parsed)
        else -> AutoLapValidation.Invalid(ValidationError.OUT_OF_RANGE)
    }
}

internal fun isValidCountdownSeconds(seconds: Int): Boolean =
    seconds in 0..RunSettings.MAX_COUNTDOWN_SECONDS

private fun checkProfileRelationships(
    maxHr: Int?,
    restingHr: Int?,
    lthr: Int?,
    errors: MutableMap<ProfileFieldKey, ValidationError>
) {
    if (restingHr != null && maxHr != null && restingHr >= maxHr) {
        errors[ProfileFieldKey.RESTING_HR] = ValidationError.RESTING_NOT_BELOW_MAX
    }
    if (restingHr != null && lthr != null && restingHr >= lthr) {
        errors[ProfileFieldKey.RESTING_HR] = ValidationError.RESTING_NOT_BELOW_LTHR
    }
    if (lthr != null && maxHr != null && lthr >= maxHr) {
        errors[ProfileFieldKey.LTHR] = ValidationError.LTHR_NOT_BELOW_MAX
    }
}

private fun parseOptionalIntInRange(
    raw: String,
    range: IntRange,
    onError: (ValidationError) -> Unit
): Int? {
    val trimmed = raw.trim()
    return if (trimmed.isEmpty()) null else parseRequiredIntInRange(trimmed, range, onError)
}

private fun parseRequiredIntInRange(
    raw: String,
    range: IntRange,
    onError: (ValidationError) -> Unit
): Int? {
    val parsed = raw.trim().toIntOrNull()
    return when {
        parsed == null -> {
            onError(ValidationError.INVALID_NUMBER)
            null
        }

        parsed !in range -> {
            onError(ValidationError.OUT_OF_RANGE)
            null
        }

        else -> parsed
    }
}

private fun parseOptionalPaceInRange(
    raw: String,
    units: DisplayUnits,
    base: Pace?,
    range: ClosedFloatingPointRange<Double>,
    onError: (ValidationError) -> Unit
): Pace? {
    val trimmed = raw.trim()
    val parsed = if (trimmed.isEmpty()) null else parsePace(trimmed, units)
    return when {
        trimmed.isEmpty() -> null

        base != null && trimmed == formatPace(base, units) -> base

        parsed == null -> {
            onError(ValidationError.INVALID_PACE_FORMAT)
            null
        }

        parsed.secondsPerKilometer !in range -> {
            onError(ValidationError.OUT_OF_RANGE)
            null
        }

        else -> parsed
    }
}

private fun parseOptionalWeightInRange(
    raw: String,
    units: DisplayUnits,
    base: Double?,
    onError: (ValidationError) -> Unit
): Double? {
    val trimmed = raw.trim()
    val parsed = if (trimmed.isEmpty()) null else parseWeightKg(trimmed, units)
    return when {
        trimmed.isEmpty() -> null

        base != null && trimmed.replace(',', '.') == formatWeight(base, units) -> base

        parsed == null -> {
            onError(ValidationError.INVALID_NUMBER)
            null
        }

        parsed !in UserProfile.MIN_WEIGHT_KG..UserProfile.MAX_WEIGHT_KG -> {
            onError(ValidationError.OUT_OF_RANGE)
            null
        }

        else -> parsed
    }
}
