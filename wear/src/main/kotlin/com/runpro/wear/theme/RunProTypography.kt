@file:Suppress("MagicNumber")

package com.runpro.wear.theme

import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Typography

/** OpenType tabular numerals so fast-updating digits (timer, pace, HR) never jitter horizontally. */
internal const val TABULAR_FIGURES = "tnum"

private val NoFontPadding = PlatformTextStyle(includeFontPadding = false)

/**
 * Type scale tuned for small round Wear OS screens and fast glances while running.
 * Uses the system sans-serif family (zero APK font bloat) with tabular figures across all
 * numeric and metric styles.
 */
internal val RunProTypography = Typography(
    defaultFontFamily = FontFamily.SansSerif,
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 44.sp,
        lineHeight = 46.sp,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = TABULAR_FIGURES,
        platformStyle = NoFontPadding
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.25).sp,
        fontFeatureSettings = TABULAR_FIGURES,
        platformStyle = NoFontPadding
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 30.sp,
        fontFeatureSettings = TABULAR_FIGURES,
        platformStyle = NoFontPadding
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.3.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 19.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    bodyExtraSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        fontFeatureSettings = TABULAR_FIGURES
    ),
    numeralExtraLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 46.sp,
        lineHeight = 48.sp,
        fontFeatureSettings = TABULAR_FIGURES,
        platformStyle = NoFontPadding
    ),
    numeralLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 38.sp,
        fontFeatureSettings = TABULAR_FIGURES,
        platformStyle = NoFontPadding
    ),
    numeralMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 28.sp,
        fontFeatureSettings = TABULAR_FIGURES,
        platformStyle = NoFontPadding
    ),
    numeralSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 24.sp,
        fontFeatureSettings = TABULAR_FIGURES,
        platformStyle = NoFontPadding
    ),
    numeralExtraSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = TABULAR_FIGURES,
        platformStyle = NoFontPadding
    )
)

/** Tabular, bold numeric style for data-page metric cells at a layout-fitted size. */
internal fun metricValueStyle(fontSizeSp: Int): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Black,
    fontSize = fontSizeSp.sp,
    lineHeight = (fontSizeSp + 2).sp,
    fontFeatureSettings = TABULAR_FIGURES,
    platformStyle = NoFontPadding
)

/** Discreet, compact label style that never competes with primary metric values. */
internal fun metricLabelStyle(fontSizeSp: Int): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Medium,
    fontSize = fontSizeSp.sp,
    lineHeight = (fontSizeSp + 2).sp,
    letterSpacing = 0.3.sp,
    fontFeatureSettings = TABULAR_FIGURES,
    platformStyle = NoFontPadding
)
