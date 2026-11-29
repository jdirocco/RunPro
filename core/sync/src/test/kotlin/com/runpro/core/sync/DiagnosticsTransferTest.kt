package com.runpro.core.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path
import java.util.zip.ZipInputStream
import kotlin.io.path.readBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class DiagnosticsTransferTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `a bundle zips the summary and every existing file under its name`() {
        val log = dir.resolve("sensor-000001.log").also { it.writeText("line 1\nline 2\n") }
        val trace = dir.resolve("run-1.jsonl").also {
            it.writeText("{\"type\":\"trace_header\"}\n")
        }
        val bundle = dir.resolve("bundle.zip")
        DiagnosticsBundle.write(
            bundle,
            summary = "RunPro diagnostics\n",
            entries = listOf(
                BundleEntry("sensor-log/sensor-000001.log", log),
                BundleEntry("traces/run-1.jsonl", trace),
                BundleEntry("traces/gone.jsonl", dir.resolve("gone.jsonl"))
            )
        )
        val unzipped = unzip(bundle.readBytes())
        assertEquals(
            listOf(
                DiagnosticsBundle.SUMMARY_NAME,
                "sensor-log/sensor-000001.log",
                "traces/run-1.jsonl"
            ),
            unzipped.keys.toList()
        )
        assertEquals("line 1\nline 2\n", unzipped.getValue("sensor-log/sensor-000001.log"))
        assertEquals("RunPro diagnostics\n", unzipped.getValue(DiagnosticsBundle.SUMMARY_NAME))
    }

    @Test
    fun `the phone stores the exact bundle and the watch learns where`() {
        val bundle = bundle()
        val sink = MemorySink()
        val link = Exchange(DiagnosticsInbox(sink))
        val result = DiagnosticsUpload.send(link, bundle, "runpro-diagnostics-1.zip")
        assertEquals(
            DiagnosticsUpload.Result.Delivered("Download/RunPro/runpro-diagnostics-1.zip"),
            result
        )
        assertContentEquals(bundle.readBytes(), sink.committed.getValue("runpro-diagnostics-1.zip"))
        assertTrue(sink.aborted.isEmpty())
    }

    @Test
    fun `a bundle changed on the way is discarded and reported as failed`() {
        val sink = MemorySink()
        val link = Exchange(DiagnosticsInbox(sink), corrupt = true)
        val result = DiagnosticsUpload.send(link, bundle(), "runpro-diagnostics-1.zip")
        assertIs<DiagnosticsUpload.Result.Failed>(result)
        assertTrue(sink.committed.isEmpty())
        assertEquals(listOf("runpro-diagnostics-1.zip"), sink.aborted)
    }

    @Test
    fun `no reachable phone is reported, not thrown`() {
        val result = DiagnosticsUpload.send({ null }, bundle(), "runpro-diagnostics-1.zip")
        assertEquals(DiagnosticsUpload.Result.PhoneUnreachable, result)
        val failing = DiagnosticsUpload.send(
            { throw java.io.IOException("channel open failed") },
            bundle(),
            "runpro-diagnostics-1.zip"
        )
        assertIs<DiagnosticsUpload.Result.Failed>(failing)
    }

    @Test
    fun `a name that could leave the downloads folder is refused before anything is stored`() {
        val sink = MemorySink()
        val bytes = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).apply {
                writeInt(0x52504431) // "RPD1"
                writeByte(DiagnosticsProtocol.VERSION)
                writeUTF("../../evil.zip")
                writeLong(1)
                write(ByteArray(32))
                write(0)
            }
        }.toByteArray()
        val outcome = DiagnosticsInbox(sink).receive(BufferChannel(bytes))
        assertIs<DiagnosticsInbox.Outcome.Refused>(outcome)
        assertTrue(sink.committed.isEmpty() && sink.aborted.isEmpty())
    }

    private fun bundle(): Path = dir.resolve("bundle.zip").also { file ->
        val log = dir.resolve("sensor-000001.log").also { it.writeText("x".repeat(10_000)) }
        DiagnosticsBundle.write(file, "summary", listOf(BundleEntry("sensor-log/a.log", log)))
    }

    private fun unzip(bytes: ByteArray): Map<String, String> {
        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry }.forEach {
                entries[it.name] =
                    zip.readBytes().decodeToString()
            }
        }
        return entries
    }

    /** Keeps committed bundles in memory, like the phone's downloads folder. */
    private class MemorySink : DiagnosticsSink {
        val committed = mutableMapOf<String, ByteArray>()
        val aborted = mutableListOf<String>()

        override fun open(name: String): DiagnosticsTarget = object : DiagnosticsTarget {
            private val bytes = ByteArrayOutputStream()
            override val output: OutputStream = bytes

            override fun commit(): String {
                committed[name] = bytes.toByteArray()
                return "Download/RunPro/$name"
            }

            override fun abort() {
                aborted += name
            }
        }
    }

    /** The phone answers once the watch starts reading, after the whole offer was written. */
    private class Exchange(
        private val inbox: DiagnosticsInbox,
        private val corrupt: Boolean = false
    ) : PhoneLink {
        override fun open(): SyncChannel = object : SyncChannel {
            private val sent = ByteArrayOutputStream()
            override val output: OutputStream = sent
            override val input: InputStream by lazy {
                val bytes = sent.toByteArray()
                if (corrupt) {
                    bytes[bytes.size - 3] =
                        (bytes[bytes.size - 3].toInt() xor 0x40).toByte()
                }
                val phone = BufferChannel(bytes)
                inbox.receive(phone)
                ByteArrayInputStream(phone.reply.toByteArray())
            }

            override fun close() = Unit
        }
    }
}
