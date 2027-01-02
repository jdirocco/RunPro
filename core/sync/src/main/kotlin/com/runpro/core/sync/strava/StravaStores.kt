package com.runpro.core.sync.strava

import com.runpro.core.model.io.moveAtomically
import com.runpro.core.sync.FitRunSummaryCache
import com.runpro.core.sync.export.AutoUploadPreferences
import com.runpro.core.sync.export.UploadEntry
import com.runpro.core.sync.export.UploadLedger
import com.runpro.core.sync.export.UploadStatus
import com.runpro.core.sync.syncDirectory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.isRegularFile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

interface StravaTokenStore {
    fun read(): StravaTokens?
    fun save(tokens: StravaTokens)
    fun clear()
}

interface StravaPreferencesStore {
    fun read(): StravaPreferences
    fun save(preferences: StravaPreferences)
}

/** The OAuth `state` of the authorization currently in the browser; single use. */
interface StravaPendingAuthStore {
    fun read(): String?
    fun save(state: String)
    fun clear()
}

data class StravaStores(
    val tokens: StravaTokenStore,
    val preferences: StravaPreferencesStore,
    val ledger: StravaUploadLedger,
    val pendingAuth: StravaPendingAuthStore,
    val summaryCache: FitRunSummaryCache = FitRunSummaryCache()
) {
    companion object {
        fun fileBacked(stateDir: Path): StravaStores = StravaStores(
            tokens = FileStravaTokenStore(stateDir),
            preferences = FileStravaPreferencesStore(stateDir),
            ledger = StravaUploadLedger(stateDir),
            pendingAuth = FileStravaPendingAuthStore(stateDir),
            summaryCache = FitRunSummaryCache(stateDir = stateDir)
        )
    }
}

/**
 * Keeps the pending OAuth state on disk: the browser or Strava app round trip can outlive the process.
 */
class FileStravaPendingAuthStore(private val stateDir: Path) : StravaPendingAuthStore {
    private val file: Path = stateDir.resolve(PENDING_FILE)

    override fun read(): String? = synchronized(LOCK) {
        readJsonObject(file)?.str("state")?.takeIf(String::isNotBlank)
    }

    override fun save(state: String) = synchronized(LOCK) {
        writeAtomically(
            stateDir,
            file,
            buildJsonObject {
                put("state", state)
            }.toString(),
            ownerOnly = true
        )
    }

    override fun clear() = synchronized(LOCK) {
        if (Files.deleteIfExists(file)) syncDirectory(stateDir)
    }

    private companion object {
        val LOCK = Any()
        const val PENDING_FILE = "oauth-state.json"
    }
}

/**
 * App-private file-backed token store using atomic temp-file replacement and owner-only permissions.
 */
class FileStravaTokenStore(private val stateDir: Path) : StravaTokenStore {
    private val file: Path = stateDir.resolve(TOKENS_FILE)

    override fun read(): StravaTokens? = synchronized(LOCK) {
        val obj = readJsonObject(file) ?: return null
        val access = obj.str("accessToken")
        val refresh = obj.str("refreshToken")
        val expiresAt = obj.longVal("expiresAtEpochSeconds")
        if (access.isNullOrBlank() || refresh.isNullOrBlank() || expiresAt == null) {
            null
        } else {
            StravaTokens(
                accessToken = access,
                refreshToken = refresh,
                expiresAtEpochSeconds = expiresAt,
                scope = obj.str("scope") ?: StravaConfig.REQUIRED_SCOPE,
                athleteId = obj.longVal("athleteId"),
                athleteName = obj.str("athleteName")
            )
        }
    }

    override fun save(tokens: StravaTokens) = synchronized(LOCK) {
        val json = buildJsonObject {
            put("accessToken", tokens.accessToken)
            put("refreshToken", tokens.refreshToken)
            put("expiresAtEpochSeconds", tokens.expiresAtEpochSeconds)
            put("scope", tokens.scope)
            tokens.athleteId?.let { put("athleteId", it) }
            tokens.athleteName?.let { put("athleteName", it) }
        }
        writeAtomically(stateDir, file, json.toString(), ownerOnly = true)
    }

    override fun clear() = synchronized(LOCK) {
        Files.deleteIfExists(file)
        if (Files.isDirectory(stateDir)) syncDirectory(stateDir)
    }

    private companion object {
        val LOCK = Any()
        const val TOKENS_FILE = "tokens.json"
    }
}

/**
 * Atomic file-backed Strava preferences (auto-upload defaults to false / opt-in).
 */
class FileStravaPreferencesStore(stateDir: Path) : StravaPreferencesStore {
    private val preferences = AutoUploadPreferences(stateDir)
    override fun read(): StravaPreferences = StravaPreferences(preferences.read())
    override fun save(preferences: StravaPreferences) =
        this.preferences.save(preferences.autoUpload)
}

/** Compatibility facade over the shared ledger; existing Strava files and identities are retained. */
class StravaUploadLedger(stateDir: Path) {
    private val ledger = UploadLedger(stateDir)

    fun get(fileName: String): StravaLedgerEntry? = ledger.get(fileName)?.toStrava()
    fun readAll(): Map<String, StravaLedgerEntry> = ledger.readAll().mapValues {
        it.value.toStrava()
    }
    fun record(entry: StravaLedgerEntry) = ledger.record(
        UploadEntry(
            fileName = entry.fileName,
            sha256 = entry.sha256,
            status = UploadStatus.valueOf(entry.status.name),
            uploadId = entry.uploadId?.toString(),
            activityId = entry.activityId?.toString(),
            error = entry.error,
            updatedAtEpochMillis = entry.updatedAtEpochMillis
        )
    )

    private fun UploadEntry.toStrava() = StravaLedgerEntry(
        fileName,
        sha256,
        StravaUploadStatus.valueOf(status.name),
        uploadId?.toLongOrNull(),
        activityId?.toLongOrNull(),
        error,
        updatedAtEpochMillis
    )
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

private fun writeAtomically(stateDir: Path, target: Path, content: String, ownerOnly: Boolean) {
    Files.createDirectories(stateDir)
    val temp = Files.createTempFile(stateDir, ".strava-", ".tmp")
    try {
        if (ownerOnly) restrictOwnerOnly(temp)
        Files.writeString(temp, content, Charsets.UTF_8)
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

private fun JsonObject.str(key: String): String? {
    val element = this[key]
    return if (element is JsonPrimitive && element !is JsonNull) element.contentOrNull else null
}

private fun JsonObject.longVal(key: String): Long? {
    val element = this[key]
    return if (element is JsonPrimitive && element !is JsonNull) element.longOrNull else null
}
