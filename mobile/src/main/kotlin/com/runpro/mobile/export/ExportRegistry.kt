package com.runpro.mobile.export

import android.content.Context
import android.util.Log
import androidx.activity.ComponentActivity
import com.runpro.core.sync.export.ExportDestination
import com.runpro.core.sync.healthconnect.HealthConnectExportDestination
import com.runpro.core.sync.healthconnect.HealthConnectPort
import com.runpro.core.sync.runalyze.RunalyzeExportDestination
import com.runpro.core.sync.strava.StravaExportDestination
import com.runpro.mobile.healthconnect.AndroidHealthConnectPort
import com.runpro.mobile.healthconnect.HealthConnectExportRunner
import com.runpro.mobile.runalyze.RunalyzeDestinationUi
import com.runpro.mobile.runalyze.RunalyzeExportRunner
import com.runpro.mobile.runs.BuiltinDestinationUi
import com.runpro.mobile.runs.DestinationUi
import com.runpro.mobile.runs.RegisteredDestinationScreen
import com.runpro.mobile.strava.StravaScreen
import com.runpro.mobile.strava.StravaUploadRunner
import java.nio.file.Path
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A destination gets one serial worker shared by auto, batch, single-run and configuration work. */
internal class ExportRegistration(
    val id: String,
    val title: String,
    val create: (Context) -> ExportDestination,
    val dispatcher: () -> CoroutineDispatcher = isolatedWorker(id),
    val configure: ((ComponentActivity) -> Unit)? = null,
    val ui: (
        (StravaScreen, ExportRegistration, ComponentActivity, CoroutineScope) -> DestinationUi
    )? = null
) {
    private val mutex = Mutex()

    init {
        require(id.matches(Regex("[a-z][a-z0-9-]*")))
    }

    /** The lock spans suspensions too, preventing manual/automatic submissions racing. */
    suspend fun <T> run(context: Context, work: suspend (ExportDestination) -> T): T =
        onWorker { work(create(context.applicationContext)) }

    suspend fun <T> onWorker(work: suspend () -> T): T = withContext(dispatcher()) {
        mutex.withLock { work() }
    }
}

private fun isolatedWorker(id: String): () -> CoroutineDispatcher {
    val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "runpro-export-$id").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    return { dispatcher }
}

/** Register here once: the services sheet, cards, details and receiver all consume this list. */
internal object ExportRegistry {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var registrations: List<ExportRegistration> = listOf(
        ExportRegistration(
            id = "strava",
            title = "Strava",
            create = { StravaExportDestination(StravaUploadRunner.uploader(it)) },
            dispatcher = { StravaUploadRunner.dispatcher },
            ui = { screen, registration, _, _ -> BuiltinDestinationUi(screen, registration.id) }
        ),
        ExportRegistration(
            id = "health-connect",
            title = "Health Connect",
            create = {
                val port = AndroidHealthConnectPort.create(it)
                HealthConnectExportDestination(HealthConnectExportRunner.exporter(it, port)) {
                    port.availability() == HealthConnectPort.Availability.AVAILABLE
                }
            },
            dispatcher = { HealthConnectExportRunner.dispatcher },
            ui = { screen, registration, _, _ -> BuiltinDestinationUi(screen, registration.id) }
        ),
        ExportRegistration(
            id = RunalyzeExportDestination.ID,
            title = "Runalyze",
            create = { RunalyzeExportRunner.destination(it) },
            dispatcher = { RunalyzeExportRunner.dispatcher },
            ui = { screen, registration, host, scope ->
                RunalyzeDestinationUi(registration, host, scope, screen::openUrl)
            }
        )
    )

    fun screens(
        screen: StravaScreen,
        host: ComponentActivity,
        scope: CoroutineScope
    ): List<DestinationUi> {
        check(registrations.map { it.id }.distinct().size == registrations.size)
        return registrations.map { registration ->
            registration.ui?.invoke(screen, registration, host, scope)
                ?: RegisteredDestinationScreen(registration, host, scope, screen::openUrl)
        }
    }

    /** Called only after inbox acknowledgement and output close. A failed child cannot cancel siblings. */
    fun scheduleAutoUpload(context: Context, file: Path): List<Job> {
        val app = context.applicationContext
        return registrations.map { registration ->
            scope.launch(registration.dispatcher()) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    registration.run(app) { it.autoUpload(file) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Outcome kind only: provider messages/credentials must not reach logs.
                    Log.w("WorkoutExport", "${registration.id}: ${error.javaClass.simpleName}")
                }
            }
        }
    }
}

/** History never queues behind network requests or provider polling (R6). */
internal object PhoneHistoryWorker {
    internal var dispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "runpro-phone-history").apply { isDaemon = true }
    }.asCoroutineDispatcher()
}
