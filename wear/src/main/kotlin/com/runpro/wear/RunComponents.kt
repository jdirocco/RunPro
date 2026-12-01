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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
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
internal fun CompactButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = COMPACT_BUTTON_HEIGHT.dp),
        contentPadding = PaddingValues(horizontal = RunProSpacing.sm, vertical = RunProSpacing.xs)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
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

/** Flat high-contrast status banner for paused state, resource warnings and critical errors. */
@Composable
internal fun StatusBanner(
    text: String,
    accentColor: Color,
    containerColor: Color,
    contentColor: Color,
    tag: String? = null,
    compact: Boolean = false
) {
    val base = Modifier
        .fillMaxWidth()
        .background(containerColor, MaterialTheme.shapes.medium)
        .border(RunProSpacing.accentBorder, accentColor, MaterialTheme.shapes.medium)
        .padding(
            horizontal = if (compact) RunProSpacing.sm else RunProSpacing.md,
            vertical = if (compact) RunProSpacing.xs else RunProSpacing.sm
        )
    Box(
        modifier = if (tag != null) base.testTag(tag) else base,
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = if (compact) {
                MaterialTheme.typography.labelMedium
            } else {
                MaterialTheme.typography.titleSmall
            },
            color = contentColor,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun ResourceBanner(text: String, critical: Boolean, compact: Boolean = false) {
    val palette = RunProTheme.palette
    StatusBanner(
        text = text,
        accentColor = if (critical) palette.danger else palette.warning,
        containerColor = if (critical) palette.dangerContainer else palette.warningContainer,
        contentColor = if (critical) palette.onDangerContainer else palette.onWarningContainer,
        compact = compact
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
private const val COMPACT_BUTTON_HEIGHT = 40
