package com.runpro.core.ble

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class SensorLogTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `a line carries the wall clock in UTC, the monotonic time and the message`() {
        SensorLog(dir).use { it.append(WALL, 12_345, "ble:AA session=3 CONNECTING -> STREAMING") }
        val file = dir.resolve("sensor-000001.log")
        assertEquals(
            listOf("2023-11-14T22:13:20.000Z +12.345 ble:AA session=3 CONNECTING -> STREAMING"),
            file.readLines()
        )
    }

    @Test
    fun `line breaks inside a message never split a line`() {
        SensorLog(dir).use { it.append(WALL, 0, "discovery rejected: first\nsecond\r\nthird") }
        val lines = SensorLog(dir).use { it.files() }.flatMap { it.readLines() }
        assertEquals(1, lines.size)
        assertTrue(lines.single().endsWith("discovery rejected: first second third"))
    }

    @Test
    fun `the log rolls over and keeps only the newest files within the byte limit`() {
        SensorLog(dir, maxFileBytes = 300, maxTotalBytes = 900).use { log ->
            repeat(100) { log.append(WALL + it, it * 1_000L, "line %03d".format(it)) }
            val files = log.files()
            assertTrue(files.isNotEmpty())
            assertTrue(files.all { it.fileSize() <= 300 }, "${files.map { it.fileSize() }}")
            assertTrue(
                files.sumOf { it.fileSize() } <= 900,
                "total=${files.sumOf { it.fileSize() }}"
            )
            val lines = files.flatMap { it.readLines() }
            assertTrue(lines.last().endsWith("line 099"))
            val kept = lines.map { it.takeLast(3).toInt() }
            assertEquals(
                (kept.first()..99).toList(),
                kept,
                "the kept lines are the newest, in order"
            )
        }
    }

    @Test
    fun `a new log after a restart reuses the newest file when it fits and never overwrites`() {
        SensorLog(dir).use { it.append(WALL, 1, "before the restart") }
        SensorLog(dir).use { log ->
            log.append(WALL, 2, "after the restart")
            val files = log.files()
            assertEquals(listOf("sensor-000001.log"), files.map { it.name })
            val lines = files.single().readLines()
            assertEquals(2, lines.size)
            assertTrue(lines[0].endsWith("before the restart"))
            assertTrue(lines[1].endsWith("after the restart"))
        }
    }

    @Test
    fun `a new log after a restart rolls over when the newest file is full or has a torn line`() {
        SensorLog(dir, maxFileBytes = 100, maxTotalBytes = 300).use {
            it.append(WALL, 1, "fills most of the first file segment")
        }
        SensorLog(dir, maxFileBytes = 100, maxTotalBytes = 300).use { log ->
            log.append(WALL, 2, "must roll because first file would exceed maxFileBytes")
            assertEquals(
                listOf("sensor-000001.log", "sensor-000002.log"),
                log.files().map { it.name }
            )
        }

        // Simulate a process killed mid-write leaving a segment without a trailing newline.
        dir.resolve("sensor-000003.log").writeText("2023-11-14T22:13:20.000Z +3.000 partial")
        SensorLog(dir, maxFileBytes = 500, maxTotalBytes = 2_000).use { log ->
            log.append(WALL, 4, "clean line after torn tail")
            assertEquals("sensor-000004.log", log.files().last().name)
            assertEquals(
                listOf("2023-11-14T22:13:20.000Z +3.000 partial"),
                dir.resolve("sensor-000003.log").readLines()
            )
            assertTrue(
                log.files().last().readLines().single().endsWith("clean line after torn tail")
            )
        }
    }

    @Test
    fun `many short restarts after a large run log do not evict the run log`() {
        val maxFileBytes = 1_024L
        val maxTotalBytes = 8 * maxFileBytes
        // Simulate a run producing multiple full segments plus a stop line (issue #206).
        SensorLog(dir, maxFileBytes = maxFileBytes, maxTotalBytes = maxTotalBytes).use { runLog ->
            repeat(40) {
                runLog.append(WALL + it * 1_000L, it * 1_000L, "ble:AA transition %03d".format(it))
            }
            runLog.append(WALL + 50_000L, 50_000L, "battery 92% -> 80% in 1:30:00")
        }
        val runLines = SensorLog(dir, maxFileBytes = maxFileBytes, maxTotalBytes = maxTotalBytes)
            .use { it.files() }
            .flatMap { it.readLines() }
        assertEquals(41, runLines.size)

        // Follow with 25 short-lived service instances writing 2 lines each.
        repeat(25) { restart ->
            SensorLog(dir, maxFileBytes = maxFileBytes, maxTotalBytes = maxTotalBytes).use { log ->
                val t = 100_000L + restart * 1_000L
                log.append(WALL + t, t, "service started")
                log.append(WALL + t + 100L, t + 100L, "service destroyed")
            }
        }

        val files = SensorLog(dir, maxFileBytes = maxFileBytes, maxTotalBytes = maxTotalBytes)
            .use { it.files() }
        assertTrue(files.sumOf { it.fileSize() } <= maxTotalBytes)
        val allLines = files.flatMap { it.readLines() }
        assertTrue(
            allLines.take(runLines.size) == runLines,
            "all lines from the run log must still be present after 25 short restarts"
        )
        assertTrue(allLines.any { it.contains("battery 92% -> 80% in 1:30:00") })
        assertEquals(runLines.size + 50, allLines.size)
    }

    @Test
    fun `pre-existing tiny segments do not evict an older large segment under the byte cap`() {
        val runContent = (1..20).joinToString("") {
            "2023-11-14T22:13:20.000Z +$it.000 run event $it\n"
        }
        dir.resolve("sensor-000170.log").writeText(runContent)
        // Ten tiny 2-line segments already on disk from before the upgrade.
        for (i in 171..180) {
            dir.resolve("sensor-%06d.log".format(i)).writeText(
                "2023-11-14T22:20:00.000Z +1.000 service started\n" +
                    "2023-11-14T22:20:01.000Z +2.000 service destroyed\n"
            )
        }
        SensorLog(dir, maxFileBytes = 4_096, maxTotalBytes = 16_384).use { log ->
            log.append(WALL, 3_000, "service started")
            val files = log.files()
            assertTrue(files.any { it.name == "sensor-000170.log" })
            assertEquals(
                runContent.lines().filter { it.isNotEmpty() },
                dir.resolve("sensor-000170.log").readLines()
            )
        }
    }

    @Test
    fun `files that are not log segments are neither listed nor deleted`() {
        val other = dir.resolve("notes.txt").also { it.writeText("keep") }
        SensorLog(dir, maxFileBytes = 100, maxTotalBytes = 100).use { log ->
            repeat(10) { log.append(WALL, it.toLong(), "line $it") }
            assertTrue(log.files().none { it == other })
        }
        assertTrue(Files.exists(other))
    }

    @Test
    fun `invalid limits are rejected`() {
        assertFailsWith<IllegalArgumentException> { SensorLog(dir, maxFileBytes = 0) }
        assertFailsWith<IllegalArgumentException> {
            SensorLog(dir, maxFileBytes = 200, maxTotalBytes = 100)
        }
    }

    @Test
    fun `a destination that cannot be written reports an IOException`() {
        val file = dir.resolve("not-a-directory").also { it.writeText("") }
        assertFailsWith<IOException> {
            SensorLog(file).use { it.append(WALL, 0, "lost") }
        }
    }

    private companion object {
        const val WALL = 1_700_000_000_000L
    }
}
