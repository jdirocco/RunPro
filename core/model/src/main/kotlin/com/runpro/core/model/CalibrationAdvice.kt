package com.runpro.core.model

import kotlinx.serialization.Serializable

/**
 * A calibration factor RunPro measured for [source] on a run with healthy GPS (#220), waiting for the runner to
 * apply or dismiss it. It is never applied on its own.
 *
 * @property factor the factor to save for [source], normalised like [DistanceCalibration.normalize].
 * @property runId the run it was measured on.
 * @property referenceMeters the distance of the reference (GPS, or GPS stride for the watch) on the clean segments.
 * @property measuredMeters the raw distance [source] measured on the same segments.
 */
@Serializable
data class CalibrationSuggestion(
    val source: String,
    val factor: Double,
    val runId: String,
    val referenceMeters: Double,
    val measuredMeters: Double
) {
    init {
        require(DistanceCalibration.isCalibratable(SourceId(source))) {
            "Source $source cannot be calibrated"
        }
        require(
            factor.isFinite() &&
                factor in DistanceCalibration.MIN_FACTOR..DistanceCalibration.MAX_FACTOR
        ) {
            "Suggested factor out of range: $factor"
        }
        require(referenceMeters.isFinite() && referenceMeters > 0.0) { "Invalid reference" }
        require(measuredMeters.isFinite() && measuredMeters > 0.0) { "Invalid measurement" }
    }
}

/**
 * The runner's stride measured with GPS on the clean segments of an outdoor run (#220): the reference a later
 * treadmill run compares the watch's step-based distance with.
 */
@Serializable
data class StrideReference(
    val metersPerStep: Double,
    val stepsPerMinute: Double,
    val runId: String
) {
    init {
        require(metersPerStep.isFinite() && metersPerStep > 0.0) {
            "Invalid stride: $metersPerStep"
        }
        require(stepsPerMinute.isFinite() && stepsPerMinute > 0.0) {
            "Invalid cadence: $stepsPerMinute"
        }
    }
}

/**
 * What the watch keeps between runs for the GPS-assisted calibration (#220): at most one pending suggestion per
 * source and the latest outdoor stride. Kept apart from [RunSettings]: a suggestion is not a setting, is never
 * snapshotted into a journal and never changes a run until the runner applies it.
 */
@Serializable
data class CalibrationAdvice(
    val suggestions: List<CalibrationSuggestion> = emptyList(),
    val stride: StrideReference? = null
) {
    fun suggestionFor(source: SourceId): CalibrationSuggestion? =
        suggestions.firstOrNull { it.source == source.value }

    /** [suggestion] replaces any earlier one for its source. */
    fun with(suggestion: CalibrationSuggestion): CalibrationAdvice =
        copy(suggestions = suggestions.filterNot { it.source == suggestion.source } + suggestion)

    /** Drops the suggestion for [source], if any. */
    fun dismiss(source: SourceId): CalibrationAdvice =
        copy(suggestions = suggestions.filterNot { it.source == source.value })

    /**
     * The runner applies the suggestion for [source]: [saved] with its factor, and the advice without it. Null
     * when there is nothing to apply.
     */
    fun apply(
        source: SourceId,
        saved: DistanceCalibration
    ): Pair<DistanceCalibration, CalibrationAdvice>? {
        val suggestion = suggestionFor(source) ?: return null
        return saved.with(source, suggestion.factor) to dismiss(source)
    }

    /** Without the suggestions [saved] already matches (applied or set by hand meanwhile). */
    fun pending(saved: DistanceCalibration): CalibrationAdvice = copy(
        suggestions = suggestions.filterNot {
            saved.factorOf(SourceId(it.source)) == it.factor
        }
    )
}
