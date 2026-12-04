package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.Distance
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.ExpandedStep
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.Totals
import com.runpro.core.recording.WorkoutProgress
import com.runpro.wear.ambient.AmbientDisplay
import com.runpro.wear.ambient.AmbientRunScreen
import com.runpro.wear.theme.RunProDarkPalette
import com.runpro.wear.theme.RunProLightPalette
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w192dp-h192dp")
class LapProgressRingTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `timed workout step shows progress ring on workout page and data pages`() {
        val state = workoutState(
            intensity = StepIntensity.ACTIVE,
            end = StepEnd.Time(TIME_STEP_SECONDS),
            remainingTime = TIME_REMAINING_SECONDS.seconds
        )
        compose.setContent {
            RunProTheme(DisplayTheme.DARK) {
                RunProScaffold {
                    RunScreen(
                        state = state,
                        actions = SetupActions({}, {}, {}, {}, {}),
                        screens = DataScreens(listOf(listOf(DataField.TIME))),
                        askToStop = {}
                    )
                }
            }
        }
        compose.onNodeWithTag("workout-page").assertIsDisplayed()
        compose.onNodeWithTag(LAP_RING_TAG)
            .assertIsDisplayed()
            .assertRangeInfoEquals(ProgressBarRangeInfo(QUARTER_PROGRESS, 0f..1f))

        compose.onNodeWithTag("next-page").performClick()
        compose.onNodeWithTag("data-value-TIME").assertIsDisplayed()
        compose.onNodeWithTag(LAP_RING_TAG)
            .assertIsDisplayed()
            .assertRangeInfoEquals(ProgressBarRangeInfo(QUARTER_PROGRESS, 0f..1f))

