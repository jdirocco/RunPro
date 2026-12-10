package com.runpro.wear

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.ModelJson
import com.runpro.core.model.RunId
import com.runpro.core.recording.CalibrationAdvisor
import com.runpro.wear.sync.WatchStorage
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString

/**
 * The pending GPS-assisted calibration suggestions and the outdoor stride (#220). Watch-only: not part of the run
 * settings, never snapshotted into a journal and never published to the phone; a suggestion changes nothing
 * until the runner applies it in Sensors or Settings.
 */
internal object CalibrationAdvicePreferences {
    private fun prefs(context: Context) =
        context.getSharedPreferences("calibration-advice", Context.MODE_PRIVATE)

    /** The pending advice, without the suggestions the saved factors already match. */
    fun load(context: Context): CalibrationAdvice {
        val advice = try {
            prefs(context).getString(KEY, null)?.let {
                ModelJson.json.decodeFromString<CalibrationAdvice>(it)
            } ?: CalibrationAdvice()
        } catch (_: SerializationException) {
            CalibrationAdvice()
        } catch (_: IllegalArgumentException) {
            CalibrationAdvice()
        }
        return advice.pending(WorkoutPreferences.load(context).runSettings.calibration)
    }

    /** [commit] writes to disk before returning (background threads only, R6). */
    fun save(context: Context, advice: CalibrationAdvice, commit: Boolean = false) {
        prefs(context).edit(commit) { putString(KEY, ModelJson.json.encodeToString(advice)) }
    }

    private const val KEY = "advice"
}

/**
 * Reviews a saved run for calibration suggestions (#220) before it is sent to the phone. On its own thread
 * (never the main or recording thread, R6) and under the storage lock shared with the phone sync and the history,
 * so the journal cannot be deleted while it is read; the journal is only read, never written. Then it requests
 * the phone sync, whatever happened: a failed review never holds a run back.
 */
internal class WatchCalibrationAdvisor(
    private val context: Context,
    private val requestSync: () -> Unit,
    private val executor: Executor = DEFAULT_EXECUTOR,
    private val main: Handler = Handler(Looper.getMainLooper())
) {
    /** [reviewed] is called on the main thread with the updated advice. */
    fun review(runId: RunId, reviewed: (CalibrationAdvice) -> Unit = {}) {
        val app = context.applicationContext
        executor.execute {
            try {
                val advice = synchronized(WatchStorage.lock) {
                    val journal = WatchStorage.journals(app).toPath()
                        .resolve("${runId.value}.journal")
                    if (!journal.toFile().exists()) return@synchronized null
                    val saved = WorkoutPreferences.load(app).runSettings.calibration
                    val before = CalibrationAdvicePreferences.load(app)
                    CalibrationAdvisor.review(journal, saved, before).also {
                        if (it != before) CalibrationAdvicePreferences.save(app, it, commit = true)
                    }
                }
                if (advice != null) {
                    Log.i(TAG, "run $runId reviewed: ${advice.suggestions.size} suggestions")
                    main.post { reviewed(advice) }
                }
            } catch (e: IOException) {
                Log.w(TAG, "cannot review run $runId", e)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "run $runId not reviewed", e)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "run $runId not reviewed", e)
            } finally {
                requestSync()
            }
        }
    }

    private companion object {
        const val TAG = "CalibrationAdvice"
        val DEFAULT_EXECUTOR: Executor = Executors.newSingleThreadExecutor {
            Thread(it, "runpro-calibration-advice").apply { isDaemon = true }
        }
    }
}
