package com.runpro.core.recording

import com.runpro.core.model.LapTrigger
import com.runpro.core.model.RunEvent
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.ExpandedStep
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.expand
import com.runpro.core.model.workout.toStructuredWorkout
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/** Coarse stage of a step, from its intensity (the run screen labels of #24). */
enum class WorkoutStage { WARM_UP, WORK, RECOVERY, COOL_DOWN }

/** Whether the current reading is inside the step target. For pace, BELOW is slower and ABOVE faster. */
enum class TargetStatus { BELOW, IN, ABOVE }

/** The workout step a lap belonged to: [index] in `StructuredWorkout.expand()` order. */
data class LapStep(val index: Int, val intensity: StepIntensity)

/**
 * Where the runner is in the workout. Completion leaves the run recording until the runner stops it.
 *
 * @property step the current step, or the last one once [completed].
 * @property target the step target resolved at run start; [ResolvedTarget.Unresolved] when the profile
 *   lacks its reference (the step runs with no target), null when the step has none.
 * @property remainingTime left in a time step; null for distance and lap steps.
 * @property remainingMeters left in a distance step; null for time and lap steps.
 * @property countdown 3, 2, 1 in the last seconds of a time step and the last 45 m of a distance step
 *   (one per 15 m, ADR 0025), null otherwise.
 */
data class WorkoutProgress(
    val workoutName: String,
    val step: ExpandedStep,
    val stepCount: Int,
    val target: ResolvedTarget? = null,
    val targetStatus: TargetStatus? = null,
    val cadence: CadenceTarget? = null,
    val cadenceStatus: TargetStatus? = null,
    val remainingTime: Duration? = null,
    val remainingMeters: Double? = null,
    val next: ExpandedStep? = null,
    val countdown: Int? = null,
    val completed: Boolean = false
) {
    val stepIndex: Int get() = if (completed) stepCount else step.index

    val stage: WorkoutStage
        get() = when (step.step.intensity) {
            StepIntensity.WARMUP -> WorkoutStage.WARM_UP
            StepIntensity.ACTIVE -> WorkoutStage.WORK
            StepIntensity.RECOVERY, StepIntensity.REST -> WorkoutStage.RECOVERY
            StepIntensity.COOLDOWN -> WorkoutStage.COOL_DOWN
        }

    /** 1-based iteration of the current repeat, 0 outside repeats. */
    val repetition: Int get() = step.repeat?.iteration ?: 0

    /** Iterations of the current repeat, 0 outside repeats. */
    val repetitions: Int get() = step.repeat?.count ?: 0
}

/** HR and pace bounds that replace the global alert bounds while a step with a target is active. */
internal data class AlertBounds(
    val hrLowBpm: Int? = null,
    val hrHighBpm: Int? = null,
    val fastestSecondsPerKm: Double? = null,
    val slowestSecondsPerKm: Double? = null
)

/**
 * Recording-thread workout state, also rebuilt by applying the journal's lap events (ADR 0025).
 *
 * A structured workout advances one step on every lap event while steps remain: time and distance ends
 * mark TIME and DISTANCE laps, the lap button a MANUAL lap. Legacy #24 settings ([WorkoutSettings.workout],
 * only found in journals written before #152) run the same steps but keep their old rule: manual laps split
 * without advancing, and their laps carry no step. Free runs mark auto-laps on the distance grid.
 */
internal class WorkoutController(settings: WorkoutSettings) {
    private val structured = settings.structuredWorkout
    private val workout = structured ?: settings.workout?.toStructuredWorkout()
    private val manualAdvances = structured != null
    private val steps = workout?.expand().orEmpty()
    private val targets = steps.map { it.step.target?.resolve(settings.runSettings) }
    private val autoLapMeters = settings.autoLapMeters
    private var index = 0
    private var stepTimer = Duration.ZERO
    private var stepMeters = 0.0
    private var nextAutoLap = autoLapMeters ?: Double.POSITIVE_INFINITY
    private var lastAutomaticLap: Timestamp? = null

    /** The step of every lap so far, the open one last (null after completion and without steps). */
    private val lapSteps = mutableListOf(stepOf(0))

    /** Current 0-based expanded step index (equals step count once completed; 0 in free runs). */
    val stepIndex: Int get() = index

    fun lapStep(lap: Int): LapStep? = lapSteps.getOrNull(lap)

    fun progress(totals: Totals, current: CurrentValues): WorkoutProgress? {
        val workout = workout ?: return null
        val completed = index >= steps.size
        val step = steps.getOrNull(index) ?: steps.last()
        val remainingTime = (step.step.end as? StepEnd.Time)?.let {
            if (completed) {
                Duration.ZERO
            } else {
                (it.seconds.seconds - (totals.timer - stepTimer)).coerceAtLeast(Duration.ZERO)
            }
        }
        val remainingMeters = (step.step.end as? StepEnd.Distance)?.let {
            if (completed) {
                0.0
            } else {
                (it.meters - (totals.distance.meters - stepMeters)).coerceAtLeast(
                    0.0
                )
            }
        }
        val base = WorkoutProgress(
            workout.name,
            step,
            steps.size,
            remainingTime = remainingTime,
            remainingMeters = remainingMeters,
            completed = completed
        )
        return if (completed) base else withTarget(base, current)
    }

