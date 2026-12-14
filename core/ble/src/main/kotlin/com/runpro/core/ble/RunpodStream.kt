package com.runpro.core.ble

import com.runpro.core.model.Cadence
import com.runpro.core.model.ModelJson
import com.runpro.core.model.RunId
import com.runpro.core.model.Timestamp
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipException
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Decoded RSC Measurement (0x2A53) fields recorded in a [RunpodNotification]. */
@Serializable
data class RawRsc(
    val speedMps: Double,
    val cadenceStridesPerMin: Int,
    val cadenceStepsPerMin: Double,
    val strideLengthMeters: Double? = null,
    val totalDistanceMeters: Double? = null,
    val motion: String
) {
    companion object {
        fun from(measurement: RscMeasurement): RawRsc = RawRsc(
            speedMps = measurement.speed.metersPerSecond,
            cadenceStridesPerMin = measurement.cadencePerMinute,
            cadenceStepsPerMin = Cadence.stridesPerMinute(measurement.cadencePerMinute.toDouble())
                .stepsPerMinute,
            strideLengthMeters = measurement.strideLength?.meters,
            totalDistanceMeters = measurement.totalDistance?.meters,
            motion = measurement.motion.name
        )
    }
}

@Serializable
data class RawPedalPowerBalance(val percent: Double, val reference: String)

@Serializable
data class RawAccumulatedTorque(val torque32: Int, val newtonMeters: Double, val source: String)

@Serializable
data class RawWheelRevolutions(val cumulative: Long, val lastEventTime2048: Int)

@Serializable
data class RawCrankRevolutions(val cumulative: Int, val lastEventTime1024: Int)

@Serializable
data class RawExtremeValues(val maximum: Int, val minimum: Int)

/** Decoded Cycling Power Measurement (0x2A63) fields recorded in a [RunpodNotification]. */
@Serializable
data class RawPower(
    val instantaneousPowerWatts: Int,
    val pedalPowerBalance: RawPedalPowerBalance? = null,
    val accumulatedTorque: RawAccumulatedTorque? = null,
    val wheelRevolutions: RawWheelRevolutions? = null,
    val crankRevolutions: RawCrankRevolutions? = null,
    val extremeForceNewtons: RawExtremeValues? = null,
    val extremeTorque32: RawExtremeValues? = null,
    val extremeAnglesDegrees: RawExtremeValues? = null,
    val topDeadSpotAngleDegrees: Int? = null,
    val bottomDeadSpotAngleDegrees: Int? = null,
    val accumulatedEnergyKilojoules: Int? = null,
    val offsetCompensation: Boolean = false
) {
    companion object {
        fun from(measurement: CyclingPowerMeasurement): RawPower = RawPower(
            instantaneousPowerWatts = measurement.instantaneousPowerWatts,
            pedalPowerBalance = measurement.pedalPowerBalance?.let {
                RawPedalPowerBalance(it.percent, it.reference.name)
            },
            accumulatedTorque = measurement.accumulatedTorque?.let {
                RawAccumulatedTorque(it.torque32, it.newtonMeters, it.source.name)
            },
            wheelRevolutions = measurement.wheelRevolutions?.let {
                RawWheelRevolutions(it.cumulative, it.lastEventTime2048)
            },
            crankRevolutions = measurement.crankRevolutions?.let {
                RawCrankRevolutions(it.cumulative, it.lastEventTime1024)
            },
            extremeForceNewtons = measurement.extremeForceNewtons?.let {
                RawExtremeValues(it.maximum, it.minimum)
            },
            extremeTorque32 = measurement.extremeTorque32?.let {
                RawExtremeValues(it.maximum, it.minimum)
            },
            extremeAnglesDegrees = measurement.extremeAnglesDegrees?.let {
                RawExtremeValues(it.maximum, it.minimum)
            },
            topDeadSpotAngleDegrees = measurement.topDeadSpotAngleDegrees,
            bottomDeadSpotAngleDegrees = measurement.bottomDeadSpotAngleDegrees,
            accumulatedEnergyKilojoules = measurement.accumulatedEnergyKilojoules,
            offsetCompensation = measurement.offsetCompensation
        )
    }
}

