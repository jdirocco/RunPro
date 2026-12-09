package com.runpro.core.sync

import com.runpro.core.model.DataScreens
import com.runpro.core.model.ImuMode
import com.runpro.core.model.ModelJson
import com.runpro.core.model.RunSettings
import com.runpro.core.model.WorkoutSettings
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Which device wrote a [WatchConfigSnapshot] (ADR 0038). */
enum class ConfigOrigin { WATCH, PHONE }

/**
 * The watch settings the phone may edit (ADR 0038): run settings, auto-lap distance (null disables it),
 * data pages and IMU capture. BLE pairings and the selected workout stay watch-local.
 */
data class WatchConfig(
    val runSettings: RunSettings = RunSettings(),
    val autoLapMeters: Double? = WorkoutSettings.DEFAULT_AUTO_LAP_METERS,
    val dataScreens: DataScreens = DataScreens.DEFAULT,
    val imuMode: ImuMode = ImuMode.DEFAULT
) {
    init {
        require(autoLapMeters == null || (autoLapMeters.isFinite() && autoLapMeters > 0)) {
            "Invalid auto-lap distance: $autoLapMeters"
        }
    }

    /** [settings] with this configuration; the selected workout is kept. */
    fun applyTo(settings: WorkoutSettings): WorkoutSettings =
        settings.copy(autoLapMeters = autoLapMeters, runSettings = runSettings)

    companion object {
        fun of(settings: WorkoutSettings, dataScreens: DataScreens, imuMode: ImuMode) = WatchConfig(
            runSettings = settings.runSettings,
            autoLapMeters = settings.autoLapMeters,
            dataScreens = dataScreens,
            imuMode = imuMode
        )
    }
}

/** One versioned configuration, stamped by the device that wrote it (Last-Write-Wins, ADR 0038). */
data class WatchConfigSnapshot(
    val config: WatchConfig,
    val updatedAtEpochMillis: Long,
    val origin: ConfigOrigin,
    val schemaVersion: Int = WatchConfigSyncProtocol.SCHEMA_VERSION
) {
    init {
        require(updatedAtEpochMillis > 0) { "Timestamp must be positive" }
    }
}

sealed interface WatchConfigDecodeResult {
    data class Valid(val snapshot: WatchConfigSnapshot) : WatchConfigDecodeResult

    /** A well-formed envelope from a newer (or older) app: rejected, never half-applied. */
    data class UnsupportedVersion(val version: Int) : WatchConfigDecodeResult

    data class Invalid(val reason: String) : WatchConfigDecodeResult
}

/**
 * Wire format of the watch configuration (#223, ADR 0038): each device keeps one `DataClient` item at
 * [PATH] holding canonical JSON (fixed key order, every value explicit):
 *
 * ```
 * {"schemaVersion":1,"updatedAtEpochMillis":…,"origin":"WATCH"|"PHONE",
 *  "runSettings":{…},"autoLap":{"meters":1000.0|null},"dataScreens":{"pages":[[…]]},"imuMode":"…"}
 * ```
 *
 * Unknown keys are ignored; an unknown `schemaVersion`, a missing section or any value the model rejects
 * makes the whole payload invalid.
 */
object WatchConfigSyncProtocol {
    const val SCHEMA_VERSION = 1
    const val PATH = "/runpro/config/watch"
    const val MAX_PAYLOAD_BYTES = 10 * 1024

    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_UPDATED_AT = "updatedAtEpochMillis"
    private const val KEY_ORIGIN = "origin"
    private const val KEY_RUN_SETTINGS = "runSettings"
    private const val KEY_AUTO_LAP = "autoLap"
    private const val KEY_AUTO_LAP_METERS = "meters"
    private const val KEY_DATA_SCREENS = "dataScreens"
    private const val KEY_IMU_MODE = "imuMode"

