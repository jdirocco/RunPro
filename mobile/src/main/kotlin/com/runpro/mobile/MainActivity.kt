package com.runpro.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
        val toggleTheme = {
            getPreferences(MODE_PRIVATE).edit {
                putBoolean(LIGHT_THEME, theme != DisplayTheme.LIGHT)
            }
            recreate()
        }
        setContent {
            PhoneTheme(theme) {
                PhoneShell(
                    theme = theme,
                    selected = selectedTab,
                    actions = PhoneShellActions(
                        onSelectTab = { selectedTab = it },
                        onToggleTheme = toggleTheme
                    )
                ) { contentModifier ->
                    when (selectedTab) {
                        PhoneTab.RUNS -> AndroidView(
                            factory = { strava.view },
                            modifier = contentModifier
                        )

                        PhoneTab.WORKOUTS -> WorkoutsTab(workouts, contentModifier)

                        PhoneTab.WATCH -> WatchTabScreen(
                            onTogglePhoneTheme = toggleTheme,
                            modifier = contentModifier
                        )
                    }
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

internal enum class PhoneTab(@param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    RUNS(R.string.phone_runs, R.drawable.ic_nav_runs),
    WORKOUTS(R.string.phone_workouts, R.drawable.ic_nav_workouts),
    WATCH(R.string.phone_watch, R.drawable.ic_nav_watch)
}

internal data class PhoneShellActions(
    val onSelectTab: (PhoneTab) -> Unit,
    val onToggleTheme: () -> Unit,
    val onOpenGuide: (() -> Unit)? = null
)

@Composable
internal fun PhoneShell(
    theme: DisplayTheme,
    selected: PhoneTab,
    actions: PhoneShellActions,
    content: @Composable (Modifier) -> Unit
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            PhoneTopBar(
                theme = theme,
                onToggleTheme = actions.onToggleTheme,
                onOpenGuide = actions.onOpenGuide
            )
        },
        bottomBar = {
            PhoneBottomBar(
                selected = selected,
                onSelect = actions.onSelectTab
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            content(Modifier.fillMaxSize())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneTopBar(
    theme: DisplayTheme,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenGuide: (() -> Unit)? = null
) {
    val toggleLabel = stringResource(
        if (theme == DisplayTheme.DARK) {
            R.string.phone_switch_to_light
        } else {
            R.string.phone_switch_to_dark
        }
    )
    val toggleIcon = if (theme == DisplayTheme.DARK) {
        R.drawable.ic_theme_light
    } else {
        R.drawable.ic_theme_dark
    }
    Column(modifier = modifier.fillMaxWidth().testTag("phone_top_bar")) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            },
            actions = {
                IconButton(
                    onClick = onToggleTheme,
                    modifier = Modifier.testTag("phone_theme_toggle")
                ) {
                    Icon(
                        painter = painterResource(toggleIcon),
                        contentDescription = toggleLabel
                    )
                }
                if (onOpenGuide != null) {
                    IconButton(
                        onClick = onOpenGuide,
                        modifier = Modifier.testTag("phone_guide_button")
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_help_guide),
                            contentDescription = stringResource(R.string.phone_open_guide)
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                actionIconContentColor = MaterialTheme.colorScheme.onSurface
            )
        )
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

@Composable
internal fun PhoneBottomBar(
    selected: PhoneTab,
    onSelect: (PhoneTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth().testTag("phone_bottom_bar")) {
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant
        )
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp,
            windowInsets = WindowInsets(0, 0, 0, 0),
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .navigationBarsPadding()
        ) {
            PhoneTab.entries.forEach { tab ->
                NavigationBarItem(
                    selected = selected == tab,
                    onClick = { onSelect(tab) },
                    icon = {
                        Icon(
                            painter = painterResource(tab.icon),
                            contentDescription = null
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(tab.label),
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    alwaysShowLabel = true,
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier.testTag("phone_tab_${tab.name.lowercase()}")
                )
            }
        }
    }
}
