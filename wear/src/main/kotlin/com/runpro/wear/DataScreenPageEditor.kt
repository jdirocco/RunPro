package com.runpro.wear

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.runpro.core.recording.RunState

/** Same grid area and footer height as a run page; page actions never shrink the preview. */
@Composable
internal fun DataScreenPageEditor(
    fields: List<DataField>,
    page: Int,
    total: Int,
    selectField: (Int) -> Unit,
    options: () -> Unit,
    back: () -> Unit
) {
    val placeholder = remember { RunState() }
    Column(Modifier.fillMaxSize().testTag("data-editor-preview")) {
        DataGrid(fields, placeholder, Modifier.weight(1f).fillMaxWidth(), selectField)
        Row(
            Modifier.fillMaxWidth().height(EDITOR_NAV_HEIGHT.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            EditorAction("‹", stringResource(R.string.history_back), back)
            Text(
                stringResource(R.string.data_page, page + 1, total),
                style = MaterialTheme.typography.labelSmall
            )
            EditorAction("⋯", stringResource(R.string.data_page_options), options)
        }
    }
}

@Composable
private fun EditorAction(symbol: String, description: String, click: () -> Unit) {
    Box(
        Modifier.width(EDITOR_NAV_WIDTH.dp).height(EDITOR_NAV_HEIGHT.dp)
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, style = MaterialTheme.typography.titleMedium)
    }
}

private const val EDITOR_NAV_HEIGHT = 28
private const val EDITOR_NAV_WIDTH = 36
