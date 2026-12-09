package com.runpro.wear.ble

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.ScannedSensor
import com.runpro.core.ble.SensorCheckResult
import com.runpro.core.ble.SensorWarning
import com.runpro.core.ble.SignalStrength
import com.runpro.core.ble.signalStrength
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.DistanceUnit
import com.runpro.core.model.SourcePriorities
import com.runpro.wear.CalibrationFactorEditor
import com.runpro.wear.ListScreen
import com.runpro.wear.MenuChoice
import com.runpro.wear.R
import com.runpro.wear.calibrationRowLabel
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
    val theme: DisplayTheme = DisplayTheme.DARK,
    /** Distance and speed factors of the next runs (#219): a footpod or Stryd has its own. */
    val calibration: DistanceCalibration = DistanceCalibration(),
    /** Pending GPS calibration suggestions (#220), applied or dismissed only by the runner. */
    val advice: CalibrationAdvice = CalibrationAdvice(),
    val distanceUnit: DistanceUnit = DistanceUnit.KILOMETER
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
    val updateCalibration: (DistanceCalibration) -> Unit = {},
    val updateAdvice: (CalibrationAdvice) -> Unit = {},
    val close: () -> Unit = {}
)

/**
 * Scan, pair, rename, inspect (battery, signal, conflict warnings) and forget one HR strap and one
 * foot sensor (footpod or Stryd), view, edit or reset the foot sensor's calibration (#219) or apply a GPS
 * suggestion for it (#220), and configure per-metric source priorities (#18).
 */
@Composable
fun SensorScreen(state: SensorScreenState, actions: SensorActions) {
    var renaming by remember { mutableStateOf<PairedSensor?>(null) }
    var inspecting by remember { mutableStateOf<String?>(null) }
    var showingPriorities by remember { mutableStateOf(false) }
    var calibrating by remember { mutableStateOf<PairedSensor?>(null) }
    val activeRename = renaming
    val activeCalibration = calibrating
    val sensor = state.paired.firstOrNull { it.address == inspecting }
    val back = {
        when {
            activeRename != null -> renaming = null
            activeCalibration != null -> calibrating = null
            state.searching != null -> actions.stopSearch()
            showingPriorities -> showingPriorities = false
            sensor != null -> inspecting = null
            else -> actions.close()
        }
    }
    BackHandler(onBack = back)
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

                activeCalibration != null -> SensorCalibrationEditor(
                    activeCalibration,
                    state,
                    actions
                ) { calibrating = null }

                state.searching != null -> SearchScreen(state, actions)

                showingPriorities -> SourcePrioritiesScreen(
                    state.priorities,
                    state.paired.any { it.kind == BleSensorKind.STRYD },
                    actions.updatePriorities,
                    { showingPriorities = false }
                )

                sensor != null -> SensorDetail(
                    sensor,
                    state,
                    actions,
                    { renaming = sensor },
                    { calibrating = sensor },
                    back
                )

                else -> MainSensorMenu(state, actions, { inspecting = it.address }, {
                    showingPriorities = true
                })
            }
        }
    }
}

@Composable
private fun SensorCalibrationEditor(
    sensor: PairedSensor,
    state: SensorScreenState,
    actions: SensorActions,
    close: () -> Unit
) {
    CalibrationFactorEditor(
        title = { stringResource(R.string.sensors_calibration, it) },
        factor = state.calibration.factorOf(sensor.source),
        save = { actions.updateCalibration(state.calibration.with(sensor.source, it)) },
        close = close,
        suggestion = state.advice.suggestionFor(sensor.source),
        dismiss = { actions.updateAdvice(state.advice.dismiss(sensor.source)) },
        unit = state.distanceUnit
    )
}

@Composable
private fun MainSensorMenu(
    state: SensorScreenState,
    actions: SensorActions,
    inspect: (PairedSensor) -> Unit,
    priorities: () -> Unit
) {
    ListScreen(
        title = stringResource(R.string.sensors_title),
        choices = sensorChoices(state, actions, inspect, priorities),
        close = actions.close,
        closeLabel = stringResource(R.string.sensors_close),
        notes = listOfNotNull(
            if (!state.bluetoothAllowed) stringResource(R.string.permission_bluetooth) else null,
            state.message?.let { stringResource(it) },
            stringResource(R.string.sensors_suggestion_note).takeIf {
                state.paired.any { state.advice.suggestionFor(it.source) != null }
            },
            stringResource(R.string.sensors_next_run)
        )
    )
}

