package com.runpro.wear.diagnostics

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class WatchProcessExitsTest {
    @get:Rule val temporary = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = shadowOf(app.getSystemService(ActivityManager::class.java))

    @Test
    fun `Android history maps to sensor lines and the cursor survives adapter recreation`() {
        manager.addApplicationExitInfo(exit(WALL + 2, ApplicationExitInfo.REASON_ANR))
        manager.addApplicationExitInfo(exit(WALL, ApplicationExitInfo.REASON_CRASH))
        val lines = mutableListOf<String>()
        WatchProcessExits(app).logNew { lines.add(it) }
        assertEquals(2, lines.size)
        assertEquals(
            "previous process exit 2026-12-12T12:47:13Z reason=CRASH " +
                "(test description) importance=100 pss=123kB rss=456kB",
            lines.first()
        )
        assertTrue(lines.last().contains("reason=ANR"))
        WatchProcessExits(app).logNew { lines.add(it) }
        assertEquals(2, lines.size)
        manager.addApplicationExitInfo(exit(WALL + 3, ApplicationExitInfo.REASON_PACKAGE_UPDATED))
        WatchProcessExits(app).logNew { lines.add(it) }
        assertEquals(3, lines.size)
        assertTrue(lines.last().contains("reason=PACKAGE_UPDATED"))
    }

    @Test
    fun `partial batch failure retries all exits including ones sharing a timestamp`() {
        manager.addApplicationExitInfo(exit(WALL, ApplicationExitInfo.REASON_CRASH))
        manager.addApplicationExitInfo(exit(WALL, ApplicationExitInfo.REASON_ANR))
        var attempts = 0
        WatchProcessExits(app).logNew { ++attempts == 1 }
        assertEquals(2, attempts)
        val retry = mutableListOf<String>()
        WatchProcessExits(app).logNew { retry.add(it) }
        assertEquals(2, retry.size)
        WatchProcessExits(app).logNew { retry.add(it) }
        assertEquals(2, retry.size)
    }

    @Test
    fun `unavailable history is non-fatal and leaves the cursor for a later retry`() {
        manager.addApplicationExitInfo(exit(WALL, ApplicationExitInfo.REASON_USER_REQUESTED))
        WatchProcessExits(app, readHistory = { throw SecurityException("unavailable") }).logNew {
            error("Must not append when the query fails")
        }
        val lines = mutableListOf<String>()
        WatchProcessExits(app).logNew { lines.add(it) }
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("reason=USER_REQUESTED"))
    }

    @Test
    fun `exit history reaches the real sensor file before later notes and is not repeated`() {
        manager.addApplicationExitInfo(exit(WALL, ApplicationExitInfo.REASON_LOW_MEMORY))
        val directory = temporary.newFolder()
        WatchSensorLog(directory).use { log ->
            log.note("service started")
            log.previousProcessExits(app)
            log.note("after history")
        }
        val first = awaitNote(directory, "after history")
        assertEquals(3, first.size)
        assertTrue(first[1].contains("previous process exit"))
        assertTrue(first[1].contains("reason=LOW_MEMORY"))
        WatchSensorLog(directory).use { log ->
            log.previousProcessExits(app)
            log.note("recreated")
        }
        val second = awaitNote(directory, "recreated")
        assertEquals(1, second.count { it.contains("previous process exit") })
    }

    @Test
    fun `unwritable sensor log does not consume exit history`() {
        manager.addApplicationExitInfo(exit(WALL, ApplicationExitInfo.REASON_CRASH_NATIVE))
        val file = temporary.newFile()
        WatchSensorLog(file).use { it.previousProcessExits(app) }
        val deadline = System.nanoTime() + 5_000_000_000
        while (!logStopped() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(logStopped())
        val directory = temporary.newFolder()
        WatchSensorLog(directory).use { log ->
            log.previousProcessExits(app)
            log.note("after retry")
        }
        assertTrue(awaitNote(directory, "after retry").any { it.contains("reason=CRASH_NATIVE") })
    }

    private fun logStopped() = ShadowLog.getLogsForTag("SensorLog")
        .any { it.msg == "Sensor log stopped; recording continues" }

    private fun awaitNote(directory: File, note: String): List<String> {
        val deadline = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < deadline) {
            val lines = directory.listFiles().orEmpty()
                .sortedBy { it.name }
                .flatMap { it.readLines() }
            if (lines.any { it.endsWith(note) }) return lines
            Thread.sleep(10)
        }
        error("Sensor log did not reach $note")
    }

    private fun exit(time: Long, reason: Int): ApplicationExitInfo =
        ApplicationExitInfoBuilder.newBuilder()
            .setProcessName(app.packageName)
            .setTimestamp(time)
            .setReason(reason)
            .setImportance(100)
            .setDescription("test description")
            .setPss(123)
            .setRss(456)
            .build()

    private companion object {
        const val WALL = 1_797_079_633_000L
    }
}
