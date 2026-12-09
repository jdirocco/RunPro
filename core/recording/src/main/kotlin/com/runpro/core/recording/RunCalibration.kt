package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.RunMode
import com.runpro.core.model.SourceId
import java.nio.file.Path

/**
 * What a post-run calibration did (#219).
 *
 * @property record the calibration appended to the journal.
 * @property source the source that measured most of the run's distance, null when it cannot be calibrated.
 * @property calibration the saved factors with [source]'s corrected one, to save for the next runs.
 */
data class CalibrationResult(
    val record: JournalRecord.DistanceCalibrated,
    val source: SourceId?,
    val calibration: DistanceCalibration
)

/**
 * The treadmill's "Calibrate and save" (#219, ADR 0039): the runner enters the distance the treadmill showed, the
 * stopped run is corrected to it and the source that measured it learns the correction for the next runs.
 */
object RunCalibration {
    /** Shorter runs are too noisy to calibrate a source with. */
    val MIN_DISTANCE: Distance = Distance(500.0)

    /** The runner may calibrate [state]: a stopped indoor run of at least [MIN_DISTANCE] whose journal is saved. */
    fun canCalibrate(state: RunState): Boolean = state.phase == RunPhase.STOPPED &&
        state.journalSaved &&
        state.workoutSettings.runSettings.runMode == RunMode.INDOOR &&
        state.totals.distance >= MIN_DISTANCE

    /**
     * Corrects the stopped run in [journal] to [target]: appends a synced [JournalRecord.DistanceCalibrated] after
     * the stop (the recorded prefix is never rewritten, R3) and returns [saved] with the dominant source's factor
     * multiplied by the run's correction. Disk work: call it on a worker thread, holding the lock that serialises
     * the journal's export and deletion, before the run is sent to the phone.
     *
     * @throws IllegalArgumentException, leaving the journal unchanged, when the run is not a complete stopped run,
     *   is already calibrated, or [target] is outside half to one and a half times the recorded distance.
     * @throws java.io.IOException on storage errors.
     */
    fun calibrate(
        journal: Path,
        target: Distance,
        saved: DistanceCalibration,
        config: EngineConfig = EngineConfig()
    ): CalibrationResult {
        val contents = JournalReader.read(journal)
        require(contents.distanceCalibration == null) { "The run is already calibrated" }
        val run = RecordedRun.from(contents, config)
        val recorded = run.state.totals.distance
        require(recorded.meters > 0.0) { "The run has no distance" }
        val factor = DistanceCalibration.runFactor(recorded, target)
        require(DistanceCalibration.isValidRunFactor(factor)) {
            "A target of $target is too far from the recorded $recorded"
        }
        val record = JournalRecord.DistanceCalibrated(target.meters, factor)
        JournalWriter.appendAfterStop(journal, record)
        val source = run.distanceBySource.maxByOrNull { it.value.meters }?.key
            ?.takeIf(DistanceCalibration::isCalibratable)
        val settings = run.state.workoutSettings.runSettings
        val calibration = source?.let {
            saved.corrected(it, settings.calibration.activeFactor(it, settings.runMode), factor)
        } ?: saved
        return CalibrationResult(record, source, calibration)
    }
}
