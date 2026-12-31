package com.runpro.mobile.workouts

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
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

/**
 * Workouts tab (#226): Share/Open-with imports into the durable library, the native editor (highlighting,
 * completions, snippets, live errors, preview), send to watch and multi-select delete from phone and watch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h2000dp")
class WorkoutsTabTest {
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
        WorkoutSyncRunner.libraryDir(context).deleteRecursively()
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
                .setDataAndType(Uri.parse("content://files/tempo.fit"), "application/octet-stream"),
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("file:///sdcard/Download/tempo.fit"), "*/*")
        )
        for (intent in intents) {
            intent.setPackage(context.packageName)
            val resolved =
                requireNotNull(pm.resolveActivity(intent, 0)) { "Did not resolve $intent" }
            assertEquals(MainActivity::class.java.name, resolved.activityInfo.name)
        }
    }

    @Test
    fun `shared text opens in the editor, is stored, previewed and sent to the watch`() {
        val text =
            "name: Threshold 2x1km\nWarmup\n- 10m Z2 HR\n\nMain 2x\n- 1km 4:10/km Pace\n- 90s"
        val controller = Robolectric.buildActivity(MainActivity::class.java, share(text)).setup()
        compose.waitForIdle()

        assertEquals(text, editorText())
        assertEquals(
            text,
            File(WorkoutSyncRunner.libraryDir(context), "threshold-2x1km.txt").readText()
        )
        awaitValidation()
        compose.onNodeWithText("Valid workout · ready to send").assertExists()
        compose.onNodeWithText("1. Warm-up — 10:00 · Z2 HR").assertExists()
        compose.onNodeWithText("4. [2/2] Active — 1 km · 4:10 /km").assertExists()
        compose.onNodeWithText("Time ≈ 21:20").assertExists()
        compose.onNodeWithText("Distance 2 km + 3 steps of unknown distance").assertExists()
        compose.onNodeWithText("→ Max HR is not set").assertExists()

        compose.onNodeWithText("Send to watch").performClick()
        compose.waitForIdle()

        assertEquals(listOf("/runpro/workouts/threshold-2x1km"), transport.puts.map { it.first })
        val decoded = WorkoutSyncProtocol.decode(transport.puts.single().second)
        assertEquals(
            "Threshold 2x1km",
            (decoded as WorkoutPayloadDecodeResult.Valid).workout.name
        )
        compose.onNodeWithText("‹ Workouts").performClick()
        compose.onNodeWithText("Threshold 2x1km").assertExists()
        compose.onNodeWithText("On watch").assertExists()
        compose.onNodeWithTag("workout_watch_badge_threshold-2x1km", useUnmergedTree = true)
            .assertExists()
        controller.destroy()
    }

    @Test
    fun `invalid shared text is kept, errors are listed and tapping one selects its line`() {
        val text = "Warmup\n- 10m 250W"
        val controller = Robolectric.buildActivity(
            MainActivity::class.java,
            share(text, "Broken")
        ).setup()
        compose.waitForIdle()

        assertEquals("name: Broken\n$text", editorText())
        awaitValidation()
        compose.onNodeWithText("Send to watch").assertIsNotEnabled()
        compose.onNodeWithTag("workout_error").performClick()
        compose.waitForIdle()
        val line = "- 10m 250W"
        val start = editorText().indexOf(line)
        assertEquals(TextRange(start, start + line.length), editorSelection())
        assertTrue(transport.puts.isEmpty())
        controller.destroy()
    }

    @Test
    fun `opening a FIT workout file imports it as editable text`() {
        val uri = Uri.parse("content://com.runpro.test/track.fit")
        shadowOf(context.contentResolver)
            .registerInputStream(uri, ByteArrayInputStream(createFitWorkoutBytes("Track 4x400")))
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/octet-stream")
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, view).setup()
        compose.waitForIdle()

        assertEquals("name: Track 4x400\n\n- 10m\n", editorText())
        awaitValidation()
        compose.onNodeWithText("Send to watch").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("/runpro/workouts/track-4x400"), transport.puts.map { it.first })
        controller.destroy()
    }

    @Test
    fun `sharing several workouts adds them all to the library`() {
        val uri1 = Uri.parse("content://com.runpro.test/easy.txt")
        val uri2 = Uri.parse("content://com.runpro.test/tempo.txt")
        shadowOf(
            context.contentResolver
        ).registerInputStream(uri1, ByteArrayInputStream("- 20m Z2 HR".toByteArray()))
        shadowOf(context.contentResolver)
            .registerInputStream(
                uri2,
                ByteArrayInputStream("name: Tempo\n- 15m Z4 HR".toByteArray())
            )
        val multi = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri1, uri2))
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, multi).setup()
        compose.waitForIdle()

        compose.onNodeWithText("Imported 2 workouts.").assertExists()
        compose.onNodeWithText("easy").assertExists()
        compose.onNodeWithText("Tempo").assertExists()
        assertEquals(
            listOf("easy.txt", "tempo.txt"),
            WorkoutSyncRunner.libraryDir(context).list().orEmpty().sorted()
        )
        controller.destroy()
    }

    @Test
    fun `a new workout gets completions, snippets and is saved atomically`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithText("Workouts").performClick()
        compose.onNodeWithText("New workout").performClick()
        compose.onNodeWithTag("workout_editor").performTextInput("name: Fartlek\n- 10")
        compose.waitForIdle()

        compose.onNodeWithText("km").performClick()
        assertEquals("name: Fartlek\n- 10km", editorText())
        compose.onNodeWithText("+ Cool-down").performClick()
        assertEquals("name: Fartlek\n- 10km\n\nCooldown\n- 10m Z1 HR\n", editorText())

        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Saved").assertExists()
        val dir = WorkoutSyncRunner.libraryDir(context)
        assertEquals(listOf("fartlek.txt"), dir.list().orEmpty().toList())
        assertEquals(editorText(), File(dir, "fartlek.txt").readText())
        controller.destroy()
    }

    @Test
    fun `unsaved editor text survives activity recreation`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithText("Workouts").performClick()
        compose.onNodeWithText("New workout").performClick()
        compose.onNodeWithTag("workout_editor").performTextInput("name: Kept\n- 5m")
        controller.recreate()
        compose.waitForIdle()
        compose.onNodeWithText("Workouts").assertIsSelected()
        assertEquals("name: Kept\n- 5m", editorText())
        controller.destroy()
        // The text was saved when the first activity stopped.
        assertEquals(
            "name: Kept\n- 5m",
            File(WorkoutSyncRunner.libraryDir(context), "kept.txt").readText()
        )
    }

    @Test
    fun `multi-select delete asks first, then removes workouts from watch and phone`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val workouts = WorkoutSyncRunner.workouts(context)
        val easy = workouts.save(null, "name: Easy\n- 30m")
        val tempo = workouts.save(null, "name: Tempo\n- 20m Z3 HR")
        val draft = workouts.save(null, "name: Draft\n- 1m")
        workouts.send(easy)
        workouts.send(tempo)
        compose.onNodeWithText("Workouts").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Easy").performTouchInput { longClick() }
        compose.onNodeWithText("Draft").performClick()
        compose.onNodeWithText("2 selected").assertExists()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText(
            "Delete 2 workouts from this phone and from the watch? This cannot be undone."
        )
            .assertExists()
        assertTrue(transport.deletes.isEmpty())

        compose.onNodeWithTag("workouts_delete_confirm").performClick()
        compose.waitForIdle()

        assertEquals(listOf("/runpro/workouts/easy"), transport.deletes)
        assertEquals(
            listOf("tempo.txt"),
            WorkoutSyncRunner.libraryDir(context).list().orEmpty().toList()
        )
        compose.onNodeWithText("Deleted 2 workouts.").assertExists()
        compose.onNodeWithText("Easy").assertDoesNotExist()
        assertFalse(draft in workouts.items().map { it.id })
        controller.destroy()
    }

    @Test
    fun `runs shortcut selects Workouts inside the same activity`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        compose.waitForIdle()
        compose.onNodeWithTag("runs_services").performClick()
        compose.onNodeWithText(activity.getString(R.string.strava_workouts_button))
            .performScrollTo()
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Workouts").assertIsSelected()
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        assertEquals(0, compose.onAllNodesWithTag("workout_editor").fetchSemanticsNodes().size)
        controller.destroy()
    }

    @Test
    fun `library displays distinct watch-sync badges and filters with counts`() {
        val workouts = WorkoutSyncRunner.workouts(context)
        val synced = workouts.save(null, "name: Synced\n- 20m")
        workouts.send(synced)
        val changed = workouts.save(null, "name: Edited\n- 30m")
        workouts.send(changed)
        workouts.save(changed, "name: Edited\n- 35m")
        workouts.save(null, "name: Draft\n- 15m")

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithText("Workouts").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("workout_watch_badge_synced", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("workout_watch_badge_edited", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("workout_watch_badge_draft", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("On watch").assertExists()
        compose.onNodeWithText("Needs re-sync").assertExists()
        compose.onNodeWithText("Not sent").assertExists()

        compose.onNodeWithTag("workouts_filter_all").assertExists()
        compose.onNodeWithText("All (3)").assertExists()
        compose.onNodeWithText("On watch (1)").assertExists()
        compose.onNodeWithText("Needs re-sync (1)").assertExists()
        compose.onNodeWithText("Not sent (1)").assertExists()

        compose.onNodeWithTag("workouts_filter_on_watch").performClick()
        compose.onNodeWithText("Synced").assertExists()
        compose.onNodeWithText("Edited").assertDoesNotExist()
        compose.onNodeWithText("Draft").assertDoesNotExist()

        compose.onNodeWithTag("workouts_filter_changed").performClick()
        compose.onNodeWithText("Edited").assertExists()
        compose.onNodeWithText("Synced").assertDoesNotExist()
        compose.onNodeWithText("Draft").assertDoesNotExist()

        compose.onNodeWithTag("workouts_filter_not_sent").performClick()
        compose.onNodeWithText("Draft").assertExists()
        compose.onNodeWithText("Synced").assertDoesNotExist()
        compose.onNodeWithText("Edited").assertDoesNotExist()

        compose.onNodeWithTag("workouts_filter_all").performClick()
        compose.onNodeWithText("Synced").assertExists()
        compose.onNodeWithText("Edited").assertExists()
        compose.onNodeWithText("Draft").assertExists()
        controller.destroy()
    }

    @Test
    fun `quick sync sends and re-syncs directly from the library list`() {
        val workouts = WorkoutSyncRunner.workouts(context)
        val changed = workouts.save(null, "name: Tempo\n- 20m Z3 HR")
        workouts.send(changed)
        workouts.save(changed, "name: Tempo\n- 25m Z3 HR")
        workouts.save(null, "name: Easy\n- 30m")
        workouts.save(null, "name: Broken\n- 10m 250W")
        transport.puts.clear()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.onNodeWithText("Workouts").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("workout_send_broken").assertIsNotEnabled()
        compose.onNodeWithTag("workout_send_easy").assertIsEnabled().performClick()
        compose.waitForIdle()

        assertEquals(listOf("/runpro/workouts/easy"), transport.puts.map { it.first })
        compose.onNodeWithText("Sent Easy to watch. It will appear on the next sync.")
            .assertExists()
        compose.onNodeWithTag("workout_send_easy").assertDoesNotExist()
        compose.onNodeWithText("On watch (1)").assertExists()
        compose.onNodeWithText("Not sent (1)").assertExists()

        compose.onNodeWithTag("workout_send_tempo").assertIsEnabled().performClick()
        compose.waitForIdle()

        assertEquals(
            listOf("/runpro/workouts/easy", "/runpro/workouts/tempo"),
            transport.puts.map { it.first }
        )
        compose.onNodeWithText("Sent Tempo to watch. It will appear on the next sync.")
            .assertExists()
        compose.onNodeWithTag("workout_send_tempo").assertDoesNotExist()
        compose.onNodeWithText("On watch (2)").assertExists()
        compose.onNodeWithText("Needs re-sync (0)").assertExists()

        compose.onNodeWithTag("workouts_filter_changed").performClick()
        compose.onNodeWithText("No workouts match this filter.").assertExists()
        compose.onNodeWithText("Show all").performClick()
        compose.onNodeWithText("Tempo").assertExists()
        controller.destroy()
    }

    private fun awaitValidation() {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Checking workout…").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun editorText(): String = compose.onNodeWithTag("workout_editor").fetchSemanticsNode()
        .config[SemanticsProperties.EditableText].text

    private fun editorSelection(): TextRange =
        compose.onNodeWithTag("workout_editor").fetchSemanticsNode()
            .config[SemanticsProperties.TextSelectionRange]

    private fun share(text: String, subject: String? = null) = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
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

        override fun put(path: String, payload: ByteArray) {
            puts += path to payload
        }

        override fun delete(path: String) {
            if (path.endsWith("/never")) throw IOException("Delete failed")
            deletes += path
        }
    }
}
