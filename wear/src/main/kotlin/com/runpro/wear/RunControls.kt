package com.runpro.wear

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.StopReason
import com.runpro.core.recording.ResourceState
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExercisePhase
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.exercise.Readiness
import com.runpro.core.recording.service.BatteryUse
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme

/**
 * One circle in three equal wedges: Pause or Resume on top, Stop bottom right, Lap bottom left. While steps of
 * a structured workout remain ([nextStep]) the lap wedge says **Next step**: a lap ends the step (ADR 0025).
 */
@Composable
internal fun RunControls(
    paused: Boolean,
    actions: SetupActions,
    askToStop: () -> Unit,
    nextStep: Boolean = false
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
        enabled = !paused
    ) { actions.command(ServiceCommand.LAP) }
    // The wedges never move: a paused run has no lap, so that wedge is dimmed and does nothing.
    RadialButtons(
        actions = listOf(main, stop, lap),
        modifier = Modifier.fillMaxSize().padding(RunProSpacing.xs),
        holeFraction = CONTROLS_HOLE
    ) {
        DiagnosticsDot(actions.openDiagnostics)
    }
}

/** The live sensor view stays one tap away during the run (#20); opening it never touches the recording. */
@Composable
private fun DiagnosticsDot(open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = stringResource(R.string.diagnostics_title)
    Box(
        Modifier
            .fillMaxSize()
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

private const val CONTROLS_HOLE = 0.3f
private const val DIAGNOSTICS_ICON_SIZE = 22