/** Header line of a gzipped JSONL runpod stream segment. */
@Serializable
data class RunpodStreamHeader(
    val version: Int = RunpodStream.CURRENT_VERSION,
    val runId: String,
    val startedAtElapsedNanos: Long,
    val startedAtWallMillis: Long
)

/** One BLE notification captured from a paired foot sensor (footpod or Stryd). */
@Serializable
data class RunpodNotification(
    val elapsedNanos: Long,
    val wallMillis: Long,
    val source: String,
    val sensorKind: String,
    val sensorName: String? = null,
    val sessionId: Long,
    val characteristic: String,
    val rawHex: String,
    val parseError: String? = null,
    val rsc: RawRsc? = null,
    val power: RawPower? = null
) {
    companion object {
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        fun from(notification: BleRawNotification): RunpodNotification {
            val parsed = notification.parsed
            val measurement = (parsed as? ParseResult.Parsed)?.value
            val parseError = (parsed as? ParseResult.Malformed)?.reason
            return RunpodNotification(
                elapsedNanos = notification.time.elapsedRealtimeNanos,
                wallMillis = notification.time.wallClockMillis,
                source = notification.sensor.source.value,
                sensorKind = notification.sensor.kind.name,
                sensorName = notification.sensor.name,
                sessionId = notification.sessionId,
                characteristic = notification.characteristic.toString(),
                rawHex = toHex(notification.rawBytes),
                parseError = parseError,
                rsc = (measurement as? RscMeasurement)?.let(RawRsc::from),
                power = (measurement as? CyclingPowerMeasurement)?.let(RawPower::from)
            )
        }

        private fun toHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val value = bytes[i].toInt() and BYTE_MASK
                out[i * 2] = HEX_CHARS[value ushr HIGH_NIBBLE_SHIFT]
                out[i * 2 + 1] = HEX_CHARS[value and LOW_NIBBLE_MASK]
            }
            return String(out)
        }

        private const val BYTE_MASK = 0xFF
        private const val HIGH_NIBBLE_SHIFT = 4
        private const val LOW_NIBBLE_MASK = 0x0F
    }
}

/** What [RunpodStream.read] decoded from one runpod stream segment. */
data class RunpodStreamContents(
    val runId: RunId,
    val startedAt: Timestamp,
    val notifications: List<RunpodNotification>,
    val truncated: Boolean = false,
    val skippedRecords: Int = 0
)

/**
 * Appends [RunpodNotification] lines to one gzipped JSONL runpod segment. Callers flush periodically
 * and on pause so lines survive process death; [close] finishes the gzip trailer cleanly.
 */
class RunpodStreamWriter internal constructor(
    val file: Path,
    private val writer: OutputStreamWriter
) : Closeable {
    private var closed = false

    fun append(notification: RunpodNotification) {
        check(!closed) { "Runpod stream is closed: $file" }
        writer.write(RunpodStreamCodec.encodeNotification(notification))
        writer.write("\n")
    }

    fun flush() {
        if (!closed) writer.flush()
    }

    override fun close() {
        if (closed) return
        closed = true
        writer.close()
    }
}

/**
 * Per-run raw runpod streams (footpod / Stryd): gzipped JSONL segments `<runId>.runpod.jsonl.gz`,
 * `<runId>.2.runpod.jsonl.gz`, ... kept in `files/runpod` apart from run journals and FIT files.
 */
object RunpodStream {
    const val SUFFIX = ".runpod.jsonl.gz"
    const val CURRENT_VERSION = 1
    private const val BUFFER_SIZE = 32 * 1024

