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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** One wedge of a [RadialButtons] circle. */
internal class RadialAction(
    val label: String,
    @DrawableRes val iconRes: Int,
    val containerColor: Color,
    val contentColor: Color,
    val tag: String,
    val enabled: Boolean = true,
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
                repeat(count) { index ->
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
                val middle = Math.toRadians((wedgeStart(index, count) + 180f / count).toDouble())
                val reach = if (holeFraction > 0f) (1f + holeFraction) / 2f else LABEL_REACH
                Column(
                    Modifier
                        .align(
                            BiasAlignment(
                                (cos(middle) * reach).toFloat(),
                                (sin(middle) * reach).toFloat()
                            )
                        )
                        .sizeIn(minWidth = MIN_TOUCH.dp, minHeight = MIN_TOUCH.dp)
                        .testTag(action.tag)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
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
                    Image(
                        painter = painterResource(action.iconRes),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(tint),
                        modifier = Modifier.size(ICON_SIZE.dp)
                    )
                    Text(
                        action.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = tint,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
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

/** The label of a wedge is itself a full touch target for accessibility actions and tests. */
private const val MIN_TOUCH = 48