    fun encode(snapshot: WatchConfigSnapshot): ByteArray {
        val bytes = toJson(snapshot).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_PAYLOAD_BYTES) {
            "Config payload (${bytes.size} bytes) exceeds $MAX_PAYLOAD_BYTES bytes"
        }
        return bytes
    }

    /** Never throws. */
    @Suppress("ReturnCount")
    fun decode(bytes: ByteArray): WatchConfigDecodeResult {
        if (bytes.isEmpty()) return WatchConfigDecodeResult.Invalid("Empty payload")
        if (bytes.size > MAX_PAYLOAD_BYTES) {
            return WatchConfigDecodeResult.Invalid("Payload exceeds $MAX_PAYLOAD_BYTES bytes")
        }
        val text = decodeUtf8Strict(bytes)
            ?: return WatchConfigDecodeResult.Invalid("Payload is not valid UTF-8")
        val root = parseObject(text)
            ?: return WatchConfigDecodeResult.Invalid("Payload is not a JSON object")
        return fromJson(root)
    }

    internal fun toJson(snapshot: WatchConfigSnapshot): JsonObject = buildJsonObject {
        val config = snapshot.config
        put(KEY_SCHEMA_VERSION, snapshot.schemaVersion)
        put(KEY_UPDATED_AT, snapshot.updatedAtEpochMillis)
        put(KEY_ORIGIN, snapshot.origin.name)
        put(KEY_RUN_SETTINGS, model(RunSettings.serializer(), config.runSettings))
        put(KEY_AUTO_LAP, buildJsonObject { put(KEY_AUTO_LAP_METERS, config.autoLapMeters) })
        put(KEY_DATA_SCREENS, model(DataScreens.serializer(), config.dataScreens))
        put(KEY_IMU_MODE, config.imuMode.name)
    }

    @Suppress("ReturnCount")
    internal fun fromJson(root: JsonObject): WatchConfigDecodeResult {
        val version = strictNumber(root[KEY_SCHEMA_VERSION])?.intOrNull
            ?: return WatchConfigDecodeResult.Invalid("Missing or invalid $KEY_SCHEMA_VERSION")
        if (version != SCHEMA_VERSION) return WatchConfigDecodeResult.UnsupportedVersion(version)
        val updatedAt = strictNumber(root[KEY_UPDATED_AT])?.longOrNull?.takeIf { it > 0 }
            ?: return WatchConfigDecodeResult.Invalid("Missing or invalid $KEY_UPDATED_AT")
        val origin = enumValue<ConfigOrigin>(root[KEY_ORIGIN])
            ?: return WatchConfigDecodeResult.Invalid("Missing or invalid $KEY_ORIGIN")
        val imuMode = enumValue<ImuMode>(root[KEY_IMU_MODE])
            ?: return WatchConfigDecodeResult.Invalid("Missing or invalid $KEY_IMU_MODE")
        val autoLap = root[KEY_AUTO_LAP] as? JsonObject
            ?: return WatchConfigDecodeResult.Invalid("Missing $KEY_AUTO_LAP object")
        val meters = autoLap[KEY_AUTO_LAP_METERS]
        val autoLapMeters = when {
            meters == JsonNull -> null

            else -> strictNumber(meters)?.doubleOrNull
                ?: return WatchConfigDecodeResult.Invalid("Missing or invalid auto-lap distance")
        }
        val runSettings = root[KEY_RUN_SETTINGS] as? JsonObject
            ?: return WatchConfigDecodeResult.Invalid("Missing $KEY_RUN_SETTINGS object")
        val dataScreens = root[KEY_DATA_SCREENS] as? JsonObject
            ?: return WatchConfigDecodeResult.Invalid("Missing $KEY_DATA_SCREENS object")
        return try {
            val config = WatchConfig(
                runSettings = ModelJson.json.decodeFromJsonElement(
                    RunSettings.serializer(),
                    runSettings
                ),
                autoLapMeters = autoLapMeters,
                dataScreens = ModelJson.json.decodeFromJsonElement(
                    DataScreens.serializer(),
                    dataScreens
                ),
                imuMode = imuMode
            )
            WatchConfigDecodeResult.Valid(WatchConfigSnapshot(config, updatedAt, origin, version))
        } catch (e: SerializationException) {
            WatchConfigDecodeResult.Invalid("Malformed config: ${firstLine(e.message)}")
        } catch (e: IllegalArgumentException) {
            WatchConfigDecodeResult.Invalid("Invalid config: ${firstLine(e.message)}")
        }
    }

    private fun <T> model(serializer: KSerializer<T>, value: T): JsonElement =
        ModelJson.json.encodeToJsonElement(serializer, value)

    private inline fun <reified E : Enum<E>> enumValue(element: JsonElement?): E? {
        val name = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        return enumValues<E>().firstOrNull { it.name == name }
    }
}

