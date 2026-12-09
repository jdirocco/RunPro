package com.runpro.mobile.runs

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.runpro.core.sync.FitRunSummary
import com.runpro.mobile.FitReceiverService
import java.io.File
import java.io.IOException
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
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, exportName(name, summary))
            put(MediaStore.MediaColumns.MIME_TYPE, FIT_MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/RunPro")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create download")
        var committed = false
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Cannot open download")
            output.use { sink -> source.inputStream().use { it.copyTo(sink) } }
            publishDownload(uri)
            committed = true
            return uri
        } finally {
            if (!committed) resolver.delete(uri, null, null)
        }
    }

    private fun publishDownload(uri: Uri) {
        val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (context.contentResolver.update(uri, published, null, null) != 1) {
            throw IOException("Cannot publish download")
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

        fun exportName(name: String, summary: FitRunSummary): String {
            val date = summary.startedAtEpochMillis?.let {
                DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
                    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
            } ?: "unknown-date"
            val workout = safePart(summary.workoutName ?: "Run")
            // Inbox IDs are already safe ASCII (RunFiles); preserve the complete identifier.
            val id = name.removeSuffix(".fit").replace(Regex("[^A-Za-z0-9_-]"), "_")
                .take(MAX_ID_LENGTH)
            return "${date}_${workout}_$id.fit"
        }

        private fun safePart(value: String): String = value
            .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").trim('_').take(MAX_NAME_LENGTH).ifEmpty {
                "run"
            }
    }
}
