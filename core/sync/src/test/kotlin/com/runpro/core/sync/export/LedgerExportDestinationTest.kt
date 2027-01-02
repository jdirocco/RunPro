package com.runpro.core.sync.export

import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class LedgerExportDestinationTest {
    @Test
    fun `opt in batch retry duplicate resolution restart and replacement preserve FIT`(
        @TempDir temp: Path
    ) = runExportTest {
        val runs = Files.createDirectories(temp.resolve("runs"))
        val file = Files.write(runs.resolve("a.fit"), byteArrayOf(1, 2, 3))
        val bytes = Files.readAllBytes(file)
        val fake = Fake(runs, temp.resolve("fake"))
        assertEquals(ExportResult.Skipped, fake.autoUpload(file))
        assertEquals(0, fake.calls)
        fake.setAutoUpload(true)
        fake.next = ExportResult.Failed("offline")
        assertEquals(UploadStatus.FAILED, fake.uploadPending().single().status)
        fake.next = ExportResult.Complete("duplicate-id", "https://example.test/duplicate-id")
        assertEquals(UploadStatus.UPLOADED, fake.uploadFile(file).status)
        assertEquals(2, fake.calls)
        val restarted = Fake(runs, temp.resolve("fake"))
        assertTrue(restarted.configuration().autoUpload)
        assertEquals(UploadStatus.UPLOADED, restarted.uploadPending().single().status)
        assertEquals(0, restarted.calls)
        assertEquals("https://example.test/duplicate-id", restarted.runState(file).activityUrl)
        assertContentEquals(bytes, Files.readAllBytes(file))
        Files.write(file, byteArrayOf(4, 5))
        assertEquals(UploadStatus.PENDING, restarted.runState(file).status)
        restarted.autoUpload(file)
        assertEquals(1, restarted.calls)
    }

    @Test
    fun `processing resumes and rate limit defers batch without failure`(@TempDir temp: Path) =
        runExportTest {
            val runs = Files.createDirectories(temp.resolve("runs"))
            val file = Files.write(runs.resolve("a.fit"), byteArrayOf(1))
            Files.write(runs.resolve("b.fit"), byteArrayOf(2))
            val fake = Fake(runs, temp.resolve("fake"))
            fake.next = ExportResult.Processing("job-1")
            fake.uploadFile(file)
            val restarted = Fake(runs, temp.resolve("fake"))
            restarted.next = ExportResult.Deferred("rate limit")
            assertEquals(1, restarted.uploadPending().size)
            assertEquals("job-1", restarted.resumed)
            assertEquals(UploadStatus.PROCESSING, restarted.runState(file).status)
            assertFalse(restarted.runState(file).error != null)
            restarted.next = ExportResult.Complete("done")
            restarted.uploadFile(file)
            assertEquals(UploadStatus.UPLOADED, restarted.runState(file).status)
        }

    @Test
    fun `batch isolates a failed file`(@TempDir temp: Path) = runExportTest {
        val runs = Files.createDirectories(temp.resolve("runs"))
        Files.write(runs.resolve("a.fit"), byteArrayOf(1))
        Files.write(runs.resolve("b.fit"), byteArrayOf(2))
        val fake = Fake(runs, temp.resolve("fake"))
        fake.results =
            mapOf("a.fit" to ExportResult.Failed("invalid"), "b.fit" to ExportResult.Complete("b"))
        assertEquals(
            listOf(UploadStatus.FAILED, UploadStatus.UPLOADED),
            fake.uploadPending().map {
                it.status
            }
        )
        assertEquals(2, fake.calls)
    }

    @Test
    fun `equivalent directory paths work and outside symlinks are refused`(@TempDir temp: Path) =
        runExportTest {
            val actual = Files.createDirectories(temp.resolve("actual"))
            val alias = Files.createSymbolicLink(temp.resolve("alias"), actual)
            val fit = Files.write(actual.resolve("run.fit"), byteArrayOf(1))
            val fake = Fake(alias, temp.resolve("state"))
            assertEquals(UploadStatus.UPLOADED, fake.uploadFile(fit).status)
            val outside = Files.write(temp.resolve("outside.fit"), byteArrayOf(2))
            val link = Files.createSymbolicLink(actual.resolve("escape.fit"), outside)
            kotlin.test.assertFailsWith<IllegalArgumentException> { fake.uploadFile(link) }
            assertEquals(1, fake.calls)
        }

    private class Fake(runs: Path, state: Path) : LedgerExportDestination("fake", runs, state) {
        var calls = 0
        var resumed: String? = null
        var results = emptyMap<String, ExportResult>()
        var next: ExportResult = ExportResult.Complete("id")
        override fun isConfigured(): Boolean = true
        override suspend fun send(
            fileName: String,
            bytes: ByteArray,
            previous: UploadEntry?
        ): ExportResult {
            calls++
            resumed = previous?.uploadId
            return results[fileName] ?: next
        }
    }
}

/** These fakes complete synchronously; no coroutine runtime dependency in core. */
internal fun runExportTest(block: suspend () -> Unit) {
    var completed: Result<Unit>? = null
    block.startCoroutine(object : Continuation<Unit> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<Unit>) {
            completed = result
        }
    })
    checkNotNull(completed).getOrThrow()
}
