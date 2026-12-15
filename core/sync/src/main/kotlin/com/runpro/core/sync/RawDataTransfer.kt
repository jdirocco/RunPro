package com.runpro.core.sync

import com.runpro.core.journal.ImuStream
import com.runpro.core.model.RunId
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** Where the phone keeps received raw files: a [RawDataTarget] per segment file. */
fun interface RawDataSink {
    @Throws(IOException::class)
    fun open(kind: RawDataKind, watchFileName: String): RawDataTarget
}

/** One raw segment file being received: [commit] publishes it; [abort] removes any partial output. */
interface RawDataTarget {
    val output: OutputStream

    @Throws(IOException::class)
    fun commit(): String

    fun abort()
}

/**
 * Watch side of on-demand raw IMU / runpod transfer over [RawDataProtocol.CHANNEL_PATH].
 * Reads only existing stream segments and never deletes or modifies watch files, journals or exports.
 */
class RawDataServer(
    private val imuDir: Path,
    private val runpodDir: Path,
    private val imuSegments: (Path, RunId) -> List<Path> = ImuStream::segments,
    private val runpodSegments: (Path, RunId) -> List<Path> = ::findRunpodSegments
) {
    sealed interface Result {
        data class Served(val runId: String, val filesSent: Int, val ackedCount: Int) : Result

        data class NotFound(val runId: String, val kinds: Set<RawDataKind>) : Result

        data class Rejected(val reason: String) : Result
    }

    fun serve(channel: SyncChannel): Result {
        val request = try {
            RawDataProtocol.readRequest(channel.input)
        } catch (error: IOException) {
            val reason = error.message ?: "invalid request"
            writeErrorQuietly(channel.output, reason)
            return Result.Rejected(reason)
        }
        val entries = collectFiles(RunId(request.runId), request.kinds)
        return when {
            entries.isEmpty() -> {
                RawDataProtocol.writeResponseHeader(
                    channel.output,
                    RawDataResponseHeader(RawDataProtocol.STATUS_NOT_FOUND, "no raw files", 0)
                )
                readAckQuietly(channel.input)
                Result.NotFound(request.runId, request.kinds)
            }

            entries.size > RawDataProtocol.MAX_FILES -> {
                val message = "too many raw files (${entries.size})"
                RawDataProtocol.writeResponseHeader(
                    channel.output,
                    RawDataResponseHeader(RawDataProtocol.STATUS_ERROR, message, 0)
                )
                readAckQuietly(channel.input)
                Result.Rejected(message)
            }

            else -> sendEntries(channel, request.runId, entries)
        }
    }

    private fun sendEntries(
        channel: SyncChannel,
        runId: String,
        entries: List<SegmentEntry>
    ): Result {
        val invalid = entries.firstOrNull {
            it.file.fileSize() !in 1..RawDataProtocol.MAX_FILE_BYTES
        }
        if (invalid != null) {
            val message = "invalid file size for ${invalid.file.name}"
            RawDataProtocol.writeResponseHeader(
                channel.output,
                RawDataResponseHeader(RawDataProtocol.STATUS_ERROR, message, 0)
            )
            readAckQuietly(channel.input)
            return Result.Rejected(message)
        }
        val headers = entries.map { entry ->
            entry to RawDataFileHeader(
                entry.kind,
                entry.file.name,
                entry.file.fileSize(),
                RawDataProtocol.sha256(entry.file)
            )
        }
        RawDataProtocol.writeResponseHeader(
            channel.output,
            RawDataResponseHeader(RawDataProtocol.STATUS_OK, "", headers.size)
        )
        for ((entry, header) in headers) {
            RawDataProtocol.writeFileHeader(channel.output, header)
            entry.file.inputStream().use { it.copyTo(channel.output, BUFFER) }
        }
        channel.output.flush()
        return try {
            val acked = RawDataProtocol.readAck(channel.input)
            Result.Served(runId, headers.size, acked)
        } catch (error: IOException) {
            Result.Rejected(error.message ?: "ack failed")
        }
    }

    private fun collectFiles(runId: RunId, kinds: Set<RawDataKind>): List<SegmentEntry> =
        buildList {
            if (RawDataKind.IMU in kinds) {
                imuSegments(imuDir, runId)
                    .filter {
                        it.isRegularFile() &&
                            RawDataProtocol.isValidFileName(it.name, RawDataKind.IMU)
                    }
                    .forEach { add(SegmentEntry(RawDataKind.IMU, it)) }
            }
            if (RawDataKind.RUNPOD in kinds) {
                runpodSegments(runpodDir, runId)
                    .filter {
                        it.isRegularFile() &&
                            RawDataProtocol.isValidFileName(it.name, RawDataKind.RUNPOD)
                    }
                    .forEach { add(SegmentEntry(RawDataKind.RUNPOD, it)) }
            }
        }

    private fun writeErrorQuietly(output: OutputStream, message: String) {
        runCatching {
            RawDataProtocol.writeResponseHeader(
                output,
                RawDataResponseHeader(RawDataProtocol.STATUS_ERROR, message, 0)
            )
        }
    }

    private fun readAckQuietly(input: InputStream) {
        runCatching { RawDataProtocol.readAck(input) }
    }

    private data class SegmentEntry(val kind: RawDataKind, val file: Path)

    companion object {
        private const val BUFFER = 64 * 1024
        private const val RUNPOD_SUFFIX = ".runpod.jsonl.gz"

        internal fun findRunpodSegments(directory: Path, runId: RunId): List<Path> {
            if (!directory.isDirectory()) return emptyList()
            val prefix = runId.value
            return directory.listDirectoryEntries().mapNotNull { file ->
                val name = file.name
                if (!name.startsWith(prefix) || !name.endsWith(RUNPOD_SUFFIX)) {
                    null
                } else {
                    val middle = name.substring(prefix.length, name.length - RUNPOD_SUFFIX.length)
                    val index = when {
                        middle.isEmpty() -> 1
                        middle.startsWith(".") -> middle.drop(1).toIntOrNull()?.takeIf { it >= 2 }
                        else -> null
                    }
                    index?.let { it to file }
                }
            }.sortedBy { it.first }.map { it.second }
        }
    }
}

