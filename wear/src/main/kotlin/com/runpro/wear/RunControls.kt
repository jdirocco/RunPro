package com.runpro.wear

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.theme.RunProTheme
import kotlin.math.abs

/**
 * Full-screen overlay for [RunControls], opened from any run page by swiping up from the bottom
 * and dismissed by Cancel, swiping down, tapping the top handle, or pressing Back. Beside the handle,
 * Keep screen on (left, #251) and Diagnostics (right) never move the wedges.
 */
@Composable
internal fun RunControlsOverlay(
    paused: Boolean,
    actions: SetupActions,
    askToStop: () -> Unit,
    nextStep: Boolean = false,
    alertsMuted: Boolean = false,
    keepScreenOn: Boolean = false,
    close: () -> Unit
) {
    val focus = remember { FocusRequester() }
    val closeLabel = stringResource(R.string.run_controls_close)
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("run-controls-overlay")
            .onRotaryScrollEvent { true }
            .focusRequester(focus)
            .focusable()
            .pointerInput(Unit) {
                var dragX = 0f
                var dragY = 0f
                detectDragGestures(
                    onDragStart = {
                        dragX = 0f
                        dragY = 0f
                    },
                    onDrag = { event, amount ->
                        event.consume()
                        dragX += amount.x
                        dragY += amount.y
                    },
                    onDragEnd = {
                        if (abs(dragY) > abs(dragX) && dragY >= SWIPE_DISTANCE.dp.toPx()) {
                            close()
                        }
                    }
                )
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ControlsHeader(
            closeLabel = closeLabel,
            close = close,
            keepScreenOn = keepScreenOn,
            toggleKeepScreenOn = actions.toggleKeepScreenOn,
            openDiagnostics = actions.openDiagnostics
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            RunControls(paused, actions, askToStop, nextStep, alertsMuted, close)
        }
    }
}

/**
 * Four fixed equal wedges: Pause/Resume top, Stop right, Lap bottom, Mute alerts left; Cancel in the centre.
 * While steps remain ([nextStep]), the lap wedge says **Next step**: a lap ends the step (ADR 0025).
 * Lap / Next step also closes the controls, returning to the data page they were opened from.
 */
@Composable
internal fun RunControls(
    paused: Boolean,
    actions: SetupActions,
    askToStop: () -> Unit,
    nextStep: Boolean = false,
    alertsMuted: Boolean = false,
    close: () -> Unit
) {
    val palette = RunProTheme.palette
    val colors = MaterialTheme.colorScheme
    val main = if (paused) {
        RadialAction(
            label = stringResource(R.string.run_resume),
            iconRes = R.drawable.ic_play,
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
            tag = "control-resume"
        ) { actions.command(ServiceCommand.RESUME) }
    } else {
        RadialAction(
            label = stringResource(R.string.run_pause),
            iconRes = R.drawable.ic_pause,
            containerColor = palette.warningContainer,
            contentColor = palette.onWarningContainer,
            tag = "control-pause"
        ) { actions.command(ServiceCommand.PAUSE) }
    }
    val stop = RadialAction(
        label = stringResource(R.string.run_stop),
        iconRes = R.drawable.ic_stop,
        containerColor = palette.dangerContainer,
        contentColor = palette.onDangerContainer,
        tag = "control-stop",
        onClick = askToStop
    )
    val lap = RadialAction(
        label = stringResource(if (nextStep) R.string.run_next_step else R.string.run_lap_button),
        iconRes = R.drawable.ic_lap,
        containerColor = colors.surfaceContainerHigh,
        contentColor = colors.onSurface,
        tag = "control-lap",
        enabled = !paused,
        maxLabelLines = 2
    ) { actions.command(ServiceCommand.LAP).also { close() } }
    val mute = RadialAction(
        label = stringResource(
            if (alertsMuted) R.string.run_unmute_alerts else R.string.run_mute_alerts
        ),
        iconRes = if (alertsMuted) R.drawable.ic_alerts_off else R.drawable.ic_alerts_on,
        containerColor = if (alertsMuted) palette.infoContainer else colors.surfaceContainerHigh,
        contentColor = if (alertsMuted) palette.onInfoContainer else colors.onSurface,
        tag = "control-mute-alerts",
        maxLabelLines = 2
    ) {
        actions.command(
            if (alertsMuted) ServiceCommand.UNMUTE_ALERTS else ServiceCommand.MUTE_ALERTS
        )
    }
    // The wedges never move: a paused run has no lap, so that wedge is dimmed and does nothing.
    RadialButtons(
        actions = listOf(main, stop, lap, mute),
        modifier = Modifier.fillMaxSize(),
        holeFraction = CONTROLS_HOLE,
        compactLabels = true
    ) {
        CancelControl(close)
    }
}

