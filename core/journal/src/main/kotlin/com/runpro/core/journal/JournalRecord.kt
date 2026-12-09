package com.runpro.core.journal

import com.runpro.core.model.ImuBatch
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings

/**
 * One entry of a run journal. A journal starts with [RunStarted]; a run whose journal has no
 * [RunEvent.Stopped] event was interrupted and is recovered from it (#9).
 *
 * [JournalWriter] syncs run starts and run events to storage before `append` returns; samples and sensor
 * events follow the timed flush and sync policy ([JournalPolicy]).
 */
sealed interface JournalRecord {
    /** The start tap: the first record of every journal (R1). */
    data class RunStarted(
        val runId: RunId,
        val time: Timestamp,
        val workout: WorkoutSettings? = null
    ) : JournalRecord {
        val event: RunEvent.Started get() = RunEvent.Started(time)
    }

    /** A batch of samples in the order the engine received them. */
    data class Samples(val samples: List<Sample>) : JournalRecord {
        init {
            require(samples.isNotEmpty()) { "A sample batch cannot be empty" }
        }
    }

    /** A run event other than the start: pause, resume, lap, source switch, sensor status, stop. */
    data class Event(val event: RunEvent) : JournalRecord {
        init {
            require(event !is RunEvent.Started) { "The run start is a RunStarted record" }
        }
    }

    /** A sensor state change reported by an adapter (e.g. a disconnect with its GATT status). */
    data class Sensor(val event: SensorEvent) : JournalRecord

    /** Latest recording clock during sensor silence. Buffered with the sample durability policy. */
    data class Checkpoint(val time: Timestamp) : JournalRecord

    /**
     * IMU readings, compactly encoded (offsets to 1 µs, values to the resolution in ADR 0012). Written to
     * the run's IMU stream ([ImuStream]), not to its journal; buffered with the sample policy.
     */
    data class Imu(val batch: ImuBatch) : JournalRecord

    /**
     * The runner's post-run correction of a stopped run's distance (#219, ADR 0039): the run measured [targetMeters]
     * (e.g. the treadmill's display), so every distance and speed of the run is multiplied by [factor] (the target
     * over the distance the run recorded). Only after [RunEvent.Stopped], at most once, appended and synced by
     * [JournalWriter.appendAfterStop]; the samples stay as recorded and the export applies it.
     */
    data class DistanceCalibrated(val targetMeters: Double, val factor: Double) : JournalRecord {
        init {
            require(targetMeters.isFinite() && targetMeters > 0.0) {
                "Invalid target: $targetMeters m"
            }
            require(factor.isFinite() && factor > 0.0) { "Invalid calibration factor: $factor" }
        }
    }
}
