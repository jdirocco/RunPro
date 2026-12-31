package com.runpro.mobile.runs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.runpro.core.sync.healthconnect.HealthConnectPort
import com.runpro.mobile.R
import com.runpro.mobile.strava.StravaScreen

/** One compact row with the state of both services; opens [ServicesSheet]. */
@Composable
internal fun ServicesStrip(screen: StravaScreen) {
    Surface(
        onClick = screen::openServices,
        modifier = Modifier.fillMaxWidth().testTag("runs_services"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.runs_services),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                screen.state?.let { StravaBadge(it) }
                screen.health.availability?.let { HealthBadge(it, screen.health.granted) }
            }
        }
    }
}

@Composable
private fun StravaBadge(state: StravaScreen.State) {
    val label = when {
        !state.configured -> R.string.runs_strip_strava_not_configured
        state.connected -> R.string.runs_strip_strava_connected
        else -> R.string.runs_strip_strava_disconnected
    }
    StatusBadge(
        stringResource(label),
        if (state.connected) BadgeTone.DONE else BadgeTone.NEUTRAL
    )
}

@Composable
private fun HealthBadge(availability: HealthConnectPort.Availability, granted: Boolean) {
    val (label, tone) = when (availability) {
        HealthConnectPort.Availability.AVAILABLE -> if (granted) {
            R.string.runs_strip_health_ready to BadgeTone.DONE
        } else {
            R.string.runs_strip_health_permissions to BadgeTone.ACTIVE
        }

        HealthConnectPort.Availability.UPDATE_REQUIRED ->
            R.string.runs_strip_health_update to BadgeTone.ACTIVE

        HealthConnectPort.Availability.UNAVAILABLE ->
            R.string.runs_strip_health_unavailable to BadgeTone.NEUTRAL
    }
    StatusBadge(stringResource(label), tone)
}

/** Strava account and Health Connect controls, away from the run list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ServicesSheet(screen: StravaScreen) {
    ModalBottomSheet(
        onDismissRequest = screen::closeServices,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
        )
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .testTag("services_sheet")
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.runs_services),
                style = MaterialTheme.typography.headlineSmall
            )
            screen.message?.let { SheetMessage(it, "services_message") }
            StravaSection(screen)
            HorizontalDivider()
            HealthSection(screen.health)
            HorizontalDivider()
            TextButton(onClick = {
                screen.closeServices()
                screen.onWorkouts()
            }) { Text(stringResource(R.string.strava_workouts_button)) }
        }
    }
}

@Composable
internal fun SheetMessage(message: String, tag: String) {
    Text(
        message,
        Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun StravaSection(screen: StravaScreen) {
    val state = screen.state ?: return
    Text(stringResource(R.string.strava_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.strava_body), style = MaterialTheme.typography.bodyMedium)
    Text(
        when {
            !state.configured -> stringResource(R.string.strava_status_not_configured)
            !state.connected -> stringResource(R.string.strava_status_disconnected)
            state.athleteName == null -> stringResource(R.string.strava_status_connected)
            else -> stringResource(R.string.strava_status_connected_as, state.athleteName)
        },
        Modifier.testTag("strava_status"),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    AutoUploadRow(state, screen::setAutoUpload)
    Button(
        onClick = screen::uploadPending,
        enabled = state.connected && !screen.uploadingPending,
        modifier = Modifier.fillMaxWidth().testTag("strava_upload_pending")
    ) { Text(stringResource(R.string.strava_upload_pending)) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = screen::connect,
            enabled = state.configured,
            modifier = Modifier.testTag("strava_connect")
        ) {
            Text(
                stringResource(
                    if (state.connected) R.string.strava_reconnect else R.string.strava_connect
                )
            )
        }
        if (state.connected) {
            OutlinedButton(
                onClick = screen::disconnect,
                modifier = Modifier.testTag("strava_disconnect")
            ) { Text(stringResource(R.string.strava_disconnect)) }
        }
    }
}

@Composable
private fun AutoUploadRow(state: StravaScreen.State, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("strava_auto_upload")
            .toggleable(
                value = state.autoUpload,
                enabled = state.connected,
                role = Role.Switch,
                onValueChange = onChange
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            stringResource(R.string.strava_auto_upload),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge
        )
        Switch(
            checked = state.autoUpload,
            onCheckedChange = null,
            enabled = state.connected
        )
    }
}

@Composable
private fun HealthSection(health: HealthConnectScreen) {
    Text(
        stringResource(R.string.health_connect_title),
        style = MaterialTheme.typography.titleMedium
    )
    Text(
        health.status,
        Modifier.testTag("health_status").semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Button(
        onClick = health::exportPending,
        enabled = health.available && !health.exportingPending,
        modifier = Modifier.fillMaxWidth().testTag("health_export_pending")
    ) { Text(stringResource(R.string.health_connect_export_pending)) }
    OutlinedButton(
        onClick = health::requestPermissions,
        enabled = health.available,
        modifier = Modifier.testTag("health_grant")
    ) { Text(stringResource(R.string.health_connect_grant_permissions)) }
}
