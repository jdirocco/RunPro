package com.runpro.core.ble

import com.runpro.core.model.RunId
import com.runpro.core.model.Timestamp
import java.nio.file.Files
import java.util.concurrent.Executor
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RunpodCaptureTest {
    private val inline = Executor { it.run() }
    private val strap = PairedSensor.of("00:11:22:33:44:55", BleSensorKind.HEART_RATE)
    private val footpod = PairedSensor.of("AA:BB:CC:DD:EE:FF", BleSensorKind.FOOTPOD)

    @Test
    fun `ignores strap notifications and creates no file until foot notifies while running`() {
        val dir = Files.createTempDirectory("runpod-capture-lazy")
        try {
            val runId = RunId("run-1")
            val capture = RunpodCapture(dir, inline)
            capture.follow(runId, running = true, active = true)
            capture.record(
                BleRawNotification(
                    Timestamp(1_000L, 1_000L),
                    strap,
                    1L,
                    GattUuids.HEART_RATE_MEASUREMENT,
                    byteArrayOf(0x00, 0x8C.toByte()),
                    null
                )
            )
            assertTrue(RunpodStream.segments(dir, runId).isEmpty())

            capture.record(footNotification(1_000_000_000L))
            capture.follow(runId, running = false, active = true) // paused: flushes, stays open
            assertEquals(1, RunpodStream.segments(dir, runId).size)

            // Ignored while paused
            capture.record(footNotification(2_000_000_000L))
            // Resumed into same segment
            capture.follow(runId, running = true, active = true)
            capture.record(footNotification(3_000_000_000L))
            // Stopped: closes segment cleanly
            capture.follow(runId, running = false, active = false)
            capture.close()

            val segments = RunpodStream.segments(dir, runId)
            assertEquals(1, segments.size)
            val contents = RunpodStream.read(segments.single())
            assertEquals(2, contents.notifications.size)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `opens segment 2 when resumed in a new capture instance`() {
        val dir = Files.createTempDirectory("runpod-capture-resume")
        try {
            val runId = RunId("run-2")
            RunpodCapture(dir, inline).use { first ->
                first.follow(runId, running = true, active = true)
                first.record(footNotification(1_000_000_000L))
            }
            RunpodCapture(dir, inline).use { second ->
                second.follow(runId, running = true, active = true)
                second.record(footNotification(2_000_000_000L))
            }
            val segments = RunpodStream.segments(dir, runId)
            assertEquals(
                listOf("run-2.runpod.jsonl.gz", "run-2.2.runpod.jsonl.gz"),
                segments.map { it.name }
            )
            assertEquals(1, RunpodStream.read(segments[0]).notifications.size)
            assertEquals(1, RunpodStream.read(segments[1]).notifications.size)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `disables capture for the rest of the run on low battery or storage without throwing`() {
        val dir = Files.createTempDirectory("runpod-capture-limits")
        try {
            val run1 = RunId("run-low-batt")
            val notes = mutableListOf<String>()
            val capture = RunpodCapture(
                dir,
                inline,
                minFreeBytes = 100L,
                freeBytes = { 50L },
                onNote = notes::add
            )
            capture.follow(run1, running = true, active = true, lowBattery = false)
            capture.record(footNotification(1_000L))
            assertTrue(RunpodStream.segments(dir, run1).isEmpty())
            assertTrue(notes.any { "low storage" in it })

            val run2 = RunId("run-batt")
            val capture2 = RunpodCapture(
                dir,
                inline,
                minFreeBytes = 100L,
                freeBytes = { 10_000L },
                onNote = notes::add
            )
            capture2.follow(run2, running = true, active = true, lowBattery = false)
            capture2.record(footNotification(1_000L))
            capture2.follow(run2, running = true, active = true, lowBattery = true)
            capture2.follow(run2, running = true, active = true, lowBattery = false)
            capture2.record(footNotification(2_000L))
            capture2.close()

            val contents = RunpodStream.read(RunpodStream.segments(dir, run2).single())
            assertEquals(1, contents.notifications.size)
            assertTrue(notes.any { "low battery" in it })
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun footNotification(elapsedNanos: Long): BleRawNotification {
        val bytes = byteArrayOf(0x00, 0x00, 0x01, 0x55)
        return BleRawNotification(
            time = Timestamp(elapsedNanos, elapsedNanos / 1_000_000L),
            sensor = footpod,
            sessionId = 1L,
            characteristic = GattUuids.RSC_MEASUREMENT,
            rawBytes = bytes,
            parsed = GattParsers.parse(GattUuids.RSC_MEASUREMENT, bytes)
        )
    }
}
