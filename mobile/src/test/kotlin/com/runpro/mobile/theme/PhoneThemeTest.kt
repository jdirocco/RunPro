package com.runpro.mobile.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.runpro.core.model.DisplayTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneThemeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `dark and light themes use opaque black or white with high contrast text`() {
        DisplayTheme.entries.forEach { theme ->
            val colors = phoneColors(theme)
            assertEquals(
                if (theme ==
                    DisplayTheme.DARK
                ) {
                    Color.Black
                } else {
                    Color.White
                },
                colors.background
            )
            assertEquals(colors.background, colors.surface)
            listOf(colors.onBackground, colors.onSurface, colors.primary).forEach { foreground ->
                val contrast =
                    (maxOf(foreground.luminance(), colors.background.luminance()) + 0.05f) /
                        (minOf(foreground.luminance(), colors.background.luminance()) + 0.05f)
                assertTrue("Text contrast $contrast for $theme", contrast >= 7f)
            }
        }
    }

    @Test
    fun `all typography styles use tabular figures`() {
        var typography: Typography? = null
        compose.setContent {
            PhoneTheme(DisplayTheme.DARK) { typography = MaterialTheme.typography }
        }
        compose.waitForIdle()
        val styles = requireNotNull(typography).run {
            listOf(
                displayLarge,
                displayMedium,
                displaySmall,
                headlineLarge,
                headlineMedium,
                headlineSmall,
                titleLarge,
                titleMedium,
                titleSmall,
                bodyLarge,
                bodyMedium,
                bodySmall,
                labelLarge,
                labelMedium,
                labelSmall
            )
        }
        styles.forEach { assertEquals("tnum", it.fontFeatureSettings) }
    }
}
