package com.runpro.mobile.watch

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.HeartRateZones
import com.runpro.core.model.HrZoneMethod
import com.runpro.core.model.PaceZones
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import com.runpro.mobile.R

private val TableShape = RoundedCornerShape(8.dp)
private const val ZONE_COL_WEIGHT = 0.22f
private const val PERCENT_COL_WEIGHT = 0.28f
private const val RANGE_COL_WEIGHT = 0.50f

/** Runner profile editor, HR zone method toggle, and live 5-zone HR & pace preview tables (#224). */
@Composable
internal fun ProfileAndZonesScreen(
    settings: RunSettings,
    syncVersion: Long?,
    awaitingWatch: Boolean,
    onSaveProfile: (UserProfile) -> Unit,
    onChangeHrZoneMethod: (HrZoneMethod) -> Unit,
    onBack: () -> Unit
) {
    val editable = !awaitingWatch
    var draft by remember(syncVersion, settings.units) {
        mutableStateOf(ProfileDraft.from(settings.profile, settings.units))
    }
    val validation = remember(draft, settings.units, settings.profile) {
        validateProfile(draft, settings.units, settings.profile)
    }
    val hrZones = remember(validation, settings.hrZoneMethod) {
        previewHrZones(validation, settings.hrZoneMethod)
    }
    val paceZones = remember(validation) { previewPaceZones(validation) }

    WatchSubScreenScaffold(
        title = stringResource(R.string.watch_section_profile),
        awaitingWatch = awaitingWatch,
        onBack = onBack
    ) {
        ProfileInputsCard(
            draft = draft,
            validation = validation,
            units = settings.units,
            savedProfile = settings.profile,
            editable = editable,
            onDraftChange = { draft = it },
            onSave = onSaveProfile
        )
        HrZoneMethodCard(
            method = settings.hrZoneMethod,
            editable = editable,
            onSelect = onChangeHrZoneMethod
        )
        HrZonesPreviewCard(zones = hrZones, method = settings.hrZoneMethod)
        PaceZonesPreviewCard(zones = paceZones, units = settings.units)
    }
}

@Composable
private fun ProfileInputsCard(
    draft: ProfileDraft,
    validation: ProfileValidation,
    units: DisplayUnits,
    savedProfile: UserProfile,
    editable: Boolean,
    onDraftChange: (ProfileDraft) -> Unit,
    onSave: (UserProfile) -> Unit
) {
    WatchSectionCard(title = stringResource(R.string.watch_profile_card_title)) {
        ProfileHrInputs(draft, validation, editable, onDraftChange)
        ProfilePaceAndWeightInputs(draft, validation, units, editable, onDraftChange)
        val validProfile = validation.profile
        Button(
            onClick = { if (validProfile != null) onSave(validProfile) },
            enabled = editable && validProfile != null && validProfile != savedProfile,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("profile-save")
        ) {
            Text(stringResource(R.string.watch_profile_save))
        }
    }
}

