package com.runpro.core.sync

import com.runpro.core.journal.ImuStream
import com.runpro.core.model.ImuBatch
import com.runpro.core.model.ImuReading
import com.runpro.core.model.ImuSensor
import com.runpro.core.model.RunId
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class RawDataTransferTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `fetches IMU only, Runpod only, and both together including multi-segment runs`() {
        val imuDir = dir.resolve("imu")
        val runpodDir = dir.resolve("runpod").also { Files.createDirectories(it) }
        val runId = RunId("run-123")
        writeSampleImuSegments(imuDir, runId)
        val rp1 = runpodDir.resolve("run-123.runpod.jsonl.gz").apply {
            writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 1, 2, 3))
        }
        val rp2 = runpodDir.resolve("run-123.2.runpod.jsonl.gz").apply {
            writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 4, 5, 6))
        }

        val link = serverLink(RawDataServer(imuDir, runpodDir))

        val imuSink = MemorySink()
        val imuOutcome = RawDataClient.fetch(link, runId.value, setOf(RawDataKind.IMU), imuSink)
        assertIs<RawDataClient.Outcome.Downloaded>(imuOutcome)
        assertEquals(listOf("run-123.imu", "run-123.2.imu"), imuSink.committed.keys.toList())
        val imuSegments = ImuStream.segments(imuDir, runId)
        assertContentEquals(imuSegments[0].readBytes(), imuSink.committed.getValue("run-123.imu"))
        assertContentEquals(imuSegments[1].readBytes(), imuSink.committed.getValue("run-123.2.imu"))

        val rpSink = MemorySink()
        val rpOutcome = RawDataClient.fetch(link, runId.value, setOf(RawDataKind.RUNPOD), rpSink)
        assertIs<RawDataClient.Outcome.Downloaded>(rpOutcome)
        assertEquals(
            listOf("run-123.runpod.jsonl.gz", "run-123.2.runpod.jsonl.gz"),
            rpSink.committed.keys.toList()
        )
        assertContentEquals(rp1.readBytes(), rpSink.committed.getValue("run-123.runpod.jsonl.gz"))
        assertContentEquals(rp2.readBytes(), rpSink.committed.getValue("run-123.2.runpod.jsonl.gz"))

        val bothSink = MemorySink()
        val bothOutcome = RawDataClient.fetch(
            link,
            runId.value,
            setOf(RawDataKind.IMU, RawDataKind.RUNPOD),
            bothSink
        )
        assertIs<RawDataClient.Outcome.Downloaded>(bothOutcome)
        assertEquals(4, bothSink.committed.size)
        assertTrue(imuSegments.all { Files.exists(it) })
        assertTrue(Files.exists(rp1) && Files.exists(rp2))
    }

    private fun writeSampleImuSegments(imuDir: Path, runId: RunId) {
        val start = Timestamp(1_000_000L, 1_800_000_000_000L)
        repeat(2) {
            ImuStream.create(imuDir, runId, start).use {
                it.append(
                    ImuBatch(
                        start,
                        SourceId.WATCH_IMU,
                        ImuSensor.ACCELEROMETER,
                        listOf(ImuReading(0L, 0.1f, -9.8f, 0.2f))
                    )
                )
            }
        }
    }

    @Test
    fun `returns NotFound when watch has no segments for requested run`() {
        val server = RawDataServer(dir.resolve("imu"), dir.resolve("runpod"))
        val sink = MemorySink()
        val outcome = RawDataClient.fetch(
            serverLink(server),
            "missing-run",
            setOf(RawDataKind.IMU),
            sink
        )
        assertEquals(RawDataClient.Outcome.NotFound(setOf(RawDataKind.IMU)), outcome)
        assertTrue(sink.committed.isEmpty())
        assertTrue(sink.aborted.isEmpty())
    }

    @Test
    fun `returns WatchUnreachable when link returns null`() {
        val outcome = RawDataClient.fetch(
            { null },
            "run-1",
            setOf(RawDataKind.RUNPOD),
            MemorySink()
        )
        assertEquals(RawDataClient.Outcome.WatchUnreachable, outcome)
    }

    @Test
    fun `aborts target and returns Failed on SHA-256 mismatch`() {
        val imuDir = dir.resolve("imu")
        val runId = RunId("run-corrupt")
        val start = Timestamp(1_000L, 1_000L)
        ImuStream.create(imuDir, runId, start).use {
            it.append(
                ImuBatch(
                    start,
                    SourceId.WATCH_IMU,
                    ImuSensor.ACCELEROMETER,
                    listOf(ImuReading(0L, 1f, 2f, 3f))
                )
            )
        }
        val server = RawDataServer(imuDir, dir.resolve("runpod"))
        val sink = MemorySink()
        val outcome = RawDataClient.fetch(
            serverLink(server, corruptLastByte = true),
            runId.value,
            setOf(RawDataKind.IMU),
            sink
        )
        assertIs<RawDataClient.Outcome.Failed>(outcome)
        assertTrue(sink.committed.isEmpty())
        assertEquals(listOf("run-corrupt.imu"), sink.aborted)
    }

    @Test
    fun `server rejects path-traversal runId`() {
        val server = RawDataServer(dir.resolve("imu"), dir.resolve("runpod"))
        val toServer = ByteArrayOutputStream()
        java.io.DataOutputStream(toServer).apply {
            writeInt(0x52505251)
            writeByte(RawDataProtocol.VERSION)
            writeUTF("../etc/passwd")
            writeByte(RawDataKind.IMU.bit)
        }
        val toClient = ByteArrayOutputStream()
        val result = server.serve(
            object : SyncChannel {
                override val input = ByteArrayInputStream(toServer.toByteArray())
                override val output = toClient
                override fun close() = Unit
            }
        )
        assertIs<RawDataServer.Result.Rejected>(result)
        val response = RawDataProtocol.readResponseHeader(
            ByteArrayInputStream(toClient.toByteArray())
        )
        assertEquals(RawDataProtocol.STATUS_ERROR, response.status)
    }

    @Test
    fun `bidirectional piped streams exchange acks on NotFound and Served without closing early`() {
        val imuDir = dir.resolve("imu")
        val runpodDir = dir.resolve("runpod").also { Files.createDirectories(it) }
        writeSampleImuSegments(imuDir, RunId("run-pipe"))
        val server = RawDataServer(imuDir, runpodDir)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val (notFoundOutcome, notFoundResult) = runPipedRawTransfer(server, executor, "missing")
            assertEquals(RawDataClient.Outcome.NotFound(setOf(RawDataKind.IMU)), notFoundOutcome)
            assertIs<RawDataServer.Result.NotFound>(notFoundResult)

            val (okOutcome, okResult) = runPipedRawTransfer(server, executor, "run-pipe")
            assertIs<RawDataClient.Outcome.Downloaded>(okOutcome)
            val served = assertIs<RawDataServer.Result.Served>(okResult)
            assertEquals(2, served.filesSent)
            assertEquals(2, served.ackedCount)
        } finally {
            executor.shutdownNow()
        }
    }

    private fun runPipedRawTransfer(
        server: RawDataServer,
        executor: java.util.concurrent.ExecutorService,
        runId: String
    ): Pair<RawDataClient.Outcome, RawDataServer.Result> {
        val c2sOut = PipedOutputStream()
        val c2sIn = PipedInputStream(c2sOut, 64 * 1024)
        val s2cOut = PipedOutputStream()
        val s2cIn = PipedInputStream(s2cOut, 64 * 1024)
        val serverFuture: Future<RawDataServer.Result> = executor.submit<RawDataServer.Result> {
            server.serve(
                object : SyncChannel {
                    override val input = c2sIn
                    override val output = s2cOut
                    override fun close() = Unit
                }
            ).also {
                s2cOut.close()
                c2sIn.close()
            }
        }
        val link = PhoneLink {
            object : SyncChannel {
                override val input = s2cIn
                override val output = c2sOut
                override fun close() {
                    c2sOut.close()
                    s2cIn.close()
                }
            }
        }
        val outcome = RawDataClient.fetch(link, runId, setOf(RawDataKind.IMU), MemorySink())
        return outcome to serverFuture.get()
    }

    private fun serverLink(server: RawDataServer, corruptLastByte: Boolean = false): PhoneLink =
        PhoneLink {
            val requestBytes = ByteArrayOutputStream()
            val responseBytes = ByteArrayOutputStream()
            var responseSent = false
            object : SyncChannel {
                private lateinit var responseIn: InputStream

                override val output: OutputStream = object : OutputStream() {
                    override fun write(b: Int) = requestBytes.write(b)
                    override fun write(b: ByteArray, off: Int, len: Int) =
                        requestBytes.write(b, off, len)

                    override fun flush() = ensureServed()
                }

                override val input: InputStream
                    get() {
                        ensureServed()
                        return responseIn
                    }

                private fun ensureServed() {
                    if (responseSent) return
                    responseSent = true
                    server.serve(
                        object : SyncChannel {
                            override val input = ByteArrayInputStream(requestBytes.toByteArray())
                            override val output = responseBytes
                            override fun close() = Unit
                        }
                    )
                    val payload = responseBytes.toByteArray()
                    if (corruptLastByte && payload.isNotEmpty()) {
                        payload[payload.lastIndex] = (payload[payload.lastIndex].toInt() xor 0xFF)
                            .toByte()
                    }
                    responseIn = ByteArrayInputStream(payload)
                }

                override fun close() = Unit
            }
        }

    private class MemorySink : RawDataSink {
        val committed = linkedMapOf<String, ByteArray>()
        val aborted = mutableListOf<String>()

        override fun open(kind: RawDataKind, watchFileName: String): RawDataTarget {
            val buffer = ByteArrayOutputStream()
            return object : RawDataTarget {
                override val output: OutputStream = buffer
                override fun commit(): String {
                    committed[watchFileName] = buffer.toByteArray()
                    return "Download/RunPro/$watchFileName"
                }

                override fun abort() {
                    aborted += watchFileName
                }
            }
        }
    }
}