    /** Adds what only an active step has: target, cadence, next step and countdown. */
    private fun withTarget(base: WorkoutProgress, current: CurrentValues): WorkoutProgress {
        val target = targets[index]
        val cadence = base.step.step.cadence
        return base.copy(
            target = target,
            targetStatus = target?.let { targetStatus(it, current) },
            cadence = cadence,
            cadenceStatus = cadence?.let { range ->
                current.cadence?.stepsPerMinute?.let {
                    rangeStatus(it, range.minSpm.toDouble(), range.maxSpm.toDouble())
                }
            },
            next = steps.getOrNull(index + 1),
            countdown = countdown(base.remainingTime, base.remainingMeters)
        )
    }

    /** Bounds of the active step target, or null for the global alert bounds. */
    fun alertBounds(): AlertBounds? = when (val target = targets.getOrNull(index)) {
        is ResolvedTarget.HeartRateBounds -> AlertBounds(
            hrLowBpm = target.minBpm,
            hrHighBpm = target.maxBpm
        )

        is ResolvedTarget.PaceBounds -> AlertBounds(
            fastestSecondsPerKm = target.fastestSecondsPerKm,
            slowestSecondsPerKm = target.slowestSecondsPerKm
        )

        is ResolvedTarget.Unresolved, null -> null
    }

    /**
     * True when a lap press at [time] must be ignored: in a structured workout, within [MANUAL_LAP_GRACE]
     * of an automatic step end, the runner was ending the step that has just ended. Pressing again would
     * skip the next step.
     */
    fun ignoresManualLap(time: Timestamp): Boolean = manualAdvances &&
        lastAutomaticLap?.let { time.elapsedSince(it) < MANUAL_LAP_GRACE } == true

    /** At most one distance mark per sample: do not invent empty laps across a sensor gap. */
    fun due(totals: Totals, now: Timestamp): RunEvent.LapMarked? = if (workout == null) {
        if (totals.distance.meters >=
            nextAutoLap
        ) {
            RunEvent.LapMarked(now, LapTrigger.DISTANCE)
        } else {
            null
        }
    } else {
        stepDue(totals, now)
    }

    private fun stepDue(totals: Totals, now: Timestamp): RunEvent.LapMarked? {
        val step = steps.getOrNull(index) ?: return null
        return when (val end = step.step.end) {
            is StepEnd.Time -> {
                val overshoot = totals.timer - stepTimer - end.seconds.seconds
                if (overshoot >=
                    Duration.ZERO
                ) {
                    RunEvent.LapMarked(now + -overshoot, LapTrigger.TIME)
                } else {
                    null
                }
            }

            is StepEnd.Distance ->
                if (totals.distance.meters - stepMeters >= end.meters) {
                    RunEvent.LapMarked(now, LapTrigger.DISTANCE)
                } else {
                    null
                }

            StepEnd.Lap -> null
        }
    }

    /** Applies a lap event, live or from the journal; both paths use this so replay is deterministic. */
    fun marked(event: RunEvent.LapMarked, totals: Totals) {
        val manual = event.trigger == LapTrigger.MANUAL
        if (!manual) lastAutomaticLap = event.time
        if (workout == null) {
            if (event.trigger == LapTrigger.DISTANCE) {
                autoLapMeters?.let { nextAutoLap = (floor(totals.distance.meters / it) + 1) * it }
            }
        } else if (!manual || manualAdvances) {
            if (index < steps.size) index++
            stepTimer = totals.timer
            stepMeters = totals.distance.meters
        }
        lapSteps += stepOf(index)
    }

    private fun stepOf(index: Int): LapStep? = steps.getOrNull(index)?.takeIf {
        manualAdvances
    }?.let { LapStep(it.index, it.step.intensity) }

    companion object {
        /** A lap press this soon after an automatic step end ends that step, not the next one. */
        val MANUAL_LAP_GRACE: Duration = 2.seconds
        const val COUNTDOWN_PULSES = 3
        const val COUNTDOWN_METERS_PER_PULSE = 15.0
    }
}

private fun targetStatus(target: ResolvedTarget, current: CurrentValues): TargetStatus? =
    when (target) {
        is ResolvedTarget.HeartRateBounds -> current.heartRate?.bpm?.let {
            rangeStatus(it.toDouble(), target.minBpm?.toDouble(), target.maxBpm?.toDouble())
        }

        // Pace is inverted: more seconds per kilometre is slower, i.e. below the target.
        is ResolvedTarget.PaceBounds -> current.pace?.secondsPerKilometer?.let {
            when (rangeStatus(it, target.fastestSecondsPerKm, target.slowestSecondsPerKm)) {
                TargetStatus.BELOW -> TargetStatus.ABOVE
                TargetStatus.ABOVE -> TargetStatus.BELOW
                TargetStatus.IN -> TargetStatus.IN
            }
        }

        is ResolvedTarget.Unresolved -> null
    }

private fun rangeStatus(value: Double, min: Double?, max: Double?): TargetStatus = when {
    min != null && value < min -> TargetStatus.BELOW
    max != null && value > max -> TargetStatus.ABOVE
    else -> TargetStatus.IN
}

/** 3, 2, 1 in the last seconds of a time step and the last 45 m of a distance step. */
private fun countdown(remainingTime: Duration?, remainingMeters: Double?): Int? {
    val value = when {
        remainingTime != null -> ceil(remainingTime.toDouble(DurationUnit.SECONDS)).toInt()

        remainingMeters != null -> ceil(
            remainingMeters / WorkoutController.COUNTDOWN_METERS_PER_PULSE
        ).toInt()

        else -> return null
    }
    return value.takeIf { it in 1..WorkoutController.COUNTDOWN_PULSES }
}
