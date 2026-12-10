package com.runpro.mobile.watch

import com.runpro.core.model.DataField
import com.runpro.core.model.DataScreens
import com.runpro.core.model.FieldKind
import com.runpro.core.model.FieldScope

/** Bounded edits also guard queued actions when a newer watch snapshot changes the page list. */
internal fun DataScreens.addPage(): DataScreens = if (pages.size < DataScreens.MAX_PAGES) {
    DataScreens(pages + listOf(listOf(DataField.TIME)))
} else {
    this
}

internal fun DataScreens.removePage(page: Int): DataScreens =
    if (pages.size > 1 && page in pages.indices) {
        DataScreens(pages.filterIndexed { index, _ -> index != page })
    } else {
        this
    }

internal fun DataScreens.movePage(from: Int, to: Int): DataScreens =
    if (from in pages.indices && to in pages.indices) {
        DataScreens(pages.toMutableList().apply { add(to, removeAt(from)) })
    } else {
        this
    }

internal fun DataScreens.resizePage(page: Int, count: Int): DataScreens {
    val fields = pages.getOrNull(page) ?: return this
    return if (count in 1..DataScreens.MAX_FIELDS) {
        replacePage(
            page,
            fields.take(count) + List((count - fields.size).coerceAtLeast(0)) {
                DataField.TIME
            }
        )
    } else {
        this
    }
}

internal fun DataScreens.replaceField(page: Int, slot: Int, field: DataField): DataScreens {
    val fields = pages.getOrNull(page) ?: return this
    return if (slot in fields.indices) {
        replacePage(page, fields.toMutableList().apply { this[slot] = field })
    } else {
        this
    }
}

private fun DataScreens.replacePage(page: Int, fields: List<DataField>) =
    DataScreens(pages.toMutableList().apply { this[page] = fields })

internal fun fieldKinds(scope: FieldScope): List<FieldKind> =
    DataField.entries.filter { it.scope == scope }.map { it.kind }.distinct()

internal fun fieldChoices(scope: FieldScope, kind: FieldKind): List<DataField> =
    DataField.entries.filter { it.scope == scope && it.kind == kind }

/** Same row order as the watch DataGrid: 1; 1/1; 1/2; 2/2; 1/2/2. */
@Suppress("MagicNumber") // watch layout counts
internal fun previewRows(fields: List<DataField>): List<List<DataField>> = when (fields.size) {
    1, 2 -> fields.map { listOf(it) }
    3, 5 -> listOf(fields.take(1)) + fields.drop(1).chunked(2)
    else -> fields.chunked(2)
}
