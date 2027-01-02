package com.runpro.mobile.intervals

import android.content.Context
import android.content.Intent
import com.runpro.core.sync.intervals.IntervalsDestination
import com.runpro.mobile.export.ExportRegistration

internal object IntervalsExport {
    fun stateDir(context: Context) = context.filesDir.toPath().resolve("intervals")

    fun registration() = ExportRegistration(
        id = "intervals-icu",
        title = "Intervals.icu",
        create = { context ->
            IntervalsDestination(context.filesDir.toPath().resolve("runs"), stateDir(context))
        },
        configure = { host ->
            host.startActivity(Intent(host, IntervalsSettingsActivity::class.java))
        }
    )
}
