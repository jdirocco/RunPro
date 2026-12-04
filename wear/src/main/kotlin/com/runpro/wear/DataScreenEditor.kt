package com.runpro.wear

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.runpro.core.model.DisplayTheme
import com.runpro.core.recording.FieldKind
import com.runpro.core.recording.FieldScope
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme

/** Watch-only editor; scope and metric narrow the catalogue before picking a statistic. */
@Composable
internal fun DataScreenEditor(
    screens: DataScreens,
    update: (DataScreens) -> Unit,
    close: () -> Unit,
    theme: DisplayTheme = DisplayTheme.DARK
) {
    var page by rememberSaveable { mutableStateOf<Int?>(null) }
    var slot by rememberSaveable { mutableStateOf<Int?>(null) }
    var options by rememberSaveable { mutableStateOf(false) }
    val back = {
        when {
            slot != null -> slot = null
            options -> options = false
            page != null -> page = null
            else -> close()
        }
    }
    BackHandler(onBack = back)
    RunProTheme(theme) {
        RunProScaffold {
            // Every level starts with its own first page, independent of the child's index.
            key(page, slot, options) {
                val selected = page
                val selectedSlot = slot
                val title = stringResource(R.string.data_screens_title)
                when {
                    selected == null -> ListScreen(
                        title,
                        pageChoices(screens, update) {
                            page = it
                        },
                        back
                    )

                    options -> ListScreen(
                        stringResource(R.string.data_page_options),
                        pageActions(screens, selected, update) {
                            page = it
                            if (it == null) options = false
                        },
                        back
                    )

                    selectedSlot == null -> DataScreenPageEditor(
                        fields = screens.pages[selected],
                        page = selected,
                        total = screens.pages.size,
                        selectField = { slot = it },
                        options = { options = true },
                        back = back
                    )

                    else -> FieldPicker(back) { field ->
                        update(screens.replaceField(selected, selectedSlot, field))
                        slot = null
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldPicker(back: () -> Unit, select: (DataField) -> Unit) {
    var scope by rememberSaveable { mutableStateOf<FieldScope?>(null) }
    var kind by rememberSaveable { mutableStateOf<FieldKind?>(null) }
    val close = {
        when {
            kind != null -> kind = null
            scope != null -> scope = null
            else -> back()
        }
    }
    BackHandler(onBack = close)
    key(scope, kind) {
        when {
            scope == null -> ListScreen(
                stringResource(R.string.data_scope),
                FieldScope.entries.map { entry ->
                    MenuChoice(stringResource(scopeLabel(entry))) { scope = entry }
                },
                close
            )

            kind == null -> ListScreen(
                stringResource(scopeLabel(requireNotNull(scope))),
                DataField.entries.filter {
                    it.scope == scope
                }.map { it.kind }.distinct().map { entry ->
                    MenuChoice(stringResource(kindLabel(entry))) { kind = entry }
                },
                close
            )

            else -> ListScreen(
                stringResource(kindLabel(requireNotNull(kind))),
                DataField.entries.filter { it.scope == scope && it.kind == kind }.map { field ->
                    MenuChoice(stringResource(field.label)) { select(field) }
                },
                close
            )
        }
    }
}

@Composable
private fun pageChoices(
    screens: DataScreens,
    update: (DataScreens) -> Unit,
    select: (Int) -> Unit
) = screens.pages.mapIndexed { index, fields ->
    MenuChoice(
        pluralStringResource(R.plurals.data_page_fields, fields.size, index + 1, fields.size)
    ) {
        select(index)
    }
} +
    MenuChoice(
        stringResource(R.string.data_add_page),
        screens.pages.size < DataScreens.MAX_PAGES
    ) {
        update(DataScreens(screens.pages + listOf(listOf(DataField.TIME))))
    }

@Composable
private fun pageActions(
    screens: DataScreens,
    page: Int,
    update: (DataScreens) -> Unit,
    selectPage: (Int?) -> Unit
): List<MenuChoice> {
    val fields = screens.pages[page]
    return listOf(
        MenuChoice(stringResource(R.string.data_add_field), fields.size < DataScreens.MAX_FIELDS) {
            update(screens.replacePage(page, fields + DataField.TIME))
        },
        MenuChoice(stringResource(R.string.data_remove_field), fields.size > 1) {
            update(screens.replacePage(page, fields.dropLast(1)))
        },
        MenuChoice(stringResource(R.string.data_move_up), page > 0) {
            update(screens.movePage(page, page - 1))
            selectPage(page - 1)
        },
        MenuChoice(stringResource(R.string.data_move_down), page < screens.pages.lastIndex) {
            update(screens.movePage(page, page + 1))
            selectPage(page + 1)
        },
        MenuChoice(stringResource(R.string.data_remove_page), screens.pages.size > 1) {
            update(DataScreens(screens.pages.toMutableList().apply { removeAt(page) }))
            selectPage(null)
        }
    )
}

private fun scopeLabel(scope: FieldScope) = when (scope) {
    FieldScope.RUN -> R.string.data_scope_run
    FieldScope.LAP -> R.string.data_scope_lap
    FieldScope.PREVIOUS_LAP -> R.string.data_scope_previous_lap
    FieldScope.SPLIT -> R.string.data_scope_split
}

private fun kindLabel(kind: FieldKind) =
    DataField.entries.first { it.scope == FieldScope.RUN && it.kind == kind }.label

private fun DataScreens.replaceField(page: Int, slot: Int, field: DataField) = replacePage(
    page,
    pages[page].toMutableList().apply { this[slot] = field }
)

private fun DataScreens.replacePage(page: Int, fields: List<DataField>) = DataScreens(
    pages.toMutableList().apply { this[page] = fields }
)

private fun DataScreens.movePage(from: Int, to: Int) = DataScreens(
    pages.toMutableList().apply { add(to, removeAt(from)) }
)
