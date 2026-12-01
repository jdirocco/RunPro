package com.runpro.mobile.workouts

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import com.runpro.core.model.workout.WorkoutTextParser
import com.runpro.core.sync.SharedWorkoutInput
import com.runpro.core.sync.WorkoutImportResult
import com.runpro.core.sync.WorkoutImporter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Extracts and parses shared or opened workout inputs from Android [Intent]s (`ACTION_SEND`,
 * `ACTION_SEND_MULTIPLE`, `ACTION_VIEW`). Blocking I/O: invoke on a background thread only.
 */
internal object SharedIntentReader {
    private const val READ_BUFFER_BYTES = 8 * 1024

    fun isShareOrView(intent: Intent?): Boolean = when (intent?.action) {
        Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW -> true
        else -> false
    }

    fun read(intent: Intent?, resolver: ContentResolver): List<WorkoutImportResult> =
        when (intent?.action) {
            Intent.ACTION_SEND -> readSingleSend(intent, resolver)
            Intent.ACTION_SEND_MULTIPLE -> readMultipleSend(intent, resolver)
            Intent.ACTION_VIEW -> readView(intent, resolver)
            else -> emptyList()
        }

    private fun readSingleSend(
        intent: Intent,
        resolver: ContentResolver
    ): List<WorkoutImportResult> {
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val results = when {
            stream != null -> listOf(readUri(stream, intent.type, subject, resolver))

            !text.isNullOrBlank() -> listOf(
                WorkoutImporter.import(
                    SharedWorkoutInput.Text(
                        text = text,
                        fallbackName = subject.ifEmpty { WorkoutTextParser.DEFAULT_NAME }
                    )
                )
            )

            else -> readClipData(intent, subject, resolver)
        }
        return results.ifEmpty {
            listOf(WorkoutImportResult.Failed(WorkoutTextParser.DEFAULT_NAME, listOf(NO_CONTENT)))
        }
    }

    private fun readMultipleSend(
        intent: Intent,
        resolver: ContentResolver
    ): List<WorkoutImportResult> {
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val streams = IntentCompat.getParcelableArrayListExtra(
            intent,
            Intent.EXTRA_STREAM,
            Uri::class.java
        )
        val texts = intent.getStringArrayListExtra(Intent.EXTRA_TEXT)
        val results = when {
            !streams.isNullOrEmpty() -> streams.map { readUri(it, intent.type, subject, resolver) }

            !texts.isNullOrEmpty() -> texts.mapIndexed { index, text ->
                val fallback = subject.ifEmpty { "${WorkoutTextParser.DEFAULT_NAME} ${index + 1}" }
                WorkoutImporter.import(SharedWorkoutInput.Text(text, fallback))
            }

            else -> readClipData(intent, subject, resolver)
        }
        return results.ifEmpty {
            listOf(WorkoutImportResult.Failed(WorkoutTextParser.DEFAULT_NAME, listOf(NO_CONTENT)))
        }
    }

    private fun readView(intent: Intent, resolver: ContentResolver): List<WorkoutImportResult> {
        val uri = intent.data
            ?: return listOf(
                WorkoutImportResult.Failed(WorkoutTextParser.DEFAULT_NAME, listOf(NO_CONTENT))
            )
        return listOf(readUri(uri, intent.type, fallbackTitle = "", resolver = resolver))
    }

    private fun readClipData(
        intent: Intent,
        subject: String,
        resolver: ContentResolver
    ): List<WorkoutImportResult> {
        val clip = intent.clipData ?: return emptyList()
        val results = mutableListOf<WorkoutImportResult>()
        for (index in 0 until clip.itemCount) {
            val item = clip.getItemAt(index)
            val uri = item.uri
            val text = item.text?.toString()
            when {
                uri != null -> results += readUri(uri, intent.type, subject, resolver)

                !text.isNullOrBlank() -> results += WorkoutImporter.import(
                    SharedWorkoutInput.Text(
                        text = text,
                        fallbackName = subject.ifEmpty { WorkoutTextParser.DEFAULT_NAME }
                    )
                )
            }
        }
        return results
    }

    private fun readUri(
        uri: Uri,
        intentMimeType: String?,
        fallbackTitle: String,
        resolver: ContentResolver
    ): WorkoutImportResult {
        val fileName = resolveFileName(uri, resolver)
            ?: fallbackTitle.takeIf { it.isNotEmpty() }
            ?: WorkoutTextParser.DEFAULT_NAME
        val mimeType = intentMimeType?.takeIf { it != "*/*" } ?: safeGetType(uri, resolver)
        return try {
            val stream = resolver.openInputStream(uri)
            if (stream == null) {
                WorkoutImportResult.Failed(fileName, listOf("Cannot open shared file"))
            } else {
                val bytes = stream.use { readBounded(it, WorkoutImporter.MAX_IMPORT_BYTES) }
                if (bytes == null) {
                    WorkoutImportResult.Failed(
                        fileName,
                        listOf("File is too large to be a workout (limit 1 MB)")
                    )
                } else {
                    WorkoutImporter.import(SharedWorkoutInput.Bytes(bytes, mimeType, fileName))
                }
            }
        } catch (e: IOException) {
            WorkoutImportResult.Failed(fileName, listOf("Cannot read file: ${e.message}"))
        } catch (e: SecurityException) {
            WorkoutImportResult.Failed(
                fileName,
                listOf("Permission denied reading file: ${e.message}")
            )
        }
    }

    private fun resolveFileName(uri: Uri, resolver: ContentResolver): String? {
        val queried = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val index = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && c.moveToFirst()) c.getString(index) else null
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return queried?.trim()?.takeIf { it.isNotEmpty() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun safeGetType(uri: Uri, resolver: ContentResolver): String? = try {
        resolver.getType(uri)
    } catch (_: SecurityException) {
        null
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxBytes) return null
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private const val NO_CONTENT = "No workout text or file was shared"
}