    /** Creates the next free segment for [runId] in [directory] and flushes its header line. */
    fun create(directory: Path, runId: RunId, time: Timestamp): RunpodStreamWriter {
        Files.createDirectories(directory)
        var index = segmentIndices(directory, runId).maxOrNull() ?: 0
        while (true) {
            index++
            val file = directory.resolve(segmentName(runId, index))
            val stream = try {
                Files.newOutputStream(
                    file,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
                )
            } catch (_: FileAlreadyExistsException) {
                continue
            }
            val gzip = GZIPOutputStream(BufferedOutputStream(stream, BUFFER_SIZE), true)
            val writer = OutputStreamWriter(gzip, Charsets.UTF_8)
            try {
                val header = RunpodStreamHeader(
                    version = CURRENT_VERSION,
                    runId = runId.value,
                    startedAtElapsedNanos = time.elapsedRealtimeNanos,
                    startedAtWallMillis = time.wallClockMillis
                )
                writer.write(RunpodStreamCodec.encodeHeader(header))
                writer.write("\n")
                writer.flush()
            } catch (error: IOException) {
                runCatching { writer.close() }
                runCatching { Files.deleteIfExists(file) }
                throw error
            }
            return RunpodStreamWriter(file, writer)
        }
    }

    /** Every segment of [runId] in [directory], in capture order. */
    fun segments(directory: Path, runId: RunId): List<Path> = segmentIndices(directory, runId)
        .sorted()
        .map { directory.resolve(segmentName(runId, it)) }

    /** Reads one segment, keeping every complete notification before a cut or damaged tail. */
    fun read(file: Path): RunpodStreamContents {
        Files.newInputStream(file).use { raw ->
            val gzip = GZIPInputStream(BufferedInputStream(raw, BUFFER_SIZE), BUFFER_SIZE)
            val lines = LineReader(gzip)
            val header = readHeader(lines, file)
            val notifications = mutableListOf<RunpodNotification>()
            var skipped = 0
            var cut = false
            for (line in lines.asSequence().filterNot { it.text.isBlank() }) {
                try {
                    val decoded = RunpodStreamCodec.decodeNotification(line.text)
                    if (decoded != null) notifications += decoded else skipped++
                } catch (error: IllegalArgumentException) {
                    if (line.complete) {
                        throw IOException(
                            "Invalid runpod record at line ${line.number} in $file",
                            error
                        )
                    }
                    cut = true
                }
            }
            return RunpodStreamContents(
                runId = RunId(header.runId),
                startedAt = Timestamp(header.startedAtElapsedNanos, header.startedAtWallMillis),
                notifications = notifications,
                truncated = cut || lines.damaged,
                skippedRecords = skipped
            )
        }
    }

    private fun readHeader(lines: LineReader, file: Path): RunpodStreamHeader {
        val first = lines.asSequence().firstOrNull { it.text.isNotBlank() }
            ?: throw IOException("Empty runpod stream: $file")
        return try {
            RunpodStreamCodec.decodeHeader(first.text)
        } catch (error: IllegalArgumentException) {
            throw IOException("Invalid runpod stream header in $file", error)
        }
    }

    /**
     * Deletes the least recently modified segments until the streams in [directory] take at most [maxBytes].
     * Segments of [keep] are never deleted. Returns the deleted paths.
     */
    fun prune(directory: Path, maxBytes: Long, keep: RunId? = null): List<Path> {
        if (!directory.isDirectory()) return emptyList()
        val files = directory.listDirectoryEntries()
            .filter { it.name.endsWith(SUFFIX) }
            .sortedBy { it.getLastModifiedTime() }
        var total = files.sumOf { it.fileSize() }
        val kept = keep?.let { segments(directory, it).toSet() }.orEmpty()
        val deleted = mutableListOf<Path>()
        for (file in files.filterNot { it in kept }) {
            if (total <= maxBytes) break
            val size = file.fileSize()
            if (Files.deleteIfExists(file)) {
                total -= size
                deleted.add(file)
            }
        }
        return deleted
    }

