package com.runpro.wear.workouts

import android.util.Log
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import com.runpro.core.sync.WorkoutLibrary
import com.runpro.core.sync.WorkoutSyncInbox
import com.runpro.wear.sync.WatchStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Notifies watch UI observers (such as [WatchWorkouts] in `MainActivity`) when the phone syncs or
 * deletes a workout through [WorkoutSyncListenerService] (#154).
 */
object WatchWorkoutSync {
    private val _revision = MutableStateFlow(0L)

    /** Increments whenever a synced workout is added, updated or removed from the watch library. */
    val revision: StateFlow<Long> = _revision

    internal fun notifyChanged() {
        _revision.value += 1
    }
}

/**
 * Receives structured workouts pushed by the phone over `DataClient` at `/runpro/workouts/<id>`
 * (#154, ADR 0010) and writes or deletes them in the watch's [WorkoutLibrary] (#153) using the same
 * atomic rules. Play services invokes [onDataChanged] on its own background thread (R6), and runs
 * in progress keep an immutable journaled workout snapshot so this service never touches an active
 * run (R2).
 */
class WorkoutSyncListenerService : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        val library = WorkoutLibrary(WatchStorage.workouts(applicationContext).toPath())
        if (applyDataEvents(dataEvents, library)) {
            WatchWorkoutSync.notifyChanged()
        }
    }

    internal companion object {
        private const val TAG = "WorkoutSync"

        /** Processes [events] into [library]; returns true when the stored workout list changed. */
        fun applyDataEvents(events: Iterable<DataEvent>, library: WorkoutLibrary): Boolean {
            val inbox = WorkoutSyncInbox(library)
            var changed = false
            for (event in events) {
                if (applyOne(event, inbox)) changed = true
            }
            return changed
        }

        private fun applyOne(event: DataEvent, inbox: WorkoutSyncInbox): Boolean {
            val item = event.dataItem
            val path = item.uri.path
            val outcome = if (path == null) {
                null
            } else {
                when (event.type) {
                    DataEvent.TYPE_CHANGED -> inbox.applyChanged(path, item.data)
                    DataEvent.TYPE_DELETED -> inbox.applyDeleted(path)
                    else -> null
                }
            } ?: return false
            logOutcome(path!!, outcome)
            return outcome is WorkoutSyncInbox.Outcome.Saved ||
                (outcome is WorkoutSyncInbox.Outcome.Deleted && outcome.existed)
        }

        private fun logOutcome(path: String, outcome: WorkoutSyncInbox.Outcome) {
            when (outcome) {
                is WorkoutSyncInbox.Outcome.Saved ->
                    Log.i(TAG, "saved workout ${outcome.workout.id} from $path")

                is WorkoutSyncInbox.Outcome.Deleted ->
                    Log.i(TAG, "deleted workout ${outcome.id} (existed=${outcome.existed})")

                is WorkoutSyncInbox.Outcome.Rejected ->
                    Log.w(TAG, "rejected workout at $path: ${outcome.reason}")

                is WorkoutSyncInbox.Outcome.Failed ->
                    Log.w(TAG, "failed to store workout at $path: ${outcome.reason}")

                is WorkoutSyncInbox.Outcome.Ignored -> Unit
            }
        }
    }
}
