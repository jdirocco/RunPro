package com.runpro.core.sync.runalyze

import com.runpro.core.sync.export.DeferralKind
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.HttpResponse
import com.runpro.core.sync.export.HttpTransport
import com.runpro.core.sync.export.MultipartFilePart
import com.runpro.core.sync.export.UploadStatus
import com.runpro.core.sync.export.runExportTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class RunalyzeExportDestinationTest {
    @Test
    fun `upload persists ledger, keeps FIT read-only, and re-uploads on hash change`(
        @TempDir temp: Path
    ) = runExportTest {
        val runs = Files.createDirectories(temp.resolve("runs"))
        val stateDir = temp.resolve("runalyze")
        val fitBytes = byteArrayOf(1, 2, 3, 4)
        val fitFile = Files.write(runs.resolve("run-1.fit"), fitBytes)
        val transport = FakeTransport().apply {
            postResponses += HttpResponse(
                201,
                """{"activity_id":101,"activity_url":"https://runalyze.com/shared/r101"}"""
            )
            postResponses += HttpResponse(201, """{"activity_id":202}""")
        }
        val tokenStore = FileRunalyzeTokenStore(stateDir)
        val destination = RunalyzeExportDestination(
            runsDir = runs,
            stateDir = stateDir,
            tokenStore = tokenStore,
            client = RunalyzeApiClient(transport = transport)
        )

        // Unconfigured destination skips auto-upload and defers manual upload without network calls.
        assertFalse(destination.configuration().ready)
        assertEquals(ExportResult.Skipped, destination.autoUpload(fitFile))
        assertIs<ExportResult.Deferred>(destination.uploadFile(fitFile))
        assertEquals(0, transport.postCount)

        // Configure token; auto-upload still defaults to opt-in (false).
        tokenStore.save(RunalyzeCredentials("runalyze-token-1"))
        assertTrue(destination.configuration().ready)
        assertFalse(destination.configuration().autoUpload)
        assertEquals(ExportResult.Skipped, destination.autoUpload(fitFile))
        assertEquals(0, transport.postCount)

        // Upload succeeds and persists in files/runalyze/uploads.json.
        val first = assertIs<ExportResult.Complete>(destination.uploadFile(fitFile))
        assertEquals("101", first.activityId)
        assertEquals("https://runalyze.com/shared/r101", first.activityUrl)
        assertFalse(first.alreadyUploaded)
        assertEquals(1, transport.postCount)
        assertTrue(Files.isRegularFile(stateDir.resolve("uploads.json")))
        assertContentEquals(fitBytes, Files.readAllBytes(fitFile))

        // Restarted destination skips already-uploaded hash and preserves link.
        val restarted = RunalyzeExportDestination(
            runsDir = runs,
            stateDir = stateDir,
            client = RunalyzeApiClient(transport = transport)
        )
        val state = restarted.runState(fitFile)
        assertEquals(UploadStatus.UPLOADED, state.status)
        assertEquals("https://runalyze.com/shared/r101", state.activityUrl)
        val repeated = assertIs<ExportResult.Complete>(restarted.uploadFile(fitFile))
        assertTrue(repeated.alreadyUploaded)
        assertEquals(1, transport.postCount)

        // Hash change (e.g. calibrated replacement FIT) triggers re-upload via auto-upload when enabled.
        restarted.setAutoUpload(true)
        Files.write(fitFile, byteArrayOf(5, 6, 7, 8))
        assertEquals(UploadStatus.PENDING, restarted.runState(fitFile).status)
        val replaced = assertIs<ExportResult.Complete>(restarted.autoUpload(fitFile))
        assertEquals("202", replaced.activityId)
        assertNull(replaced.activityUrl)
        assertEquals(2, transport.postCount)
        assertContentEquals(byteArrayOf(5, 6, 7, 8), Files.readAllBytes(fitFile))
    }

    @Test
    fun `duplicate response resolves as Complete without repeating upload`(@TempDir temp: Path) =
        runExportTest {
            val runs = Files.createDirectories(temp.resolve("runs"))
            val stateDir = temp.resolve("runalyze")
            val fitFile = Files.write(runs.resolve("dup.fit"), byteArrayOf(9, 8, 7))
            FileRunalyzeTokenStore(stateDir).save(RunalyzeCredentials("tok"))
            val transport = FakeTransport().apply {
                postResponses += HttpResponse(
                    409,
                    """{"message":"Duplicate","activity_id":555,"activity_url":"https://runalyze.com/shared/555"}"""
                )
            }
            val destination = RunalyzeExportDestination(
                runsDir = runs,
                stateDir = stateDir,
                client = RunalyzeApiClient(transport = transport)
            )

            val result = assertIs<ExportResult.Complete>(destination.uploadFile(fitFile))
            assertTrue(result.alreadyUploaded)
            assertEquals("555", result.activityId)
            assertEquals("https://runalyze.com/shared/555", result.activityUrl)
            assertEquals(UploadStatus.UPLOADED, destination.runState(fitFile).status)
            assertEquals(
                "https://runalyze.com/shared/555",
                destination.runState(fitFile).activityUrl
            )

            // Subsequent batch does not re-upload.
            val batch = destination.uploadPending()
            assertEquals(1, batch.size)
            assertIs<ExportResult.Complete>(batch.single())
            assertEquals(1, transport.postCount)
        }

    @Test
    fun `auth error and rate limit defer batch without marking files failed`(@TempDir temp: Path) =
        runExportTest {
            val runs = Files.createDirectories(temp.resolve("runs"))
            val stateDir = temp.resolve("runalyze")
            val firstFile = Files.write(runs.resolve("a.fit"), byteArrayOf(1))
            val secondFile = Files.write(runs.resolve("b.fit"), byteArrayOf(2))
            FileRunalyzeTokenStore(stateDir).save(RunalyzeCredentials("bad-tok"))
            val transport = FakeTransport().apply {
                postResponses += HttpResponse(401, """{"message":"Unauthorized"}""")
                postResponses += HttpResponse(429, """{"message":"Slow down"}""")
            }
            val destination = RunalyzeExportDestination(
                runsDir = runs,
                stateDir = stateDir,
                client = RunalyzeApiClient(transport = transport)
            )

            val authBatch = destination.uploadPending()
            assertEquals(1, authBatch.size)
            val authDeferred = assertIs<ExportResult.Deferred>(authBatch.single())
            assertEquals(DeferralKind.AUTH_REQUIRED, authDeferred.kind)
            assertEquals(1, transport.postCount)
            assertEquals(UploadStatus.PENDING, destination.runState(firstFile).status)
            assertNull(destination.runState(firstFile).error)
            assertEquals(UploadStatus.PENDING, destination.runState(secondFile).status)

            val rateBatch = destination.uploadPending()
            assertEquals(1, rateBatch.size)
            val rateDeferred = assertIs<ExportResult.Deferred>(rateBatch.single())
            assertEquals(DeferralKind.RATE_LIMITED, rateDeferred.kind)
            assertEquals(2, transport.postCount)
            assertEquals(UploadStatus.PENDING, destination.runState(firstFile).status)
            assertNull(destination.runState(firstFile).error)
        }

    @Test
    fun `processing upload resumes via GET after restart without re-uploading`(
        @TempDir temp: Path
    ) = runExportTest {
        val runs = Files.createDirectories(temp.resolve("runs"))
        val stateDir = temp.resolve("runalyze")
        val fitFile = Files.write(runs.resolve("queued.fit"), byteArrayOf(4, 2))
        FileRunalyzeTokenStore(stateDir).save(RunalyzeCredentials("tok"))
        val transport = FakeTransport().apply {
            postResponses += HttpResponse(202, """{"id":8888,"status":"queued"}""")
            getResponses += HttpResponse(429, """{"message":"Rate limited"}""")
            getResponses += HttpResponse(
                200,
                """{"id":8888,"status":"success","activity_id":9999,""" +
                    """"activity_url":"https://runalyze.com/shared/9999"}"""
            )
        }
        val first = RunalyzeExportDestination(
            runsDir = runs,
            stateDir = stateDir,
            client = RunalyzeApiClient(transport = transport)
        )

        val queued = assertIs<ExportResult.Processing>(first.uploadFile(fitFile))
        assertEquals("8888", queued.uploadId)
        assertEquals(UploadStatus.PROCESSING, first.runState(fitFile).status)
        assertEquals(1, transport.postCount)
        assertEquals(0, transport.getCount)

        // Restarted instance checks status via GET; rate limit preserves PROCESSING state.
        val restarted = RunalyzeExportDestination(
            runsDir = runs,
            stateDir = stateDir,
            client = RunalyzeApiClient(transport = transport)
        )
        val deferred = assertIs<ExportResult.Deferred>(restarted.uploadFile(fitFile))
        assertEquals(DeferralKind.RATE_LIMITED, deferred.kind)
        assertEquals(1, transport.postCount)
        assertEquals(1, transport.getCount)
        assertEquals(UploadStatus.PROCESSING, restarted.runState(fitFile).status)

        // Next check completes without any second POST.
        val done = assertIs<ExportResult.Complete>(restarted.uploadFile(fitFile))
        assertEquals("9999", done.activityId)
        assertEquals("https://runalyze.com/shared/9999", done.activityUrl)
        assertEquals(1, transport.postCount)
        assertEquals(2, transport.getCount)
        assertEquals(UploadStatus.UPLOADED, restarted.runState(fitFile).status)
    }

    private class FakeTransport : HttpTransport {
        val postResponses = ArrayDeque<HttpResponse>()
        val getResponses = ArrayDeque<HttpResponse>()
        var postCount = 0
        var getCount = 0

        override fun postForm(url: String, formFields: Map<String, String>): HttpResponse =
            error("Unexpected postForm")

        override fun postMultipart(
            url: String,
            headers: Map<String, String>,
            fields: Map<String, String>,
            filePart: MultipartFilePart
        ): HttpResponse {
            postCount++
            return postResponses.removeFirst()
        }

        override fun get(url: String, headers: Map<String, String>): HttpResponse {
            getCount++
            return getResponses.removeFirst()
        }
    }
}
