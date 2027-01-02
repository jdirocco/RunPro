package com.runpro.core.sync.healthconnect

import com.runpro.core.sync.export.ExportConfiguration
import com.runpro.core.sync.export.ExportDestination
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.ExportRunState
import com.runpro.core.sync.export.UploadStatus
import java.nio.file.Path

/** Retains the versioned TSV ledger and deterministic Health Connect record identities (ADR 0014). */
class HealthConnectExportDestination(
    private val exporter: HealthConnectExporter,
    private val available: () -> Boolean
) : ExportDestination {
    override val id = "health-connect"

    // Existing Health Connect behavior exports after every receipt; platform permissions are its opt-in.
    override fun configuration(): ExportConfiguration =
        ExportConfiguration(true, available(), true, false)
    override fun setAutoUpload(enabled: Boolean) = Unit
    override fun runState(file: Path): ExportRunState = ExportRunState(
        if (exporter.isExported(file)) UploadStatus.UPLOADED else UploadStatus.PENDING
    )
    override suspend fun uploadFile(file: Path): ExportResult =
        when (val result = exporter.exportFile(file)) {
            is HealthConnectExporter.FileOutcome.Exported -> ExportResult.Complete()

            is HealthConnectExporter.FileOutcome.AlreadyExported ->
                ExportResult.Complete(alreadyUploaded = true)

            is HealthConnectExporter.FileOutcome.Failed -> ExportResult.Failed(result.reason)

            is HealthConnectExporter.FileOutcome.MissingPermissions -> ExportResult.Deferred(
                "Missing permissions"
            )

            is HealthConnectExporter.FileOutcome.Unavailable -> ExportResult.Deferred(
                result.availability.name
            )
        }
    override suspend fun uploadPending(): List<ExportResult> {
        val result = exporter.exportPending()
        return buildList {
            addAll(result.exported.map { ExportResult.Complete() })
            addAll(result.skipped.map { ExportResult.Complete(alreadyUploaded = true) })
            addAll(result.failed.values.map { ExportResult.Failed(it) })
            if (result.missingPermissions.isNotEmpty()) {
                add(
                    ExportResult.Deferred("Missing permissions")
                )
            }
            if (result.availability !=
                HealthConnectPort.Availability.AVAILABLE
            ) {
                add(ExportResult.Deferred(result.availability.name))
            }
        }
    }
}
