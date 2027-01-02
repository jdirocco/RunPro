package com.runpro.mobile.runs

import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.os.Looper
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import com.garmin.fit.BufferEncoder
import com.garmin.fit.DateTime
import com.garmin.fit.File as FitFile
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.LapMesg
import com.garmin.fit.SessionMesg
import com.garmin.fit.Sport
import com.garmin.fit.WorkoutMesg
import com.runpro.core.journal.ImuStream
import com.runpro.core.model.ImuBatch
import com.runpro.core.model.ImuReading
import com.runpro.core.model.ImuSensor
import com.runpro.core.model.RunId
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import com.runpro.core.sync.PhoneLink
import com.runpro.core.sync.RawDataServer
import com.runpro.core.sync.SyncChannel
import com.runpro.core.sync.WatchUpdateRequiredException
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.HttpResponse
import com.runpro.core.sync.export.HttpTransport
import com.runpro.core.sync.export.LedgerExportDestination
import com.runpro.core.sync.export.MultipartFilePart
import com.runpro.core.sync.export.UploadEntry
import com.runpro.core.sync.healthconnect.HealthConnectPort
import com.runpro.core.sync.healthconnect.HealthConnectRun
import com.runpro.core.sync.intervals.IntervalsCredentials
import com.runpro.core.sync.intervals.IntervalsCredentialsStore
import com.runpro.core.sync.intervals.IntervalsDestination
import com.runpro.core.sync.strava.StravaApiClient
import com.runpro.core.sync.strava.StravaConfig
import com.runpro.core.sync.strava.StravaStores
import com.runpro.core.sync.strava.StravaUploader
import com.runpro.mobile.FitReceiverService
import com.runpro.mobile.MainActivity
import com.runpro.mobile.R
import com.runpro.mobile.export.ExportRegistration
import com.runpro.mobile.export.ExportRegistry
import com.runpro.mobile.export.PhoneHistoryWorker
import com.runpro.mobile.healthconnect.HealthConnectExportRunner
import com.runpro.mobile.healthconnect.HealthConnectPermissions
import com.runpro.mobile.intervals.IntervalsExport
import com.runpro.mobile.intervals.IntervalsSettingsActivity
import com.runpro.mobile.strava.StravaUploadRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class RunsScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()
    private val originalRegistrations = ExportRegistry.registrations
    private val originalStrava = StravaUploadRunner.dispatcher
    private val originalHistory = PhoneHistoryWorker.dispatcher
    private val originalFactory = StravaUploadRunner.uploaderFactory
    private val originalHealth = HealthConnectExportRunner.dispatcher
    private val originalRawDispatcher = PhoneRawDataDownloader.dispatcher
    private val originalRawLinkFactory = PhoneRawDataDownloader.linkFactory
    private val originalPort = HealthConnectScreen.createPort
    private val originalPermissions = HealthConnectScreen.readPermissions
    private val port = FakePort()

    @Before
    fun prepare() {
        // Robolectric changes cache roots between test sandboxes; refresh FileProvider's path cache.
        FileProvider().attachInfo(
            context,
            context.packageManager.resolveContentProvider("${context.packageName}.runs", 0)!!
        )
        PhoneHistoryWorker.dispatcher = Dispatchers.Unconfined
        StravaUploadRunner.dispatcher = Dispatchers.Unconfined
        HealthConnectExportRunner.dispatcher = Dispatchers.Unconfined
        PhoneRawDataDownloader.dispatcher = Dispatchers.Unconfined
        StravaUploadRunner.stateDir(context).deleteRecursively()
        HealthConnectExportRunner.stateDir(context).deleteRecursively()
        IntervalsExport.stateDir(context).toFile().deleteRecursively()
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
        HealthConnectScreen.createPort = { port }
        HealthConnectScreen.readPermissions = { HealthConnectPermissions.ALL_WRITE_PERMISSIONS }
        writeFit("old.fit", 1_800_000_000_000)
        writeFit("new.fit", 1_800_100_000_000)
    }

    @After
    fun restore() {
        ExportRegistry.registrations = originalRegistrations
        PhoneHistoryWorker.dispatcher = originalHistory
        StravaUploadRunner.dispatcher = originalStrava
        StravaUploadRunner.uploaderFactory = originalFactory
        HealthConnectExportRunner.dispatcher = originalHealth
        PhoneRawDataDownloader.dispatcher = originalRawDispatcher
        PhoneRawDataDownloader.linkFactory = originalRawLinkFactory
        HealthConnectScreen.createPort = originalPort
        HealthConnectScreen.readPermissions = originalPermissions
    }

    @Test
    @Config(qualifiers = "w411dp-h1200dp")
    fun `registered destination supports retry link batch and auto upload`() {
        val fake = FakeDestination()
        ExportRegistry.registrations = originalRegistrations + ExportRegistration(
            "fake",
            "Fake Platform",
            create = { fake },
            dispatcher = { Dispatchers.Unconfined }
        )
        val original = runFile("new.fit").readBytes()
        val controller = launch()
        val activity = controller.get()
        fake.next = ExportResult.Failed("offline")
        inCard("card_fake_new.fit").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("new.fit"), fake.sent)
        card(
            "new.fit"
        ).assertTextContains(activity.getString(R.string.export_failed, "Fake Platform"))
        fake.next = ExportResult.Complete("remote", "https://example.test/remote")
        inCard("card_fake_new.fit").assertIsEnabled().performClick()
        compose.waitForIdle()
        inCard("card_fake_new.fit").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(
            "https://example.test/remote",
            shadowOf(activity).nextStartedActivity.data.toString()
        )
        assertEquals(listOf("new.fit", "new.fit"), fake.sent)
        openDetail("new.fit")
        tapInSheet("detail_fake_new.fit")
        assertEquals(
            "https://example.test/remote",
            shadowOf(activity).nextStartedActivity.data.toString()
        )
        compose.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("runs_services").performClick()
        tapInSheet("fake_upload_pending")
        assertEquals(listOf("new.fit", "new.fit", "old.fit"), fake.sent)
        compose.onNodeWithTag(
            "fake_auto_upload"
        ).performScrollTo().assertIsOff().performClick().assertIsOn()
        writeFit("automatic.fit", 1_800_200_000_000)
        ExportRegistry.scheduleAutoUpload(context, runFile("automatic.fit").toPath())
        compose.waitForIdle()
        assertTrue("automatic.fit" in fake.sent)
        assertArrayEquals(original, runFile("new.fit").readBytes())
        controller.destroy()
    }

    @Test
    @Config(qualifiers = "w411dp-h1200dp")
    fun `Intervals registration supports config retry batch links and automatic upload`() {
        val transport = IntervalsHttp()
        val registration = registerIntervals(transport)
        fun settle() {
            repeat(3) {
                runBlocking { registration.onWorker {} }
                compose.waitForIdle()
            }
        }
        val original = runFile("new.fit").readBytes()
        val controller = launch()
        val activity = controller.get()
        settle()
        inCard("card_intervals-icu_new.fit").assertIsEnabled().performClick()
        settle()
        card(
            "new.fit"
        ).assertTextContains(activity.getString(R.string.export_failed, "Intervals.icu"))
        transport.response = HttpResponse(201, """[{"id":"i42"}]""")
        inCard("card_intervals-icu_new.fit").performClick()
        settle()
        inCard("card_intervals-icu_new.fit").performClick()
        assertEquals(
            "https://intervals.icu/activities/i42",
            shadowOf(activity).nextStartedActivity.data.toString()
        )
        openDetail("new.fit")
        tapInSheet("detail_intervals-icu_new.fit")
        assertEquals(
            "https://intervals.icu/activities/i42",
            shadowOf(activity).nextStartedActivity.data.toString()
        )
        compose.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("runs_services").performClick()
        tapInSheet("intervals-icu_configure")
        assertEquals(
            IntervalsSettingsActivity::class.java.name,
            shadowOf(activity).nextStartedActivity.component!!.className
        )
        tapInSheet("intervals-icu_upload_pending")
        settle()
        assertEquals(listOf("new.fit", "new.fit", "old.fit"), transport.sent)
        compose.onNodeWithTag("intervals-icu_auto_upload").performScrollTo().assertIsOff()
            .performClick()
        settle()
        compose.onNodeWithTag("intervals-icu_auto_upload").assertIsOn()
        writeFit("automatic.fit", 1_800_200_000_000)
        runBlocking {
            ExportRegistry.scheduleAutoUpload(context, runFile("automatic.fit").toPath()).joinAll()
        }
        settle()
        assertTrue("automatic.fit" in transport.sent)
        assertArrayEquals(original, runFile("new.fit").readBytes())
        controller.destroy()
    }

    private fun registerIntervals(transport: IntervalsHttp): ExportRegistration {
        val registered = originalRegistrations.single { it.id == "intervals-icu" }
        val registration = ExportRegistration(
            registered.id,
            registered.title,
            create = {
                IntervalsDestination(
                    FitReceiverService.runs(it).toPath(),
                    IntervalsExport.stateDir(it),
                    transport
                )
            },
            configure = registered.configure
        )
        ExportRegistry.registrations = originalRegistrations.filter { it.id != registered.id } +
            registration
        runBlocking {
            registration.onWorker {
                IntervalsCredentialsStore(IntervalsExport.stateDir(context))
                    .save(IntervalsCredentials("123", "test-key"))
            }
        }
        return registration
    }

    private class IntervalsHttp : HttpTransport {
        var response = HttpResponse(500, "unavailable")
        val sent = mutableListOf<String>()
        override fun postMultipart(
            url: String,
            headers: Map<String, String>,
            fields: Map<String, String>,
            filePart: MultipartFilePart
        ): HttpResponse {
            assertFalse(Looper.getMainLooper().isCurrentThread)
            sent += filePart.fileName
            return response
        }
        override fun postForm(url: String, formFields: Map<String, String>): HttpResponse =
            error("Unexpected form")
        override fun get(url: String, headers: Map<String, String>): HttpResponse =
            error("Unexpected GET")
    }

    @Test
    fun `blocked destination never blocks another destination or history refresh and details`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow = FakeDestination("slow").apply {
            onSend = {
                assertFalse(Looper.getMainLooper().isCurrentThread)
                entered.countDown()
                assertTrue(release.await(30, TimeUnit.SECONDS))
            }
        }
        val fast = FakeDestination("fast")
        ExportRegistry.registrations = listOf(
            ExportRegistration("slow", "Slow", create = { slow }),
            ExportRegistration("fast", "Fast", create = {
                fast
            }, dispatcher = { Dispatchers.Unconfined })
        )
        val controller = launch()
        try {
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("card_slow_new.fit").fetchSemanticsNodes().isNotEmpty()
            }
            inCard("card_slow_new.fit").assertIsEnabled().performClick()
            compose.waitForIdle()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            inCard("card_fast_old.fit").assertIsEnabled().performClick()
            compose.waitForIdle()
            assertEquals(listOf("old.fit"), fast.sent)
            writeFit("arrived.fit", 1_800_200_000_000)
            compose.onNodeWithTag("runs_refresh").performClick()
            card("arrived.fit").assertExists()
            openDetail("old.fit")
            compose.onNodeWithTag("run_laps").assertExists()
        } finally {
            release.countDown()
            controller.destroy()
        }
    }

    private inner class FakeDestination(id: String = "fake") :
        LedgerExportDestination(
            id,
            FitReceiverService.runs(context).toPath(),
            context.filesDir.toPath().resolve("test-export-$id")
        ) {
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        var next: ExportResult = ExportResult.Complete("remote", "https://example.test/remote")
        var onSend: () -> Unit = {}
        init {
            context.filesDir.resolve("test-export-$id").deleteRecursively()
        }
        override fun isConfigured() = true
        override suspend fun send(
            fileName: String,
            bytes: ByteArray,
            previous: UploadEntry?
        ): ExportResult {
            onSend()
            sent += fileName
            return next
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h1200dp")
    fun `history details show totals and lap table and share invokes Android chooser`() {
        val controller = launch()
        val activity = controller.get()
        compose.onNodeWithTag("run_card_new.fit").assertTextContains("2,00 km")
        assertTrue(top("run_card_new.fit") < top("run_card_old.fit"))
        openDetail("new.fit")
        compose.onNodeWithTag("run_laps").onChildren().assertCountEquals(3)
        compose.onNodeWithTag("run_laps").onChildren()[1].assertTextContains("1,00 km")
        val provider = registerDownloads("ui-download.fit")

        tapInSheet("run_download")
        assertArrayEquals(runFile("new.fit").readBytes(), provider.target.readBytes())
        assertStatus(activity.getString(R.string.runs_downloaded))

        tapInSheet("run_share")
        val chooser = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        controller.destroy()
    }

    @Test
    fun `confirmed selection deletes phone copies and prunes cache but cancel preserves files`() {
        val keep = runFile("old.fit").readBytes()
        writeFit("middle.fit", 1_800_050_000_000)
        val controller = launch()
        compose.onNodeWithTag("runs_select").performClick()
        compose.onNodeWithTag("runs_delete").assertIsNotEnabled()
        listOf("new.fit", "middle.fit", "old.fit").forEach { card(it).performClick() }
        card("old.fit").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithTag("runs_delete").performClick()
        compose.onNodeWithTag("runs_delete_cancel").performClick()
        compose.waitForIdle()
        assertEquals(3, FitReceiverService.runs(context).listFiles()!!.size)

        compose.onNodeWithTag("runs_delete").performClick()
        compose.onNodeWithTag("runs_delete_confirm").performClick()
        compose.waitForIdle()
        assertFalse(runFile("new.fit").exists())
        assertFalse(runFile("middle.fit").exists())
        assertArrayEquals(keep, runFile("old.fit").readBytes())
        val cache = File(StravaUploadRunner.stateDir(context), "run-summaries.json").readText()
        assertFalse(cache.contains("new.fit"))
        assertFalse(cache.contains("middle.fit"))
        assertTrue(cache.contains("old.fit"))
        controller.recreate()
        compose.waitForIdle()
        compose.onNodeWithTag("run_card_new.fit").assertDoesNotExist()
        card("old.fit").assertExists()
        controller.destroy()
    }

    @Test
    fun `long press selects a run and back leaves selection without deleting`() {
        val controller = launch()
        card("new.fit").performTouchInput { longClick() }
        card("new.fit").assertIsOn()
        controller.get().onBackPressedDispatcher.onBackPressed()
        compose.onNodeWithTag("runs_select").assertExists()
        assertTrue(runFile("new.fit").exists())
        controller.destroy()
    }

    @Test
    fun `single run exports to Health Connect from its card and leaves the others pending`() {
        val original = runFile("new.fit").readBytes()
        val controller = launch()
        inCard("card_health_new.fit").performClick()
        compose.waitForIdle()
        assertEquals(1, port.written)
        assertMessage(R.string.runs_health_export_done)
        card(
            "new.fit"
        ).assertTextContains(controller.get().getString(R.string.runs_health_exported))
        compose.onNodeWithTag("card_health_new.fit").assertDoesNotExist()
        inCard("card_health_old.fit").assertIsEnabled()
        card("old.fit").assertTextContains(controller.get().getString(R.string.runs_health_pending))
        assertArrayEquals(original, runFile("new.fit").readBytes())
        controller.destroy()
    }

    @Test
    fun `single run export in the detail reports missing permission and failure, then retries`() {
        val controller = launch()
        val activity = controller.get()
        openDetail("new.fit")
        port.outcome = HealthConnectPort.WriteOutcome.MissingPermissions(setOf("write"))
        tapInSheet("detail_health_new.fit")
        assertStatus(activity.getString(R.string.runs_health_export_permissions))
        port.outcome = HealthConnectPort.WriteOutcome.Failed("busy")
        tapInSheet("detail_health_new.fit")
        assertStatus(activity.getString(R.string.runs_health_export_failed, "busy"))
        port.outcome = HealthConnectPort.WriteOutcome.Written
        tapInSheet("detail_health_new.fit")
        assertStatus(activity.getString(R.string.runs_health_export_done))
        assertEquals(1, port.written)
        compose.onNodeWithTag("detail_health_new.fit").assertDoesNotExist()
        controller.destroy()
    }

    @Test
    fun `Health Connect badges and retry preserve FIT bytes`() {
        HealthConnectScreen.readPermissions = { emptySet() }
        port.outcome = HealthConnectPort.WriteOutcome.MissingPermissions(setOf("write"))
        val original = runFile("new.fit").readBytes()
        val controller = launch()
        val activity = controller.get()
        compose.onNodeWithTag("runs_services").performClick()
        compose.onNodeWithTag("health_status").assertTextEquals(
            activity.getString(R.string.health_connect_status_missing_permissions)
        )
        tapInSheet("health_export_pending")
        assertEquals(0, port.written)
        port.outcome = HealthConnectPort.WriteOutcome.Written
        tapInSheet("health_export_pending")
        assertEquals(2, port.written)
        card("new.fit").assertTextContains(activity.getString(R.string.runs_health_exported))
        tapInSheet("health_export_pending")
        assertEquals(2, port.written)
        assertArrayEquals(original, runFile("new.fit").readBytes())
        controller.destroy()
    }

    @Test
    fun `Health Connect calls run on worker while the history remains usable`() {
        HealthConnectExportRunner.dispatcher = originalHealth
        HealthConnectScreen.createPort = {
            assertFalse(Looper.getMainLooper().isCurrentThread)
            port
        }
        HealthConnectScreen.readPermissions = {
            assertFalse(Looper.getMainLooper().isCurrentThread)
            HealthConnectPermissions.ALL_WRITE_PERMISSIONS
        }
        val release = CountDownLatch(1)
        port.onWrite = {
            assertFalse(Looper.getMainLooper().isCurrentThread)
            assertTrue(release.await(5, TimeUnit.SECONDS))
        }
        val controller = launch()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("card_health_new.fit").fetchSemanticsNodes().isNotEmpty()
        }
        inCard("card_health_new.fit").performClick().assertIsNotEnabled()
        compose.onNodeWithTag("runs_select").performClick()
        card("old.fit").performClick().assertIsOn()
        compose.onNodeWithTag("runs_select_cancel").performClick()
        release.countDown()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("card_health_new.fit").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(1, port.written)
        controller.destroy()
    }

    @Test
    fun `unavailable Health Connect disables permission and sync controls`() {
        port.availability = HealthConnectPort.Availability.UNAVAILABLE
        val controller = launch()
        compose.onNodeWithTag("card_health_new.fit").assertDoesNotExist()
        openDetail("new.fit")
        compose.onNodeWithTag("detail_health_new.fit").assertIsNotEnabled()
        controller.get().onBackPressedDispatcher.onBackPressed()
        controller.destroy()

        val services = launch()
        compose.onNodeWithTag("runs_services").performClick()
        compose.onNodeWithTag("health_grant").assertIsNotEnabled()
        compose.onNodeWithTag("health_export_pending").assertIsNotEnabled()
        services.destroy()
    }

    @Test
    fun `raw download buttons handle success, missing data, and unreachable watch`() {
        val watchDir = Files.createTempDirectory("watch-raw-test")
        try {
            val (server, imuBytes, runpodBytes) = prepareRawServer(watchDir)
            val provider = registerDownloads("raw-ui.bin")
            PhoneRawDataDownloader.linkFactory = { rawServerLink(server) }
            val controller = launch()
            val resources = controller.get().resources

            openDetail("new.fit")
            tapInSheet("run_download_imu")
            assertArrayEquals(imuBytes, provider.target.readBytes())
            assertStatus(resources.getQuantityString(R.plurals.runs_imu_downloaded, 1, 1))
            tapInSheet("run_download_runpod")
            assertArrayEquals(runpodBytes, provider.target.readBytes())
            assertStatus(resources.getQuantityString(R.plurals.runs_runpod_downloaded, 1, 1))
            controller.destroy()

            val second = launch()
            openDetail("old.fit")
            tapInSheet("run_download_runpod")
            assertStatus(resources.getString(R.string.runs_runpod_not_found))
            second.destroy()
        } finally {
            watchDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `raw download reports unreachable watch and outdated watch app`() {
        val controller = launch()
        val activity = controller.get()
        openDetail("new.fit")

        PhoneRawDataDownloader.linkFactory = { PhoneLink { null } }
        tapInSheet("run_download_imu")
        assertStatus(activity.getString(R.string.runs_raw_watch_unreachable))

        PhoneRawDataDownloader.linkFactory = { PhoneLink { throw WatchUpdateRequiredException() } }
        tapInSheet("run_download_imu")
        assertStatus(activity.getString(R.string.runs_raw_watch_update_required))
        controller.destroy()
    }

    private fun launch(): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java).setup().also { compose.waitForIdle() }

    private fun runFile(name: String) = File(FitReceiverService.runs(context), name)

    private fun card(name: String): SemanticsNodeInteraction = inCard("run_card_$name")

    private fun inCard(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("runs_list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private fun top(tag: String): Float =
        compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    private fun openDetail(name: String) {
        card(name).performClick()
        compose.onNodeWithTag("run_detail").assertExists()
    }

    private fun tapInSheet(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun assertStatus(text: String) {
        compose.onNodeWithTag("run_action_status").assertTextEquals(text)
    }

    private fun assertMessage(id: Int) {
        compose.onNodeWithTag("runs_message").assertTextEquals(context.getString(id))
    }

    private fun registerDownloads(name: String): PhoneRunFilesTest.DownloadsProvider {
        val provider = PhoneRunFilesTest.DownloadsProvider(File(context.cacheDir, name))
        provider.attachInfo(
            context,
            ProviderInfo().apply {
                authority = "media"
                exported = true
            }
        )
        ShadowContentResolver.registerProviderInternal("media", provider)
        return provider
    }

    private fun prepareRawServer(
        watchDir: java.nio.file.Path
    ): Triple<RawDataServer, ByteArray, ByteArray> {
        val imuDir = watchDir.resolve("imu")
        val runpodDir = watchDir.resolve("runpod").also { Files.createDirectories(it) }
        val start = Timestamp(1_000L, 1_800_100_000_000L)
        ImuStream.create(imuDir, RunId("new"), start).use {
            it.append(
                ImuBatch(
                    start,
                    SourceId.WATCH_IMU,
                    ImuSensor.ACCELEROMETER,
                    listOf(ImuReading(0L, 0.1f, -9.8f, 0.2f))
                )
            )
        }
        val imuBytes = Files.readAllBytes(ImuStream.segments(imuDir, RunId("new")).single())
        val runpodBytes = byteArrayOf(0x1f, 0x8b.toByte(), 10, 20, 30)
        Files.write(runpodDir.resolve("new.runpod.jsonl.gz"), runpodBytes)
        return Triple(RawDataServer(imuDir, runpodDir), imuBytes, runpodBytes)
    }

    private fun rawServerLink(server: RawDataServer): PhoneLink = PhoneLink {
        val requestBytes = ByteArrayOutputStream()
        val responseBytes = ByteArrayOutputStream()
        var served = false
        object : SyncChannel {
            private lateinit var responseIn: InputStream

            override val output: OutputStream = object : OutputStream() {
                override fun write(b: Int) = requestBytes.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) =
                    requestBytes.write(b, off, len)
            }

            override val input: InputStream
                get() {
                    if (!served) {
                        served = true
                        server.serve(
                            object : SyncChannel {
                                override val input =
                                    ByteArrayInputStream(requestBytes.toByteArray())
                                override val output = responseBytes
                                override fun close() = Unit
                            }
                        )
                        responseIn = ByteArrayInputStream(responseBytes.toByteArray())
                    }
                    return responseIn
                }

            override fun close() = Unit
        }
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
            WorkoutMesg().apply {
                setWktName("Easy run")
                setSport(Sport.RUNNING)
            }
        )
        repeat(2) { index ->
            encoder.write(
                LapMesg().apply {
                    setStartTime(DateTime(Date(start + index * 300_000)))
                    setTimestamp(DateTime(Date(start + (index + 1) * 300_000)))
                    setTotalTimerTime(300f)
                    setTotalDistance(1000f)
                    setAvgHeartRate(150)
                }
            )
        }
        encoder.write(
            SessionMesg().apply {
                setSport(Sport.RUNNING)
                setStartTime(DateTime(Date(start)))
                setTimestamp(DateTime(Date(start + 600_000)))
                setTotalTimerTime(600f)
                setTotalElapsedTime(600f)
                setTotalDistance(2000f)
                setAvgHeartRate(150)
            }
        )
        File(FitReceiverService.runs(context), name).writeBytes(encoder.close())
    }

    private class FakePort : HealthConnectPort {
        var availability = HealthConnectPort.Availability.AVAILABLE
        var outcome: HealthConnectPort.WriteOutcome = HealthConnectPort.WriteOutcome.Written

        @Volatile var written = 0
        var onWrite: () -> Unit = {}
        override fun availability(): HealthConnectPort.Availability = availability
        override suspend fun write(run: HealthConnectRun): HealthConnectPort.WriteOutcome {
            onWrite()
            if (outcome == HealthConnectPort.WriteOutcome.Written) written++
            return outcome
        }
    }
}
