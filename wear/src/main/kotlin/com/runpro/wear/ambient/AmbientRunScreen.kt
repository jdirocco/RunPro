package com.runpro.wear.ambient

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.DisplayUnits
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.WorkoutProgress
import com.runpro.core.recording.display.AmbientRefresh
import com.runpro.wear.DataField
import com.runpro.wear.R
import com.runpro.wear.fieldValue
import com.runpro.wear.stepLabel
import com.runpro.wear.targetText
import com.runpro.wear.theme.RunProTheme
import kotlin.time.Duration
import kotlinx.coroutines.flow.StateFlow

/**
 * The always-on run screen: black, no buttons, the run's time in minutes, distance and heart rate in large type
 * (#252), redrawn at most every [AmbientRefresh.interval] ([AmbientRefresh]). It only reads the service state
 * (R6); taps wake the watch into the normal run screen, so nothing here can change the run.
 */
@Composable
fun AmbientRunHost(
    runState: StateFlow<RunState>,
    display: AmbientDisplay,
    nowNanos: () -> Long = SystemClock::elapsedRealtimeNanos
) {
    val refresh = remember(runState) { AmbientRefresh() }
    var shown by remember(runState) { mutableStateOf(runState.value) }
    LaunchedEffect(runState) {
        runState.collect { state -> if (refresh.shouldRedraw(state, nowNanos())) shown = state }
    }
    LaunchedEffect(runState, display.updates) {
        val state = runState.value
        refresh.redrawn(state, nowNanos())
        shown = state
    }
    AmbientRunScreen(shown, display)
}

@Composable
fun AmbientRunScreen(state: RunState, display: AmbientDisplay) {
    // Always-on stays strictly dark/OLED low-pixel, never adopting the interactive light theme (#26, #130).
    RunProTheme(theme = DisplayTheme.DARK) {
        // Low-bit screens show only full white; others get a dimmer label colour.
        val dim = if (display.lowBit) Color.White else Color(DIM_GREY)
        val shift = burnInShift(display)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag(AMBIENT_TAG),
            contentAlignment = Alignment.Center
        ) {
            val side = if (maxWidth < maxHeight) maxWidth else maxHeight
            Column(
                modifier = Modifier.offset(shift.first.dp, shift.second.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(stringResource(phaseText(state.phase)), color = dim)
                state.workout?.let { AmbientStep(it, state.workoutSettings.runSettings.units, dim) }
                // The stopped run is its summary (#213): averages, not the last live values.
                if (state.phase == RunPhase.STOPPED) {
                    AmbientSummary(state, dim)
                } else {
                    AmbientMetrics(
                        state,
                        ambientScale(state.workout != null, side < SMALL_SCREEN),
                        dim
                    )
                }
            }
        }
    }
}

/**
 * The three values a runner reads at a glance with the wrist half down (#252): run time, distance and current
 * heart rate in large tabular numerals, each with a small dim unit on its baseline. Current pace is left to
 * the interactive screen: between two redraws it would be stale, and it would take the room of the large type.
 */
@Composable
private fun AmbientMetrics(state: RunState, scale: AmbientScale, dim: Color) {
    val typography = MaterialTheme.typography
    val time = when (scale) {
        AmbientScale.TIGHT -> typography.numeralMedium
        else -> typography.numeralLarge
    }
    val metric = when (scale) {
        AmbientScale.FULL -> typography.numeralMedium
        else -> typography.numeralSmall
    }
    val imperial = state.workoutSettings.runSettings.units == DisplayUnits.IMPERIAL
    AmbientValue(
        ambientClock(state.totals.timer),
        stringResource(R.string.ambient_time_unit),
        time,
        dim
    )
    AMBIENT_FIELDS.forEach { field ->
        AmbientValue(fieldValue(field, state), stringResource(unitOf(field, imperial)), metric, dim)
    }
}

@Composable
private fun AmbientValue(value: String, unit: String, style: TextStyle, dim: Color) {
    Row {
        Text(
            value,
            modifier = Modifier.alignByBaseline(),
            color = Color.White,
            style = style,
            maxLines = 1
        )
        Spacer(Modifier.width(UNIT_GAP.dp))
        Text(
            unit,
            modifier = Modifier.alignByBaseline(),
            color = dim,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1
        )
    }
}

