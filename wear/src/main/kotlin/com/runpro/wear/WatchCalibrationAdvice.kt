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
import com.runpro.core.recording.CalibrationAnalysis
import com.runpro.core.recording.GpsCalibration
import com.runpro.wear.sync.WatchStorage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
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
 * Reviews a detached copy of a saved journal off the main/recording thread (R6). Only opening the original
 * and committing still-current advice use the storage lock. Sync starts as soon as the copy is ready;
 * neither analysis nor a failed review holds export back (#243).
 */
internal class WatchCalibrationAdvisor(
    private val context: Context,
    private val requestSync: () -> Unit,
    private val executor: Executor = DEFAULT_EXECUTOR,
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val analyze: (Path) -> CalibrationAnalysis? = { GpsCalibration.analyze(it) }
) {
    /** [reviewed] is called on the main thread with the updated advice. */
    fun review(runId: RunId, reviewed: (CalibrationAdvice) -> Unit = {}) {
        val app = context.applicationContext
        executor.execute {
            var snapshot: Snapshot? = null
            try {
                try {
                    snapshot = snapshot(app, runId)
                } finally {
                    // A suggestion must never gate the critical export path, even if copying failed.
                    requestSync()
                }
                val copy = snapshot ?: return@execute
                val analysis = analyze(copy.file) ?: return@execute
                val advice = synchronized(WatchStorage.lock) {
                    if (!copy.isCurrent()) return@synchronized null
                    val saved = WorkoutPreferences.load(app).runSettings.calibration
                    val before = CalibrationAdvicePreferences.load(app)
                    CalibrationAdvisor.advise(analysis, saved, before).also {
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
                snapshot?.file?.toFile()?.delete()
            }
        }
    }

    private class Snapshot(val journal: Path, val file: Path, val stamp: BasicFileAttributes) {
        fun isCurrent(): Boolean {
            if (!Files.isRegularFile(journal)) return false
            val now = Files.readAttributes(journal, BasicFileAttributes::class.java)
            return now.size() == stamp.size() &&
                now.lastModifiedTime() == stamp.lastModifiedTime() &&
                now.fileKey() == stamp.fileKey()
        }
    }

    private fun snapshot(app: Context, runId: RunId): Snapshot? {
        val journal = WatchStorage.journals(app).toPath().resolve("${runId.value}.journal")
        val opened = synchronized(WatchStorage.lock) {
            if (!Files.isRegularFile(journal)) return null
            Files.readAttributes(journal, BasicFileAttributes::class.java) to
                Files.newInputStream(journal)
        }
        // An open descriptor remains readable if an ack/delete removes the original meanwhile.
        return opened.second.use { input ->
            val file = Files.createTempFile(app.cacheDir.toPath(), "calibration-", ".snapshot")
            try {
                Files.copy(input, file, StandardCopyOption.REPLACE_EXISTING)
                Snapshot(journal, file, opened.first)
            } catch (e: IOException) {
                Files.deleteIfExists(file)
                throw e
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
