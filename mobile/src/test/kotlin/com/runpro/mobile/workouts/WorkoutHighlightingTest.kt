package com.runpro.mobile.workouts

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live highlighting of the phone editor (#226): token colours and error-line backgrounds, text unchanged. */
class WorkoutHighlightingTest {
    private val colors = SyntaxColors.DARK

    @Test
    fun `unchanged text reuses the highlighted result and changed text invalidates it`() {
        val transformation = WorkoutHighlightTransformation(emptySet(), colors)
        val first = transformation.filter(AnnotatedString("- 10m"))
        assertSame(first, transformation.filter(AnnotatedString("- 10m")))
        val edited = transformation.filter(AnnotatedString("- 20m"))
        assertNotSame(first, edited)
        assertEquals("- 20m", edited.text.text)
        assertNotSame(edited, transformation.filter(AnnotatedString("- 10m")))
    }

    @Test
    fun `new errors or theme cannot reuse stale highlighting`() {
        val text = AnnotatedString("- 10m")
        val plain = WorkoutHighlightTransformation(emptySet(), colors).filter(text)
        val error = WorkoutHighlightTransformation(setOf(1), colors).filter(text)
        assertTrue(error.text.spanStyles.any { it.item.background == colors.errorLine })
        assertTrue(plain.text.spanStyles.none { it.item.background == colors.errorLine })
        val light = WorkoutHighlightTransformation(emptySet(), SyntaxColors.LIGHT).filter(text)
        assertNotSame(plain, light)
        assertTrue(light.text.spanStyles.any { it.item.color == SyntaxColors.LIGHT.bullet })
    }

    @Test
    fun `tokens get their colour and the text is unchanged`() {
        val text = "Main 2x\n- Fast 1km Z4 HR 180spm 250W"
        val highlighted = highlightWorkout(text, emptySet(), colors)
        assertEquals(text, highlighted.text)
        val colorAt = { word: String ->
            val start = text.indexOf(word)
            highlighted.spanStyles.single {
                it.start == start &&
                    it.item.color != androidx.compose.ui.graphics.Color.Unspecified
            }
                .item.color
        }
        assertEquals(colors.repeat, colorAt("Main 2x"))
        assertEquals(colors.cue, colorAt("Fast"))
        assertEquals(colors.end, colorAt("1km"))
        assertEquals(colors.target, colorAt("Z4"))
        assertEquals(colors.target, colorAt("HR"))
        assertEquals(colors.cadence, colorAt("180spm"))
        assertEquals(colors.unknown, colorAt("250W"))
    }

    @Test
    fun `error lines get a background over the whole line`() {
        val text = "- 10m\n- 10m 250W\n\n- 5m"
        val highlighted = highlightWorkout(text, setOf(2, 3), colors)
        val backgrounds = highlighted.spanStyles.filter { it.item.background == colors.errorLine }
        assertEquals(listOf(6 to 16), backgrounds.map { it.start to it.end })
    }

    @Test
    fun `the visual transformation keeps offsets one to one`() {
        val transformed = WorkoutHighlightTransformation(
            emptySet(),
            colors
        ).filter(AnnotatedString("- 1km"))
        assertTrue(transformed.offsetMapping === OffsetMapping.Identity)
        assertEquals("- 1km", transformed.text.text)
    }
}
