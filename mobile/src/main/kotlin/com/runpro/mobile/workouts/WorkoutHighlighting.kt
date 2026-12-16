@file:Suppress("MagicNumber") // ARGB colour tokens.

package com.runpro.mobile.workouts

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.runpro.core.model.workout.SyntaxKind
import com.runpro.core.model.workout.WorkoutSyntax

/** High-contrast colours of the workout editor, one per [SyntaxKind] plus the error-line background. */
internal data class SyntaxColors(
    val name: Color,
    val header: Color,
    val repeat: Color,
    val bullet: Color,
    val cue: Color,
    val end: Color,
    val target: Color,
    val cadence: Color,
    val unknown: Color,
    val errorLine: Color
) {
    fun of(kind: SyntaxKind): Color = when (kind) {
        SyntaxKind.NAME -> name
        SyntaxKind.HEADER -> header
        SyntaxKind.REPEAT -> repeat
        SyntaxKind.BULLET -> bullet
        SyntaxKind.CUE -> cue
        SyntaxKind.END -> end
        SyntaxKind.TARGET -> target
        SyntaxKind.CADENCE -> cadence
        SyntaxKind.UNKNOWN -> unknown
    }

    companion object {
        val DARK = SyntaxColors(
            name = Color(0xFFFFFFFF),
            header = Color(0xFF8CE63C),
            repeat = Color(0xFFFFC94D),
            bullet = Color(0xFF9E9E9E),
            cue = Color(0xFFD0D0D0),
            end = Color(0xFF6CC8FF),
            target = Color(0xFFFF9EDB),
            cadence = Color(0xFFB9A4FF),
            unknown = Color(0xFFFF6B6B),
            errorLine = Color(0x55FF3B30)
        )
        val LIGHT = SyntaxColors(
            name = Color(0xFF000000),
            header = Color(0xFF0B5D27),
            repeat = Color(0xFF8A5A00),
            bullet = Color(0xFF616161),
            cue = Color(0xFF303030),
            end = Color(0xFF0050A0),
            target = Color(0xFFA0006E),
            cadence = Color(0xFF5A2DB0),
            unknown = Color(0xFFC00000),
            errorLine = Color(0x33FF3B30)
        )
    }
}

/** [text] with a colour per token and a background on every line in [errorLines] (1-based). */
internal fun highlightWorkout(
    text: String,
    errorLines: Set<Int>,
    colors: SyntaxColors
): AnnotatedString = buildAnnotatedString {
    append(text)
    WorkoutSyntax.tokenize(text).forEach { token ->
        val weight = when (token.kind) {
            SyntaxKind.NAME, SyntaxKind.HEADER, SyntaxKind.REPEAT -> FontWeight.Bold
            else -> null
        }
        addStyle(
            SpanStyle(color = colors.of(token.kind), fontWeight = weight),
            token.start,
            token.end
        )
    }
    WorkoutSyntax.lines(text)
        .filter { it.number in errorLines && it.end > it.start }
        .forEach { addStyle(SpanStyle(background = colors.errorLine), it.start, it.end) }
}

/** Live highlighting of the editor field; the text is unchanged, so offsets map one to one. */
internal class WorkoutHighlightTransformation(
    private val errorLines: Set<Int>,
    private val colors: SyntaxColors
) : VisualTransformation {
    private var cachedText: String? = null
    private var cachedResult: TransformedText? = null

    override fun filter(text: AnnotatedString): TransformedText {
        if (cachedText == text.text) return checkNotNull(cachedResult)
        return TransformedText(
            highlightWorkout(text.text, errorLines, colors),
            OffsetMapping.Identity
        )
            .also {
                cachedText = text.text
                cachedResult = it
            }
    }

    override fun equals(other: Any?): Boolean =
        other is WorkoutHighlightTransformation && other.errorLines == errorLines &&
            other.colors == colors

    override fun hashCode(): Int = 31 * errorLines.hashCode() + colors.hashCode()
}
