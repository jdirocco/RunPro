package com.runpro.mobile.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.runpro.core.model.DisplayTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
                if (theme == DisplayTheme.DARK) Color.Black else Color.White,
                colors.background
            )
            assertEquals(colors.background, colors.surface)
            assertEquals(Color.Transparent, colors.surfaceTint)
            listOf(colors.onBackground, colors.onSurface, colors.primary).forEach { foreground ->
                val ratio = contrastRatio(foreground, colors.background)
                assertTrue("Text contrast $ratio for $theme", ratio >= 7f)
            }
        }
    }

    @Test
    fun `surface hierarchy tokens are distinct and ordered in both dark and light themes`() {
        val dark = phoneColors(DisplayTheme.DARK)
        assertEquals(dark.background, dark.surfaceContainerLowest)
        assertTrue(dark.surfaceContainerLow.luminance() > dark.background.luminance())
        assertTrue(dark.surfaceContainer.luminance() > dark.surfaceContainerLow.luminance())
        assertTrue(dark.surfaceContainerHigh.luminance() > dark.surfaceContainer.luminance())
        assertTrue(dark.surfaceContainerHighest.luminance() > dark.surfaceContainerHigh.luminance())
        assertNotEquals(dark.background, dark.surfaceVariant)
        assertNotEquals(dark.outline, dark.outlineVariant)
        assertNotEquals(dark.background, dark.outlineVariant)

        val light = phoneColors(DisplayTheme.LIGHT)
        assertEquals(light.background, light.surfaceContainerLowest)
        assertTrue(light.surfaceContainerLow.luminance() < light.background.luminance())
        assertTrue(light.surfaceContainer.luminance() < light.surfaceContainerLow.luminance())
        assertTrue(light.surfaceContainerHigh.luminance() < light.surfaceContainer.luminance())
        assertTrue(
            light.surfaceContainerHighest.luminance() < light.surfaceContainerHigh.luminance()
        )
        assertNotEquals(light.background, light.surfaceVariant)
        assertNotEquals(light.outline, light.outlineVariant)
        assertNotEquals(light.background, light.outlineVariant)
    }

    @Test
    fun `secondary, variant, container, and error token pairs meet WCAG AA contrast`() {
        DisplayTheme.entries.forEach { theme ->
            val colors = phoneColors(theme)
            val pairs = listOf(
                "onSurface on surfaceContainer" to (colors.onSurface to colors.surfaceContainer),
                "primary on surfaceContainer" to (colors.primary to colors.surfaceContainer),
                "onSurfaceVariant on background" to (colors.onSurfaceVariant to colors.background),
                "onSurfaceVariant on surfaceContainer" to
                    (colors.onSurfaceVariant to colors.surfaceContainer),
                "onSurfaceVariant on surfaceVariant" to
                    (colors.onSurfaceVariant to colors.surfaceVariant),
                "onPrimary on primary" to (colors.onPrimary to colors.primary),
                "onPrimaryContainer on primaryContainer" to
                    (colors.onPrimaryContainer to colors.primaryContainer),
                "secondary on background" to (colors.secondary to colors.background),
                "onSecondary on secondary" to (colors.onSecondary to colors.secondary),
                "onSecondaryContainer on secondaryContainer" to
                    (colors.onSecondaryContainer to colors.secondaryContainer),
                "error on background" to (colors.error to colors.background),
                "error on surfaceContainer" to (colors.error to colors.surfaceContainer),
                "onError on error" to (colors.onError to colors.error),
                "onErrorContainer on errorContainer" to
                    (colors.onErrorContainer to colors.errorContainer)
            )
            pairs.forEach { (label, pair) ->
                val ratio = contrastRatio(pair.first, pair.second)
                assertTrue("$label contrast $ratio in $theme", ratio >= 4.5f)
            }
        }
    }

    @Test
    fun `PhoneTheme applies complete dark and light color schemes in Compose`() {
        var currentTheme by mutableStateOf(DisplayTheme.DARK)
        var applied: ColorScheme? = null
        compose.setContent {
            PhoneTheme(currentTheme) { applied = MaterialTheme.colorScheme }
        }
        DisplayTheme.entries.forEach { theme ->
            currentTheme = theme
            compose.waitForIdle()
            val scheme = requireNotNull(applied)
            val expected = phoneColors(theme)
            assertEquals(expected.background, scheme.background)
            assertEquals(expected.surfaceContainer, scheme.surfaceContainer)
            assertEquals(expected.surfaceContainerHigh, scheme.surfaceContainerHigh)
            assertEquals(expected.surfaceVariant, scheme.surfaceVariant)
            assertEquals(expected.onSurfaceVariant, scheme.onSurfaceVariant)
            assertEquals(expected.outline, scheme.outline)
            assertEquals(expected.outlineVariant, scheme.outlineVariant)
            assertEquals(expected.secondary, scheme.secondary)
            assertEquals(expected.error, scheme.error)
            assertEquals(expected.errorContainer, scheme.errorContainer)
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

    private fun contrastRatio(foreground: Color, background: Color): Float =
        (maxOf(foreground.luminance(), background.luminance()) + 0.05f) /
            (minOf(foreground.luminance(), background.luminance()) + 0.05f)
}
