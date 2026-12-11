package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ProgressIndicatorDefaults
import androidx.wear.compose.material3.Text
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme
import kotlin.math.sqrt

/**
 * Home, or one of its lists: the workout library and a workout preview (#153), and the setup checks
 * (permissions, battery). **Free run** and a workout's **Start** both get ready for the run; the choice is
 * saved with the workout settings that the service copies into the run at the start.
 */
@Composable
internal fun HomeHost(setup: SetupState, actions: SetupActions) {
    var page by rememberSaveable { mutableStateOf(HomePage.HOME) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    val canStart = setup.readiness.canStart
    // Without the foreground permissions nothing else works: the checks are the whole screen until granted.
    val shown = if (canStart) page else HomePage.SETUP
    if (shown != HomePage.HOME && canStart) {
        BackHandler { page = if (page == HomePage.PREVIEW) HomePage.WORKOUTS else HomePage.HOME }
    }
    val getReady = { workout: StructuredWorkout? ->
        actions.configureWorkout(
            setup.workoutSettings.copy(workout = null, structuredWorkout = workout)
        )
        actions.command(ServiceCommand.PREPARE)
    }
    when (shown) {
        HomePage.HOME -> HomeScreen(
            setupPending = setupPending(setup),
            actions = actions,
            freeRun = { getReady(null) },
            openWorkouts = { page = HomePage.WORKOUTS },
            openSetup = { page = HomePage.SETUP },
            pendingExports = setup.pendingExports
        )

        HomePage.WORKOUTS -> {
            LaunchedEffect(Unit) { actions.refreshWorkouts() }
            WorkoutListScreen(
                setup,
                actions,
                open = {
                    previewId = it.id
                    page = HomePage.PREVIEW
                },
                back = { page = HomePage.HOME }
            )
        }

        HomePage.PREVIEW -> WorkoutPreviewPage(
            setup,
            previewId,
            start = getReady,
            delete = actions.deleteWorkout,
            back = { page = HomePage.WORKOUTS }
        )

        HomePage.SETUP -> ListScreen(back = if (canStart) ({ page = HomePage.HOME }) else null) {
            item {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            permissionItems(setup, actions)
            batteryItems(setup.advice, actions)
        }
    }
}

private enum class HomePage { HOME, WORKOUTS, PREVIEW, SETUP }

/** The preview of library workout [id]; a workout deleted meanwhile goes [back] to the list. */
@Composable
private fun WorkoutPreviewPage(
    setup: SetupState,
    id: String?,
    start: (StructuredWorkout) -> Unit,
    delete: (String) -> Unit,
    back: () -> Unit
) {
    val workout = setup.library.workouts.firstOrNull { it.id == id }
    if (workout == null) {
        LaunchedEffect(id) { back() }
        return
    }
    WorkoutPreviewScreen(
        workout,
        setup.workoutSettings.runSettings,
        start = { start(workout) },
        delete = {
            delete(workout.id)
            back()
        },
        back = back
    )
}

internal fun setupPending(setup: SetupState): Boolean = setup.advice.isNotEmpty() ||
    setup.readiness.missingForeground.isNotEmpty() ||
    (setup.readiness.canAskBackgroundLocation && !setup.backgroundLocationSkipped)

/**
 * Home: one circle with four wedges (Workouts, Sensors, History, Settings) around the Free run button in the
 * centre. Nothing scrolls; a small warning dot sits on the upper-right separator while any setup check is open.
 * When one or more stopped runs are still finalizing their FIT export (#244), a compact non-blocking status
 * pill sits cleanly inside the top arc and taps through to History.
 */
@Composable
internal fun HomeScreen(
    setupPending: Boolean,
    actions: SetupActions,
    freeRun: () -> Unit,
    openWorkouts: () -> Unit,
    openSetup: () -> Unit,
    pendingExports: Int = 0
) {
    if (pendingExports > 0) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().testTag("home"),
            contentAlignment = Alignment.TopCenter
        ) {
            val screenSide = if (maxWidth < maxHeight) maxWidth else maxHeight
            val pillMaxWidth = roundChordWidth(
                screenSide = screenSide,
                topInset = FINALIZING_TOP_INSET.dp
            )
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                HomeFinalizingPill(
                    count = pendingExports,
                    maxWidth = pillMaxWidth,
                    onClick = actions.openHistory,
                    modifier = Modifier.padding(top = FINALIZING_TOP_INSET.dp)
                )
                HomeRadialWheel(
                    setupPending = setupPending,
                    actions = actions,
                    freeRun = freeRun,
                    openWorkouts = openWorkouts,
                    openSetup = openSetup,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }
        }
    } else {
        HomeRadialWheel(
            setupPending = setupPending,
            actions = actions,
            freeRun = freeRun,
            openWorkouts = openWorkouts,
            openSetup = openSetup,
            modifier = Modifier.fillMaxSize().testTag("home")
        )
    }
}

