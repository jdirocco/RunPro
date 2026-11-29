package com.runpro.wear.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.wear.compose.material3.LocalContentColor
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import com.runpro.core.model.DisplayTheme

internal val LocalRunProPalette = staticCompositionLocalOf { RunProDarkPalette }
internal val LocalDisplayTheme = staticCompositionLocalOf { DisplayTheme.DARK }

/** Accessor for RunPro's theme tokens inside any composable wrapped in [RunProTheme]. */
object RunProTheme {
    val palette: RunProPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalRunProPalette.current

    val displayTheme: DisplayTheme
        @Composable
        @ReadOnlyComposable
        get() = LocalDisplayTheme.current
}

/**
 * Single theme entry point for every RunPro Wear OS screen.
 * Wear OS is dark-first ([DisplayTheme.DARK] by default); [DisplayTheme.LIGHT] is an explicit
 * sunlight option and is never used in ambient/AOD mode.
 */
@Composable
fun RunProTheme(theme: DisplayTheme = DisplayTheme.DARK, content: @Composable () -> Unit) {
    val colorScheme = when (theme) {
        DisplayTheme.DARK -> RunProDarkColorScheme
        DisplayTheme.LIGHT -> RunProLightColorScheme
    }
    val palette = when (theme) {
        DisplayTheme.DARK -> RunProDarkPalette
        DisplayTheme.LIGHT -> RunProLightPalette
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = RunProTypography,
        shapes = RunProShapes
    ) {
        CompositionLocalProvider(
            LocalContentColor provides colorScheme.onBackground,
            LocalRunProPalette provides palette,
            LocalDisplayTheme provides theme,
            content = content
        )
    }
}

/**
 * Opaque themed screen root. Guarantees a solid #000000 (Dark) or #FFFFFF (Light) canvas edge to
 * edge instead of letting the window background bleed through [ScreenScaffold].
 */
@Composable
fun RunProScaffold(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    ScreenScaffold(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Box(modifier = Modifier.fillMaxSize(), content = content)
    }
}
