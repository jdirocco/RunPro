package com.runpro.core.journal

import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path

/** How the readable part of a journal ended. */
sealed interface JournalEnd {
    /** The file ends exactly after the last record. */
    data object Clean : JournalEnd

    /** The file ends inside a record (or inside the header): the writer was cut off while writing. */
    data object Truncated : JournalEnd

    /** The record at [offset] is damaged (bad length or CRC); it and everything after it are ignored. */
    data class Corrupt(val offset: Long, val reason: String) : JournalEnd
}

/**
 * What [JournalReader] could read from a journal.
 *
 * @property records every intact record before the first damaged one, in file order.
 * @property validLength the byte length of the intact part (header and [records]); a writer that continues
 *   the journal must cut the file to this length first.
 * @property skippedRecords intact records that could not be decoded (unknown kind or invalid content,
 *   e.g. from a newer writer). They are skipped, not treated as damage.
 */
data class JournalContents(
    val records: List<JournalRecord>,
    val end: JournalEnd,
    val validLength: Long,
    val skippedRecords: Int = 0
) {
    val runId: RunId? get() = records.firstNotNullOfOrNull {
        (it as? JournalRecord.RunStarted)?.runId
    }

    /** Wall-clock start time of the run, or null when the journal has no [JournalRecord.RunStarted]. */
    val startedAtMillis: Long? get() = records.firstNotNullOfOrNull {
        (it as? JournalRecord.RunStarted)?.time?.wallClockMillis
    }

    /** The run start followed by the other run events, in recording order. */
    val runEvents: List<RunEvent>
        get() = records.mapNotNull { record ->
            when (record) {
                is JournalRecord.RunStarted -> record.event
                is JournalRecord.Event -> record.event
                else -> null
            }
        }

    /** The runner's post-run distance correction (#219), or null when the run kept its recorded distance. */
    val distanceCalibration: JournalRecord.DistanceCalibrated?
        get() = records.firstNotNullOfOrNull { it as? JournalRecord.DistanceCalibrated }

    /** False for a run that was interrupted (process death, reboot): it needs recovery. */
    val isStopped: Boolean get() = records.any {
        it is JournalRecord.Event &&
            it.event is RunEvent.Stopped
    }
}

/**
 * What startup and fast history listing need to know about a journal (#202, #244): the same [runId],
 * [isStopped] and [startedAtMillis] as [JournalContents].
 */
data class JournalStatus(
    val runId: RunId?,
    val isStopped: Boolean,
    val startedAtMillis: Long? = null
)

/**
 * Told how many bytes of a journal a long read has passed (#250), on the reading thread. [JournalReader] calls it
 * at most once per [JournalReader.PROGRESS_STEP_BYTES] and once at the end, never per record, so a progress
 * display costs no allocation and no work per sample.
 */
fun interface ReadProgress {
    fun read(bytes: Long)
}

/** Thrown when a caller cancels an in-progress [JournalReader.read]. */
class JournalReadCancelledException : InterruptedIOException("Journal read cancelled")

/**
 * Reads journals written by [JournalWriter]. It keeps every record before the first damaged one: a cut tail
 * (the writer died mid-write) or a damaged record never makes reading fail, it only ends it.
 *
 * @throws JournalFormatException when the input is not a journal or has a newer format version.
 */
object JournalReader {
    private const val BUFFER_SIZE = 64 * 1024

    // A record payload is a protobuf `Record` with exactly one field set, so its first byte is that field's
    // key: (field number << 3) | wire type 2 (see RecordProto).
    private const val RUN_STARTED_TAG: Byte = 0x0a
    private const val RUN_STOPPED_TAG: Byte = 0x42

    /** Bytes between two [ReadProgress] reports. */
    const val PROGRESS_STEP_BYTES = 64L * 1024

    fun read(
        file: Path,
        cancelled: () -> Boolean = { false },
        progress: ReadProgress? = null
    ): JournalContents = Files.newInputStream(file).use { read(it, cancelled, progress) }

    /** Reads the whole journal from [input]; does not close it. */
    fun read(
        input: InputStream,
        cancelled: () -> Boolean = { false },
        progress: ReadProgress? = null
    ): JournalContents = read(input, JournalFormat.MAGIC, cancelled, progress)

    /** Reads a file of the journal layout whose header starts with [magic] (journal or IMU stream). */
    internal fun read(
        input: InputStream,
        magic: ByteArray,
        cancelled: () -> Boolean = { false },
        progress: ReadProgress? = null
    ): JournalContents {
        if (cancelled()) throw JournalReadCancelledException()
        val stream = BufferedInputStream(input, BUFFER_SIZE)
        if (!readHeader(stream, magic)) {
            progress?.read(0)
            return JournalContents(emptyList(), JournalEnd.Truncated, validLength = 0)
        }
        return readRecords(stream, progress, cancelled)
    }

    fun status(file: Path): JournalStatus = Files.newInputStream(file).use(::status)

