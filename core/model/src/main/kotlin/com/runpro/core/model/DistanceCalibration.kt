package com.runpro.core.model

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

/**
 * Software calibration of distance and speed, one multiplicative factor per source (#219, ADR 0039): a footpod or
 * Stryd by its `ble:<address>` id, the watch's own step-based estimate by `watch:health-services`. Saved in the
 * watch preferences with the other [RunSettings] and snapshotted into the journal at the start, so a run (and its
 * recovery, R2) always uses the factors it started with. The raw samples in the journal are never changed.
 *
 * @property factors the factors different from [DEFAULT_FACTOR], keyed by source id, each in
 *   [MIN_FACTOR]..[MAX_FACTOR] with three decimals.
 */
@Serializable
data class DistanceCalibration(val factors: Map<String, Double> = emptyMap()) {
    init {
        factors.forEach { (source, factor) ->
            require(isCalibratable(SourceId(source))) { "Source $source cannot be calibrated" }
            require(factor.isFinite() && factor in MIN_FACTOR..MAX_FACTOR) {
                "Calibration factor out of range for $source: $factor"
            }
        }
    }

    /** The saved factor of [source], [DEFAULT_FACTOR] when it has none. */
    fun factorOf(source: SourceId): Double = factors[source.value] ?: DEFAULT_FACTOR

    /**
     * The factor a run of [mode] applies to [source]. The watch's distance is a step-based estimate only indoors;
     * outdoors it comes from GPS, so its factor applies only to an indoor run. A footpod's applies to every run.
     */
    fun activeFactor(source: SourceId, mode: RunMode): Double =
        if (source == SourceId.HEALTH_SERVICES && mode != RunMode.INDOOR) {
            DEFAULT_FACTOR
        } else {
            factorOf(source)
        }

    /** [factor] for [source], rounded to three decimals and kept in range; a factor of 1 removes the entry. */
    fun with(source: SourceId, factor: Double): DistanceCalibration {
        val normalized = normalize(factor)
        return copy(
            factors = if (normalized == DEFAULT_FACTOR) {
                factors - source.value
            } else {
                factors + (source.value to normalized)
            }
        )
    }

    /** Back to [DEFAULT_FACTOR] for [source]. */
    fun reset(source: SourceId): DistanceCalibration = copy(factors = factors - source.value)

    /**
     * The factor of [source] after a run that applied [usedFactor] to it measured [runFactor] times too little
     * (the target distance over the recorded one): the next run applies their product.
     */
    fun corrected(source: SourceId, usedFactor: Double, runFactor: Double): DistanceCalibration =
        with(source, usedFactor * runFactor)

    companion object {
        const val DEFAULT_FACTOR = 1.0
        const val MIN_FACTOR = 0.70
        const val MAX_FACTOR = 1.30

        /** A post-run correction may scale one run's distance within these bounds. */
        const val MIN_RUN_FACTOR = 0.5
        const val MAX_RUN_FACTOR = 1.5

        /** A post-run correction larger than this (±20 %) is probably a typo: the watch warns before saving it. */
        const val WARNING_CHANGE = 0.20

        private const val DECIMALS = 1000.0

        /** BLE sensors (footpod, Stryd) and the watch's own distance; GPS distances are not calibrated. */
        fun isCalibratable(source: SourceId): Boolean =
            source.isBle || source == SourceId.HEALTH_SERVICES

        /** Rounded to three decimals and kept within [MIN_FACTOR]..[MAX_FACTOR]. */
        fun normalize(factor: Double): Double {
            require(factor.isFinite()) { "Invalid calibration factor: $factor" }
            return ((factor * DECIMALS).roundToLong() / DECIMALS).coerceIn(MIN_FACTOR, MAX_FACTOR)
        }

        /** The scale that makes a run of [recorded] distance measure [target]. */
        fun runFactor(recorded: Distance, target: Distance): Double {
            require(recorded.meters > 0.0) { "Nothing recorded to calibrate" }
            return target.meters / recorded.meters
        }

        fun isValidRunFactor(factor: Double): Boolean =
            factor.isFinite() && factor in MIN_RUN_FACTOR..MAX_RUN_FACTOR

        /** True when [runFactor] changes the distance by more than [WARNING_CHANGE]. */
        fun needsWarning(runFactor: Double): Boolean =
            abs(runFactor - 1.0) > WARNING_CHANGE + EPSILON

        private const val EPSILON = 1e-9
    }
}
