package com.runpro.wear

import android.content.Context
import androidx.core.content.edit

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

    fun save(context: Context, screens: DataScreens) {
        val stored = screens.pages.joinToString(";") {
            it.joinToString(",") { field -> field.name }
        }
        prefs(context).edit { putString("pages", stored) }
    }

    private const val MAX_STORED_LENGTH = 4096
}
