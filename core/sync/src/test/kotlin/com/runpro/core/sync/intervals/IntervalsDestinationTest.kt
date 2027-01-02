package com.runpro.core.sync.intervals

import com.runpro.core.sync.export.DeferralKind
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.HttpResponse
import com.runpro.core.sync.export.HttpTransport
import com.runpro.core.sync.export.MultipartFilePart
import com.runpro.core.sync.export.UploadStatus
import com.runpro.core.sync.export.runExportTest
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class IntervalsDestinationTest {
    @TempDir lateinit var temp: Path
    private val runs get() = Files.createDirectories(temp.resolve("runs"))
    private val state get() = temp.resolve("intervals")
    private val store get() = IntervalsCredentialsStore(state)
    private val http = FakeHttp()
    private fun destination() = IntervalsDestination(runs, state, http)
    private fun file(name: String = "a.fit") = Files.write(runs.resolve(name), byteArrayOf(1, 2, 3))
    private fun connect() = store.save(IntervalsCredentials("123", "private-key"))

    @Test fun `multipart bytes auth opt in and restart skip uploaded hash`() = runExportTest {
        val file = file()
        assertFalse(destination().configuration().ready)
        connect()
        assertEquals(ExportResult.Skipped, destination().autoUpload(file))
        destination().setAutoUpload(true)
        val result = destination().autoUpload(file) as ExportResult.Complete
        assertEquals("i42", result.activityId)
        assertEquals("https://intervals.icu/activities/i42", result.activityUrl)
        assertEquals("https://intervals.icu/api/v1/athlete/123/activities", http.url)
        assertEquals(
            "Basic " + Base64.getEncoder().encodeToString("API_KEY:private-key".toByteArray()),
            http.auth
        )
        assertEquals("file", http.part!!.fieldName)
        assertEquals("a.fit", http.part!!.fileName)
        assertContentEquals(Files.readAllBytes(file), http.part!!.bytes)
        assertTrue(destination().configuration().autoUpload)
        assertTrue((destination().uploadFile(file) as ExportResult.Complete).alreadyUploaded)
        assertEquals(1, http.calls)
        Files.write(file, byteArrayOf(4, 5))
        assertEquals(UploadStatus.PENDING, destination().runState(file).status)
        destination().uploadFile(file)
        assertEquals(2, http.calls)
        assertContentEquals(byteArrayOf(4, 5), Files.readAllBytes(file))
    }

    @Test fun `server duplicate resolves original activity after interrupted local completion`() =
        runExportTest {
            connect()
            http.response = HttpResponse(200, """[{"icu_athlete_id":"123","id":"i42"}]""")
            val file = file()
            assertTrue((destination().uploadFile(file) as ExportResult.Complete).alreadyUploaded)
            assertEquals(
                "https://intervals.icu/activities/i42",
                destination().runState(file).activityUrl
            )
            assertTrue((destination().uploadFile(file) as ExportResult.Complete).alreadyUploaded)
            assertEquals(1, http.calls)
        }

    @Test fun `auth and rate limits defer batch then resume on restart`() = runExportTest {
        connect()
        val file = file()
        file("b.fit")
        for ((status, kind) in listOf(
            401 to DeferralKind.AUTH_REQUIRED,
            403 to DeferralKind.AUTH_REQUIRED,
            429 to DeferralKind.RATE_LIMITED
        )) {
            http.response = HttpResponse(status, "private-key must never be shown")
            val result = destination().uploadPending().single() as ExportResult.Deferred
            assertEquals(kind, result.kind)
            assertFalse(result.reason.contains("private-key"))
            assertEquals(UploadStatus.PENDING, destination().runState(file).status)
        }
        http.response = HttpResponse(201, """[{"id":"i42"}]""")
        assertEquals(
            listOf(UploadStatus.UPLOADED, UploadStatus.UPLOADED),
            destination().uploadPending().map {
                it.status
            }
        )
    }

    @Test fun `invalid success and server errors fail safely and retry without editing FIT`() =
        runExportTest {
            connect()
            val file = file()
            val original = Files.readAllBytes(file)
            for (body in listOf(
                "[]",
                "{}",
                "bad-json",
                "[{\"id\":\"../secret\"}]",
                "[{\"id\":null}]"
            )) {
                http.response = HttpResponse(201, body)
                assertEquals(UploadStatus.FAILED, destination().uploadFile(file).status)
            }
            http.response = HttpResponse(500, "private-key")
            val failure = destination().uploadFile(file) as ExportResult.Failed
            assertFalse(failure.reason.contains("private-key"))
            http.failure = IOException("private-key")
            val networkFailure = destination().uploadFile(file) as ExportResult.Failed
            assertFalse(networkFailure.reason.contains("private-key"))
            http.failure = null
            http.response = HttpResponse(201, """[{"id":"i42"}]""")
            assertEquals(UploadStatus.UPLOADED, destination().uploadFile(file).status)
            assertContentEquals(original, Files.readAllBytes(file))
        }

    @Test fun `credential store survives restart redacts secrets and clears`() {
        connect()
        assertEquals("private-key", store.read()!!.apiKey)
        assertFalse(store.read().toString().contains("private-key"))
        assertEquals(
            "rw-------",
            java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(state.resolve("credentials.json"))
            )
        )
        assertFailsWith<IllegalArgumentException> { IntervalsCredentials("../123", "key") }
        assertFailsWith<IllegalArgumentException> { IntervalsCredentials("123", "\nkey") }
        Files.writeString(state.resolve("credentials.json"), "bad-json")
        assertNull(store.read())
        connect()
        store.clear()
        assertNull(store.read())
        assertFalse(destination().configuration().ready)
    }

    @Test fun `changing athlete after disconnect resets ledger and requires new auto opt in`() =
        runExportTest {
            connect()
            val file = file()
            destination().setAutoUpload(true)
            destination().uploadFile(file)
            store.clear()
            store.save(IntervalsCredentials("456", "other-key"))
            assertFalse(destination().configuration().autoUpload)
            assertEquals(UploadStatus.PENDING, destination().runState(file).status)
            destination().uploadFile(file)
            assertEquals(2, http.calls)
            assertTrue(http.url!!.contains("/456/"))
        }

    private class FakeHttp : HttpTransport {
        var response = HttpResponse(201, """[{"id":"i42"}]""")
        var failure: IOException? = null
        var calls = 0
        var url: String? = null
        var auth: String? = null
        var part: MultipartFilePart? = null
        override fun postMultipart(
            url: String,
            headers: Map<String, String>,
            fields: Map<String, String>,
            filePart: MultipartFilePart
        ): HttpResponse {
            calls++
            this.url = url
            auth = headers["Authorization"]
            part = filePart
            assertTrue(fields.isEmpty())
            failure?.let { throw it }
            return response
        }
        override fun postForm(url: String, formFields: Map<String, String>): HttpResponse =
            error("Unexpected form")
        override fun get(url: String, headers: Map<String, String>): HttpResponse =
            error("Unexpected GET")
    }
}
