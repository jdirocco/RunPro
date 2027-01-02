package com.runpro.mobile.runs

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import com.runpro.core.sync.healthconnect.HealthConnectExporter
import com.runpro.core.sync.healthconnect.HealthConnectPort
import com.runpro.mobile.R
import com.runpro.mobile.export.ExportRegistry
import com.runpro.mobile.healthconnect.AndroidHealthConnectPort
import com.runpro.mobile.healthconnect.HealthConnectExportRunner
import com.runpro.mobile.healthconnect.HealthConnectPermissions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Health Connect state and actions of the Runs tab; shares the automatic export worker. */
internal class HealthConnectScreen(
    private val host: ComponentActivity,
    private val scope: CoroutineScope,
    private val message: (String) -> Unit,
    /** Receives the file names known to be exported now (empty after a batch: read the ledger). */
    private val onChanged: (Set<String>) -> Unit
) {
    private val files = PhoneRunFiles(host)

    /** Null until the first check finishes. */
    var availability by mutableStateOf<HealthConnectPort.Availability?>(null)
        private set
    var granted by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var exportingPending by mutableStateOf(false)
        private set

    /** File names of the single-run exports queued or running. */
    var exporting by mutableStateOf<Set<String>>(emptySet())
        private set
    val available: Boolean get() = availability == HealthConnectPort.Availability.AVAILABLE

    private val permissions = host.registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { refresh() }

    init {
        refresh()
    }

    fun requestPermissions() = permissions.launch(HealthConnectPermissions.ALL_WRITE_PERMISSIONS)

    fun refresh() = execute({ status = it }) {
        val (current, allGranted) = onWorker {
            val current = createPort(host).availability()
            val allGranted = current == HealthConnectPort.Availability.AVAILABLE &&
                readPermissions(host).containsAll(HealthConnectPermissions.ALL_WRITE_PERMISSIONS)
            current to allGranted
        }
        availability = current
        granted = allGranted
        status = availabilityText(current, allGranted)
    }

    fun exportPending() {
        if (exportingPending) return
        exportingPending = true
        status = host.getString(R.string.health_connect_status_exporting)
        execute({ status = it }, always = { exportingPending = false }) {
            val result = onWorker {
                HealthConnectExportRunner.exporter(host, createPort(host)).exportPending()
            }
            availability = result.availability
            if (result.missingPermissions.isNotEmpty()) granted = false
            status = formatResult(result)
            onChanged(emptySet())
        }
    }

    /** Exports one run; an unchanged run already in the ledger is never written twice. */
    fun exportRun(fileName: String) {
        if (fileName in exporting) return
        exporting = exporting + fileName
        message(host.getString(R.string.runs_health_exporting))
        execute(message, always = { exporting = exporting - fileName }) {
            val outcome = onWorker {
                HealthConnectExportRunner.exporter(host, createPort(host))
                    .exportFile(files.file(fileName).toPath())
            }
            message(applyOutcome(fileName, outcome))
        }
    }

    private fun applyOutcome(fileName: String, outcome: HealthConnectExporter.FileOutcome): String =
        when (outcome) {
            is HealthConnectExporter.FileOutcome.Exported -> {
                onChanged(setOf(fileName))
                host.getString(R.string.runs_health_export_done)
            }

            is HealthConnectExporter.FileOutcome.AlreadyExported -> {
                onChanged(setOf(fileName))
                host.getString(R.string.runs_health_exported)
            }

            is HealthConnectExporter.FileOutcome.Unavailable -> {
                availability = outcome.availability
                availabilityText(outcome.availability, granted).also { status = it }
            }

            is HealthConnectExporter.FileOutcome.MissingPermissions -> {
                granted = false
                status = availabilityText(HealthConnectPort.Availability.AVAILABLE, granted)
                host.getString(R.string.runs_health_export_permissions)
            }

            is HealthConnectExporter.FileOutcome.Failed ->
                host.getString(R.string.runs_health_export_failed, outcome.reason)
        }

    private suspend fun <T> onWorker(work: suspend () -> T): T {
        val registration = ExportRegistry.registrations.firstOrNull { it.id == "health-connect" }
        return if (registration != null) {
            registration.onWorker(work)
        } else {
            withContext(HealthConnectExportRunner.dispatcher) { work() }
        }
    }

    // Only the suspend block's I/O runs on the worker; state changes resume on Main.
    private fun execute(
        report: (String) -> Unit,
        always: () -> Unit = {},
        work: suspend () -> Unit
    ) {
        scope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                report(host.getString(R.string.runs_action_failed, error.javaClass.simpleName))
            } finally {
                always()
            }
        }
    }

    private fun availabilityText(
        availability: HealthConnectPort.Availability,
        granted: Boolean
    ): String = host.getString(
        when (availability) {
            HealthConnectPort.Availability.AVAILABLE -> if (granted) {
                R.string.health_connect_status_granted
            } else {
                R.string.health_connect_status_missing_permissions
            }

            HealthConnectPort.Availability.UPDATE_REQUIRED ->
                R.string.health_connect_status_update_required

            HealthConnectPort.Availability.UNAVAILABLE ->
                R.string.health_connect_status_unavailable
        }
    )

    private fun formatResult(result: HealthConnectExporter.BatchOutcome): String =
        if (result.availability != HealthConnectPort.Availability.AVAILABLE ||
            result.missingPermissions.isNotEmpty()
        ) {
            availabilityText(result.availability, granted = false)
        } else {
            host.resources.getQuantityString(
                R.plurals.health_connect_status_partial,
                result.exported.size,
                result.exported.size,
                result.skipped.size,
                result.failed.size
            )
        }

    companion object {
        internal var createPort: (Context) -> HealthConnectPort = AndroidHealthConnectPort::create
        internal var readPermissions: suspend (Context) -> Set<String> = { context ->
            HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
        }
    }
}
