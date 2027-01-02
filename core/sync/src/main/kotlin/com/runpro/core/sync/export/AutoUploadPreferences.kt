package com.runpro.core.sync.export

import com.runpro.core.model.io.moveAtomically
import com.runpro.core.sync.syncDirectory
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Opt-in defaults to false. Keeps the existing Strava preferences.json shape. Worker-confined. */
class AutoUploadPreferences(private val stateDir: Path) {
    private val file = stateDir.resolve("preferences.json")
    fun read(): Boolean = try {
        if (!Files.isRegularFile(file)) {
            false
        } else {
            val json = Json.parseToJsonElement(Files.readString(file)) as? JsonObject
            (json?.get("autoUpload") as? JsonPrimitive)?.booleanOrNull ?: false
        }
    } catch (@Suppress("SwallowedException") error: IOException) {
        false
    } catch (@Suppress("SwallowedException") error: SerializationException) {
        false
    } catch (@Suppress("SwallowedException") error: IllegalArgumentException) {
        false
    }

    fun save(enabled: Boolean) {
        Files.createDirectories(stateDir)
        val temp = Files.createTempFile(stateDir, ".preferences-", ".tmp")
        try {
            Files.writeString(temp, "{\"autoUpload\":$enabled}")
            FileChannel.open(temp, StandardOpenOption.WRITE).use { it.force(true) }
            moveAtomically(temp, file)
            syncDirectory(stateDir)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
