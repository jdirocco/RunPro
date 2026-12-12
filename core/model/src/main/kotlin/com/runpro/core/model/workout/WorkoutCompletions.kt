package com.runpro.core.model.workout

/** Replace [start] until [end] (exclusive) with [text]; the caret goes after the inserted text. */
data class TextEdit(val start: Int, val end: Int, val text: String) {
    val caret: Int get() = start + text.length

    fun applyTo(source: String): String = source.replaceRange(start, end, text)
}

/**
 * Where a completion applies at the caret: [prefix] is the part already typed (from [start] to the caret),
 * [end] the end of the token under the caret, [filter] which completions fit there.
 */
data class CompletionContext(
    val start: Int,
    val end: Int,
    val prefix: String,
    val filter: CompletionFilter
)

/** Which completions fit the caret position. */
enum class CompletionFilter {
    /** Anything starting with the prefix. */
    ANY,

    /** Units after a number (`10` → `m`, `km`, `bpm`). */
    UNITS,

    /** `HR` or `Pace` after a zone. */
    ZONE_KEYWORDS,

    /** `HR`, `LTHR` or `Pace` after a percentage. */
    PERCENT_KEYWORDS,

    /** `Pace` after an absolute pace. */
    PACE_KEYWORDS
}

/**
 * Contextual caret completions of the phone editor (#226), ported from the HTML prototype (removed in
 * #268): `Z2 ` offers `HR`/`Pace`, `90-95%` offers `% HR`/`% LTHR`/`% Pace`, a number offers units.
 * Choosing one replaces the whole token under the caret (and an existing target keyword after it).
 */
object WorkoutCompletions {
    private val UNITS = listOf("m", "s", "h", "mtr", "km", "mi", "'", "\"", "lap")
    private val KEYWORDS = listOf("HR", "LTHR", "Pace")
    private val UNIT_FILTER =
        setOf("m", "s", "h", "mtr", "km", "mi", "bpm", "spm", "rpm", "'", "\"")

    /** Every completion, in display order. */
    val ALL: List<String> = UNITS + KEYWORDS +
        (1..5).map { "Z$it HR" } +
        (1..5).map { "Z$it Pace" } +
        listOf(
            "Z2-Z3 HR", "Z2-Z3 Pace", "% HR", "% LTHR", "% Pace", "/km Pace", "/mi Pace",
            "bpm", "<150bpm", ">170bpm", "150-160bpm", "spm", "rpm", "175-185spm",
            "1h2m30s", "1'30\"", "4:10/km Pace", "4:05/km-4:15/km Pace", "5:00 Pace"
        )

    private val TOKEN_BEFORE = Regex("""(?:^|\s)(\S*)$""")
    private val TOKEN_AFTER = Regex("""^\S*""")
    private val TARGET_VALUE = Regex(
        """(?:^|\s)(Z\d+(?:-Z\d+)?|\d+(?:\.\d+)?(?:-\d+(?:\.\d+)?)?%|\d+:\d+(?:/(?:km|mi))?)[ \t]+[a-z]*$""",
        RegexOption.IGNORE_CASE
    )
    private val NUMBER_UNIT = Regex(
        """^(?:[<>]|(?:\d+(?:\.\d+)?[hms])*)\d+(?:\.\d+)?([a-z]*)$""",
        RegexOption.IGNORE_CASE
    )
    private val PERCENT = Regex("""^\d+(?:\.\d+)?(?:-\d+(?:\.\d+)?)?%$""")
    private val PACE = Regex("""^\d+:\d+(/[a-z]*)?$""", RegexOption.IGNORE_CASE)
    private val KEYWORD_CHOICE = Regex("""\b(?:HR|LTHR|Pace)$""", RegexOption.IGNORE_CASE)
    private val KEYWORD_AFTER = Regex("""^[ \t]+(?:HR|LTHR|Pace)\b""", RegexOption.IGNORE_CASE)

    /** Completion context at [caret], or null when the caret is not in the body of a step line. */
    fun context(text: String, caret: Int): CompletionContext? {
        val lineStart = text.lastIndexOfAny(charArrayOf('\n', '\r'), caret - 1) + 1
        val beforeCaret = text.substring(lineStart, caret)
        val bullet = beforeCaret.indexOfFirst { !it.isWhitespace() }
        if (bullet < 0 || beforeCaret[bullet] != '-') return null
        val line = beforeCaret.substring(bullet + 1)
        val end = caret + (TOKEN_AFTER.find(text.substring(caret))?.value?.length ?: 0)
        val token = TOKEN_BEFORE.find(line)?.groupValues?.get(1).orEmpty()
        val (typed, filter) = typed(line, token)
        return CompletionContext(
            caret - typed.length,
            end,
            typed.ifEmpty {
                prefixFor(token)
            },
            filter
        )
    }

    /** The typed part the completion replaces, and which completions fit after [line]. */
    private fun typed(line: String, token: String): Pair<String, CompletionFilter> {
        val target = TARGET_VALUE.find(line)?.groupValues?.get(1)
        val unit = NUMBER_UNIT.matchEntire(token)?.groupValues?.get(1)
        val pace = PACE.matchEntire(token)?.groupValues?.get(1)
        return when {
            target != null -> token to keywordFilter(target)
            unit != null -> unit to CompletionFilter.UNITS
            PERCENT.matches(token) -> "%" to CompletionFilter.ANY
            pace != null -> pace to CompletionFilter.ANY
            else -> token to CompletionFilter.ANY
        }
    }

    /** `90-95%` completes from its `%`; a bare pace offers `/km`, `/mi`. */
    private fun prefixFor(token: String): String = if (PACE.matches(token)) "/" else ""

    private fun keywordFilter(value: String): CompletionFilter = when {
        value.startsWith("z", ignoreCase = true) -> CompletionFilter.ZONE_KEYWORDS
        value.endsWith("%") -> CompletionFilter.PERCENT_KEYWORDS
        else -> CompletionFilter.PACE_KEYWORDS
    }

    /** Completions for [context]; an untyped position offers nothing unless [showAll] is set. */
    fun suggestions(context: CompletionContext, showAll: Boolean = false): List<String> {
        val untyped = context.prefix.isEmpty() && context.filter == CompletionFilter.ANY
        return when {
            showAll -> ALL

            untyped -> emptyList()

            else -> ALL.filter {
                fits(it, context.filter) && it.startsWith(context.prefix, ignoreCase = true)
            }
        }
    }

    private fun fits(choice: String, filter: CompletionFilter): Boolean = when (filter) {
        CompletionFilter.ANY -> true
        CompletionFilter.UNITS -> choice in UNIT_FILTER
        CompletionFilter.ZONE_KEYWORDS -> choice == "HR" || choice == "Pace"
        CompletionFilter.PERCENT_KEYWORDS -> choice in KEYWORDS
        CompletionFilter.PACE_KEYWORDS -> choice == "Pace"
    }

    /** The edit that inserts [choice]; a choice ending in a target keyword also replaces the one there. */
    fun edit(text: String, context: CompletionContext, choice: String): TextEdit {
        var end = context.end
        if (KEYWORD_CHOICE.containsMatchIn(choice)) {
            end += KEYWORD_AFTER.find(text.substring(end))?.value?.length ?: 0
        }
        return TextEdit(context.start, end, choice)
    }
}
