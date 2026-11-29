@file:Suppress("MagicNumber")

package com.runpro.wear.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Shapes

/**
 * Flat geometric shapes: crisp corners, no blur, no translucent surfaces or heavy gradients.
 */
internal val RunProShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/**
 * Spacing and ergonomics tokens for glanceable Wear OS layouts and moving-arm touch targets.
 */
internal object RunProSpacing {
    val hairline = 1.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp

    /** Separation between essential run controls (Lap, Pause/Resume, Stop) to prevent stray taps. */
    val controlGap = 10.dp

    /** Minimum touch target height (>= 48 dp WCAG/Wear ergonomic floor) for Pause, Stop and Lap. */
    val minTouchTarget = 52.dp

    /** Thin geometric zone indicator bar under HR/pace fields. */
    val zoneBarWidth = 28.dp
    val zoneBarHeight = 3.dp

    /** Crisp flat border width for critical banners and overlays. */
    val accentBorder = 2.dp
    val overlayAccentBar = 5.dp
}
