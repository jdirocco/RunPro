package com.runpro.wear

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.Metric
import com.runpro.core.recording.RunState
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme

/** Source comes from the engine's decision, including fallback and silence while paused. */
@Composable
internal fun HeartRateSource(state: RunState, compact: Boolean = false) {
    val source = state.activeSources[Metric.HEART_RATE]
    val label = when {
        source == null -> R.string.source_no_heart_rate
        source.isBle -> R.string.source_strap
        else -> R.string.source_wrist
    }
    val tint = if (source == null) {
        RunProTheme.palette.labelMuted
    } else {
        MaterialTheme.colorScheme.onBackground
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(
            if (compact) RunProSpacing.xs else RunProSpacing.sm
        ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (source != null) {
            Image(
                painterResource(if (source.isBle) R.drawable.ic_strap else R.drawable.ic_wrist),
                contentDescription = stringResource(label),
                colorFilter = ColorFilter.tint(tint),
                modifier = Modifier.size((if (compact) COMPACT_ICON_SIZE else ICON_SIZE).dp)
            )
        }
        val bpm = state.current.heartRate?.bpm
        Text(
            text = if (bpm == null) {
                stringResource(label)
            } else {
                stringResource(R.string.source_heart_rate, bpm)
            },
            style = if (compact) {
                MaterialTheme.typography.labelSmall
            } else {
                MaterialTheme.typography.titleSmall
            },
            color = tint,
            maxLines = 1
        )
    }
}

private const val ICON_SIZE = 20
private const val COMPACT_ICON_SIZE = 14
