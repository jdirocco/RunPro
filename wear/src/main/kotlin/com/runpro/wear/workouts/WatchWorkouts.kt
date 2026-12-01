package com.runpro.wear.workouts

import android.content.Context
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.sync.WorkoutLibrary
import com.runpro.wear.sync.WatchStorage
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the workout list and preview show. */
data class WorkoutLibraryState(
    val loading: Boolean = true,
    val workouts: List<StructuredWorkout> = emptyList(),
    val skipped: List<WorkoutLibrary.Skipped> = emptyList()
)

/**
 * The watch's workout library (#153) on its own worker thread, never the main or recording thread (R6).
 * Runs never read it: the selected workout is copied into the run settings and journaled at the start.
 */
class WatchWorkouts(
    private val library: WorkoutLibrary,
    private val executor: Executor,
    private val onClose: () -> Unit = {}
) : AutoCloseable {
    private val _state = MutableStateFlow(WorkoutLibraryState())
    val state: StateFlow<WorkoutLibraryState> = _state

    fun refresh() = executor.execute(::reload)

    /** Moves the pre-library interval workout into the library the first time (once per install). */
    fun migrate(legacy: StructuredWorkout?) = executor.execute {
        try {
            library.migrateOnce(legacy)
        } catch (_: IOException) {
            // Storage full or failing: the next app start tries again (no marker was written).
        }
        reload()
    }

    fun delete(id: String) = executor.execute {
        try {
            library.delete(id)
        } catch (_: IOException) {
            // The workout stays listed; the runner can try again.
        }
        reload()
    }

    private fun reload() {
        _state.value = try {
            library.load().let { WorkoutLibraryState(false, it.workouts, it.skipped) }
        } catch (e: IOException) {
            val reason = WorkoutLibrary.Skipped("workouts/", "unreadable: ${e.message}")
            WorkoutLibraryState(false, skipped = listOf(reason))
        }
    }

    override fun close() = onClose()

    companion object {
        fun forContext(context: Context): WatchWorkouts {
            val worker = Executors.newSingleThreadExecutor { task ->
                Thread(task, "runpro-workouts").apply { isDaemon = true }
            }
            return WatchWorkouts(
                WorkoutLibrary(WatchStorage.workouts(context.applicationContext).toPath()),
                worker,
                onClose = worker::shutdown
            )
        }
    }
}
