package com.runpro.core.sync.export

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * Foundation for FIT upload adapters: hash detection, durable resume, per-file failures, opt-in and
 * deferral. [send] only receives a detached byte array; it cannot change the received FIT (R3).
 * All operations are confined to the destination's worker (R6). No background polling is introduced.
 */
abstract class LedgerExportDestination(
    final override val id: String,
    private val runsDir: Path,
    stateDir: Path,
    private val clockMillis: () -> Long = System::currentTimeMillis
) : ExportDestination {
    private val ledger = UploadLedger(stateDir)
    private val preferences = AutoUploadPreferences(stateDir)

    protected abstract fun isConfigured(): Boolean
    protected open fun isConnected(): Boolean = isConfigured()
    protected abstract suspend fun send(
        fileName: String,
        bytes: ByteArray,
        previous: UploadEntry?
    ): ExportResult

    override fun configuration(): ExportConfiguration = ExportConfiguration(
        isConfigured(),
        isConnected(),
        preferences.read()
    )

    override fun setAutoUpload(enabled: Boolean) = preferences.save(enabled)

    override fun runState(file: Path): ExportRunState = ledger.current(file)?.let {
        ExportRunState(it.status, it.activityUrl, it.error)
    } ?: ExportRunState()

    override suspend fun uploadPending(): List<ExportResult> {
        if (!configuration().ready) return listOf(ExportResult.Deferred("Not connected"))
        val results = mutableListOf<ExportResult>()
        val files = if (Files.isDirectory(runsDir)) {
            runsDir.listDirectoryEntries("*.fit").filter { it.isRegularFile() }.sortedBy { it.name }
        } else {
            emptyList()
        }
        for (file in files) {
            val result = uploadFile(file)
            results += result
            if (result is ExportResult.Deferred) break
        }
        return results
    }

    override suspend fun uploadFile(file: Path): ExportResult {
        if (!configuration().ready) return ExportResult.Deferred("Not connected")
        return try {
            uploadBytes(file)
        } catch (error: IOException) {
            ExportResult.Failed(error.message ?: "I/O error")
        }
    }

    private suspend fun uploadBytes(file: Path): ExportResult {
        require(file.toRealPath().parent == runsDir.toRealPath())
        require(file.name.endsWith(".fit"))
        val bytes = Files.readAllBytes(file)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it)
        }
        val previous = ledger.get(file.name)?.takeIf { it.sha256 == hash }
        if (previous?.status == UploadStatus.UPLOADED) {
            return ExportResult.Complete(
                previous.activityId,
                previous.activityUrl,
                alreadyUploaded = true
            )
        }
        val pending = previous ?: UploadEntry(file.name, hash, UploadStatus.PENDING)
        ledger.record(pending)
        val result = try {
            send(file.name, bytes, previous)
        } catch (error: IOException) {
            ExportResult.Failed(error.message ?: "I/O error")
        }
        val entry = when (result) {
            is ExportResult.Complete -> pending.copy(
                status = UploadStatus.UPLOADED,
                activityId = result.activityId,
                activityUrl = result.activityUrl,
                error = null
            )

            is ExportResult.Processing -> pending.copy(
                status = UploadStatus.PROCESSING,
                uploadId = result.uploadId,
                error = null
            )

            is ExportResult.Failed -> pending.copy(
                status = UploadStatus.FAILED,
                error = result.reason
            )

            is ExportResult.Deferred, ExportResult.Skipped -> null
        }
        entry?.let { ledger.record(it.copy(updatedAtEpochMillis = clockMillis())) }
        return result
    }
}
