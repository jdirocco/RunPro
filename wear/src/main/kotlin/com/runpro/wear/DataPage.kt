package com.runpro.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.model.DisplayUnits
import com.runpro.core.recording.FieldKind
import com.runpro.core.recording.FieldScope
import com.runpro.core.recording.RunState
import com.runpro.wear.theme.RunProSpacing
import com.runpro.wear.theme.RunProTheme
import com.runpro.wear.theme.metricLabelStyle
import com.runpro.wear.theme.metricValueStyle
import kotlin.math.abs
import kotlin.math.min

/**
 * One complete page fits together. Pages change by horizontal swipe, rotary or the arrows, never by
 * scrolling; when [onOpenControls] is provided, a vertical swipe up (or tapping the bottom handle)
 * opens the run controls overlay from any page. A structured workout adds its step page first (#153)
 * and a one-line step strip above the data pages.
 */
@Composable
internal fun DataPage(
    state: RunState,
    screens: DataScreens,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    onOpenControls: (() -> Unit)? = null
) {
    var page by rememberSaveable(state.run?.id?.value) { mutableIntStateOf(0) }
    val workoutPages = if (state.workout != null) 1 else 0
    val total = workoutPages + screens.pages.size
    val selected = page.coerceIn(0, total - 1)
    val focus = remember { FocusRequester() }
    val rotary = remember { RotaryPages() }
    val change = remember(total) {
        { direction: Int ->
            page = Math.floorMod(page.coerceIn(0, total - 1) + direction, total)
        }
    }
    LaunchedEffect(active) {
        if (active) focus.requestFocus()
    }
    Column(
        modifier = modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("data-page")
            .onRotaryScrollEvent {
                rotary.direction(it.verticalScrollPixels, it.uptimeMillis)?.let(change)
                true
            }
            .focusRequester(focus)
            .focusable()
            .pageSwipeGestures(selected, total, change, onOpenControls),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val data = selected - workoutPages
            if (data < 0) {
                StructuredWorkoutPage(state)
            } else {
                Column(Modifier.fillMaxSize()) {
                    if (workoutPages > 0) WorkoutCountdown(state)
                    DataGrid(screens.pages[data], state, Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
        PageNavigation(selected, total, change, onOpenControls)
    }
}

private fun Modifier.pageSwipeGestures(
    selected: Int,
    total: Int,
    change: (Int) -> Unit,
    onOpenControls: (() -> Unit)?
): Modifier = pointerInput(selected, total, onOpenControls) {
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
            val threshold = SWIPE_DISTANCE.dp.toPx()
            if (abs(dragX) >= abs(dragY)) {
                if (abs(dragX) >= threshold) change(if (dragX < 0) 1 else -1)
            } else if (dragY <= -threshold) {
                onOpenControls?.invoke()
            }
        }
    )
}

@Composable
private fun PageNavigation(
    page: Int,
    total: Int,
    change: (Int) -> Unit,
    onOpenControls: (() -> Unit)? = null
) {
    val previousLabel = stringResource(R.string.data_previous_page)
    val nextLabel = stringResource(R.string.data_next_page)
    val muted = RunProTheme.palette.labelMuted
    Row(
        modifier = Modifier.height(NAV_HEIGHT.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RunProSpacing.xs)
    ) {
        PageArrow("‹", previousLabel, "previous-page", muted) { change(-1) }
        if (onOpenControls != null) {
            val openControlsLabel = stringResource(R.string.run_controls_open)
            Column(
                modifier = Modifier
                    .height(NAV_HEIGHT.dp)
                    .clickable(role = Role.Button, onClick = onOpenControls)
                    .semantics { contentDescription = openControlsLabel }
                    .testTag("open-controls"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(
                    HANDLE_GAP.dp,
                    Alignment.CenterVertically
                )
            ) {
                Box(
                    Modifier
                        .width(HANDLE_WIDTH.dp)
                        .height(HANDLE_HEIGHT.dp)
                        .background(muted, RoundedCornerShape(HANDLE_RADIUS.dp))
                )
                Text(
                    stringResource(R.string.data_page, page + 1, total),
                    style = MaterialTheme.typography.labelSmall,
                    color = muted
                )
            }
        } else {
            Text(
                stringResource(R.string.data_page, page + 1, total),
                style = MaterialTheme.typography.labelSmall,
                color = muted
            )
        }
        PageArrow("›", nextLabel, "next-page", muted) { change(1) }
    }
}

@Composable
private fun PageArrow(
    symbol: String,
    description: String,
    tag: String,
    color: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .width(NAV_ARROW_WIDTH.dp)
            .height(NAV_HEIGHT.dp)
            .testTag(tag)
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, style = MaterialTheme.typography.titleMedium, color = color)
    }
}

