package com.runpro.mobile.watch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.runpro.core.model.Metric
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.SourcePriorities
import com.runpro.mobile.R

/** Per-metric external-first vs watch-first arbitration order (#224, ADR 0027, ADR 0038). */
@Composable
internal fun SensorPrioritiesScreen(
    priorities: SourcePriorities,
    awaitingWatch: Boolean,
    onUpdate: (SourcePriorities) -> Unit,
    onBack: () -> Unit
) {
    val editable = !awaitingWatch
    WatchSubScreenScaffold(
        title = stringResource(R.string.watch_section_sensor_priorities),
        awaitingWatch = awaitingWatch,
        onBack = onBack
    ) {
        Text(
            text = stringResource(R.string.watch_priorities_note),
            style = MaterialTheme.typography.bodyMedium
        )
        SourcePriorities.CONFIGURABLE_METRICS.forEach { metric ->
            val current = priorities.preferenceFor(metric) ?: SourcePreference.EXTERNAL_FIRST
            WatchSectionCard(title = stringResource(metricTitle(metric))) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceRow(
                        options = listOf(
                            SourcePreference.EXTERNAL_FIRST to stringResource(
                                externalLabel(metric)
                            ),
                            SourcePreference.WATCH_FIRST to stringResource(watchLabel(metric))
                        ),
                        selected = current,
                        enabled = editable,
                        onSelect = { chosen ->
                            if (chosen != current) {
                                onUpdate(priorities.withPreference(metric, chosen))
                            }
                        },
                        tagPrefix = "priority-${metric.name}"
                    )
                }
            }
        }
    }
}

private fun metricTitle(metric: Metric): Int = when (metric) {
    Metric.HEART_RATE -> R.string.watch_priority_hr
    Metric.CADENCE -> R.string.watch_priority_cadence
    Metric.DISTANCE -> R.string.watch_priority_distance
    Metric.SPEED -> R.string.watch_priority_speed
    else -> R.string.watch_priority_hr
}

private fun externalLabel(metric: Metric): Int = when (metric) {
    Metric.HEART_RATE -> R.string.watch_priority_external_hr
    Metric.CADENCE -> R.string.watch_priority_external_cadence
    Metric.DISTANCE, Metric.SPEED -> R.string.watch_priority_external_gps
    else -> R.string.watch_priority_external_hr
}

private fun watchLabel(metric: Metric): Int = when (metric) {
    Metric.HEART_RATE -> R.string.watch_priority_watch_hr
    Metric.CADENCE -> R.string.watch_priority_watch_cadence
    Metric.DISTANCE, Metric.SPEED -> R.string.watch_priority_watch_gps
    else -> R.string.watch_priority_watch_hr
}
