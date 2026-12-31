package com.runpro.mobile.workouts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.runpro.core.model.workout.WorkoutSnippet
import com.runpro.core.sync.PhoneWorkouts
import com.runpro.core.sync.WorkoutSummaryFormatter
import com.runpro.mobile.R

private val CardShape = RoundedCornerShape(12.dp)
private val BadgeShape = RoundedCornerShape(8.dp)

/** Workouts list: open, create, start from a template, filter, quick-sync, and delete (#226, #296). */
@Composable
internal fun WorkoutLibraryScreen(controller: WorkoutsController, modifier: Modifier = Modifier) {
    val selection = controller.selection
    val filteredItems = controller.items.filter(controller.filter::matches)
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        LibraryHeader(controller)
        if (selection == null && controller.items.isNotEmpty()) {
            WatchFilterRow(controller)
        }
        controller.message?.let { StatusText(it) }
        LibraryEmptyState(
            hasAnyWorkouts = controller.items.isNotEmpty(),
            hasFilteredWorkouts = filteredItems.isNotEmpty(),
            onShowAll = { controller.selectFilter(WorkoutsController.WatchFilter.ALL) }
        )
        LazyColumn(
            modifier = Modifier.weight(1f).testTag("workouts_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            items(filteredItems, key = { it.id }) { item ->
                WorkoutRow(
                    item = item,
                    selected = selection?.contains(item.id),
                    sending = item.id in controller.sendingIds,
                    onOpen = {
                        if (selection == null) {
                            controller.open(item.id)
                        } else {
                            controller.toggleSelected(item.id)
                        }
                    },
                    onLongPress = { if (selection == null) controller.startSelection(item.id) },
                    onSend = { controller.send(item.id) }
                )
            }
        }
    }
    if (controller.confirmingDelete) DeleteDialog(controller)
}

@Composable
private fun LibraryEmptyState(
    hasAnyWorkouts: Boolean,
    hasFilteredWorkouts: Boolean,
    onShowAll: () -> Unit
) {
    if (!hasAnyWorkouts) {
        Text(
            stringResource(R.string.workouts_empty),
            Modifier.padding(vertical = 16.dp),
            style = MaterialTheme.typography.bodyLarge
        )
    } else if (!hasFilteredWorkouts) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                stringResource(R.string.workouts_filter_empty),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = onShowAll) {
                Text(stringResource(R.string.workouts_show_all))
            }
        }
    }
}

@Composable
private fun LibraryHeader(controller: WorkoutsController) {
    val selection = controller.selection
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (selection == null) {
            Text(
                stringResource(R.string.workouts_title),
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall
            )
            OutlinedButton(onClick = {
                controller.startSelection()
            }, enabled = controller.items.isNotEmpty()) {
                Text(stringResource(R.string.workouts_select))
            }
            Button(onClick = {
                controller.newWorkout()
            }) { Text(stringResource(R.string.workouts_new)) }
        } else {
            Text(
                pluralStringResource(R.plurals.workouts_selected, selection.size, selection.size),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium
            )
            OutlinedButton(onClick = controller::cancelSelection) {
                Text(stringResource(R.string.workouts_cancel))
            }
            Button(onClick = controller::askDelete, enabled = selection.isNotEmpty()) {
                Text(stringResource(R.string.workouts_delete))
            }
        }
    }
    if (selection == null) TemplateRow(controller)
}

@Composable
private fun WatchFilterRow(controller: WorkoutsController) {
    val items = controller.items
    val counts = mapOf(
        WorkoutsController.WatchFilter.ALL to items.size,
        WorkoutsController.WatchFilter.ON_WATCH to
            items.count { it.watch == PhoneWorkouts.WatchState.ON_WATCH },
        WorkoutsController.WatchFilter.CHANGED to
            items.count { it.watch == PhoneWorkouts.WatchState.CHANGED },
        WorkoutsController.WatchFilter.NOT_SENT to
            items.count { it.watch == PhoneWorkouts.WatchState.NOT_SENT }
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FILTER_OPTIONS.forEach { option ->
            val count = counts.getValue(option.filter)
            FilterChip(
                selected = controller.filter == option.filter,
                onClick = { controller.selectFilter(option.filter) },
                label = { Text(stringResource(option.labelRes, count)) },
                modifier = Modifier.testTag(option.testTag)
            )
        }
    }
}

private data class FilterOption(
    val filter: WorkoutsController.WatchFilter,
    val labelRes: Int,
    val testTag: String
)

