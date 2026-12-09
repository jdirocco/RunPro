package com.runpro.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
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
import androidx.core.os.BundleCompat
import com.runpro.core.model.DisplayTheme
import com.runpro.core.sync.strava.StravaConfig
import com.runpro.mobile.strava.StravaScreen
import com.runpro.mobile.theme.PhoneTheme
import com.runpro.mobile.workouts.WorkoutShareScreen

/** Single launcher and external-intent owner. The shell never starts a background service. */
class MainActivity : ComponentActivity() {
    private var selectedTab by mutableStateOf(PhoneTab.RUNS)
    private lateinit var strava: StravaScreen
    private lateinit var workouts: WorkoutShareScreen
    private var workoutIntent: Intent? = null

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
        workouts = WorkoutShareScreen(this)
        if (savedInstanceState == null) {
            route(intent)
        } else {
            workoutIntent = BundleCompat.getParcelable(
                savedInstanceState,
                WORKOUT_INTENT,
                Intent::class.java
            )
            workouts.loadIntent(workoutIntent)
        }
        setContent {
            PhoneTheme(theme) {
                PhoneShell(selectedTab, { selectedTab = it }, strava.view, workouts.view) {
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
                if (workoutIntent == null) workouts.loadIntent(null)
            }

            isWorkoutIntent(incoming) -> {
                selectedTab = PhoneTab.WORKOUTS
                workoutIntent = incoming
                workouts.loadIntent(incoming)
            }

            else -> workouts.loadIntent(workoutIntent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(TAB, selectedTab.name)
        outState.putParcelable(WORKOUT_INTENT, workoutIntent)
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
        const val WORKOUT_INTENT = "workoutIntent"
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
    workoutsView: android.view.View,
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

            PhoneTab.WORKOUTS -> AndroidView(
                factory = { workoutsView },
                modifier = Modifier.fillMaxSize().padding(padding)
            )

            PhoneTab.WATCH -> Column(
                Modifier.fillMaxSize().padding(padding).padding(24.dp)
            ) {
                Text(
                    stringResource(R.string.phone_watch_title),
                    style = MaterialTheme.typography.headlineMedium
                )
                Spacer(Modifier.size(16.dp))
                Text(stringResource(R.string.phone_watch_hint))
                Spacer(Modifier.size(16.dp))
                Button(onClick = onToggleTheme) {
                    Text(stringResource(R.string.phone_toggle_theme))
                }
            }
        }
    }
}
