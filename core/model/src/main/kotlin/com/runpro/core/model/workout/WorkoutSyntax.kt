package com.runpro.core.model.workout

/** Highlighting class of a [SyntaxToken] (#226, the phone editor's port of `web/workout-editor/`). */
enum class SyntaxKind {
    /** `name: <text>` line. */
    NAME,

    /** Section header line (`Warmup`, `Main set`). */
    HEADER,

    /** Repeat header line (`4x`, `Main Set 4x`). */
    REPEAT,

    /** The `-` that starts a step. */
    BULLET,

    /** Cue text before the end condition (or a step with no end condition at all). */
    CUE,

    /** Duration, distance or `lap`. */
    END,

    /** HR, pace or bpm target, including its `HR`/`LTHR`/`Pace` keyword. */
    TARGET,

    /** Cadence in spm/rpm. */
    CADENCE,

    /** Text after the end condition that is neither a target nor a cadence. */
    UNKNOWN
}

/** [kind] of the characters [start] until [end] (exclusive) of the whole text. */
data class SyntaxToken(val start: Int, val end: Int, val kind: SyntaxKind)

/** 1-based source line [number], its characters [start] until [end] (exclusive, no terminator). */
data class SourceLine(val number: Int, val start: Int, val end: Int)

/**
 * Classifies workout text for syntax highlighting with the same rules as [WorkoutTextParser]: line kinds from
 * the document structure, step tokens from the end/target/cadence grammar. Values are not range-checked here:
 * `Z9 HR` is still a target, and the parser's error for that line marks it as wrong.
 */
object WorkoutSyntax {
    private val TOKEN = Regex("""\S+""")
    private val NAME = Regex("""^name\s*:.*$""", RegexOption.IGNORE_CASE)
    private val REPEAT = Regex("""^(?:.*\S\s+)?\d+[xX]$""")
    private val TARGET_KINDS = setOf("hr", "lthr", "pace")

    /** Source lines split exactly like [String.lines] (`\r\n`, `\n`, `\r`), numbered like parse errors. */
    fun lines(text: String): List<SourceLine> {
        val result = mutableListOf<SourceLine>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == '\r') {
                result += SourceLine(result.size + 1, start, i)
                if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                start = i + 1
            }
            i++
        }
        result += SourceLine(result.size + 1, start, text.length)
        return result
    }

    /** 1-based number of the line holding [offset]. */
    fun lineAt(text: String, offset: Int): Int =
        lines(text).firstOrNull { offset <= it.end }?.number ?: lines(text).size

    fun tokenize(text: String): List<SyntaxToken> = lines(text).flatMap { line ->
        tokenizeLine(text.substring(line.start, line.end), line.start)
    }

    private fun tokenizeLine(raw: String, offset: Int): List<SyntaxToken> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val start = offset + raw.indexOf(trimmed[0])
        val whole = { kind: SyntaxKind -> listOf(SyntaxToken(start, start + trimmed.length, kind)) }
        return when {
            trimmed.startsWith("-") -> step(raw, start - offset, offset)
            NAME.matches(trimmed) -> whole(SyntaxKind.NAME)
            REPEAT.matches(trimmed) -> whole(SyntaxKind.REPEAT)
            else -> whole(SyntaxKind.HEADER)
        }
    }

    private fun step(raw: String, bullet: Int, offset: Int): List<SyntaxToken> {
        val words = TOKEN.findAll(raw, bullet + 1).map { it.range }.toList()
        val lower = words.map { raw.substring(it.first, it.last + 1).lowercase() }
        val endIndex = lower.indexOfFirst(::isEnd)
        val kinds = Array(words.size) { SyntaxKind.CUE }
        if (endIndex >= 0) {
            kinds[endIndex] = SyntaxKind.END
            var i = endIndex + 1
            while (i < words.size) {
                val keyword = lower.getOrNull(i + 1) in TARGET_KINDS
                when {
                    keyword -> {
                        kinds[i] = SyntaxKind.TARGET
                        kinds[i + 1] = SyntaxKind.TARGET
                        i++
                    }

                    TargetTokens.isBpm(lower[i]) -> kinds[i] = SyntaxKind.TARGET

                    TargetTokens.isCadence(lower[i]) -> kinds[i] = SyntaxKind.CADENCE

                    else -> kinds[i] = SyntaxKind.UNKNOWN
                }
                i++
            }
        }
        return listOf(SyntaxToken(offset + bullet, offset + bullet + 1, SyntaxKind.BULLET)) +
            words.mapIndexed { i, range ->
                SyntaxToken(offset + range.first, offset + range.last + 1, kinds[i])
            }
    }

    /** Same test as [StepLineParser]: the first token that is an end condition, valid or not. */
    private fun isEnd(token: String): Boolean = try {
        EndTokens.parse(token, token) != null
    } catch (_: WorkoutSyntaxException) {
        true
    }
}
