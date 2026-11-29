package com.runpro.wear.ble

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.ScannedSensor
import com.runpro.core.ble.SensorCheckResult
import com.runpro.core.ble.SensorWarning
import com.runpro.core.ble.SignalStrength
import com.runpro.core.ble.signalStrength
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.SourcePriorities
import com.runpro.wear.Paragraph
import com.runpro.wear.QuietButton
import com.runpro.wear.R
import com.runpro.wear.WideButton
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme

/**
 * What the sensors screen shows (#17, #18): paired sensors, scan results with signal/connectability,
 * live or probed battery/signal/conflict status, and per-metric source priorities.
 */
data class SensorScreenState(
    val paired: List<PairedSensor> = emptyList(),
    val bluetoothAllowed: Boolean = false,
    val searching: BleSensorKind? = null,
    val found: List<ScannedSensor> = emptyList(),
    val message: Int? = null,
    val statuses: Map<String, SensorCheckResult> = emptyMap(),
    val checkingAddress: String? = null,
    val runActive: Boolean = false,
    val priorities: SourcePriorities = SourcePriorities(),
    val theme: DisplayTheme = DisplayTheme.DARK
)

class SensorActions(
    val allowBluetooth: () -> Unit = {},
    val pair: (BleSensorKind) -> Unit = {},
    val choose: (PairedSensor) -> Unit = {},
    val stopSearch: () -> Unit = {},
    val rename: (BleSensorKind, String?) -> Unit = { _, _ -> },
    val check: (PairedSensor) -> Unit = {},
    val forget: (BleSensorKind) -> Unit = {},
    val updatePriorities: (SourcePriorities) -> Unit = {},
    val close: () -> Unit = {}
)

/**
 * Scan, pair, rename, inspect (battery, signal, conflict warnings) and forget one HR strap and one
 * foot sensor (footpod or Stryd), and configure per-metric source priorities (#18).
 */
@Composable
fun SensorScreen(state: SensorScreenState, actions: SensorActions) {
    var renaming by remember { mutableStateOf<PairedSensor?>(null) }
    var showingPriorities by remember { mutableStateOf(false) }
    val activeRename = renaming
    BackHandler {
        when {
            activeRename != null -> renaming = null
            showingPriorities -> showingPriorities = false
            else -> actions.close()
        }
    }
    RunProTheme(state.theme) {
        RunProScaffold {
            when {
                activeRename != null -> RenameSensorScreen(
                    sensor = activeRename,
                    onSave = { name ->
                        actions.rename(activeRename.kind, name)
                        renaming = null
                    },
                    onCancel = { renaming = null }
                )

                showingPriorities -> SourcePrioritiesScreen(
                    priorities = state.priorities,
                    hasStryd = state.paired.any { it.kind == BleSensorKind.STRYD },
                    onUpdate = actions.updatePriorities,
                    onBack = { showingPriorities = false }
                )

                else -> MainSensorsList(
                    state = state,
                    actions = actions,
                    onRename = { renaming = it },
                    onPriorities = { showingPriorities = true }
                )
            }
        }
    }
}

@Composable
private fun MainSensorsList(
    state: SensorScreenState,
    actions: SensorActions,
    onRename: (PairedSensor) -> Unit,
    onPriorities: () -> Unit
) {
    ScalingLazyColumn(modifier = Modifier.fillMaxWidth()) {
        item {
            Text(
                stringResource(R.string.sensors_title),
                style = MaterialTheme.typography.titleMedium
            )
        }
        if (!state.bluetoothAllowed) {
            item { Paragraph(stringResource(R.string.permission_bluetooth)) }
            item {
                WideButton(stringResource(R.string.setup_allow), actions.allowBluetooth)
            }
        }
        BleSensorKind.entries.forEach { kind ->
            sensorItems(kind, state, actions, onRename)
        }
        if (state.searching != null) {
            searchItems(state, actions)
        }
        state.message?.let { message -> item { Paragraph(stringResource(message)) } }
        item {
            WideButton(stringResource(R.string.sensors_priorities_title), onPriorities)
        }
        item { Paragraph(stringResource(R.string.sensors_next_run)) }
        item { QuietButton(stringResource(R.string.sensors_close), actions.close) }
    }
}

