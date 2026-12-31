package com.runpro.wear

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.CalibrationSuggestion
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.DistanceUnit
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * "Calibrate and save" for a stopped treadmill run (#219, ADR 0039): the runner sets the distance the treadmill
 * showed in 0.01 steps of the display unit, with the crown or the − / + buttons, between half and one and a half
 * times the recorded distance. A change of more than 20 % is shown as a warning before Save.
 */
@Composable
internal fun CalibrateRunScreen(
    recorded: Distance,
    unit: DistanceUnit,
    save: (Distance) -> Unit,
    cancel: () -> Unit
) {
    val recordedUnits = recorded.inUnit(unit)
    val min = ceil(recordedUnits * DistanceCalibration.MIN_RUN_FACTOR * HUNDREDTHS).toLong()
    val max = floor(recordedUnits * DistanceCalibration.MAX_RUN_FACTOR * HUNDREDTHS).toLong()
    var hundredths by rememberSaveable(recorded.meters) {
        mutableLongStateOf((recordedUnits * HUNDREDTHS).roundToLong().coerceIn(min, max))
    }
    val step: (Int) -> Unit = { hundredths = (hundredths + it).coerceIn(min, max) }
    val target = Distance(hundredths / HUNDREDTHS * unit.meters)
    val warning = DistanceCalibration.needsWarning(DistanceCalibration.runFactor(recorded, target))
    val unitLabel = stringResource(
        if (unit ==
            DistanceUnit.MILE
        ) {
            R.string.unit_mi
        } else {
            R.string.unit_km
        }
    )
    val focus = remember { FocusRequester() }
    val rotary = remember { RotarySteps() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screenSide = if (maxWidth < maxHeight) maxWidth else maxHeight
        val footerMaxWidth = roundChordWidth(
            screenSide = screenSide,
            edgeInset = SCREEN_BOTTOM.dp
        )
        Column(
            Modifier.fillMaxSize().padding(top = SCREEN_TOP.dp, bottom = SCREEN_BOTTOM.dp)
                .testTag("calibrate-run")
                .onRotaryScrollEvent {
                    rotary.steps(it.verticalScrollPixels).takeIf { steps -> steps != 0 }?.let(step)
                    true
                }
                .focusRequester(focus).focusable(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
        ) {
            Text(
                stringResource(R.string.calibrate_title),
                modifier = Modifier.widthIn(max = roundChordWidth(screenSide, SCREEN_TOP.dp)),
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                maxLines = 2
            )
            TargetStepper(hundredths, step)
            CalibrateRunFooter(
                recorded,
                unit,
                unitLabel,
                warning,
                target,
                footerMaxWidth,
                save,
                cancel
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun CalibrateRunFooter(
    recorded: Distance,
    unit: DistanceUnit,
    unitLabel: String,
    warning: Boolean,
    target: Distance,
    footerMaxWidth: Dp,
    save: (Distance) -> Unit,
    cancel: () -> Unit
) {
    Text(
        stringResource(
            R.string.calibrate_recorded,
            displayDistance(recorded, unit),
            unitLabel
        ),
        style = MaterialTheme.typography.labelSmall,
        textAlign = TextAlign.Center
    )
    if (warning) {
        Text(
            stringResource(R.string.calibrate_warning),
            modifier = Modifier.fillMaxWidth().padding(
                horizontal = SIDE.dp
            ).testTag("calibrate-warning"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
    }
    Row(
        modifier = Modifier.widthIn(max = footerMaxWidth),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        CompactButton(
            stringResource(R.string.history_cancel),
            Modifier.weight(1f, fill = false),
            onClick = cancel
        )
        CompactButton(
            stringResource(R.string.calibrate_save),
            Modifier.weight(1f, fill = false).testTag("calibrate-save")
        ) {
            save(target)
        }
    }
}

/** The target distance between − and +, in hundredths of the display unit. */
@Composable
private fun TargetStepper(hundredths: Long, step: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CompactButton("−", Modifier.testTag("calibrate-minus")) { step(-1) }
        Text(
            "%.2f".format(LocalLocale.current.platformLocale, hundredths / HUNDREDTHS),
            modifier = Modifier.width(VALUE_WIDTH.dp).testTag("calibrate-target"),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center
        )
        CompactButton("+", Modifier.testTag("calibrate-plus")) { step(1) }
    }
}

/**
 * Views, edits and resets one source's calibration factor (#219): ±0.005 per tap, Save keeps it, Reset goes back
 * to 1.000. [title] receives the factor being edited. A pending GPS [suggestion] (#220) comes first: Apply saves its
 * factor and [dismiss] drops it; the detail page says what it was measured on.
 */
@Composable
internal fun CalibrationFactorEditor(
    title: @Composable (String) -> String,
    factor: Double,
    save: (Double) -> Unit,
    close: () -> Unit,
    suggestion: CalibrationSuggestion? = null,
    dismiss: () -> Unit = {},
    unit: DistanceUnit = DistanceUnit.KILOMETER
) {
    var value by remember(factor) { mutableDoubleStateOf(factor) }
    val change: (Double) -> Unit = {
        value = DistanceCalibration.normalize(value + it)
    }
    val suggested = suggestion?.let {
        listOf(
            MenuChoice(
                stringResource(
                    R.string.calibration_apply_suggestion,
                    calibrationFactorLabel(it.factor)
                )
            ) {
                save(it.factor)
                dismiss()
                close()
            },
            MenuChoice(stringResource(R.string.calibration_dismiss_suggestion), click = dismiss)
        )
    }.orEmpty()
    PagedMenu(
        title = title(calibrationFactorLabel(value)),
        choices = suggested + listOf(
            MenuChoice(stringResource(R.string.settings_increase)) { change(FACTOR_STEP) },
            MenuChoice(stringResource(R.string.settings_decrease)) { change(-FACTOR_STEP) },
            MenuChoice(stringResource(R.string.settings_save)) {
                save(value)
                close()
            },
            MenuChoice(stringResource(R.string.calibration_reset)) {
                save(DistanceCalibration.DEFAULT_FACTOR)
                close()
            }
        ),
        close = close,
        closeLabel = stringResource(R.string.history_cancel),
        notes = listOfNotNull(suggestion?.let { suggestionDetail(it, unit) }),
        perPage = 4
    )
}

/** What a suggestion was measured on, in the display unit. */
@Composable
private fun suggestionDetail(suggestion: CalibrationSuggestion, unit: DistanceUnit): String {
    val unitLabel = stringResource(
        if (unit == DistanceUnit.MILE) R.string.unit_mi else R.string.unit_km
    )
    return stringResource(
        R.string.calibration_suggestion_detail,
        "${displayDistance(Distance(suggestion.referenceMeters), unit)} $unitLabel",
        "${displayDistance(Distance(suggestion.measuredMeters), unit)} $unitLabel",
        calibrationFactorLabel(suggestion.factor)
    )
}

/** The factor as a menu row shows it, with the pending GPS [suggestion] if any (#220). */
@Composable
internal fun calibrationRowLabel(factor: Double, suggestion: CalibrationSuggestion?): String =
    suggestion?.let {
        stringResource(
            R.string.calibration_with_suggestion,
            calibrationFactorLabel(factor),
            calibrationFactorLabel(it.factor)
        )
    } ?: calibrationFactorLabel(factor)

/** A factor as the watch shows it: `×1.042`. */
internal fun calibrationFactorLabel(factor: Double): String = "×%.3f".format(Locale.US, factor)

/** Turns crown scrolling into whole steps; the remainder carries over to the next event. */
internal class RotarySteps(private val pixelsPerStep: Float = ROTARY_PIXELS_PER_STEP) {
    private var pending = 0f

    fun steps(pixels: Float): Int {
        if (!pixels.isFinite()) return 0
        pending += pixels
        val whole = (pending / pixelsPerStep).toInt()
        pending -= whole * pixelsPerStep
        return whole
    }
}

private const val HUNDREDTHS = 100.0
private const val FACTOR_STEP = 0.005
private const val ROTARY_PIXELS_PER_STEP = 24f
private const val SCREEN_TOP = 14
private const val SCREEN_BOTTOM = 16
private const val VALUE_WIDTH = 72
private const val SIDE = 24
