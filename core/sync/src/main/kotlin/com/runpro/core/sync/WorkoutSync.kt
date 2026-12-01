package com.runpro.core.sync

import com.runpro.core.model.ModelJson
import com.runpro.core.model.workout.StructuredWorkout
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Result of decoding a Data Layer workout payload on the watch (#154, ADR 0010). */
sealed interface WorkoutPayloadDecodeResult {
    data class Valid(
        val workout: StructuredWorkout,
        val schemaVersion: Int,
        val sentAtEpochMillis: Long? = null
    ) : WorkoutPayloadDecodeResult

    /** The watch recognises the envelope, not this version: reject without crashing. */
    data class UnsupportedVersion(val version: Int) : WorkoutPayloadDecodeResult

    data class Invalid(val reason: String) : WorkoutPayloadDecodeResult
}

/**
 * Wire format and Data Layer paths for sharing workouts from the phone to the watch (#154, ADR 0010).
 *
 * Each workout lives in a `DataClient` item at `/runpro/workouts/<key>` carrying canonical model JSON
 * wrapped with an integer `schemaVersion` and an optional `sentAtEpochMillis` (so resending a workout
 * that was deleted on the watch still changes the DataItem bytes and triggers delivery).
 */
object WorkoutSyncProtocol {
    const val SCHEMA_VERSION = 1
    const val PATH_FILTER = "/runpro/workouts"
    const val PATH_PREFIX = "$PATH_FILTER/"

    /** Wear OS `DataClient` items have a 100 KB payload limit. */
    const val MAX_PAYLOAD_BYTES = 100 * 1024

    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_SENT_AT = "sentAtEpochMillis"
    private const val KEY_WORKOUT = "workout"
    private const val ENCODED_PREFIX = "u-"
    private const val MAX_PLAIN_SEGMENT = 64
    private val PLAIN_SEGMENT = Regex("[A-Za-z0-9_-]+")

    /**
     * Maps a workout [id] to its Data Layer path under [PATH_PREFIX]. Plain slugs stay verbatim
     * (`/runpro/workouts/<id>`); any other id uses reversible UTF-8 hex (`u-<hex>`) so deletions
     * always recover the exact id without URI encoding ambiguity.
     */
    fun pathFor(id: String): String {
        require(id.isNotBlank()) { "Workout id must not be blank" }
        val segment = if (isPlainSegment(id)) {
            id
        } else {
            "$ENCODED_PREFIX${encodeHex(id.toByteArray(Charsets.UTF_8))}"
        }
        return "$PATH_PREFIX$segment"
    }

    /** Recovers the workout id from a Data Layer [path], or null if [path] is not a workout item. */
    fun idFromPath(path: String): String? {
        val segment = path.takeIf { it.startsWith(PATH_PREFIX) }
            ?.removePrefix(PATH_PREFIX)
            ?.takeIf { it.isNotEmpty() && '/' !in it }
            ?: return null
        return if (segment.startsWith(ENCODED_PREFIX)) {
            decodeHexUtf8(segment.removePrefix(ENCODED_PREFIX))?.takeIf { it.isNotBlank() }
        } else {
            segment.takeIf { it.isNotBlank() }
        }
    }

    /** Encodes [workout] as canonical model JSON with [SCHEMA_VERSION]. */
    fun encode(workout: StructuredWorkout, sentAtEpochMillis: Long? = null): ByteArray {
        val payload = buildJsonObject {
            put(KEY_SCHEMA_VERSION, SCHEMA_VERSION)
            if (sentAtEpochMillis != null) put(KEY_SENT_AT, sentAtEpochMillis)
            put(
                KEY_WORKOUT,
                ModelJson.json.encodeToJsonElement(StructuredWorkout.serializer(), workout)
            )
        }.toString().toByteArray(Charsets.UTF_8)
        require(payload.size <= MAX_PAYLOAD_BYTES) {
            "Workout payload (${payload.size} bytes) exceeds the $MAX_PAYLOAD_BYTES-byte Data Layer limit"
        }
        return payload
    }

    /**
     * Decodes a Data Layer payload; never throws. Unknown schema versions yield
     * [WorkoutPayloadDecodeResult.UnsupportedVersion].
     */
    @Suppress("ReturnCount")
    fun decode(bytes: ByteArray): WorkoutPayloadDecodeResult {
        if (bytes.isEmpty()) return WorkoutPayloadDecodeResult.Invalid("Empty payload")
        if (bytes.size > MAX_PAYLOAD_BYTES) {
            return WorkoutPayloadDecodeResult.Invalid("Payload exceeds $MAX_PAYLOAD_BYTES bytes")
        }
        val text = decodeUtf8Strict(bytes)
            ?: return WorkoutPayloadDecodeResult.Invalid("Payload is not valid UTF-8")
        val root = parseJsonObject(text)
            ?: return WorkoutPayloadDecodeResult.Invalid("Payload is not a JSON object")
        val version = parseStrictInt(root[KEY_SCHEMA_VERSION])
            ?: return WorkoutPayloadDecodeResult.Invalid("Missing or invalid $KEY_SCHEMA_VERSION")
        if (version != SCHEMA_VERSION) {
            return WorkoutPayloadDecodeResult.UnsupportedVersion(version)
        }
        val sentAt = parseOptionalLong(root[KEY_SENT_AT])
            ?: return WorkoutPayloadDecodeResult.Invalid("Invalid $KEY_SENT_AT")
        val workoutElement = root[KEY_WORKOUT] as? JsonObject
            ?: return WorkoutPayloadDecodeResult.Invalid("Missing $KEY_WORKOUT object")
        return decodeWorkout(workoutElement, version, sentAt.value)
    }

    private fun decodeWorkout(
        element: JsonObject,
        version: Int,
        sentAtEpochMillis: Long?
    ): WorkoutPayloadDecodeResult = try {
        val workout = ModelJson.json.decodeFromJsonElement(StructuredWorkout.serializer(), element)
        WorkoutPayloadDecodeResult.Valid(workout, version, sentAtEpochMillis)
    } catch (e: SerializationException) {
        WorkoutPayloadDecodeResult.Invalid("Malformed workout: ${firstLine(e.message)}")
    } catch (e: IllegalArgumentException) {
        WorkoutPayloadDecodeResult.Invalid("Invalid workout: ${firstLine(e.message)}")
    }

    private fun isPlainSegment(id: String): Boolean = id.length <= MAX_PLAIN_SEGMENT &&
        PLAIN_SEGMENT.matches(id) &&
        !id.startsWith(ENCODED_PREFIX)
}

/**
 * Applies incoming Data Layer workout events to the watch's [WorkoutLibrary] (#154) using its exact
 * atomic write rules (#153). Never touches a run in progress: runs snapshot their workout at start (R2).
 */
class WorkoutSyncInbox(private val library: WorkoutLibrary) {
    sealed interface Outcome {
        data class Saved(val workout: StructuredWorkout) : Outcome

        data class Deleted(val id: String, val existed: Boolean) : Outcome

        data class Rejected(val path: String, val reason: String) : Outcome

        data class Failed(val path: String, val reason: String) : Outcome

        data class Ignored(val path: String) : Outcome
    }

    @Suppress("ReturnCount")
    fun applyChanged(path: String, payload: ByteArray?): Outcome {
        val pathId = WorkoutSyncProtocol.idFromPath(path) ?: return Outcome.Ignored(path)
        if (payload == null) return Outcome.Rejected(path, "Missing workout payload")
        return when (val decoded = WorkoutSyncProtocol.decode(payload)) {
            is WorkoutPayloadDecodeResult.UnsupportedVersion ->
                Outcome.Rejected(path, "Unsupported workout schema version: ${decoded.version}")

            is WorkoutPayloadDecodeResult.Invalid ->
                Outcome.Rejected(path, decoded.reason)

            is WorkoutPayloadDecodeResult.Valid -> {
                if (decoded.workout.id != pathId) {
                    Outcome.Rejected(
                        path,
                        "Path id '$pathId' does not match workout id '${decoded.workout.id}'"
                    )
                } else {
                    save(path, decoded.workout)
                }
            }
        }
    }

    fun applyDeleted(path: String): Outcome {
        val pathId = WorkoutSyncProtocol.idFromPath(path) ?: return Outcome.Ignored(path)
        return try {
            Outcome.Deleted(pathId, library.delete(pathId))
        } catch (e: IOException) {
            Outcome.Failed(path, e.message ?: "storage error")
        }
    }

    private fun save(path: String, workout: StructuredWorkout): Outcome = try {
        library.save(workout)
        Outcome.Saved(workout)
    } catch (e: IOException) {
        Outcome.Failed(path, e.message ?: "storage error")
    }
}

/** Platform seam for putting and deleting workout items on the Wearable Data Layer. */
interface WorkoutDataTransport {
    /** Writes [payload] to [path]. Throws [IOException] if Play services rejects or times out. */
    fun put(path: String, payload: ByteArray)

    /** Removes the item at [path] so the deletion propagates to the watch. Throws [IOException] on failure. */
    fun delete(path: String)
}

/**
 * Phone-side workout transfer coordinator (#154): encodes workouts with [WorkoutSyncProtocol], pushes
 * them to the Wearable Data Layer through [transport], and records sent workouts in [sentLibrary] so
 * the phone can list and delete them from the watch.
 */
class PhoneWorkoutSender(
    private val sentLibrary: WorkoutLibrary,
    private val transport: WorkoutDataTransport,
    private val clockMillis: () -> Long = System::currentTimeMillis
) {
    sealed interface SendOutcome {
        data class Sent(val workout: StructuredWorkout) : SendOutcome

        data class Failed(val workout: StructuredWorkout, val reason: String) : SendOutcome
    }

    sealed interface DeleteOutcome {
        data class Deleted(val id: String) : DeleteOutcome

        data class Failed(val id: String, val reason: String) : DeleteOutcome
    }

    fun sentWorkouts(): List<StructuredWorkout> = sentLibrary.load().workouts

    fun send(workout: StructuredWorkout): SendOutcome = try {
        val path = WorkoutSyncProtocol.pathFor(workout.id)
        val payload = WorkoutSyncProtocol.encode(workout, sentAtEpochMillis = clockMillis())
        transport.put(path, payload)
        sentLibrary.save(workout)
        SendOutcome.Sent(workout)
    } catch (e: IOException) {
        SendOutcome.Failed(workout, e.message ?: "Transfer failed")
    } catch (e: IllegalArgumentException) {
        SendOutcome.Failed(workout, e.message ?: "Invalid workout")
    }

    fun sendAll(workouts: List<StructuredWorkout>): List<SendOutcome> = workouts.map(::send)

    fun deleteFromWatch(id: String): DeleteOutcome = try {
        transport.delete(WorkoutSyncProtocol.pathFor(id))
        sentLibrary.delete(id)
        DeleteOutcome.Deleted(id)
    } catch (e: IOException) {
        DeleteOutcome.Failed(id, e.message ?: "Delete failed")
    }
}

private const val HEX_RADIX = 16

private class OptionalLong(val value: Long?)

private fun parseJsonObject(text: String): JsonObject? = try {
    ModelJson.json.parseToJsonElement(text) as? JsonObject
} catch (_: SerializationException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

private fun parseStrictInt(element: JsonElement?): Int? =
    (element as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

private fun parseOptionalLong(element: JsonElement?): OptionalLong? = when (element) {
    null, JsonNull -> OptionalLong(null)
    is JsonPrimitive if !element.isString -> element.longOrNull?.let(::OptionalLong)
    else -> null
}

private fun encodeHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

private fun decodeHexUtf8(hex: String): String? {
    val pairs = hex.takeIf { it.isNotEmpty() && it.length % 2 == 0 }?.chunked(2) ?: return null
    val values = pairs.mapNotNull { it.toIntOrNull(HEX_RADIX) }
    return if (values.size == pairs.size) {
        decodeUtf8Strict(ByteArray(values.size) { values[it].toByte() })
    } else {
        null
    }
}

internal fun decodeUtf8Strict(bytes: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (_: CharacterCodingException) {
    null
}

private fun firstLine(message: String?): String =
    message.orEmpty().lineSequence().firstOrNull().orEmpty()