@Composable
private fun ProfileHrInputs(
    draft: ProfileDraft,
    validation: ProfileValidation,
    editable: Boolean,
    onDraftChange: (ProfileDraft) -> Unit
) {
    ProfileFieldInput(
        value = draft.maxHr,
        label = stringResource(R.string.watch_profile_max_hr),
        error = validation.errors[ProfileFieldKey.MAX_HR]?.let {
            profileErrorMessage(ProfileFieldKey.MAX_HR, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Number,
        testTag = "profile-max-hr",
        onValueChange = { onDraftChange(draft.copy(maxHr = it)) }
    )
    ProfileFieldInput(
        value = draft.restingHr,
        label = stringResource(R.string.watch_profile_resting_hr),
        error = validation.errors[ProfileFieldKey.RESTING_HR]?.let {
            profileErrorMessage(ProfileFieldKey.RESTING_HR, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Number,
        testTag = "profile-resting-hr",
        onValueChange = { onDraftChange(draft.copy(restingHr = it)) }
    )
    ProfileFieldInput(
        value = draft.lthr,
        label = stringResource(R.string.watch_profile_lthr),
        error = validation.errors[ProfileFieldKey.LTHR]?.let {
            profileErrorMessage(ProfileFieldKey.LTHR, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Number,
        testTag = "profile-lthr",
        onValueChange = { onDraftChange(draft.copy(lthr = it)) }
    )
}

@Composable
private fun ProfilePaceAndWeightInputs(
    draft: ProfileDraft,
    validation: ProfileValidation,
    units: DisplayUnits,
    editable: Boolean,
    onDraftChange: (ProfileDraft) -> Unit
) {
    ProfileFieldInput(
        value = draft.thresholdPace,
        label = stringResource(R.string.watch_profile_threshold_pace, paceUnitLabel(units)),
        placeholder = stringResource(R.string.watch_profile_pace_hint),
        error = validation.errors[ProfileFieldKey.THRESHOLD_PACE]?.let {
            profileErrorMessage(ProfileFieldKey.THRESHOLD_PACE, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Ascii,
        testTag = "profile-threshold-pace",
        onValueChange = { onDraftChange(draft.copy(thresholdPace = it)) }
    )
    ProfileFieldInput(
        value = draft.weight,
        label = stringResource(R.string.watch_profile_weight, weightUnitLabel(units)),
        error = validation.errors[ProfileFieldKey.WEIGHT]?.let {
            profileErrorMessage(ProfileFieldKey.WEIGHT, it)
        },
        enabled = editable,
        keyboardType = KeyboardType.Decimal,
        testTag = "profile-weight",
        onValueChange = { onDraftChange(draft.copy(weight = it)) }
    )
}

@Composable
private fun ProfileFieldInput(
    value: String,
    label: String,
    error: String?,
    enabled: Boolean,
    keyboardType: KeyboardType,
    testTag: String,
    onValueChange: (String) -> Unit,
    placeholder: String? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { hint -> { Text(hint) } },
        enabled = enabled,
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { msg -> { Text(msg) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    )
}

@Composable
private fun HrZoneMethodCard(
    method: HrZoneMethod,
    editable: Boolean,
    onSelect: (HrZoneMethod) -> Unit
) {
    WatchSectionCard(title = stringResource(R.string.watch_hr_zone_method_title)) {
        ChoiceRow(
            options = listOf(
                HrZoneMethod.MAX_HR to stringResource(R.string.watch_hr_method_max_hr),
                HrZoneMethod.LTHR to stringResource(R.string.watch_hr_method_lthr)
            ),
            selected = method,
            enabled = editable,
            onSelect = { chosen -> if (chosen != method) onSelect(chosen) },
            tagPrefix = "hr-method"
        )
    }
}

@Composable
private fun HrZonesPreviewCard(zones: HeartRateZones?, method: HrZoneMethod) {
    val methodName = stringResource(
        if (method == HrZoneMethod.MAX_HR) {
            R.string.watch_hr_method_max_hr
        } else {
            R.string.watch_hr_method_lthr
        }
    )
    WatchSectionCard(
        title = stringResource(R.string.watch_hr_zones_title, methodName),
        modifier = Modifier.testTag("hr-zones-card")
    ) {
        if (zones == null) {
            Text(
                text = stringResource(
                    if (method == HrZoneMethod.MAX_HR) {
                        R.string.watch_hr_zones_missing_max
                    } else {
                        R.string.watch_hr_zones_missing_lthr
                    }
                ),
                style = MaterialTheme.typography.bodyMedium
            )
        } else {
            val rows = buildHrZoneRows(zones, method)
            ZoneTableFrame {
                rows.forEachIndexed { index, row ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    val rangeText = if (row.highBpm != null) {
                        stringResource(R.string.watch_hr_zone_range, row.lowBpm, row.highBpm)
                    } else {
                        stringResource(R.string.watch_hr_zone_open, row.lowBpm)
                    }
                    ZoneTableRow(
                        zone = stringResource(R.string.watch_zone_label, row.zone),
                        percent = row.percentRange,
                        range = rangeText,
                        testTag = "hr-zone-row-${row.zone}"
                    )
                }
            }
        }
    }
}

@Composable
private fun PaceZonesPreviewCard(zones: PaceZones?, units: DisplayUnits) {
    val unitLabel = paceUnitLabel(units)
    WatchSectionCard(
        title = stringResource(R.string.watch_pace_zones_title, unitLabel),
        modifier = Modifier.testTag("pace-zones-card")
    ) {
        if (zones == null) {
            Text(
                text = stringResource(R.string.watch_pace_zones_missing),
                style = MaterialTheme.typography.bodyMedium
            )
        } else {
            val rows = buildPaceZoneRows(zones)
            ZoneTableFrame {
                rows.forEachIndexed { index, row ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    val rangeText = formatPaceZoneRow(row, units)
                    ZoneTableRow(
                        zone = stringResource(R.string.watch_zone_label, row.zone),
                        percent = row.percentRange,
                        range = rangeText,
                        testTag = "pace-zone-row-${row.zone}"
                    )
                }
            }
        }
    }
}

@Composable
private fun formatPaceZoneRow(row: PaceZoneRow, units: DisplayUnits): String {
    val fastest = row.fastest
    val slowest = row.slowest
    return when {
        slowest == null && fastest != null ->
            stringResource(R.string.watch_pace_zone_slow, formatPace(fastest, units))

        fastest == null && slowest != null ->
            stringResource(R.string.watch_pace_zone_fast, formatPace(slowest, units))

        fastest != null && slowest != null -> stringResource(
            R.string.watch_pace_zone_range,
            formatPace(fastest, units),
            formatPace(slowest, units)
        )

        else -> ""
    }
}

@Composable
private fun ZoneTableFrame(rows: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, TableShape)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Text(
                text = stringResource(R.string.watch_zone_col_zone),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(ZONE_COL_WEIGHT)
            )
            Text(
                text = stringResource(R.string.watch_zone_col_percent),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(PERCENT_COL_WEIGHT)
            )
            Text(
                text = stringResource(R.string.watch_zone_col_range),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(RANGE_COL_WEIGHT)
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        rows()
    }
}

@Composable
private fun ZoneTableRow(zone: String, percent: String, range: String, testTag: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(testTag)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = zone,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(ZONE_COL_WEIGHT)
        )
        Text(
            text = percent,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(PERCENT_COL_WEIGHT)
        )
        Text(
            text = range,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(RANGE_COL_WEIGHT)
        )
    }
}
