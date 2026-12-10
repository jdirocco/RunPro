package com.runpro.core.model.workout

/**
 * Writes a [StructuredWorkout] as workout text (#226) so FIT imports and workouts sent before the phone
 * library existed open in the text editor. Parsing the output with the workout id gives the same workout
 * whenever text can express it: every fixture of `testdata/workouts/` round-trips.
 *
 * What text cannot hold is written to the nearest form, and the editor shows the result: paces round to whole
 * seconds; a step whose intensity is not implied by its cue or section gets the intensity word as a cue prefix
 * (`Recovery`); an active step whose cue has another intensity keyword keeps that keyword's intensity; a cue
 * that reads as an end condition makes the line invalid until edited.
 */
object WorkoutTextWriter {
    private val WHITESPACE = Regex("""\s+""")

    fun write(workout: StructuredWorkout): String {
        val writer = Lines()
        writer.add("name: ${oneLine(workout.name)}")
        writer.blank()
        var header: StepIntensity? = null
        workout.items.forEach { item ->
            when (item) {
                is WorkoutStep -> {
                    if (implied(item.name, header) != item.intensity &&
                        keyword(item.name) == null
                    ) {
                        writer.blank()
                        writer.add(headerWord(item.intensity))
                        header = item.intensity.takeIf { it != StepIntensity.ACTIVE }
                    }
                    writer.add(step(item, item.name))
                }

                is WorkoutRepeat -> {
                    header = repeatIntensity(item)
                    writer.blank()
                    writer.add(
                        listOfNotNull(header?.let(::headerWord), "${item.count}x").joinToString(" ")
                    )
                    item.steps.forEach { writer.add(step(it, repeatCue(it, header))) }
                    writer.blank()
                }
            }
        }
        return writer.text()
    }

    /** Collects lines without doubled blank lines. */
    private class Lines {
        private val lines = mutableListOf<String>()

        fun add(line: String) {
            lines += line
        }

        fun blank() {
            if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines += ""
        }

        fun text(): String = lines.dropLastWhile { it.isEmpty() }.joinToString("\n", postfix = "\n")
    }

    private fun keyword(cue: String?): StepIntensity? = cue?.let(IntensityKeywords::of)

    private fun implied(cue: String?, header: StepIntensity?): StepIntensity =
        keyword(cue) ?: header ?: StepIntensity.ACTIVE

    /** Active when an uncued active step needs it (only a header can say active), else the first uncued one. */
    private fun repeatIntensity(repeat: WorkoutRepeat): StepIntensity? {
        val plain = repeat.steps.filter { keyword(it.name) == null }.map { it.intensity }
        return if (plain.isEmpty() || StepIntensity.ACTIVE in plain) null else plain.first()
    }

    private fun repeatCue(step: WorkoutStep, header: StepIntensity?): String? {
        val fits = implied(step.name, header) == step.intensity
        return if (fits || step.intensity == StepIntensity.ACTIVE || keyword(step.name) != null) {
            step.name
        } else {
            listOfNotNull(headerWord(step.intensity), step.name?.let(::oneLine)).joinToString(" ")
        }
    }

    private fun headerWord(intensity: StepIntensity): String = when (intensity) {
        StepIntensity.WARMUP -> "Warmup"
        StepIntensity.ACTIVE -> "Main"
        StepIntensity.RECOVERY -> "Recovery"
        StepIntensity.REST -> "Rest"
        StepIntensity.COOLDOWN -> "Cooldown"
    }

    private fun step(step: WorkoutStep, cue: String?): String = listOfNotNull(
        "-",
        cue?.let(::oneLine)?.ifEmpty { null },
        StepTextForms.end(step.end),
        step.target?.let(StepTextForms::target),
        step.cadence?.let(StepTextForms::cadence)
    ).joinToString(" ")

    private fun oneLine(text: String): String = text.trim().replace(WHITESPACE, " ")
}
