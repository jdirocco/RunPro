// RadialAction is the input of the RadialButtons composable this file is named after.
@file:Suppress("MatchingDeclarationName")

package com.runpro.wear

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** One wedge of a [RadialButtons] circle. */
internal class RadialAction(
    val label: String,
    @DrawableRes val iconRes: Int?,
    val containerColor: Color,
    val contentColor: Color,
    val tag: String,
    val enabled: Boolean = true,
    val maxLabelLines: Int = 1,
    val onClick: () -> Unit
)

/**
 * A circle split in equal wedges, one per action; the first wedge is centred at the top and the others follow
 * clockwise (two wedges: top and bottom halves; three: top, bottom right, bottom left; four: a diamond).
 * Wedges are large, flat and drawn on one canvas, so the whole control stays cheap to render and every tap
 * lands on a wedge, never between two small buttons. [hole] leaves a centre circle for one more control.
 */
@Composable
@Suppress("LongMethod")
internal fun RadialButtons(
    actions: List<RadialAction>,
    modifier: Modifier = Modifier,
    holeFraction: Float = 0f,
    compactLabels: Boolean = false,
    hole: @Composable BoxScope.() -> Unit = {}
) {
    val count = actions.size
    var pressed by remember { mutableIntStateOf(NONE) }
    val current by rememberUpdatedState(actions)
    val separator = MaterialTheme.colorScheme.background
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val side = if (maxWidth < maxHeight) maxWidth else maxHeight
        Box(
            Modifier
                .size(side)
                .pointerInput(count, holeFraction) {
                    detectTapGestures(
                        onPress = { offset ->
                            val wedge = wedgeAt(offset, size, count, holeFraction)
                            if (wedge != NONE && current[wedge].enabled) {
                                pressed = wedge
                                tryAwaitRelease()
                                pressed = NONE
                            }
                        },
                        onTap = { offset ->
                            val wedge = wedgeAt(offset, size, count, holeFraction)
                            if (wedge != NONE && current[wedge].enabled) current[wedge].onClick()
                        }
                    )
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = size.minDimension / 2f
                val sweep = 360f / count
                actions.forEachIndexed { index, action ->
                    val fill = when {
                        !action.enabled -> action.containerColor.copy(alpha = DISABLED_ALPHA)

                        index == pressed -> lerp(
                            action.containerColor,
                            action.contentColor,
                            PRESSED_MIX
                        )

                        else -> action.containerColor
                    }
                    drawArc(
                        color = fill,
                        startAngle = wedgeStart(index, count),
                        sweepAngle = sweep,
                        useCenter = true
                    )
                }
                val gap = SEPARATOR_WIDTH.dp.toPx()
                repeat(if (count > 1) count else 0) { index ->
                    val angle = Math.toRadians(wedgeStart(index, count).toDouble())
                    drawLine(
                        color = separator,
                        start = center,
                        end = center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * radius,
                        strokeWidth = gap
                    )
                }
                if (holeFraction > 0f) {
                    drawCircle(separator, radius = radius * holeFraction + gap / 2f)
                }
            }
            actions.forEachIndexed { index, action ->
                RadialLabel(action, index, count, side, holeFraction, compactLabels)
            }
            if (holeFraction > 0f) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(side * holeFraction),
                    contentAlignment = Alignment.Center,
                    content = hole
                )
            }
        }
    }
}