/**
 * Glanceable 1–6 field layout with tabular bold numerals, discreet labels, flat 1 dp geometric
 * dividers, and non-intrusive HR/pace zone indicator bars when zones are configured.
 */
@Composable
internal fun DataGrid(
    fields: List<DataField>,
    state: RunState,
    modifier: Modifier = Modifier,
    onFieldClick: ((Int) -> Unit)? = null
) {
    val rows = fieldRows(fields)
    val palette = RunProTheme.palette
    val valueColor = MaterialTheme.colorScheme.onBackground
    Column(modifier.fillMaxSize().padding(horizontal = GRID_HORIZONTAL_PADDING.dp)) {
        rows.forEachIndexed { rowIndex, row ->
            if (rowIndex > 0) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = RunProSpacing.md)
                        .height(RunProSpacing.hairline)
                        .background(palette.divider)
                )
            }
            Row(
                Modifier.weight(1f).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                row.forEachIndexed { colIndex, field ->
                    if (colIndex > 0) {
                        Box(
                            Modifier
                                .fillMaxHeight(DIVIDER_HEIGHT_FRACTION)
                                .width(RunProSpacing.hairline)
                                .background(palette.divider)
                        )
                    }
                    val slot = rows.take(rowIndex).sumOf { it.size } + colIndex
                    val editLabel =
                        stringResource(R.string.data_slot, slot + 1, stringResource(field.label))
                    val cellModifier = if (onFieldClick == null) {
                        Modifier
                    } else {
                        Modifier.clickable(
                            role = Role.Button,
                            onClickLabel = editLabel
                        ) { onFieldClick(slot) }
                    }
                    DataCell(
                        field = field,
                        state = state,
                        totalFields = fields.size,
                        columnsInRow = row.size,
                        valueColor = valueColor,
                        labelColor = when (field.scope) {
                            FieldScope.RUN -> palette.labelMuted
                            FieldScope.LAP -> palette.onInfoContainer
                            FieldScope.PREVIOUS_LAP -> palette.onPreviousLapContainer
                            FieldScope.SPLIT -> palette.onWarningContainer
                        },
                        zoneColor = palette.zoneColor(fieldZone(field, state)),
                        modifier = Modifier.weight(1f).then(cellModifier)
                    )
                }
            }
        }
    }
}

