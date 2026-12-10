package com.runpro.mobile.watch

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DataField
import com.runpro.core.model.FieldKind
import com.runpro.core.model.FieldScope
import com.runpro.mobile.R

/** Each step is derived from DataField, so an unavailable scope/metric/statistic cannot be selected. */
@Composable
internal fun DataFieldPicker(onDismiss: () -> Unit, onSelect: (DataField) -> Unit) {
    var scope by rememberSaveable { mutableStateOf<FieldScope?>(null) }
    var kind by rememberSaveable { mutableStateOf<FieldKind?>(null) }
    val back = {
        when {
            kind != null -> kind = null
            scope != null -> scope = null
            else -> onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = back,
        title = {
            Text(
                when {
                    scope == null -> stringResource(R.string.screens_choose_scope)
                    kind == null -> stringResource(R.string.screens_choose_metric)
                    else -> stringResource(R.string.screens_choose_statistic)
                }
            )
        },
        text = {
            BackHandler(onBack = back)
            key(scope, kind) {
                LazyColumn(Modifier.heightIn(max = 400.dp).testTag("picker-list")) {
                    when {
                        scope == null -> items(FieldScope.entries) { entry ->
                            PickerChoice(stringResource(scopeLabel(entry))) { scope = entry }
                        }

                        kind == null -> items(fieldKinds(requireNotNull(scope))) { entry ->
                            PickerChoice(stringResource(kindLabel(entry))) { kind = entry }
                        }

                        else -> items(
                            fieldChoices(requireNotNull(scope), requireNotNull(kind))
                        ) { field ->
                            PickerChoice(stringResource(statisticLabel(field.statistic))) {
                                onSelect(field)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (scope != null) {
                TextButton(onClick = back) { Text(stringResource(R.string.screens_back)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.screens_cancel)) }
        }
    )
}

@Composable
private fun PickerChoice(label: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) }
}
