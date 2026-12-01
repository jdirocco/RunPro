package com.runpro.wear

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlin.math.abs

/** Fixed watch pages: rotary, horizontal swipe and explicit arrows share one bounded selection. */
@Composable
internal fun FixedPages(
    title: String,
    count: Int,
    close: () -> Unit,
    closeLabel: String = stringResource(R.string.history_back),
    content: @Composable (Int) -> Unit
) {
    require(count > 0)
    var page by rememberSaveable { mutableIntStateOf(0) }
    val selected = page.coerceIn(0, count - 1)
    val focus = remember { FocusRequester() }
    val rotary = remember { RotaryPages() }
    val change: (Int) -> Unit = { page = Math.floorMod(selected + it, count) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(
        Modifier.fillMaxSize().padding(top = 10.dp, bottom = 8.dp).testTag("fixed-pages")
            .onRotaryScrollEvent {
                rotary.direction(it.verticalScrollPixels, it.uptimeMillis)?.let(change)
                true
            }
            .focusRequester(focus).focusable()
            .pointerInput(selected, count) {
                var drag = 0f
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f },
                    onHorizontalDrag = { event, amount ->
                        event.consume()
                        drag += amount
                    },
                    onDragEnd = {
                        if (abs(drag) >= PAGE_SWIPE.dp.toPx()) change(if (drag < 0) 1 else -1)
                    }
                )
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            title,
            modifier = Modifier.fillMaxWidth().padding(horizontal = TITLE_INSET.dp),
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            content(selected)
        }
        Text(
            stringResource(R.string.data_page, selected + 1, count),
            style = MaterialTheme.typography.labelSmall
        )
        Row(
            Modifier.height(NAV_HEIGHT.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            NavigationArrow("‹", R.string.data_previous_page, "previous-page") { change(-1) }
            Box(
                Modifier.width(BACK_WIDTH.dp).height(NAV_HEIGHT.dp)
                    .clickable(role = Role.Button, onClick = close),
                contentAlignment = Alignment.Center
            ) { Text(closeLabel, style = MaterialTheme.typography.labelSmall) }
            NavigationArrow("›", R.string.data_next_page, "next-page") { change(1) }
        }
    }
}

@Composable
private fun NavigationArrow(symbol: String, description: Int, tag: String, click: () -> Unit) {
    val label = stringResource(description)
    Box(
        Modifier.width(NAV_WIDTH.dp).height(NAV_HEIGHT.dp).testTag(tag)
            .semantics {
                contentDescription = label
            }.clickable(role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center
    ) { Text(symbol, style = MaterialTheme.typography.titleMedium) }
}

private const val PAGE_SWIPE = 24
private const val TITLE_INSET = 36
private const val NAV_HEIGHT = 32
private const val NAV_WIDTH = 40
private const val BACK_WIDTH = 64
