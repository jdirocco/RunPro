package com.runpro.core.recording.service

import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunMode

/**
 * The settings that change how much battery a run uses (#270): written once at the start of each run (and of
 * each restored run) to the sensor log, so the `battery a% -> b%` line at the stop can be attributed.
 */
data class BatterySetup(
    val keepScreenOn: Boolean,
    val imuMode: ImuMode,
    val runMode: RunMode,
    val pairedSensors: Int,
    val debuggableBuild: Boolean
) {
    fun logLine(): String {
        val screen = if (keepScreenOn) "keep screen on" else "always-on screen"
        val sensors = if (pairedSensors == 1) "1 paired sensor" else "$pairedSensors paired sensors"
        val build = if (debuggableBuild) "debuggable build" else "release build"
        val imu = "imu ${imuMode.name.lowercase()}"
        return "battery setup: $screen, $imu, ${runMode.name.lowercase()}, $sensors, $build"
    }
}
