package com.runpro.core.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.outputStream

/** A file to put in a diagnostics bundle as [name], e.g. `sensor-log/sensor-000001.log`. */
data class BundleEntry(val name: String, val file: Path)

/**
 * The zip the watch sends from the diagnostics screen (#20): a [SUMMARY_NAME] text, then the sensor log
 * and the debug traces. Files that vanished meanwhile (pruned) are skipped; a file still growing is
 * copied up to where it is. A trace inside reads with `:tools:replay` once unzipped.
 */
object DiagnosticsBundle {
    const val SUMMARY_NAME = "diagnostics.txt"
    private const val COPY_BUFFER = 64 * 1024

    fun write(target: Path, summary: String, entries: List<BundleEntry>) {
        ZipOutputStream(target.outputStream().buffered(COPY_BUFFER)).use { zip ->
            zip.putNextEntry(ZipEntry(SUMMARY_NAME))
            zip.write(summary.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (entry in entries) {
                val input = open(entry.file) ?: continue
                input.use {
                    zip.putNextEntry(ZipEntry(entry.name))
                    it.copyTo(zip, COPY_BUFFER)
                    zip.closeEntry()
                }
            }
        }
    }

    /** Null for a file that is gone (pruned meanwhile) or not a regular file. */
    private fun open(file: Path): InputStream? = try {
        if (file.isRegularFile()) file.inputStream() else null
    } catch (_: NoSuchFileException) {
        null
    }
}

/** What the watch announces before the bundle bytes. */
data class DiagnosticsOffer(val name: String, val sizeBytes: Long, val sha256: String)

/** The phone's answer: [location] is where the stored bundle is, or the reason it is not. */
data class DiagnosticsAck(
    val name: String,
    val sha256: String,
    val stored: Boolean,
    val location: String
)

/**
 * Wire format of a diagnostics transfer on [CHANNEL_PATH] (ADR 0021), like the FIT transfer (ADR 0010):
 * - offer: magic `RPD1`, version byte, file name, size (long), SHA-256 (32 bytes), then exactly size bytes;
 * - ack: magic `RPE1`, version byte, stored (boolean), file name, SHA-256 (32 bytes), location or reason.
 */
object DiagnosticsProtocol {
    const val VERSION: Int = 1

    /** Data Layer channel path; the phone declares the same capability as for FIT files. */
    const val CHANNEL_PATH: String = "/runpro/diagnostics"

    const val MAX_BYTES: Long = 64L * 1024 * 1024

    private const val OFFER_MAGIC = 0x52504431 // "RPD1"
    private const val ACK_MAGIC = 0x52504531 // "RPE1"
    private const val SHA256_BYTES = 32
    private const val COPY_BUFFER = 64 * 1024

    /** A plain file name: never a path, so the phone cannot be made to write outside its folder. */
    private val NAME = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,99}\\.zip")

    fun isValidName(name: String): Boolean = NAME.matches(name)

    fun writeOffer(output: OutputStream, offer: DiagnosticsOffer, body: InputStream) {
        val data = DataOutputStream(output)
        data.writeInt(OFFER_MAGIC)
        data.writeByte(VERSION)
        data.writeUTF(offer.name)
        data.writeLong(offer.sizeBytes)
        data.write(SyncProtocol.hexToBytes(offer.sha256))
        val copied = body.copyTo(data, COPY_BUFFER)
        if (copied != offer.sizeBytes) {
            throw IOException("bundle has $copied bytes, offer says ${offer.sizeBytes}")
        }
        data.flush()
    }

    fun readOffer(input: DataInputStream): DiagnosticsOffer {
        expect(input.readInt() == OFFER_MAGIC) { "not a RunPro diagnostics offer" }
        val version = input.readUnsignedByte()
        expect(version == VERSION) { "unknown diagnostics version $version" }
        val name = input.readUTF()
        expect(isValidName(name)) { "bad bundle name" }
        val size = input.readLong()
        expect(size in 1..MAX_BYTES) { "bad bundle size $size" }
        val sha = ByteArray(SHA256_BYTES).also(input::readFully)
        return DiagnosticsOffer(name, size, SyncProtocol.bytesToHex(sha))
    }

    fun writeAck(output: OutputStream, ack: DiagnosticsAck) {
        val data = DataOutputStream(output)
        data.writeInt(ACK_MAGIC)
        data.writeByte(VERSION)
        data.writeBoolean(ack.stored)
        data.writeUTF(ack.name)
        data.write(SyncProtocol.hexToBytes(ack.sha256))
        data.writeUTF(ack.location)
        data.flush()
    }