@Composable
private fun sensorChoices(
    state: SensorScreenState,
    actions: SensorActions,
    inspect: (PairedSensor) -> Unit,
    priorities: () -> Unit
): List<MenuChoice> = buildList {
    if (!state.bluetoothAllowed) {
        add(MenuChoice(stringResource(R.string.setup_allow), click = actions.allowBluetooth))
    }
    BleSensorKind.entries.forEach { kind ->
        val sensor = state.paired.firstOrNull { it.kind == kind }
        if (sensor != null) {
            add(
                MenuChoice(stringResource(kindLabel(kind), sensor.name ?: sensor.address)) {
                    inspect(sensor)
                }
            )
        } else if (state.paired.none { it.kind.slot == kind.slot }) {
            add(
                MenuChoice(
                    stringResource(pairLabel(kind)),
                    state.bluetoothAllowed && state.searching == null
                ) { actions.pair(kind) }
            )
        }
    }
    add(MenuChoice(stringResource(R.string.sensors_priorities_title), click = priorities))
}

@Composable
private fun SensorDetail(
    sensor: PairedSensor,
    state: SensorScreenState,
    actions: SensorActions,
    rename: () -> Unit,
    calibrate: () -> Unit,
    back: () -> Unit
) {
    val status = state.statuses[sensor.address]
    val metrics = status?.let { sensorMetrics(it) }
    val checkEnabled =
        state.bluetoothAllowed && !state.runActive && state.searching == null &&
            state.checkingAddress == null
    ListScreen(
        title = stringResource(kindLabel(sensor.kind), sensor.name ?: sensor.address),
        choices = listOfNotNull(
            MenuChoice(
                stringResource(
                    if (state.checkingAddress ==
                        sensor.address
                    ) {
                        R.string.sensors_checking
                    } else {
                        R.string.sensors_check
                    }
                ),
                checkEnabled
            ) {
                actions.check(sensor)
            },
            MenuChoice(stringResource(R.string.sensors_rename), click = rename),
            // A foot sensor measures distance and pace: it has its own calibration (#219).
            MenuChoice(
                stringResource(
                    R.string.sensors_calibration,
                    calibrationRowLabel(
                        state.calibration.factorOf(sensor.source),
                        state.advice.suggestionFor(sensor.source)
                    )
                ),
                click = calibrate
            ).takeIf { sensor.kind != BleSensorKind.HEART_RATE },
            MenuChoice(stringResource(R.string.sensors_forget)) { actions.forget(sensor.kind) }
        ),
        close = back,
        notes = listOfNotNull(
            metrics?.takeIf {
                it.isNotEmpty()
            },
            status?.warning?.let { stringResource(warningLabel(it)) },
            stringResource(R.string.sensors_calibration_note).takeIf {
                sensor.kind != BleSensorKind.HEART_RATE
            }
        )
    )
}

@Composable
private fun SearchScreen(state: SensorScreenState, actions: SensorActions) {
    ListScreen(
        title = stringResource(R.string.sensors_searching),
        choices = state.found.map { scanned ->
            val name = scanned.sensor.name ?: scanned.sensor.address
            val label = scanned.rssi?.let { rssi ->
                stringResource(
                    R.string.sensors_found_signal,
                    name,
                    rssi,
                    stringResource(strengthLabel(signalStrength(rssi)))
                )
            } ?: name
            MenuChoice(
                label +
                    if (scanned.connectable) {
                        ""
                    } else {
                        "\n" +
                            stringResource(R.string.sensors_warn_not_connectable)
                    }
            ) {
                actions.choose(scanned.sensor)
            }
        },
        close = actions.stopSearch,
        closeLabel = stringResource(R.string.sensors_stop_search),
        notes = listOfNotNull(state.message?.let { stringResource(it) })
    )
}

@Composable
private fun sensorMetrics(status: SensorCheckResult): String = buildList {
    status.batteryPercent?.let { add(stringResource(R.string.sensors_battery, it)) }
    status.rssi?.let { rssi ->
        add(
            stringResource(
                R.string.sensors_signal,
                rssi,
                stringResource(strengthLabel(signalStrength(rssi)))
            )
        )
    }
}.joinToString("\n")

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
