package com.runpro.wear.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.util.Log
import com.runpro.core.ble.ProcessExit

/** Android exit-history and cursor adapter. Called only on the sensor-log worker (R6). */
internal class WatchProcessExits(
    context: Context,
    private val readHistory: () -> List<ApplicationExitInfo> = {
        context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 0)
    }
) {
    private val app = context.applicationContext

    /** A failed append leaves the cursor unchanged, so the next service start can retry. */
    @Suppress("TooGenericExceptionCaught") // Platform/diagnostic failures must not reach recording.
    fun logNew(append: (String) -> Boolean) {
        // A service can be recreated before the previous log worker finishes draining.
        synchronized(lock) {
            try {
                val preferences = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                val exits = ProcessExit.newSince(
                    readHistory().map { it.snapshot() },
                    preferences.getLong(LAST_LOGGED, -1)
                )
                if (exits.isEmpty()) return
                for (exit in exits) {
                    if (!append(exit.format())) return
                }
                // Commit only after the whole batch was flushed, including exits sharing a timestamp.
                // A death between append and commit may repeat a line; it must not hide an exit.
                val saved = preferences.edit()
                    .putLong(LAST_LOGGED, exits.last().timestampMillis)
                    .commit()
                check(saved) {
                    "Could not persist the process exit log cursor"
                }
            } catch (error: RuntimeException) {
                Log.w(TAG, "Previous process exits unavailable; recording continues", error)
            }
        }
    }

    private fun ApplicationExitInfo.snapshot() = ProcessExit(
        timestampMillis = timestamp,
        reason = reason,
        importance = importance,
        description = description,
        pssKb = pss,
        rssKb = rss
    )

    private companion object {
        const val TAG = "SensorLog"
        const val PREFERENCES = "process-exit-log"
        const val LAST_LOGGED = "last-logged-millis"
        val lock = Any()
    }
}
