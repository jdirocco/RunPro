package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.AlertSettings
import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.Pace
import com.runpro.core.model.RunId
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.Speed
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class AlertsMuteTest {
    @Test
    fun `muting suppresses all alert kinds but preserves every journal record and recovered metric`(
        @TempDir dir: Path
    ) {
        val audibleFile = dir.resolve("audible.journal")
        val mutedFile = dir.resolve("muted.journal")
        val audible = session(audibleFile)
        val muted = session(mutedFile)
        assertTrue(muted.handle(EngineInput.SetAlertsMuted(true)))
        val inputs = listOf(
            hr(1, 180),
            hr(2, 100),
            speed(3, 5.0),
            speed(4, 2.0),
            sensor(SensorEvent.Connected(at(5), STRAP)),
            sensor(SensorEvent.Disconnected(at(6), STRAP, 133)),
            sensor(SensorEvent.Connected(at(7), STRAP)),
            sensor(SensorEvent.GpsAcquired(at(8), SourceId.HEALTH_SERVICES)),
            sensor(SensorEvent.GpsLost(at(9), SourceId.HEALTH_SERVICES)),
            sensor(SensorEvent.GpsAcquired(at(10), SourceId.HEALTH_SERVICES)),
            EngineInput.Pause(at(11)),
            EngineInput.Resume(at(12)),
            EngineInput.Tick(at(13))
        )
        inputs.forEach {
            audible.handle(it)
            muted.handle(it)
        }
        assertEquals(AlertKind.entries.toSet(), audible.state.alerts.map { it.kind }.toSet())
        assertTrue(muted.state.alerts.isEmpty())
        assertTrue(muted.state.alertsMuted)
        assertEquals(audible.state.run, muted.state.run)
        assertEquals(audible.state.totals, muted.state.totals)
        assertEquals(RunPhase.RUNNING, muted.state.phase)
        audible.close()
        muted.close()
        assertEquals(JournalReader.read(audibleFile).records, JournalReader.read(mutedFile).records)
        JournalRecovery.restore(mutedFile, RecoveryMode.RESUME_SAME_BOOT).use { recovered ->
            // Mute is transient output state, deliberately absent from the journal (ADR 0035).
            assertFalse(recovered.state.alertsMuted)
            assertTrue(recovered.state.alerts.isEmpty())
            assertEquals(muted.state.run, recovered.state.run)
            assertEquals(muted.state.totals, recovered.state.totals)
            recovered.handle(hr(14, 180))
            assertEquals(AlertKind.HR_HIGH, recovered.state.alerts.single().kind)
        }
    }

    @Test
    fun `unmuting emits no historical alerts and sensor tracking continues while muted`() {
        val machine = RecordingStateMachine()
        start(machine::handle)
        machine.handle(hr(1, 180))
        assertEquals(1, machine.state.alerts.size)
        machine.handle(EngineInput.SetAlertsMuted(true))
        assertTrue(machine.state.alerts.isEmpty()) // Clear an already visible alert too.
        machine.handle(sensor(SensorEvent.Connected(at(2), STRAP)))
        machine.handle(sensor(SensorEvent.GpsAcquired(at(2), SourceId.HEALTH_SERVICES)))
        machine.handle(sensor(SensorEvent.Disconnected(at(3), STRAP, 133)))
        machine.handle(sensor(SensorEvent.GpsLost(at(3), SourceId.HEALTH_SERVICES)))
        machine.handle(hr(4, 180))
        machine.handle(speed(4, 5.0))
        machine.handle(EngineInput.Tick(at(20)))
        machine.handle(EngineInput.SetAlertsMuted(false))
        machine.handle(EngineInput.Tick(at(21)))
        machine.handle(hr(5, 180)) // A late screen-off batch is historical too.
        machine.handle(speed(5, 5.0))
        machine.handle(sensor(SensorEvent.Disconnected(at(22), STRAP, 133)))
        machine.handle(sensor(SensorEvent.GpsLost(at(22), SourceId.HEALTH_SERVICES)))
        assertTrue(machine.state.alerts.isEmpty())
        // Only new live readings and transitions may alert after unmuting.
        machine.handle(sensor(SensorEvent.Connected(at(23), STRAP)))
        machine.handle(sensor(SensorEvent.GpsAcquired(at(23), SourceId.HEALTH_SERVICES)))
        machine.handle(hr(24, 180))
        machine.handle(speed(24, 5.0))
        assertEquals(
            listOf(
                AlertKind.SENSOR_BACK,
                AlertKind.GPS_BACK,
                AlertKind.HR_HIGH,
                AlertKind.PACE_TOO_FAST
            ),
            machine.state.alerts.map { it.kind }
        )
        assertTrue(machine.state.alerts.all { it.id > 1 })
    }

    @Test
    fun `mute applies only to active runs survives pause and resets for the next run`() {
        val machine = RecordingStateMachine()
        assertFalse(machine.handle(EngineInput.SetAlertsMuted(true)))
        machine.handle(EngineInput.Prepare(at(0)))
        assertFalse(machine.handle(EngineInput.SetAlertsMuted(true)))
        machine.handle(EngineInput.Start(at(0)))
        machine.handle(EngineInput.Pause(at(1)))
        assertTrue(machine.handle(EngineInput.SetAlertsMuted(true)))
        machine.handle(EngineInput.Resume(at(2)))
        assertTrue(machine.state.alertsMuted)
        machine.handle(EngineInput.Stop(at(3)))
        assertFalse(machine.handle(EngineInput.SetAlertsMuted(false)))
        machine.handle(EngineInput.Reset)
        machine.handle(EngineInput.Prepare(at(4)))
        machine.handle(EngineInput.Start(at(4)))
        assertFalse(machine.state.alertsMuted)
    }

    private fun session(file: Path) = RecordingSession(
        runIds = { RunId("mute-comparison") },
        journal = JournalWriter.create(file)
    ).also { start(it::handle) }

    private fun start(handle: (EngineInput) -> Boolean) {
        handle(
            EngineInput.ConfigureWorkout(
                WorkoutSettings(
                    runSettings = RunSettings(
                        alerts = AlertSettings(
                            hrLowBpm = 120,
                            hrHighBpm = 170,
                            paceFast = Pace(270.0),
                            paceSlow = Pace(330.0),
                            cooldownSeconds = 5
                        )
                    )
                )
            )
        )
        handle(EngineInput.Prepare(at(0)))
        handle(EngineInput.Start(at(0)))
    }

    private fun at(seconds: Int) = Timestamp(seconds.seconds.inWholeNanoseconds, seconds * 1000L)

    private fun hr(seconds: Int, bpm: Int) = EngineInput.SampleReceived(
        HeartRateSample(at(seconds), SourceId.HEALTH_SERVICES, HeartRate(bpm))
    )

    private fun speed(seconds: Int, mps: Double) = EngineInput.SampleReceived(
        SpeedSample(at(seconds), SourceId.HEALTH_SERVICES, Speed(mps))
    )

    private fun sensor(event: SensorEvent) = EngineInput.SensorReceived(event)

    private companion object {
        val STRAP = SourceId.ble("AA:BB:CC:DD:EE:FF")
    }
}
