package com.runpro.core.sync

import com.runpro.core.fit.FitActivity
import com.runpro.core.fit.FitDecoder
import com.runpro.core.fit.FitFormatException
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Pace
import com.runpro.core.model.Speed
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val MILLIS_PER_SECOND = 1000.0

// FIT DateTime.MIN (0x10000000 s past 1989-12-31T00:00:00Z = 1998-07-04T06:20:16Z).
// Smaller FIT timestamps are relative to device power-on rather than UTC wall clock.
private const val MIN_FIT_UTC_EPOCH_MILLIS = 899_533_216_000L

/**
 * Compact summary extracted from a received FIT activity file for display on the phone (#205).
 *
 * Metrics are null when absent in the FIT session or when the file cannot be decoded.
 * [startedAtEpochMillis] resolves FIT `session.start_time`, first lap `start_time`,
 * `file_id.time_created`, `session.timestamp`, and finally the file's last-modified time.
 */
data class FitRunSummary(
    val startedAtEpochMillis: Long? = null,
    val workoutName: String? = null,
    val distance: Distance? = null,
    val duration: Duration? = null,
    val averagePace: Pace? = null,
    val averageHeartRate: HeartRate? = null
)

/** Pure-Kotlin extractor that reads a FIT file's summary messages in a single pass. */
object FitRunSummaryExtractor {
    fun extract(file: Path): FitRunSummary {
        val fallbackMillis = fileLastModifiedMillis(file)
        val bytes = try {
            Files.readAllBytes(file)
        } catch (@Suppress("SwallowedException") e: IOException) {
            return FitRunSummary(startedAtEpochMillis = fallbackMillis)
        }
        return extract(bytes, fallbackTimestampMillis = fallbackMillis)
    }

    fun extract(bytes: ByteArray, fallbackTimestampMillis: Long? = null): FitRunSummary {
        val activity = try {
            FitDecoder.decodeSummary(bytes)
        } catch (@Suppress("SwallowedException") e: FitFormatException) {
            return FitRunSummary(startedAtEpochMillis = fallbackTimestampMillis)
        }
        return fromActivity(activity, fallbackTimestampMillis)
    }

    internal fun fromActivity(
        activity: FitActivity,
        fallbackTimestampMillis: Long? = null
    ): FitRunSummary {
        val session = activity.session
        val startedAt = session?.startMillis.validFitTimestamp()
            ?: activity.laps.firstOrNull()?.startMillis.validFitTimestamp()
            ?: activity.timeCreatedMillis.validFitTimestamp()
            ?: session?.endMillis.validFitTimestamp()
            ?: fallbackTimestampMillis
        val workoutName = activity.workouts
            .firstOrNull()
            ?.name
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val distance = session?.distanceMeters
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let(::Distance)
        val duration = resolveDuration(activity)
        val averagePace = resolvePace(duration, distance, session?.averageSpeedMetersPerSecond)
        val averageHeartRate = session?.averageHeartRateBpm
            ?.takeIf { it in 1..HeartRate.MAX_BPM }
            ?.let(::HeartRate)
        return FitRunSummary(
            startedAtEpochMillis = startedAt,
            workoutName = workoutName,
            distance = distance,
            duration = duration,
            averagePace = averagePace,
            averageHeartRate = averageHeartRate
        )
    }

    private fun resolveDuration(activity: FitActivity): Duration? {
        val session = activity.session
        val seconds = session?.timerSeconds?.takeIf { it.isFinite() && it > 0.0 }
            ?: session?.elapsedSeconds?.takeIf { it.isFinite() && it > 0.0 }
            ?: activity.activityTimerSeconds?.takeIf { it.isFinite() && it > 0.0 }
        return seconds?.let { (it * MILLIS_PER_SECOND).roundToLong().milliseconds }
    }

