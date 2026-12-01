@file:Suppress("TooManyFunctions") // one small formatter per piece of workout wording

package com.runpro.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Distance
import com.runpro.core.model.Pace
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.model.workout.WorkoutTotals
import com.runpro.core.recording.TargetStatus
import com.runpro.wear.theme.RunProPalette
import kotlin.time.Duration.Companion.seconds

// Shared wording of structured workouts (#153): the library list, the preview and the run page.

/** The cue name of a step, or its intensity. */
@Composable
internal fun stepLabel(step: WorkoutStep): String = step.name ?: intensityLabel(step.intensity)

@Composable
internal fun intensityLabel(intensity: StepIntensity): String = stringResource(
    when (intensity) {
        StepIntensity.WARMUP -> R.string.workout_warm_up
        StepIntensity.ACTIVE -> R.string.workout_work
        StepIntensity.RECOVERY -> R.string.workout_recovery
        StepIntensity.REST -> R.string.workout_rest
        StepIntensity.COOLDOWN -> R.string.workout_cool_down
    }
)

/** The colour of a step everywhere: the zone colour its intensity usually runs in. */
@Suppress("MagicNumber") // zone indexes 0..4 of the palette
internal fun RunProPalette.intensityColor(intensity: StepIntensity): Color = when (intensity) {
    StepIntensity.WARMUP, StepIntensity.COOLDOWN -> zones[1]
    StepIntensity.ACTIVE -> zones[3]
    StepIntensity.RECOVERY -> zones[2]
    StepIntensity.REST -> zones[0]
}

/** How the step ends: `10:00`, `400 m`, `1.20 km`, or by the Next step button. */
@Composable
internal fun endText(end: StepEnd, units: DisplayUnits): String = when (end) {
    is StepEnd.Time -> clock(end.seconds.seconds)
    is StepEnd.Distance -> distanceText(end.meters, units)
    StepEnd.Lap -> stringResource(R.string.workout_end_lap)
}

/** Metres below a kilometre, otherwise kilometres (or miles) with two decimals. */
@Composable
internal fun distanceText(meters: Double, units: DisplayUnits): String {
    if (units == DisplayUnits.METRIC && meters < METERS_PER_KM) {
        return stringResource(R.string.workout_meters, meters.toInt())
    }
    val imperial = units == DisplayUnits.IMPERIAL
    val unit = stringResource(if (imperial) R.string.unit_mi else R.string.unit_km)
    return "${displayDistance(Distance(meters), units.distance)} $unit"
}

/** `45:00 · 6.00 km · 1 open step` and the step count, for the library list. */
@Composable
internal fun totalsText(totals: WorkoutTotals, units: DisplayUnits): String = listOfNotNull(
    totals.seconds.takeIf { it > 0 }?.let { clock(it.seconds) },
    totals.meters.takeIf { it > 0.0 }?.let { distanceText(it, units) },
    totals.lapSteps.takeIf { it > 0 }?.let {
        pluralStringResource(R.plurals.workout_lap_steps, it, it)
    },
    pluralStringResource(R.plurals.workout_steps, totals.steps, totals.steps)
).joinToString(" · ")

/** The resolved range (`142–156 bpm`, `4:10–4:20 min/km`), or null for an unresolved target. */
@Composable
internal fun targetText(target: ResolvedTarget, units: DisplayUnits): String? = when (target) {
    is ResolvedTarget.HeartRateBounds -> range(
        target.minBpm?.toString(),
        target.maxBpm?.toString(),
        stringResource(R.string.unit_bpm)
    )

    is ResolvedTarget.PaceBounds -> {
        val unit = if (units == DisplayUnits.IMPERIAL) R.string.unit_pace_mi else R.string.unit_pace
        // Fastest first, like the syntax: fewer minutes per kilometre is the lower number.
        range(
            target.fastestSecondsPerKm?.let { pace(Pace(it), units.distance) },
            target.slowestSecondsPerKm?.let { pace(Pace(it), units.distance) },
            stringResource(unit)
        )
    }

    is ResolvedTarget.Unresolved -> null
}

/** Why a target cannot be used, in the screen's language. */
@Composable
internal fun missingReference(target: ResolvedTarget.Unresolved): String = stringResource(
    when (target.reason) {
        StepTarget.MISSING_MAX_HR -> R.string.target_missing_max_hr
        StepTarget.MISSING_LTHR -> R.string.target_missing_lthr
        else -> R.string.target_missing_threshold_pace
    }
)

@Composable
internal fun cadenceText(cadence: CadenceTarget): String = range(
    cadence.minSpm.toString(),
    cadence.maxSpm.toString(),
    stringResource(R.string.field_spm)
)

/** In, below or above, in the words of the target: pace is slow/fast, heart rate low/high. */
@Composable
internal fun statusText(status: TargetStatus, target: ResolvedTarget?): String {
    val pace = target is ResolvedTarget.PaceBounds
    return stringResource(
        when (status) {
            TargetStatus.IN -> R.string.target_in
            TargetStatus.BELOW -> if (pace) R.string.target_slow else R.string.target_low
            TargetStatus.ABOVE -> if (pace) R.string.target_fast else R.string.target_high
        }
    )
}

internal fun RunProPalette.statusColor(status: TargetStatus): Color = when (status) {
    TargetStatus.IN -> positive
    TargetStatus.BELOW -> warning
    TargetStatus.ABOVE -> danger
}

/** `low–high unit`, `≥ low unit` or `≤ high unit`; one value when both bounds are equal. */
private fun range(low: String?, high: String?, unit: String): String = when {
    low != null && high != null && low == high -> "$low $unit"
    low != null && high != null -> "$low–$high $unit"
    low != null -> "≥ $low $unit"
    else -> "≤ $high $unit"
}

private const val METERS_PER_KM = 1000.0
