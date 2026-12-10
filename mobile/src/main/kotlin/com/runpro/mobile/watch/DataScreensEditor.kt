package com.runpro.mobile.watch

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DataField
import com.runpro.core.model.DataScreens
import com.runpro.mobile.R

/** Pure UI: actions are transformations of the latest saved pages, applied on the sync worker. */
@Composable
internal fun DataScreensEditor(
    screens: DataScreens,
    enabled: Boolean,
    onEdit: ((DataScreens) -> DataScreens) -> Unit,
    modifier: Modifier = Modifier
) {
    var page by rememberSaveable { mutableStateOf<Int?>(null) }
    var slot by rememberSaveable { mutableStateOf<Int?>(null) }
    // A changed snapshot invalidates an open picker rather than editing a different remote page.
    LaunchedEffect(screens, enabled) {
        page = null
        slot = null
    }
    LazyColumn(
        modifier = modifier.testTag("pages-list"),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        itemsIndexed(screens.pages) { index, fields ->
            PageCard(index, screens.pages.size, fields, enabled, onEdit) { selectedSlot ->
                page = index
                slot = selectedSlot
            }
        }
        item {
            OutlinedButton(
                onClick = { onEdit { it.addPage() } },
                enabled = enabled && screens.pages.size < DataScreens.MAX_PAGES,
                modifier = Modifier.fillMaxWidth().testTag("add-page")
            ) { Text(stringResource(R.string.screens_add_page)) }
        }
    }
    val selectedPage = page
    val selectedSlot = slot
    if (enabled && selectedPage != null && selectedSlot != null) {
        DataFieldPicker(onDismiss = { page = null }) { field ->
            onEdit { it.replaceField(selectedPage, selectedSlot, field) }
            page = null
        }
    }
}

@Composable
private fun PageCard(
    page: Int,
    total: Int,
    fields: List<DataField>,
    enabled: Boolean,
    onEdit: ((DataScreens) -> DataScreens) -> Unit,
    onSelectSlot: (Int) -> Unit
) {
    Column(
        Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outline).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            stringResource(R.string.screens_page, page + 1, total),
            style = MaterialTheme.typography.titleMedium
        )
        PagePreview(page, fields, enabled, onSelectSlot)
        Row(verticalAlignment = Alignment.CenterVertically) {
            EditButton(
                R.string.screens_less_fields,
                "less-fields-$page",
                enabled && fields.size > 1
            ) {
                onEdit { current ->
                    current.resizePage(page, (current.pages.getOrNull(page)?.size ?: 1) - 1)
                }
            }
            Text(
                stringResource(R.string.screens_field_count, fields.size),
                Modifier.weight(1f),
                textAlign = TextAlign.Center
            )
            EditButton(
                R.string.screens_more_fields,
                "more-fields-$page",
                enabled && fields.size < DataScreens.MAX_FIELDS
            ) {
                onEdit { current ->
                    current.resizePage(page, (current.pages.getOrNull(page)?.size ?: 1) + 1)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EditButton(R.string.screens_up, "move-up-$page", enabled && page > 0) {
                onEdit { it.movePage(page, page - 1) }
            }
            EditButton(R.string.screens_down, "move-down-$page", enabled && page < total - 1) {
                onEdit { it.movePage(page, page + 1) }
            }
            EditButton(R.string.screens_delete, "delete-page-$page", enabled && total > 1) {
                onEdit { it.removePage(page) }
            }
        }
    }
}

@Composable
private fun EditButton(label: Int, tag: String, enabled: Boolean, onClick: () -> Unit) {
    val description = stringResource(
        when (label) {
            R.string.screens_more_fields -> R.string.screens_add_field
            R.string.screens_less_fields -> R.string.screens_remove_field
            else -> label
        }
    )
    OutlinedButton(
        onClick,
        enabled = enabled,
        modifier = Modifier.testTag(tag).semantics { contentDescription = description }
    ) {
        Text(stringResource(label))
    }
}

@Composable
private fun PagePreview(
    page: Int,
    fields: List<DataField>,
    enabled: Boolean,
    onSelectSlot: (Int) -> Unit
) {
    Column(Modifier.fillMaxWidth().height(240.dp).testTag("preview-$page")) {
        var slot = 0
        previewRows(fields).forEach { row ->
            Row(Modifier.weight(1f).fillMaxWidth()) {
                row.forEach { field ->
                    val selectedSlot = slot++
                    val label = fieldLabel(field)
                    val description = stringResource(R.string.screens_slot, selectedSlot + 1, label)
                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            .clickable(enabled, role = Role.Button) { onSelectSlot(selectedSlot) }
                            .semantics { contentDescription = description }
                            .testTag("slot-$page-$selectedSlot")
                            .padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text("--", style = MaterialTheme.typography.titleLarge)
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
