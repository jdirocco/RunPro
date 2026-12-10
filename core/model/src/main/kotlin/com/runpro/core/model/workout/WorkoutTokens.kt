package com.runpro.core.model.workout

import com.runpro.core.model.DistanceUnit
import com.runpro.core.model.UserProfile
import java.math.BigDecimal

/** A syntax error in one line; the parser adds the line number. */
internal class WorkoutSyntaxException(message: String) : IllegalArgumentException(message)

internal fun syntaxError(message: String): Nothing = throw WorkoutSyntaxException(message)

private const val NUMBER = """\d+(?:\.\d+)?"""

/** End conditions of a step. Tokens are lowercase; `original` is quoted in error messages. */
internal object EndTokens {
    private val HMS = Regex("""^(?:($NUMBER)h)?(?:($NUMBER)m)?(?:($NUMBER)s)?$""")
    private val PRIMES = Regex("""^(?:(\d{1,9})')?(?:(\d{1,9})")?$""")
    private val DISTANCE = Regex("""^($NUMBER)(mtr|km|mi)$""")
    private val SECONDS_PER_HOUR = BigDecimal(3600)
    private val SECONDS_PER_MINUTE = BigDecimal(60)
    private val METERS_PER_KM = BigDecimal(1000)
    private val METERS_PER_MILE = BigDecimal(DistanceUnit.MILE.meters.toString())
    private val MAX_SECONDS = BigDecimal(StepEnd.MAX_SECONDS)
    private val MAX_METERS = BigDecimal(StepEnd.MAX_METERS)
    private const val LAP = "lap"

    /** End condition, null when [token] is not one; throws when it is one with an invalid value. */
    fun parse(token: String, original: String): StepEnd? = when {
        token == LAP -> StepEnd.Lap

        token.isEmpty() -> null

        else -> HMS.matchEntire(token)?.let { time(hmsSeconds(it), original) }
            ?: PRIMES.matchEntire(token)?.let { time(primeSeconds(it), original) }
            ?: DISTANCE.matchEntire(token)?.let { distance(it, original) }
    }

    private fun hmsSeconds(match: MatchResult): BigDecimal {
        val (h, m, s) = match.destructured
        return listOf(h to SECONDS_PER_HOUR, m to SECONDS_PER_MINUTE, s to BigDecimal.ONE)
            .filter { it.first.isNotEmpty() }
            .fold(BigDecimal.ZERO) { sum, (value, scale) -> sum + BigDecimal(value) * scale }
    }

    private fun primeSeconds(match: MatchResult): BigDecimal {
        val (m, s) = match.destructured
        return (m.toBigDecimalOrNull() ?: BigDecimal.ZERO) * SECONDS_PER_MINUTE +
            (s.toBigDecimalOrNull() ?: BigDecimal.ZERO)
    }

    private fun time(seconds: BigDecimal, original: String): StepEnd {
        if (seconds.signum() <= 0) syntaxError("Duration must be positive: '$original'")
        if (seconds > MAX_SECONDS) syntaxError("Duration must be at most 24h: '$original'")
        if (seconds.stripTrailingZeros().scale() > 0) {
            syntaxError("Duration must be whole seconds: '$original'")
        }
        return StepEnd.Time(seconds.toInt())
    }

    private fun distance(match: MatchResult, original: String): StepEnd {
        val (value, unit) = match.destructured
        val meters = BigDecimal(value) * when (unit) {
            "km" -> METERS_PER_KM
            "mi" -> METERS_PER_MILE
            else -> BigDecimal.ONE
        }
        if (meters.signum() <= 0) syntaxError("Distance must be positive: '$original'")
        if (meters > MAX_METERS) syntaxError("Distance must be at most 1000km: '$original'")
        return StepEnd.Distance(meters.toDouble())
    }
}

/** Targets and cadence of a step. Tokens are lowercase; `original` is quoted in error messages. */
internal object TargetTokens {
    private val ZONES = Regex("""^z(\d{1,9})(?:-z(\d{1,9}))?$""")
    private val PERCENTS = Regex("""^($NUMBER)(?:-($NUMBER))?%$""")
    private val PACES = Regex("""^(\d{1,4}:\d{2})(/km|/mi)?(?:-(\d{1,4}:\d{2})(/km|/mi)?)?$""")
    private val BPM = Regex("""^([<>])?(\d{1,9})(?:-(\d{1,9}))?bpm$""")
    private val CADENCE = Regex("""^(\d{1,9})(?:-(\d{1,9}))?(?:spm|rpm)$""")
    private val WATTS = Regex("""^\d+(?:-\d+)?w$""")
    private const val SECONDS_PER_MINUTE = 60
    private const val KM_PER_MILE = 1.609344
    private const val MIN_PERCENT = 1.0
    private const val MAX_PERCENT = 200.0
    private const val MIN_PACE_SEC_PER_KM = 60.0
    private const val MAX_PACE_SEC_PER_KM = 1800.0
    private const val MIN_BPM = 30
    private const val MIN_SPM = 30
    private const val MAX_SPM = 300
    private const val ZONE_COUNT = 5

