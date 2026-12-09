package com.runpro.core.recording.exercise

import com.runpro.core.model.RunMode
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.service.RunPermission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Indoor runs (#218, ADR 0037): the exercise follows the run mode chosen in the warm-up. */
class ExerciseControllerIndoorTest {
    private val port = FakeExercisePort().apply {
        capabilities = ExerciseCapabilities(
            runningSupported = true,
            supported = ExerciseData.entries.toSet(),
            treadmillSupported = true,
            treadmillData =
                ExerciseData.entries.toSet() - ExerciseData.LOCATION - ExerciseData.ELEVATION
        )
    }
    private val controller = ExerciseController(
        port = port,
        grantedPermissions = { RunPermission.entries.toSet() },
        clock = { Timestamp(1, 1) }
    )

    @Test
    fun `an indoor warm-up and start use the treadmill type without GPS`() {
        controller.follow(RunPhase.PREPARING, RunMode.INDOOR)

        assertEquals(ExerciseKind.RUNNING_TREADMILL, port.preparedPlan?.kind)
        assertEquals(setOf(ExerciseData.HEART_RATE), port.preparedPlan?.warmUpTypes)
        // No GPS chip to wait for: the warm-up is not held back by a fix that will never come.
        assertEquals(Readiness.NOT_REQUESTED, controller.status.value.gps)
        assertTrue(controller.status.value.missing.isEmpty())

        controller.follow(RunPhase.RUNNING, RunMode.INDOOR)

        val started = port.startedPlan!!
        assertEquals(ExerciseKind.RUNNING_TREADMILL, started.kind)
        assertFalse(started.gpsEnabled)
        assertFalse(ExerciseData.LOCATION in started.dataTypes)
        assertEquals(ExercisePhase.ACTIVE, controller.status.value.phase)
    }

    @Test
    fun `switching to indoor during the warm-up warms up again without GPS`() {
        controller.follow(RunPhase.PREPARING, RunMode.OUTDOOR)
        assertEquals(
            setOf(ExerciseData.HEART_RATE, ExerciseData.LOCATION),
            port.preparedPlan?.warmUpTypes
        )

        controller.follow(RunPhase.PREPARING, RunMode.INDOOR)

        assertEquals(listOf("inspect", "prepare", "setListener", "prepare"), port.calls)
        assertEquals(ExerciseKind.RUNNING_TREADMILL, port.preparedPlan?.kind)
        assertEquals(Readiness.NOT_REQUESTED, controller.status.value.gps)

        controller.follow(RunPhase.PREPARING, RunMode.OUTDOOR)

        assertEquals(ExerciseKind.RUNNING, port.preparedPlan?.kind)
        assertEquals(Readiness.WAITING, controller.status.value.gps)
        controller.follow(RunPhase.RUNNING, RunMode.OUTDOOR)
        assertTrue(port.startedPlan!!.gpsEnabled)
    }

    @Test
    fun `a toggle published together with the start starts in the new mode`() {
        controller.follow(RunPhase.PREPARING, RunMode.OUTDOOR)

        controller.follow(RunPhase.RUNNING, RunMode.INDOOR)

        assertEquals(ExerciseKind.RUNNING_TREADMILL, port.startedPlan?.kind)
        assertFalse(port.startedPlan!!.gpsEnabled)
    }

    @Test
    fun `the same mode again sends nothing`() {
        controller.follow(RunPhase.PREPARING, RunMode.INDOOR)
        controller.follow(RunPhase.PREPARING, RunMode.INDOOR)

        assertEquals(listOf("inspect", "prepare", "setListener"), port.calls)
    }

    @Test
    fun `a mode change while the warm-up request is in flight warms up again once it completes`() {
        port.autoComplete = false
        controller.follow(RunPhase.PREPARING, RunMode.OUTDOOR)
        port.completeNext() // inspect

        controller.follow(RunPhase.PREPARING, RunMode.INDOOR)
        port.completeNext() // the outdoor prepare
        assertEquals(listOf("inspect", "prepare", "setListener", "prepare"), port.calls)
        port.completeNext()

        assertEquals(ExerciseKind.RUNNING_TREADMILL, port.preparedPlan?.kind)
        assertTrue(port.pending.isEmpty())
    }

    @Test
    fun `a refused second warm-up keeps the first and the run starts in the chosen mode`() {
        controller.follow(RunPhase.PREPARING, RunMode.OUTDOOR)
        port.failNext = IllegalStateException("already prepared")

        controller.follow(RunPhase.PREPARING, RunMode.INDOOR)

        assertEquals(ExercisePhase.WARMING_UP, controller.status.value.phase)
        assertNull(controller.status.value.error)
        controller.follow(RunPhase.RUNNING, RunMode.INDOOR)
        assertEquals(ExerciseKind.RUNNING_TREADMILL, port.startedPlan?.kind)
        assertFalse(port.startedPlan!!.gpsEnabled)
        assertEquals(ExercisePhase.ACTIVE, controller.status.value.phase)
    }

    @Test
    fun `the mode cannot change once the exercise records`() {
        controller.follow(RunPhase.PREPARING, RunMode.INDOOR)
        controller.follow(RunPhase.RUNNING, RunMode.INDOOR)
        val calls = port.calls.toList()

        controller.follow(RunPhase.RUNNING, RunMode.OUTDOOR)

        assertEquals(calls, port.calls)
        assertEquals(Readiness.NOT_REQUESTED, controller.status.value.gps)
    }

    @Test
    fun `without the treadmill type an indoor run falls back to RUNNING without GPS`() {
        port.capabilities = ExerciseCapabilities(true, ExerciseData.entries.toSet())

        controller.follow(RunPhase.PREPARING, RunMode.INDOOR)
        controller.follow(RunPhase.RUNNING, RunMode.INDOOR)

        assertEquals(ExerciseKind.RUNNING, port.startedPlan?.kind)
        assertFalse(port.startedPlan!!.gpsEnabled)
    }

    @Test
    fun `an indoor run without location permission still records`() {
        val noLocation = ExerciseController(
            port = port,
            grantedPermissions = { RunPermission.entries.toSet() - RunPermission.LOCATION },
            clock = { Timestamp(1, 1) }
        )

        noLocation.follow(RunPhase.PREPARING, RunMode.INDOOR)

        assertTrue(noLocation.status.value.missing.isEmpty())
        assertTrue(port.preparedPlan!!.usable)
    }
}
