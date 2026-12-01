package com.runpro.core.model.workout

import com.runpro.core.model.HeartRateZones
import com.runpro.core.model.HrZoneMethod
import com.runpro.core.model.PaceZones
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Step target as written by the author. Zones and percentages stay symbolic in the model and are
 * resolved at run start against the run's profile snapshot (ADR 0025, zones of ADR 0020).
 * Ranges are inclusive and normalised (`low <= high`, fastest pace first).
 */
@Serializable
sealed interface StepTarget {
    /** Concrete bounds for [profile], or [ResolvedTarget.Unresolved] without the reference. */
    fun resolve(
        profile: UserProfile,
        hrZoneMethod: HrZoneMethod = HrZoneMethod.MAX_HR
    ): ResolvedTarget

    fun resolve(settings: RunSettings): ResolvedTarget =
        resolve(settings.profile, settings.hrZoneMethod)

    /** HR zones [low]..[high] (1..5) of the run's active zone method. */
    @Serializable
    @SerialName("hr_zone")
    data class HeartRateZone(val low: Int, val high: Int = low) : StepTarget {
        init {
            requireZones(low, high)
        }

        override fun resolve(profile: UserProfile, hrZoneMethod: HrZoneMethod): ResolvedTarget {
            val zones = when (hrZoneMethod) {
                HrZoneMethod.MAX_HR -> profile.maxHeartRate?.let(HeartRateZones::fromMaxHeartRate)

                HrZoneMethod.LTHR -> profile.lactateThresholdHeartRate?.let(
                    HeartRateZones::fromLactateThreshold
                )
            } ?: return ResolvedTarget.Unresolved(missing(hrZoneMethod))
            val max = if (high == HeartRateZones.ZONE_COUNT) null else zones.rangeFor(high).last
            return ResolvedTarget.HeartRateBounds(zones.rangeFor(low).first, max)
        }
    }

    /** [low]..[high] percent of maximum heart rate. */
    @Serializable
    @SerialName("hr_percent_max")
    data class HeartRatePercentMax(val low: Double, val high: Double = low) : StepTarget {
        init {
            requirePercents(low, high)
        }

        override fun resolve(profile: UserProfile, hrZoneMethod: HrZoneMethod): ResolvedTarget =
            percentOfHeartRate(profile.maxHeartRate, low, high, MISSING_MAX_HR)
    }

    /** [low]..[high] percent of lactate threshold heart rate. */
    @Serializable
    @SerialName("hr_percent_lthr")
    data class HeartRatePercentLthr(val low: Double, val high: Double = low) : StepTarget {
        init {
            requirePercents(low, high)
        }

        override fun resolve(profile: UserProfile, hrZoneMethod: HrZoneMethod): ResolvedTarget =
            percentOfHeartRate(profile.lactateThresholdHeartRate, low, high, MISSING_LTHR)
    }

    /** Absolute bpm bounds; a null bound is open (`<150bpm`, `>170bpm`). */
    @Serializable
    @SerialName("hr_bpm")
    data class HeartRateBpm(val min: Int? = null, val max: Int? = null) : StepTarget {
        init {
            require(min != null || max != null) { "Heart rate target needs a bound" }
            require(min == null || max == null || min <= max) {
                "Invalid heart rate range $min..$max"
            }
        }

        override fun resolve(profile: UserProfile, hrZoneMethod: HrZoneMethod): ResolvedTarget =
            ResolvedTarget.HeartRateBounds(min, max)
    }

    /** Pace zones [low]..[high] (1 slowest, 5 fastest) from the threshold pace. */
    @Serializable
    @SerialName("pace_zone")
    data class PaceZone(val low: Int, val high: Int = low) : StepTarget {
        init {
            requireZones(low, high)
        }

