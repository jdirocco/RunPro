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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.runpro.core.model.DisplayTheme
import com.runpro.core.sync.strava.StravaConfig
import com.runpro.mobile.guide.GuideDialog
import com.runpro.mobile.guide.TutorialDialog
import com.runpro.mobile.runs.RunsTabScreen
import com.runpro.mobile.strava.StravaScreen
import com.runpro.mobile.theme.PhoneTheme
import com.runpro.mobile.watch.WatchTabScreen
import com.runpro.mobile.workouts.WorkoutsController
import com.runpro.mobile.workouts.WorkoutsTab

/** Single launcher and external-intent owner. The shell never starts a background service. */
class MainActivity : ComponentActivity() {
    private var selectedTab by mutableStateOf(PhoneTab.RUNS)
    private var showTutorial by mutableStateOf(false)
    private var showGuide by mutableStateOf(false)
    private var tutorialStep by mutableIntStateOf(0)
    private lateinit var strava: StravaScreen
    private lateinit var workouts: WorkoutsController

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getPreferences(MODE_PRIVATE)
        val theme = if (prefs.getBoolean(LIGHT_THEME, false)) {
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
        if (savedInstanceState == null) {
            showTutorial = !prefs.getBoolean(TUTORIAL_COMPLETED, false)
            route(intent)
        } else {
            showTutorial = savedInstanceState.getBoolean(STATE_SHOW_TUTORIAL, false)
            showGuide = savedInstanceState.getBoolean(STATE_SHOW_GUIDE, false)
            tutorialStep = savedInstanceState.getInt(STATE_TUTORIAL_STEP, 0)
            workouts.restoreState(savedInstanceState)
        }
        val toggleTheme = {
            prefs.edit {
                putBoolean(LIGHT_THEME, theme != DisplayTheme.LIGHT)
            }
            recreate()
        }
        val completeTutorial = {
            prefs.edit { putBoolean(TUTORIAL_COMPLETED, true) }
            showTutorial = false
            tutorialStep = 0
        }
        setContent {
            PhoneTheme(theme) {
                PhoneActivityContent(
                    theme = theme,
                    selectedTab = selectedTab,
                    strava = strava,
                    workouts = workouts,
                    showGuide = showGuide,
                    showTutorial = showTutorial,
                    tutorialStep = tutorialStep,
                    onSelectTab = { selectedTab = it },
                    onToggleTheme = toggleTheme,
                    onOpenGuide = { showGuide = true },
                    onDismissGuide = { showGuide = false },
                    onReplayTutorial = {
                        showGuide = false
                        tutorialStep = 0
                        showTutorial = true
                    },
                    onTutorialStepChange = { tutorialStep = it },
                    onFinishTutorial = completeTutorial
                )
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
        outState.putBoolean(STATE_SHOW_TUTORIAL, showTutorial)
        outState.putBoolean(STATE_SHOW_GUIDE, showGuide)
        outState.putInt(STATE_TUTORIAL_STEP, tutorialStep)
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

    internal companion object {
        const val TAB = "phoneTab"
        const val LIGHT_THEME = "lightTheme"
        const val TUTORIAL_COMPLETED = "tutorialCompleted"
        const val STATE_SHOW_TUTORIAL = "showTutorial"
        const val STATE_SHOW_GUIDE = "showGuide"
        const val STATE_TUTORIAL_STEP = "tutorialStep"
    }
}

@Suppress("LongParameterList")
@Composable
private fun PhoneActivityContent(
    theme: DisplayTheme,
    selectedTab: PhoneTab,
    strava: StravaScreen,
    workouts: WorkoutsController,
    showGuide: Boolean,
    showTutorial: Boolean,
    tutorialStep: Int,
    onSelectTab: (PhoneTab) -> Unit,
    onToggleTheme: () -> Unit,
    onOpenGuide: () -> Unit,
    onDismissGuide: () -> Unit,
    onReplayTutorial: () -> Unit,
    onTutorialStepChange: (Int) -> Unit,
    onFinishTutorial: () -> Unit
) {
    PhoneShell(
        theme = theme,
        selected = selectedTab,
        actions = PhoneShellActions(
            onSelectTab = onSelectTab,
            onToggleTheme = onToggleTheme,
            onOpenGuide = onOpenGuide
        ),
        hideChromeOnIme = selectedTab == PhoneTab.WORKOUTS && workouts.editor != null
    ) { contentModifier ->
        when (selectedTab) {
            PhoneTab.RUNS -> RunsTabScreen(strava, contentModifier)

            PhoneTab.WORKOUTS -> WorkoutsTab(workouts, contentModifier)

            PhoneTab.WATCH -> WatchTabScreen(
                onTogglePhoneTheme = onToggleTheme,
                modifier = contentModifier
            )
        }
    }
    if (showGuide) {
        GuideDialog(
            onDismiss = onDismissGuide,
            onReplayTutorial = onReplayTutorial
        )
    }
    if (showTutorial) {
        TutorialDialog(
            step = tutorialStep,
            onStepChange = onTutorialStepChange,
            onFinish = onFinishTutorial
        )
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
    hideChromeOnIme: Boolean = false,
    content: @Composable (Modifier) -> Unit
) {
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showTopBar = !(hideChromeOnIme && imeVisible)
    val showBottomBar = !imeVisible
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            if (showTopBar) {
                PhoneTopBar(
                    theme = theme,
                    onToggleTheme = actions.onToggleTheme,
                    onOpenGuide = actions.onOpenGuide
                )
            }
        },
        bottomBar = {
            if (showBottomBar) {
                PhoneBottomBar(
                    selected = selected,
                    onSelect = actions.onSelectTab
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (showTopBar) Modifier else Modifier.statusBarsPadding())
                .padding(padding)
                .consumeWindowInsets(padding)
        ) {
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
