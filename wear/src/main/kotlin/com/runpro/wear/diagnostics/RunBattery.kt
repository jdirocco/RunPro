package com.runpro.wear.diagnostics

import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.service.BatteryBudget
import com.runpro.core.recording.service.BatteryUse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The battery use of the run (#26): [BatteryBudget] over the published states, shown by the summary through
 * [use], and one sensor-log line at the stop. Engine thread only; no I/O here, the line is queued to the
 * sensor-log thread (R6).
 */
internal class RunBattery(private val log: WatchSensorLog) {
    private val budget = BatteryBudget()
    private val current = MutableStateFlow<BatteryUse?>(null)

    val use: StateFlow<BatteryUse?> get() = current

    fun follow(state: RunState, phaseChanged: Boolean) {
        val battery = budget.follow(state)
        current.value = battery
        if (phaseChanged && state.phase == RunPhase.STOPPED) battery?.let { log.note(it.logLine()) }
    }
}
