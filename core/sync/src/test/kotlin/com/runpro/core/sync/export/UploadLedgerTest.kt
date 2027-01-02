package com.runpro.core.sync.export

import com.runpro.core.sync.sha256
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class UploadLedgerTest {
    @Test
    fun `separate instances atomically retain concurrent updates`(@TempDir temp: Path) {
        val first = UploadLedger(temp)
        val second = UploadLedger(temp)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            (1..20).map { index ->
                executor.submit {
                    val ledger = if (index % 2 == 0) first else second
                    ledger.record(UploadEntry("$index.fit", "hash-$index", UploadStatus.PENDING))
                }
            }.forEach { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(20, UploadLedger(temp).readAll().size)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `automatic preferences default to opt out`(@TempDir temp: Path) {
        val preferences = AutoUploadPreferences(temp)
        assertEquals(false, preferences.read())
        Files.writeString(temp.resolve("preferences.json"), "broken")
        assertEquals(false, preferences.read())
        preferences.save(true)
        assertEquals(true, AutoUploadPreferences(temp).read())
    }

    @Test
    fun `legacy numeric Strava identities survive restart and shared writes`(@TempDir temp: Path) {
        Files.writeString(
            temp.resolve("uploads.json"),
            """[
                {"fileName":"run.fit","sha256":"abc","status":"PROCESSING", "uploadId":42,
                 "updatedAtEpochMillis":7}
            ]
            """.trimIndent()
        )
        val ledger = UploadLedger(temp)
        assertEquals("42", ledger.get("run.fit")?.uploadId)
        ledger.record(
            ledger.get("run.fit")!!.copy(status = UploadStatus.UPLOADED, activityId = "99")
        )
        assertEquals("99", UploadLedger(temp).get("run.fit")?.activityId)
        assertTrue(Files.list(temp).use { it.count() } == 1L)
    }

    @Test
    fun `matching hash alone determines current status and replacement is pending`(
        @TempDir temp: Path
    ) {
        val file = Files.write(temp.resolve("run.fit"), byteArrayOf(1, 2))
        val ledger = UploadLedger(temp.resolve("fake"))
        ledger.record(
            UploadEntry(
                "run.fit",
                sha256(file),
                UploadStatus.UPLOADED,
                activityId = "uuid",
                activityUrl = "https://example.test/uuid"
            )
        )
        assertEquals(UploadStatus.UPLOADED, ledger.current(file)?.status)
        assertEquals("uuid", UploadLedger(temp.resolve("fake")).current(file)?.activityId)
        Files.write(file, byteArrayOf(3, 4))
        assertNull(ledger.current(file))
        assertEquals("uuid", ledger.get("run.fit")?.activityId)
    }
}
