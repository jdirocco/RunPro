package com.runpro.wear

import android.app.Application
import android.os.Vibrator
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.model.AlertSettings
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.IntervalTarget
import com.runpro.core.model.IntervalWorkout
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.migrateLegacyWorkout
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.model.workout.toStructuredWorkout
import com.runpro.core.recording.AlertKind
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.core.recording.RunAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class WorkoutFeedbackTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vibrator = app.getSystemService(Vibrator::class.java)
    private val feedback = WorkoutFeedback(app)

    @Test
    fun `countdown vibrates once per second and stage change has a longer pattern`() {
        val machine = running()
        feedback.update(machine.state)
        machine.handle(EngineInput.Tick(at(7)))
        feedback.update(machine.state)
        assertTrue(shadowOf(vibrator).isVibrating)
        vibrator.cancel()
        feedback.update(machine.state)
        assertFalse(shadowOf(vibrator).isVibrating)
        machine.handle(EngineInput.Tick(at(10)))
        feedback.update(machine.state)
        assertTrue(shadowOf(vibrator).isVibrating)
        assertTrue(shadowOf(vibrator).pattern.contentEquals(longArrayOf(0, 200, 100, 200)))
    }

    @Test
    fun `distance steps count down the last 45 metres once per 15 metres`() {
        val machine = RecordingStateMachine().also {
            it.handle(
                EngineInput.ConfigureWorkout(
                    WorkoutSettings(
                        structuredWorkout = StructuredWorkout(
                            "d",
                            "Distance",
                            listOf(WorkoutStep(end = StepEnd.Distance(100.0)))
                        )
                    )
                )
            )
            it.handle(EngineInput.Prepare(at(0)))
            it.handle(EngineInput.Start(at(0)))
        }
        val pulses = listOf(0.0, 50.0, 56.0, 60.0, 71.0, 86.0).mapIndexed { second, meters ->
            machine.handle(
                EngineInput.SampleReceived(
                    DistanceSample(at(second), SourceId.HEALTH_SERVICES, Distance(meters))
                )
            )
            feedback.update(machine.state)
            shadowOf(vibrator).isVibrating.also { vibrator.cancel() }
        }
        // 50 m left: none; 44 m: 3; 40 m: still 3; 29 m: 2; 14 m: 1.
        assertEquals(listOf(false, false, true, false, true, true), pulses)
    }

    @Test
    fun `paused countdown and binding to an existing lap produce no vibration`() {
        val machine = running()
        machine.handle(EngineInput.Tick(at(10)))
        feedback.update(machine.state)
        assertFalse(shadowOf(vibrator).isVibrating)
        machine.handle(EngineInput.Pause(at(17)))
        feedback.update(machine.state)
        assertFalse(shadowOf(vibrator).isVibrating)
    }

    @Test
    fun `pre-run preferences retain mixed targets and reject invalid saved values`() {
        val settings = WorkoutSettings(
            workout = IntervalWorkout(
                null,
                3,
                IntervalTarget(meters = 400.0),
                IntervalTarget(seconds = 60),
                null
            )
        )
        WorkoutPreferences.save(app, settings)
        // Saved legacy interval settings load as the equivalent structured workout (#152).
        assertEquals(settings.migrateLegacyWorkout(), WorkoutPreferences.load(app))
        assertEquals(
            settings.workout!!.toStructuredWorkout(),
            WorkoutPreferences.load(app).structuredWorkout
        )
        app.getSharedPreferences("workout", 0).edit().putString("settings", "{}").commit()
        assertEquals(WorkoutSettings(), WorkoutPreferences.load(app))
        app.getSharedPreferences("workout", 0).edit()
            .putString("settings", "{\"autoLapMeters\":-1}").commit()
        assertEquals(WorkoutSettings(), WorkoutPreferences.load(app))
    }

    @Test
    fun `muted run suppresses alert vibrations and popups without suppressing workout cues`() {
        val machine = running()
        feedback.update(machine.state)
        machine.handle(EngineInput.SetAlertsMuted(true))
        machine.handle(
            EngineInput.SensorReceived(
                com.runpro.core.model.SensorEvent.GpsAcquired(at(1), SourceId.HEALTH_SERVICES)
            )
        )
        machine.handle(
            EngineInput.SensorReceived(
                com.runpro.core.model.SensorEvent.GpsLost(at(2), SourceId.HEALTH_SERVICES)
            )
        )
        feedback.update(machine.state)
        assertFalse(shadowOf(vibrator).isVibrating)
        assertEquals(null, alertToShow(machine.state))
        machine.handle(EngineInput.SetAlertsMuted(false))
        feedback.update(machine.state)
        assertFalse(shadowOf(vibrator).isVibrating)
        assertEquals(null, alertToShow(machine.state))
        machine.handle(EngineInput.SetAlertsMuted(true))
        machine.handle(EngineInput.Tick(at(7)))
        feedback.update(machine.state)
        assertTrue(shadowOf(vibrator).isVibrating) // Workout countdown remains useful.
    }

    @Test
    fun `every alert kind has a distinct vibration pattern and vibrates once when running`() {
        val waveforms = AlertKind.entries.map { AlertFeedback.waveform(it).toList() }
        assertEquals(AlertKind.entries.size, waveforms.toSet().size)
        assertFalse(waveforms.contains(listOf(0L, 200L, 100L, 200L)))

        val machine = RecordingStateMachine().apply {
            handle(
                EngineInput.ConfigureWorkout(
                    WorkoutSettings(
                        runSettings = RunSettings(alerts = AlertSettings(hrHighBpm = 170))
                    )
                )
            )
            handle(EngineInput.Prepare(at(0)))
            handle(EngineInput.Start(at(0)))
        }
        feedback.update(machine.state)
        assertFalse(shadowOf(vibrator).isVibrating)

        machine.handle(
            EngineInput.SampleReceived(
                HeartRateSample(at(1), SourceId.HEALTH_SERVICES, HeartRate(180))
            )
        )
        feedback.update(machine.state)
        assertTrue(shadowOf(vibrator).isVibrating)
        assertTrue(
            shadowOf(vibrator).pattern.contentEquals(AlertFeedback.waveform(AlertKind.HR_HIGH))
        )

        // Repeated snapshot with the same alert does not re-vibrate.
        vibrator.cancel()
        feedback.update(machine.state)
        assertFalse(shadowOf(vibrator).isVibrating)

        // A fresh feedback instance binding to an in-progress run does not vibrate for old alerts.
        val rebound = WorkoutFeedback(app)
        rebound.update(machine.state)
        assertFalse(shadowOf(vibrator).isVibrating)

        // Alert while paused does not vibrate.
        val pausedState = machine.state.copy(
            phase = com.runpro.core.recording.RunPhase.PAUSED,
            alerts = machine.state.alerts + RunAlert(99L, at(2), AlertKind.GPS_LOST)
        )
        feedback.update(pausedState)
        assertFalse(shadowOf(vibrator).isVibrating)
    }

    private fun running() = RecordingStateMachine().also {
        it.handle(
            EngineInput.ConfigureWorkout(
                WorkoutSettings(
                    workout = IntervalWorkout(
                        null,
                        2,
                        IntervalTarget(seconds = 10),
                        IntervalTarget(seconds = 10),
                        null
                    )
                )
            )
        )
        it.handle(EngineInput.Prepare(at(0)))
        it.handle(EngineInput.Start(at(0)))
    }

    private fun at(seconds: Int) = Timestamp(seconds * 1_000_000_000L, seconds * 1000L)
}