@Composable
private fun DataCell(
    field: DataField,
    state: RunState,
    totalFields: Int,
    columnsInRow: Int,
    valueColor: Color,
    labelColor: Color,
    zoneColor: Color?,
    modifier: Modifier
) {
    val value = fieldValue(field, state)
    val label = fieldLabel(field, state)
    val valueSize = fittedValueSize(totalFields, columnsInRow, value.length)
    val labelSize = fittedLabelSize(totalFields, columnsInRow, label.length)
    Column(
        modifier = modifier.fillMaxHeight()
            .background(fieldBackground(field.scope))
            .testTag("data-cell-${field.name}")
            .padding(horizontal = CELL_HORIZONTAL_PADDING.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = value,
            modifier = Modifier.testTag("data-value-${field.name}"),
            style = metricValueStyle(valueSize),
            color = valueColor,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center
        )
        if (zoneColor != null) {
            Spacer(Modifier.height(ZONE_BAR_GAP.dp))
            Box(
                Modifier
                    .width(RunProSpacing.zoneBarWidth)
                    .height(RunProSpacing.zoneBarHeight)
                    .background(zoneColor, RoundedCornerShape(RunProSpacing.zoneBarHeight))
                    .testTag("zone-bar-${field.name}")
            )
        }
        Spacer(Modifier.height(LABEL_TOP_GAP.dp))
        Text(
            text = label,
            style = metricLabelStyle(labelSize),
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

/** Scope colour is independent of the metric and of missing values; labels retain the scope name. */
@Composable
internal fun fieldBackground(scope: FieldScope): Color = when (scope) {
    FieldScope.RUN -> MaterialTheme.colorScheme.background
    FieldScope.LAP -> RunProTheme.palette.infoContainer
    FieldScope.PREVIOUS_LAP -> RunProTheme.palette.previousLapContainer
    FieldScope.SPLIT -> RunProTheme.palette.warningContainer
}

@Suppress("MagicNumber")
private fun fieldRows(fields: List<DataField>): List<List<DataField>> = when (fields.size) {
    1, 2 -> fields.map { listOf(it) }
    3, 5 -> listOf(fields.take(1)) + fields.drop(1).chunked(2)
    else -> fields.chunked(2)
}

@Suppress("MagicNumber")
private fun fittedValueSize(totalFields: Int, columnsInRow: Int, valueLength: Int): Int {
    val baseSize = when {
        totalFields == 1 -> 46
        totalFields == 2 -> 34
        totalFields == 3 && columnsInRow == 1 -> 32
        totalFields == 5 && columnsInRow == 1 -> 24
        totalFields >= 6 -> 19
        totalFields == 5 -> 20
        else -> 24
    }
    val widthBudget = if (columnsInRow == 1) 240 else 120
    return min(baseSize, widthBudget / valueLength.coerceAtLeast(1))
}

@Suppress("MagicNumber")
private fun fittedLabelSize(totalFields: Int, columnsInRow: Int, labelLength: Int): Int = when {
    totalFields == 1 -> 12
    columnsInRow > 1 && labelLength > 15 -> 8
    totalFields >= 5 -> 9
    else -> 10
}

@Composable
private fun fieldLabel(field: DataField, state: RunState): String {
    val imperial = state.workoutSettings.runSettings.units == DisplayUnits.IMPERIAL
    val unit = when (field.kind) {
        FieldKind.DISTANCE -> if (imperial) R.string.unit_mi else R.string.unit_km

        FieldKind.PACE ->
            if (imperial) R.string.unit_pace_mi else R.string.unit_pace

        FieldKind.SPEED -> if (imperial) R.string.unit_speed_mph else R.string.unit_speed_kmh

        FieldKind.HEART_RATE -> R.string.unit_bpm

        FieldKind.CADENCE -> R.string.field_spm

        FieldKind.POWER -> R.string.field_watts

        FieldKind.ELEVATION, FieldKind.ASCENT, FieldKind.DESCENT ->
            if (imperial) R.string.field_feet else R.string.field_meters

        else -> null
    }
    val label = stringResource(field.label)
    return if (unit == null) label else "$label · ${stringResource(unit)}"
}

/** A detent changes one page; ignore the rest of its short burst, but allow immediate reversal. */
internal class RotaryPages {
    private var lastTime = Long.MIN_VALUE
    private var lastDirection = 0

    fun direction(pixels: Float, time: Long): Int? {
        if (pixels == 0f || !pixels.isFinite()) return null
        val direction = if (pixels > 0) 1 else -1
        return if (direction != lastDirection || time - lastTime >= ROTARY_INTERVAL_MS) {
            lastTime = time
            lastDirection = direction
            direction
        } else {
            null
        }
    }
}

internal const val SWIPE_DISTANCE = 24
private const val ROTARY_INTERVAL_MS = 250
private const val GRID_HORIZONTAL_PADDING = 10
private const val CELL_HORIZONTAL_PADDING = 2
private const val DIVIDER_HEIGHT_FRACTION = 0.72f
private const val ZONE_BAR_GAP = 2
private const val LABEL_TOP_GAP = 1
private const val NAV_HEIGHT = 28
private const val NAV_ARROW_WIDTH = 36
private const val HANDLE_WIDTH = 20
private const val HANDLE_HEIGHT = 2
private const val HANDLE_RADIUS = 1
private const val HANDLE_GAP = 2
