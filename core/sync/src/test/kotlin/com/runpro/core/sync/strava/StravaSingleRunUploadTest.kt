package com.runpro.core.sync.strava

import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.UploadStatus
import com.runpro.core.sync.export.runExportTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.jupiter.api.io.TempDir

/** The phone's per-run Strava button (#295) relies on `uploadFile` touching only the chosen run. */
class StravaSingleRunUploadTest {
    @Test
    fun `uploadFile uploads and retries only the chosen run`(@TempDir temp: Path) {
        val runs = Files.createDirectories(temp.resolve("runs"))
        val original = byteArrayOf(1, 2, 3)
        val chosen = Files.write(runs.resolve("run-01.fit"), original)
        Files.write(runs.resolve("run-02.fit"), byteArrayOf(4, 5, 6))
        val config = StravaConfig(clientId = "1", clientSecret = "secret")
        val stores = StravaStores.fileBacked(temp.resolve("strava"))
        stores.tokens.save(
            StravaTokens("access", "refresh", expiresAtEpochSeconds = Long.MAX_VALUE / 2)
        )
        val transport = FailOnceTransport()
        val uploader = StravaUploader(runs, config, StravaApiClient(config, transport), stores)
        fun statuses() = uploader.listRuns().associate { it.fileName to it.status }

        assertIs<StravaUploader.FileOutcome.Failed>(uploader.uploadFile(chosen))
        assertEquals(StravaUploadStatus.FAILED, statuses()["run-01.fit"])
        assertIs<StravaUploader.FileOutcome.Uploaded>(uploader.uploadFile(chosen))
        assertIs<StravaUploader.FileOutcome.AlreadyUploaded>(uploader.uploadFile(chosen))

        assertEquals(listOf("run-01.fit", "run-01.fit"), transport.uploads)
        assertEquals(
            mapOf(
                "run-01.fit" to StravaUploadStatus.UPLOADED,
                "run-02.fit" to StravaUploadStatus.PENDING
            ),
            statuses()
        )
        assertContentEquals(original, Files.readAllBytes(chosen))
    }

    @Test
    fun `shared Strava contract keeps opt in retry and existing ledger identities`(
        @TempDir temp: Path
    ) = runExportTest {
        val runs = Files.createDirectories(temp.resolve("runs"))
        val fit = Files.write(runs.resolve("run.fit"), byteArrayOf(1, 2, 3))
        val state = temp.resolve("strava")
        val stores = StravaStores.fileBacked(state)
        stores.tokens.save(StravaTokens("access", "refresh", Long.MAX_VALUE / 2))
        val config = StravaConfig("1", "secret")
        val transport = FailOnceTransport()
        fun adapter() = StravaExportDestination(
            StravaUploader(
                runs,
                config,
                StravaApiClient(config, transport),
                StravaStores.fileBacked(state)
            )
        )
        val destination = adapter()
        assertEquals(ExportResult.Skipped, destination.autoUpload(fit))
        destination.setAutoUpload(true)
        assertIs<ExportResult.Failed>(destination.autoUpload(fit))
        assertIs<ExportResult.Complete>(destination.uploadFile(fit))
        assertEquals("https://www.strava.com/activities/77", adapter().runState(fit).activityUrl)
        assertEquals(UploadStatus.UPLOADED, adapter().runState(fit).status)
        assertEquals(
            true,
            assertIs<ExportResult.Complete>(adapter().uploadPending().single()).alreadyUploaded
        )
        assertEquals(listOf("run.fit", "run.fit"), transport.uploads)
        assertEquals(77L, StravaUploadLedger(state).get("run.fit")?.activityId)
    }

    private class FailOnceTransport : StravaHttpTransport {
        val uploads = mutableListOf<String>()

        override fun postForm(url: String, formFields: Map<String, String>): StravaHttpResponse =
            error("Unexpected token request")

        override fun postMultipart(
            url: String,
            headers: Map<String, String>,
            fields: Map<String, String>,
            filePart: MultipartFilePart
        ): StravaHttpResponse {
            uploads += filePart.fileName
            val body = if (uploads.size == 1) {
                """{"id":1,"status":"Error","error":"Try again","activity_id":null}"""
            } else {
                """{"id":2,"status":"Ready","error":null,"activity_id":77}"""
            }
            return StravaHttpResponse(201, body)
        }

        override fun get(url: String, headers: Map<String, String>): StravaHttpResponse =
            error("Unexpected poll")
    }
}