@Composable
private fun BoxScope.RadialLabel(
    action: RadialAction,
    index: Int,
    count: Int,
    side: Dp,
    holeFraction: Float,
    compactLabels: Boolean
) {
    val middle = Math.toRadians((wedgeStart(index, count) + 180f / count).toDouble())
    Column(
        Modifier
            .radialLabelPosition(this, middle, count, side, holeFraction, compactLabels)
            .sizeIn(minWidth = MIN_TOUCH.dp, minHeight = MIN_TOUCH.dp)
            .testTag(action.tag)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (!action.enabled) disabled()
                onClick(label = action.label) {
                    if (action.enabled) action.onClick()
                    action.enabled
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val tint = action.contentColor.copy(
            alpha = if (action.enabled) 1f else DISABLED_ALPHA
        )
        val iconSize = if (compactLabels) COMPACT_ICON_SIZE else ICON_SIZE
        action.iconRes?.let { icon ->
            Image(
                painter = painterResource(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(tint),
                modifier = Modifier.size(iconSize.dp)
            )
        }
        RadialLabelText(
            label = action.label,
            count = count,
            compactLabels = compactLabels,
            maxLabelLines = action.maxLabelLines,
            ringMaxWidth = if (holeFraction > 0f) {
                ringLabelMaxWidth(side, holeFraction, middle)
            } else {
                null
            },
            tint = tint
        )
    }
}

@Suppress("LongParameterList")
private fun Modifier.radialLabelPosition(
    scope: BoxScope,
    middle: Double,
    count: Int,
    side: Dp,
    holeFraction: Float,
    compactLabels: Boolean
): Modifier = with(scope) {
    when {
        count == 1 -> align(Alignment.Center)

        holeFraction > 0f -> {
            val offset = ringLabelRadius(side, holeFraction)
            align(Alignment.Center).offset(
                x = offset * cos(middle).toFloat(),
                y = offset * sin(middle).toFloat()
            )
        }

        compactLabels -> align(Alignment.Center).offset(
            x = side * (cos(middle).toFloat() * MENU_LABEL_REACH / 2f),
            y = side * (sin(middle).toFloat() * MENU_LABEL_REACH / 2f)
        )

        else -> align(
            BiasAlignment(
                (cos(middle) * LABEL_REACH).toFloat(),
                (sin(middle) * LABEL_REACH).toFloat()
            )
        )
    }
}

@Composable
private fun RadialLabelText(
    label: String,
    count: Int,
    compactLabels: Boolean,
    maxLabelLines: Int,
    ringMaxWidth: Dp?,
    tint: Color
) {
    if (compactLabels && ringMaxWidth != null) {
        BasicText(
            text = label,
            modifier = Modifier.widthIn(max = ringMaxWidth),
            style = MaterialTheme.typography.labelSmall.copy(
                color = tint,
                textAlign = TextAlign.Center,
                letterSpacing = 0.sp,
                lineHeight = TextUnit.Unspecified
            ),
            maxLines = maxLabelLines,
            softWrap = maxLabelLines > 1,
            overflow = TextOverflow.Clip,
            autoSize = TextAutoSize.StepBased(
                minFontSize = RING_MIN_FONT_SP.sp,
                maxFontSize = RING_MAX_FONT_SP.sp,
                stepSize = RING_FONT_STEP_SP.sp
            )
        )
    } else {
        Text(
            label,
            modifier = if (compactLabels) {
                val width = when {
                    count > THREE_WEDGES -> MENU_SMALL_LABEL_WIDTH
                    count == THREE_WEDGES -> MENU_THREE_LABEL_WIDTH
                    else -> MENU_LABEL_WIDTH
                }
                Modifier.widthIn(max = width.dp)
            } else {
                Modifier
            },
            style = if (compactLabels) {
                MaterialTheme.typography.labelSmall
            } else {
                MaterialTheme.typography.labelLarge
            },
            color = tint,
            textAlign = TextAlign.Center,
            maxLines = when {
                !compactLabels -> 1
                count == 1 -> MENU_SINGLE_MAX_LINES
                else -> MENU_MAX_LINES
            }
        )
    }
}

/** Distance from the circle centre to the midpoint of the visible ring outside the centre hole. */
internal fun ringLabelRadius(side: Dp, holeFraction: Float): Dp {
    val radius = side / 2f
    val innerRadius = radius * holeFraction + (SEPARATOR_WIDTH / 2f).dp
    return (innerRadius + radius) / 2f
}

/** Maximum label width that fits inside the visible ring at [angleRadians] without clipping or overlapping the hole. */
internal fun ringLabelMaxWidth(side: Dp, holeFraction: Float, angleRadians: Double): Dp {
    val radius = side / 2f
    val innerRadius = radius * holeFraction + (SEPARATOR_WIDTH / 2f).dp
    val ringWidth = (radius - innerRadius - RING_LABEL_MARGIN.dp).coerceAtLeast(0.dp)
    val horizontal = abs(cos(angleRadians)).toFloat()
    val scale = 1f + (1f - horizontal) * VERTICAL_WEDGE_WIDTH_BONUS
    return ringWidth * scale
}

/** Start angle in degrees (0 = right, clockwise) of a wedge: the first wedge is centred at the top. */
private fun wedgeStart(index: Int, count: Int): Float {
    val sweep = 360f / count
    return TOP_ANGLE - sweep / 2f + index * sweep
}

/** The wedge under [point] in a square of [size], or [NONE] outside the circle or inside the hole. */
internal fun wedgeAt(point: Offset, size: IntSize, count: Int, holeFraction: Float): Int {
    val radius = min(size.width, size.height) / 2f
    val dx = point.x - size.width / 2f
    val dy = point.y - size.height / 2f
    val distance = hypot(dx, dy)
    if (distance > radius || distance < radius * holeFraction) return NONE
    val angle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
    val relative = ((angle - wedgeStart(0, count)) % FULL_TURN + FULL_TURN) % FULL_TURN
    return (relative / (FULL_TURN / count)).toInt().coerceAtMost(count - 1)
}

private const val NONE = -1
private const val FULL_TURN = 360f
private const val TOP_ANGLE = -90f
private const val PRESSED_MIX = 0.25f
private const val DISABLED_ALPHA = 0.4f
private const val SEPARATOR_WIDTH = 3
private const val LABEL_REACH = 0.5f
private const val ICON_SIZE = 24
private const val COMPACT_ICON_SIZE = 20
private const val RING_LABEL_MARGIN = 4
private const val VERTICAL_WEDGE_WIDTH_BONUS = 0.4f
private const val RING_MIN_FONT_SP = 7.5f
private const val RING_MAX_FONT_SP = 11f
private const val RING_FONT_STEP_SP = 0.5f

/** The label of a wedge is itself a full touch target for accessibility actions and tests. */
private const val MIN_TOUCH = 48

private const val MENU_LABEL_WIDTH = 104
private const val MENU_THREE_LABEL_WIDTH = 68
private const val MENU_SMALL_LABEL_WIDTH = 48
private const val THREE_WEDGES = 3
private const val MENU_LABEL_REACH = 0.6f

private const val MENU_SINGLE_MAX_LINES = 8
private const val MENU_MAX_LINES = 3
