package com.runpro.mobile.watch

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DisplayUnits
import com.runpro.mobile.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val CardShape = RoundedCornerShape(12.dp)
private val ChipShape = RoundedCornerShape(8.dp)
private const val DISABLED_ALPHA = 0.45f

@Composable
internal fun WatchSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, CardShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        content()
    }
}

@Composable
internal fun WatchSubScreenScaffold(
    title: String,
    awaitingWatch: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    BackHandler(onBack = onBack)
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.watch_back))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (awaitingWatch) {
                WatchNoticeBanner(stringResource(R.string.watch_awaiting_bootstrap))
            }
            content()
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun WatchNoticeBanner(text: String, isError: Boolean = false) {
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val borderColor = if (isError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.primary
    }
    val textColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(containerColor, CardShape)
            .border(BorderStroke(1.dp, borderColor), CardShape)
            .padding(12.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor
        )
    }
}

@Composable
internal fun <T> ChoiceRow(
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .alpha(if (enabled) 1f else DISABLED_ALPHA),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val container = if (isSelected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }
            val contentColor = if (isSelected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurface
            }
            val border = if (isSelected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline
            }
            val tagModifier = tagPrefix?.let { Modifier.testTag("$it-$value") } ?: Modifier
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .background(container, ChipShape)
                    .border(1.dp, border, ChipShape)
                    .then(tagModifier)
                    .selectable(
                        selected = isSelected,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(value) }
                    )
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
internal fun SettingSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    switchTag: String? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = switchTag?.let { Modifier.testTag(it) } ?: Modifier
        )
    }
}

internal fun formatSyncTimestamp(
    epochMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault()
): String = Instant.ofEpochMilli(epochMillis)
    .atZone(zone)
    .format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", locale))

@Composable
internal fun paceUnitLabel(units: DisplayUnits): String = stringResource(
    if (units == DisplayUnits.IMPERIAL) R.string.watch_unit_pace_mi else R.string.watch_unit_pace_km
)

@Composable
internal fun weightUnitLabel(units: DisplayUnits): String = stringResource(
    if (units == DisplayUnits.IMPERIAL) R.string.watch_unit_lb else R.string.watch_unit_kg
)

@Composable
internal fun profileErrorMessage(field: ProfileFieldKey, error: ValidationError): String =
    when (error) {
        ValidationError.INVALID_NUMBER -> stringResource(R.string.watch_err_invalid_number)

        ValidationError.INVALID_PACE_FORMAT -> stringResource(R.string.watch_err_invalid_pace)

        ValidationError.RESTING_NOT_BELOW_MAX ->
            stringResource(R.string.watch_err_resting_below_max)

        ValidationError.RESTING_NOT_BELOW_LTHR ->
            stringResource(R.string.watch_err_resting_below_lthr)

        ValidationError.LTHR_NOT_BELOW_MAX -> stringResource(R.string.watch_err_lthr_below_max)

        ValidationError.OUT_OF_RANGE -> stringResource(
            when (field) {
                ProfileFieldKey.MAX_HR -> R.string.watch_err_max_hr_range
                ProfileFieldKey.RESTING_HR -> R.string.watch_err_resting_hr_range
                ProfileFieldKey.LTHR -> R.string.watch_err_lthr_range
                ProfileFieldKey.THRESHOLD_PACE -> R.string.watch_err_threshold_pace_range
                ProfileFieldKey.WEIGHT -> R.string.watch_err_weight_range
            }
        )

        ValidationError.HR_LOW_NOT_BELOW_HIGH,
        ValidationError.PACE_FAST_NOT_FASTER_THAN_SLOW ->
            stringResource(R.string.watch_err_invalid_number)
    }

@Composable
internal fun alertErrorMessage(field: AlertFieldKey, error: ValidationError): String =
    when (error) {
        ValidationError.INVALID_NUMBER -> stringResource(R.string.watch_err_invalid_number)

        ValidationError.INVALID_PACE_FORMAT -> stringResource(R.string.watch_err_invalid_pace)

        ValidationError.HR_LOW_NOT_BELOW_HIGH ->
            stringResource(R.string.watch_err_hr_low_below_high)

        ValidationError.PACE_FAST_NOT_FASTER_THAN_SLOW ->
            stringResource(R.string.watch_err_pace_fast_faster_slow)

        ValidationError.OUT_OF_RANGE -> stringResource(
            when (field) {
                AlertFieldKey.HR_LOW, AlertFieldKey.HR_HIGH -> R.string.watch_err_hr_alert_range

                AlertFieldKey.PACE_FAST, AlertFieldKey.PACE_SLOW ->
                    R.string.watch_err_pace_alert_range

                AlertFieldKey.COOLDOWN -> R.string.watch_err_cooldown_range
            }
        )

        ValidationError.RESTING_NOT_BELOW_MAX,
        ValidationError.RESTING_NOT_BELOW_LTHR,
        ValidationError.LTHR_NOT_BELOW_MAX -> stringResource(R.string.watch_err_invalid_number)
    }
