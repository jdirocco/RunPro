package com.runpro.wear

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt

/** Maximum chord width at [edgeInset] from the top or bottom of a round screen of diameter [screenSide]. */
internal fun roundChordWidth(
    screenSide: Dp,
    edgeInset: Dp,
    margin: Dp = DEFAULT_CHORD_MARGIN.dp
): Dp {
    val radius = screenSide.value / 2f
    val dy = (radius - edgeInset.value).coerceAtLeast(0f)
    val chord = 2f * sqrt((radius * radius - dy * dy).coerceAtLeast(0f))
    return (chord - margin.value).coerceAtLeast(0f).dp
}

private const val DEFAULT_CHORD_MARGIN = 6
