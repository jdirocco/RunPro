package com.runpro.wear.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.ble.BleConnectionState
import com.runpro.core.ble.SourceDiagnostic
import com.runpro.core.ble.SourceState
import com.runpro.core.model.SourceId
import com.runpro.core.sync.DiagnosticsBundle
import com.runpro.core.sync.DiagnosticsInbox
import com.runpro.core.sync.DiagnosticsSink
import com.runpro.core.sync.DiagnosticsTarget
import com.runpro.core.sync.PhoneLink
import com.runpro.core.sync.SyncChannel
import com.runpro.wear.sync.WatchStorage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.zip.ZipInputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class DiagnosticsExportTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val now = ZonedDateTime.of(2026, 11, 29, 8, 30, 15, 0, ZoneOffset.UTC)
    private val stored = mutableMapOf<String, ByteArray>()

    @After
    fun clean() {
        WatchStorage.sensorLog(app).deleteRecursively()
        WatchStorage.traces(app).deleteRecursively()
    }

    @Test
    fun `export sends the sensor log, the debug traces and the live view to the phone`() {
        WatchStorage.sensorLog(app).apply { mkdirs() }.resolve("sensor-000001.log")
            .writeText(
                "2026-11-29T08:00:00.000Z +1.000 ble:AA:BB:CC:DD:EE:01 session=1 CONNECTING\n"
            )
        WatchStorage.traces(app).apply { mkdirs() }.resolve("run-1-42.jsonl")
            .writeText("{\"type\":\"trace_header\",\"version\":1,\"name\":\"run-1\"}\n")
        val rows = listOf(
            SourceDiagnostic(
                SourceId.ble("AA:BB:CC:DD:EE:01"),
                "Strap",
                SourceState.RECEIVING,
                lastSampleAgeMillis = 800,
                samples = 1_200,
                link = BleConnectionState.STREAMING,
                rssi = -64,
                drops = 1,
                reconnects = 1
            )
        )

        val status = DiagnosticsExport.export(app, rows, phone(), now)

        val name = "runpro-diagnostics-20261129-083015.zip"
        assertEquals(ExportStatus.Delivered("Download/RunPro/$name"), status)
        val entries = unzip(stored.getValue(name))
        assertEquals(
            listOf(
                DiagnosticsBundle.SUMMARY_NAME,
                "sensor-log/sensor-000001.log",
                "traces/run-1-42.jsonl"
            ),
            entries.keys.toList()
        )
        val summary = entries.getValue(DiagnosticsBundle.SUMMARY_NAME)
        assertTrue(
            summary,
            summary.contains("Strap ble:AA:BB:CC:DD:EE:01, link streaming, receiving")
        )
        assertTrue(summary, summary.contains("rssi -64 dBm, drops 1, reconnects 1"))
        assertTrue(
            "the bundle is not kept on the watch",
            app.cacheDir.resolve("diagnostics").list().isNullOrEmpty()
        )
        assertTrue(WatchStorage.traces(app).resolve("run-1-42.jsonl").exists())
    }

    @Test
    fun `no phone in reach changes nothing on the watch`() {
        assertEquals(
            ExportStatus.PhoneUnreachable,
            DiagnosticsExport.export(app, emptyList(), {
                null
            }, now)
        )
        assertTrue(app.cacheDir.resolve("diagnostics").list().isNullOrEmpty())
    }

    /** The phone's inbox, answering once the watch reads the ack. */
    private fun phone(): PhoneLink {
        val sink = DiagnosticsSink { name ->
            object : DiagnosticsTarget {
                private val bytes = ByteArrayOutputStream()
                override val output: OutputStream = bytes

                override fun commit(): String {
                    stored[name] = bytes.toByteArray()
                    return "Download/RunPro/$name"
                }

                override fun abort() = Unit
            }
        }
        return PhoneLink {
            object : SyncChannel {
                private val sent = ByteArrayOutputStream()
                override val output: OutputStream = sent
                override val input: InputStream by lazy {
                    val reply = ByteArrayOutputStream()
                    DiagnosticsInbox(sink).receive(
                        object : SyncChannel {
                            override val input: InputStream =
                                ByteArrayInputStream(sent.toByteArray())
                            override val output: OutputStream = reply
                            override fun close() = Unit
                        }
                    )
                    ByteArrayInputStream(reply.toByteArray())
                }

                override fun close() = Unit
            }
        }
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
}
