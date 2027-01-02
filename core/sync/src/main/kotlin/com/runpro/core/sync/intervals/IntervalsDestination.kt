package com.runpro.core.sync.intervals

import com.runpro.core.sync.export.DeferralKind
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.HttpResponse
import com.runpro.core.sync.export.HttpTransport
import com.runpro.core.sync.export.HttpUrlConnectionTransport
import com.runpro.core.sync.export.LedgerExportDestination
import com.runpro.core.sync.export.MultipartFilePart
import com.runpro.core.sync.export.UploadEntry
import java.io.IOException
import java.nio.file.Path
import java.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Synchronous FIT API: 201 creates an activity, 200 resolves a content-hash duplicate. */
class IntervalsDestination(
    runsDir: Path,
    stateDir: Path,
    private val transport: HttpTransport = HttpUrlConnectionTransport()
) : LedgerExportDestination("intervals-icu", runsDir, stateDir) {
    private val credentials = IntervalsCredentialsStore(stateDir)
    override fun isConfigured(): Boolean = credentials.read() != null

    override suspend fun send(
        fileName: String,
        bytes: ByteArray,
        previous: UploadEntry?
    ): ExportResult {
        val account = credentials.read()
            ?: return ExportResult.Deferred("Configure Intervals.icu", DeferralKind.NOT_CONFIGURED)
        return try {
            val response = transport.postMultipart(
                url = "https://intervals.icu/api/v1/athlete/${account.athleteId}/activities",
                headers = mapOf(
                    "Authorization" to "Basic " + Base64.getEncoder().encodeToString(
                        "API_KEY:${account.apiKey}".toByteArray(Charsets.UTF_8)
                    )
                ),
                fields = emptyMap(),
                filePart = MultipartFilePart("file", fileName, "application/vnd.ant.fit", bytes)
            )
            outcome(response)
        } catch (@Suppress("SwallowedException") error: IOException) {
            // Transport exception messages and remote bodies can contain credentials. Never persist them.
            ExportResult.Failed("Intervals.icu network request failed")
        }
    }

    private fun outcome(response: HttpResponse): ExportResult = when (response.statusCode) {
        HTTP_CREATED, HTTP_OK -> activityId(response.body)?.let { activity ->
            ExportResult.Complete(
                activity,
                "https://intervals.icu/activities/$activity",
                alreadyUploaded = response.statusCode == HTTP_OK
            )
        } ?: ExportResult.Failed("Invalid Intervals.icu upload response")

        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> ExportResult.Deferred(
            "Check your Intervals.icu athlete ID and API key",
            DeferralKind.AUTH_REQUIRED
        )

        HTTP_RATE_LIMITED -> ExportResult.Deferred(
            "Intervals.icu rate limit reached. Retry later",
            DeferralKind.RATE_LIMITED
        )

        else -> ExportResult.Failed("Intervals.icu upload failed (HTTP ${response.statusCode})")
    }

    @Suppress("SwallowedException")
    private fun activityId(body: String): String? = try {
        val activities = Json.parseToJsonElement(body) as? JsonArray
        val activity = activities?.singleOrNull() as? JsonObject
        (activity?.get("id") as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }
    } catch (error: SerializationException) {
        null
    } catch (error: IllegalArgumentException) {
        null
    }

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_CREATED = 201
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_RATE_LIMITED = 429
    }
}
