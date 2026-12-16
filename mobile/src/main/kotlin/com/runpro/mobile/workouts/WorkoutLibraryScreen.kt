package com.runpro.mobile.workouts

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** Workouts list: open, create, start from a template, multi-select and delete with confirmation (#226). */
@Composable
internal fun WorkoutLibraryScreen(controller: WorkoutsController, modifier: Modifier = Modifier) {
    val selection = controller.selection
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        LibraryHeader(controller)
        controller.message?.let { StatusText(it) }
        if (controller.items.isEmpty()) {
            Text(
                stringResource(R.string.workouts_empty),
                Modifier.padding(vertical = 16.dp),
                style = MaterialTheme.typography.bodyLarge
            )
        }
        LazyColumn(Modifier.weight(1f).testTag("workouts_list")) {
            items(controller.items, key = { it.id }) { item ->
                WorkoutRow(
                    item = item,
                    selected = selection?.contains(item.id),
                    onOpen = {
                        if (selection ==
                            null
                        ) {
                            controller.open(item.id)
                        } else {
                            controller.toggleSelected(item.id)
                        }
                    },
                    onLongPress = { if (selection == null) controller.startSelection(item.id) }
                )
                HorizontalDivider()
            }
        }
    }
    if (controller.confirmingDelete) DeleteDialog(controller)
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
    onOpen: () -> Unit,
    onLongPress: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .combinedClickable(
                role = if (selected == null) Role.Button else Role.Checkbox,
                onClick = onOpen,
                onLongClick = onLongPress
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selected != null) Checkbox(checked = selected, onCheckedChange = null)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(
                item.name,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                stringResource(
                    R.string.workouts_item_summary,
                    summary(item),
                    watchLabel(item.watch)
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = if (item.errors.isEmpty()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
        }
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
