package com.runpro.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import com.runpro.core.model.DisplayTheme
import com.runpro.core.sync.strava.StravaConfig
import com.runpro.mobile.strava.StravaScreen
import com.runpro.mobile.theme.PhoneTheme
import com.runpro.mobile.watch.WatchTabScreen
import com.runpro.mobile.workouts.WorkoutsController
import com.runpro.mobile.workouts.WorkoutsTab

/** Single launcher and external-intent owner. The shell never starts a background service. */
class MainActivity : ComponentActivity() {
    private var selectedTab by mutableStateOf(PhoneTab.RUNS)
    private lateinit var strava: StravaScreen
    private lateinit var workouts: WorkoutsController

    override fun onCreate(savedInstanceState: Bundle?) {
        val theme = if (getPreferences(MODE_PRIVATE).getBoolean(LIGHT_THEME, false)) {
            DisplayTheme.LIGHT
        } else {
            DisplayTheme.DARK
        }
        setTheme(if (theme == DisplayTheme.LIGHT) R.style.PhoneTheme_Light else R.style.PhoneTheme)
        super.onCreate(savedInstanceState)
        selectedTab = savedInstanceState?.getString(TAB)?.let { name ->
            PhoneTab.entries.firstOrNull { it.name == name }
        } ?: PhoneTab.RUNS
        strava = StravaScreen(this) { selectedTab = PhoneTab.WORKOUTS }
        workouts = WorkoutsController(this)
        // A share is imported once: after recreation it is already in the library.
        if (savedInstanceState == null) route(intent) else workouts.restoreState(savedInstanceState)
        setContent {
            PhoneTheme(theme) {
                PhoneShell(selectedTab, { selectedTab = it }, strava.view, workouts) {
                    getPreferences(MODE_PRIVATE).edit {
                        putBoolean(LIGHT_THEME, theme != DisplayTheme.LIGHT)
                    }
                    recreate()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        strava.onResume()
    }

    override fun onStop() {
        workouts.flush()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route(intent)
    }

    private fun route(incoming: Intent?) {
        when {
            isOAuthCallback(incoming) -> {
                selectedTab = PhoneTab.RUNS
                strava.completeOAuth(requireNotNull(incoming))
            }

            isWorkoutIntent(incoming) -> {
                selectedTab = PhoneTab.WORKOUTS
                workouts.import(requireNotNull(incoming))
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(TAB, selectedTab.name)
        workouts.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        strava.close()
        workouts.close()
        super.onDestroy()
    }

    private fun isWorkoutIntent(incoming: Intent?): Boolean = when (incoming?.action) {
        Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> true
        Intent.ACTION_VIEW -> incoming.data?.scheme in setOf("content", "file")
        else -> false
    }

    private fun isOAuthCallback(incoming: Intent?): Boolean =
        incoming?.action == Intent.ACTION_VIEW &&
            incoming.data?.let { uri ->
                uri.scheme.equals(StravaConfig.CALLBACK_SCHEME, ignoreCase = true) &&
                    uri.host.equals(BuildConfig.STRAVA_CALLBACK_HOST, ignoreCase = true) &&
                    uri.path == "/oauth/callback"
            } == true

    private companion object {
        const val TAB = "phoneTab"
        const val LIGHT_THEME = "lightTheme"
    }
}

internal enum class PhoneTab(val label: Int) {
    RUNS(R.string.phone_runs),
    WORKOUTS(R.string.phone_workouts),
    WATCH(R.string.phone_watch)
}

@Composable
private fun PhoneTabButton(
    tab: PhoneTab,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier
) {
    androidx.compose.foundation.layout.Box(
        modifier.heightIn(min = 56.dp).selectable(selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(tab.label),
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        )
    }
}

@Composable
private fun PhoneShell(
    selected: PhoneTab,
    onSelect: (PhoneTab) -> Unit,
    runsView: android.view.View,
    workouts: WorkoutsController,
    onToggleTheme: () -> Unit
) {
    Scaffold(
        bottomBar = {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup()) {
                PhoneTab.entries.forEach { tab ->
                    PhoneTabButton(
                        tab = tab,
                        selected = selected == tab,
                        onClick = { onSelect(tab) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    ) { padding ->
        when (selected) {
            PhoneTab.RUNS -> AndroidView(
                factory = { runsView },
                modifier = Modifier.fillMaxSize().padding(padding)
            )

            PhoneTab.WORKOUTS -> WorkoutsTab(workouts, Modifier.fillMaxSize().padding(padding))

            PhoneTab.WATCH -> WatchTabScreen(
                onTogglePhoneTheme = onToggleTheme,
                modifier = Modifier.fillMaxSize().padding(padding)
            )
        }
    }
}
