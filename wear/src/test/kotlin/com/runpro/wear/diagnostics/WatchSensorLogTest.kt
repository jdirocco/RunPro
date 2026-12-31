package com.runpro.wear.diagnostics

import com.runpro.core.ble.BleLogLine
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class WatchSensorLogTest {
    @get:Rule val temporary = TemporaryFolder()

    private val strap = SourceId.ble("AA:BB:CC:DD:EE:01")

    @Test
    fun `BLE lines, sensor events and notes reach the log file in order`() {
        val directory = File(temporary.root, "sensor-log")
        WatchSensorLog(directory, wallClock = { WALL + 10_000 }, elapsed = { 10_000 }).use { log ->
            log.note("phase IDLE -> PREPARING")
            log.ble(BleLogLine(9_000, strap, 1, "CONNECTING -> STREAMING: subscribed"))
            log.event(SensorEvent.Disconnected(Timestamp(9_500_000_000, WALL + 9_500), strap, 133))
        }
        val lines = awaitLines(directory, 3)
        assertEquals(
            listOf(
                "2023-11-14T22:13:30.000Z +10.000 phase IDLE -> PREPARING",
                "2023-11-14T22:13:29.000Z +9.000 $strap session=1 CONNECTING -> STREAMING: subscribed",
                "2023-11-14T22:13:29.500Z +9.500 $strap sensor_disconnected status=133"
            ),
            lines
        )
    }

    @Test
    fun `keep screen on transitions are logged and unchanged values are ignored`() {
        val directory = File(temporary.root, "sensor-log-screen")
        WatchSensorLog(directory, wallClock = { WALL + 10_000 }, elapsed = { 10_000 }).use { log ->
            log.keepScreenOn(from = true, to = true)
            log.keepScreenOn(from = true, to = false)
            log.keepScreenOn(from = false, to = false)
            log.keepScreenOn(from = false, to = true)
        }
        val lines = awaitLines(directory, 2)
        assertEquals(
            listOf(
                "2023-11-14T22:13:30.000Z +10.000 keep screen on: true -> false",
                "2023-11-14T22:13:30.000Z +10.000 keep screen on: false -> true"
            ),
            lines
        )
    }

    @Test
    fun `a log that cannot be written stays silent and never throws to its callers`() {
        val file = temporary.newFile("not-a-directory")
        WatchSensorLog(file).use { log ->
            repeat(1_000) { log.note("line $it") }
            log.event(SensorEvent.GpsLost(Timestamp(0, 0), SourceId.HEALTH_SERVICES))
        }
        assertTrue(file.isFile)
    }

    private fun awaitLines(directory: File, count: Int): List<String> {
        val deadline = System.nanoTime() + 5_000_000_000
        var lines = emptyList<String>()
        while (System.nanoTime() < deadline) {
            lines = directory.listFiles().orEmpty().sortedBy { it.name }.flatMap { it.readLines() }
            if (lines.size >= count) break
            Thread.sleep(10)
        }
        return lines
    }

    private companion object {
        const val WALL = 1_700_000_000_000L
    }
}
