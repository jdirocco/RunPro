package com.runpro.core.sync.export

import java.nio.file.Path

/** Call every method on the destination's serial worker, including configuration and ledger reads. */
interface ExportDestination {
    /** Stable directory/registration key, e.g. `strava` or `intervals-icu`. */
    val id: String
    fun configuration(): ExportConfiguration
    fun setAutoUpload(enabled: Boolean)
    fun runState(file: Path): ExportRunState
    suspend fun uploadPending(): List<ExportResult>
    suspend fun uploadFile(file: Path): ExportResult

    suspend fun autoUpload(file: Path): ExportResult {
        val config = configuration()
        return if (config.ready && config.autoUpload) uploadFile(file) else ExportResult.Skipped
    }
}

data class ExportConfiguration(
    val configured: Boolean,
    val connected: Boolean,
    val autoUpload: Boolean = false,
    val supportsAutoUpload: Boolean = true
) {
    val ready: Boolean get() = configured && connected
}

data class ExportRunState(
    val status: UploadStatus = UploadStatus.PENDING,
    val activityUrl: String? = null,
    val error: String? = null
)

/** Complete also resolves provider duplicates to their original remote identity. */
sealed interface ExportResult {
    val status: UploadStatus? get() = null
    data class Complete(
        val activityId: String? = null,
        val activityUrl: String? = null,
        val alreadyUploaded: Boolean = false
    ) : ExportResult {
        override val status = UploadStatus.UPLOADED
    }
    data class Processing(val uploadId: String) : ExportResult {
        override val status = UploadStatus.PROCESSING
    }
    data class Failed(val reason: String) : ExportResult {
        override val status = UploadStatus.FAILED
    }

    /** Rate limits/auth deferrals stop this batch and leave its ledger entry intact. */
    data class Deferred(val reason: String, val kind: DeferralKind = DeferralKind.UNAVAILABLE) :
        ExportResult
    data object Skipped : ExportResult
}

enum class DeferralKind { UNAVAILABLE, NOT_CONFIGURED, NOT_CONNECTED, AUTH_REQUIRED, RATE_LIMITED }