/**
 * What one device remembers (ADR 0038): [last] is the snapshot it last applied or wrote (null on a fresh
 * install), [published] whether its own Data Layer item already carries [last], and [pending] a newer
 * snapshot that arrived during a run and waits until the run is over (watch only, R1/R2/R4).
 */
data class WatchConfigSyncState(
    val last: WatchConfigSnapshot? = null,
    val pending: WatchConfigSnapshot? = null,
    val published: Boolean = false
) {
    /** Stored form; [decode] reads it back. */
    fun encode(): String = buildJsonObject {
        put(KEY_LAST, last?.let(WatchConfigSyncProtocol::toJson) ?: JsonNull)
        put(KEY_PENDING, pending?.let(WatchConfigSyncProtocol::toJson) ?: JsonNull)
        put(KEY_PUBLISHED, published)
    }.toString()

    companion object {
        private const val KEY_LAST = "last"
        private const val KEY_PENDING = "pending"
        private const val KEY_PUBLISHED = "published"

        /** A missing or corrupt store is a device without sync history. */
        fun decode(text: String?): WatchConfigSyncState {
            val root = text?.let(::parseObject) ?: return WatchConfigSyncState()
            return WatchConfigSyncState(
                last = storedSnapshot(root[KEY_LAST]),
                pending = storedSnapshot(root[KEY_PENDING]),
                published = (root[KEY_PUBLISHED] as? JsonPrimitive)?.booleanOrNull ?: false
            )
        }

        private fun storedSnapshot(element: JsonElement?): WatchConfigSnapshot? =
            (element as? JsonObject)?.let {
                (WatchConfigSyncProtocol.fromJson(it) as? WatchConfigDecodeResult.Valid)?.snapshot
            }
    }
}

/**
 * Last-Write-Wins reconciliation of the watch configuration (#223, ADR 0038), the same on both devices.
 *
 * - An incoming snapshot applies only when its timestamp is strictly newer than [WatchConfigSyncState.last];
 *   ties and older ones are stale. Invalid or unsupported payloads never change the state.
 * - During a run ([receive] with `runActive`) a newer snapshot is only kept as pending; [resumePending]
 *   applies it once the run is over, unless a later local edit superseded it.
 * - Local edits are stamped `max(now, last + 1)`, so they always win over what this device already applied,
 *   even with a clock behind the other device's.
 * - Bootstrap: a phone without history never publishes ([Publish.AwaitingWatch]) and adopts the first watch
 *   snapshot it reads; a watch without history publishes its current settings, unless a snapshot received
 *   during a run is still pending.
 * - The receiver mirrors an applied snapshot verbatim on its own item, so either device's item always shows
 *   its actual configuration; the echo has the same timestamp and is stale on the other side.
 */
class WatchConfigSync(private val localOrigin: ConfigOrigin) {
    sealed interface Outcome {
        data class Applied(val snapshot: WatchConfigSnapshot) : Outcome

        data class Deferred(val snapshot: WatchConfigSnapshot) : Outcome

