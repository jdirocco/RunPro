package com.runpro.core.recording.exercise

import com.runpro.core.model.RunMode
import com.runpro.core.recording.service.RunPermission

/**
 * The Health Services data types RunPro records during a run, independent of the platform API. The adapter
 * in `:wear` maps each one to its `DataType` ([permission] is the runtime permission Health Services needs
 * before the type can be requested; requesting it without throws a `SecurityException`).
 */
enum class ExerciseData(val permission: RunPermission) {
    /** `HEART_RATE_BPM`: wrist heart rate. */
    HEART_RATE(RunPermission.HEART_RATE),

    /** `LOCATION`: GPS fixes; also turns GPS on for the exercise. */
    LOCATION(RunPermission.LOCATION),

    /** `DISTANCE`: distance deltas (GPS, or steps without a fix). */
    DISTANCE(RunPermission.ACTIVITY_RECOGNITION),

    /** `SPEED`: instantaneous speed. */
    SPEED(RunPermission.ACTIVITY_RECOGNITION),

    /** `STEPS_PER_MINUTE`: running cadence. */
    STEPS_PER_MINUTE(RunPermission.ACTIVITY_RECOGNITION),

    /** `ABSOLUTE_ELEVATION`: altitude, derived from the location. */
    ELEVATION(RunPermission.LOCATION)
}

/** The Health Services `ExerciseType` of a run. */
enum class ExerciseKind {
    /** `RUNNING`: outdoor runs, and indoor runs (without GPS) when the treadmill type is missing. */
    RUNNING,

    /** `RUNNING_TREADMILL`: indoor runs (ADR 0037). */
    RUNNING_TREADMILL
}

/**
 * What Health Services on this watch supports for `ExerciseType.RUNNING` ([supported]) and
 * `ExerciseType.RUNNING_TREADMILL` ([treadmillData]).
 */
data class ExerciseCapabilities(
    val runningSupported: Boolean,
    val supported: Set<ExerciseData>,
    val treadmillSupported: Boolean = false,
    val treadmillData: Set<ExerciseData> = emptySet()
)

/** Who owns the Health Services exercise right now (`ExerciseInfo.exerciseTrackedStatus`). */
enum class ExerciseOwnership {
    /** No exercise is in progress (or the status is unknown). */
    NONE,

    /** RunPro's own exercise is still running: the process was killed during a run and restarted. */
    OURS,

    /** Another app (e.g. Samsung Health) is recording an exercise; starting RunPro's ends it. */
    OTHER_APP
}

/** The result of the capabilities check and the ownership query before a run. */
data class ExerciseInspection(
    val capabilities: ExerciseCapabilities,
    val ownership: ExerciseOwnership
)

/**
 * The exercise RunPro asks Health Services for: every wanted [ExerciseData] that is both supported and
 * permitted. An outdoor run wants every data type; an indoor run (ADR 0037) never wants location or
 * elevation, so it turns no GPS on and needs no location permission.
 *
 * @property dataTypes requested data types.
 * @property missing data types RunPro wants but cannot have (unsupported or not permitted).
 * @property gpsEnabled request GPS (only with [ExerciseData.LOCATION]).
 * @property usable the exercise type is supported and at least one data type can be requested.
 * @property kind the Health Services exercise type.
 */
data class ExercisePlan(
    val dataTypes: Set<ExerciseData>,
    val missing: Set<ExerciseData>,
    val gpsEnabled: Boolean,
    val usable: Boolean,
    val kind: ExerciseKind = ExerciseKind.RUNNING
) {
    /** The sensors warmed up by `prepareExercise`: GPS and heart rate, the ones with a visible fix. */
    val warmUpTypes: Set<ExerciseData> get() = dataTypes intersect WARM_UP

    companion object {
        private val WARM_UP = setOf(ExerciseData.HEART_RATE, ExerciseData.LOCATION)
        private val INDOOR =
            ExerciseData.entries.toSet() - ExerciseData.LOCATION - ExerciseData.ELEVATION

        /**
         * An indoor run uses `RUNNING_TREADMILL` when the watch supports it, otherwise `RUNNING` without
         * GPS (ADR 0037).
         */
        fun of(
            capabilities: ExerciseCapabilities,
            granted: Set<RunPermission>,
            mode: RunMode = RunMode.OUTDOOR
        ): ExercisePlan {
            val treadmill = mode == RunMode.INDOOR && capabilities.treadmillSupported
            val wanted = if (mode == RunMode.INDOOR) INDOOR else ExerciseData.entries.toSet()
            val (supported, available) = if (treadmill) {
                true to capabilities.treadmillData
            } else {
                capabilities.runningSupported to capabilities.supported
            }
            val dataTypes = wanted.filter {
                supported && it in available && it.permission in granted
            }.toSet()
            return ExercisePlan(
                dataTypes = dataTypes,
                missing = wanted - dataTypes,
                gpsEnabled = ExerciseData.LOCATION in dataTypes,
                usable = dataTypes.isNotEmpty(),
                kind = if (treadmill) ExerciseKind.RUNNING_TREADMILL else ExerciseKind.RUNNING
            )
        }
    }
}
