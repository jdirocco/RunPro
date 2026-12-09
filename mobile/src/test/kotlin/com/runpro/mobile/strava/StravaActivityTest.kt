package com.runpro.mobile.strava

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.children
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
import org.junit.Assert.assertFalse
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

    private val originalFactory = StravaUploadRunner.uploaderFactory
    private val originalDispatcher = StravaUploadRunner.dispatcher
    private val context: Context = RuntimeEnvironment.getApplication()
    private val transport = FakeTransport()
    private val configured = StravaConfig(clientId = "205420", clientSecret = "test-secret")

    @Before
    fun setUp() {
        StravaUploadRunner.dispatcher = Dispatchers.Unconfined
        StravaUploadRunner.stateDir(context).deleteRecursively()
        FitReceiverService.runs(context).deleteRecursively()
    }

    @After
    fun tearDown() {
        StravaUploadRunner.uploaderFactory = originalFactory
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

        assertEquals(
            activity.getString(R.string.strava_status_not_configured),
            activity.findViewById<TextView>(R.id.strava_status).text.toString()
        )
        assertFalse(activity.findViewById<Button>(R.id.strava_connect_button).isEnabled)
        assertFalse(activity.findViewById<Button>(R.id.strava_upload_button).isEnabled)
        assertFalse(activity.findViewById<Switch>(R.id.strava_auto_upload_switch).isEnabled)
        controller.destroy()
    }

    @Test
    fun `connect opens Strava authorization and the callback stores the tokens`() {
        useConfig(configured)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()

        activity.findViewById<Button>(R.id.strava_connect_button).performClick()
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
        assertEquals(
            activity.getString(R.string.strava_status_connected_as, "Test Runner"),
            activity.findViewById<TextView>(R.id.strava_status).text.toString()
        )
        assertTrue(activity.findViewById<Button>(R.id.strava_upload_button).isEnabled)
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
        assertTrue(controller.get().findViewById<Button>(R.id.strava_upload_button).isEnabled)
        controller.destroy()
    }

    @Test
    fun `upload pending posts the run, shows its Strava link and auto upload is opt-in`() {
        useConfig(configured)
        StravaStores.fileBacked(StravaUploadRunner.stateDir(context).toPath()).tokens.save(
            StravaTokens("access", "refresh", expiresAtEpochSeconds = Long.MAX_VALUE / 2)
        )
        val runs = FitReceiverService.runs(context).apply { mkdirs() }
        val runFile = File(runs, "run-1.fit").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(Instant.parse("2026-12-02T08:12:00Z").toEpochMilli())
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()

        val auto = activity.findViewById<Switch>(R.id.strava_auto_upload_switch)
        assertFalse(auto.isChecked)
        auto.performClick()
        assertTrue(StravaUploadRunner.uploader(context).account.preferences().autoUpload)

        activity.findViewById<Button>(R.id.strava_upload_button).performClick()
        assertEquals(1, transport.uploadCalls)
        assertEquals("run", transport.lastFields["activity_type"])
        assertEquals("fit", transport.lastFields["data_type"])

        val rows = activity.findViewById<LinearLayout>(R.id.strava_runs).children.toList()
        assertEquals(1, rows.size)
        val row = rows.single()
        assertEquals(
            formatRunDate(runFile.lastModified()),
            row.findViewById<TextView>(R.id.run_title).text.toString()
        )
        assertEquals(
            activity.getString(R.string.strava_run_uploaded),
            row.findViewById<TextView>(R.id.run_status).text.toString()
        )
        assertEquals(
            "run-1.fit",
            row.findViewById<TextView>(R.id.run_file_name).text.toString()
        )
        val openButton = row.findViewById<Button>(R.id.run_open_strava_button)
        assertEquals(View.VISIBLE, openButton.visibility)
        openButton.performClick()
        val opened = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals("https://www.strava.com/activities/4321", opened.data.toString())
        assertTrue(File(runs, "run-1.fit").readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        controller.destroy()
    }

    @Test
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
        val rows = activity.findViewById<LinearLayout>(R.id.strava_runs).children.toList()
        assertEquals(2, rows.size)
        val pending = activity.getString(R.string.strava_run_pending)

        assertRunRow(
            rows[0],
            formatRunDate(newestStart),
            "Threshold 6x3m",
            "15,02 km · 1:14:32 · 4:58 /km · 152 bpm",
            pending,
            newestFit.name
        )
        assertRunRow(
            rows[1],
            formatRunDate(oldestStart),
            null,
            "5,00 km · 25:00 · 5:00 /km",
            pending,
            olderFit.name
        )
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
        val rows = activity.findViewById<LinearLayout>(R.id.strava_runs).children.toList()
        assertEquals(1, rows.size)
        assertRunRow(
            rows.single(),
            formatRunDate(missingTimestampFit.lastModified()),
            null,
            "850 m · 4:15 · 5:00 /km · 140 bpm",
            activity.getString(R.string.strava_run_pending),
            missingTimestampFit.name
        )
        controller.destroy()
    }

    private fun writeFit(dir: File, name: String, bytes: ByteArray, mtime: Long): File =
        File(dir, name).apply {
            writeBytes(bytes)
            setLastModified(mtime)
        }

    private fun assertRunRow(
        row: View,
        expectedTitle: String,
        expectedWorkout: String?,
        expectedMetrics: String?,
        expectedStatus: String,
        expectedFileName: String
    ) {
        assertEquals(expectedTitle, row.findViewById<TextView>(R.id.run_title).text.toString())
        val workoutView = row.findViewById<TextView>(R.id.run_workout_name)
        if (expectedWorkout == null) {
            assertEquals(View.GONE, workoutView.visibility)
        } else {
            assertEquals(View.VISIBLE, workoutView.visibility)
            assertEquals(expectedWorkout, workoutView.text.toString())
        }
        val metricsView = row.findViewById<TextView>(R.id.run_metrics)
        if (expectedMetrics == null) {
            assertEquals(View.GONE, metricsView.visibility)
        } else {
            assertEquals(View.VISIBLE, metricsView.visibility)
            assertEquals(expectedMetrics, metricsView.text.toString())
        }
        assertEquals(expectedStatus, row.findViewById<TextView>(R.id.run_status).text.toString())
        assertEquals(
            expectedFileName,
            row.findViewById<TextView>(R.id.run_file_name).text.toString()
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
        var uploadCalls = 0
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
            uploadCalls++
            lastFields = fields
            return StravaHttpResponse(
                201,
                """{"id":99,"status":"Your activity is ready.","error":null,"activity_id":4321}"""
            )
        }

        override fun get(url: String, headers: Map<String, String>): StravaHttpResponse =
            StravaHttpResponse(500, """{"message":"unexpected poll"}""")
    }
}