    /**
     * The run id and stop that [read] would report, for startup scans (#202): every record is still framed
     * and CRC-checked in one reused buffer, but only run start and run stop payloads are decoded, so the
     * samples of a long run cost no allocation. Does not close [input].
     */
    fun status(input: InputStream): JournalStatus {
        val stream = BufferedInputStream(input, BUFFER_SIZE)
        if (!readHeader(stream, JournalFormat.MAGIC)) return JournalStatus(null, isStopped = false)
        val records = IntactPayloads(stream)
        var runId: RunId? = null
        var startedAtMillis: Long? = null
        var stopped = false
        var length = records.next()
        while (length > 0) {
            val payload = records.buffer
            when (payload[0]) {
                RUN_STARTED_TAG -> if (runId == null) {
                    val started = decode(payload.copyOf(length)) as? JournalRecord.RunStarted
                    if (started != null) {
                        runId = started.runId
                        startedAtMillis = started.time.wallClockMillis
                    }
                }

                RUN_STOPPED_TAG -> if (!stopped) {
                    val record = decode(payload.copyOf(length)) as? JournalRecord.Event
                    stopped = record?.event is RunEvent.Stopped
                }
            }
            length = records.next()
        }
        return JournalStatus(runId, stopped, startedAtMillis)
    }

    /** False when the input ends inside the header; throws when it is not a readable file of [magic]. */
    private fun readHeader(stream: InputStream, magic: ByteArray): Boolean {
        val header = stream.readNBytes(JournalFormat.HEADER_SIZE)
        checkMagic(header, magic)
        if (header.size < JournalFormat.HEADER_SIZE) return false
        val version = ByteBuffer.wrap(header).getInt(JournalFormat.MAGIC.size)
        if (version !in 1..JournalFormat.VERSION) {
            throw JournalFormatException(
                "Unsupported journal version $version (this reader supports up to ${JournalFormat.VERSION})"
            )
        }
        return true
    }

    private fun checkMagic(header: ByteArray, magic: ByteArray) {
        val present = minOf(header.size, magic.size)
        if (!header.copyOf(present).contentEquals(magic.copyOf(present))) {
            val kind = if (magic.contentEquals(JournalFormat.MAGIC)) "journal" else "IMU stream"
            throw JournalFormatException("Not a RunPro $kind")
        }
    }

    private fun readRecords(
        stream: InputStream,
        progress: ReadProgress?,
        cancelled: () -> Boolean
    ): JournalContents {
        val records = mutableListOf<JournalRecord>()
        var skipped = 0
        var offset = JournalFormat.HEADER_SIZE.toLong()
        var report = PROGRESS_STEP_BYTES
        while (true) {
            if (cancelled()) throw JournalReadCancelledException()
            val end = when (val next = readRecord(stream, offset)) {
                is Next.Payload -> {
                    decode(next.payload)?.let(records::add) ?: skipped++
                    offset += JournalFormat.RECORD_HEADER_SIZE + next.payload.size
                    if (progress != null && offset >= report) {
                        progress.read(offset)
                        report = offset + PROGRESS_STEP_BYTES
                    }
                    null
                }

                is Next.End -> next.end
            }
            if (end != null) {
                progress?.read(offset)
                return JournalContents(records, end, offset, skipped)
            }
        }
    }

    private fun readRecord(stream: InputStream, offset: Long): Next {
        val header = stream.readNBytes(JournalFormat.RECORD_HEADER_SIZE)
        if (header.size < JournalFormat.RECORD_HEADER_SIZE) {
            return Next.End(if (header.isEmpty()) JournalEnd.Clean else JournalEnd.Truncated)
        }
        val buffer = ByteBuffer.wrap(header)
        val length = buffer.getInt()
        val crc = buffer.getInt()
        return if (length in 1..JournalFormat.MAX_PAYLOAD_SIZE) {
            readPayload(stream, offset, length, crc)
        } else {
            Next.End(JournalEnd.Corrupt(offset, "Invalid record length $length"))
        }
    }

    private fun readPayload(stream: InputStream, offset: Long, length: Int, crc: Int): Next {
        val payload = stream.readNBytes(length)
        return when {
            payload.size < length -> Next.End(JournalEnd.Truncated)

            JournalFormat.crc(
                payload
            ) != crc -> Next.End(JournalEnd.Corrupt(offset, "CRC mismatch"))

            else -> Next.Payload(payload)
        }
    }

    // The CRC matched, so the payload is what a writer wrote: a record that does not decode comes from a
    // newer (or buggy) writer, not from damage. It is skipped and counted, and reading goes on.
    @Suppress("SwallowedException")
    private fun decode(payload: ByteArray): JournalRecord? = try {
        JournalCodec.decode(payload)
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: IllegalStateException) {
        null
    }

    /** Reads intact record payloads into one reused [buffer]; [next] is 0 at the first cut or damaged record. */
    private class IntactPayloads(private val stream: InputStream) {
        private val header = ByteArray(JournalFormat.RECORD_HEADER_SIZE)
        var buffer = ByteArray(BUFFER_SIZE)
            private set

        fun next(): Int {
            if (stream.readNBytes(header, 0, header.size) < header.size) return 0
            val frame = ByteBuffer.wrap(header)
            val length = frame.getInt()
            val crc = frame.getInt()
            val valid = length in 1..JournalFormat.MAX_PAYLOAD_SIZE
            if (valid && length > buffer.size) buffer = ByteArray(length)
            val intact = valid &&
                stream.readNBytes(buffer, 0, length) == length &&
                JournalFormat.crc(buffer, 0, length) == crc
            return if (intact) length else 0
        }
    }

    private sealed interface Next {
        class Payload(val payload: ByteArray) : Next

        class End(val end: JournalEnd) : Next
    }
}
