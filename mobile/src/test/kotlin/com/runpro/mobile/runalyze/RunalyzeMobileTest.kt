package com.runpro.mobile.runalyze

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Looper
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.garmin.fit.BufferEncoder
import com.garmin.fit.DateTime
import com.garmin.fit.File as FitFile
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.SessionMesg
import com.garmin.fit.Sport
import com.runpro.core.sync.export.HttpResponse
import com.runpro.core.sync.export.HttpTransport
import com.runpro.core.sync.export.MultipartFilePart
import com.runpro.core.sync.runalyze.RunalyzeApiClient
import com.runpro.core.sync.runalyze.RunalyzeCredentials
import com.runpro.core.sync.runalyze.RunalyzeExportDestination
import com.runpro.core.sync.strava.StravaApiClient
import com.runpro.core.sync.strava.StravaConfig
import com.runpro.core.sync.strava.StravaStores
import com.runpro.core.sync.strava.StravaUploader
import com.runpro.mobile.FitReceiverService
import com.runpro.mobile.MainActivity
import com.runpro.mobile.R
import com.runpro.mobile.export.ExportRegistry
import com.runpro.mobile.export.PhoneHistoryWorker
import com.runpro.mobile.healthconnect.HealthConnectExportRunner
import com.runpro.mobile.runs.HealthConnectScreen
import com.runpro.mobile.strava.StravaUploadRunner
import java.io.File
import java.util.Collections
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RunalyzeMobileTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val originalHistory = PhoneHistoryWorker.dispatcher
    private val originalStravaDispatcher = StravaUploadRunner.dispatcher
    private val originalStravaFactory = StravaUploadRunner.uploaderFactory
    private val originalHealthDispatcher = HealthConnectExportRunner.dispatcher
    private val originalHealthPort = HealthConnectScreen.createPort
    private val originalHealthPermissions = HealthConnectScreen.readPermissions
    private val originalRunalyzeDispatcher = RunalyzeExportRunner.dispatcher
    private val originalRunalyzeFactory = RunalyzeExportRunner.destinationFactory
    private val transport = FakeRunalyzeTransport()

    @Before
    fun setUp() {
        PhoneHistoryWorker.dispatcher = Dispatchers.Unconfined
        StravaUploadRunner.dispatcher = Dispatchers.Unconfined
        HealthConnectExportRunner.dispatcher = Dispatchers.Unconfined
        RunalyzeExportRunner.dispatcher = Dispatchers.Unconfined
        context.getSharedPreferences(MainActivity::class.java.name, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(MainActivity.TUTORIAL_COMPLETED, true)
            .commit()
        StravaUploadRunner.stateDir(context).deleteRecursively()
        HealthConnectExportRunner.stateDir(context).deleteRecursively()
        RunalyzeExportRunner.stateDir(context).deleteRecursively()
        FitReceiverService.runs(context).deleteRecursively()
        FitReceiverService.runs(context).mkdirs()
        StravaUploadRunner.uploaderFactory = { ctx ->
            val config = StravaConfig("", "")
            StravaUploader(
                FitReceiverService.runs(ctx).toPath(),
                config,
                StravaApiClient(config),
                StravaStores.fileBacked(StravaUploadRunner.stateDir(ctx).toPath())
            )
        }
        RunalyzeExportRunner.destinationFactory = { ctx ->
            RunalyzeExportDestination(
                runsDir = FitReceiverService.runs(ctx).toPath(),
                stateDir = RunalyzeExportRunner.stateDir(ctx).toPath(),
                client = RunalyzeApiClient(transport = transport)
            )
        }
        writeFit("old.fit", 1_800_000_000_000)
        writeFit("new.fit", 1_800_100_000_000)
    }

    @After
    fun tearDown() {
        PhoneHistoryWorker.dispatcher = originalHistory
        StravaUploadRunner.dispatcher = originalStravaDispatcher
        StravaUploadRunner.uploaderFactory = originalStravaFactory
        HealthConnectExportRunner.dispatcher = originalHealthDispatcher
        HealthConnectScreen.createPort = originalHealthPort
        HealthConnectScreen.readPermissions = originalHealthPermissions
        RunalyzeExportRunner.dispatcher = originalRunalyzeDispatcher
        RunalyzeExportRunner.destinationFactory = originalRunalyzeFactory
    }

    @Test
    fun `manifest disables Android backup so private Runalyze token is excluded`() {
        val flags = context.applicationInfo.flags
        assertEquals(0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test
    @Config(qualifiers = "w411dp-h1200dp")
    fun `configure token enables controls and disconnect clears stored token`() {
        val controller = launch()
        val activity = controller.get()

        // Disconnected: no card upload button, disabled detail button.
        compose.onNodeWithTag("card_runalyze_new.fit").assertDoesNotExist()
        inList("run_card_new.fit").performClick()
        compose.onNodeWithTag("detail_runalyze_new.fit").assertIsNotEnabled()
        compose.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()

        // Configure Personal API token in Services & Sync.
        compose.onNodeWithTag("runs_services").performClick()
        compose.onNodeWithTag("runalyze_auto_upload").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("runalyze_upload_pending").performScrollTo().assertIsNotEnabled()
        tapInSheet("runalyze_configure")
        compose.onNodeWithTag("runalyze_config_form").performScrollTo().assertExists()
        compose.onNodeWithTag("runalyze_token_save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("runalyze_token_input")
            .performScrollTo()
            .performTextInput("personal-api-token")
        tapInSheet("runalyze_token_save")

        assertEquals(
            "personal-api-token",
            RunalyzeExportRunner.tokenStore(context).read()?.token
        )
        compose.onNodeWithTag(
            "runalyze_auto_upload"
        ).performScrollTo().assertIsEnabled().assertIsOff()
        compose.onNodeWithTag("runalyze_upload_pending").performScrollTo().assertIsEnabled()

        // Disconnect clears stored token and disables controls again.
        tapInSheet("runalyze_configure")
        tapInSheet("runalyze_disconnect")
        assertNull(RunalyzeExportRunner.tokenStore(context).read())
        compose.onNodeWithTag("runalyze_upload_pending").performScrollTo().assertIsNotEnabled()
        controller.destroy()
    }

    @Test
    @Config(qualifiers = "w411dp-h1200dp")
    fun `single run retry, link, batch upload, and opt-in auto-upload preserve FIT`() {
        RunalyzeExportRunner.tokenStore(context).save(RunalyzeCredentials("personal-api-token"))
        val originalBytes = runFile("new.fit").readBytes()
        val controller = launch()
        val activity = controller.get()

        // Single-run failure, then retry with link, then open link from detail and card.
        transport.nextResponse = HttpResponse(500, """{"message":"Server busy"}""")
        inList("card_runalyze_new.fit").assertIsEnabled().performClick()
        compose.waitForIdle()
        inList("run_card_new.fit").assertTextContains(
            activity.getString(R.string.export_failed, "Runalyze")
        )

        transport.nextResponse = HttpResponse(
            201,
            """{"activity_id":42,"activity_url":"https://runalyze.com/shared/run42"}"""
        )
        inList("run_card_new.fit").performClick()
        tapInSheet("detail_runalyze_new.fit")
        tapInSheet("detail_runalyze_new.fit")
        assertEquals(
            "https://runalyze.com/shared/run42",
            shadowOf(activity).nextStartedActivity.data.toString()
        )
        compose.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()

        inList("card_runalyze_new.fit").performClick()
        compose.waitForIdle()
        assertEquals(
            "https://runalyze.com/shared/run42",
            shadowOf(activity).nextStartedActivity.data.toString()
        )

        // Batch upload pending uploads old.fit without a link; enable opt-in auto-upload.
        transport.nextResponse = HttpResponse(201, """{"activity_id":43}""")
        compose.onNodeWithTag("runs_services").performClick()
        tapInSheet("runalyze_upload_pending")
        assertEquals(listOf("new.fit", "new.fit", "old.fit"), transport.uploadedFiles)
        assertEquals("personal-api-token", transport.lastTokenHeader)

        compose.onNodeWithTag("runalyze_auto_upload")
            .performScrollTo()
            .assertIsOff()
            .performClick()
            .assertIsOn()
        writeFit("auto.fit", 1_800_200_000_000)
        runBlocking {
            withTimeout(5_000) {
                ExportRegistry.scheduleAutoUpload(context, runFile("auto.fit").toPath()).joinAll()
            }
        }
        assertTrue("auto.fit" in transport.uploadedFiles)
        assertArrayEquals(originalBytes, runFile("new.fit").readBytes())
        controller.destroy()
    }

    @Test
    fun `Runalyze uploads execute off the Android main thread`() {
        RunalyzeExportRunner.dispatcher = originalRunalyzeDispatcher
        RunalyzeExportRunner.tokenStore(context).save(RunalyzeCredentials("worker-token"))
        val onBackground = AtomicBoolean(false)
        val done = CountDownLatch(1)
        transport.onUpload = {
            onBackground.set(!Looper.getMainLooper().isCurrentThread)
            done.countDown()
        }
        val controller = launch()
        try {
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("card_runalyze_new.fit")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            inList("card_runalyze_new.fit").assertIsEnabled().performClick()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertTrue(onBackground.get())
        } finally {
            controller.destroy()
        }
    }

    private fun launch(): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java).setup().also { compose.waitForIdle() }

    private fun runFile(name: String): File = File(FitReceiverService.runs(context), name)

    private fun inList(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("runs_list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private fun tapInSheet(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun writeFit(name: String, start: Long) {
        val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0)
        encoder.write(
            FileIdMesg().apply {
                setType(FitFile.ACTIVITY)
                setTimeCreated(DateTime(Date(start)))
            }
        )
        encoder.write(
            SessionMesg().apply {
                setSport(Sport.RUNNING)
                setStartTime(DateTime(Date(start)))
                setTimestamp(DateTime(Date(start + 600_000)))
                setTotalTimerTime(600f)
                setTotalElapsedTime(600f)
                setTotalDistance(2000f)
            }
        )
        File(FitReceiverService.runs(context), name).writeBytes(encoder.close())
    }

    private class FakeRunalyzeTransport : HttpTransport {
        val uploadedFiles: MutableList<String> = Collections.synchronizedList(mutableListOf())
        var lastTokenHeader: String? = null
        var nextResponse: HttpResponse = HttpResponse(201, """{"activity_id":1}""")
        var onUpload: () -> Unit = {}

        override fun postForm(url: String, formFields: Map<String, String>): HttpResponse =
            error("Unexpected postForm")

        override fun postMultipart(
            url: String,
            headers: Map<String, String>,
            fields: Map<String, String>,
            filePart: MultipartFilePart
        ): HttpResponse {
            lastTokenHeader = headers["token"]
            uploadedFiles += filePart.fileName
            onUpload()
            return nextResponse
        }

        override fun get(url: String, headers: Map<String, String>): HttpResponse = nextResponse
    }
}