@Composable
private fun HomeRadialWheel(
    setupPending: Boolean,
    actions: SetupActions,
    freeRun: () -> Unit,
    openWorkouts: () -> Unit,
    openSetup: () -> Unit,
    modifier: Modifier = Modifier
) {
    val wedge = MaterialTheme.colorScheme.surfaceContainerHigh
    val onWedge = MaterialTheme.colorScheme.onSurface
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val side = (if (maxWidth < maxHeight) maxWidth else maxHeight) - RunProSpacing.xs * 2
        RadialButtons(
            actions = listOf(
                RadialAction(
                    stringResource(R.string.home_workout),
                    R.drawable.ic_workout,
                    wedge,
                    onWedge,
                    "home-workout",
                    onClick = openWorkouts
                ),
                RadialAction(
                    stringResource(R.string.sensors_open),
                    R.drawable.ic_strap,
                    wedge,
                    onWedge,
                    "home-sensors",
                    onClick = actions.openSensors
                ),
                RadialAction(
                    stringResource(R.string.history_title),
                    R.drawable.ic_history,
                    wedge,
                    onWedge,
                    "home-history",
                    onClick = actions.openHistory
                ),
                RadialAction(
                    stringResource(R.string.settings_title),
                    R.drawable.ic_settings,
                    wedge,
                    onWedge,
                    "home-settings",
                    onClick = actions.openSettings
                )
            ),
            modifier = Modifier.fillMaxSize().padding(RunProSpacing.xs),
            holeFraction = HOME_HOLE,
            compactLabels = true
        ) {
            StartButton(freeRun)
        }
        if (setupPending) {
            val alertRadius = (side / 2f - (ALERT_SIZE / 2f).dp - RunProSpacing.xs)
                .coerceAtLeast(0.dp)
            val alertOffset = alertRadius * DIAGONAL_COMPONENT
            SetupDot(
                openSetup,
                Modifier.align(Alignment.Center).offset(x = alertOffset, y = -alertOffset)
            )
        }
    }
}

/** Non-blocking Home pill shown while stopped runs are still exporting their FIT files (#244). */
@Composable
private fun HomeFinalizingPill(
    count: Int,
    maxWidth: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = RunProTheme.palette
    val label = pluralStringResource(R.plurals.home_finalizing, count, count)
    val description = pluralStringResource(R.plurals.home_finalizing_description, count, count)
    Row(
        modifier = modifier
            .widthIn(max = maxWidth)
            .clip(CircleShape)
            .background(palette.infoContainer)
            .border(RunProSpacing.hairline, palette.info, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = FINALIZING_H_PAD.dp, vertical = FINALIZING_V_PAD.dp)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .testTag("home-finalizing"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RunProSpacing.xs)
    ) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(FINALIZING_SPINNER_SIZE.dp)
                .testTag("home-finalizing-progress"),
            colors = ProgressIndicatorDefaults.colors(
                indicatorColor = palette.info,
                trackColor = palette.info.copy(alpha = SPINNER_TRACK_ALPHA)
            ),
            strokeWidth = FINALIZING_SPINNER_STROKE.dp
        )
        BasicText(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = palette.onInfoContainer,
                textAlign = TextAlign.Center,
                letterSpacing = 0.sp,
                lineHeight = TextUnit.Unspecified
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(
                minFontSize = FINALIZING_MIN_FONT_SP.sp,
                maxFontSize = FINALIZING_MAX_FONT_SP.sp,
                stepSize = START_FONT_STEP_SP.sp
            )
        )
    }
}

/** Maximum chord width at [topInset] below the top of a round screen of diameter [screenSide]. */
private fun roundChordWidth(screenSide: Dp, topInset: Dp): Dp {
    val radius = screenSide.value / 2f
    val dy = (radius - topInset.value).coerceAtLeast(0f)
    val chord = 2f * sqrt((radius * radius - dy * dy).coerceAtLeast(0f))
    return (chord - FINALIZING_CHORD_MARGIN).coerceAtLeast(0f).dp
}

@Composable
private fun SetupDot(open: () -> Unit, modifier: Modifier) {
    val palette = RunProTheme.palette
    val label = stringResource(R.string.home_setup)
    Box(
        modifier
            .size(ALERT_SIZE.dp)
            .clip(CircleShape)
            .background(palette.warningContainer)
            .clickable(role = Role.Button, onClick = open)
            .semantics { contentDescription = label }
            .testTag("home-setup"),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(R.drawable.ic_alert),
            contentDescription = null,
            colorFilter = ColorFilter.tint(palette.onWarningContainer),
            modifier = Modifier.size(ALERT_ICON_SIZE.dp)
        )
    }
}

/** The centre of Home: a free run, the action that matters most, as large as the hole allows. */
@Composable
private fun StartButton(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .clip(CircleShape)
            .background(colors.primary)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = RunProSpacing.xs)
            .testTag("home-start"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(R.drawable.ic_play),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.onPrimary),
            modifier = Modifier.size(START_ICON_SIZE.dp)
        )
        BasicText(
            text = stringResource(R.string.workout_free),
            style = MaterialTheme.typography.labelMedium.copy(
                color = colors.onPrimary,
                textAlign = TextAlign.Center,
                lineHeight = TextUnit.Unspecified
            ),
            maxLines = START_LABEL_MAX_LINES,
            autoSize = TextAutoSize.StepBased(
                minFontSize = START_MIN_FONT_SP.sp,
                maxFontSize = START_MAX_FONT_SP.sp,
                stepSize = START_FONT_STEP_SP.sp
            )
        )
    }
}

internal const val HOME_HOLE = 0.36f
private const val START_ICON_SIZE = 22
private const val START_LABEL_MAX_LINES = 2
private const val START_MIN_FONT_SP = 9f
private const val START_MAX_FONT_SP = 12f
private const val START_FONT_STEP_SP = 0.5f
private const val ALERT_SIZE = 28
private const val ALERT_ICON_SIZE = 18
private const val DIAGONAL_COMPONENT = 0.70710677f
private const val FINALIZING_TOP_INSET = 10
private const val FINALIZING_CHORD_MARGIN = 6f
private const val FINALIZING_H_PAD = 8
private const val FINALIZING_V_PAD = 2
private const val FINALIZING_SPINNER_SIZE = 10
private const val FINALIZING_SPINNER_STROKE = 1.5f
private const val FINALIZING_MIN_FONT_SP = 7f
private const val FINALIZING_MAX_FONT_SP = 10f
private const val SPINNER_TRACK_ALPHA = 0.25f
