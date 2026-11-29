package com.runpro.core.ble

import java.io.BufferedWriter
import java.io.Closeable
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
 * The rolling sensor log on disk (#20): one text line per BLE transition, adapter note and sensor event,
 * attached to field reports. Files `sensor-<n>.log` in [directory]: a new file for every log (process),
 * the next one when a file would exceed [maxFileBytes], and only the newest [maxFiles] are kept, so the
 * log never grows without bound. Other files in [directory] are left alone.
 *
 * A line is `<wall clock, UTC ISO-8601> +<monotonic seconds> <message>`. Every append reaches the OS
 * (flushed, not synced): a killed process keeps what it logged. Blocking and not thread safe: the owner
 * calls it from one worker thread, never from the recording path (R6). I/O errors are thrown
 * as `IOException`.
 */
class SensorLog(
    private val directory: Path,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxFiles: Int = DEFAULT_MAX_FILES
) : Closeable {
    private var writer: BufferedWriter? = null
    private var size = 0L
    private var next = 0

    init {
        require(maxFileBytes > 0 && maxFiles > 0) { "Limits must be positive" }
    }

    fun append(wallClockMillis: Long, elapsedMillis: Long, message: String) {
        val line = format(wallClockMillis, elapsedMillis, message) + "\n"
        val bytes = line.toByteArray(Charsets.UTF_8).size
        val output = writer?.takeIf { size + bytes <= maxFileBytes } ?: roll()
        output.write(line)
        output.flush()
        size += bytes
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
        output?.close()
    }

    private fun roll(): BufferedWriter {
        close()
        Files.createDirectories(directory)
        if (next == 0) next = (files().lastOrNull()?.let(::indexOf) ?: 0) + 1
        val file = directory.resolve(FILE_NAME.format(Locale.ROOT, next++))
        val output = Files.newBufferedWriter(
            file,
            Charsets.UTF_8,
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE
        )
        writer = output
        size = 0
        prune()
        return output
    }

    private fun prune() {
        val files = files()
        files.take((files.size - maxFiles).coerceAtLeast(0)).forEach { it.deleteIfExists() }
    }

    companion object {
        const val DEFAULT_MAX_FILE_BYTES = 256L * 1024
        const val DEFAULT_MAX_FILES = 8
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

        private fun indexOf(file: Path): Int? =
            NAME.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull()
    }
}