    private fun resolvePace(
        duration: Duration?,
        distance: Distance?,
        fallbackSpeed: Double?
    ): Pace? = if (duration != null && duration.isPositive() && distance != null) {
        Speed(distance.meters / duration.toDouble(DurationUnit.SECONDS)).pace()
    } else {
        fallbackSpeed?.takeIf { it.isFinite() && it > 0.0 }?.let(::Speed)?.pace()
    }
}

/**
 * File-stamp-keyed cache for [FitRunSummary] (#205).
 *
 * Keeps summaries in memory and optionally persists them atomically to `<stateDir>/run-summaries.json`
 * so reopening the phone app never reparses unchanged FIT files. Any file whose size or modification
 * time changes is decoded again; deleted files are pruned; corrupt cache files are silently rebuilt.
 */
class FitRunSummaryCache(
    private val stateDir: Path? = null,
    private val extractor: (Path) -> FitRunSummary = FitRunSummaryExtractor::extract
) {
    private data class Stamp(val size: Long, val modifiedMillis: Long)
    private data class CachedEntry(val stamp: Stamp, val summary: FitRunSummary)

    private val lock = Any()
    private val cacheFile: Path? = stateDir?.resolve(CACHE_FILE)
    private var loaded = false
    private val entries = mutableMapOf<String, CachedEntry>()

    fun resolveAll(files: List<Path>): Map<String, FitRunSummary> = synchronized(lock) {
        ensureLoadedUnlocked()
        var dirty = false
        val result = LinkedHashMap<String, FitRunSummary>(files.size)
        val presentNames = HashSet<String>(files.size)

        for (file in files) {
            val fileName = file.name
            presentNames += fileName
            val stamp = stampOrNull(file)
            val cached = entries[fileName]
            val summary = if (stamp != null && cached != null && cached.stamp == stamp) {
                cached.summary
            } else {
                extractor(file).also { decoded ->
                    if (stamp != null) {
                        entries[fileName] = CachedEntry(stamp, decoded)
                        dirty = true
                    }
                }
            }
            result[fileName] = summary
        }

        if (entries.keys.retainAll(presentNames)) {
            dirty = true
        }
        if (dirty) {
            persistBestEffortUnlocked()
        }
        result
    }

    private fun ensureLoadedUnlocked() {
        if (loaded) return
        loaded = true
        val file = cacheFile ?: return
        entries.putAll(readPersistedEntries(file))
    }

    @Suppress("SwallowedException")
    private fun persistBestEffortUnlocked() {
        val dir = stateDir ?: return
        val target = cacheFile ?: return
        val payload = encodeCache(entries)
        try {
            Files.createDirectories(dir)
            val temp = Files.createTempFile(dir, ".summaries-", ".tmp")
            try {
                Files.writeString(temp, payload, Charsets.UTF_8)
                moveIntoPlace(temp, target)
                syncDirectory(dir)
            } finally {
                Files.deleteIfExists(temp)
            }
        } catch (e: IOException) {
            // Cache persistence is best-effort: keep in-memory results without failing listRuns().
        }
    }

    private fun encodeCache(map: Map<String, CachedEntry>): String = buildJsonObject {
        put("version", CACHE_VERSION)
        put(
            "entries",
            buildJsonArray {
                map.toSortedMap().forEach { (fileName, entry) ->
                    add(encodeEntry(fileName, entry))
                }
            }
        )
    }.toString()

    private fun encodeEntry(fileName: String, entry: CachedEntry): JsonObject = buildJsonObject {
        put("fileName", fileName)
        put("size", entry.stamp.size)
        put("modifiedMillis", entry.stamp.modifiedMillis)
        entry.summary.startedAtEpochMillis?.let { put("startedAtEpochMillis", it) }
        entry.summary.workoutName?.let { put("workoutName", it) }
        entry.summary.distance?.let { put("distanceMeters", it.meters) }
        entry.summary.duration?.let { put("durationMillis", it.inWholeMilliseconds) }
        entry.summary.averagePace?.let { put("averagePaceSecondsPerKm", it.secondsPerKilometer) }
        entry.summary.averageHeartRate?.let { put("averageHeartRateBpm", it.bpm) }
    }

    private fun readPersistedEntries(file: Path): Map<String, CachedEntry> {
        val root = readJsonObject(file)?.takeIf { it.intVal("version") == CACHE_VERSION }
        val array = root?.get("entries")?.let { element ->
            try {
                element.jsonArray
            } catch (@Suppress("SwallowedException") e: IllegalArgumentException) {
                null
            }
        }
        return array.orEmpty()
            .mapNotNull { element -> (element as? JsonObject)?.let(::decodeEntry) }
            .toMap()
    }

    private fun decodeEntry(obj: JsonObject): Pair<String, CachedEntry>? {
        val fileName = obj.str("fileName")?.takeIf { it.isNotBlank() }
        val stamp = decodeStamp(obj)
        return if (fileName == null || stamp == null) {
            null
        } else {
            val summary = FitRunSummary(
                startedAtEpochMillis = obj.longVal("startedAtEpochMillis"),
                workoutName = obj.str("workoutName")?.takeIf { it.isNotBlank() },
                distance = obj.doubleVal("distanceMeters")
                    ?.takeIf { it.isFinite() && it > 0.0 }
                    ?.let(::Distance),
                duration = obj.longVal("durationMillis")
                    ?.takeIf { it > 0L }
                    ?.milliseconds,
                averagePace = obj.doubleVal("averagePaceSecondsPerKm")
                    ?.takeIf { it.isFinite() && it > 0.0 }
                    ?.let(::Pace),
                averageHeartRate = obj.intVal("averageHeartRateBpm")
                    ?.takeIf { it in 1..HeartRate.MAX_BPM }
                    ?.let(::HeartRate)
            )
            fileName to CachedEntry(stamp, summary)
        }
    }

    private fun decodeStamp(obj: JsonObject): Stamp? {
        val size = obj.longVal("size")?.takeIf { it >= 0L }
        val modifiedMillis = obj.longVal("modifiedMillis")
        return if (size != null && modifiedMillis != null) Stamp(size, modifiedMillis) else null
    }

    @Suppress("SwallowedException")
    private fun stampOrNull(file: Path): Stamp? = try {
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
        Stamp(attributes.size(), attributes.lastModifiedTime().toMillis())
    } catch (e: IOException) {
        null
    }

    private companion object {
        const val CACHE_FILE = "run-summaries.json"
        const val CACHE_VERSION = 1
    }
}

