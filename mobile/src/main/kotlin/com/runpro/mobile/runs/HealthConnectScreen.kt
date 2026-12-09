package com.runpro.mobile.runs

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import com.runpro.core.sync.healthconnect.HealthConnectExporter
import com.runpro.core.sync.healthconnect.HealthConnectPort
import com.runpro.mobile.R
import com.runpro.mobile.healthconnect.AndroidHealthConnectPort
import com.runpro.mobile.healthconnect.HealthConnectExportRunner
import com.runpro.mobile.healthconnect.HealthConnectPermissions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** On-demand permission and export controls in Runs; shares the automatic export worker. */
internal class HealthConnectScreen(
    private val host: ComponentActivity,
    view: View,
    private val scope: CoroutineScope,
    private val onChanged: () -> Unit
) {
    private val status = view.findViewById<TextView>(R.id.health_connect_status)
    private val grant = view.findViewById<Button>(R.id.health_connect_grant_button)
    private val sync = view.findViewById<Button>(R.id.health_connect_export_button)
    private val permissions = host.registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { refresh() }

    init {
        grant.setOnClickListener {
            permissions.launch(HealthConnectPermissions.ALL_WRITE_PERMISSIONS)
        }
        sync.setOnClickListener { export() }
        refresh()
    }

    fun refresh() = execute {
        val (availability, granted) = withContext(HealthConnectExportRunner.dispatcher) {
            val available = createPort(host).availability()
            val granted = available == HealthConnectPort.Availability.AVAILABLE &&
                readPermissions(host).containsAll(HealthConnectPermissions.ALL_WRITE_PERMISSIONS)
            available to granted
        }
        renderAvailability(availability, granted)
    }

    private fun export() {
        sync.isEnabled = false
        status.setText(R.string.health_connect_status_exporting)
        execute {
            val result = withContext(HealthConnectExportRunner.dispatcher) {
                HealthConnectExportRunner.exporter(host, createPort(host)).exportPending()
            }
            renderAvailability(result.availability, result.missingPermissions.isEmpty())
            status.text = formatResult(result)
            onChanged()
        }
    }

    // Only the suspend block's I/O runs on the worker; render callbacks resume on Main.
    private fun execute(work: suspend () -> Unit) {
        scope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                status.text =
                    host.getString(R.string.runs_action_failed, error.javaClass.simpleName)
                sync.isEnabled = true
            }
        }
    }

    private fun renderAvailability(availability: HealthConnectPort.Availability, granted: Boolean) {
        val available = availability == HealthConnectPort.Availability.AVAILABLE
        grant.isEnabled = available
        sync.isEnabled = available
        status.setText(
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
    }

    private fun formatResult(result: HealthConnectExporter.BatchOutcome): String = when {
        result.availability == HealthConnectPort.Availability.UNAVAILABLE ->
            host.getString(R.string.health_connect_status_unavailable)

        result.availability == HealthConnectPort.Availability.UPDATE_REQUIRED ->
            host.getString(R.string.health_connect_status_update_required)

        result.missingPermissions.isNotEmpty() -> host.getString(
            R.string.health_connect_status_missing_permissions
        )

        else -> host.resources.getQuantityString(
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