/**
 * Thrown by a watch link when a paired watch is connected but lacks
 * [RawDataProtocol.WATCH_RAW_DATA_CAPABILITY].
 */
class WatchUpdateRequiredException : IOException("Watch app update required")

/**
 * Phone side of on-demand raw IMU / runpod download. Opens [RawDataProtocol.CHANNEL_PATH] via [link],
 * verifies every segment's byte count and SHA-256 before committing it to [sink], and aborts any
 * partial or corrupted file on failure.
 */
object RawDataClient {
    sealed interface Outcome {
        data class Downloaded(val locations: List<String>) : Outcome

        data class NotFound(val kinds: Set<RawDataKind>) : Outcome

        data object WatchUnreachable : Outcome

        data object WatchUpdateRequired : Outcome

        data class Failed(val reason: String) : Outcome
    }

    fun fetch(link: PhoneLink, runId: String, kinds: Set<RawDataKind>, sink: RawDataSink): Outcome =
        try {
            require(RawDataProtocol.isValidRunId(runId)) { "Invalid run id: $runId" }
            require(kinds.isNotEmpty()) { "At least one kind is required" }
            val channel = link.open()
            if (channel == null) {
                Outcome.WatchUnreachable
            } else {
                channel.use { receive(it, runId, kinds, sink) }
            }
        } catch (_: WatchUpdateRequiredException) {
            Outcome.WatchUpdateRequired
        } catch (error: IOException) {
            Outcome.Failed(error.message ?: error.javaClass.simpleName)
        }

    private fun receive(
        channel: SyncChannel,
        runId: String,
        kinds: Set<RawDataKind>,
        sink: RawDataSink
    ): Outcome {
        RawDataProtocol.writeRequest(channel.output, RawDataRequest(runId, kinds))
        val header = RawDataProtocol.readResponseHeader(channel.input)
        return when (header.status) {
            RawDataProtocol.STATUS_NOT_FOUND -> {
                runCatching { RawDataProtocol.writeAck(channel.output, 0) }
                Outcome.NotFound(kinds)
            }

            RawDataProtocol.STATUS_ERROR -> {
                runCatching { RawDataProtocol.writeAck(channel.output, 0) }
                Outcome.Failed(header.message.ifBlank { "watch error" })
            }

            RawDataProtocol.STATUS_OK -> receiveFiles(channel, header.fileCount, sink)

            else -> Outcome.Failed("unknown response status ${header.status}")
        }
    }

    private fun receiveFiles(channel: SyncChannel, fileCount: Int, sink: RawDataSink): Outcome {
        if (fileCount <= 0) return Outcome.Failed("watch reported zero files")
        val locations = mutableListOf<String>()
        repeat(fileCount) {
            val fileHeader = RawDataProtocol.readFileHeader(channel.input)
            locations += receiveOne(channel.input, fileHeader, sink)
        }
        runCatching { RawDataProtocol.writeAck(channel.output, locations.size) }
        return Outcome.Downloaded(locations)
    }

    private fun receiveOne(
        input: InputStream,
        header: RawDataFileHeader,
        sink: RawDataSink
    ): String {
        val target = sink.open(header.kind, header.fileName)
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            copyExactly(DigestInputStream(input, digest), target.output, header.sizeBytes)
            target.output.close()
            val actual = SyncProtocol.bytesToHex(digest.digest())
            if (actual != header.sha256) {
                throw IOException("SHA-256 mismatch for ${header.fileName}")
            }
            target.commit()
        } catch (error: IOException) {
            target.abort()
            throw error
        }
    }

    private fun copyExactly(input: InputStream, output: OutputStream, size: Long) {
        val buffer = ByteArray(BUFFER)
        var left = size
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(left, BUFFER.toLong()).toInt())
            if (read < 0) throw EOFException("raw file ended $left bytes early")
            output.write(buffer, 0, read)
            left -= read
        }
    }

    private const val BUFFER = 64 * 1024
}
