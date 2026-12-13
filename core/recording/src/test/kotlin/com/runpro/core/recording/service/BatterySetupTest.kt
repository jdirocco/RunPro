package com.runpro.core.recording.service

import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunMode
import kotlin.test.Test
import kotlin.test.assertEquals

class BatterySetupTest {
    @Test
    fun `the line names every setting that changes the battery rate`() {
        val setup = BatterySetup(
            keepScreenOn = true,
            imuMode = ImuMode.ACCELEROMETER,
            runMode = RunMode.OUTDOOR,
            pairedSensors = 2,
            debuggableBuild = true
        )

        assertEquals(
            "battery setup: keep screen on, imu accelerometer, outdoor, 2 paired sensors, debuggable build",
            setup.logLine()
        )
    }

    @Test
    fun `the cheapest setup reads as such`() {
        val setup = BatterySetup(
            keepScreenOn = false,
            imuMode = ImuMode.OFF,
            runMode = RunMode.INDOOR,
            pairedSensors = 1,
            debuggableBuild = false
        )

        assertEquals(
            "battery setup: always-on screen, imu off, indoor, 1 paired sensor, release build",
            setup.logLine()
        )
    }
}
