package com.runpro.core.sync.intervals

import com.runpro.core.model.io.moveAtomically
import com.runpro.core.sync.export.AutoUploadPreferences
import com.runpro.core.sync.syncDirectory
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

class IntervalsCredentials(val athleteId: String, val apiKey: String) {
    init {
        require(athleteId.matches(Regex("[0-9]+"))) { "Invalid athlete ID" }
        require(apiKey.isNotBlank() && apiKey.none { it.isISOControl() }) { "Invalid API key" }
    }

    override fun toString(): String = "IntervalsCredentials([redacted])"
}

/** App-private, atomic credentials. Android backup and device transfer exclude all app files. */
class IntervalsCredentialsStore(private val stateDir: Path) {
    private val file = stateDir.resolve("credentials.json")
    private val athleteFile = stateDir.resolve("athlete-id")

    @Suppress("SwallowedException")
    fun read(): IntervalsCredentials? = try {
        if (!Files.isRegularFile(file)) {
            null
        } else {
            val json = Json.parseToJsonElement(Files.readString(file)) as? JsonObject
            val athlete = (json?.get("athleteId") as? JsonPrimitive)?.contentOrNull
            val key = (json?.get("apiKey") as? JsonPrimitive)?.contentOrNull
            if (athlete == null || key == null) null else IntervalsCredentials(athlete, key)
        }
    } catch (error: IOException) {
        null
    } catch (error: SerializationException) {
        null
    } catch (error: IllegalArgumentException) {
        null
    }

    fun save(credentials: IntervalsCredentials) {
        Files.createDirectories(stateDir)
        val previousAthlete = if (Files.isRegularFile(athleteFile)) {
            Files.readString(athleteFile)
        } else {
            read()?.athleteId
        }
        if (previousAthlete != credentials.athleteId) {
            // Disconnect first: failed account changes must never use old credentials with new state.
            clear()
            Files.deleteIfExists(stateDir.resolve("uploads.json"))
            AutoUploadPreferences(stateDir).save(false)
            writeAtomically(athleteFile, credentials.athleteId)
        }
        writeAtomically(
            file,
            buildJsonObject {
                put("athleteId", credentials.athleteId)
                put("apiKey", credentials.apiKey)
            }.toString()
        )
    }

    private fun writeAtomically(target: Path, content: String) {
        val temp = Files.createTempFile(stateDir, ".credentials-", ".tmp")
        try {
            restrictOwnerOnly(temp)
            Files.writeString(temp, content)
            FileChannel.open(temp, StandardOpenOption.WRITE).use { it.force(true) }
            moveAtomically(temp, target)
            syncDirectory(stateDir)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    fun clear() {
        if (Files.deleteIfExists(file)) syncDirectory(stateDir)
    }
}

private fun restrictOwnerOnly(path: Path) {
    try {
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
    } catch (@Suppress("SwallowedException") error: UnsupportedOperationException) {
        // App-private Android storage remains the access boundary on non-POSIX filesystems.
    }
}
