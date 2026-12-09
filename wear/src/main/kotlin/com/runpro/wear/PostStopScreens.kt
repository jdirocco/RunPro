package com.runpro.wear

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayUnits
import com.runpro.core.recording.RunState
import com.runpro.wear.theme.RunProSpacing

/**
 * Post-stop choice: save and view the summary, or discard (which asks once more). A treadmill run that can be
 * calibrated ([calibrate] not null, #219) also offers "Calibrate & save" before the run goes to the phone.
 */
@Composable
internal fun SaveOrDiscardScreen(
    state: RunState,
    save: () -> Unit,
    discard: () -> Unit,
    calibrate: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val totals = state.totals
    val units = state.workoutSettings.runSettings.units
    val unitLabel = stringResource(
        if (units == DisplayUnits.IMPERIAL) R.string.unit_mi else R.string.unit_km
    )
    Column(
        modifier = Modifier.fillMaxSize().padding(top = SCREEN_TOP.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.stop_save_question),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onBackground
        )
        val distance = displayDistance(totals.distance, units.distance)
        Notice("${clock(totals.timer)} · $distance $unitLabel")
        RadialButtons(
            actions = listOfNotNull(
                RadialAction(
                    label = stringResource(R.string.stop_save),
                    iconRes = null,
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                    tag = "stop-save",
                    onClick = save
                ),
                calibrate?.let {
                    RadialAction(
                        label = stringResource(R.string.stop_calibrate),
                        iconRes = null,
                        containerColor = colors.secondaryContainer,
                        contentColor = colors.onSecondaryContainer,
                        tag = "stop-calibrate",
                        onClick = it
                    )
                },
                RadialAction(
                    label = stringResource(R.string.stop_discard),
                    iconRes = null,
                    containerColor = colors.error,
                    contentColor = colors.onError,
                    tag = "stop-discard",
                    onClick = discard
                )
            ),
            modifier = Modifier.weight(1f).fillMaxWidth().padding(RunProSpacing.xs),
            compactLabels = calibrate != null
        )
    }
}

/** Second confirmation before permanently deleting a stopped run; Keep is the top default choice. */
@Composable
internal fun ConfirmDiscardScreen(keep: () -> Unit, discard: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(top = SCREEN_TOP.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.discard_confirm_question),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onBackground,
            textAlign = TextAlign.Center
        )
        RadialButtons(
            actions = listOf(
                RadialAction(
                    label = stringResource(R.string.discard_keep),
                    iconRes = null,
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                    tag = "confirm-discard-keep",
                    onClick = keep
                ),
                RadialAction(
                    label = stringResource(R.string.discard_confirm_action),
                    iconRes = null,
                    containerColor = colors.error,
                    contentColor = colors.onError,
                    tag = "confirm-discard-delete",
                    onClick = discard
                )
            ),
            modifier = Modifier.weight(1f).fillMaxWidth().padding(RunProSpacing.xs)
        )
    }
}

private const val SCREEN_TOP = 8
