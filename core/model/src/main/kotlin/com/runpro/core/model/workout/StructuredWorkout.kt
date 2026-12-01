package com.runpro.core.model.workout

import com.runpro.core.model.IntervalTarget
import com.runpro.core.model.IntervalWorkout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A structured running workout (ADR 0025): an ordered list of steps and one-level repeats.
 * Journals keep an immutable JSON snapshot of it (R2): new properties must be additive, with
 * defaults.
 */
@Serializable
data class StructuredWorkout(val id: String, val name: String, val items: List<WorkoutItem>) {
    init {
        require(id.isNotBlank()) { "Workout id must not be blank" }
        require(name.isNotBlank()) { "Workout name must not be blank" }
        require(items.isNotEmpty()) { "Workout must have at least one step" }
    }

    companion object {
        const val LEGACY_INTERVALS_ID = "legacy-intervals"
    }
}

/** A top-level element of a workout: a [WorkoutStep] or a [WorkoutRepeat] of steps. */
@Serializable
sealed interface WorkoutItem

/** FIT `Intensity` of a step (maps 1:1 to the FIT enum values of the same name). */
@Serializable
enum class StepIntensity {
    @SerialName("warmup")
    WARMUP,

    @SerialName("active")
    ACTIVE,

    @SerialName("recovery")
    RECOVERY,

    @SerialName("rest")
    REST,

    @SerialName("cooldown")
    COOLDOWN
}

/** One step. [name] is the optional cue text shown and announced at the start of the step. */
@Serializable
@SerialName("step")
data class WorkoutStep(
    val name: String? = null,
    val intensity: StepIntensity = StepIntensity.ACTIVE,
    val end: StepEnd,
    val target: StepTarget? = null,
    val cadence: CadenceTarget? = null
) : WorkoutItem

/** [steps] run [count] times in order. Repeats are one level deep (owner decision, ADR 0025). */
@Serializable
@SerialName("repeat")
data class WorkoutRepeat(val count: Int, val steps: List<WorkoutStep>) : WorkoutItem {
    init {
        require(count in 1..MAX_COUNT) { "Repeat count must be in 1..$MAX_COUNT" }
        require(steps.isNotEmpty()) { "Repeat must have at least one step" }
    }

    companion object {
        const val MAX_COUNT = 100
    }
}

/** How a step ends: after active time, after distance, or when the runner presses lap. */
@Serializable
sealed interface StepEnd {
    @Serializable
    @SerialName("time")
    data class Time(val seconds: Int) : StepEnd {
        init {
            require(seconds in 1..MAX_SECONDS) { "Step time must be in 1..$MAX_SECONDS s" }
        }
    }

    @Serializable
    @SerialName("distance")
    data class Distance(val meters: Double) : StepEnd {
        init {
            require(meters.isFinite() && meters > 0.0 && meters <= MAX_METERS) {
                "Step distance must be in (0, $MAX_METERS] m"
            }
        }
    }

    /** Open step: ended by the lap button. */
    @Serializable
    @SerialName("lap")
    data object Lap : StepEnd

    companion object {
        const val MAX_SECONDS = 24 * 60 * 60
        const val MAX_METERS = 1_000_000.0
    }
}

/** Optional cadence range in steps per minute (inclusive). */
@Serializable
data class CadenceTarget(val minSpm: Int, val maxSpm: Int) {
    init {
        require(minSpm in 1..maxSpm) { "Invalid cadence range $minSpm..$maxSpm" }
    }
}

/** Position of an expanded step inside its repeat: [iteration] of [count], both 1-based. */
data class RepeatPosition(val iteration: Int, val count: Int) {
    val label: String get() = "$iteration/$count"
}

/**
 * One step of the flat run order. [index] is the 0-based position in the expanded list,
 * [itemIndex] the index of the originating [WorkoutItem], [repeat] null outside repeats.
 */
data class ExpandedStep(
    val index: Int,
    val step: WorkoutStep,
    val itemIndex: Int,
    val repeat: RepeatPosition? = null
)

/** Flat list of steps in run order, repeats unrolled. */
fun StructuredWorkout.expand(): List<ExpandedStep> {
    val result = mutableListOf<ExpandedStep>()
    items.forEachIndexed { itemIndex, item ->
        when (item) {
            is WorkoutStep -> result += ExpandedStep(result.size, item, itemIndex)

            is WorkoutRepeat -> for (iteration in 1..item.count) {
                item.steps.forEach { step ->
                    result +=
                        ExpandedStep(
                            result.size,
                            step,
                            itemIndex,
                            RepeatPosition(iteration, item.count)
                        )
                }
            }
        }
    }
    return result
}

/**
 * The legacy template of #24 as a structured workout: optional warm-up, one repeat of work and
 * recovery, optional cool-down.
 */
fun IntervalWorkout.toStructuredWorkout(
    id: String = StructuredWorkout.LEGACY_INTERVALS_ID,
    name: String = "Intervals ${repetitions}x"
): StructuredWorkout = StructuredWorkout(
    id = id,
    name = name,
    items = listOfNotNull(
        warmUp?.let { WorkoutStep(intensity = StepIntensity.WARMUP, end = it.toStepEnd()) },
        WorkoutRepeat(
            count = repetitions,
            steps = listOf(
                WorkoutStep(end = work.toStepEnd()),
                WorkoutStep(intensity = StepIntensity.RECOVERY, end = recovery.toStepEnd())
            )
        ),
        coolDown?.let { WorkoutStep(intensity = StepIntensity.COOLDOWN, end = it.toStepEnd()) }
    )
)

private fun IntervalTarget.toStepEnd(): StepEnd =
    seconds?.let { StepEnd.Time(it) } ?: StepEnd.Distance(checkNotNull(meters))

/**
 * Planned size of a workout, over the expanded steps: [seconds] of time steps, [meters] of distance steps,
 * [lapSteps] that end with the lap button (their length is up to the runner).
 */
data class WorkoutTotals(val steps: Int, val seconds: Int, val meters: Double, val lapSteps: Int)

fun StructuredWorkout.totals(): WorkoutTotals {
    val ends = expand().map { it.step.end }
    return WorkoutTotals(
        steps = ends.size,
        seconds = ends.filterIsInstance<StepEnd.Time>().sumOf { it.seconds },
        meters = ends.filterIsInstance<StepEnd.Distance>().sumOf { it.meters },
        lapSteps = ends.count { it == StepEnd.Lap }
    )
}
