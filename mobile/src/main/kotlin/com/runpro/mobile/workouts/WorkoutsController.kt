package com.runpro.mobile.workouts

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.runpro.core.model.workout.WorkoutSnippet
import com.runpro.core.sync.PhoneWorkouts
import com.runpro.core.sync.WorkoutImportResult
import com.runpro.mobile.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State and actions of the Workouts tab (#226, ADR 0038). Every disk and Data Layer call runs in order on
 * [WorkoutSyncRunner.dispatcher], never on the main thread. Edits are saved a moment after typing stops, on
 * Save, on leaving the editor and when the activity stops, each save atomic ([PhoneWorkouts]).
 */
@Suppress("TooManyFunctions") // one cohesive screen state holder
internal class WorkoutsController(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var autosave: Job? = null

    /** One open editor. [id] is set by the first save of a new workout, on the worker thread. */
    class Session(id: String?) {
        @Volatile var id: String? = id
    }

    data class Editor(val session: Session, val value: TextFieldValue, val savedText: String) {
        val saved: Boolean get() = value.text == savedText
    }

    enum class WatchFilter {
        ALL,
        ON_WATCH,
        CHANGED,
        NOT_SENT;

        fun matches(item: PhoneWorkouts.Item): Boolean = when (this) {
            ALL -> true
            ON_WATCH -> item.watch == PhoneWorkouts.WatchState.ON_WATCH
            CHANGED -> item.watch == PhoneWorkouts.WatchState.CHANGED
            NOT_SENT -> item.watch == PhoneWorkouts.WatchState.NOT_SENT
        }
    }

    var items by mutableStateOf<List<PhoneWorkouts.Item>>(emptyList())
        private set
    var filter by mutableStateOf(WatchFilter.ALL)
        private set
    var sendingIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var editor by mutableStateOf<Editor?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    /** Ids chosen for delete; null outside multi-select mode. */
    var selection by mutableStateOf<Set<String>?>(null)
        private set
    var confirmingDelete by mutableStateOf(false)
        private set

    private fun workouts(): PhoneWorkouts = WorkoutSyncRunner.workouts(app)

    fun refresh() = background({ workouts().items() }) { items = it }

    /** Adds the workouts of a Share / Open-with intent to the library; a single one opens in the editor. */
    fun import(intent: Intent) {
        flush()
        background({
            val library = workouts()
            val ids = mutableListOf<String>()
            val failures = mutableListOf<String>()
            SharedIntentReader.read(intent, app.contentResolver).forEach { result ->
                val text = result.text
                when {
                    text != null -> ids += library.importText(text.text, text.fallbackName)

                    result is WorkoutImportResult.Parsed ->
                        ids +=
                            library.importWorkout(result.workout)

                    result is WorkoutImportResult.Failed -> failures += app.getString(
                        R.string.workouts_status_import_failed,
                        result.sourceLabel,
                        result.errors.firstOrNull().orEmpty()
                    )
                }
            }
            Triple(ids.distinct(), failures, library.items())
        }) { (ids, failures, loaded) ->
            items = loaded
            selection = null
            editor = null
            ids.singleOrNull()?.let(::open)
            message = (
                listOfNotNull(
                    ids.size.takeIf { it > 0 }?.let {
                        app.resources.getQuantityString(R.plurals.workouts_status_imported, it, it)
                    }
                ) + failures
                ).joinToString("\n")
        }
    }

    fun open(id: String) {
        val item = items.firstOrNull { it.id == id } ?: return
        editor = Editor(Session(id), TextFieldValue(item.text), item.text)
        message = null
    }

    fun newWorkout(template: WorkoutSnippet? = null) {
        val text = template?.text.orEmpty()
        editor = Editor(Session(null), TextFieldValue(text, TextRange(text.length)), savedText = "")
        message = null
        if (template != null) save()
    }

    fun edit(value: TextFieldValue) {
        val current = editor ?: return
        editor = current.copy(value = value)
        if (value.text != current.value.text) {
            autosave?.cancel()
            autosave = scope.launch {
                delay(AUTOSAVE_DELAY_MS)
                save()
            }
        }
    }

    /** Saves the editor text now. A new workout with no text yet is not created. */
    fun save() {
        autosave?.cancel()
        val current = editor ?: return
        val text = current.value.text
        val session = current.session
        if (current.saved || (session.id == null && text.isBlank())) return
        background({ session.id = workouts().save(session.id, text) }) {
            editor?.takeIf { it.session === session }?.let { editor = it.copy(savedText = text) }
        }
    }

    /** Saves any pending edit (activity stops, a share arrives). */
    fun flush() = save()

    fun closeEditor() {
        save()
        editor = null
        refresh()
    }

    fun selectFilter(value: WatchFilter) {
        filter = value
    }

    fun send() {
        save()
        val session = editor?.session ?: return
        sendAsync(trackId = session.id, resolveId = { session.id })
    }

    fun send(id: String) {
        if (id in sendingIds) return
        sendAsync(trackId = id, resolveId = { id })
    }

    private fun sendAsync(trackId: String?, resolveId: () -> String?) {
        if (trackId != null) sendingIds = sendingIds + trackId
        message = app.getString(R.string.workouts_status_sending)
        background(
            work = { resolveId()?.let { id -> workouts().send(id) to workouts().items() } },
            onError = { if (trackId != null) sendingIds = sendingIds - trackId }
        ) { result ->
            if (trackId != null) sendingIds = sendingIds - trackId
            val (outcome, loaded) = result ?: return@background
            items = loaded
            message = sendOutcomeMessage(outcome)
        }
    }

    private fun sendOutcomeMessage(outcome: PhoneWorkouts.SendResult?): String = when (outcome) {
        is PhoneWorkouts.SendResult.Sent ->
            app.getString(R.string.workouts_status_sent_one, outcome.workout.name)

        is PhoneWorkouts.SendResult.Failed ->
            app.getString(
                R.string.workouts_status_send_failed,
                outcome.workout.name,
                outcome.reason
            )

        is PhoneWorkouts.SendResult.Invalid, null -> app.getString(
            R.string.workouts_status_invalid
        )
    }

    fun startSelection(id: String? = null) {
        selection = setOfNotNull(id)
    }

    fun toggleSelected(id: String) {
        val current = selection ?: return
        selection = if (id in current) current - id else current + id
    }

    fun cancelSelection() {
        selection = null
        confirmingDelete = false
    }

    fun askDelete() {
        confirmingDelete = !selection.isNullOrEmpty()
    }

    fun dismissDelete() {
        confirmingDelete = false
    }

    /** Deletes the selected workouts from the watch and the phone (after the confirmation dialog). */
    fun deleteSelected() {
        val ids = selection.orEmpty().toList()
        confirmingDelete = false
        if (ids.isEmpty()) return
        val names = items.associate { it.id to it.name }
        background({ workouts().delete(ids) to workouts().items() }) { (results, loaded) ->
            items = loaded
            val failed = results.filterIsInstance<PhoneWorkouts.DeleteResult.Failed>()
            selection = failed.map { it.id }.toSet().takeIf { it.isNotEmpty() }
            val deleted = results.size - failed.size
            message = (
                listOf(
                    app.resources.getQuantityString(
                        R.plurals.workouts_status_deleted,
                        deleted,
                        deleted
                    )
                ) +
                    failed.map {
                        app.getString(
                            R.string.workouts_status_delete_failed,
                            names[it.id] ?: it.id,
                            it.reason
                        )
                    }
                ).joinToString("\n")
        }
    }

    fun saveState(out: Bundle) {
        val current = editor ?: return
        out.putString(STATE_ID, current.session.id)
        out.putString(STATE_TEXT, current.value.text)
        out.putString(STATE_SAVED, current.savedText)
    }

    fun restoreState(state: Bundle) {
        val text = state.getString(STATE_TEXT) ?: return
        editor =
            Editor(
                Session(state.getString(STATE_ID)),
                TextFieldValue(text),
                state.getString(STATE_SAVED).orEmpty()
            )
    }

    /** The activity is gone: a pending edit is still written, outside the cancelled screen scope. */
    fun close() {
        autosave?.cancel()
        scope.cancel()
        val current = editor ?: return
        val session = current.session
        val text = current.value.text
        if (current.saved || (session.id == null && text.isBlank())) return
        CoroutineScope(WorkoutSyncRunner.dispatcher).launch {
            session.id =
                workouts().save(session.id, text)
        }
    }

    private fun <T> background(work: () -> T, onError: () -> Unit = {}, onDone: (T) -> Unit) {
        scope.launch {
            @Suppress("TooGenericExceptionCaught")
            val result = try {
                Result.success(withContext(WorkoutSyncRunner.dispatcher) { work() })
            } catch (e: Exception) {
                Result.failure(e)
            }
            result.fold(onDone) { error ->
                onError()
                message = app.getString(R.string.workouts_status_error, error.javaClass.simpleName)
            }
        }
    }

    private companion object {
        const val AUTOSAVE_DELAY_MS = 800L
        const val STATE_ID = "workoutEditorId"
        const val STATE_TEXT = "workoutEditorText"
        const val STATE_SAVED = "workoutEditorSaved"
    }
}
