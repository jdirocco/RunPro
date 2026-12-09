// The chips are the point of this file; IndoorPace only labels one of them.
@file:Suppress("MatchingDeclarationName")

package com.runpro.wear

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.Metric
import com.runpro.core.model.RunMode
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.Readiness
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme

// The warm-up's sensor chips: heart rate, and the GPS chip that is also the run mode toggle (#218, ADR 0037).

/** Where an indoor run's pace comes from. */
internal enum class IndoorPace(val word: Int, val description: Int) {
    FOOTPOD(R.string.warmup_word_footpod, R.string.warmup_pace_footpod),
    FOOTPOD_CONNECTING(R.string.warmup_word_footpod_connecting, R.string.warmup_footpod_connecting),
    WATCH(R.string.warmup_word_steps, R.string.warmup_pace_watch)
}

/** A streaming footpod gives the pace; a paired one is still connecting; otherwise the watch's steps. */
internal fun indoorPace(state: RunState, footpodPaired: Boolean): IndoorPace {
    val footpod = state.activeSources[Metric.SPEED]?.isBle == true ||
        state.activeSources[Metric.DISTANCE]?.isBle == true
    return when {
        footpod -> IndoorPace.FOOTPOD
        footpodPaired -> IndoorPace.FOOTPOD_CONNECTING
        else -> IndoorPace.WATCH
    }
}

/**
 * The GPS chip, which is also the run mode toggle: outdoors it shows the GPS readiness, indoors a treadmill and
 * the pace source. One tap asks for the other mode.
 */
@Composable
internal fun RunModeChip(
    mode: RunMode,
    gps: Readiness,
    pace: IndoorPace,
    compact: Boolean = false,
    select: (RunMode) -> Unit
) {
    val indoor = mode == RunMode.INDOOR
    val switchLabel = stringResource(
        if (indoor) R.string.warmup_switch_outdoor else R.string.warmup_switch_indoor
    )
    val modifier = Modifier.testTag("run-mode").clickable(
        onClickLabel = switchLabel,
        role = Role.Button
    ) { select(if (indoor) RunMode.OUTDOOR else RunMode.INDOOR) }
    if (indoor) {
        val palette = RunProTheme.palette
        SensorChip(
            R.drawable.ic_treadmill,
            word = stringResource(pace.word),
            color = if (pace ==
                IndoorPace.FOOTPOD_CONNECTING
            ) {
                palette.warning
            } else {
                palette.positive
            },
            description = stringResource(
                R.string.warmup_mode_indoor,
                stringResource(pace.description)
            ),
            modifier = modifier,
            compact = compact
        )
    } else {
        SensorChip(
            R.drawable.ic_gps,
            stringResource(R.string.warmup_gps),
            gps,
            modifier,
            compact = compact
        )
    }
}

/** A sensor as an icon in a ring coloured by its readiness, with the readiness in one word below. */
@Composable
internal fun SensorChip(
    @DrawableRes icon: Int,
    name: String,
    readiness: Readiness,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val palette = RunProTheme.palette
    val (word, color) = when (readiness) {
        Readiness.READY -> R.string.warmup_ready to palette.positive
        Readiness.WAITING -> R.string.warmup_waiting to palette.warning
        Readiness.UNAVAILABLE -> R.string.warmup_unavailable to palette.danger
        Readiness.NOT_REQUESTED -> R.string.warmup_not_used to palette.labelMuted
    }
    val text = stringResource(word)
    SensorChip(icon, text, color, "$name: $text", modifier, compact)
}

@Composable
private fun SensorChip(
    @DrawableRes icon: Int,
    word: String,
    color: Color,
    description: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val chipSize = if (compact) COMPACT_CHIP_SIZE else CHIP_SIZE
    val iconSize = if (compact) COMPACT_CHIP_ICON_SIZE else CHIP_ICON_SIZE
    val textStyle = if (compact) {
        MaterialTheme.typography.labelSmall
    } else {
        MaterialTheme.typography.labelMedium
    }
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = description
        },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.size(
                chipSize.dp
            ).border(RunProSpacing.accentBorder, color, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(color),
                modifier = Modifier.size(iconSize.dp)
            )
        }
        Text(word, style = textStyle, color = color, maxLines = 1)
    }
}

private const val CHIP_SIZE = 40
private const val CHIP_ICON_SIZE = 22
private const val COMPACT_CHIP_SIZE = 28
private const val COMPACT_CHIP_ICON_SIZE = 16