        assertEquals(
            RunProDarkPalette.intensityColor(StepIntensity.ACTIVE),
            lapRingColor(state, RunProDarkPalette)
        )
        assertEquals(
            RunProLightPalette.intensityColor(StepIntensity.ACTIVE),
            lapRingColor(state, RunProLightPalette)
        )
    }

    @Test
    fun `distance workout step displays progress ring with remaining distance fraction`() {
        val state = workoutState(
            intensity = StepIntensity.WARMUP,
            end = StepEnd.Distance(DISTANCE_STEP_METERS),
            remainingMeters = DISTANCE_REMAINING_METERS
        )
        compose.setContent {
            RunProTheme(DisplayTheme.LIGHT) {
                RunProScaffold {
                    RunScreen(
                        state = state,
                        actions = SetupActions({}, {}, {}, {}, {}),
                        screens = DataScreens.DEFAULT,
                        askToStop = {}
                    )
                }
            }
        }
        compose.onNodeWithTag(LAP_RING_TAG)
            .assertIsDisplayed()
            .assertRangeInfoEquals(ProgressBarRangeInfo(THREE_QUARTERS_PROGRESS, 0f..1f))
        assertEquals(
            RunProLightPalette.intensityColor(StepIntensity.WARMUP),
            lapRingColor(state, RunProLightPalette)
        )
    }

    @Test
    fun `free run auto lap shows ring in dark and light themes while five fields fit on 192dp`() {
        val state = RunState(
            phase = RunPhase.RUNNING,
            workoutSettings = WorkoutSettings(autoLapMeters = AUTO_LAP_METERS),
            totals = Totals(
                timer = TIMER_SECONDS.seconds,
                distance = Distance(AUTO_LAP_COVERED_METERS)
            )
        )
        val fiveFields = DataScreens(
            listOf(
                listOf(
                    DataField.TIME,
                    DataField.DISTANCE,
                    DataField.CURRENT_PACE,
                    DataField.HEART_RATE,
                    DataField.CADENCE
                )
            )
        )
        var theme by mutableStateOf(DisplayTheme.DARK)
        compose.setContent {
            RunProTheme(theme) {
                RunProScaffold {
                    RunScreen(
                        state = state,
                        actions = SetupActions({}, {}, {}, {}, {}),
                        screens = fiveFields,
                        askToStop = {}
                    )
                }
            }
        }
        DisplayTheme.entries.forEach { current ->
            theme = current
            compose.onNodeWithTag(LAP_RING_TAG)
                .assertIsDisplayed()
                .assertRangeInfoEquals(ProgressBarRangeInfo(HALF_PROGRESS, 0f..1f))
            listOf(
                "Time",
                "Distance · km",
                "Pace · min/km",
                "HR · bpm",
                "Cadence · spm",
                "1 / 1"
            ).forEach { label ->
                compose.onNodeWithText(label).assertIsDisplayed()
            }
        }
        assertEquals(RunProDarkPalette.info, lapRingColor(state, RunProDarkPalette))
        assertEquals(RunProLightPalette.info, lapRingColor(state, RunProLightPalette))
    }

    @Test
    fun `open lap step, completed workout, and free run without auto lap hide the ring`() {
        var state by mutableStateOf(
            workoutState(intensity = StepIntensity.COOLDOWN, end = StepEnd.Lap)
        )
        compose.setContent {
            RunProTheme(DisplayTheme.DARK) {
                RunProScaffold {
                    RunScreen(
                        state = state,
                        actions = SetupActions({}, {}, {}, {}, {}),
                        screens = DataScreens.DEFAULT,
                        askToStop = {}
                    )
                }
            }
        }
        compose.onNodeWithTag(LAP_RING_TAG).assertDoesNotExist()

        state = workoutState(
            intensity = StepIntensity.ACTIVE,
            end = StepEnd.Time(TIME_STEP_SECONDS),
            remainingTime = Duration.ZERO,
            completed = true
        )
        compose.onNodeWithTag(LAP_RING_TAG).assertDoesNotExist()

        state = RunState(
            phase = RunPhase.RUNNING,
            workoutSettings = WorkoutSettings(autoLapMeters = null),
            totals = Totals(distance = Distance(AUTO_LAP_COVERED_METERS))
        )
        compose.onNodeWithTag(LAP_RING_TAG).assertDoesNotExist()
    }

    @Test
    fun `ring renders active arc and tinted track pixels on workout and data pages`() {
        val state = workoutState(
            intensity = StepIntensity.ACTIVE,
            end = StepEnd.Time(TIME_STEP_SECONDS),
            remainingTime = (TIME_STEP_SECONDS / 2).seconds
        )
        compose.setContent {
            RunProTheme(DisplayTheme.DARK) {
                RunProScaffold {
                    RunScreen(
                        state = state,
                        actions = SetupActions({}, {}, {}, {}, {}),
                        screens = DataScreens(listOf(listOf(DataField.TIME))),
                        askToStop = {}
                    )
                }
            }
        }
        val expected = lapRingColor(state, RunProDarkPalette)
        assertRingPixels(expected)

        compose.onNodeWithTag("next-page").performClick()
        compose.onNodeWithTag("data-value-TIME").assertIsDisplayed()
        assertRingPixels(expected)
    }

    private fun assertRingPixels(expected: Color) {
        val map = compose.onNodeWithTag(LAP_RING_TAG).captureToImage().toPixelMap()
        val midInset = with(compose.density) { (LAP_RING_EDGE + LAP_RING_STROKE / 2).toPx() }
        val midY = map.height / 2
        val activePixel = map[(map.width - midInset).roundToInt(), midY]
        val trackPixel = map[midInset.roundToInt(), midY]
        assertTrue(
            "3 o'clock active arc pixel $activePixel should match $expected",
            abs(activePixel.red - expected.red) < COLOR_TOLERANCE &&
                abs(activePixel.green - expected.green) < COLOR_TOLERANCE &&
                abs(activePixel.blue - expected.blue) < COLOR_TOLERANCE
        )
        assertTrue(
            "9 o'clock remaining track pixel $trackPixel should be visibly tinted over black",
            trackPixel.red > MIN_TRACK_CHANNEL
        )
    }

    @Test
    fun `ambient run screen does not render lap progress ring`() {
        val state = RunState(
            phase = RunPhase.RUNNING,
            workoutSettings = WorkoutSettings(autoLapMeters = AUTO_LAP_METERS),
            totals = Totals(
                timer = TIMER_SECONDS.seconds,
                distance = Distance(AUTO_LAP_COVERED_METERS)
            )
        )
        compose.setContent {
            AmbientRunScreen(state, AmbientDisplay())
        }
        compose.onNodeWithTag(LAP_RING_TAG).assertDoesNotExist()
    }

    private fun workoutState(
        intensity: StepIntensity,
        end: StepEnd,
        remainingTime: Duration? = null,
        remainingMeters: Double? = null,
        completed: Boolean = false
    ) = RunState(
        phase = RunPhase.RUNNING,
        workout = WorkoutProgress(
            workoutName = "Workout",
            step = ExpandedStep(0, WorkoutStep(intensity = intensity, end = end), 0),
            stepCount = 1,
            remainingTime = remainingTime,
            remainingMeters = remainingMeters,
            completed = completed
        )
    )

    private companion object {
        const val TIME_STEP_SECONDS = 240
        const val TIME_REMAINING_SECONDS = 180
        const val QUARTER_PROGRESS = 0.25f
        const val DISTANCE_STEP_METERS = 400.0
        const val DISTANCE_REMAINING_METERS = 100.0
        const val THREE_QUARTERS_PROGRESS = 0.75f
        const val AUTO_LAP_METERS = 1000.0
        const val AUTO_LAP_COVERED_METERS = 500.0
        const val HALF_PROGRESS = 0.5f
        const val TIMER_SECONDS = 120
        const val COLOR_TOLERANCE = 0.05f
        const val MIN_TRACK_CHANNEL = 0.1f
    }
}
