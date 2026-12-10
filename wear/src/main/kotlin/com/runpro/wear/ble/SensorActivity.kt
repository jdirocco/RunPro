package com.runpro.wear.ble

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.runpro.core.ble.BleConnectionState
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.PairedSensors
import com.runpro.core.ble.ScannedSensor
import com.runpro.core.ble.SensorCheckResult
import com.runpro.core.ble.SensorWarning
import com.runpro.core.ble.SourceDiagnostic
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.SourcePriorities
import com.runpro.core.recording.RunState
import com.runpro.core.recording.service.RunPermission
import com.runpro.core.recording.service.ServiceStartPolicy
import com.runpro.wear.AndroidPermissions
import com.runpro.wear.CalibrationAdvicePreferences
import com.runpro.wear.R
import com.runpro.wear.RecordingService
import com.runpro.wear.WorkoutPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Pairs, renames, inspects (battery, signal, conflict warnings) and forgets BLE sensors, and edits
 * per-metric source priorities (#17, #18).
 *
 * Uses the companion device chooser where supported, falling back to a short filtered scan when the
 * chooser fails or closes (#115). Binds to [RecordingService] so live battery/RSSI are shown during
 * an active run without opening a second GATT connection; outside a run, an on-demand probe checks
 * battery, signal and availability and closes its GATT client cleanly on finish or [onStop].
 */
@Suppress("TooManyFunctions") // Wear activity host for sensor pairing, rename, probe and priorities
class SensorActivity : ComponentActivity() {
    private var state by mutableStateOf(SensorScreenState())
    private var serviceState by mutableStateOf<StateFlow<RunState>>(MutableStateFlow(RunState()))
    private var serviceDiagnostics by mutableStateOf<StateFlow<List<SourceDiagnostic>>>(
        MutableStateFlow(emptyList())
    )
    private var bound = false
    private lateinit var association: BleAssociation
    private lateinit var scan: BleScan
    private lateinit var probe: BleSensorProbe
    private var companionWorks = true

    private val askBluetooth = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh() }

    private val chooser = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { association.result(it.resultCode, it.data) }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            (binder as? RecordingService.LocalBinder)?.let {
                serviceState = it.state
                serviceDiagnostics = it.diagnostics
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceState = MutableStateFlow(RunState())
            serviceDiagnostics = MutableStateFlow(emptyList())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        association = BleAssociation(
            this,
            launch = { chooser.launch(IntentSenderRequest.Builder(it).build()) },
            paired = ::save,
            failed = ::companionFailed
        )
        scan = BleScan(this, ::onScanned)
        probe = BleSensorProbe(this)
        val savedSettings = WorkoutPreferences.load(this).runSettings
        state = state.copy(
            paired = BlePreferences.load(this),
            priorities = savedSettings.sourcePriorities,
            theme = savedSettings.theme
        )
        setContent {
            val liveRun by serviceState.collectAsState()
            val liveDiagnostics by serviceDiagnostics.collectAsState()
            val runActive = ServiceStartPolicy.needsForeground(liveRun.phase)
            val merged = state.copy(
                runActive = runActive,
                statuses = mergeLiveStatuses(state.paired, state.statuses, liveDiagnostics)
            )
            SensorScreen(
                merged,
                SensorActions(
                    allowBluetooth = ::askForBluetooth,
                    pair = ::pair,
                    choose = ::save,
                    stopSearch = ::stopSearch,
                    rename = ::rename,
                    check = ::checkSensor,
                    forget = ::forget,
                    updatePriorities = ::updatePriorities,
                    updateCalibration = ::updateCalibration,
                    updateAdvice = ::updateAdvice,
                    close = ::finish
                )
            )
        }
    }

    override fun onStart() {
        super.onStart()
        bound = bindService(
            Intent(this, RecordingService::class.java),
            connection,
            Context.BIND_AUTO_CREATE
        )
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStop() {
        probe.cancel()
        if (state.checkingAddress != null) state = state.copy(checkingAddress = null)
        // The companion chooser covers this screen: only an own scan stops here.
        if (scan.active) stopSearch()
        if (bound) {
            bound = false
            unbindService(connection)
        }
        super.onStop()
    }

    private fun refresh() {
        val allowed = RunPermission.BLUETOOTH in AndroidPermissions.granted(this)
        val savedSettings = WorkoutPreferences.load(this).runSettings
        val inspected = inspectPaired(state.paired, allowed)
        state = state.copy(
            bluetoothAllowed = allowed,
            priorities = savedSettings.sourcePriorities,
            theme = savedSettings.theme,
            calibration = savedSettings.calibration,
            advice = CalibrationAdvicePreferences.load(this),
            distanceUnit = savedSettings.units.distance,
            statuses = inspected
        )
    }

    private fun inspectPaired(
        paired: List<PairedSensor>,
        allowed: Boolean
    ): Map<String, SensorCheckResult> {
        if (!allowed) return state.statuses
        val live = serviceDiagnostics.value.associateBy { it.source }
        val updated = state.statuses.toMutableMap()
        paired.forEach { sensor ->
            val streaming = live[sensor.source]?.link == BleConnectionState.STREAMING
            val warning = BleSystemInspection.inspect(this, sensor, runProStreaming = streaming)
            val previous = updated[sensor.address]
            if (warning != null || previous != null) {
                updated[sensor.address] = (previous ?: SensorCheckResult()).copy(
                    warning = warning ?: previous?.warning
                        ?.takeIf { it == SensorWarning.UNREACHABLE }
                )
            }
        }
        return updated
    }

    private fun askForBluetooth() {
        val platform = AndroidPermissions.platform(RunPermission.BLUETOOTH)
        if (platform.isEmpty()) refresh() else askBluetooth.launch(platform.toTypedArray())
    }

    private fun pair(kind: BleSensorKind) {
        probe.cancel()
        state = state.copy(
            searching = kind,
            found = emptyList(),
            checkingAddress = null,
            message = null
        )
        if (association.supported && companionWorks) {
            association.pair(kind)
        } else if (!scan.start(kind) {
                val noneFound = if (state.found.isEmpty()) R.string.sensors_none_found else null
                state = state.copy(searching = null, message = noneFound)
            }
        ) {
            state = state.copy(searching = null, message = R.string.sensors_bluetooth_off)
        }
    }

    private fun onScanned(scanned: ScannedSensor) {
        val existing = state.found.indexOfFirst { it.sensor.address == scanned.sensor.address }
        val updated = if (existing < 0) {
            state.found + scanned
        } else {
            val previous = state.found[existing]
            val mergedSensor = if (scanned.sensor.name != null) {
                scanned.sensor
            } else {
                previous.sensor
            }
            state.found.toMutableList().apply {
                this[existing] = scanned.copy(sensor = mergedSensor)
            }
        }
        state = state.copy(found = updated)
    }

    /** The chooser failed, was refused or closed without an association: scan instead (#115). */
    private fun companionFailed(reason: String?) {
        Log.w(TAG, "companion association failed: ${reason ?: "chooser closed"}; scanning")
        companionWorks = false
        val kind = state.searching
        when {
            scan.active -> Unit
            kind != null -> pair(kind)
            else -> state = state.copy(message = R.string.sensors_not_paired)
        }
    }

    private fun stopSearch() {
        scan.stop()
        state = state.copy(searching = null, found = emptyList())
    }

    private fun save(sensor: PairedSensor) {
        scan.stop()
        // The replaced sensor loses its association, unless it is the very association just made.
        state.paired
            .filter { it.kind.slot == sensor.kind.slot || it.address == sensor.address }
            .filterNot { it.address == sensor.address && it.associationId == sensor.associationId }
            .forEach(association::forget)
        val paired = PairedSensors.pair(state.paired, sensor)
        update(paired, R.string.sensors_paired)
    }

    private fun rename(kind: BleSensorKind, name: String?) {
        val updated = PairedSensors.rename(state.paired, kind, name)
        BlePreferences.save(this, updated)
        state = state.copy(paired = updated)
    }

    private fun checkSensor(sensor: PairedSensor) {
        if (!state.bluetoothAllowed) return
        state = state.copy(checkingAddress = sensor.address, message = null)
        probe.check(sensor) { result ->
            state = state.copy(
                checkingAddress = null,
                statuses = state.statuses + (sensor.address to result)
            )
        }
    }

    private fun forget(kind: BleSensorKind) {
        probe.cancel()
        val removed = state.paired.filter { it.kind == kind }
        removed.forEach(association::forget)
        val removedAddresses = removed.map { it.address }.toSet()
        val remaining = PairedSensors.forget(state.paired, kind)
        BlePreferences.save(this, remaining)
        // A forgotten sensor's calibration goes with it (#219).
        val calibration = removed.fold(state.calibration) { factors, sensor ->
            factors.reset(sensor.source)
        }
        if (calibration != state.calibration) updateCalibration(calibration)
        // And so does its pending GPS suggestion (#220).
        val advice = removed.fold(state.advice) { pending, sensor ->
            pending.dismiss(sensor.source)
        }
        if (advice != state.advice) updateAdvice(advice)
        state = state.copy(
            paired = remaining,
            searching = null,
            found = emptyList(),
            checkingAddress = null,
            statuses = state.statuses - removedAddresses,
            message = null
        )
    }

    /** Saved for the next runs (#219); a run keeps the factors it started with. */
    private fun updateCalibration(calibration: DistanceCalibration) {
        val current = WorkoutPreferences.load(this)
        WorkoutPreferences.save(
            this,
            current.copy(runSettings = current.runSettings.copy(calibration = calibration))
        )
        state = state.copy(calibration = calibration)
    }

    /** The runner applied or dismissed a GPS suggestion (#220). */
    private fun updateAdvice(advice: CalibrationAdvice) {
        CalibrationAdvicePreferences.save(this, advice)
        state = state.copy(advice = advice)
    }

    private fun updatePriorities(priorities: SourcePriorities) {
        val current = WorkoutPreferences.load(this)
        val updated = current.copy(
            runSettings = current.runSettings.copy(sourcePriorities = priorities)
        )
        WorkoutPreferences.save(this, updated)
        state = state.copy(priorities = priorities)
    }

    private fun update(paired: List<PairedSensor>, message: Int?) {
        BlePreferences.save(this, paired)
        val inspected = inspectPaired(paired, state.bluetoothAllowed)
        state = state.copy(
            paired = paired,
            searching = null,
            found = emptyList(),
            statuses = inspected,
            message = message
        )
    }

    private companion object {
        const val TAG = "RunProBle"
    }
}

private fun mergeLiveStatuses(
    paired: List<PairedSensor>,
    cached: Map<String, SensorCheckResult>,
    diagnostics: List<SourceDiagnostic>
): Map<String, SensorCheckResult> {
    if (diagnostics.isEmpty()) return cached
    val bySource = diagnostics.associateBy { it.source }
    val merged = cached.toMutableMap()
    paired.forEach { sensor ->
        val row = bySource[sensor.source] ?: return@forEach
        val active = row.link != null && row.link != BleConnectionState.IDLE
        if (!active) return@forEach
        val previous = merged[sensor.address]
        val warning = if (row.link == BleConnectionState.STREAMING) {
            previous?.warning?.takeIf { it == SensorWarning.BONDED_IN_SYSTEM }
        } else {
            previous?.warning
        }
        merged[sensor.address] = SensorCheckResult(
            batteryPercent = row.batteryPercent ?: previous?.batteryPercent,
            rssi = row.rssi ?: previous?.rssi,
            warning = warning
        )
    }
    return merged
}