private fun ScalingLazyListScope.sensorItems(
    kind: BleSensorKind,
    state: SensorScreenState,
    actions: SensorActions,
    onRename: (PairedSensor) -> Unit
) {
    val sensor = state.paired.firstOrNull { it.kind == kind }
    // The slot's paired sensor shows (and forgets) itself; the other kinds of its slot wait.
    if (sensor == null && state.paired.any { it.kind.slot == kind.slot }) return
    if (sensor == null) {
        item {
            WideButton(
                stringResource(pairLabel(kind)),
                enabled = state.bluetoothAllowed && state.searching == null
            ) { actions.pair(kind) }
        }
        return
    }
    item { Paragraph(stringResource(kindLabel(kind), sensor.name ?: sensor.address)) }
    val status = state.statuses[sensor.address]
    if (status != null && (status.batteryPercent != null || status.rssi != null)) {
        item { SensorMetricsRow(status) }
    }
    status?.warning?.let { warning ->
        item { Paragraph(stringResource(warningLabel(warning))) }
    }
    val checkingThis = state.checkingAddress == sensor.address
    item {
        val checkEnabled = state.bluetoothAllowed &&
            !state.runActive &&
            state.searching == null &&
            state.checkingAddress == null
        FilledTonalButton(
            onClick = { actions.check(sensor) },
            modifier = Modifier.fillMaxWidth(),
            enabled = checkEnabled
        ) {
            Text(
                stringResource(
                    if (checkingThis) R.string.sensors_checking else R.string.sensors_check
                )
            )
        }
    }
    item { QuietButton(stringResource(R.string.sensors_rename)) { onRename(sensor) } }
    item { QuietButton(stringResource(R.string.sensors_forget)) { actions.forget(kind) } }
}

private fun ScalingLazyListScope.searchItems(state: SensorScreenState, actions: SensorActions) {
    item { Paragraph(stringResource(R.string.sensors_searching)) }
    state.found.forEach { scanned ->
        item {
            val baseName = scanned.sensor.name ?: scanned.sensor.address
            val label = scanned.rssi?.let { rssi ->
                val strength = stringResource(strengthLabel(signalStrength(rssi)))
                stringResource(R.string.sensors_found_signal, baseName, rssi, strength)
            } ?: baseName
            WideButton(label) { actions.choose(scanned.sensor) }
        }
        if (!scanned.connectable) {
            item { Paragraph(stringResource(R.string.sensors_warn_not_connectable)) }
        }
    }
    item {
        QuietButton(stringResource(R.string.sensors_stop_search), actions.stopSearch)
    }
}

@Composable
private fun SensorMetricsRow(status: SensorCheckResult) {
    val parts = buildList {
        status.batteryPercent?.let { add(stringResource(R.string.sensors_battery, it)) }
        status.rssi?.let { rssi ->
            val strength = stringResource(strengthLabel(signalStrength(rssi)))
            add(stringResource(R.string.sensors_signal, rssi, strength))
        }
    }
    if (parts.isNotEmpty()) Paragraph(parts.joinToString("\n"))
}

private fun pairLabel(kind: BleSensorKind) = when (kind) {
    BleSensorKind.HEART_RATE -> R.string.sensors_pair_strap
    BleSensorKind.FOOTPOD -> R.string.sensors_pair_footpod
    BleSensorKind.STRYD -> R.string.sensors_pair_stryd
}

private fun kindLabel(kind: BleSensorKind) = when (kind) {
    BleSensorKind.HEART_RATE -> R.string.sensors_strap
    BleSensorKind.FOOTPOD -> R.string.sensors_footpod
    BleSensorKind.STRYD -> R.string.sensors_stryd
}

private fun strengthLabel(strength: SignalStrength) = when (strength) {
    SignalStrength.STRONG -> R.string.sensors_signal_strong
    SignalStrength.GOOD -> R.string.sensors_signal_good
    SignalStrength.FAIR -> R.string.sensors_signal_fair
    SignalStrength.WEAK -> R.string.sensors_signal_weak
}

private fun warningLabel(warning: SensorWarning) = when (warning) {
    SensorWarning.CONNECTED_TO_OTHER_APP -> R.string.sensors_warn_other_app
    SensorWarning.NOT_CONNECTABLE -> R.string.sensors_warn_not_connectable
    SensorWarning.UNREACHABLE -> R.string.sensors_warn_unreachable
    SensorWarning.BONDED_IN_SYSTEM -> R.string.sensors_warn_bonded
}
