package com.runpro.core.recording.exercise

import com.runpro.core.model.Timestamp
import com.runpro.core.recording.RunPhase
import kotlin.test.Test
import kotlin.test.assertEquals

class RecoveredExerciseTest {
    @Test
    fun `save finishes only our surviving exercise without starting or registering sensors`() {
        ExerciseOwnership.entries.forEach { ownership ->
            val port = FakeExercisePort().also { it.ownership = ownership }
            val controller = ExerciseController(port, { emptySet() }, { Timestamp(0, 0) })
            controller.finishRecoveredExercise()
            controller.finishRecoveredExercise()
            assertEquals(
                if (ownership ==
                    ExerciseOwnership.OURS
                ) {
                    listOf("inspect", "end")
                } else {
                    listOf("inspect")
                },
                port.calls
            )
        }
    }

    @Test
    fun `recovery cleanup never ends a live recording`() {
        val port = FakeExercisePort()
        val controller = ExerciseController(
            port,
            { com.runpro.core.recording.service.RunPermission.entries.toSet() },
            { Timestamp(0, 0) }
        )
        controller.follow(RunPhase.RUNNING)
        controller.finishRecoveredExercise()
        assertEquals(listOf("inspect", "start", "setListener"), port.calls)
    }

    @Test
    fun `failed cleanup inspection is not retried and cannot end another exercise`() {
        val port = FakeExercisePort().also { it.failNext = IllegalStateException("unavailable") }
        val controller = ExerciseController(port, { emptySet() }, { Timestamp(0, 0) })
        controller.finishRecoveredExercise()
        controller.finishRecoveredExercise()
        assertEquals(listOf("inspect"), port.calls)
        assertEquals("unavailable", controller.status.value.error)
    }
}
