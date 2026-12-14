package com.runpro.mobile.runs

import android.content.ClipData
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.runpro.core.sync.FitRunSummary
import com.runpro.core.sync.RawDataKind
import com.runpro.core.sync.RawDataTarget
import com.runpro.mobile.FitReceiverService
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Phone copies only. Call on a worker; no watch outbox or journal is ever opened here. */
internal class PhoneRunFiles(private val context: Context) {
    fun file(name: String): File {
        require(name.endsWith(".fit") && name == File(name).name && '/' !in name && '\\' !in name)
        val directory = FitReceiverService.runs(context).canonicalFile
        return File(directory, name).also { require(it.canonicalFile.parentFile == directory) }
    }

    /** Each failure is reported; successful deletions are reflected by the next cache scan. */
    fun delete(names: Set<String>): Set<String> = names.filterTo(linkedSetOf()) { name ->
        val target = file(name)
        target.exists() && !target.delete()
    }

    fun download(name: String, summary: FitRunSummary): Uri {
        val source = file(name)
        val uri = insertPendingDownload(exportName(name, summary), FIT_MIME)
        var committed = false
        try {
            val output = context.contentResolver.openOutputStream(uri)
                ?: throw IOException("Cannot open download")
            output.use { sink -> source.inputStream().use { it.copyTo(sink) } }
            publishDownload(uri)
            committed = true
            return uri
        } finally {
            if (!committed) context.contentResolver.delete(uri, null, null)
        }
    }

    fun openRawDownload(displayName: String, kind: RawDataKind): RawDataTarget {
        val mime = when (kind) {
            RawDataKind.IMU -> IMU_MIME
            RawDataKind.RUNPOD -> RUNPOD_MIME
        }
        val resolver = context.contentResolver
        val uri = insertPendingDownload(displayName, mime)
        val output = resolver.openOutputStream(uri)
            ?: throw IOException("Cannot open download").also { resolver.delete(uri, null, null) }
        return MediaStoreRawTarget(resolver, uri, displayName, output)
    }

    private fun insertPendingDownload(displayName: String, mimeType: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, DOWNLOAD_FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create download")
    }

    private fun publishDownload(uri: Uri) {
        val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (context.contentResolver.update(uri, published, null, null) != 1) {
            throw IOException("Cannot publish download")
        }
    }

    private inner class MediaStoreRawTarget(
        private val resolver: ContentResolver,
        private val uri: Uri,
        private val displayName: String,
        override val output: OutputStream
    ) : RawDataTarget {
        override fun commit(): String {
            publishDownload(uri)
            return "$DOWNLOAD_FOLDER/$displayName"
        }

        override fun abort() {
            runCatching { output.close() }
            runCatching { resolver.delete(uri, null, null) }
        }
    }

    /** Share an immutable cache copy, so deleting phone history cannot interrupt the recipient. */
    fun share(name: String, summary: FitRunSummary): Intent {
        val root = File(context.cacheDir, "shared-runs").apply { mkdirs() }
        val directory = Files.createTempDirectory(root.toPath(), "share-").toFile()
        val destination = File(directory, exportName(name, summary))
        try {
            file(name).inputStream().use { input ->
                destination.outputStream().use { input.copyTo(it) }
            }
        } catch (error: IOException) {
            directory.deleteRecursively()
            throw error
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.runs", destination)
        return Intent(Intent.ACTION_SEND).apply {
            type = FIT_MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(destination.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    companion object {
        private const val MAX_NAME_LENGTH = 32
        private const val MAX_ID_LENGTH = 100
        const val FIT_MIME = "application/vnd.ant.fit"
        const val IMU_MIME = "application/octet-stream"
        const val RUNPOD_MIME = "application/gzip"
        private val DOWNLOAD_FOLDER = "${Environment.DIRECTORY_DOWNLOADS}/RunPro"
        private val SEGMENT_SUFFIX = Regex("\\.(\\d+)$")

        fun exportPrefix(name: String, summary: FitRunSummary): String {
            val date = summary.startedAtEpochMillis?.let {
                DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
                    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
            } ?: "unknown-date"
            val workout = safePart(summary.workoutName ?: "Run")
            // Inbox IDs are already safe ASCII (RunFiles); preserve the complete identifier.
            val id = name.removeSuffix(".fit").replace(Regex("[^A-Za-z0-9_-]"), "_")
                .take(MAX_ID_LENGTH)
            return "${date}_${workout}_$id"
        }

        fun exportName(name: String, summary: FitRunSummary): String =
            "${exportPrefix(name, summary)}.fit"

        fun rawExportName(
            fitFileName: String,
            summary: FitRunSummary,
            watchFileName: String
        ): String {
            val prefix = exportPrefix(fitFileName, summary)
            val runId = fitFileName.removeSuffix(".fit")
            val suffix = when {
                watchFileName.startsWith(runId) && watchFileName.length > runId.length ->
                    watchFileName.removePrefix(runId)

                watchFileName.endsWith(".runpod.jsonl.gz") -> {
                    val stem = watchFileName.removeSuffix(".runpod.jsonl.gz")
                    val segment = SEGMENT_SUFFIX.find(stem)?.value.orEmpty()
                    "$segment.runpod.jsonl.gz"
                }

                watchFileName.endsWith(".imu") -> {
                    val stem = watchFileName.removeSuffix(".imu")
                    val segment = SEGMENT_SUFFIX.find(stem)?.value.orEmpty()
                    "$segment.imu"
                }

                else -> "_${safePart(watchFileName)}"
            }
            return "$prefix$suffix"
        }

        private fun safePart(value: String): String = value
            .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").trim('_').take(MAX_NAME_LENGTH).ifEmpty {
                "run"
            }
    }
}
