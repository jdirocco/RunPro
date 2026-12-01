package com.runpro.wear.workouts

import com.runpro.core.model.IntervalTarget
import com.runpro.core.model.IntervalWorkout
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.migrateLegacyWorkout
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.core.sync.WorkoutLibrary
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watch library holder (#153): legacy migration, delete, and isolation from a run in progress. */
class WatchWorkoutsTest {
    private val dir = Files.createTempDirectory("workouts")
    private val library = WorkoutLibrary(dir)
    private val workouts = WatchWorkouts(library, Runnable::run)

    /** Interval settings saved before #152, as `WorkoutPreferences.load` migrates them. */
    private val legacy: StructuredWorkout = WorkoutSettings(
        workout = IntervalWorkout(
            warmUp = IntervalTarget(seconds = 600),
            repetitions = 6,
            work = IntervalTarget(seconds = 180),
            recovery = IntervalTarget(seconds = 120)
        )
    ).migrateLegacyWorkout().structuredWorkout!!

    @Test
    fun `the saved interval workout becomes a library entry once`() {
        workouts.migrate(legacy)
        assertEquals(listOf(legacy), workouts.state.value.workouts)
        assertFalse(workouts.state.value.loading)

        workouts.delete(legacy.id)
        assertEquals(emptyList<StructuredWorkout>(), workouts.state.value.workouts)

        // The next app start finds the selection still saved: it must not come back.
        WatchWorkouts(WorkoutLibrary(dir), Runnable::run).migrate(legacy)
        assertEquals(emptyList<StructuredWorkout>(), library.load().workouts)
    }

    @Test
    fun `unreadable files are listed as skipped`() {
        Files.writeString(dir.resolve("broken.json"), "{")
        workouts.refresh()

        assertEquals(listOf("broken.json"), workouts.state.value.skipped.map { it.file })
    }

    @Test
    fun `deleting the running workout from the library does not change the run`() {
        library.save(legacy)
        val machine = RecordingStateMachine()
        machine.handle(EngineInput.ConfigureWorkout(WorkoutSettings(structuredWorkout = legacy)))
        machine.handle(EngineInput.Prepare(Timestamp(0, 0)))
        machine.handle(EngineInput.Start(Timestamp(0, 0)))

        workouts.delete(legacy.id)
        // The service would load the (now free run) preferences again: refused once the run started.
        val accepted = machine.handle(EngineInput.ConfigureWorkout(WorkoutSettings()))

        assertFalse(accepted)
        assertEquals(legacy, machine.state.workoutSettings.structuredWorkout)
        assertEquals(legacy.name, machine.state.workout?.workoutName)
        assertTrue(workouts.state.value.workouts.isEmpty())
    }
}
