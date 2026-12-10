package com.runpro.mobile.watch

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.runpro.core.model.DataField
import com.runpro.core.model.FieldKind
import com.runpro.core.model.FieldScope
import com.runpro.core.model.FieldStatistic
import com.runpro.mobile.R

@Composable
internal fun fieldLabel(field: DataField): String = stringResource(
    R.string.screens_field_label,
    stringResource(scopeLabel(field.scope)),
    stringResource(kindLabel(field.kind)),
    stringResource(statisticLabel(field.statistic))
)

internal fun scopeLabel(scope: FieldScope): Int = when (scope) {
    FieldScope.RUN -> R.string.screens_scope_run
    FieldScope.LAP -> R.string.screens_scope_lap
    FieldScope.PREVIOUS_LAP -> R.string.screens_scope_previous_lap
    FieldScope.SPLIT -> R.string.screens_scope_split
}

// Exhaustive mapping of the shared metric enum to localized labels.
@Suppress("CyclomaticComplexMethod")
internal fun kindLabel(kind: FieldKind): Int = when (kind) {
    FieldKind.TIME -> R.string.screens_kind_time
    FieldKind.ELAPSED_TIME -> R.string.screens_kind_elapsed_time
    FieldKind.MOVING_TIME -> R.string.screens_kind_moving_time
    FieldKind.DISTANCE -> R.string.screens_kind_distance
    FieldKind.PACE -> R.string.screens_kind_pace
    FieldKind.SPEED -> R.string.screens_kind_speed
    FieldKind.HEART_RATE -> R.string.screens_kind_heart_rate
    FieldKind.CADENCE -> R.string.screens_kind_cadence
    FieldKind.POWER -> R.string.screens_kind_power
    FieldKind.ELEVATION -> R.string.screens_kind_elevation
    FieldKind.ASCENT -> R.string.screens_kind_ascent
    FieldKind.DESCENT -> R.string.screens_kind_descent
    FieldKind.STEPS -> R.string.screens_kind_steps
    FieldKind.HR_ZONE -> R.string.screens_kind_hr_zone
    FieldKind.PACE_ZONE -> R.string.screens_kind_pace_zone
    FieldKind.CLOCK -> R.string.screens_kind_clock
    FieldKind.BATTERY -> R.string.screens_kind_battery
}

internal fun statisticLabel(statistic: FieldStatistic): Int = when (statistic) {
    FieldStatistic.VALUE -> R.string.screens_stat_value
    FieldStatistic.CURRENT -> R.string.screens_stat_current
    FieldStatistic.MIN -> R.string.screens_stat_min
    FieldStatistic.AVERAGE -> R.string.screens_stat_average
    FieldStatistic.MAX -> R.string.screens_stat_max
    FieldStatistic.SMOOTHED_3S -> R.string.screens_stat_3s
    FieldStatistic.SMOOTHED_5S -> R.string.screens_stat_5s
    FieldStatistic.SMOOTHED_10S -> R.string.screens_stat_10s
}
