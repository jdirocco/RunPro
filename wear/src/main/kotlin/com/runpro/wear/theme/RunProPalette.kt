@file:Suppress("MagicNumber")

package com.runpro.wear.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme

/**
 * Semantic and zone colours that extend Wear Material 3's [ColorScheme].
 * Every foreground token is tuned for WCAG AAA (>= 7:1) on primary text and >= 4.5:1 on labels
 * and zone accents against its theme background (verified in RunProThemeTest).
 */
@Immutable
data class RunProPalette(
    val positive: Color,
    val positiveContainer: Color,
    val onPositiveContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color,
    val info: Color,
    val infoContainer: Color,
    val onInfoContainer: Color,
    val previousLapContainer: Color,
    val onPreviousLapContainer: Color,
    val labelMuted: Color,
    val divider: Color,
    val zones: List<Color>
) {
    /** Returns the accent colour for a 1-based HR or pace zone (1..5), or null outside that range. */
    fun zoneColor(zone: Int?): Color? = zone?.takeIf { it in 1..zones.size }?.let { zones[it - 1] }
}

/** OLED-friendly default theme: pure #000000 canvas, pure #FFFFFF values, targeted accents. */
internal val RunProDarkColorScheme = ColorScheme(
    primary = Color(0xFF8CE63C),
    primaryDim = Color(0xFF6BBF24),
    primaryContainer = Color(0xFF1B310B),
    onPrimary = Color(0xFF000000),
    onPrimaryContainer = Color(0xFFC7F992),
    secondary = Color(0xFFDCE3EC),
    secondaryDim = Color(0xFFB4BDC9),
    secondaryContainer = Color(0xFF1E2530),
    onSecondary = Color(0xFF000000),
    onSecondaryContainer = Color(0xFFF0F4F8),
    tertiary = Color(0xFF5AC8FA),
    tertiaryDim = Color(0xFF38A5D8),
    tertiaryContainer = Color(0xFF0B2A3C),
    onTertiary = Color(0xFF000000),
    onTertiaryContainer = Color(0xFFC8EEFF),
    surfaceContainerLow = Color(0xFF0F1216),
    surfaceContainer = Color(0xFF161A20),
    surfaceContainerHigh = Color(0xFF222730),
    onSurface = Color(0xFFFFFFFF),
    onSurfaceVariant = Color(0xFFB4BDC9),
    outline = Color(0xFF424A56),
    outlineVariant = Color(0xFF2A303A),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    error = Color(0xFFFF6B6B),
    errorDim = Color(0xFFE05252),
    errorContainer = Color(0xFF3D0F12),
    onError = Color(0xFF000000),
    onErrorContainer = Color(0xFFFFD6D6)
)

/** High-visibility sunlight theme: pure #FFFFFF canvas, deep anthracite #0B0D10 values. */
internal val RunProLightColorScheme = ColorScheme(
    primary = Color(0xFF0B5D27),
    primaryDim = Color(0xFF08471D),
    primaryContainer = Color(0xFFD7F2DF),
    onPrimary = Color(0xFFFFFFFF),
    onPrimaryContainer = Color(0xFF063315),
    secondary = Color(0xFF2C3440),
    secondaryDim = Color(0xFF1D232B),
    secondaryContainer = Color(0xFFE5E9F0),
    onSecondary = Color(0xFFFFFFFF),
    onSecondaryContainer = Color(0xFF0B0D10),
    tertiary = Color(0xFF00529B),
    tertiaryDim = Color(0xFF003E75),
    tertiaryContainer = Color(0xFFD6EAFF),
    onTertiary = Color(0xFFFFFFFF),
    onTertiaryContainer = Color(0xFF002B52),
    surfaceContainerLow = Color(0xFFF5F7FA),
    surfaceContainer = Color(0xFFECEFF3),
    surfaceContainerHigh = Color(0xFFDDE2E9),
    onSurface = Color(0xFF0B0D10),
    onSurfaceVariant = Color(0xFF47515E),
    outline = Color(0xFF8C96A5),
    outlineVariant = Color(0xFFC2C9D2),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0B0D10),
    error = Color(0xFFA8101A),
    errorDim = Color(0xFF8A0C14),
    errorContainer = Color(0xFFFCE3E5),
    onError = Color(0xFFFFFFFF),
    onErrorContainer = Color(0xFF63080E)
)

internal val RunProDarkPalette = RunProPalette(
    positive = Color(0xFF5CE072),
    positiveContainer = Color(0xFF0E2B14),
    onPositiveContainer = Color(0xFFC8FAD0),
    warning = Color(0xFFFFC233),
    warningContainer = Color(0xFF332400),
    onWarningContainer = Color(0xFFFFE5A3),
    danger = Color(0xFFFF6B6B),
    dangerContainer = Color(0xFF3D0F12),
    onDangerContainer = Color(0xFFFFD6D6),
    info = Color(0xFF5AC8FA),
    infoContainer = Color(0xFF0B2A3C),
    onInfoContainer = Color(0xFFC8EEFF),
    previousLapContainer = Color(0xFF2B1438),
    onPreviousLapContainer = Color(0xFFEAD6FF),
    labelMuted = Color(0xFFB4BDC9),
    divider = Color(0xFF2E3540),
    zones = listOf(
        Color(0xFF94A3B8), // Z1 Recovery: cool slate
        Color(0xFF38BDF8), // Z2 Aerobic: sky blue
        Color(0xFF4ADE80), // Z3 Tempo: athletic green
        Color(0xFFFB923C), // Z4 Threshold: warm orange
        Color(0xFFFF6673) // Z5 VO2 Max: vivid coral red
    )
)

internal val RunProLightPalette = RunProPalette(
    positive = Color(0xFF0B5D27),
    positiveContainer = Color(0xFFD7F2DF),
    onPositiveContainer = Color(0xFF063315),
    warning = Color(0xFF824600),
    warningContainer = Color(0xFFFFECC2),
    onWarningContainer = Color(0xFF4A2700),
    danger = Color(0xFFA8101A),
    dangerContainer = Color(0xFFFCE3E5),
    onDangerContainer = Color(0xFF63080E),
    info = Color(0xFF00529B),
    infoContainer = Color(0xFFD6EAFF),
    onInfoContainer = Color(0xFF002B52),
    previousLapContainer = Color(0xFFEFE2FF),
    onPreviousLapContainer = Color(0xFF3A1554),
    labelMuted = Color(0xFF47515E),
    divider = Color(0xFFC2C9D2),
    zones = listOf(
        Color(0xFF475569), // Z1 Recovery: slate grey
        Color(0xFF0369A1), // Z2 Aerobic: cobalt blue
        Color(0xFF157347), // Z3 Tempo: emerald green
        Color(0xFFA16207), // Z4 Threshold: warm golden amber
        Color(0xFFC41230) // Z5 VO2 Max: vivid crimson red
    )
)
