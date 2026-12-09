package com.runpro.wear

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.runpro.core.model.Distance
import com.runpro.core.model.RunId
import com.runpro.core.recording.CalibrationResult
import com.runpro.core.recording.RunCalibration
import com.runpro.wear.sync.WatchStorage
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * "Calibrate and save" on the watch (#219, ADR 0039). On its own thread (never the main or recording thread, R6)
 * and under the storage lock shared with the phone sync and the history, it appends the calibration to the
 * stopped run's journal and saves the corrected factor of the run's distance source for the next runs; then it
 * requests the phone sync, so the run is sent calibrated. A failure keeps the run as recorded and still sends it.
 */
internal class WatchCalibration(
    private val context: Context,
    private val requestSync: () -> Unit,
    private val executor: Executor = DEFAULT_EXECUTOR,
    private val main: Handler = Handler(Looper.getMainLooper())
) {
    /** [saved] is called on the main thread with the result once the calibration is on storage. */
    fun calibrate(runId: RunId, target: Distance, saved: (CalibrationResult) -> Unit = {}) {
        val app = context.applicationContext
        executor.execute {
            try {
                val result = synchronized(WatchStorage.lock) {
                    val journal = WatchStorage.journals(
                        app
                    ).toPath().resolve("${runId.value}.journal")
                    val result = RunCalibration.calibrate(
                        journal,
                        target,
                        WorkoutPreferences.load(app).runSettings.calibration
                    )
                    val settings = WorkoutPreferences.load(app)
                    WorkoutPreferences.save(
                        app,
                        settings.copy(
                            runSettings = settings.runSettings.copy(
                                calibration = result.calibration
                            )
                        )
                    )
                    result
                }
                Log.i(
                    TAG,
                    "run $runId calibrated to $target: ${result.record.factor}, source ${result.source}"
                )
                main.post { saved(result) }
            } catch (e: IOException) {
                Log.w(TAG, "cannot calibrate run $runId", e)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "run $runId not calibrated", e)
            } finally {
                requestSync()
            }
        }
    }

    private companion object {
        const val TAG = "RunCalibration"
        val DEFAULT_EXECUTOR: Executor = Executors.newSingleThreadExecutor {
            Thread(it, "runpro-calibration").apply { isDaemon = true }
        }
    }
}
