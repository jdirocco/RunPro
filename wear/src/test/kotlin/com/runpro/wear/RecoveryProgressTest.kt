package com.runpro.wear

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecoveryEstimate
import com.runpro.core.recording.RecoveryMode
import com.runpro.wear.sync.WatchStorage
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** #250: while a long run is restored the screen explains the wait and shows real progress and time left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class RecoveryProgressTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @get:Rule val compose = createComposeRule()

    @Before
    fun setup() {
        clearRecoveryFiles(app)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
    }

    @Test
    fun `restoring shows the explanation, the progress ring, minutes left, and cancel`() {
        var cancelled = false
        show(
            RunRecoveryState(restoring = true, progress = 0.4f, remainingSeconds = 150),
            cancel = { cancelled = true }
        )
        compose.onNodeWithText("Interrupted run").assertIsDisplayed()
        compose.onNodeWithText(
            "Restoring your run. A long run can take a few minutes."
        ).assertIsDisplayed()
        compose.onNodeWithText("40% · about 3 min left").assertIsDisplayed()
        compose.onNodeWithTag("recovery-progress").assertRangeInfoEquals(
            ProgressBarRangeInfo(
                0.4f,
                0f..1f
            )
        )
        compose.onNodeWithTag("recovery-cancel").assertIsDisplayed().performClick()
        assertTrue(cancelled)
        compose.onNodeWithTag("recovery-resume").assertDoesNotExist()
    }

    @Test
    fun `the last minute is not counted as one`() {
        show(RunRecoveryState(restoring = true, progress = 0.97f, remainingSeconds = 30))
        compose.onNodeWithText("97% · less than a minute left").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "it-w192dp-h192dp")
    fun `the restore is explained in Italian`() {
        show(RunRecoveryState(restoring = true, progress = 0.1f, remainingSeconds = 130))
        compose.onNodeWithText("Corsa interrotta").assertIsDisplayed()
        compose.onNodeWithText(
            "Recupero della corsa. Una corsa lunga può richiedere qualche minuto."
        ).assertIsDisplayed()
        compose.onNodeWithText("10% · circa 3 min rimanenti").assertIsDisplayed()
        compose.onNodeWithText("Interrompi").assertIsDisplayed()
    }

    @Test
    fun `restore progress is published at most once per percent and never after the restore`() {
        interruptedRun()
        val journal = WatchStorage.journals(app).listFiles { file: File ->
            file.extension ==
                "journal"
        }!!.single()
        val recovery = WatchRunRecovery(app, Handler(Looper.getMainLooper()))
        recovery.check { _, _ -> }
        awaitRecovery("prompt ready") { recovery.state.value.pending }

        recovery.choose(RecoveryMode.RESUME_SAME_BOOT)
        assertEquals(
            RunRecoveryState(
                restoring = true,
                canResume = true,
                hasCandidate = true,
                progress = 0f,
                remainingSeconds = RecoveryEstimate.totalSeconds(journal.length())
            ),
            recovery.state.value
        )
        val started = recovery.state.value
        recovery.progress.restored(0.004f)
        assertSame(started, recovery.state.value)

        recovery.progress.restored(0.5f)
        val half = recovery.state.value
        assertEquals(0.5f, half.progress)
        recovery.progress.restored(0.505f)
        assertSame(half, recovery.state.value)

        recovery.restored()
        recovery.progress.restored(1f)
        assertEquals(RunRecoveryState(), recovery.state.value)
        recovery.close()
    }

    @Test
    fun `diagnostic timings separate prompt wait queue wait and worker execution`() {
        interruptedRun()
        val notes = mutableListOf<String>()
        val recovery = WatchRunRecovery(app, Handler(Looper.getMainLooper()), note = notes::add)
        recovery.check { _, _ -> }
        awaitRecovery("prompt ready") { recovery.state.value.pending }
        recovery.screenShown()
        recovery.screenShown() // Recomposition cannot duplicate the shown entry.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        val candidate = requireNotNull(recovery.choose(RecoveryMode.SAVE))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        recovery.restoreStarted(candidate)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        recovery.restored(journalSaved = true)
        assertEquals(1, notes.count { it.startsWith("recovery screen shown") })
        assertTrue(notes.single { it.startsWith("recovery choice=SAVE") }.endsWith("wait_ms=30000"))
        assertTrue(
            notes.single {
                it.startsWith("recovery restore started")
            }.endsWith("queue_ms=1000")
        )
        assertTrue(
            notes.single { it.startsWith("recovery restore completed") }
                .endsWith("duration_ms=2000 total_ms=3000 journal_saved=true")
        )
        recovery.close()
    }

    private fun show(state: RunRecoveryState, cancel: () -> Unit = {}) {
        compose.setContent { RecoveryScreen(state, resume = {}, save = {}, cancel = cancel) }
        compose.onNodeWithTag("run-recovery").assertIsDisplayed()
    }

    private fun interruptedRun() {
        val recovery = WatchRunRecovery(app, Handler(Looper.getMainLooper()))
        val now = Timestamp(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())
        recovery.createSession().use {
            it.handle(EngineInput.Prepare(now))
            it.handle(EngineInput.Start(now))
        }
        recovery.close()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
    }
}
