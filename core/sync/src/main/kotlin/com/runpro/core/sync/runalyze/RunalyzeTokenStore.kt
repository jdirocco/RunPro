package com.runpro.core.sync.runalyze

import com.runpro.core.model.io.moveAtomically
import com.runpro.core.sync.syncDirectory
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.isRegularFile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Runalyze Personal API credentials with redacted [toString] so logs and diagnostics never leak
 * the personal token.
 */
data class RunalyzeCredentials(val token: String) {
    val isValid: Boolean
        get() = token.isNotBlank()

    override fun toString(): String = "RunalyzeCredentials(configured=$isValid)"
}

interface RunalyzeTokenStore {
    fun read(): RunalyzeCredentials?
    fun save(credentials: RunalyzeCredentials)
    fun clear()
}

/**
 * App-private file-backed token store using atomic temp-file replacement, fsync, and owner-only
 * POSIX permissions under `files/runalyze/token.json`.
 */
class FileRunalyzeTokenStore(private val stateDir: Path) : RunalyzeTokenStore {
    private val file: Path = stateDir.resolve(TOKEN_FILE)
    private val lock = locks.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

    override fun read(): RunalyzeCredentials? = synchronized(lock) {
        val token = readToken(file)
        token?.let(::RunalyzeCredentials)
    }

    override fun save(credentials: RunalyzeCredentials) = synchronized(lock) {
        val trimmed = credentials.token.trim()
        require(trimmed.isNotEmpty()) { "Runalyze token must not be blank" }
        val json = buildJsonObject {
            put("token", trimmed)
        }.toString()
        writeAtomically(stateDir, file, json)
    }

    override fun clear() = synchronized(lock) {
        if (Files.deleteIfExists(file) && Files.isDirectory(stateDir)) {
            syncDirectory(stateDir)
        }
    }

    private companion object {
        val locks = ConcurrentHashMap<Path, Any>()
        const val TOKEN_FILE = "token.json"
    }
}

private fun readToken(file: Path): String? = readJsonObject(file)?.let { obj ->
    val element = obj["token"]
    val value = if (element is JsonPrimitive &&
        element !is JsonNull
    ) {
        element.contentOrNull
    } else {
        null
    }
    value?.trim()?.takeIf(String::isNotEmpty)
}

private fun readJsonObject(file: Path): JsonObject? = readText(file)?.let { raw ->
    try {
        Json.parseToJsonElement(raw).jsonObject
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
    val temp = Files.createTempFile(stateDir, ".runalyze-token-", ".tmp")
    try {
        restrictOwnerOnly(temp)
        Files.writeString(temp, content, Charsets.UTF_8)
        FileChannel.open(temp, StandardOpenOption.WRITE).use { it.force(true) }
        moveAtomically(temp, target)
        syncDirectory(stateDir)
    } finally {
        Files.deleteIfExists(temp)
    }
}

@Suppress("SwallowedException")
private fun restrictOwnerOnly(path: Path) {
    try {
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
    } catch (e: UnsupportedOperationException) {
        // Non-POSIX filesystem.
    } catch (e: IOException) {
        // Best effort when POSIX permissions are unavailable.
    }
}
