@file:Suppress("MagicNumber") // ARGB colour tokens.

package com.runpro.mobile.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import com.runpro.core.model.DisplayTheme

/**
 * OLED-friendly dark theme: pure #000000 canvas with distinct elevated container surfaces,
 * crisp outlines, and high-contrast foreground tokens aligned with RunPro's watch palette.
 */
private val PhoneDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF8CE63C),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF1B310B),
    onPrimaryContainer = Color(0xFFC7F992),
    inversePrimary = Color(0xFF0B5D27),
    secondary = Color(0xFFDCE3EC),
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF1E2530),
    onSecondaryContainer = Color(0xFFF0F4F8),
    tertiary = Color(0xFF5AC8FA),
    onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF0B2A3C),
    onTertiaryContainer = Color(0xFFC8EEFF),
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF1C212A),
    onSurfaceVariant = Color(0xFFB4BDC9),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFF0F4F8),
    inverseOnSurface = Color(0xFF0B0D10),
    error = Color(0xFFFF6B6B),
    onError = Color.Black,
    errorContainer = Color(0xFF3D0F12),
    onErrorContainer = Color(0xFFFFD6D6),
    outline = Color(0xFF424A56),
    outlineVariant = Color(0xFF2A303A),
    scrim = Color.Black,
    surfaceBright = Color(0xFF222730),
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0F1216),
    surfaceContainer = Color(0xFF161A20),
    surfaceContainerHigh = Color(0xFF222730),
    surfaceContainerHighest = Color(0xFF2C323E)
)

/** High-contrast light theme: pure #FFFFFF canvas with cool elevated surfaces and crisp borders. */
private val PhoneLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF0B5D27),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7F2DF),
    onPrimaryContainer = Color(0xFF063315),
    inversePrimary = Color(0xFF8CE63C),
    secondary = Color(0xFF2C3440),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE5E9F0),
    onSecondaryContainer = Color(0xFF0B0D10),
    tertiary = Color(0xFF00529B),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD6EAFF),
    onTertiaryContainer = Color(0xFF002B52),
    background = Color.White,
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFE5E9F0),
    onSurfaceVariant = Color(0xFF47515E),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFF161A20),
    inverseOnSurface = Color.White,
    error = Color(0xFFA8101A),
    onError = Color.White,
    errorContainer = Color(0xFFFCE3E5),
    onErrorContainer = Color(0xFF63080E),
    outline = Color(0xFF8C96A5),
    outlineVariant = Color(0xFFC2C9D2),
    scrim = Color.Black,
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFE5E9F0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF5F7FA),
    surfaceContainer = Color(0xFFECEFF3),
    surfaceContainerHigh = Color(0xFFDDE2E9),
    surfaceContainerHighest = Color(0xFFD0D7E0)
)

internal fun phoneColors(theme: DisplayTheme): ColorScheme =
    if (theme == DisplayTheme.DARK) PhoneDarkColorScheme else PhoneLightColorScheme

private val PhoneTypography = Typography().let { base ->
    fun TextStyle.tabular() = copy(fontFeatureSettings = "tnum")
    base.copy(
        displayLarge = base.displayLarge.tabular(),
        displayMedium = base.displayMedium.tabular(),
        displaySmall = base.displaySmall.tabular(),
        headlineLarge = base.headlineLarge.tabular(),
        headlineMedium = base.headlineMedium.tabular(),
        headlineSmall = base.headlineSmall.tabular(),
        titleLarge = base.titleLarge.tabular(),
        titleMedium = base.titleMedium.tabular(),
        titleSmall = base.titleSmall.tabular(),
        bodyLarge = base.bodyLarge.tabular(),
        bodyMedium = base.bodyMedium.tabular(),
        bodySmall = base.bodySmall.tabular(),
        labelLarge = base.labelLarge.tabular(),
        labelMedium = base.labelMedium.tabular(),
        labelSmall = base.labelSmall.tabular()
    )
}

@Composable
internal fun PhoneTheme(theme: DisplayTheme, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = phoneColors(theme), typography = PhoneTypography, content = content)
}
