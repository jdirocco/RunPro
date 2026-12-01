package com.runpro.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.runpro.core.model.WorkoutSettings

/**
 * Auto-lap of free runs: a large tap target cycles useful distances, without a watch keyboard. Structured
 * workouts come from the library (#153); the interval editor of #24 is gone and its saved template was
 * migrated into the library once.
 */
@Composable
internal fun AutoLapButton(settings: WorkoutSettings, update: (WorkoutSettings) -> Unit) {
    val distance = settings.autoLapMeters
    val text = if (distance == null) {
        stringResource(R.string.workout_off)
    } else {
        stringResource(R.string.workout_meters, distance.toInt())
    }
    WideButton(stringResource(R.string.workout_auto_lap, text)) {
        update(settings.copy(autoLapMeters = AUTO_LAP_OPTIONS.next(distance)))
    }
}

private fun <T> List<T>.next(value: T): T = this[(indexOf(value) + 1) % size]

@Suppress("MagicNumber") // User-visible auto-lap presets in metres.
private val AUTO_LAP_OPTIONS = listOf(null, 500.0, 1000.0, 2000.0)
