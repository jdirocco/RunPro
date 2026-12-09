package com.runpro.core.recording

import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.CalibrationSuggestion
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.RunMode
import com.runpro.core.model.SourceId
import com.runpro.core.model.StrideReference
import java.nio.file.Path
import kotlin.math.abs

/**
 * Turns a run's [CalibrationAnalysis] into the runner's pending suggestions (#220). A suggestion is only made
 * when the measured factor is plausible ([DistanceCalibration.MIN_FACTOR]..[DistanceCalibration.MAX_FACTOR]) and
 * differs from the saved one by at least [MIN_CHANGE]; a run that confirms the saved factor withdraws an older
 * suggestion for that source. Nothing here changes the saved calibration.
 */
object CalibrationAdvisor {
    /** Smaller differences are within what GPS itself can tell (about 1 %). */
    const val MIN_CHANGE = 0.01

    /**
     * An indoor stride is compared with the outdoor one only at a similar cadence: the stride changes with the
     * effort, and cadence is the measure the two runs share.
     */
    const val MAX_CADENCE_DIFFERENCE = 8.0

    /** Analyses the stopped run in [journal] and returns [advice] updated with it. Read-only on the journal. */
    fun review(
        journal: Path,
        saved: DistanceCalibration,
        advice: CalibrationAdvice,
        config: CalibrationAnalysisConfig = CalibrationAnalysisConfig()
    ): CalibrationAdvice = GpsCalibration.analyze(journal, config)
        ?.let { advise(it, saved, advice) }
        ?: advice

    fun advise(
        analysis: CalibrationAnalysis,
        saved: DistanceCalibration,
        advice: CalibrationAdvice
    ): CalibrationAdvice {
        var next = advice
        val runId = analysis.runId.value
        if (analysis.mode == RunMode.OUTDOOR) {
            for (comparison in analysis.sensors) {
                next = next.suggest(
                    comparison.source,
                    comparison.factor,
                    saved,
                    runId,
                    comparison.reference.meters,
                    comparison.measured.meters
                )
            }
            analysis.stride?.let {
                next = next.copy(
                    stride = StrideReference(it.metersPerStep, it.stepsPerMinute, runId)
                )
            }
        } else {
            val indoor = analysis.stride
            val outdoor = advice.stride
            val comparable = indoor != null && outdoor != null && !analysis.calibratedOnTreadmill &&
                abs(indoor.stepsPerMinute - outdoor.stepsPerMinute) <= MAX_CADENCE_DIFFERENCE
            if (comparable) {
                // The steps the watch counted, at the runner's outdoor stride, against its own distance.
                val reference = indoor.steps * outdoor.metersPerStep
                next = next.suggest(
                    SourceId.HEALTH_SERVICES,
                    reference / indoor.distance.meters,
                    saved,
                    runId,
                    reference,
                    indoor.distance.meters
                )
            }
        }
        return next.pending(saved)
    }

    @Suppress("LongParameterList")
    private fun CalibrationAdvice.suggest(
        source: SourceId,
        factor: Double,
        saved: DistanceCalibration,
        runId: String,
        reference: Double,
        measured: Double
    ): CalibrationAdvice {
        val plausible = factor.isFinite() &&
            factor in DistanceCalibration.MIN_FACTOR..DistanceCalibration.MAX_FACTOR
        val normalized = if (plausible) DistanceCalibration.normalize(factor) else factor
        return when {
            // Implausible: a wrong pairing or a broken sensor, not a calibration. Keep what was pending.
            !plausible -> this

            abs(normalized - saved.factorOf(source)) < MIN_CHANGE - EPSILON -> dismiss(source)

            else -> with(
                CalibrationSuggestion(source.value, normalized, runId, reference, measured)
            )
        }
    }

    private const val EPSILON = 1e-9
}