private val FILTER_OPTIONS = listOf(
    FilterOption(
        WorkoutsController.WatchFilter.ALL,
        R.string.workouts_filter_all,
        "workouts_filter_all"
    ),
    FilterOption(
        WorkoutsController.WatchFilter.ON_WATCH,
        R.string.workouts_filter_on_watch,
        "workouts_filter_on_watch"
    ),
    FilterOption(
        WorkoutsController.WatchFilter.CHANGED,
        R.string.workouts_filter_needs_resync,
        "workouts_filter_changed"
    ),
    FilterOption(
        WorkoutsController.WatchFilter.NOT_SENT,
        R.string.workouts_filter_not_sent,
        "workouts_filter_not_sent"
    )
)

@Composable
private fun TemplateRow(controller: WorkoutsController) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            stringResource(R.string.workouts_templates),
            style = MaterialTheme.typography.labelLarge
        )
        TEMPLATE_LABELS.forEach { (template, label) ->
            OutlinedButton(onClick = {
                controller.newWorkout(template)
            }) { Text(stringResource(label)) }
        }
    }
}

private val TEMPLATE_LABELS = listOf(
    WorkoutSnippet.THRESHOLD to R.string.workouts_template_threshold,
    WorkoutSnippet.KILOMETERS to R.string.workouts_template_kilometers,
    WorkoutSnippet.QUARTERS to R.string.workouts_template_quarters
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkoutRow(
    item: PhoneWorkouts.Item,
    selected: Boolean?,
    sending: Boolean,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onSend: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .combinedClickable(
                role = if (selected == null) Role.Button else Role.Checkbox,
                onClick = onOpen,
                onLongClick = onLongPress
            ),
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selected != null) Checkbox(checked = selected, onCheckedChange = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    item.name,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    summary(item),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (item.errors.isEmpty()) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
                WatchStatusBadge(item.id, item.watch)
            }
            if (selected == null && item.watch != PhoneWorkouts.WatchState.ON_WATCH) {
                val labelRes = when {
                    sending -> R.string.workouts_action_sending

                    item.watch == PhoneWorkouts.WatchState.CHANGED ->
                        R.string.workouts_action_resync

                    else -> R.string.workouts_action_send
                }
                OutlinedButton(
                    onClick = onSend,
                    enabled = item.errors.isEmpty() && !sending,
                    modifier = Modifier.testTag("workout_send_${item.id}")
                ) {
                    Text(stringResource(labelRes))
                }
            }
        }
    }
}

@Composable
private fun WatchStatusBadge(id: String, state: PhoneWorkouts.WatchState) {
    val scheme = MaterialTheme.colorScheme
    val (container, content, border) = when (state) {
        PhoneWorkouts.WatchState.ON_WATCH -> Triple(
            scheme.primaryContainer,
            scheme.onPrimaryContainer,
            scheme.primary
        )

        PhoneWorkouts.WatchState.CHANGED -> Triple(
            scheme.tertiaryContainer,
            scheme.onTertiaryContainer,
            scheme.tertiary
        )

        PhoneWorkouts.WatchState.NOT_SENT -> Triple(
            scheme.surfaceContainerHighest,
            scheme.onSurface,
            scheme.outline
        )
    }
    Surface(
        modifier = Modifier.testTag("workout_watch_badge_$id"),
        shape = BadgeShape,
        color = container,
        contentColor = content,
        border = BorderStroke(1.dp, border)
    ) {
        Text(
            text = watchLabel(state),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun summary(item: PhoneWorkouts.Item): String =
    item.workout?.let(WorkoutSummaryFormatter::formatTotals)
        ?: pluralStringResource(R.plurals.workouts_error_count, item.errors.size, item.errors.size)

@Composable
private fun watchLabel(state: PhoneWorkouts.WatchState): String = stringResource(
    when (state) {
        PhoneWorkouts.WatchState.NOT_SENT -> R.string.workouts_watch_not_sent
        PhoneWorkouts.WatchState.ON_WATCH -> R.string.workouts_watch_on
        PhoneWorkouts.WatchState.CHANGED -> R.string.workouts_watch_changed
    }
)

@Composable
private fun DeleteDialog(controller: WorkoutsController) {
    val count = controller.selection.orEmpty().size
    AlertDialog(
        onDismissRequest = controller::dismissDelete,
        title = { Text(stringResource(R.string.workouts_delete_title)) },
        text = { Text(pluralStringResource(R.plurals.workouts_delete_message, count, count)) },
        confirmButton = {
            TextButton(
                onClick = controller::deleteSelected,
                modifier = Modifier.testTag("workouts_delete_confirm")
            ) {
                Text(stringResource(R.string.workouts_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = controller::dismissDelete) {
                Text(stringResource(R.string.workouts_cancel))
            }
        }
    )
}

@Composable
internal fun StatusText(message: String) {
    if (message.isBlank()) return
    Text(
        message,
        Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("workouts_status"),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary
    )
}
