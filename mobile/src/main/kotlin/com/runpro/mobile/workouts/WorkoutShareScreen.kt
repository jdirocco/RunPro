package com.runpro.mobile.workouts

import android.content.Intent
import android.graphics.Typeface
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.sync.PhoneWorkoutSender
import com.runpro.core.sync.WorkoutImportResult
import com.runpro.core.sync.WorkoutSummaryFormatter
import com.runpro.mobile.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Existing workouts flow hosted in the phone shell; I/O stays on its bounded worker. */
internal class WorkoutShareScreen(private val host: ComponentActivity) {
    private val context = ContextThemeWrapper(host, host.theme)
    val view: View = LayoutInflater.from(
        context
    ).inflate(R.layout.activity_workout_share, FrameLayout(context), false)

    private fun getString(id: Int, vararg args: Any?): String = context.getString(id, *args)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val hintText: TextView
    private val incomingSection: LinearLayout
    private val incomingList: LinearLayout
    private val sendButton: Button
    private val statusText: TextView
    private val sentList: LinearLayout

    private var readyToSend: List<StructuredWorkout> = emptyList()

    private data class LoadedState(
        val hasIncoming: Boolean,
        val incoming: List<WorkoutImportResult>,
        val sent: List<StructuredWorkout>
    )

    init {
        hintText = view.findViewById(R.id.workouts_hint)
        incomingSection = view.findViewById(R.id.workouts_incoming_section)
        incomingList = view.findViewById(R.id.workouts_incoming_list)
        sendButton = view.findViewById(R.id.workouts_send_button)
        statusText = view.findViewById(R.id.workouts_status)
        sentList = view.findViewById(R.id.workouts_sent_list)

        sendButton.setOnClickListener { sendPending() }
    }

    fun close() {
        scope.cancel()
    }

    fun loadIntent(incomingIntent: Intent?) {
        statusText.text = ""
        val isIncoming = SharedIntentReader.isShareOrView(incomingIntent)
        sendButton.isEnabled = false
        runInBackground({
            val parsed = if (isIncoming) {
                SharedIntentReader.read(incomingIntent, host.contentResolver)
            } else {
                emptyList()
            }
            LoadedState(
                hasIncoming = isIncoming,
                incoming = parsed,
                sent = WorkoutSyncRunner.sender(host).sentWorkouts()
            )
        }) { state ->
            renderIncoming(state.hasIncoming, state.incoming)
            renderSent(state.sent)
        }
    }

    private fun sendPending() {
        val toSend = readyToSend
        if (toSend.isEmpty()) return
        sendButton.isEnabled = false
        statusText.text = getString(R.string.workouts_status_sending)
        runInBackground({ WorkoutSyncRunner.sender(host).sendAll(toSend) }) { outcomes ->
            statusText.text = formatSendOutcomes(outcomes)
            sendButton.isEnabled = readyToSend.isNotEmpty()
            runInBackground({ WorkoutSyncRunner.sender(host).sentWorkouts() }, ::renderSent)
        }
    }

    private fun deleteSent(workout: StructuredWorkout) {
        statusText.text = getString(R.string.workouts_status_deleting, workout.name)
        runInBackground({
            WorkoutSyncRunner.sender(host).deleteFromWatch(workout.id)
        }) { outcome ->
            statusText.text = when (outcome) {
                is PhoneWorkoutSender.DeleteOutcome.Deleted ->
                    getString(R.string.workouts_status_deleted, workout.name)

                is PhoneWorkoutSender.DeleteOutcome.Failed ->
                    getString(R.string.workouts_status_delete_failed, workout.name, outcome.reason)
            }
            runInBackground({ WorkoutSyncRunner.sender(host).sentWorkouts() }, ::renderSent)
        }
    }

    private fun renderIncoming(hasIncoming: Boolean, results: List<WorkoutImportResult>) {
        incomingList.removeAllViews()
        readyToSend = results.filterIsInstance<WorkoutImportResult.Parsed>().map { it.workout }
        hintText.visibility = if (hasIncoming) View.GONE else View.VISIBLE
        incomingSection.visibility = if (hasIncoming) View.VISIBLE else View.GONE
        sendButton.isEnabled = readyToSend.isNotEmpty()
        for (result in results) {
            when (result) {
                is WorkoutImportResult.Parsed -> addPreviewBlock(
                    title = result.workout.name,
                    subtitle = WorkoutSummaryFormatter.formatTotals(result.workout),
                    lines = WorkoutSummaryFormatter.formatExpandedSteps(result.workout)
                )

                is WorkoutImportResult.Failed -> addPreviewBlock(
                    title = getString(R.string.workouts_parse_failed_title, result.sourceLabel),
                    subtitle = null,
                    lines = result.errors
                )
            }
        }
    }

    private fun addPreviewBlock(title: String, subtitle: String?, lines: List<String>) {
        incomingList.addView(
            TextView(context).apply {
                text = title
                setTypeface(null, Typeface.BOLD)
            }
        )
        if (subtitle != null) {
            incomingList.addView(TextView(context).apply { text = subtitle })
        }
        for (line in lines) {
            incomingList.addView(
                TextView(context).apply {
                    text = line
                    setPadding(STEP_INDENT_PX, STEP_TOP_PX, 0, 0)
                }
            )
        }
    }

    private fun renderSent(workouts: List<StructuredWorkout>) {
        sentList.removeAllViews()
        if (workouts.isEmpty()) {
            sentList.addView(TextView(context).apply { setText(R.string.workouts_sent_empty) })
            return
        }
        for (workout in workouts) {
            sentList.addView(
                TextView(context).apply {
                    text = getString(
                        R.string.workouts_sent_item,
                        workout.name,
                        WorkoutSummaryFormatter.formatTotals(workout)
                    )
                }
            )
            sentList.addView(
                Button(context).apply {
                    setText(R.string.workouts_delete_from_watch)
                    contentDescription =
                        getString(R.string.workouts_delete_from_watch_for, workout.name)
                    setOnClickListener { deleteSent(workout) }
                }
            )
        }
    }

    private fun formatSendOutcomes(outcomes: List<PhoneWorkoutSender.SendOutcome>): String {
        val sent = outcomes.filterIsInstance<PhoneWorkoutSender.SendOutcome.Sent>()
        val failed = outcomes.filterIsInstance<PhoneWorkoutSender.SendOutcome.Failed>()
        return when {
            failed.isEmpty() && sent.size == 1 ->
                getString(R.string.workouts_status_sent_one, sent.single().workout.name)

            failed.isEmpty() ->
                context.resources.getQuantityString(
                    R.plurals.workouts_status_sent_many,
                    sent.size,
                    sent.size
                )

            sent.isEmpty() ->
                getString(
                    R.string.workouts_status_send_failed,
                    failed.first().workout.name,
                    failed.first().reason
                )

            else -> context.resources.getQuantityString(
                R.plurals.workouts_status_send_partial,
                sent.size,
                sent.size,
                failed.size
            )
        }
    }

    private fun <T> runInBackground(work: () -> T, onDone: (T) -> Unit) {
        scope.launch {
            @Suppress("TooGenericExceptionCaught")
            val result = try {
                Result.success(withContext(WorkoutSyncRunner.dispatcher) { work() })
            } catch (e: Exception) {
                Result.failure(e)
            }
            result.fold(onDone) { error ->
                statusText.text =
                    getString(R.string.workouts_status_error, error.javaClass.simpleName)
            }
        }
    }

    private companion object {
        const val STEP_INDENT_PX = 16
        const val STEP_TOP_PX = 4
    }
}
