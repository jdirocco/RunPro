@file:Suppress("TooManyFunctions", "MagicNumber", "UnusedPrivateMember")

package com.runpro.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.MaterialTheme
import com.runpro.core.model.Cadence
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Lap
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.Metric
import com.runpro.core.model.Pace
import com.runpro.core.model.Power
import com.runpro.core.model.Run
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import com.runpro.core.model.Speed
import com.runpro.core.model.Timestamp
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.AlertKind
import com.runpro.core.recording.CurrentValues
import com.runpro.core.recording.LapTotals
import com.runpro.core.recording.RunAlert
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.Totals
import com.runpro.wear.ambient.AmbientDisplay
import com.runpro.wear.ambient.AmbientRunScreen
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val WEAR_LARGE_ROUND = "id:wearos_large_round"
private const val WEAR_SMALL_ROUND = "id:wearos_small_round"
private const val DARK_BG = 0xFF000000L
private const val LIGHT_BG = 0xFFFFFFFFL

private fun previewRunState(phase: RunPhase = RunPhase.RUNNING): RunState {
    val start = Timestamp(0, 0)
    val totals = Totals(
        elapsed = 34.minutes + 18.seconds,
        timer = 34.minutes + 18.seconds,
        distance = Distance(7_420.0),
        averageHeartRate = HeartRate(156)
    )
    return RunState(
        phase = phase,
        run = Run(RunId("preview-run"), listOf(RunEvent.Started(start))),
        totals = totals,
        laps = listOf(
            LapTotals(
                Lap(0, start, start + 272.seconds, LapTrigger.DISTANCE),
                Totals(timer = 272.seconds, distance = Distance(1_000.0))
            ),
            LapTotals(Lap(1, start + 272.seconds), Totals(timer = 148.seconds))
        ),
        current = CurrentValues(
            heartRate = HeartRate(162),
            speed = Speed(1000.0 / 275.0),
            cadence = Cadence(176.0),
            power = Power(285)
        ),
        activeSources = mapOf(Metric.HEART_RATE to SourceId.ble("AA:BB:CC:DD:EE:FF")),
        workoutSettings = WorkoutSettings(
            runSettings = RunSettings(
                profile = UserProfile(maxHeartRate = 190, thresholdPace = Pace(270.0))
            )
        )
    )
}

