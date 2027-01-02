package com.runpro.core.sync.runalyze

import com.runpro.core.sync.export.HttpResponse
import com.runpro.core.sync.export.HttpTransport
import com.runpro.core.sync.export.HttpUrlConnectionTransport
import com.runpro.core.sync.export.MultipartFilePart
import java.io.IOException
import java.net.URLEncoder
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Pure JVM client for Runalyze Personal API FIT uploads (`POST /api/v1/activities/uploads`) and
 * queued upload status checks (`GET /api/v1/activities/uploads/{id}`).
 */
class RunalyzeApiClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val transport: HttpTransport = HttpUrlConnectionTransport()
) {
    sealed interface ApiResult {
        data class Uploaded(val activityId: String? = null, val activityUrl: String? = null) :
            ApiResult

        data class Processing(val uploadId: String) : ApiResult

        data class Duplicate(val activityId: String? = null, val activityUrl: String? = null) :
            ApiResult

        data class Unauthorized(val reason: String) : ApiResult
        data class RateLimited(val reason: String) : ApiResult
        data class Failed(val reason: String, val statusCode: Int? = null) : ApiResult
    }

    fun uploadFit(token: String, fileName: String, fitBytes: ByteArray): ApiResult {
        val url = "${baseUrl.trimEnd('/')}$UPLOADS_PATH"
        return execute(token) {
            transport.postMultipart(
                url = url,
                headers = mapOf(TOKEN_HEADER to token),
                fields = emptyMap(),
                filePart = MultipartFilePart(
                    fieldName = FILE_FIELD_NAME,
                    fileName = fileName,
                    contentType = FIT_CONTENT_TYPE,
                    bytes = fitBytes
                )
            )
        }
    }

    fun getUploadStatus(token: String, uploadId: String): ApiResult {
        val encodedId = URLEncoder.encode(uploadId, Charsets.UTF_8)
        val url = "${baseUrl.trimEnd('/')}$UPLOADS_PATH/$encodedId"
        return execute(token) {
            transport.get(
                url = url,
                headers = mapOf(TOKEN_HEADER to token)
            )
        }
    }

    private fun execute(token: String, call: () -> HttpResponse): ApiResult {
        val response = try {
            call()
        } catch (e: IOException) {
            val message = redact(e.message ?: e.javaClass.simpleName, token)
            return ApiResult.Failed("Network error: $message")
        }
        return parseResponse(response, token)
    }

    private fun parseResponse(response: HttpResponse, token: String): ApiResult =
        when (response.statusCode) {
            in HTTP_OK_START..HTTP_OK_END -> parseSuccessResponse(response, token)

            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN ->
                ApiResult.Unauthorized(
                    extractApiMessage(response.body, token) ?: "Runalyze token rejected"
                )

            HTTP_CONFLICT -> parseDuplicateResponse(response.body)

            HTTP_TOO_MANY_REQUESTS ->
                ApiResult.RateLimited(
                    extractApiMessage(response.body, token) ?: "Runalyze rate limit exceeded"
                )

            HTTP_BAD_REQUEST, HTTP_UNPROCESSABLE_ENTITY -> {
                val message = extractApiMessage(response.body, token)
                if (isDuplicateText(message) || isDuplicateText(response.body)) {
                    parseDuplicateResponse(response.body)
                } else {
                    ApiResult.Failed(message ?: "HTTP ${response.statusCode}", response.statusCode)
                }
            }

            else -> ApiResult.Failed(
                reason = extractApiMessage(response.body, token) ?: "HTTP ${response.statusCode}",
                statusCode = response.statusCode
            )
        }

    private fun parseSuccessResponse(response: HttpResponse, token: String): ApiResult =
        if (response.body.isBlank()) {
            ApiResult.Uploaded()
        } else {
            val obj = parseJsonObject(response.body)
            if (obj == null) {
                ApiResult.Failed("Invalid Runalyze upload response", response.statusCode)
            } else {
                decodeSuccessJson(obj, response.statusCode, token)
            }
        }

    private fun decodeSuccessJson(obj: JsonObject, statusCode: Int, token: String): ApiResult {
        val status = obj.strField("status")?.trim()?.lowercase()
        val error = obj.strField("error")?.takeIf(String::isNotBlank)
        val message = obj.strField("message")?.takeIf(String::isNotBlank)
            ?: obj.strField("detail")?.takeIf(String::isNotBlank)
        val activityObj = obj["activity"] as? JsonObject
        val activityId = extractActivityId(obj, activityObj)
        val activityUrl = extractActivityUrl(obj, activityObj)
        val queueId = obj.idField("queue_id") ?: obj.idField("queueId")
        val uploadId = extractUploadId(obj, queueId)

        return when {
            status == STATUS_DUPLICATE || isDuplicateText(error) || isDuplicateText(message) ->
                ApiResult.Duplicate(activityId = activityId, activityUrl = activityUrl)

            status in ERROR_STATUSES || !error.isNullOrBlank() ->
                ApiResult.Failed(
                    reason = redact(error ?: message ?: "Runalyze upload failed", token),
                    statusCode = statusCode
                )

            isQueued(statusCode, status, activityId, queueId) && uploadId != null ->
                ApiResult.Processing(uploadId)

            else -> ApiResult.Uploaded(
                activityId = activityId ?: obj.idField("id"),
                activityUrl = activityUrl
            )
        }
    }

    private fun parseDuplicateResponse(body: String): ApiResult.Duplicate {
        val obj = parseJsonObject(body)
        val activityObj = obj?.get("activity") as? JsonObject
        return ApiResult.Duplicate(
            activityId = obj?.let { extractActivityId(it, activityObj) },
            activityUrl = obj?.let { extractActivityUrl(it, activityObj) }
        )
    }

    private fun isQueued(
        statusCode: Int,
        status: String?,
        activityId: String?,
        queueId: String?
    ): Boolean = status in PROCESSING_STATUSES ||
        (statusCode == HTTP_ACCEPTED && activityId == null && status !in COMPLETED_STATUSES) ||
        (queueId != null && activityId == null && status !in COMPLETED_STATUSES)

    companion object {
        const val DEFAULT_BASE_URL = "https://runalyze.com"
        const val UPLOADS_PATH = "/api/v1/activities/uploads"
        const val TOKEN_HEADER = "token"
        private const val FILE_FIELD_NAME = "file"
        private const val FIT_CONTENT_TYPE = "application/octet-stream"
        private const val STATUS_DUPLICATE = "duplicate"
        private const val HTTP_OK_START = 200
        private const val HTTP_OK_END = 299
        private const val HTTP_ACCEPTED = 202
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_CONFLICT = 409
        private const val HTTP_UNPROCESSABLE_ENTITY = 422
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private val PROCESSING_STATUSES =
            setOf("queued", "pending", "processing", "in_progress", "accepted")
        private val COMPLETED_STATUSES =
            setOf("success", "completed", "finished", "done", "imported", "ok")
        private val ERROR_STATUSES = setOf("failed", "error", "rejected")
    }
}

