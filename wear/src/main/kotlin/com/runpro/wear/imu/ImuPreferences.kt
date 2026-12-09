package com.runpro.wear.imu

import android.content.Context
import androidx.core.content.edit
import com.runpro.core.model.ImuMode
import com.runpro.wear.config.WatchConfigSyncer

/** The IMU capture setting (ADR 0012), shared by the setup screen and the service. */
internal object ImuPreferences {
    /** Accelerometer only: the issue #33 baseline; the gyroscope is chosen for battery comparisons. */
    val DEFAULT = ImuMode.DEFAULT

    private fun prefs(context: Context) = context.getSharedPreferences("imu", Context.MODE_PRIVATE)

    fun load(context: Context): ImuMode = prefs(context).getString(KEY, null)
        ?.let { name -> ImuMode.entries.firstOrNull { it.name == name } }
        ?: DEFAULT

    /** Saves a watch-side choice and publishes the configuration to the phone (#223). */
    fun save(context: Context, mode: ImuMode) {
        write(context, mode)
        WatchConfigSyncer.request(context)
    }

    /** Saves without publishing; [commit] writes to disk before returning (background threads only, R6). */
    fun write(context: Context, mode: ImuMode, commit: Boolean = false) {
        prefs(context).edit(commit) { putString(KEY, mode.name) }
    }

    private const val KEY = "mode"
}
