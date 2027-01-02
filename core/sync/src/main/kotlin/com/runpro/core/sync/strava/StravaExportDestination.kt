package com.runpro.core.sync.strava

import com.runpro.core.sync.export.DeferralKind
import com.runpro.core.sync.export.ExportConfiguration
import com.runpro.core.sync.export.ExportDestination
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.ExportRunState
import com.runpro.core.sync.export.UploadStatus
import java.nio.file.Path

/** Shared export contract; OAuth/token rotation and upload polling remain in the proven uploader. */
class StravaExportDestination(private val uploader: StravaUploader) : ExportDestination {
    override val id = "strava"
    override fun configuration(): ExportConfiguration = ExportConfiguration(
        uploader.account.isConfigured,
        uploader.account.currentTokens() != null,
        uploader.account.preferences().autoUpload
    )
    override fun setAutoUpload(enabled: Boolean) = uploader.account.setAutoUpload(enabled)
    override fun runState(file: Path): ExportRunState {
        val run = uploader.runStatus(file)
        return run.let {
            ExportRunState(UploadStatus.valueOf(it.status.name), it.activityUrl, it.error)
        }
    }
    override suspend fun uploadFile(file: Path): ExportResult = uploader.uploadFile(file).shared()
    override suspend fun uploadPending(): List<ExportResult> {
        val batch = uploader.uploadPending()
        return buildList {
            addAll(
                batch.uploaded.map {
                    ExportResult.Complete(it.activityId.toString(), it.activityUrl)
                }
            )
            addAll(batch.alreadyUploaded.map { ExportResult.Complete(alreadyUploaded = true) })
            addAll(batch.processing.map { ExportResult.Processing(it.uploadId.toString()) })
            addAll(batch.failed.values.map { ExportResult.Failed(it) })
            if (batch.notConfigured) {
                add(
                    ExportResult.Deferred("Not configured", DeferralKind.NOT_CONFIGURED)
                )
            }
            if (batch.notConnected) {
                add(
                    ExportResult.Deferred("Not connected", DeferralKind.NOT_CONNECTED)
                )
            }
            batch.authRequiredReason?.let {
                add(ExportResult.Deferred(it, DeferralKind.AUTH_REQUIRED))
            }
            batch.rateLimitedReason?.let {
                add(ExportResult.Deferred(it, DeferralKind.RATE_LIMITED))
            }
        }
    }
}

private fun StravaUploader.FileOutcome.shared(): ExportResult = when (this) {
    is StravaUploader.FileOutcome.Uploaded -> ExportResult.Complete(
        activityId.toString(),
        activityUrl
    )

    is StravaUploader.FileOutcome.AlreadyUploaded -> ExportResult.Complete(
        activityId.toString(),
        activityUrl,
        alreadyUploaded = true
    )

    is StravaUploader.FileOutcome.Processing -> ExportResult.Processing(uploadId.toString())

    is StravaUploader.FileOutcome.Failed -> ExportResult.Failed(reason)

    is StravaUploader.FileOutcome.AuthRequired -> ExportResult.Deferred(
        reason,
        DeferralKind.AUTH_REQUIRED
    )

    is StravaUploader.FileOutcome.RateLimited -> ExportResult.Deferred(
        reason,
        DeferralKind.RATE_LIMITED
    )

    StravaUploader.FileOutcome.NotConfigured -> ExportResult.Deferred(
        "Not configured",
        DeferralKind.NOT_CONFIGURED
    )

    StravaUploader.FileOutcome.NotConnected -> ExportResult.Deferred(
        "Not connected",
        DeferralKind.NOT_CONNECTED
    )

    StravaUploader.FileOutcome.AutoUploadSkipped -> ExportResult.Skipped
}
