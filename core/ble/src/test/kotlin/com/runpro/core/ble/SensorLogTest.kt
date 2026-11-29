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
    fun `the log rolls over and keeps only the newest files within the limits`() {
        SensorLog(dir, maxFileBytes = 300, maxFiles = 3).use { log ->
            repeat(100) { log.append(WALL + it, it * 1_000L, "line %03d".format(it)) }
            val files = log.files()
            assertEquals(3, files.size)
            assertTrue(files.all { it.fileSize() <= 300 }, "${files.map { it.fileSize() }}")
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
    fun `a new log after a restart starts a new file and never overwrites an old one`() {
        SensorLog(dir).use { it.append(WALL, 1, "before the restart") }
        SensorLog(dir).use { log ->
            log.append(WALL, 2, "after the restart")
            val files = log.files()
            assertEquals(listOf("sensor-000001.log", "sensor-000002.log"), files.map { it.name })
            assertTrue(files[0].readLines().single().endsWith("before the restart"))
            assertTrue(files[1].readLines().single().endsWith("after the restart"))
        }
    }

    @Test
    fun `files that are not log segments are neither listed nor deleted`() {
        val other = dir.resolve("notes.txt").also { it.writeText("keep") }
        SensorLog(dir, maxFileBytes = 100, maxFiles = 1).use { log ->
            repeat(10) { log.append(WALL, it.toLong(), "line $it") }
            assertTrue(log.files().none { it == other })
        }
        assertTrue(Files.exists(other))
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
