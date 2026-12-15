package com.runpro.core.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.io.path.inputStream

/** Kind of per-run raw sensor stream stored on the watch and pulled on demand by the phone. */
enum class RawDataKind(val code: Int, val bit: Int) {
    IMU(1, 1),
    RUNPOD(2, 2);

    companion object {
        fun fromCode(code: Int): RawDataKind? = entries.firstOrNull { it.code == code }

        fun toMask(kinds: Set<RawDataKind>): Int = kinds.fold(0) { acc, kind -> acc or kind.bit }

        fun fromMask(mask: Int): Set<RawDataKind> =
            entries.filterTo(linkedSetOf()) { (mask and it.bit) != 0 }
    }
}

data class RawDataRequest(val runId: String, val kinds: Set<RawDataKind>)

data class RawDataResponseHeader(val status: Int, val message: String, val fileCount: Int)

data class RawDataFileHeader(
    val kind: RawDataKind,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String
)

/**
 * Wire format for on-demand raw IMU / runpod file transfers over [CHANNEL_PATH]:
 * - request: `RPRQ`, version (byte), runId (UTF), kindsMask (byte);
 * - response header: `RPRS`, version (byte), status (byte: 0 OK, 1 NOT_FOUND, 2 ERROR),
 *   message, fileCount;
 * - file header × fileCount: kind (byte), fileName (UTF), sizeBytes (long), sha256 (32 bytes),
 *   body bytes;
 * - ack: `RPRA`, version (byte), receivedCount (int32).
 */
object RawDataProtocol {
    const val VERSION: Int = 1
    const val CHANNEL_PATH: String = "/runpro/raw-data"
    const val WATCH_RAW_DATA_CAPABILITY: String = "runpro_raw_data_provider"
    const val MAX_FILE_BYTES: Long = 128L * 1024 * 1024
    const val MAX_FILES: Int = 64

    const val STATUS_OK: Int = 0
    const val STATUS_NOT_FOUND: Int = 1
    const val STATUS_ERROR: Int = 2

    private const val REQUEST_MAGIC = 0x52505251 // "RPRQ"
    private const val RESPONSE_MAGIC = 0x52505253 // "RPRS"
    private const val ACK_MAGIC = 0x52505241 // "RPRA"
    private const val SHA256_BYTES = 32
    private const val MAX_MESSAGE_CHARS = 500
    private val RUN_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val IMU_FILE_PATTERN = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,180}\\.imu")
    private val RUNPOD_FILE_PATTERN =
        Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,170}\\.runpod\\.jsonl\\.gz")

    fun isValidRunId(runId: String): Boolean = RUN_ID_PATTERN.matches(runId) &&
        ".." !in runId

    fun isValidFileName(name: String, kind: RawDataKind): Boolean {
        if (".." in name || '/' in name || '\\' in name) return false
        return when (kind) {
            RawDataKind.IMU -> IMU_FILE_PATTERN.matches(name)
            RawDataKind.RUNPOD -> RUNPOD_FILE_PATTERN.matches(name)
        }
    }

    fun writeRequest(output: OutputStream, request: RawDataRequest) {
        require(isValidRunId(request.runId)) { "Invalid run id: ${request.runId}" }
        require(request.kinds.isNotEmpty()) { "At least one raw data kind is required" }
        val data = DataOutputStream(output)
        data.writeInt(REQUEST_MAGIC)
        data.writeByte(VERSION)
        data.writeUTF(request.runId)
        data.writeByte(RawDataKind.toMask(request.kinds))
        data.flush()
    }

    fun readRequest(input: InputStream): RawDataRequest {
        val data = DataInputStream(input)
        expect(data.readInt() == REQUEST_MAGIC) { "not a RunPro raw data request" }
        val version = data.readUnsignedByte()
        expect(version == VERSION) { "unknown raw request version $version" }
        val runId = data.readUTF()
        expect(isValidRunId(runId)) { "bad run id" }
        val kinds = RawDataKind.fromMask(data.readUnsignedByte())
        expect(kinds.isNotEmpty()) { "no raw data kinds requested" }
        return RawDataRequest(runId, kinds)
    }

    fun writeResponseHeader(output: OutputStream, header: RawDataResponseHeader) {
        val data = DataOutputStream(output)
        data.writeInt(RESPONSE_MAGIC)
        data.writeByte(VERSION)
        data.writeByte(header.status)
        data.writeUTF(header.message.take(MAX_MESSAGE_CHARS))
        data.writeInt(header.fileCount)
        data.flush()
    }

    fun readResponseHeader(input: InputStream): RawDataResponseHeader {
        val data = DataInputStream(input)
        expect(data.readInt() == RESPONSE_MAGIC) { "not a RunPro raw data response" }
        val version = data.readUnsignedByte()
        expect(version == VERSION) { "unknown raw response version $version" }
        val status = data.readUnsignedByte()
        expect(status in STATUS_OK..STATUS_ERROR) { "bad raw status $status" }
        val message = data.readUTF()
        val count = data.readInt()
        expect(count in 0..MAX_FILES) { "bad raw file count $count" }
        return RawDataResponseHeader(status, message, count)
    }

    fun writeFileHeader(output: OutputStream, header: RawDataFileHeader) {
        require(isValidFileName(header.fileName, header.kind)) {
            "Invalid raw file name: ${header.fileName}"
        }
        val data = DataOutputStream(output)
        data.writeByte(header.kind.code)
        data.writeUTF(header.fileName)
        data.writeLong(header.sizeBytes)
        data.write(SyncProtocol.hexToBytes(header.sha256))
        data.flush()
    }

    fun readFileHeader(input: InputStream): RawDataFileHeader {
        val data = DataInputStream(input)
        val kindCode = data.readUnsignedByte()
        val kind = RawDataKind.fromCode(kindCode)
        expect(kind != null) { "unknown raw kind $kindCode" }
        val resolvedKind = requireNotNull(kind)
        val name = data.readUTF()
        expect(isValidFileName(name, resolvedKind)) { "bad raw file name $name" }
        val size = data.readLong()
        expect(size in 1..MAX_FILE_BYTES) { "bad raw file size $size" }
        val sha = ByteArray(SHA256_BYTES).also(data::readFully)
        return RawDataFileHeader(resolvedKind, name, size, SyncProtocol.bytesToHex(sha))
    }

    fun writeAck(output: OutputStream, receivedCount: Int) {
        val data = DataOutputStream(output)
        data.writeInt(ACK_MAGIC)
        data.writeByte(VERSION)
        data.writeInt(receivedCount)
        data.flush()
    }

    fun readAck(input: InputStream): Int {
        val data = DataInputStream(input)
        expect(data.readInt() == ACK_MAGIC) { "not a RunPro raw data ack" }
        val version = data.readUnsignedByte()
        expect(version == VERSION) { "unknown raw ack version $version" }
        val count = data.readInt()
        expect(count in 0..MAX_FILES) { "bad ack count $count" }
        return count
    }

    internal fun sha256(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use {
            it.copyTo(OutputStream.nullOutputStream())
        }
        return SyncProtocol.bytesToHex(digest.digest())
    }
}

private inline fun expect(condition: Boolean, message: () -> String) {
    if (!condition) throw SyncProtocolException(message())
}
