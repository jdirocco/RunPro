// MenuChoice describes the actions rendered by PagedMenu.
@file:Suppress("MatchingDeclarationName")

package com.runpro.wear

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

internal class MenuChoice(val label: String, val enabled: Boolean = true, val click: () -> Unit)

/** Long watch labels use two generous radial halves per page; short editor actions can use four. */
@Composable
internal fun PagedMenu(
    title: String,
    choices: List<MenuChoice>,
    close: () -> Unit,
    notes: List<String> = emptyList(),
    perPage: Int = 2,
    closeLabel: String = stringResource(R.string.history_back),
    notesFirst: Boolean = false
) {
    require(perPage in 1..MAX_MENU_ACTIONS)
    val groups = choices.chunked(perPage)
    FixedPages(title, (groups.size + notes.size).coerceAtLeast(1), close, closeLabel) { page ->
        val actionPage = if (notesFirst) page - notes.size else page
        if (actionPage in groups.indices) {
            MenuActions(groups[actionPage])
        } else {
            val notePage = if (notesFirst) page else page - groups.size
            Text(
                notes.getOrNull(notePage).orEmpty(),
                modifier = Modifier.padding(horizontal = 28.dp),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun MenuActions(choices: List<MenuChoice>, modifier: Modifier = Modifier) {
    require(choices.size in 1..MAX_MENU_ACTIONS)
    val colors = MaterialTheme.colorScheme
    RadialButtons(
        actions = choices.mapIndexed { index, choice ->
            RadialAction(
                label = choice.label,
                iconRes = null,
                containerColor = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                tag = "menu-choice-$index",
                enabled = choice.enabled,
                onClick = choice.click
            )
        },
        modifier = modifier.fillMaxSize(),
        compactLabels = true
    )
}

private const val MAX_MENU_ACTIONS = 4