private fun extractActivityId(obj: JsonObject, activityObj: JsonObject?): String? =
    obj.idField("activity_id")
        ?: obj.idField("activityId")
        ?: activityObj?.idField("id")

private fun extractActivityUrl(obj: JsonObject, activityObj: JsonObject?): String? {
    val explicit = obj.webUrlField("activity_url")
        ?: obj.webUrlField("activityUrl")
        ?: obj.webUrlField("web_url")
        ?: obj.webUrlField("webUrl")
        ?: obj.webUrlField("link")
        ?: activityObj?.webUrlField("url")
        ?: activityObj?.webUrlField("link")
    if (explicit != null) return explicit
    return obj.webUrlField("url")?.takeUnless { it.contains("/api/") }
}

private fun extractUploadId(obj: JsonObject, queueId: String?): String? = obj.idField("upload_id")
    ?: obj.idField("uploadId")
    ?: queueId
    ?: obj.idField("id")

private fun extractApiMessage(body: String, token: String): String? =
    parseJsonObject(body)?.let { obj ->
        val raw = obj.strField("error")?.takeIf(String::isNotBlank)
            ?: obj.strField("message")?.takeIf(String::isNotBlank)
            ?: obj.strField("detail")?.takeIf(String::isNotBlank)
        raw?.let { redact(it, token) }
    }

private fun isDuplicateText(text: String?): Boolean =
    text?.contains("duplicate", ignoreCase = true) == true

private fun redact(message: String, token: String): String =
    if (token.isNotBlank()) message.replace(token, "[redacted]") else message

private fun parseJsonObject(body: String): JsonObject? = try {
    Json.parseToJsonElement(body).jsonObject
} catch (@Suppress("SwallowedException") e: SerializationException) {
    null
} catch (@Suppress("SwallowedException") e: IllegalArgumentException) {
    null
}

private fun JsonObject.strField(key: String): String? {
    val element = this[key]
    return if (element is JsonPrimitive && element !is JsonNull) element.contentOrNull else null
}

private fun JsonObject.idField(key: String): String? =
    strField(key)?.trim()?.takeIf(String::isNotEmpty)

private fun JsonObject.webUrlField(key: String): String? {
    val candidate = strField(key)?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return candidate.takeIf {
        it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
    }
}