    fun readAck(input: InputStream): DiagnosticsAck {
        val data = DataInputStream(input)
        expect(data.readInt() == ACK_MAGIC) { "not a RunPro diagnostics ack" }
        val version = data.readUnsignedByte()
        expect(version == VERSION) { "unknown diagnostics ack version $version" }
        val stored = data.readBoolean()
        val name = data.readUTF()
        val sha = ByteArray(SHA256_BYTES).also(data::readFully)
        return DiagnosticsAck(name, SyncProtocol.bytesToHex(sha), stored, data.readUTF())
    }

    internal fun sha256(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use {
            it.copyTo(OutputStream.nullOutputStream())
        }
        return SyncProtocol.bytesToHex(digest.digest())
    }

    private inline fun expect(condition: Boolean, message: () -> String) {
        if (!condition) throw SyncProtocolException(message())
    }
}

/** Watch side: sends one bundle and waits for the phone's answer. Blocking: call on a worker thread. */
object DiagnosticsUpload {
    sealed interface Result {
        /** The phone stored the bundle at [location] (e.g. `Download/RunPro/<name>`). */
        data class Delivered(val location: String) : Result

        data object PhoneUnreachable : Result

        data class Failed(val reason: String) : Result
    }

    fun send(link: PhoneLink, bundle: Path, name: String): Result = try {
        require(DiagnosticsProtocol.isValidName(name)) { "bad bundle name $name" }
        val offer = DiagnosticsOffer(name, bundle.fileSize(), DiagnosticsProtocol.sha256(bundle))
        val channel = link.open()
        if (channel == null) {
            Result.PhoneUnreachable
        } else {
            channel.use {
                bundle.inputStream().use { body ->
                    DiagnosticsProtocol.writeOffer(it.output, offer, body)
                }
                val ack = DiagnosticsProtocol.readAck(it.input)
                if (ack.stored && ack.name == offer.name && ack.sha256 == offer.sha256) {
                    Result.Delivered(ack.location)
                } else {
                    Result.Failed(ack.location.ifBlank { "the phone did not store the bundle" })
                }
            }
        }
    } catch (e: IOException) {
        Result.Failed(e.message ?: e.javaClass.simpleName)
    }
}

/** Where the phone keeps bundles: a [DiagnosticsTarget] per received file. */
fun interface DiagnosticsSink {
    @Throws(IOException::class)
    fun open(name: String): DiagnosticsTarget
}

/** One bundle being stored: [commit] publishes it and returns where it is; [abort] discards it. */
interface DiagnosticsTarget {
    val output: OutputStream

    @Throws(IOException::class)
    fun commit(): String

    fun abort()
}

/**
 * Phone side: reads one offer, streams the bundle into [sink] and publishes it only when its size and
 * SHA-256 match the offer, then acknowledges. Nothing is stored for a refused offer.
 */
class DiagnosticsInbox(private val sink: DiagnosticsSink) {
    sealed interface Outcome {
        /** The offer itself was invalid; nothing was opened or acknowledged. */
        data class Refused(val reason: String) : Outcome
    }

    /** What happened to the bytes of a valid offer. */
    sealed interface Transfer : Outcome

    data class Stored(val location: String) : Transfer

    data class Rejected(val reason: String) : Transfer

    fun receive(channel: SyncChannel): Outcome {
        val input = DataInputStream(channel.input)
        val offer = try {
            DiagnosticsProtocol.readOffer(input)
        } catch (e: IOException) {
            return Outcome.Refused(e.message ?: "bad offer")
        }
        val target = sink.open(offer.name)
        val stored: Transfer = try {
            val digest = MessageDigest.getInstance("SHA-256")
            copyExactly(DigestInputStream(input, digest), target.output, offer.sizeBytes)
            target.output.close()
            if (SyncProtocol.bytesToHex(digest.digest()) == offer.sha256) {
                Stored(target.commit())
            } else {
                target.abort()
                Rejected("SHA-256 mismatch")
            }
        } catch (e: IOException) {
            target.abort()
            Rejected(e.message ?: "transfer failed")
        }
        val ack = when (stored) {
            is Stored -> DiagnosticsAck(offer.name, offer.sha256, true, stored.location)
            is Rejected -> DiagnosticsAck(offer.name, offer.sha256, false, stored.reason)
        }
        try {
            DiagnosticsProtocol.writeAck(channel.output, ack)
        } catch (_: IOException) {
            // The watch reports a failure and the owner exports again; a stored bundle stays.
        }
        return stored
    }

    private fun copyExactly(input: InputStream, output: OutputStream, size: Long) {
        val buffer = ByteArray(BUFFER)
        var left = size
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(left, BUFFER.toLong()).toInt())
            if (read < 0) throw EOFException("bundle ended $left bytes early")
            output.write(buffer, 0, read)
            left -= read
        }
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
