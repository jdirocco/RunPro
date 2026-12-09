package com.runpro.wear

import android.content.Context
import androidx.core.content.edit
import com.runpro.core.model.WorkoutJson
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.migrateLegacyWorkout
import com.runpro.wear.config.WatchConfigSyncer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * One pre-run selection, shared by the activity and the service; active runs keep their own copy. Saved
 * legacy interval settings (#24) load as a structured workout (#152), so every new run executes one.
 */
internal object WorkoutPreferences {
    private fun prefs(context: Context) =
        context.getSharedPreferences("workout", Context.MODE_PRIVATE)

    fun load(context: Context): WorkoutSettings = try {
        prefs(context).getString("settings", null)?.let {
            WorkoutJson.json.decodeFromString<WorkoutSettings>(it).migrateLegacyWorkout()
        } ?: WorkoutSettings()
    } catch (_: IllegalArgumentException) {
        WorkoutSettings()
    }

    /** Saves a watch-side choice and publishes the configuration to the phone (#223). */
    fun save(context: Context, settings: WorkoutSettings) {
        write(context, settings)
        WatchConfigSyncer.request(context)
    }

    /** Saves without publishing; [commit] writes to disk before returning (background threads only, R6). */
    fun write(context: Context, settings: WorkoutSettings, commit: Boolean = false) {
        prefs(context).edit(commit) {
            putString("settings", WorkoutJson.json.encodeToString(settings))
        }
    }
}
