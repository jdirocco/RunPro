package com.runpro.wear

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.recording.RunState
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme

@Composable
internal fun Paragraph(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center
    )
}

@Composable
internal fun WideButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = RunProSpacing.minTouchTarget),
        enabled = enabled
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun WideButton(label: String, onClick: () -> Unit) {
    WideButton(label = label, enabled = true, onClick = onClick)
}

/** A secondary action, visually quieter than [WideButton]. */
@Composable
internal fun QuietButton(label: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = RunProSpacing.minTouchTarget)
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

/** A smaller secondary button for fixed screens where every row counts. */
@Composable
internal fun CompactButton(
    label: String,
    modifier: Modifier = Modifier,
    height: Dp = COMPACT_BUTTON_HEIGHT.dp,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val horizontalPadding = if (height <
        COMPACT_BUTTON_HEIGHT.dp
    ) {
        RunProSpacing.xs
    } else {
        RunProSpacing.sm
    }
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(height),
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = RunProSpacing.xs)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** A shorter primary button for crowded fixed screens (such as warm-up on a 192 dp display). */
@Composable
internal fun CompactPrimaryButton(
    label: String,
    modifier: Modifier = Modifier,
    height: Dp = COMPACT_BUTTON_HEIGHT.dp,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(height),
        contentPadding = PaddingValues(horizontal = RunProSpacing.sm, vertical = RunProSpacing.xs)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * High-contrast, ergonomic in-run control button (>= 52 dp touch target, flat geometric border,
 * lightweight vector icon) designed for sweaty fingers and moving arms.
 */
@Composable
internal fun ControlButton(
    label: String,
    @DrawableRes iconRes: Int,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color? = null,
    tag: String? = null,
    onClick: () -> Unit
) {
    val base = Modifier.fillMaxWidth().heightIn(min = RunProSpacing.minTouchTarget)
    val modifier = if (tag != null) base.testTag(tag) else base
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        border = borderColor?.let { BorderStroke(RunProSpacing.hairline, it) }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(iconRes),
                contentDescription = null,
                colorFilter = ColorFilter.tint(contentColor),
                modifier = Modifier.size(CONTROL_ICON_SIZE.dp)
            )
            Spacer(Modifier.width(RunProSpacing.sm))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

internal enum class BannerSize { NORMAL, COMPACT, DENSE }

/** Flat high-contrast status banner for paused state, resource warnings and critical errors. */
@Composable
internal fun StatusBanner(
    text: String,
    accentColor: Color,
    containerColor: Color,
    contentColor: Color,
    tag: String? = null,
    size: BannerSize = BannerSize.NORMAL
) {
    val shape = if (size ==
        BannerSize.DENSE
    ) {
        MaterialTheme.shapes.small
    } else {
        MaterialTheme.shapes.medium
    }
    val border = if (size ==
        BannerSize.DENSE
    ) {
        RunProSpacing.hairline
    } else {
        RunProSpacing.accentBorder
    }
    val horizontalPad = when (size) {
        BannerSize.NORMAL -> RunProSpacing.md
        BannerSize.COMPACT -> RunProSpacing.sm
        BannerSize.DENSE -> RunProSpacing.xs
    }
    val verticalPad = when (size) {
        BannerSize.NORMAL -> RunProSpacing.sm
        BannerSize.COMPACT -> RunProSpacing.xs
        BannerSize.DENSE -> DENSE_BANNER_VERTICAL_PADDING.dp
    }
    val base = Modifier
        .fillMaxWidth()
        .background(containerColor, shape)
        .border(border, accentColor, shape)
        .padding(horizontal = horizontalPad, vertical = verticalPad)
    Box(
        modifier = if (tag != null) base.testTag(tag) else base,
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = when (size) {
                BannerSize.NORMAL -> MaterialTheme.typography.titleSmall
                BannerSize.COMPACT -> MaterialTheme.typography.labelMedium
                BannerSize.DENSE -> MaterialTheme.typography.labelSmall
            },
            color = contentColor,
            textAlign = TextAlign.Center,
            maxLines = if (size == BannerSize.DENSE) DENSE_BANNER_MAX_LINES else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun ResourceBanner(
    text: String,
    critical: Boolean,
    compact: Boolean = false,
    dense: Boolean = false
) {
    val palette = RunProTheme.palette
    val size = when {
        dense -> BannerSize.DENSE
        compact -> BannerSize.COMPACT
        else -> BannerSize.NORMAL
    }
    StatusBanner(
        text = text,
        accentColor = if (critical) palette.danger else palette.warning,
        containerColor = if (critical) palette.dangerContainer else palette.warningContainer,
        contentColor = if (critical) palette.onDangerContainer else palette.onWarningContainer,
        size = size
    )
}

@Composable
internal fun SummaryMetric(value: String, unit: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            style = MaterialTheme.typography.numeralSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            unit,
            style = MaterialTheme.typography.labelSmall,
            color = RunProTheme.palette.labelMuted
        )
    }
}

private const val CONTROL_ICON_SIZE = 18
internal const val COMPACT_BUTTON_HEIGHT = 40
private const val DENSE_BANNER_VERTICAL_PADDING = 2
private const val DENSE_BANNER_MAX_LINES = 2

/** The last finished lap and its time, under the run's status banners. */
@Composable
internal fun LastLapLabel(state: RunState) {
    val lap = state.laps.lastOrNull() ?: return
    Text(
        text = stringResource(R.string.run_lap, lap.lap.index + 1, clock(lap.totals.timer)),
        style = MaterialTheme.typography.labelMedium,
        color = RunProTheme.palette.labelMuted
    )
}
