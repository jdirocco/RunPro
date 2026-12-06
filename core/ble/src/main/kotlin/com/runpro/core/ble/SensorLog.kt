package com.runpro.core.ble

import java.io.BufferedWriter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.io.path.deleteIfExists
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * The rolling sensor log on disk (#20, #206): one text line per BLE transition, adapter note and
 * sensor event, attached to field reports. Files `sensor-<n>.log` in [directory]: on open the newest
 * segment is reused if it still fits within [maxFileBytes] and ends cleanly, a new segment opens when
 * writing a line would exceed [maxFileBytes], and oldest segments are pruned once total bytes exceed
 * [maxTotalBytes]. Other files in [directory] are left alone.
 *
 * A line is `<wall clock, UTC ISO-8601> +<monotonic seconds> <message>`. Every append reaches the OS
 * (flushed, not synced): a killed process keeps what it logged. Blocking and not thread safe: the owner
 * calls it from one worker thread, never from the recording path (R6). I/O errors are thrown
 * as `IOException`.
 */
class SensorLog(
    private val directory: Path,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES
) : Closeable {
    private var writer: BufferedWriter? = null
    private var activeFile: Path? = null
    private var size = 0L
    private var otherFilesBytes = 0L
    private var next = 0

    init {
        require(maxFileBytes > 0 && maxTotalBytes >= maxFileBytes) {
            "Limits must be positive with maxTotalBytes >= maxFileBytes"
        }
    }

    fun append(wallClockMillis: Long, elapsedMillis: Long, message: String) {
        val line = format(wallClockMillis, elapsedMillis, message) + "\n"
        val bytes = line.toByteArray(Charsets.UTF_8).size
        val current = writer
        val output = when {
            current == null -> open(bytes)
            size == 0L || size + bytes <= maxFileBytes -> current
            else -> roll()
        }
        output.write(line)
        output.flush()
        size += bytes
        if (otherFilesBytes > 0L && otherFilesBytes + size > maxTotalBytes) prune()
    }

    /** The log files, oldest first. */
    fun files(): List<Path> = if (Files.isDirectory(directory)) {
        directory.listDirectoryEntries()
            .filter { it.isRegularFile() && indexOf(it) != null }
            .sortedBy { indexOf(it) }
    } else {
        emptyList()
    }

    override fun close() {
        val output = writer
        writer = null
        activeFile = null
        size = 0L
        otherFilesBytes = 0L
        output?.close()
    }

    private fun open(bytes: Int): BufferedWriter {
        Files.createDirectories(directory)
        val existing = files()
        val latest = existing.lastOrNull()
        val latestSize = latest?.let { Files.size(it) } ?: 0L
        return if (latest != null && canReuse(latest, latestSize, bytes)) {
            val output = Files.newBufferedWriter(
                latest,
                Charsets.UTF_8,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND
            )
            writer = output
            activeFile = latest
            size = latestSize
            otherFilesBytes = existing.dropLast(1).sumOf { Files.size(it) }
            next = (indexOf(latest) ?: 0) + 1
            output
        } else {
            next = (latest?.let(::indexOf) ?: 0) + 1
            createSegment(existing.sumOf { Files.size(it) })
        }
    }

    private fun canReuse(file: Path, fileSize: Long, bytes: Int): Boolean =
        (fileSize == 0L || fileSize + bytes <= maxFileBytes) && endsWithNewline(file, fileSize)

    private fun roll(): BufferedWriter {
        val priorBytes = otherFilesBytes + size
        close()
        Files.createDirectories(directory)
        if (next == 0) next = (files().lastOrNull()?.let(::indexOf) ?: 0) + 1
        return createSegment(priorBytes)
    }

    private fun createSegment(existingBytes: Long): BufferedWriter {
        val file = directory.resolve(FILE_NAME.format(Locale.ROOT, next++))
        val output = Files.newBufferedWriter(
            file,
            Charsets.UTF_8,
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE
        )
        writer = output
        activeFile = file
        size = 0L
        otherFilesBytes = existingBytes
        return output
    }

    private fun prune() {
        val active = activeFile
        val others = files()
            .filter { it != active }
            .map { it to Files.size(it) }
        var remaining = others.sumOf { it.second }
        for ((file, fileSize) in others) {
            if (remaining + size <= maxTotalBytes) break
            if (file.deleteIfExists()) {
                remaining -= fileSize
            }
        }
        otherFilesBytes = remaining.coerceAtLeast(0L)
    }

    companion object {
        const val DEFAULT_MAX_FILE_BYTES = 256L * 1024
        const val DEFAULT_MAX_TOTAL_BYTES = 2L * 1024 * 1024
        private const val FILE_NAME = "sensor-%06d.log"
        private val NAME = Regex("sensor-(\\d{6,})\\.log")
        private const val MILLIS_PER_SECOND = 1_000L
        private val WALL_CLOCK = DateTimeFormatter.ofPattern(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            Locale.ROOT
        )
            .withZone(ZoneOffset.UTC)

        fun format(wallClockMillis: Long, elapsedMillis: Long, message: String): String {
            val seconds = elapsedMillis / MILLIS_PER_SECOND
            val millis = elapsedMillis % MILLIS_PER_SECOND
            val text = message.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
            val wall = WALL_CLOCK.format(Instant.ofEpochMilli(wallClockMillis))
            return "$wall +$seconds.${"%03d".format(Locale.ROOT, millis)} $text"
        }

        private fun endsWithNewline(file: Path, fileSize: Long): Boolean {
            if (fileSize == 0L) return true
            return FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val buffer = ByteBuffer.allocate(1)
                channel.position(fileSize - 1)
                channel.read(buffer) == 1 && buffer.get(0) == '\n'.code.toByte()
            }
        }

        private fun indexOf(file: Path): Int? =
            NAME.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull()
    }
}
