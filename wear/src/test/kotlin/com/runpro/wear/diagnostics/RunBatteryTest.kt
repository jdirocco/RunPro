package com.runpro.wear.diagnostics

import com.runpro.core.model.ImuMode
import com.runpro.core.model.Run
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunMode
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.service.BatterySetup
import org.junit.Assert.assertEquals
import org.junit.Test

class RunBatteryTest {
    private val lines = mutableListOf<String>()
    private val battery = RunBattery { lines += it }
    private val setup = BatterySetup(
        keepScreenOn = false,
        imuMode = ImuMode.OFF,
        runMode = RunMode.OUTDOOR,
        pairedSensors = 1,
        debuggableBuild = false
    )

    @Test
    fun `the setup is logged once when a run first appears`() {
        battery.setup = setup

        battery.follow(RunState(RunPhase.PREPARING), phaseChanged = true)
        battery.follow(running(RunId("a")), phaseChanged = true)
        battery.follow(running(RunId("a")), phaseChanged = false)

        assertEquals(listOf(setup.logLine()), lines)
    }

    @Test
    fun `a new or restored run logs the setup again`() {
        battery.setup = setup

        battery.follow(running(RunId("a")), phaseChanged = true)
        battery.follow(RunState(RunPhase.IDLE), phaseChanged = true)
        battery.follow(running(RunId("b")), phaseChanged = true)

        assertEquals(listOf(setup.logLine(), setup.logLine()), lines)
    }

    @Test
    fun `without a setup nothing is logged at the start`() {
        battery.follow(running(RunId("a")), phaseChanged = true)

        assertEquals(emptyList<String>(), lines)
    }

    private fun running(id: RunId) = RunState(
        phase = RunPhase.RUNNING,
        run = Run(id, listOf(RunEvent.Started(Timestamp(0, 0))))
    )
}