@Composable
private fun ControlsHeader(
    closeLabel: String,
    close: () -> Unit,
    keepScreenOn: Boolean,
    toggleKeepScreenOn: () -> Unit,
    openDiagnostics: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(CONTROLS_HEADER_HEIGHT.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(CLOSE_HANDLE_TARGET.dp, CONTROLS_HEADER_HEIGHT.dp)
                .clickable(role = Role.Button, onClick = close)
                .semantics { contentDescription = closeLabel }
                .testTag("close-controls"),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .width(CLOSE_HANDLE_WIDTH.dp)
                    .height(CLOSE_HANDLE_HEIGHT.dp)
                    .background(
                        RunProTheme.palette.labelMuted,
                        RoundedCornerShape(CLOSE_HANDLE_RADIUS.dp)
                    )
            )
        }
        KeepScreenOnDot(
            on = keepScreenOn,
            toggle = toggleKeepScreenOn,
            modifier = Modifier.offset(
                x = -DIAGNOSTICS_OFFSET.dp,
                y = DIAGNOSTICS_TOP_INSET.dp
            ).size(CONTROLS_HEADER_HEIGHT.dp)
        )
        DiagnosticsDot(
            open = openDiagnostics,
            modifier = Modifier.offset(
                x = DIAGNOSTICS_OFFSET.dp,
                y = DIAGNOSTICS_TOP_INSET.dp
            ).size(CONTROLS_HEADER_HEIGHT.dp)
        )
    }
}

@Composable
private fun CancelControl(close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .clip(CircleShape)
            .background(colors.surfaceContainer)
            .clickable(role = Role.Button, onClick = close)
            .testTag("control-cancel"),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(R.string.run_controls_cancel),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurface,
            maxLines = 1
        )
    }
}

/**
 * Keeps the screen awake for the rest of the run, or lets it sleep (#251). A display setting only: the tap
 * leaves the controls open so the new state shows, and never reaches the recording (R1, R2, R6).
 */
@Composable
private fun KeepScreenOnDot(on: Boolean, toggle: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val palette = RunProTheme.palette
    val label = stringResource(R.string.run_keep_screen_on)
    Box(
        modifier
            .clip(CircleShape)
            .background(if (on) palette.infoContainer else colors.surfaceContainer)
            .toggleable(value = on, role = Role.Switch, onValueChange = { toggle() })
            .semantics { contentDescription = label }
            .testTag("control-keep-screen-on"),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(R.drawable.ic_screen_on),
            contentDescription = null,
            colorFilter = ColorFilter.tint(
                if (on) palette.onInfoContainer else colors.onSurfaceVariant
            ),
            modifier = Modifier.size(DIAGNOSTICS_ICON_SIZE.dp)
        )
    }
}

/** The live sensor view stays one tap away during the run (#20); opening it never touches the recording. */
@Composable
private fun DiagnosticsDot(open: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val label = stringResource(R.string.diagnostics_title)
    Box(
        modifier
            .clip(CircleShape)
            .background(colors.surfaceContainer)
            .clickable(role = Role.Button, onClick = open)
            .semantics { contentDescription = label }
            .testTag("control-diagnostics"),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(R.drawable.ic_alert),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.onSurfaceVariant),
            modifier = Modifier.size(DIAGNOSTICS_ICON_SIZE.dp)
        )
    }
}

private const val CONTROLS_HOLE = 0.34f
private const val DIAGNOSTICS_ICON_SIZE = 22
private const val CONTROLS_HEADER_HEIGHT = 40
private const val CLOSE_HANDLE_TARGET = 48
private const val DIAGNOSTICS_OFFSET = 48
private const val DIAGNOSTICS_TOP_INSET = 8
private const val CLOSE_HANDLE_WIDTH = 20
private const val CLOSE_HANDLE_HEIGHT = 2
private const val CLOSE_HANDLE_RADIUS = 1
