@file:Suppress("MagicNumber") // ARGB colour tokens.

package com.runpro.mobile.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import com.runpro.core.model.DisplayTheme

internal fun phoneColors(theme: DisplayTheme) = if (theme == DisplayTheme.DARK) {
    darkColorScheme(
        background = Color.Black,
        surface = Color.Black,
        onBackground = Color.White,
        onSurface = Color.White,
        primary = Color(0xFF8CE63C),
        onPrimary = Color.Black
    )
} else {
    lightColorScheme(
        background = Color.White,
        surface = Color.White,
        onBackground = Color.Black,
        onSurface = Color.Black,
        primary = Color(0xFF0B5D27),
        onPrimary = Color.White
    )
}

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
