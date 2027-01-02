package com.runpro.core.sync.runalyze

import com.runpro.core.sync.export.HttpResponse
import com.runpro.core.sync.export.HttpTransport
import com.runpro.core.sync.export.MultipartFilePart
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunalyzeApiClientTest {
    @Test
    fun `uploadFit sends multipart FIT file with token header to Personal API endpoint`() {
        val transport = RecordingTransport(
            postResponse = HttpResponse(
                201,
                """{"id":123,"activity_id":456,"activity_url":"https://runalyze.com/activity/456"}"""
            )
        )
        val client = RunalyzeApiClient(transport = transport)
        val fitBytes = byteArrayOf(0x0E, 0x10, 0x20, 0x30)

        val result = client.uploadFit("my-personal-token", "morning-run.fit", fitBytes)

        assertEquals("https://runalyze.com/api/v1/activities/uploads", transport.lastUrl)
        assertEquals(mapOf("token" to "my-personal-token"), transport.lastHeaders)
        assertEquals(emptyMap(), transport.lastFields)
        val part = requireNotNull(transport.lastFilePart)
        assertEquals("file", part.fieldName)
        assertEquals("morning-run.fit", part.fileName)
        assertEquals("application/octet-stream", part.contentType)
        assertContentEquals(fitBytes, part.bytes)

        val uploaded = assertIs<RunalyzeApiClient.ApiResult.Uploaded>(result)
        assertEquals("456", uploaded.activityId)
        assertEquals("https://runalyze.com/activity/456", uploaded.activityUrl)
    }

    @Test
    fun `upload response ignores API self-link and non-http links`() {
        val transport = RecordingTransport(
            postResponse = HttpResponse(
                201,
                """{"id":777,"url":"https://runalyze.com/api/v1/activities/uploads/777"}"""
            )
        )
        val client = RunalyzeApiClient(transport = transport)
        val uploaded = assertIs<RunalyzeApiClient.ApiResult.Uploaded>(
            client.uploadFit("tok", "run.fit", byteArrayOf(1))
        )
        assertEquals("777", uploaded.activityId)
        assertNull(uploaded.activityUrl)

        transport.postResponse = HttpResponse(
            201,
            """{"activity_id":888,"activity_url":"javascript:alert(1)"}"""
        )
        val unsafe = assertIs<RunalyzeApiClient.ApiResult.Uploaded>(
            client.uploadFit("tok", "run.fit", byteArrayOf(1))
        )
        assertEquals("888", unsafe.activityId)
        assertNull(unsafe.activityUrl)
    }

    @Test
    fun `queued or 202 upload returns Processing and getUploadStatus queries upload id`() {
        val transport = RecordingTransport(
            postResponse = HttpResponse(202, """{"id":9001,"status":"queued"}"""),
            getResponse = HttpResponse(
                200,
                """{"id":9001,"status":"success","activityId":4242,"web_url":"https://runalyze.com/shared/abc"}"""
            )
        )
        val client = RunalyzeApiClient(transport = transport)

        val processing = assertIs<RunalyzeApiClient.ApiResult.Processing>(
            client.uploadFit("tok", "run.fit", byteArrayOf(1))
        )
        assertEquals("9001", processing.uploadId)

        val checked = assertIs<RunalyzeApiClient.ApiResult.Uploaded>(
            client.getUploadStatus("tok", "9001")
        )
        assertEquals("https://runalyze.com/api/v1/activities/uploads/9001", transport.lastUrl)
        assertEquals(mapOf("token" to "tok"), transport.lastHeaders)
        assertEquals("4242", checked.activityId)
        assertEquals("https://runalyze.com/shared/abc", checked.activityUrl)
    }

    @Test
    fun `duplicate responses map to Duplicate for 409 and duplicate error payloads`() {
        val transport = RecordingTransport(
            postResponse = HttpResponse(
                409,
                """{"message":"Duplicate activity","activity_id":321,""" +
                    """"activity_url":"https://runalyze.com/shared/dup"}"""
            )
        )
        val client = RunalyzeApiClient(transport = transport)
        val dup409 = assertIs<RunalyzeApiClient.ApiResult.Duplicate>(
            client.uploadFit("tok", "run.fit", byteArrayOf(1))
        )
        assertEquals("321", dup409.activityId)
        assertEquals("https://runalyze.com/shared/dup", dup409.activityUrl)

        transport.postResponse = HttpResponse(
            422,
            """{"error":"Activity is a duplicate of an existing workout"}"""
        )
        val dup422 = assertIs<RunalyzeApiClient.ApiResult.Duplicate>(
            client.uploadFit("tok", "run.fit", byteArrayOf(1))
        )
        assertNull(dup422.activityId)

        transport.postResponse = HttpResponse(
            200,
            """{"status":"duplicate","activity":{"id":654,"url":"https://runalyze.com/shared/xyz"}}"""
        )
        val dup200 = assertIs<RunalyzeApiClient.ApiResult.Duplicate>(
            client.uploadFit("tok", "run.fit", byteArrayOf(1))
        )
        assertEquals("654", dup200.activityId)
        assertEquals("https://runalyze.com/shared/xyz", dup200.activityUrl)
    }

    @Test
    fun `auth errors rate limits network failures and token redaction`() {
        val secret = "secret-token-xyz"
        val transport = RecordingTransport(
            postResponse = HttpResponse(401, """{"message":"Invalid token $secret"}""")
        )
        val client = RunalyzeApiClient(transport = transport)

        val unauth401 = assertIs<RunalyzeApiClient.ApiResult.Unauthorized>(
            client.uploadFit(secret, "run.fit", byteArrayOf(1))
        )
        assertFalse(unauth401.reason.contains(secret))

        transport.postResponse = HttpResponse(403, """{"error":"Forbidden"}""")
        assertIs<RunalyzeApiClient.ApiResult.Unauthorized>(
            client.uploadFit(secret, "run.fit", byteArrayOf(1))
        )

        transport.postResponse = HttpResponse(429, """{"message":"Too many requests"}""")
        val limited = assertIs<RunalyzeApiClient.ApiResult.RateLimited>(
            client.uploadFit(secret, "run.fit", byteArrayOf(1))
        )
        assertTrue(limited.reason.contains("Too many requests"))

        transport.failure = IOException("Connection reset for $secret")
        val failed = assertIs<RunalyzeApiClient.ApiResult.Failed>(
            client.uploadFit(secret, "run.fit", byteArrayOf(1))
        )
        assertFalse(failed.reason.contains(secret))
    }

    private class RecordingTransport(
        var postResponse: HttpResponse = HttpResponse(201, "{}"),
        var getResponse: HttpResponse = HttpResponse(200, "{}")
    ) : HttpTransport {
        var lastUrl: String? = null
        var lastHeaders: Map<String, String> = emptyMap()
        var lastFields: Map<String, String> = emptyMap()
        var lastFilePart: MultipartFilePart? = null
        var failure: IOException? = null

        override fun postForm(url: String, formFields: Map<String, String>): HttpResponse =
            error("Unexpected postForm")

        override fun postMultipart(
            url: String,
            headers: Map<String, String>,
            fields: Map<String, String>,
            filePart: MultipartFilePart
        ): HttpResponse {
            lastUrl = url
            lastHeaders = headers
            lastFields = fields
            lastFilePart = filePart
            failure?.let { throw it }
            return postResponse
        }

        override fun get(url: String, headers: Map<String, String>): HttpResponse {
            lastUrl = url
            lastHeaders = headers
            failure?.let { throw it }
            return getResponse
        }
    }
}
