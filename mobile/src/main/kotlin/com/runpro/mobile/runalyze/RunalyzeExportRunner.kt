package com.runpro.mobile.runalyze

import android.content.Context
import com.runpro.core.sync.export.ExportDestination
import com.runpro.core.sync.runalyze.FileRunalyzeTokenStore
import com.runpro.core.sync.runalyze.RunalyzeExportDestination
import com.runpro.core.sync.runalyze.RunalyzeTokenStore
import com.runpro.mobile.FitReceiverService
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * Serialized background runner for Runalyze token operations and FIT uploads (R6).
 *
 * Received `.fit` files in `files/runs` are strictly read-only (R3); state and personal API token
 * live in app-private `files/runalyze` (excluded from Android backup and device transfer).
 */
object RunalyzeExportRunner {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "runpro-runalyze").apply { isDaemon = true }
    }

    internal var dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    internal var destinationFactory: (Context) -> ExportDestination = ::defaultDestination

    fun stateDir(context: Context): File = File(context.filesDir, RunalyzeExportDestination.ID)

    fun tokenStore(context: Context): RunalyzeTokenStore =
        FileRunalyzeTokenStore(stateDir(context.applicationContext).toPath())

    fun destination(context: Context): ExportDestination =
        destinationFactory(context.applicationContext)

    private fun defaultDestination(context: Context): ExportDestination = RunalyzeExportDestination(
        runsDir = FitReceiverService.runs(context).toPath(),
        stateDir = stateDir(context).toPath()
    )
}
