package com.runpro.mobile.workouts

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.children
import com.garmin.fit.File as FitFile
import com.garmin.fit.FileEncoder
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.Intensity
import com.garmin.fit.Sport
import com.garmin.fit.WktStepDuration
import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutMesg
import com.garmin.fit.WorkoutStepMesg
import com.runpro.core.sync.PhoneWorkoutSender
import com.runpro.core.sync.WorkoutDataTransport
import com.runpro.core.sync.WorkoutLibrary
import com.runpro.core.sync.WorkoutPayloadDecodeResult
import com.runpro.core.sync.WorkoutSyncProtocol
import com.runpro.mobile.MainActivity
import com.runpro.mobile.R
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import org.junit.After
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
import org.robolectric.annotation.Config

/** Phone share / Open-with workout target, step preview, errors and Delete from watch (#154). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutShareActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val originalFactory = WorkoutSyncRunner.senderFactory
    private val originalDispatcher = WorkoutSyncRunner.dispatcher
    private val context: Context = RuntimeEnvironment.getApplication()
    private val transport = FakeTransport()

    @Before
    fun setUp() {
        WorkoutSyncRunner.dispatcher = Dispatchers.Unconfined
        WorkoutSyncRunner.sentDir(context).deleteRecursively()
        WorkoutSyncRunner.senderFactory = { ctx ->
            PhoneWorkoutSender(
                sentLibrary = WorkoutLibrary(WorkoutSyncRunner.sentDir(ctx).toPath()),
                transport = transport,
                clockMillis = { 1_700_000_000_000L }
            )
        }
    }

    @After
    fun tearDown() {
        WorkoutSyncRunner.senderFactory = originalFactory
        WorkoutSyncRunner.dispatcher = originalDispatcher
    }

    @Test
    fun `manifest accepts SEND, SEND_MULTIPLE and VIEW for text and FIT workouts`() {
        val pm = context.packageManager
        val intents = listOf(
            Intent(Intent.ACTION_SEND).setType("text/plain"),
            Intent(Intent.ACTION_SEND).setType("application/vnd.ant.fit"),
            Intent(Intent.ACTION_SEND).setType("application/octet-stream"),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/plain"),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("application/octet-stream"),
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("content://files/tempo.txt"), "text/plain"),
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("content://files/tempo.fit"), "application/vnd.ant.fit"),
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(
                    Uri.parse("content://files/tempo.fit"),
                    "application/octet-stream"
                ),
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("file:///sdcard/Download/tempo.fit"), "*/*")
        )
        for (intent in intents) {
            intent.setPackage(context.packageName)
            val resolved = requireNotNull(pm.resolveActivity(intent, 0)) {
                "Did not resolve $intent"
            }
            assertEquals(MainActivity::class.java.name, resolved.activityInfo.name)
        }
    }

    @Test
    fun `sharing valid text shows steps with no editor, sends to watch and deletes`() {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                Intent.EXTRA_TEXT,
                "name: Threshold 2x1km\nWarmup\n- 10m Z2 HR\n\nMain 2x\n- 1km 4:10/km Pace\n- 90s"
            )
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, share).setup()
        val activity = controller.get()
        compose.waitForIdle()

        assertFalse(hasEditText(activity.window.decorView))
        val previewTexts = childTexts(activity.findViewById(R.id.workouts_incoming_list))
        assertTrue(previewTexts.any { it == "Threshold 2x1km" })
        assertTrue(previewTexts.any { "[1/2]" in it && "1 km" in it && "4:10 /km" in it })
        assertTrue(previewTexts.any { "[2/2]" in it && "1:30" in it })

        val sendButton = activity.findViewById<Button>(R.id.workouts_send_button)
        assertTrue(sendButton.isEnabled)
        sendButton.performClick()

        assertEquals(1, transport.puts.size)
        assertEquals("/runpro/workouts/threshold-2x1km", transport.puts[0].first)
        val decoded = WorkoutSyncProtocol.decode(transport.puts[0].second)
        assertTrue(decoded is WorkoutPayloadDecodeResult.Valid)
        assertEquals("Threshold 2x1km", (decoded as WorkoutPayloadDecodeResult.Valid).workout.name)

        // Sent list displays the workout with a Delete from watch button.
        val sentChildren = activity.findViewById<LinearLayout>(R.id.workouts_sent_list)
            .children.toList()
        assertTrue((sentChildren[0] as TextView).text.toString().startsWith("Threshold 2x1km"))
        (sentChildren[1] as Button).performClick()

        assertEquals(listOf("/runpro/workouts/threshold-2x1km"), transport.deletes)
        val afterDelete = childTexts(activity.findViewById(R.id.workouts_sent_list))
        assertEquals(listOf(activity.getString(R.string.workouts_sent_empty)), afterDelete)
        controller.destroy()
    }

    @Test
    fun `sharing invalid workout text shows line-numbered errors and disables sending`() {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Broken")
            putExtra(Intent.EXTRA_TEXT, "Warmup\n- 10m 250W")
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, share).setup()
        val activity = controller.get()
        compose.waitForIdle()

        val texts = childTexts(activity.findViewById(R.id.workouts_incoming_list))
        assertTrue(texts.any { it.startsWith("Line 2:") })
        assertFalse(activity.findViewById<Button>(R.id.workouts_send_button).isEnabled)
        assertTrue(transport.puts.isEmpty())
        controller.destroy()
    }

    @Test
    fun `opening a FIT workout file with ACTION_VIEW parses and sends it to the watch`() {
        val fitBytes = createFitWorkoutBytes("Track 4x400")
        val uri = Uri.parse("content://com.runpro.test/track.fit")
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(fitBytes))

        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/octet-stream")
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, view).setup()
        val activity = controller.get()
        compose.waitForIdle()

        val preview = childTexts(activity.findViewById(R.id.workouts_incoming_list))
        assertTrue(preview.any { it == "Track 4x400" })
        assertTrue(preview.any { "10:00" in it })

        activity.findViewById<Button>(R.id.workouts_send_button).performClick()
        assertEquals(listOf("/runpro/workouts/track-4x400"), transport.puts.map { it.first })
        controller.destroy()
    }

    @Test
    fun `SEND_MULTIPLE shares several workouts at once and transport failure preserves state`() {
        val uri1 = Uri.parse("content://com.runpro.test/easy.txt")
        val uri2 = Uri.parse("content://com.runpro.test/tempo.txt")
        shadowOf(context.contentResolver).registerInputStream(
            uri1,
            ByteArrayInputStream("name: Easy\n- 20m Z2 HR".toByteArray())
        )
        shadowOf(context.contentResolver).registerInputStream(
            uri2,
            ByteArrayInputStream("name: Tempo\n- 15m Z4 HR".toByteArray())
        )
        val multi = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri1, uri2))
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, multi).setup()
        val activity = controller.get()
        compose.waitForIdle()

        // First attempt fails on transport -> sent list stays empty.
        transport.failNext = true
        activity.findViewById<Button>(R.id.workouts_send_button).performClick()
        assertTrue(WorkoutSyncRunner.sender(context).sentWorkouts().isEmpty())

        // Retry succeeds for both workouts.
        transport.failNext = false
        activity.findViewById<Button>(R.id.workouts_send_button).performClick()
        assertEquals(
            listOf("/runpro/workouts/easy", "/runpro/workouts/tempo"),
            transport.puts.map { it.first }
        )
        assertEquals(
            listOf("Easy", "Tempo"),
            WorkoutSyncRunner.sender(context).sentWorkouts().map { it.name }
        )
        controller.destroy()
    }

    @Test
    fun `runs shortcut selects Workouts inside the same activity`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()
        activity.findViewById<Button>(R.id.strava_workouts_button).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Workouts").assertIsSelected()
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        controller.destroy()
    }

    private fun childTexts(container: LinearLayout): List<String> =
        container.children.filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private fun hasEditText(view: View): Boolean = when (view) {
        is EditText -> true
        is ViewGroup -> view.children.any(::hasEditText)
        else -> false
    }

    private fun createFitWorkoutBytes(name: String): ByteArray {
        val temp = File.createTempFile("fit-workout", ".fit", context.cacheDir)
        try {
            val encoder = FileEncoder(temp, Fit.ProtocolVersion.V2_0)
            encoder.write(FileIdMesg().apply { type = FitFile.WORKOUT })
            encoder.write(
                WorkoutMesg().apply {
                    wktName = name
                    sport = Sport.RUNNING
                    numValidSteps = 1
                }
            )
            encoder.write(
                WorkoutStepMesg().apply {
                    messageIndex = 0
                    intensity = Intensity.ACTIVE
                    durationType = WktStepDuration.TIME
                    durationValue = 600_000L
                    targetType = WktStepTarget.OPEN
                }
            )
            encoder.close()
            return temp.readBytes()
        } finally {
            temp.delete()
        }
    }

    private class FakeTransport : WorkoutDataTransport {
        val puts = mutableListOf<Pair<String, ByteArray>>()
        val deletes = mutableListOf<String>()
        var failNext = false

        override fun put(path: String, payload: ByteArray) {
            if (failNext) throw IOException("Data Layer unavailable")
            puts += path to payload
        }

        override fun delete(path: String) {
            if (failNext) throw IOException("Delete failed")
            deletes += path
        }
    }
}
