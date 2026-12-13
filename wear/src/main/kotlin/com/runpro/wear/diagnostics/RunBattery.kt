package com.runpro.wear.diagnostics

import com.runpro.core.model.RunId
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.service.BatteryBudget
import com.runpro.core.recording.service.BatterySetup
import com.runpro.core.recording.service.BatteryUse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The battery use of the run (#26): [BatteryBudget] over the published states, shown by the summary through
 * [use], one sensor-log line with the [setup] when a run first appears (#270) and one line at the stop.
 * Engine thread only; no I/O here, [note] queues the line to the sensor-log thread (R6).
 */
internal class RunBattery(private val note: (String) -> Unit) {
    private val budget = BatteryBudget()
    private val current = MutableStateFlow<BatteryUse?>(null)
    private var loggedRun: RunId? = null

    /** Set by the service on the main thread before it starts or restores a run. */
    @Volatile var setup: BatterySetup? = null

    val use: StateFlow<BatteryUse?> get() = current

    fun follow(state: RunState, phaseChanged: Boolean) {
        val run = state.run?.id
        if (run != null && run != loggedRun) {
            loggedRun = run
            setup?.let { note(it.logLine()) }
        }
        val battery = budget.follow(state)
        current.value = battery
        if (phaseChanged && state.phase == RunPhase.STOPPED) battery?.let { note(it.logLine()) }
    }
}
