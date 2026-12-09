package com.runpro.wear

import android.content.Context
import androidx.core.content.edit
import com.runpro.wear.config.WatchConfigSyncer

/** Core catalogue identifiers remain the persisted preference keys. */
typealias DataField = com.runpro.core.model.DataField

typealias DataScreens = com.runpro.core.model.DataScreens

/** Display preferences are separate from the durable workout snapshot and never reach the service. */
internal object DataScreenPreferences {
    private fun prefs(context: Context) =
        context.getSharedPreferences("data_screens", Context.MODE_PRIVATE)

    fun load(context: Context): DataScreens = try {
        val stored = prefs(context).getString("pages", null)
        if (stored == null || stored.length > MAX_STORED_LENGTH) {
            DataScreens.DEFAULT
        } else {
            DataScreens(stored.split(';').map { page -> page.split(',').map(DataField::valueOf) })
        }
    } catch (_: IllegalArgumentException) {
        DataScreens.DEFAULT
    }

    /** Saves a watch-side edit and publishes the configuration to the phone (#223). */
    fun save(context: Context, screens: DataScreens) {
        write(context, screens)
        WatchConfigSyncer.request(context)
    }

    /** Saves without publishing; [commit] writes to disk before returning (background threads only, R6). */
    fun write(context: Context, screens: DataScreens, commit: Boolean = false) {
        val stored = screens.pages.joinToString(";") {
            it.joinToString(",") { field -> field.name }
        }
        prefs(context).edit(commit) { putString("pages", stored) }
    }

    private const val MAX_STORED_LENGTH = 4096
}
