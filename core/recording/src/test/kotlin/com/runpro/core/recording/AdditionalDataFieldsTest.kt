package com.runpro.core.recording

import com.runpro.core.model.DataField
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Power
import com.runpro.core.model.PowerSample
import com.runpro.core.model.RunSettings
import com.runpro.core.model.WorkoutSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AdditionalDataFieldsTest {
    @Test
    fun `catalogue reads distinct run lap and previous lap statistics`() {
        val machine = runningMachine()
        machine.feed(hr(0, 100), cad(0, 120.0), speed(0, 2.0), power(0, 100), elev(0, -10.0))
        machine.feed(hr(10, 160), cad(10, 180.0), speed(10, 4.0), power(10, 300), elev(10, 10.0))
        machine.feed(lap(20))
        val state = machine.feed(hr(21, 180), power(21, 400), elev(21, 30.0), power(26, 200))
        assertEquals(100.0, DataField.MIN_HEART_RATE.read(state))
        assertEquals(160.0, DataField.PREVIOUS_LAP_MAX_HEART_RATE.read(state))
        assertEquals(180.0, DataField.LAP_MIN_HEART_RATE.read(state))
        assertEquals(200.0, DataField.PREVIOUS_LAP_AVERAGE_POWER.read(state))
        assertEquals(400.0, DataField.LAP_AVERAGE_POWER.read(state))
        assertEquals(-10.0, DataField.MIN_ELEVATION.read(state))
        assertEquals(30.0, DataField.LAP_MAX_ELEVATION.read(state))
        assertEquals(250.0, DataField.MIN_PACE.read(state))
        assertEquals(500.0, DataField.MAX_PACE.read(state))
        assertEquals(50.0, DataField.PREVIOUS_LAP_STEPS.read(state))
    }

    @Test
    fun `split grid is independent of manual laps and uses run distance units`() {
        val machine = runningMachine()
        machine.feed(dist(0, 0.0), dist(100, 400.0), lap(100), dist(200, 800.0))
        assertEquals(800.0, DataField.SPLIT_DISTANCE.read(machine.state))
        assertEquals(400.0, DataField.LAP_DISTANCE.read(machine.state))
        machine.feed(dist(250, 1010.0), dist(300, 1200.0))
        assertEquals(190.0, DataField.SPLIT_DISTANCE.read(machine.state))
        assertEquals(50.0, DataField.SPLIT_TIME.read(machine.state))
        val imperial = machine()
        imperial.feed(
            EngineInput.ConfigureWorkout(
                WorkoutSettings(runSettings = RunSettings(DisplayUnits.IMPERIAL))
            ),
            prepare(0),
            start(0),
            dist(0, 0.0),
            dist(100, 1000.0)
        )
        assertEquals(1000.0, DataField.SPLIT_DISTANCE.read(imperial.state))
        imperial.feed(dist(200, 1610.0), dist(210, 1650.0))
        assertEquals(40.0, DataField.SPLIT_DISTANCE.read(imperial.state))
    }

    @Test
    fun `rolling power and pace are time weighted and clear on source silence`() {
        val machine = runningMachine()
        machine.feed(power(0, 100), speed(0, 2.0), power(2, 300), speed(2, 4.0))
        val state = machine.feed(power(5, 200), speed(5, 3.0))
        assertEquals(300.0, DataField.POWER_3S.read(state))
        assertEquals(220.0, DataField.POWER_5S.read(state))
        assertEquals(250.0, DataField.PACE_3S.read(state))
        assertEquals(312.5, DataField.PACE_5S.read(state))
        val silent = machine.feed(tick(20))
        assertNull(DataField.POWER_3S.read(silent))
        assertNull(DataField.PACE_10S.read(silent))
        assertEquals(RunPhase.RUNNING, silent.phase)
    }

    @Test
    fun `paused readings and zero HR do not enter extrema or estimated steps`() {
        val state = runningMachine().feed(
            hr(0, 120), cad(0, 120.0), power(0, 100), elev(0, -20.0),
            pause(5), hr(6, 250), cad(6, 250.0), power(6, 900), elev(6, 100.0),
            resume(15), hr(15, 0), cad(15, 0.0), power(15, 0), elev(15, -10.0), stop(20)
        )
        assertEquals(120.0, DataField.MIN_HEART_RATE.read(state))
        assertEquals(120.0, DataField.MAX_HEART_RATE.read(state))
        assertEquals(100.0, DataField.MAX_POWER.read(state))
        assertEquals(0.0, DataField.MIN_POWER.read(state))
        assertEquals(-10.0, DataField.MAX_ELEVATION.read(state))
        assertEquals(10.0, DataField.STEPS.read(state))
        assertNull(DataField.PREVIOUS_LAP_TIME.read(state))
    }

    @Test
    fun `live statistics project holds without tick dependent mutation`() {
        val machine = runningMachine()
        machine.feed(power(0, 100), cad(0, 120.0), speed(0, 2.0))
        val state = machine.feed(tick(3))
        assertEquals(100.0, DataField.AVERAGE_POWER.read(state))
        assertEquals(6.0, DataField.STEPS.read(state))
        assertEquals(state, machine.state)
        machine.feed(speed(3, 0.0), speed(4, 4.0))
        assertEquals(500.0, DataField.MAX_PACE.read(machine.state))
        assertEquals(0.0, DataField.MIN_SPEED.read(machine.state))
    }

    @Test
    fun `real journal recovery rebuilds every numeric field and continues the split`(
        @org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path
    ) {
        val file = dir.resolve("fields.journal")
        val session = RecordingSession(journal = com.runpro.core.journal.JournalWriter.create(file))
        session.handle(prepare(0))
        session.handle(start(0))
        for (second in 0..340) {
            listOf(
                dist(second, second * 3.2),
                speed(second, 3.2),
                power(second, 200 + second % 30),
                hr(second, 130 + second % 20),
                cad(second, 174.0),
                elev(
                    second,
                    -20.0 + second / 10.0
                )
            ).forEach(session::handle)
            if (second == 100) session.handle(lap(second))
        }
        session.handle(lap(340))
        val before = session.state
        session.abort()
        JournalRecovery.restore(file, RecoveryMode.RESUME_SAME_BOOT).use { recovered ->
            DataField.entries.forEach { field ->
                assertEquals(field.read(before), field.read(recovered.state), field.name)
            }
            assertEquals(before.laps, recovered.state.laps)
            recovered.handle(dist(341, 1091.2))
            assertEquals(89.6, DataField.SPLIT_DISTANCE.read(recovered.state)!!, 1e-8)
        }
    }

    @Test
    fun `held readings contribute extrema when a lap closes before its next sample`() {
        val machine = runningMachine()
        machine.feed(power(0, 100), hr(0, 120), cad(0, 120.0), lap(2), lap(4))
        val state = machine.state
        assertEquals(100.0, DataField.PREVIOUS_LAP_AVERAGE_POWER.read(state))
        assertEquals(100.0, DataField.PREVIOUS_LAP_MIN_POWER.read(state))
        assertEquals(100.0, DataField.PREVIOUS_LAP_MAX_POWER.read(state))
        assertEquals(120.0, DataField.PREVIOUS_LAP_MIN_HEART_RATE.read(state))
        assertEquals(4.0, DataField.PREVIOUS_LAP_STEPS.read(state))
    }

    private fun power(seconds: Int, watts: Int) = EngineInput.SampleReceived(
        PowerSample(TestTime.at(seconds), WATCH, Power(watts))
    )
}
