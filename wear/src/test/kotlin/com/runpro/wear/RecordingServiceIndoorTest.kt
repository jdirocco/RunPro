package com.runpro.wear

import android.Manifest
import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.exercise.ExerciseCapabilities
import com.runpro.core.recording.exercise.ExerciseController
import com.runpro.core.recording.exercise.ExerciseData
import com.runpro.core.recording.exercise.ExerciseInspection
import com.runpro.core.recording.exercise.ExerciseKind
import com.runpro.core.recording.exercise.ExerciseOwnership
import com.runpro.core.recording.exercise.ExercisePlan
import com.runpro.core.recording.exercise.ExercisePort
import com.runpro.core.recording.exercise.ExercisePortListener
import com.runpro.core.recording.exercise.Readiness
import com.runpro.core.recording.location.FusedLocationController
import com.runpro.core.recording.location.LocationPort
import com.runpro.core.recording.location.LocationReceiver
import com.runpro.core.recording.service.ServiceCommand
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Indoor runs (#218, ADR 0037): the warm-up toggle reaches the engine through [ServiceCommand.CONFIGURE]; an
 * indoor run starts Health Services as a treadmill without GPS, never requests fused location, and keeps its
 * mode for the whole run (R1, R2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingServiceIndoorTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val location = FakeLocation()
    private val exercise = FakeExercise()
    private var controller: ServiceController<RecordingService>? = null
    private lateinit var binder: RecordingService.LocalBinder
    private lateinit var service: RecordingService

    @Before
    fun create() {
        clearRecoveryFiles(app)
        shadowOf(app).grantPermissions(
            Manifest.permission.ACTIVITY_RECOGNITION,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BODY_SENSORS
        )
        val controller = Robolectric.buildService(RecordingService::class.java)
        this.controller = controller
        service = controller.get()
        service.createLocation = { _ -> FusedLocationController(location, { true }, ::now) }
        service.createExercise = {
            ExerciseController(exercise, { AndroidPermissions.granted(app) }, ::now)
        }
        controller.create()
        binder = service.onBind(null) as RecordingService.LocalBinder
    }

    @After
    fun destroy() {
        controller?.destroy()
        clearRecoveryFiles(app)
    }

    @Test
    fun `the warm-up toggle switches GPS off and on, and the run starts as a treadmill`() {
        select(RunMode.INDOOR)
        command(ServiceCommand.PREPARE)
        await("indoor warm-up") {
            binder.state.value.phase == RunPhase.PREPARING &&
                exercise.prepared.lastOrNull()?.kind == ExerciseKind.RUNNING_TREADMILL
        }
        assertTrue(location.receivers.isEmpty())
        assertEquals(Readiness.NOT_REQUESTED, binder.exercise.value.gps)

        select(RunMode.OUTDOOR)
        command(ServiceCommand.CONFIGURE)
        await("outdoor warm-up") {
            location.receivers.size == 1 &&
                exercise.prepared.lastOrNull()?.kind == ExerciseKind.RUNNING &&
                binder.state.value.workoutSettings.runSettings.runMode == RunMode.OUTDOOR
        }
        assertTrue(exercise.prepared.last().gpsEnabled)

        select(RunMode.INDOOR)
        command(ServiceCommand.CONFIGURE)
        await("back to indoor") {
            location.removals.get() == 1 &&
                exercise.prepared.lastOrNull()?.kind == ExerciseKind.RUNNING_TREADMILL
        }

        command(ServiceCommand.START)
        await("running indoors") {
            binder.state.value.phase == RunPhase.RUNNING && exercise.started.isNotEmpty()
        }
        val started = exercise.started.single()
        assertEquals(ExerciseKind.RUNNING_TREADMILL, started.kind)
        assertFalse(started.gpsEnabled)
        assertFalse(ExerciseData.LOCATION in started.dataTypes)
        assertEquals(RunMode.INDOOR, binder.state.value.workoutSettings.runSettings.runMode)
        assertEquals(1, location.receivers.size)
    }

    @Test
    fun `a recording indoor run keeps its mode when the saved default changes`() {
        select(RunMode.INDOOR)
        command(ServiceCommand.START)
        await("running") { binder.state.value.phase == RunPhase.RUNNING }

        select(RunMode.OUTDOOR)
        command(ServiceCommand.CONFIGURE)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        Thread.sleep(100)
        ShadowLooper.idleMainLooper()

        assertEquals(RunMode.INDOOR, binder.state.value.workoutSettings.runSettings.runMode)
        assertTrue(location.receivers.isEmpty())
        assertEquals(1, exercise.started.size)
        assertEquals(RunPhase.RUNNING, binder.state.value.phase)
    }

    @Test
    fun `an outdoor run is unchanged`() {
        select(RunMode.OUTDOOR)
        command(ServiceCommand.START)
        await("running outdoors") {
            binder.state.value.phase == RunPhase.RUNNING && exercise.started.isNotEmpty()
        }
        assertEquals(ExerciseKind.RUNNING, exercise.started.single().kind)
        assertTrue(exercise.started.single().gpsEnabled)
        await("fused location requested") { location.receivers.size == 1 }
    }

    private fun select(mode: RunMode) = WorkoutPreferences.save(
        app,
        WorkoutSettings(runSettings = RunSettings(runMode = mode))
    )

    private fun command(command: ServiceCommand) {
        service.onStartCommand(RecordingService.intent(app, command), 0, 1)
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue("$what: ${binder.state.value.phase} ${exercise.prepared}", condition())
    }

    private class FakeLocation : LocationPort {
        val receivers = CopyOnWriteArrayList<LocationReceiver>()
        val removals = AtomicInteger()

        override fun request(receiver: LocationReceiver) {
            receivers += receiver
        }

        override fun remove() {
            removals.incrementAndGet()
        }
    }

    private class FakeExercise : ExercisePort {
        val prepared = CopyOnWriteArrayList<ExercisePlan>()
        val started = CopyOnWriteArrayList<ExercisePlan>()

        override fun inspect(done: (Result<ExerciseInspection>) -> Unit) = done(
            Result.success(
                ExerciseInspection(
                    ExerciseCapabilities(
                        runningSupported = true,
                        supported = ExerciseData.entries.toSet(),
                        treadmillSupported = true,
                        treadmillData = ExerciseData.entries.toSet()
                    ),
                    ExerciseOwnership.NONE
                )
            )
        )

        override fun setListener(listener: ExercisePortListener) = Unit

        override fun clearListener() = Unit

        override fun prepare(plan: ExercisePlan, done: (Result<Unit>) -> Unit) {
            prepared += plan
            done(Result.success(Unit))
        }

        override fun start(plan: ExercisePlan, done: (Result<Unit>) -> Unit) {
            started += plan
            done(Result.success(Unit))
        }

        override fun pause(done: (Result<Unit>) -> Unit) = done(Result.success(Unit))

        override fun resume(done: (Result<Unit>) -> Unit) = done(Result.success(Unit))

        override fun end(done: (Result<Unit>) -> Unit) = done(Result.success(Unit))
    }

    private companion object {
        fun now() = Timestamp(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())
    }
}
