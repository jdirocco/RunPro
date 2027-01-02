package com.runpro.wear

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performRotaryScrollInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceUnit
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Lap
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.Run
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.StopReason
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.LapTotals
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.Totals
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.exercise.Readiness
import com.runpro.core.recording.service.BatteryUse
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme
import kotlin.math.hypot
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies that fixed Wear OS screens stay strictly inside the circular display (#300)
 * on both 192 dp (small round watch) and 225 dp (Galaxy Watch 5 Pro) in Italian.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-w192dp-h192dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoundDisplayLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `confirm stop screen fits inside 192dp round screen in Italian`() {
        assertConfirmStopFits(192.dp)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `confirm stop screen fits inside 225dp round screen in Italian`() {
        assertConfirmStopFits(225.dp)
    }

    @Test
    fun `save or discard 2-wedge screen fits inside 192dp round screen in Italian`() {
        assertSaveOrDiscardFits(192.dp, withCalibrate = false)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `save or discard 2-wedge screen fits inside 225dp round screen in Italian`() {
        assertSaveOrDiscardFits(225.dp, withCalibrate = false)
    }

    @Test
    fun `save or discard 3-wedge indoor screen fits inside 192dp round screen in Italian`() {
        assertSaveOrDiscardFits(192.dp, withCalibrate = true)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `save or discard 3-wedge indoor screen fits inside 225dp round screen in Italian`() {
        assertSaveOrDiscardFits(225.dp, withCalibrate = true)
    }

    @Test
    fun `confirm discard screen fits inside 192dp round screen in Italian`() {
        assertConfirmDiscardFits(192.dp)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `confirm discard screen fits inside 225dp round screen in Italian`() {
        assertConfirmDiscardFits(225.dp)
    }

    @Test
    fun `minimal summary screen fits inside 192dp round screen in Italian`() {
        assertSummaryFits(192.dp, busiest = false)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `minimal summary screen fits inside 225dp round screen in Italian`() {
        assertSummaryFits(225.dp, busiest = false)
    }

    @Test
    fun `busiest summary screen fits inside 192dp round screen in Italian`() {
        assertSummaryFits(192.dp, busiest = true)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `busiest summary screen fits inside 225dp round screen in Italian`() {
        assertSummaryFits(225.dp, busiest = true)
    }

    @Test
    fun `calibrate run screen with warning fits inside 192dp round screen in Italian`() {
        assertCalibrateRunFits(192.dp)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `calibrate run screen with warning fits inside 225dp round screen in Italian`() {
        assertCalibrateRunFits(225.dp)
    }

    @Test
    fun `recovery pending screen fits inside 192dp round screen in Italian`() {
        assertRecoveryFits(192.dp)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `recovery pending screen fits inside 225dp round screen in Italian`() {
        assertRecoveryFits(225.dp)
    }

    @Test
    fun `warm-up screen fits inside 192dp round screen in Italian`() {
        assertWarmUpFits(192.dp, checkNoOverflow = false)
    }

    @Test
    @Config(qualifiers = "it-w225dp-h225dp")
    fun `warm-up screen fits inside 225dp round screen in Italian`() {
        assertWarmUpFits(225.dp, checkNoOverflow = true)
    }

    private fun assertWarmUpFits(screenSide: Dp, checkNoOverflow: Boolean) {
        compose.setContent {
            RunProTheme {
                RunProScaffold {
                    WarmUpScreen(
                        status = ExerciseStatus(
                            gps = Readiness.READY,
                            heartRate = Readiness.READY
                        ),
                        state = RunState(phase = RunPhase.PREPARING),
                        actions = SetupActions({}, {}, {}, {}, {})
                    )
                }
            }
        }
        assertTagInCircle("warmup-back", screenSide)
        assertTagInCircle("warmup-diagnostics", screenSide)
        if (checkNoOverflow) {
            assertTextHasNoOverflow("Indietro")
        }
    }

    private fun assertConfirmStopFits(screenSide: Dp) {
        compose.setContent {
            RunProTheme {
                RunProScaffold {
                    ConfirmStopScreen(stop = {}, keepRunning = {})
                }
            }
        }
        assertTextInCircle("Fermare la corsa?", screenSide)
        assertTagInCircle("confirm-keep-running", screenSide)
        assertTagInCircle("confirm-stop-save", screenSide)
    }

    private fun assertSaveOrDiscardFits(screenSide: Dp, withCalibrate: Boolean) {
        compose.setContent {
            RunProTheme {
                RunProScaffold {
                    SaveOrDiscardScreen(
                        state = stoppedRun(
                            meters = if (withCalibrate) 5_000.0 else 0.0,
                            mode = RunMode.INDOOR
                        ),
                        save = {},
                        discard = {},
                        calibrate = if (withCalibrate) ({}) else null
                    )
                }
            }
        }
        assertTextInCircle("Salvare questa corsa?", screenSide)
        assertTagInCircle("notice", screenSide)
        assertTagInCircle("stop-save", screenSide)
        assertTagInCircle("stop-discard", screenSide)
        if (withCalibrate) {
            assertTagInCircle("stop-calibrate", screenSide)
            assertTextInCircle("Calibra e salva", screenSide)
            assertTextHasNoOverflow("Calibra e salva")
        }
    }

    private fun assertConfirmDiscardFits(screenSide: Dp) {
        compose.setContent {
            RunProTheme {
                RunProScaffold {
                    ConfirmDiscardScreen(keep = {}, discard = {})
                }
            }
        }
        assertTextInCircle("Scartare la corsa definitivamente?", screenSide)
        assertTagInCircle("confirm-discard-keep", screenSide)
        assertTagInCircle("confirm-discard-delete", screenSide)
    }

    private fun assertSummaryFits(screenSide: Dp, busiest: Boolean) {
        val state = if (busiest) {
            stoppedRun(
                meters = 8_600.0,
                mode = RunMode.INDOOR,
                reason = StopReason.LOW_BATTERY,
                withLaps = true
            )
        } else {
            stoppedRun(meters = 0.0, mode = RunMode.INDOOR)
        }
        val battery = if (busiest) {
            BatteryUse(startPercent = 94, percent = 82, measured = 50.minutes, charged = false)
        } else {
            null
        }
        val notice = if (busiest) "Calibrazione GPS suggerita: ×1.020" else null
        compose.setContent {
            RunProTheme {
                RunProScaffold {
                    SummaryScreen(state = state, battery = battery, done = {}, notice = notice)
                }
            }
        }
        assertTextInCircle("Corsa finita", screenSide)
        assertTagInCircle("summary-done", screenSide)
        assertTextInCircle("Fatto", screenSide)
        assertTextHasNoOverflow("Fatto")
    }

    private fun assertCalibrateRunFits(screenSide: Dp) {
        compose.setContent {
            RunProTheme {
                RunProScaffold {
                    CalibrateRunScreen(
                        recorded = Distance(5_000.0),
                        unit = DistanceUnit.KILOMETER,
                        save = {},
                        cancel = {}
                    )
                }
            }
        }
        compose.onNodeWithTag("calibrate-run").performRotaryScrollInput {
            rotateToScrollVertically(24f * 150)
        }
        assertTextInCircle("Distanza del tapis roulant", screenSide)
        assertTagInCircle("calibrate-warning", screenSide)
        assertTextInCircle("Annulla", screenSide)
        assertTagInCircle("calibrate-save", screenSide)
    }

    private fun assertRecoveryFits(screenSide: Dp) {
        compose.setContent {
            RecoveryScreen(
                state = RunRecoveryState(pending = true, canResume = true),
                resume = {},
                save = {}
            )
        }
        assertTextInCircle("Corsa interrotta", screenSide)
        assertTagInCircle("recovery-resume", screenSide)
        assertTagInCircle("recovery-save", screenSide)
        assertTagInCircle("recovery-discard", screenSide)
    }

    private fun assertTextInCircle(text: String, screenSide: Dp) {
        val rect = compose.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertInCircle(text, rect, screenSide)
    }

    private fun assertTextHasNoOverflow(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("Missing text layout for $text", layouts.isNotEmpty())
        assertTrue("$text is truncated", layouts.none { it.hasVisualOverflow })
    }

    private fun assertTagInCircle(tag: String, screenSide: Dp) {
        val rect = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertInCircle(tag, rect, screenSide)
    }

    private fun assertInCircle(label: String, rect: DpRect, screenSide: Dp) {
        assertTrue("$label left clipped: $rect", rect.left >= 0.dp)
        assertTrue("$label top clipped: $rect", rect.top >= 0.dp)
        assertTrue("$label right clipped: $rect (screen=$screenSide)", rect.right <= screenSide)
        assertTrue("$label bottom clipped: $rect (screen=$screenSide)", rect.bottom <= screenSide)
        val radius = screenSide.value / 2f
        val corners = listOf(
            rect.left.value to rect.top.value,
            rect.right.value to rect.top.value,
            rect.left.value to rect.bottom.value,
            rect.right.value to rect.bottom.value
        )
        corners.forEach { (x, y) ->
            val distance = hypot(x - radius, y - radius)
            assertTrue(
                "$label corner ($x, $y) outside round screen (dist=$distance, r=$radius): $rect",
                distance <= radius
            )
        }
    }

    private fun stoppedRun(
        meters: Double,
        mode: RunMode,
        reason: StopReason = StopReason.USER,
        withLaps: Boolean = false
    ): RunState {
        val time = Timestamp(0, 0)
        val totals = Totals(
            elapsed = 3_009.seconds,
            timer = 3_009.seconds,
            distance = Distance(meters),
            averageHeartRate = HeartRate(148)
        )
        val laps = if (withLaps) {
            listOf(
                LapTotals(Lap(0, time, time, LapTrigger.DISTANCE), totals),
                LapTotals(Lap(1, time, time, LapTrigger.DISTANCE), totals)
            )
        } else {
            emptyList()
        }
        return RunState(
            phase = RunPhase.STOPPED,
            run = Run(
                RunId("round-test"),
                listOf(RunEvent.Started(time), RunEvent.Stopped(time, reason))
            ),
            totals = totals,
            laps = laps,
            workoutSettings = WorkoutSettings(runSettings = RunSettings(runMode = mode)),
            journalSaved = true
        )
    }
}