        data class Stale(val snapshot: WatchConfigSnapshot, val lastEpochMillis: Long?) : Outcome

        data class Rejected(val reason: String) : Outcome
    }

    data class Received(val outcome: Outcome, val state: WatchConfigSyncState)

    sealed interface Publish {
        data class Snapshot(val snapshot: WatchConfigSnapshot) : Publish

        /** The item already carries the current configuration. */
        data object UpToDate : Publish

        /** A phone without history must first read the watch's snapshot (bootstrap safety). */
        data object AwaitingWatch : Publish

        /** A device without history already holds a snapshot waiting for the run to end: that one goes first. */
        data object AwaitingPending : Publish
    }

    /** Decodes and reconciles [payload]; never throws. */
    fun receive(
        state: WatchConfigSyncState,
        payload: ByteArray,
        runActive: Boolean = false
    ): Received = when (val decoded = WatchConfigSyncProtocol.decode(payload)) {
        is WatchConfigDecodeResult.Invalid -> Received(Outcome.Rejected(decoded.reason), state)

        is WatchConfigDecodeResult.UnsupportedVersion ->
            Received(Outcome.Rejected("Unsupported schema version ${decoded.version}"), state)

        is WatchConfigDecodeResult.Valid -> reconcile(state, decoded.snapshot, runActive)
    }

    /** The pending snapshot once no run is active; null when there is nothing to do. */
    fun resumePending(state: WatchConfigSyncState, runActive: Boolean): Received? {
        val pending = state.pending
        return if (pending == null || runActive) {
            null
        } else {
            reconcile(state.copy(pending = null), pending, runActive = false)
        }
    }

    /** What to publish for the configuration currently saved on this device. */
    fun localChange(state: WatchConfigSyncState, current: WatchConfig, nowMillis: Long): Publish {
        val last = state.last
        return when {
            last != null && last.config == current ->
                if (state.published) Publish.UpToDate else Publish.Snapshot(last)

            last == null && localOrigin == ConfigOrigin.PHONE -> Publish.AwaitingWatch

            last == null && state.pending != null -> Publish.AwaitingPending

            else -> Publish.Snapshot(
                WatchConfigSnapshot(
                    config = current,
                    updatedAtEpochMillis = maxOf(
                        nowMillis,
                        (last?.updatedAtEpochMillis ?: 0L) + 1,
                        1L
                    ),
                    origin = localOrigin
                )
            )
        }
    }

    /** The state after [snapshot] was written to this device's Data Layer item. */
    fun published(
        state: WatchConfigSyncState,
        snapshot: WatchConfigSnapshot
    ): WatchConfigSyncState = state.copy(last = snapshot, published = true)

    private fun reconcile(
        state: WatchConfigSyncState,
        incoming: WatchConfigSnapshot,
        runActive: Boolean
    ): Received {
        val newest = if (runActive) state.pending ?: state.last else state.last
        if (!isNewer(incoming, newest) || !isNewer(incoming, state.last)) {
            return Received(Outcome.Stale(incoming, newest?.updatedAtEpochMillis), state)
        }
        return if (runActive) {
            Received(Outcome.Deferred(incoming), state.copy(pending = incoming))
        } else {
            Received(
                Outcome.Applied(incoming),
                WatchConfigSyncState(last = incoming, published = false)
            )
        }
    }

    private fun isNewer(incoming: WatchConfigSnapshot, than: WatchConfigSnapshot?): Boolean =
        than == null || incoming.updatedAtEpochMillis > than.updatedAtEpochMillis
}

private fun parseObject(text: String): JsonObject? = try {
    ModelJson.json.parseToJsonElement(text) as? JsonObject
} catch (_: SerializationException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

private fun strictNumber(element: JsonElement?): JsonPrimitive? =
    (element as? JsonPrimitive)?.takeIf { !it.isString && it != JsonNull }

private fun firstLine(message: String?): String =
    message.orEmpty().lineSequence().firstOrNull().orEmpty()