/** The post-run summary (#213), dimmed: run time and the run's averages. */
@Composable
private fun AmbientSummary(state: RunState, dim: Color) {
    Text(
        ambientClock(state.totals.timer),
        color = Color.White,
        style = MaterialTheme.typography.displayMedium
    )
    Text(stringResource(R.string.ambient_time_unit), color = dim)
    val imperial = state.workoutSettings.runSettings.units == DisplayUnits.IMPERIAL
    SUMMARY_FIELDS.forEach { field ->
        Text(
            "${fieldValue(field, state)} ${stringResource(unitOf(field, imperial))}",
            color = Color.White,
            style = MaterialTheme.typography.titleMedium
        )
    }
}

/**
 * How much the large type shrinks so nothing clips on a round screen, burn-in shift included (#252). A free
 * run fits at full size even on a 192 dp screen; only the two lines of a workout step need room.
 */
internal enum class AmbientScale {
    /** Time 36 sp, distance and HR 26 sp. */
    FULL,

    /** A workout step on a large screen: distance and HR at 22 sp. */
    COMPACT,

    /** A workout step on a small (192 dp) screen: the time at 26 sp too. */
    TIGHT
}

internal fun ambientScale(stepShown: Boolean, smallScreen: Boolean): AmbientScale = when {
    !stepShown -> AmbientScale.FULL
    smallScreen -> AmbientScale.TIGHT
    else -> AmbientScale.COMPACT
}

/**
 * The step of a structured workout (#153): position, name and target, no countdown (it would be wrong between
 * two redraws). A step change is a lap, which [AmbientRefresh] redraws at once.
 */
@Composable
private fun AmbientStep(progress: WorkoutProgress, units: DisplayUnits, dim: Color) {
    if (progress.completed) {
        Text(stringResource(R.string.workout_complete_short), color = dim)
        return
    }
    val step = progress.step
    Text(
        "${step.index + 1}/${progress.stepCount} · ${stepLabel(step.step)}",
        color = Color.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
    progress.target?.let { targetText(it, units) }?.let { Text(it, color = dim) }
}

/** Hours and minutes (`1:05`): seconds would be wrong between two ambient redraws. */
internal fun ambientClock(timer: Duration): String {
    val minutes = timer.inWholeMinutes
    return "%d:%02d".format(minutes / MINUTES_PER_HOUR, minutes % MINUTES_PER_HOUR)
}

/** Moves the content by a few dp at each ambient update when the screen needs burn-in protection. */
internal fun burnInShift(display: AmbientDisplay): Pair<Int, Int> = if (display.burnInProtection) {
    BURN_IN_SHIFTS[display.updates.mod(BURN_IN_SHIFTS.size)]
} else {
    0 to
        0
}

private fun unitOf(field: DataField, imperial: Boolean): Int = when (field) {
    DataField.DISTANCE -> if (imperial) R.string.unit_mi else R.string.unit_km

    DataField.CURRENT_PACE, DataField.AVERAGE_PACE ->
        if (imperial) R.string.unit_pace_mi else R.string.unit_pace

    else -> R.string.unit_bpm
}

private fun phaseText(phase: RunPhase): Int = when (phase) {
    RunPhase.RUNNING -> R.string.run_recording
    RunPhase.PAUSED -> R.string.run_paused
    RunPhase.STOPPED -> R.string.run_stopped
    RunPhase.IDLE, RunPhase.PREPARING -> R.string.run_starting
}

internal const val AMBIENT_TAG = "ambient-run"
private const val MINUTES_PER_HOUR = 60L
private const val DIM_GREY = 0xFFB0B0B0
private const val UNIT_GAP = 3
private val SMALL_SCREEN = 200.dp
private val AMBIENT_FIELDS = listOf(DataField.DISTANCE, DataField.HEART_RATE)
private val SUMMARY_FIELDS =
    listOf(DataField.DISTANCE, DataField.AVERAGE_PACE, DataField.AVERAGE_HEART_RATE)
private val BURN_IN_SHIFTS = listOf(0 to 0, 4 to 4, -4 to 4, -4 to -4, 4 to -4)