    /** Target written as `<value> HR|LTHR|Pace` ([kind] is `hr`, `lthr` or `pace`). */
    fun target(value: String, kind: String, original: String): StepTarget = when (kind) {
        "hr" -> zones(value, original, StepTarget::HeartRateZone)
            ?: percents(value, original, StepTarget::HeartRatePercentMax)
            ?: syntaxError("Invalid HR target '$original'")

        "lthr" -> percents(value, original, StepTarget::HeartRatePercentLthr)
            ?: syntaxError("Invalid LTHR target '$original'")

        else -> zones(value, original, StepTarget::PaceZone)
            ?: percents(value, original, StepTarget::PacePercentThreshold)
            ?: paces(value, original)
            ?: syntaxError("Invalid pace target '$original'")
    }

    /** Bare zone or percentage without `HR`/`Pace`: an intervals.icu power target. */
    fun isBarePower(token: String): Boolean = ZONES.matches(token) || PERCENTS.matches(token)

    fun isWatts(token: String): Boolean = WATTS.matches(token)

    /** [token] has the bpm form, whatever its values (syntax highlighting). */
    fun isBpm(token: String): Boolean = BPM.matches(token)

    /** [token] has the cadence form, whatever its values (syntax highlighting). */
    fun isCadence(token: String): Boolean = CADENCE.matches(token)

    /** `150-160bpm`, `155bpm`, `<150bpm`, `>170bpm`; null when [token] is not a bpm target. */
    fun bpm(token: String, original: String): StepTarget? {
        val match = BPM.matchEntire(token) ?: return null
        val (comparison, first, second) = match.destructured
        val a = first.toInt()
        val b = second.toIntOrNull() ?: a
        if (comparison.isNotEmpty() && second.isNotEmpty()) {
            syntaxError("Invalid heart rate '$original'")
        }
        if (minOf(a, b) < MIN_BPM || maxOf(a, b) > UserProfile.MAX_HR) {
            syntaxError("Heart rate must be in $MIN_BPM..${UserProfile.MAX_HR} bpm: '$original'")
        }
        return when (comparison) {
            "<" -> StepTarget.HeartRateBpm(max = a)
            ">" -> StepTarget.HeartRateBpm(min = a)
            else -> StepTarget.HeartRateBpm(min = minOf(a, b), max = maxOf(a, b))
        }
    }

    /** `175-185spm`, `180spm` (`rpm` is a synonym); null when [token] is not a cadence. */
    fun cadence(token: String, original: String): CadenceTarget? {
        val match = CADENCE.matchEntire(token) ?: return null
        val a = match.groupValues[1].toInt()
        val b = match.groupValues[2].toIntOrNull() ?: a
        if (minOf(a, b) < MIN_SPM || maxOf(a, b) > MAX_SPM) {
            syntaxError("Cadence must be in $MIN_SPM..$MAX_SPM spm: '$original'")
        }
        return CadenceTarget(minOf(a, b), maxOf(a, b))
    }

    private fun zones(
        value: String,
        original: String,
        build: (Int, Int) -> StepTarget
    ): StepTarget? {
        val match = ZONES.matchEntire(value) ?: return null
        val first = match.groupValues[1].toInt()
        val second = match.groupValues[2].toIntOrNull() ?: first
        if (minOf(first, second) < 1 || maxOf(first, second) > ZONE_COUNT) {
            syntaxError("Zones are Z1 to Z5: '$original'")
        }
        return build(minOf(first, second), maxOf(first, second))
    }

    private fun percents(
        value: String,
        original: String,
        build: (Double, Double) -> StepTarget
    ): StepTarget? {
        val match = PERCENTS.matchEntire(value) ?: return null
        val first = match.groupValues[1].toDouble()
        val second = match.groupValues[2].toDoubleOrNull() ?: first
        if (minOf(first, second) < MIN_PERCENT || maxOf(first, second) > MAX_PERCENT) {
            syntaxError("Percentages must be in 1..200: '$original'")
        }
        return build(minOf(first, second), maxOf(first, second))
    }

    private fun paces(value: String, original: String): StepTarget? {
        val groups = PACES.matchEntire(value)?.groupValues ?: return null
        val first = groups[1]
        val second = groups[3]
        // `4:05-4:15/km`: the unit of the second pace applies to the first; default is per km.
        val lastUnit = groups[4].ifEmpty { groups[2] }
        val a = secondsPerKm(first, groups[2].ifEmpty { lastUnit }, original)
        val b = if (second.isEmpty()) a else secondsPerKm(second, lastUnit, original)
        return StepTarget.PaceAbsolute(minOf(a, b), maxOf(a, b))
    }

    private fun secondsPerKm(value: String, unit: String, original: String): Double {
        val (minutes, seconds) = value.split(':').map(String::toInt)
        if (seconds >= SECONDS_PER_MINUTE) syntaxError("Invalid pace '$original'")
        val perUnit = (minutes * SECONDS_PER_MINUTE + seconds).toDouble()
        val perKm = if (unit == "/mi") perUnit / KM_PER_MILE else perUnit
        if (perKm < MIN_PACE_SEC_PER_KM || perKm > MAX_PACE_SEC_PER_KM) {
            syntaxError("Pace must be between 1:00 and 30:00 per km: '$original'")
        }
        return perKm
    }
}
