package com.runpro.mobile.runs

import android.app.AlertDialog
import android.content.Context
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TextView
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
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
import com.runpro.core.sync.healthconnect.HealthConnectPort
import com.runpro.core.sync.healthconnect.HealthConnectRun
import com.runpro.core.sync.strava.StravaApiClient
import com.runpro.core.sync.strava.StravaConfig
import com.runpro.core.sync.strava.StravaStores
import com.runpro.core.sync.strava.StravaUploader
import com.runpro.mobile.FitReceiverService
import com.runpro.mobile.MainActivity
import com.runpro.mobile.R
import com.runpro.mobile.healthconnect.HealthConnectExportRunner
import com.runpro.mobile.healthconnect.HealthConnectPermissions
import com.runpro.mobile.strava.StravaUploadRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Date
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class RunsScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()
    private val originalStrava = StravaUploadRunner.dispatcher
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
        StravaUploadRunner.dispatcher = Dispatchers.Unconfined
        HealthConnectExportRunner.dispatcher = Dispatchers.Unconfined
        PhoneRawDataDownloader.dispatcher = Dispatchers.Unconfined
        StravaUploadRunner.stateDir(context).deleteRecursively()
        HealthConnectExportRunner.stateDir(context).deleteRecursively()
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
        StravaUploadRunner.dispatcher = originalStrava
        StravaUploadRunner.uploaderFactory = originalFactory
        HealthConnectExportRunner.dispatcher = originalHealth
        PhoneRawDataDownloader.dispatcher = originalRawDispatcher
        PhoneRawDataDownloader.linkFactory = originalRawLinkFactory
        HealthConnectScreen.createPort = originalPort
        HealthConnectScreen.readPermissions = originalPermissions
    }

    @Test
    fun `history details show totals and lap table and share invokes Android chooser`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        val activity = controller.get()
        val rows = activity.findViewById<LinearLayout>(R.id.strava_runs)
        assertEquals("new.fit", rows.getChildAt(0).findViewById<TextView>(R.id.run_file_name).text)
        rows.getChildAt(0).findViewById<Button>(R.id.run_detail).performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val laps = dialog.findViewById<TableLayout>(R.id.run_laps)
        assertEquals(3, laps.childCount)
        assertEquals(
            "tnum",
            (laps.getChildAt(1) as android.widget.TableRow).getChildAt(1).let {
                (it as TextView).fontFeatureSettings
            }
        )
        val provider = PhoneRunFilesTest.DownloadsProvider(
            File(context.cacheDir, "ui-download.fit")
        )
        provider.attachInfo(
            context,
            android.content.pm.ProviderInfo().apply {
                authority = "media"
                exported = true
            }
        )
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("media", provider)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        compose.waitForIdle()
        assertArrayEquals(
            File(FitReceiverService.runs(context), "new.fit").readBytes(),
            provider.target.readBytes()
        )
        assertEquals(
            activity.getString(R.string.runs_downloaded),
            dialog.findViewById<TextView>(R.id.run_action_status).text
        )
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        compose.waitForIdle()
        val chooser = org.robolectric.Shadows.shadowOf(activity).nextStartedActivity
        assertNotNull(activity.findViewById<TextView>(R.id.strava_message).text.toString(), chooser)
        assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
        dialog.dismiss()
        controller.destroy()
    }

    @Test
    fun `confirmed selection deletes phone copies and prunes cache but cancel preserves files`() {
        val keep = File(FitReceiverService.runs(context), "old.fit").readBytes()
        writeFit("middle.fit", 1_800_050_000_000)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        val activity = controller.get()
        activity.findViewById<Button>(R.id.runs_select).performClick()
        val rows = activity.findViewById<LinearLayout>(R.id.strava_runs)
        rows.getChildAt(0).findViewById<CheckBox>(R.id.run_selected).performClick()
        rows.getChildAt(1).findViewById<CheckBox>(R.id.run_selected).performClick()
        activity.findViewById<Button>(R.id.runs_delete).performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(
            AlertDialog.BUTTON_NEGATIVE
        ).performClick()
        compose.waitForIdle()
        assertEquals(3, FitReceiverService.runs(context).listFiles()!!.size)
        rows.getChildAt(1).findViewById<CheckBox>(R.id.run_selected).performClick()
        rows.getChildAt(1).findViewById<CheckBox>(R.id.run_selected).performClick()
        activity.findViewById<Button>(R.id.runs_delete).performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(
            AlertDialog.BUTTON_POSITIVE
        ).performClick()
        compose.waitForIdle()
        assertFalse(File(FitReceiverService.runs(context), "new.fit").exists())
        assertArrayEquals(keep, File(FitReceiverService.runs(context), "old.fit").readBytes())
        val cache = File(StravaUploadRunner.stateDir(context), "run-summaries.json").readText()
        assertFalse(cache.contains("new.fit"))
        assertFalse(cache.contains("middle.fit"))
        assertTrue(cache.contains("old.fit"))
        controller.recreate()
        compose.waitForIdle()
        assertEquals(1, controller.get().findViewById<LinearLayout>(R.id.strava_runs).childCount)
        controller.destroy()
    }

    @Test
    fun `Health Connect badges and retry preserve FIT bytes`() {
        HealthConnectScreen.readPermissions = { emptySet() }
        port.outcome = HealthConnectPort.WriteOutcome.MissingPermissions(setOf("write"))
        val original = File(FitReceiverService.runs(context), "new.fit").readBytes()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        val activity = controller.get()
        assertEquals(
            activity.getString(R.string.health_connect_status_missing_permissions),
            activity.findViewById<TextView>(R.id.health_connect_status).text
        )
        activity.findViewById<Button>(R.id.health_connect_export_button).performClick()
        assertEquals(0, port.written)
        port.outcome = HealthConnectPort.WriteOutcome.Written
        activity.findViewById<Button>(R.id.health_connect_export_button).performClick()
        assertEquals(2, port.written)
        val rows = activity.findViewById<LinearLayout>(R.id.strava_runs)
        assertEquals(
            activity.getString(R.string.runs_health_exported),
            rows.getChildAt(0).findViewById<TextView>(R.id.run_health_connect).text
        )
        activity.findViewById<Button>(R.id.health_connect_export_button).performClick()
        assertEquals(2, port.written)
        assertArrayEquals(original, File(FitReceiverService.runs(context), "new.fit").readBytes())
        controller.destroy()
    }

    @Test
    fun `Health Connect calls run on worker while the history remains usable`() {
        HealthConnectExportRunner.dispatcher = originalHealth
        HealthConnectScreen.createPort = {
            assertFalse(android.os.Looper.getMainLooper().isCurrentThread)
            port
        }
        HealthConnectScreen.readPermissions = {
            assertFalse(android.os.Looper.getMainLooper().isCurrentThread)
            HealthConnectPermissions.ALL_WRITE_PERMISSIONS
        }
        port.onWrite = { assertFalse(android.os.Looper.getMainLooper().isCurrentThread) }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        val activity = controller.get()
        compose.waitUntil(5_000) {
            activity.findViewById<TextView>(R.id.health_connect_status).text ==
                activity.getString(R.string.health_connect_status_granted)
        }
        activity.findViewById<Button>(R.id.health_connect_export_button).performClick()
        activity.findViewById<Button>(R.id.runs_select).performClick()
        compose.waitUntil(5_000) { port.written == 2 }
        assertEquals(2, activity.findViewById<LinearLayout>(R.id.strava_runs).childCount)
        controller.destroy()
    }

    @Test
    fun `unavailable Health Connect disables permission and sync controls`() {
        port.availability = HealthConnectPort.Availability.UNAVAILABLE
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        assertFalse(
            controller.get().findViewById<Button>(R.id.health_connect_grant_button).isEnabled
        )
        assertFalse(
            controller.get().findViewById<Button>(R.id.health_connect_export_button).isEnabled
        )
        controller.destroy()
    }

    @Test
    fun `raw download buttons handle success, missing data, and unreachable watch`() {
        val watchDir = Files.createTempDirectory("watch-raw-test")
        try {
            val (server, imuBytes, runpodBytes) = prepareRawServer(watchDir)
            val provider = PhoneRunFilesTest.DownloadsProvider(File(context.cacheDir, "raw-ui.bin"))
            provider.attachInfo(
                context,
                android.content.pm.ProviderInfo().apply {
                    authority = "media"
                    exported = true
                }
            )
            org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
                "media",
                provider
            )
            PhoneRawDataDownloader.linkFactory = { rawServerLink(server) }

            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            compose.waitForIdle()
            val activity = controller.get()
            val rows = activity.findViewById<LinearLayout>(R.id.strava_runs)

            rows.getChildAt(0).findViewById<Button>(R.id.run_detail).performClick()
            val newDialog = ShadowAlertDialog.getLatestAlertDialog()
            newDialog.findViewById<Button>(R.id.run_download_imu).performClick()
            compose.waitForIdle()
            assertArrayEquals(imuBytes, provider.target.readBytes())
            assertEquals(
                activity.resources.getQuantityString(R.plurals.runs_imu_downloaded, 1, 1),
                newDialog.findViewById<TextView>(R.id.run_action_status).text
            )

            newDialog.findViewById<Button>(R.id.run_download_runpod).performClick()
            compose.waitForIdle()
            assertArrayEquals(runpodBytes, provider.target.readBytes())
            assertEquals(
                activity.resources.getQuantityString(R.plurals.runs_runpod_downloaded, 1, 1),
                newDialog.findViewById<TextView>(R.id.run_action_status).text
            )
            newDialog.dismiss()

            PhoneRawDataDownloader.linkFactory = { rawServerLink(server) }
            rows.getChildAt(1).findViewById<Button>(R.id.run_detail).performClick()
            val oldDialog = ShadowAlertDialog.getLatestAlertDialog()
            oldDialog.findViewById<Button>(R.id.run_download_runpod).performClick()
            compose.waitForIdle()
            assertEquals(
                activity.getString(R.string.runs_runpod_not_found),
                oldDialog.findViewById<TextView>(R.id.run_action_status).text
            )
            oldDialog.dismiss()
            controller.destroy()
        } finally {
            watchDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `raw download reports unreachable watch and outdated watch app`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        val activity = controller.get()
        val rows = activity.findViewById<LinearLayout>(R.id.strava_runs)
        rows.getChildAt(0).findViewById<Button>(R.id.run_detail).performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()

        PhoneRawDataDownloader.linkFactory = { PhoneLink { null } }
        dialog.findViewById<Button>(R.id.run_download_imu).performClick()
        compose.waitForIdle()
        assertEquals(
            activity.getString(R.string.runs_raw_watch_unreachable),
            dialog.findViewById<TextView>(R.id.run_action_status).text
        )

        PhoneRawDataDownloader.linkFactory = { PhoneLink { throw WatchUpdateRequiredException() } }
        dialog.findViewById<Button>(R.id.run_download_imu).performClick()
        compose.waitForIdle()
        assertEquals(
            activity.getString(R.string.runs_raw_watch_update_required),
            dialog.findViewById<TextView>(R.id.run_action_status).text
        )
        dialog.dismiss()
        controller.destroy()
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