        override fun resolve(profile: UserProfile, hrZoneMethod: HrZoneMethod): ResolvedTarget {
            val zones = profile.thresholdPace?.let(PaceZones::fromThreshold)
                ?: return ResolvedTarget.Unresolved(MISSING_THRESHOLD_PACE)
            return ResolvedTarget.PaceBounds(
                fastestSecondsPerKm = zones.rangeFor(high).fastest?.secondsPerKilometer,
                slowestSecondsPerKm = zones.rangeFor(low).slowest?.secondsPerKilometer
            )
        }
    }

    /**
     * [low]..[high] percent of threshold pace, as a percentage of threshold *speed* like
     * intervals.icu: 100% is threshold pace, 95% is slower, 105% is faster.
     */
    @Serializable
    @SerialName("pace_percent_threshold")
    data class PacePercentThreshold(val low: Double, val high: Double = low) : StepTarget {
        init {
            requirePercents(low, high)
        }

        override fun resolve(profile: UserProfile, hrZoneMethod: HrZoneMethod): ResolvedTarget {
            val threshold = profile.thresholdPace?.secondsPerKilometer
                ?: return ResolvedTarget.Unresolved(MISSING_THRESHOLD_PACE)
            return ResolvedTarget.PaceBounds(
                fastestSecondsPerKm = threshold * PERCENT / high,
                slowestSecondsPerKm = threshold * PERCENT / low
            )
        }
    }

    /** Absolute pace range in seconds per kilometre; a single pace has equal bounds. */
    @Serializable
    @SerialName("pace")
    data class PaceAbsolute(val fastestSecondsPerKm: Double, val slowestSecondsPerKm: Double) :
        StepTarget {
        init {
            require(fastestSecondsPerKm.isFinite() && fastestSecondsPerKm > 0.0) { "Invalid pace" }
            require(slowestSecondsPerKm.isFinite() && slowestSecondsPerKm >= fastestSecondsPerKm) {
                "Invalid pace range"
            }
        }

        override fun resolve(profile: UserProfile, hrZoneMethod: HrZoneMethod): ResolvedTarget =
            ResolvedTarget.PaceBounds(fastestSecondsPerKm, slowestSecondsPerKm)
    }

    companion object {
        const val MISSING_MAX_HR = "Max HR is not set"
        const val MISSING_LTHR = "LTHR is not set"
        const val MISSING_THRESHOLD_PACE = "Threshold pace is not set"
        private const val PERCENT = 100.0

        private fun missing(method: HrZoneMethod): String = when (method) {
            HrZoneMethod.MAX_HR -> MISSING_MAX_HR
            HrZoneMethod.LTHR -> MISSING_LTHR
        }

        private fun requireZones(low: Int, high: Int) {
            require(low in 1..high && high <= HeartRateZones.ZONE_COUNT) {
                "Invalid zone range $low..$high"
            }
        }

        private fun requirePercents(low: Double, high: Double) {
            require(low.isFinite() && high.isFinite() && low > 0.0 && low <= high) {
                "Invalid percentage range $low..$high"
            }
        }

        private fun percentOfHeartRate(
            reference: Int?,
            low: Double,
            high: Double,
            missing: String
        ): ResolvedTarget {
            if (reference == null) return ResolvedTarget.Unresolved(missing)
            return ResolvedTarget.HeartRateBounds(
                (reference * low / PERCENT).roundToInt(),
                (reference * high / PERCENT).roundToInt()
            )
        }
    }
}

/** A target made concrete for one run. Null bounds are open. */
sealed interface ResolvedTarget {
    data class HeartRateBounds(val minBpm: Int?, val maxBpm: Int?) : ResolvedTarget

    /** Fastest bound has fewer seconds per kilometre. */
    data class PaceBounds(val fastestSecondsPerKm: Double?, val slowestSecondsPerKm: Double?) :
        ResolvedTarget

    /** The profile lacks the reference value: the step runs with no target, the preview warns. */
    data class Unresolved(val reason: String) : ResolvedTarget
}
