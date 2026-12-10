package com.runpro.mobile.watch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.runpro.mobile.R

/** Watch data screens sub-screen shared inside [WatchTabScreen]; uses the single config store. */
@Composable
internal fun PhoneDataScreensScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by PhoneWatchConfigSyncer.state.collectAsState()
    LaunchedEffect(Unit) {
        PhoneWatchConfigSyncer.loadSaved(context)
        PhoneWatchConfigSyncer.refresh(context)
    }
    Column(
        modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row {
            TextButton(onBack) { Text(stringResource(R.string.screens_back)) }
            TextButton(
                { PhoneWatchConfigSyncer.refresh(context) },
                enabled = !state.syncing
            ) { Text(stringResource(R.string.screens_refresh)) }
        }
        Text(stringResource(R.string.screens_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(
                when {
                    state.awaitingWatch -> R.string.screens_awaiting_watch
                    state.hasPendingPush -> R.string.screens_pending
                    state.syncing -> R.string.screens_syncing
                    else -> R.string.screens_saved
                }
            )
        )
        if (state.syncError != null) {
            Text(
                stringResource(R.string.screens_sync_failed),
                color = MaterialTheme.colorScheme.error
            )
        }
        DataScreensEditor(
            screens = state.config.dataScreens,
            enabled = !state.awaitingWatch && !state.syncing,
            onEdit = { transform ->
                PhoneWatchConfigSyncer.updateConfig(context) { current ->
                    current.copy(dataScreens = transform(current.dataScreens))
                }
            },
            modifier = Modifier.weight(1f)
        )
    }
}
