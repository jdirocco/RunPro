package com.runpro.wear.ble

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.PairedSensors
import com.runpro.core.model.Metric
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.SourcePriorities
import com.runpro.wear.Paragraph
import com.runpro.wear.QuietButton
import com.runpro.wear.R
import com.runpro.wear.WideButton

internal const val SENSOR_RENAME_INPUT_TAG = "sensor-rename-input"

/**
 * Watch-friendly rename editor for a paired BLE sensor (#18): text input (system keyboard / voice
 * dictation on Wear OS), one-tap presets by sensor kind, reset to default, save and cancel.
 */
@Composable
internal fun RenameSensorScreen(
    sensor: PairedSensor,
    onSave: (String?) -> Unit,
    onCancel: () -> Unit
) {
    var draft by remember(sensor.address, sensor.name) { mutableStateOf(sensor.name.orEmpty()) }
    ScalingLazyColumn(modifier = Modifier.fillMaxWidth()) {
        item {
            Text(
                stringResource(R.string.sensors_rename_title, sensor.name ?: sensor.address),
                style = MaterialTheme.typography.titleMedium
            )
        }
        item {
            RenameField(
                value = draft,
                onValueChange = { draft = it.take(PairedSensors.MAX_NAME_LENGTH) }
            )
        }
        item {
            WideButton(stringResource(R.string.sensors_rename_save)) { onSave(draft) }
        }
        item { Paragraph(stringResource(R.string.sensors_rename_presets)) }
        presetsFor(sensor.kind).forEach { preset ->
            item {
                QuietButton(preset) { onSave(preset) }
            }
        }
        item {
            QuietButton(stringResource(R.string.sensors_rename_clear)) { onSave(null) }
        }
        item { QuietButton(stringResource(R.string.sensors_rename_cancel), onCancel) }
    }
}

@Composable
private fun RenameField(value: String, onValueChange: (String) -> Unit) {
    val textColor = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        if (value.isEmpty()) {
            Text(
                stringResource(R.string.sensors_rename_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = textColor),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(SENSOR_RENAME_INPUT_TAG)
        )
    }
}

private fun presetsFor(kind: BleSensorKind): List<String> = when (kind) {
    BleSensorKind.HEART_RATE -> listOf("Polar H10", "HR Strap", "Chest Strap")
    BleSensorKind.FOOTPOD -> listOf("Footpod", "Shoe Pod", "Treadmill Pod")
    BleSensorKind.STRYD -> listOf("Stryd", "Stryd Pod")
}

/**
 * Per-metric source priority screen (#18): toggles external BLE vs watch sensor precedence for
 * heart rate, cadence, distance and pace/speed. Changes save immediately for the next run.
 */
@Composable
internal fun SourcePrioritiesScreen(
    priorities: SourcePriorities,
    hasStryd: Boolean,
    onUpdate: (SourcePriorities) -> Unit,
    onBack: () -> Unit
) {
    ScalingLazyColumn(modifier = Modifier.fillMaxWidth()) {
        item {
            Text(
                stringResource(R.string.sensors_priorities_title),
                style = MaterialTheme.typography.titleMedium
            )
        }
        item { Paragraph(stringResource(R.string.sensors_priorities_note)) }
        SourcePriorities.CONFIGURABLE_METRICS.forEach { metric ->
            item {
                val current = priorities.preferenceFor(metric) ?: SourcePreference.EXTERNAL_FIRST
                val next = if (current == SourcePreference.EXTERNAL_FIRST) {
                    SourcePreference.WATCH_FIRST
                } else {
                    SourcePreference.EXTERNAL_FIRST
                }
                val order = stringResource(orderLabel(metric, current, hasStryd))
                WideButton(stringResource(metricLabel(metric), order)) {
                    onUpdate(priorities.withPreference(metric, next))
                }
            }
        }
        item { Paragraph(stringResource(R.string.sensors_next_run)) }
        item { QuietButton(stringResource(R.string.sensors_back), onBack) }
    }
}

private fun metricLabel(metric: Metric): Int = when (metric) {
    Metric.HEART_RATE -> R.string.sensors_priority_hr
    Metric.CADENCE -> R.string.sensors_priority_cadence
    Metric.DISTANCE -> R.string.sensors_priority_distance
    Metric.SPEED -> R.string.sensors_priority_speed
    else -> R.string.sensors_priority_hr
}

private fun orderLabel(metric: Metric, preference: SourcePreference, hasStryd: Boolean): Int {
    val external = preference == SourcePreference.EXTERNAL_FIRST
    return when (metric) {
        Metric.HEART_RATE ->
            if (external) R.string.sensors_order_strap_wrist else R.string.sensors_order_wrist_strap

        Metric.CADENCE -> cadenceOrderLabel(external, hasStryd)

        Metric.DISTANCE, Metric.SPEED -> distanceOrderLabel(external, hasStryd)

        else -> R.string.sensors_order_strap_wrist
    }
}

private fun cadenceOrderLabel(external: Boolean, hasStryd: Boolean): Int = when {
    hasStryd && external -> R.string.sensors_order_stryd_watch
    hasStryd -> R.string.sensors_order_watch_stryd
    external -> R.string.sensors_order_footpod_watch
    else -> R.string.sensors_order_watch_footpod
}

private fun distanceOrderLabel(external: Boolean, hasStryd: Boolean): Int = when {
    hasStryd && external -> R.string.sensors_order_stryd_gps
    hasStryd -> R.string.sensors_order_gps_stryd
    external -> R.string.sensors_order_footpod_gps
    else -> R.string.sensors_order_gps_footpod
}
