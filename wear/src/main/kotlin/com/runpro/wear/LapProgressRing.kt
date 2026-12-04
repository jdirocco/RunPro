package com.runpro.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.runpro.core.recording.RunState
import com.runpro.core.recording.lapProgress
import com.runpro.wear.theme.RunProPalette
import com.runpro.wear.theme.RunProTheme

/**
 * Lap progress around the edge of the round display (#192, #196): a visible full-circle track with
 * the elapsed share of a time or distance lap drawn clockwise from 12 o'clock. Nothing is drawn for
 * laps the runner ends (lap steps, a completed workout, free runs without auto-lap). It only reads
 * the published state (R6).
 */
@Composable
internal fun LapProgressRing(state: RunState, modifier: Modifier = Modifier) {
    val progress = state.lapProgress() ?: return
    val palette = RunProTheme.palette
    val color = lapRingColor(state, palette)
    val track = color.copy(alpha = TRACK_ALPHA)
    Canvas(
        modifier
            .fillMaxSize()
            .testTag(LAP_RING_TAG)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) }
    ) {
        val stroke = LAP_RING_STROKE.toPx()
        val inset = LAP_RING_EDGE.toPx() + stroke / 2
        val diameter = size.minDimension - 2 * inset
        val topLeft = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
        val arcSize = Size(diameter, diameter)
        drawArc(track, 0f, FULL_CIRCLE, false, topLeft, arcSize, style = Stroke(stroke))
        if (progress > 0f) {
            drawArc(
                color,
                TWELVE_O_CLOCK,
                (FULL_CIRCLE * progress).coerceAtLeast(MIN_ARC_SWEEP),
                false,
                topLeft,
                arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round)
            )
        }
    }
}

/** The step's intensity colour during a structured workout, the info accent on free-run auto-laps. */
internal fun lapRingColor(state: RunState, palette: RunProPalette): Color =
    state.workout?.let { palette.intensityColor(it.step.step.intensity) } ?: palette.info

/** How far run content keeps from the display edge when the ring is shown: ring plus a small gap. */
internal fun lapRingInset(state: RunState): Dp =
    if (state.lapProgress() == null) 0.dp else LAP_RING_CONTENT_INSET

internal const val LAP_RING_TAG = "lap-progress-ring"
internal val LAP_RING_EDGE = 2.dp
internal val LAP_RING_STROKE = 8.dp
private val LAP_RING_CONTENT_INSET = 11.dp
private const val TRACK_ALPHA = 0.28f
private const val MIN_ARC_SWEEP = 2f
private const val FULL_CIRCLE = 360f
private const val TWELVE_O_CLOCK = -90f
