package com.runpro.core.sync.runalyze

import com.runpro.core.sync.export.DeferralKind
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.LedgerExportDestination
import com.runpro.core.sync.export.UploadEntry
import com.runpro.core.sync.export.UploadStatus
import java.nio.file.Path

/**
 * Pluggable export destination for Runalyze Personal API FIT uploads.
 *
 * Uses the shared atomic SHA-256 upload ledger in `files/runalyze/uploads.json` and keeps
 * `.fit` files in `files/runs` strictly read-only (R3). All network, token, and ledger work runs on the
 * destination's serial worker (R6).
 */
class RunalyzeExportDestination(
    runsDir: Path,
    stateDir: Path,
    private val tokenStore: RunalyzeTokenStore = FileRunalyzeTokenStore(stateDir),
    private val client: RunalyzeApiClient = RunalyzeApiClient(),
    clockMillis: () -> Long = System::currentTimeMillis
) : LedgerExportDestination(
    id = ID,
    runsDir = runsDir,
    stateDir = stateDir,
    clockMillis = clockMillis
) {
    override fun isConfigured(): Boolean = tokenStore.read() != null

    override suspend fun send(
        fileName: String,
        bytes: ByteArray,
        previous: UploadEntry?
    ): ExportResult {
        val credentials = tokenStore.read()
            ?: return ExportResult.Deferred("Connect Runalyze first", DeferralKind.NOT_CONNECTED)
        val resumeUploadId = previous
            ?.takeIf { it.status == UploadStatus.PROCESSING && !it.uploadId.isNullOrBlank() }
            ?.uploadId
        val apiResult = if (resumeUploadId != null) {
            client.getUploadStatus(credentials.token, resumeUploadId)
        } else {
            client.uploadFit(credentials.token, fileName, bytes)
        }
        return when (apiResult) {
            is RunalyzeApiClient.ApiResult.Uploaded ->
                ExportResult.Complete(
                    activityId = apiResult.activityId,
                    activityUrl = apiResult.activityUrl
                )

            is RunalyzeApiClient.ApiResult.Duplicate ->
                ExportResult.Complete(
                    activityId = apiResult.activityId,
                    activityUrl = apiResult.activityUrl,
                    alreadyUploaded = true
                )

            is RunalyzeApiClient.ApiResult.Processing ->
                ExportResult.Processing(apiResult.uploadId)

            is RunalyzeApiClient.ApiResult.Unauthorized ->
                ExportResult.Deferred(apiResult.reason, DeferralKind.AUTH_REQUIRED)

            is RunalyzeApiClient.ApiResult.RateLimited ->
                ExportResult.Deferred(apiResult.reason, DeferralKind.RATE_LIMITED)

            is RunalyzeApiClient.ApiResult.Failed ->
                ExportResult.Failed(apiResult.reason)
        }
    }

    companion object {
        const val ID = "runalyze"
    }
}
