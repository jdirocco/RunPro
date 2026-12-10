package com.runpro.core.model.workout

/** A syntax error at 1-based [line]. */
data class WorkoutParseError(val line: Int, val message: String) {
    override fun toString(): String = "$line: $message"
}

/** A parsed workout, or every error found. A text with any error never yields a partial workout. */
sealed interface WorkoutParseResult {
    data class Success(val workout: StructuredWorkout) : WorkoutParseResult

    data class Failure(val errors: List<WorkoutParseError>) : WorkoutParseResult
}

/**
 * Parses intervals.icu-compatible workout text (plus RunPro extensions) into a [StructuredWorkout].
 * The grammar is documented in `docs/WORKOUT_SYNTAX.md`; `testdata/workouts/` is its conformance
 * suite.
 */
object WorkoutTextParser {
    const val DEFAULT_NAME = "Workout"

    /**
     * [fallbackName] (file name or share title) is used when the text has no `name:` line.
     * [id] defaults to a slug of the workout name.
     */
    fun parse(
        text: String,
        fallbackName: String = DEFAULT_NAME,
        id: String? = null
    ): WorkoutParseResult {
        val document = DocumentParser()
        text.lines().forEachIndexed { index, raw -> document.line(index + 1, raw.trim()) }
        return document.finish(fallbackName.trim().ifEmpty { DEFAULT_NAME }, id)
    }

    /** The default workout id for [name]: lowercase ASCII letters and digits joined by `-`. */
    fun slug(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "workout" }
}

/** Line structure: name, section headers, steps and one-level repeat blocks. */
private class DocumentParser {
    private val errors = mutableListOf<WorkoutParseError>()
    private val items = mutableListOf<WorkoutItem>()
    private var name: String? = null
    private var headerIntensity: StepIntensity? = null
    private var repeat: OpenRepeat? = null
    private var seenContent = false

    private class OpenRepeat(val line: Int, val count: Int, var failed: Boolean) {
        val steps = mutableListOf<WorkoutStep>()
    }

    fun line(number: Int, line: String) {
        val nameMatch = NAME.matchEntire(line)
        val repeatMatch = REPEAT.matchEntire(line)
        when {
            line.isEmpty() -> closeRepeat()

            line.startsWith("-") -> step(number, line.substring(1))

            nameMatch != null -> name(number, nameMatch.groupValues[1].trim())

            repeatMatch != null -> openRepeat(
                number,
                repeatMatch.groupValues[1],
                repeatMatch.groupValues[2]
            )

            else -> {
                closeRepeat()
                headerIntensity = IntensityKeywords.of(line)
            }
        }
        if (line.isNotEmpty()) seenContent = true
    }

    fun finish(fallbackName: String, id: String?): WorkoutParseResult {
        closeRepeat()
        if (items.isEmpty() && errors.isEmpty()) errors += WorkoutParseError(1, NO_STEPS)
        if (errors.isNotEmpty()) return WorkoutParseResult.Failure(errors.sortedBy { it.line })
        val workoutName = name ?: fallbackName
        val workoutId = id?.takeIf { it.isNotBlank() } ?: WorkoutTextParser.slug(workoutName)
        return WorkoutParseResult.Success(StructuredWorkout(workoutId, workoutName, items.toList()))
    }

    private fun step(number: Int, body: String) {
        val open = repeat
        try {
            val step = StepLineParser.parse(body, headerIntensity)
            if (open != null) open.steps += step else items += step
        } catch (e: IllegalArgumentException) {
            // WorkoutSyntaxException, or a model invariant the token checks missed: never crash.
            open?.failed = true
            errors += WorkoutParseError(number, e.message.orEmpty())
        }
    }

    private fun name(number: Int, value: String) {
        when {
            seenContent -> errors += WorkoutParseError(number, "name: must be the first line")
            value.isEmpty() -> errors += WorkoutParseError(number, "Workout name is empty")
            else -> name = value
        }
    }

    private fun openRepeat(number: Int, header: String, digits: String) {
        repeat?.let { open ->
            open.failed = true
            errors += WorkoutParseError(number, "Nested repeats are not supported")
            return
        }
        headerIntensity = IntensityKeywords.of(header)
        val count = digits.toIntOrNull()
        val valid = count != null && count in 1..WorkoutRepeat.MAX_COUNT
        if (!valid) {
            errors +=
                WorkoutParseError(
                    number,
                    "Repeat count must be in 1..${WorkoutRepeat.MAX_COUNT}: ${digits}x"
                )
        }
        repeat = OpenRepeat(number, count ?: 0, failed = !valid)
    }

    private fun closeRepeat() {
        val open = repeat ?: return
        repeat = null
        when {
            open.failed -> Unit
            open.steps.isEmpty() -> errors += WorkoutParseError(open.line, "Repeat has no steps")
            else -> items += WorkoutRepeat(open.count, open.steps.toList())
        }
    }

    private companion object {
        const val NO_STEPS = "Workout has no steps"
        val NAME = Regex("""^name\s*:(.*)$""", RegexOption.IGNORE_CASE)
        val REPEAT = Regex("""^(?:(.*\S)\s+)?(\d+)[xX]$""")
    }
}