@Composable
internal fun PreviewDataLayout(fields: List<DataField>, theme: DisplayTheme) {
    val state = previewRunState()
    RunProTheme(theme) {
        RunProScaffold {
            Column(
                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (fields.size <= DataScreens.MAX_FIELDS) {
                    DataPage(state, DataScreens(listOf(fields)))
                } else {
                    DataGrid(fields, state, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun PreviewHomeScreen(
    theme: DisplayTheme,
    setupPending: Boolean = false,
    pendingExports: Int = 0
) {
    RunProTheme(theme) {
        RunProScaffold {
            HomeScreen(
                setupPending = setupPending,
                actions = SetupActions({}, {}, {}, {}, {}),
                freeRun = {},
                openWorkouts = {},
                openSetup = {},
                pendingExports = pendingExports
            )
        }
    }
}

@Composable
internal fun PreviewLapProgressRing(theme: DisplayTheme) {
    val state = previewRunState()
    RunProTheme(theme) {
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

@Composable
internal fun PreviewPausedControls(theme: DisplayTheme) {
    val state = previewRunState(phase = RunPhase.PAUSED)
    RunProTheme(theme) {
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

@Composable
internal fun PreviewStopConfirmation(theme: DisplayTheme) {
    RunProTheme(theme) {
        RunProScaffold {
            ConfirmStopScreen(stop = {}, keepRunning = {})
        }
    }
}

@Composable
internal fun PreviewAlertOverlay(theme: DisplayTheme) {
    val alert = RunAlert(
        id = 1L,
        time = Timestamp(0, 0),
        kind = AlertKind.HR_HIGH,
        heartRate = HeartRate(184)
    )
    RunProTheme(theme) {
        AlertOverlayCard(
            alert = alert,
            units = com.runpro.core.model.DisplayUnits.METRIC,
            onDismiss = {}
        )
    }
}

@Composable
internal fun PreviewLapOverlay(theme: DisplayTheme) {
    val start = Timestamp(0, 0)
    val lap = LapTotals(
        Lap(2, start, start + 272.seconds, LapTrigger.DISTANCE),
        Totals(
            timer = 272.seconds,
            distance = Distance(1_000.0),
            minHeartRate = HeartRate(148),
            averageHeartRate = HeartRate(156)
        )
    )
    RunProTheme(theme) {
        LapSummaryOverlayCard(lap = lap, onDismiss = {})
    }
}

// --- 1-field layouts ---

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun OneFieldDarkPreview() = PreviewDataLayout(listOf(DataField.TIME), DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun OneFieldLightPreview() = PreviewDataLayout(listOf(DataField.TIME), DisplayTheme.LIGHT)

// --- 2-field layouts ---

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun TwoFieldDarkPreview() =
    PreviewDataLayout(listOf(DataField.TIME, DataField.DISTANCE), DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun TwoFieldLightPreview() =
    PreviewDataLayout(listOf(DataField.TIME, DataField.DISTANCE), DisplayTheme.LIGHT)

// --- 3-field layouts ---

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun ThreeFieldDarkPreview() = PreviewDataLayout(
    listOf(DataField.TIME, DataField.CURRENT_PACE, DataField.HEART_RATE),
    DisplayTheme.DARK
)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun ThreeFieldLightPreview() = PreviewDataLayout(
    listOf(DataField.TIME, DataField.CURRENT_PACE, DataField.HEART_RATE),
    DisplayTheme.LIGHT
)

// --- 4-field layouts ---

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun FourFieldDarkPreview() = PreviewDataLayout(
    listOf(DataField.TIME, DataField.DISTANCE, DataField.CURRENT_PACE, DataField.HEART_RATE),
    DisplayTheme.DARK
)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun FourFieldLightPreview() = PreviewDataLayout(
    listOf(DataField.TIME, DataField.DISTANCE, DataField.CURRENT_PACE, DataField.HEART_RATE),
    DisplayTheme.LIGHT
)

// --- 5-field layouts ---

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun FiveFieldDarkPreview() = PreviewDataLayout(
    listOf(
        DataField.TIME,
        DataField.DISTANCE,
        DataField.CURRENT_PACE,
        DataField.HEART_RATE,
        DataField.CADENCE
    ),
    DisplayTheme.DARK
)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun FiveFieldLightPreview() = PreviewDataLayout(
    listOf(
        DataField.TIME,
        DataField.DISTANCE,
        DataField.CURRENT_PACE,
        DataField.HEART_RATE,
        DataField.CADENCE
    ),
    DisplayTheme.LIGHT
)

// --- 6-field layouts ---

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun SixFieldDarkPreview() = PreviewDataLayout(
    listOf(
        DataField.TIME,
        DataField.DISTANCE,
        DataField.CURRENT_PACE,
        DataField.HEART_RATE,
        DataField.CADENCE,
        DataField.POWER
    ),
    DisplayTheme.DARK
)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun SixFieldLightPreview() = PreviewDataLayout(
    listOf(
        DataField.TIME,
        DataField.DISTANCE,
        DataField.CURRENT_PACE,
        DataField.HEART_RATE,
        DataField.CADENCE,
        DataField.POWER
    ),
    DisplayTheme.LIGHT
)

// --- Home screen ---

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun HomeDarkPreview() = PreviewHomeScreen(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun HomeLightPreview() = PreviewHomeScreen(DisplayTheme.LIGHT)

@Preview(
    device = WEAR_LARGE_ROUND,
    locale = "it",
    showBackground = true,
    backgroundColor = DARK_BG
)
@Composable
private fun HomeItalianDarkPreview() = PreviewHomeScreen(DisplayTheme.DARK)

@Preview(
    device = WEAR_SMALL_ROUND,
    locale = "it",
    showBackground = true,
    backgroundColor = DARK_BG
)
@Composable
private fun HomeSmallRoundSetupItalianPreview() =
    PreviewHomeScreen(DisplayTheme.DARK, setupPending = true)

// --- Critical states: Paused, Stop Confirmation, Alert Popup, Lap Popup, Ambient ---

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun PausedControlsDarkPreview() = PreviewPausedControls(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun PausedControlsLightPreview() = PreviewPausedControls(DisplayTheme.LIGHT)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun StopConfirmationDarkPreview() = PreviewStopConfirmation(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun StopConfirmationLightPreview() = PreviewStopConfirmation(DisplayTheme.LIGHT)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun AlertPopupDarkPreview() = PreviewAlertOverlay(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun AlertPopupLightPreview() = PreviewAlertOverlay(DisplayTheme.LIGHT)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun LapPopupDarkPreview() = PreviewLapOverlay(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun LapPopupLightPreview() = PreviewLapOverlay(DisplayTheme.LIGHT)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun LapProgressRingDarkPreview() = PreviewLapProgressRing(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = LIGHT_BG)
@Composable
private fun LapProgressRingLightPreview() = PreviewLapProgressRing(DisplayTheme.LIGHT)

@Preview(device = WEAR_SMALL_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun LapProgressRingSmallRoundPreview() = PreviewLapProgressRing(DisplayTheme.DARK)

@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun AmbientRunDarkPreview() = AmbientRunScreen(previewRunState(), AmbientDisplay())

/** #252: the free run keeps the full-size type on the smallest round screen. */
@Preview(device = WEAR_SMALL_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun AmbientRunSmallRoundPreview() = AmbientRunScreen(previewRunState(), AmbientDisplay())

/** #252: a workout step shrinks the type so the step and its target fit too. */
@Preview(device = WEAR_LARGE_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun AmbientWorkoutPreview() = AmbientRunScreen(previewWorkoutRun(), AmbientDisplay())

@Preview(device = WEAR_SMALL_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun AmbientWorkoutSmallRoundPreview() =
    AmbientRunScreen(previewWorkoutRun(), AmbientDisplay())

/** #213: the stopped run's dimmed summary keeps its averages. */
@Preview(device = WEAR_SMALL_ROUND, showBackground = true, backgroundColor = DARK_BG)
@Composable
private fun AmbientSummaryPreview() =
    AmbientRunScreen(previewRunState(RunPhase.STOPPED), AmbientDisplay())
