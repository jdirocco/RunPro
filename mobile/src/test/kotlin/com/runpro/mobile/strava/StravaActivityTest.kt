package com.runpro.mobile.strava

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.garmin.fit.BufferEncoder
import com.garmin.fit.DateTime
import com.garmin.fit.File as FitFile
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.SessionMesg
import com.garmin.fit.Sport
import com.garmin.fit.WorkoutMesg
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Pace
import com.runpro.core.sync.FitRunSummary
import com.runpro.core.sync.strava.MultipartFilePart
import com.runpro.core.sync.strava.StravaApiClient
import com.runpro.core.sync.strava.StravaConfig
import com.runpro.core.sync.strava.StravaHttpResponse
import com.runpro.core.sync.strava.StravaHttpTransport
import com.runpro.core.sync.strava.StravaStores
import com.runpro.core.sync.strava.StravaTokens
import com.runpro.core.sync.strava.StravaUploader
import com.runpro.mobile.BuildConfig
import com.runpro.mobile.FitReceiverService
import com.runpro.mobile.MainActivity
import com.runpro.mobile.R
import com.runpro.mobile.export.PhoneHistoryWorker
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StravaActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val originalHistory = PhoneHistoryWorker.dispatcher
    private val originalFactory = StravaUploadRunner.uploaderFactory
    private val originalDispatcher = StravaUploadRunner.dispatcher
    private val context: Context = RuntimeEnvironment.getApplication()
    private val transport = FakeTransport()
    private val configured = StravaConfig(clientId = "205420", clientSecret = "test-secret")

    @Before
    fun setUp() {
        PhoneHistoryWorker.dispatcher = Dispatchers.Unconfined
        StravaUploadRunner.dispatcher = Dispatchers.Unconfined
        StravaUploadRunner.stateDir(context).deleteRecursively()
        FitReceiverService.runs(context).deleteRecursively()
    }

    @After
    fun tearDown() {
        StravaUploadRunner.uploaderFactory = originalFactory
        PhoneHistoryWorker.dispatcher = originalHistory
        StravaUploadRunner.dispatcher = originalDispatcher
    }

    @Test
    fun `manifest requests internet and routes launcher and OAuth callback to MainActivity`() {
        val pm = context.packageManager
        val requested = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions?.toSet().orEmpty()
        assertTrue(android.Manifest.permission.INTERNET in requested)

        val launcher = pm.getLaunchIntentForPackage(context.packageName)
        assertEquals(MainActivity::class.java.name, launcher?.component?.className)

        val callback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("runpro://${BuildConfig.STRAVA_CALLBACK_HOST}/oauth/callback?state=s&code=c")
        ).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
        val resolved = requireNotNull(pm.resolveActivity(callback, 0))
        assertEquals(MainActivity::class.java.name, resolved.activityInfo.name)
    }

    @Test
    fun `a build without Strava credentials shows how to configure it and disables actions`() {
        useConfig(StravaConfig(clientId = "", clientSecret = ""))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()

        openServices()
        assertStravaStatus(activity.getString(R.string.strava_status_not_configured))
        compose.onNodeWithTag("strava_connect").assertIsNotEnabled()
        compose.onNodeWithTag("strava_upload_pending").assertIsNotEnabled()
        compose.onNodeWithTag("strava_auto_upload").assertIsNotEnabled()
        controller.destroy()
    }

    @Test
    fun `connect opens Strava authorization and the callback stores the tokens`() {
        useConfig(configured)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()

        openServices()
        tap("strava_connect")
        val opened = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, opened.action)
        val authorize = opened.data.toString()
        assertTrue(authorize.startsWith("https://www.strava.com/oauth/mobile/authorize?"))
        val state = Uri.parse(authorize).getQueryParameter("state")

        controller.newIntent(
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse(
                    "runpro://localhost/oauth/callback?state=$state&code=c1&scope=read,activity:write"
                )
            )
        )

        assertEquals(1, transport.tokenCalls)
        assertStravaStatus(activity.getString(R.string.strava_status_connected_as, "Test Runner"))
        compose.onNodeWithTag("strava_upload_pending").assertIsEnabled()
        assertTrue(File(StravaUploadRunner.stateDir(context), "tokens.json").isFile)
        controller.destroy()
    }

    @Test
    fun `cold OAuth callback exchanges once across recreation`() {
        useConfig(configured)
        val url = requireNotNull(StravaUploadRunner.uploader(context).account.beginOAuth())
        val state = Uri.parse(url).getQueryParameter("state")
        val callback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                "runpro://${BuildConfig.STRAVA_CALLBACK_HOST}/oauth/callback" +
                    "?state=$state&code=c1&scope=read,activity:write"
            )
        )
        val controller = Robolectric.buildActivity(MainActivity::class.java, callback).setup()
        compose.waitForIdle()
        assertEquals(1, transport.tokenCalls)
        controller.recreate()
        compose.waitForIdle()
        assertEquals(1, transport.tokenCalls)
        openServices()
        compose.onNodeWithTag("strava_upload_pending").assertIsEnabled()
        controller.destroy()
    }

    @Test
    fun `upload pending posts the run, shows its Strava link and auto upload is opt-in`() {
        useConfig(configured)
        saveTokens()
        val runs = FitReceiverService.runs(context).apply { mkdirs() }
        val runFile = File(runs, "run-1.fit").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(Instant.parse("2026-12-02T08:12:00Z").toEpochMilli())
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()

        openServices()
        compose.onNodeWithTag("strava_auto_upload").assertIsOff()
        tap("strava_auto_upload")
        compose.onNodeWithTag("strava_auto_upload").assertIsOn()
        assertTrue(StravaUploadRunner.uploader(context).account.preferences().autoUpload)

        tap("strava_upload_pending")
        assertEquals(listOf("run-1.fit"), transport.uploadedFiles)
        assertEquals("run", transport.lastFields["activity_type"])
        assertEquals("fit", transport.lastFields["data_type"])

        assertCard(
            "run-1.fit",
            formatRunDate(runFile.lastModified()),
            activity.getString(R.string.runs_no_totals),
            activity.getString(R.string.strava_run_uploaded)
        )
        inList("card_strava_run-1.fit").performClick()
        val opened = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals("https://www.strava.com/activities/4321", opened.data.toString())
        assertTrue(File(runs, "run-1.fit").readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        controller.destroy()
    }

    @Test
    fun `one run uploads from its card, retries after a failure and leaves the others alone`() {
        useConfig(configured)
        saveTokens()
        val runs = FitReceiverService.runs(context).apply { mkdirs() }
        listOf("run-1.fit", "run-2.fit").forEach { File(runs, it).writeBytes(byteArrayOf(1, 2, 3)) }
        transport.uploadBody =
            """{"id":98,"status":"Error","error":"Try again","activity_id":null}"""
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()

        inList("card_strava_run-1.fit")
            .assertTextEquals(activity.getString(R.string.runs_strava_upload))
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("runs_message")
            .assertTextEquals(activity.getString(R.string.strava_run_failed, "Try again"))
        assertCard("run-1.fit", activity.getString(R.string.runs_strava_failed))

        transport.uploadBody = FakeTransport.READY
        inList("run_card_run-1.fit").performClick()
        compose.onNodeWithTag("detail_strava_run-1.fit")
            .assertTextEquals(activity.getString(R.string.runs_strava_retry))
        tap("detail_strava_run-1.fit")
        compose.onNodeWithTag("run_action_status")
            .assertTextEquals(activity.getString(R.string.runs_strava_upload_done))
        assertEquals(listOf("run-1.fit", "run-1.fit"), transport.uploadedFiles)

        compose.onNodeWithTag("detail_strava_run-1.fit")
            .assertTextEquals(activity.getString(R.string.strava_open_activity))
        tap("detail_strava_run-1.fit")
        val opened = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals("https://www.strava.com/activities/4321", opened.data.toString())
        assertCard("run-2.fit", activity.getString(R.string.strava_run_pending))
        assertTrue(File(runs, "run-1.fit").readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        controller.destroy()
    }

    @Test
    fun `without a Strava connection cards offer no upload and the detail says why`() {
        useConfig(configured)
        val runs = FitReceiverService.runs(context).apply { mkdirs() }
        File(runs, "run-1.fit").writeBytes(byteArrayOf(1, 2, 3))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        compose.onNodeWithTag("card_strava_run-1.fit").assertDoesNotExist()
        inList("run_card_run-1.fit").performClick()
        compose.onNodeWithTag("detail_strava_run-1.fit").assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.strava_result_not_connected))
            .assertExists()
        assertEquals(emptyList<String>(), transport.uploadedFiles)
        controller.destroy()
    }

    @Test
    @Config(qualifiers = "w411dp-h1200dp")
    fun `runs list sorts newest-first and renders date, workout, metrics and debug filename`() {
        useConfig(configured)
        val runs = FitReceiverService.runs(context).apply { mkdirs() }
        val oldestStart = Instant.parse("2026-11-30T07:00:00Z").toEpochMilli()
        val newestStart = Instant.parse("2026-12-02T08:12:00Z").toEpochMilli()

        val olderFit = writeFit(
            runs,
            "d1111111-1111-4111-8111-111111111111.fit",
            activityFit(startMillis = oldestStart, distanceMeters = 5_000f, timerSeconds = 1_500f),
            mtime = Instant.parse("2026-12-05T12:00:00Z").toEpochMilli()
        )
        val newestFit = writeFit(
            runs,
            "8fb04339-1a32-41e1-9051-419b3d401f93.fit",
            activityFit(
                startMillis = newestStart,
                workoutName = "Threshold 6x3m",
                distanceMeters = 15_020f,
                timerSeconds = 4_472f,
                avgHr = 152
            ),
            mtime = Instant.parse("2026-11-01T12:00:00Z").toEpochMilli()
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()
        val pending = activity.getString(R.string.strava_run_pending)
        assertCard(
            newestFit.name,
            formatRunDate(newestStart),
            "Threshold 6x3m",
            "15,02 km",
            "1:14:32",
            "4:58 /km",
            "152 bpm",
            pending
        )
        assertCard(
            olderFit.name,
            formatRunDate(oldestStart),
            "5,00 km",
            "25:00",
            "5:00 /km",
            pending
        )
        fun top(name: String) =
            compose.onNodeWithTag("run_card_$name").fetchSemanticsNode().positionInRoot.y
        assertTrue(top(newestFit.name) < top(olderFit.name))
        inList("run_card_${newestFit.name}").performClick()
        compose.onNodeWithText("15,02 km · 1:14:32 · 4:58 /km · 152 bpm").assertExists()
        compose.onNodeWithText(newestFit.name).assertExists()
        controller.destroy()
    }

    @Test
    fun `missing session timestamp falls back to file timestamp instead of bare filename`() {
        useConfig(configured)
        val runs = FitReceiverService.runs(context).apply { mkdirs() }
        val mtime = Instant.parse("2026-12-01T09:30:00Z").toEpochMilli()
        val missingTimestampFit = writeFit(
            runs,
            "a0000000-0000-4000-8000-000000000000.fit",
            activityFit(
                startMillis = null,
                timeCreatedMillis = null,
                distanceMeters = 850f,
                timerSeconds = 255f,
                avgHr = 140
            ),
            mtime = mtime
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()
        assertCard(
            missingTimestampFit.name,
            formatRunDate(missingTimestampFit.lastModified()),
            "850 m",
            "4:15",
            "5:00 /km",
            "140 bpm",
            activity.getString(R.string.strava_run_pending)
        )
        controller.destroy()
    }

    private fun writeFit(dir: File, name: String, bytes: ByteArray, mtime: Long): File =
        File(dir, name).apply {
            writeBytes(bytes)
            setLastModified(mtime)
        }

    private fun openServices() {
        compose.onNodeWithTag("runs_services").performClick()
    }

    private fun assertStravaStatus(text: String) {
        compose.onNodeWithTag("strava_status").assertTextEquals(text)
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun inList(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("runs_list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private fun assertCard(name: String, vararg texts: String) {
        val card = inList("run_card_$name")
        texts.forEach { card.assertTextContains(it) }
    }

    private fun saveTokens() {
        StravaStores.fileBacked(StravaUploadRunner.stateDir(context).toPath()).tokens.save(
            StravaTokens("access", "refresh", expiresAtEpochSeconds = Long.MAX_VALUE / 2)
        )
    }

    @Test
    fun `Italian locale formatting renders date, time and numbers as expected`() {
        val saturdayMorning = Instant.parse("2026-12-05T06:42:00Z").toEpochMilli()
        assertEquals(
            "sab 5 dic 2026, 07:42",
            formatRunDate(saturdayMorning, ZoneId.of("Europe/Rome"), Locale.ITALY)
        )
        val sundayMorning = Instant.parse("2026-12-06T06:42:00Z").toEpochMilli()
        assertEquals(
            "dom 6 dic 2026, 07:42",
            formatRunDate(sundayMorning, ZoneId.of("Europe/Rome"), Locale.ITALY)
        )
        assertEquals(
            "15,02 km · 1:14:32 · 4:58 /km · 152 bpm",
            formatRunMetrics(
                FitRunSummary(
                    distance = Distance(15_020.0),
                    duration = 4_472.seconds,
                    averagePace = Pace(297.7),
                    averageHeartRate = HeartRate(152)
                ),
                Locale.ITALY
            )
        )
        assertEquals(
            "30:00 · 145 bpm",
            formatRunMetrics(
                FitRunSummary(
                    duration = 30.minutes,
                    averageHeartRate = HeartRate(145)
                ),
                Locale.ITALY
            )
        )
        assertNull(formatRunMetrics(FitRunSummary(), Locale.ITALY))
    }

    private fun activityFit(
        startMillis: Long?,
        timeCreatedMillis: Long? = startMillis?.plus(1_800_000L),
        workoutName: String? = null,
        distanceMeters: Float? = null,
        timerSeconds: Float? = null,
        avgHr: Short? = null
    ): ByteArray {
        val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0)
        encoder.write(
            FileIdMesg().apply {
                setType(FitFile.ACTIVITY)
                timeCreatedMillis?.let { setTimeCreated(DateTime(Date(it))) }
            }
        )
        if (workoutName != null) {
            encoder.write(
                WorkoutMesg().apply {
                    setWktName(workoutName)
                    setSport(Sport.RUNNING)
                }
            )
        }
        encoder.write(
            SessionMesg().apply {
                setSport(Sport.RUNNING)
                startMillis?.let { setStartTime(DateTime(Date(it))) }
                if (startMillis != null && timerSeconds != null) {
                    setTimestamp(DateTime(Date(startMillis + (timerSeconds * 1000L).toLong())))
                }
                distanceMeters?.let(::setTotalDistance)
                timerSeconds?.let(::setTotalTimerTime)
                avgHr?.let(::setAvgHeartRate)
            }
        )
        return encoder.close()
    }

    private fun useConfig(config: StravaConfig) {
        StravaUploadRunner.uploaderFactory = { ctx ->
            StravaUploader(
                runsDir = FitReceiverService.runs(ctx).toPath(),
                config = config,
                client = StravaApiClient(config, transport),
                stores = StravaStores.fileBacked(StravaUploadRunner.stateDir(ctx).toPath()),
                pollPolicy = StravaUploader.PollPolicy(initialDelayMillis = 0L, sleepMillis = {})
            )
        }
    }

    private class FakeTransport : StravaHttpTransport {
        var tokenCalls = 0
        val uploadedFiles = mutableListOf<String>()
        var uploadBody = READY
        var lastFields: Map<String, String> = emptyMap()

        override fun postForm(url: String, formFields: Map<String, String>): StravaHttpResponse {
            tokenCalls++
            return StravaHttpResponse(
                200,
                """{"expires_at":4102444800,"refresh_token":"r","access_token":"a",""" +
                    """"athlete":{"id":1,"firstname":"Test","lastname":"Runner"}}"""
            )
        }

        override fun postMultipart(
            url: String,
            headers: Map<String, String>,
            fields: Map<String, String>,
            filePart: MultipartFilePart
        ): StravaHttpResponse {
            uploadedFiles += filePart.fileName
            lastFields = fields
            return StravaHttpResponse(201, uploadBody)
        }

        override fun get(url: String, headers: Map<String, String>): StravaHttpResponse =
            StravaHttpResponse(500, """{"message":"unexpected poll"}""")

        companion object {
            const val READY =
                """{"id":99,"status":"Your activity is ready.","error":null,"activity_id":4321}"""
        }
    }
}