private fun Long?.validFitTimestamp(): Long? = this?.takeIf { it >= MIN_FIT_UTC_EPOCH_MILLIS }

@Suppress("SwallowedException")
private fun fileLastModifiedMillis(file: Path): Long? = try {
    Files.getLastModifiedTime(file).toMillis().takeIf { it > 0L }
} catch (e: IOException) {
    null
}

private fun moveIntoPlace(temp: Path, target: Path) {
    try {
        Files.move(
            temp,
            target,
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )
    } catch (@Suppress("SwallowedException") e: AtomicMoveNotSupportedException) {
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun readJsonObject(file: Path): JsonObject? = readTextOrNull(file)?.let { raw ->
    try {
        Json.parseToJsonElement(raw).jsonObject
    } catch (@Suppress("SwallowedException") e: SerializationException) {
        null
    } catch (@Suppress("SwallowedException") e: IllegalArgumentException) {
        null
    }
}

private fun readTextOrNull(file: Path): String? = if (!file.isRegularFile()) {
    null
} else {
    try {
        Files.readString(file, Charsets.UTF_8)
    } catch (@Suppress("SwallowedException") e: IOException) {
        null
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

private fun JsonObject.intVal(key: String): Int? {
    val element = this[key]
    return if (element is JsonPrimitive && element !is JsonNull) element.intOrNull else null
}

private fun JsonObject.doubleVal(key: String): Double? {
    val element = this[key]
    return if (element is JsonPrimitive && element !is JsonNull) element.doubleOrNull else null
}
