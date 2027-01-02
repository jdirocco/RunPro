package com.runpro.core.sync.export

import com.runpro.core.model.io.moveAtomically
import com.runpro.core.sync.syncDirectory
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.isRegularFile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

enum class UploadStatus { PENDING, PROCESSING, UPLOADED, FAILED }

data class UploadEntry(
    val fileName: String,
    val sha256: String,
    val status: UploadStatus,
    val uploadId: String? = null,
    val activityId: String? = null,
    val activityUrl: String? = null,
    val error: String? = null,
    val updatedAtEpochMillis: Long = 0L
)

/**
 * Atomic SHA-256 ledger in `files/<destination>/uploads.json`. Numeric legacy Strava IDs and
 * string provider IDs are both readable. Locks are per ledger path, never across destinations.
 */
class UploadLedger(private val stateDir: Path) {
    private val file: Path = stateDir.resolve(LEDGER_FILE)
    private val lock = locks.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

    fun get(fileName: String): UploadEntry? = synchronized(lock) {
        readAllUnlocked()[fileName]
    }

    fun readAll(): Map<String, UploadEntry> = synchronized(lock) {
        readAllUnlocked()
    }

    fun record(entry: UploadEntry) = synchronized(lock) {
        val entries = readAllUnlocked().toMutableMap()
        entries[entry.fileName] = entry
        val array = buildJsonArray {
            entries.toSortedMap().values.forEach { add(encodeEntry(it)) }
        }
        writeAtomically(stateDir, file, array.toString())
    }

    /** A replaced file is pending; historical remote identity remains in the ledger. */
    fun current(file: Path): UploadEntry? = get(file.fileName.toString())?.takeIf {
        com.runpro.core.sync.sha256(file) == it.sha256
    }

    private fun readAllUnlocked(): Map<String, UploadEntry> {
        val array = readJsonArray(file) ?: return emptyMap()
        return array.mapNotNull { (it as? JsonObject)?.let(::decodeEntry) }
            .associateBy { it.fileName }
    }

    private fun encodeEntry(entry: UploadEntry): JsonObject = buildJsonObject {
        put("fileName", entry.fileName)
        put("sha256", entry.sha256)
        put("status", entry.status.name)
        entry.uploadId?.let { put("uploadId", it) }
        entry.activityId?.let { put("activityId", it) }
        entry.activityUrl?.let { put("activityUrl", it) }
        entry.error?.let { put("error", it) }
        put("updatedAtEpochMillis", entry.updatedAtEpochMillis)
    }

    private fun decodeEntry(obj: JsonObject): UploadEntry? {
        val fileName = obj.str("fileName")
        val hash = obj.str("sha256")
        val status = obj.str("status")?.let { raw ->
            UploadStatus.entries.firstOrNull { it.name == raw }
        }
        return if (fileName.isNullOrBlank() || hash.isNullOrBlank() || status == null) {
            null
        } else {
            UploadEntry(
                fileName = fileName,
                sha256 = hash,
                status = status,
                uploadId = obj.str("uploadId"),
                activityId = obj.str("activityId"),
                activityUrl = obj.str("activityUrl"),
                error = obj.str("error"),
                updatedAtEpochMillis = obj.longVal("updatedAtEpochMillis") ?: 0L
            )
        }
    }

    private companion object {
        val locks = ConcurrentHashMap<Path, Any>()
        const val LEDGER_FILE = "uploads.json"
    }
}

private fun readJsonArray(file: Path): JsonArray? = readText(file)?.let { raw ->
    try {
        Json.parseToJsonElement(raw).jsonArray
    } catch (@Suppress("SwallowedException") e: SerializationException) {
        null
    } catch (@Suppress("SwallowedException") e: IllegalArgumentException) {
        null
    }
}

private fun readText(file: Path): String? = if (!file.isRegularFile()) {
    null
} else {
    try {
        Files.readString(file, Charsets.UTF_8)
    } catch (@Suppress("SwallowedException") e: IOException) {
        null
    }
}

private fun writeAtomically(stateDir: Path, target: Path, content: String) {
    Files.createDirectories(stateDir)
    val temp = Files.createTempFile(stateDir, ".uploads-", ".tmp")
    try {
        Files.writeString(temp, content, Charsets.UTF_8)
        FileChannel.open(temp, StandardOpenOption.WRITE).use { it.force(true) }
        moveAtomically(temp, target)
        syncDirectory(stateDir)
    } finally {
        Files.deleteIfExists(temp)
    }
}

private fun JsonObject.str(key: String): String? {
    val element = this[key]
    return if (element is JsonPrimitive && element !is JsonNull) element.contentOrNull else null
}

private fun JsonObject.longVal(key: String): Long? {
    val element = this[key]
    return if (element is JsonPrimitive && element !is JsonNull) element.longOrNull else null
}