    private fun segmentName(runId: RunId, index: Int): String =
        if (index == 1) "${runId.value}$SUFFIX" else "${runId.value}.$index$SUFFIX"

    private fun segmentIndices(directory: Path, runId: RunId): List<Int> {
        if (!directory.isDirectory()) return emptyList()
        val prefix = runId.value
        return directory.listDirectoryEntries().mapNotNull { file ->
            val name = file.name
            if (!name.startsWith(prefix) || !name.endsWith(SUFFIX)) return@mapNotNull null
            val middle = name.substring(prefix.length, name.length - SUFFIX.length)
            when {
                middle.isEmpty() -> 1
                middle.startsWith(".") -> middle.drop(1).toIntOrNull()?.takeIf { it >= 2 }
                else -> null
            }
        }
    }

    private class Line(val number: Int, val text: String, val complete: Boolean)

    private class LineReader(private val input: InputStream) {
        var damaged = false
            private set
        private var number = 0
        private var ended = false

        fun asSequence(): Sequence<Line> = generateSequence { next() }

        private fun next(): Line? {
            if (ended) return null
            val bytes = ByteArrayOutputStream()
            var byte = readByte()
            while (byte != -1 && byte != '\n'.code) {
                bytes.write(byte)
                byte = readByte()
            }
            ended = byte == -1
            val nothingLeft = ended && bytes.size() == 0
            return if (nothingLeft) null else Line(++number, bytes.toString(Charsets.UTF_8), !ended)
        }

        // A cut or damaged gzip tail is expected after process death during recording.
        @Suppress("SwallowedException")
        private fun readByte(): Int = try {
            input.read()
        } catch (_: EOFException) {
            damaged = true
            -1
        } catch (_: ZipException) {
            damaged = true
            -1
        }
    }
}

private object RunpodStreamCodec {
    private const val TYPE = "type"
    private const val HEADER_TYPE = "header"
    private const val NOTIFICATION_TYPE = "notification"
    private val json = ModelJson.json

    fun encodeHeader(header: RunpodStreamHeader): String = typed(
        HEADER_TYPE,
        json.encodeToJsonElement(RunpodStreamHeader.serializer(), header).jsonObject
    )

    fun encodeNotification(notification: RunpodNotification): String = typed(
        NOTIFICATION_TYPE,
        json.encodeToJsonElement(RunpodNotification.serializer(), notification).jsonObject
    )

    fun decodeHeader(line: String): RunpodStreamHeader {
        val obj = parseObject(line)
        require(typeOf(obj) == HEADER_TYPE) { "First line is not a runpod header" }
        val header = json.decodeFromJsonElement(RunpodStreamHeader.serializer(), obj)
        require(header.version <= RunpodStream.CURRENT_VERSION) {
            "Runpod stream version ${header.version} is newer than ${RunpodStream.CURRENT_VERSION}"
        }
        return header
    }

    fun decodeNotification(line: String): RunpodNotification? {
        val obj = parseObject(line)
        return when (typeOf(obj)) {
            NOTIFICATION_TYPE -> json.decodeFromJsonElement(RunpodNotification.serializer(), obj)
            else -> null
        }
    }

    private fun typed(type: String, fields: JsonObject): String = json.encodeToString(
        JsonObject.serializer(),
        JsonObject(mapOf(TYPE to JsonPrimitive(type)) + fields)
    )

    private fun parseObject(line: String): JsonObject = try {
        json.parseToJsonElement(line).jsonObject
    } catch (error: SerializationException) {
        throw IllegalArgumentException("Malformed JSON line", error)
    } catch (error: IllegalArgumentException) {
        throw IllegalArgumentException("Malformed JSON object", error)
    }

    private fun typeOf(obj: JsonObject): String = obj[TYPE]?.jsonPrimitive?.contentOrNull
        ?: throw IllegalArgumentException("Missing record type")
}
