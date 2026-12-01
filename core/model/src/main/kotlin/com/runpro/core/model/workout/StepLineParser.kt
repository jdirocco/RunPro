package com.runpro.core.model.workout

/** Step intensity from English or Italian keywords (case-insensitive, whole words). */
internal object IntensityKeywords {
    private val RULES = listOf(
        """warm[ -]?up|riscaldamento""" to StepIntensity.WARMUP,
        """cool[ -]?down|defaticamento""" to StepIntensity.COOLDOWN,
        """recovery|recover|rec|recupero""" to StepIntensity.RECOVERY,
        """rest|riposo|pausa""" to StepIntensity.REST
    ).map { (words, intensity) ->
        Regex("""\b(?:$words)\b""", RegexOption.IGNORE_CASE) to intensity
    }

    fun of(text: String): StepIntensity? =
        RULES.firstOrNull { (regex, _) -> regex.containsMatchIn(text) }?.second
}

/** Parses the body of a step line (after `-`): `[cue text] <end> [target] [cadence]`. */
internal object StepLineParser {
    private val WHITESPACE = Regex("""\s+""")
    private val TARGET_KINDS = setOf("hr", "lthr", "pace")

    fun parse(body: String, headerIntensity: StepIntensity?): WorkoutStep {
        if ("<!>" in body) syntaxError("Timed prompts (<!>) are not supported")
        val tokens = body.split(WHITESPACE).filter { it.isNotEmpty() }
        val lower = tokens.map { it.lowercase() }
        if ("ramp" in lower) syntaxError("Ramps are not supported")
        if ("freeride" in lower) syntaxError("freeride is not supported")

        var endIndex = -1
        var end: StepEnd? = null
        for (i in tokens.indices) {
            end = EndTokens.parse(lower[i], tokens[i])
            if (end != null) {
                endIndex = i
                break
            }
        }
        if (end == null) syntaxError("Missing duration, distance or lap")

        val cue = tokens.take(endIndex).joinToString(" ").ifEmpty { null }
        val tail = Tail()
        var i = endIndex + 1
        while (i < tokens.size) {
            i += tail.consume(lower, tokens, i)
        }
        return WorkoutStep(
            name = cue,
            intensity = cue?.let(IntensityKeywords::of) ?: headerIntensity ?: StepIntensity.ACTIVE,
            end = end,
            target = tail.target,
            cadence = tail.cadence
        )
    }

    /** Target and cadence after the end condition. */
    private class Tail {
        var target: StepTarget? = null
            private set
        var cadence: CadenceTarget? = null
            private set

        /** Consumes the token(s) at [i] and returns how many were used. */
        fun consume(lower: List<String>, tokens: List<String>, i: Int): Int {
            val token = lower[i]
            val kind = lower.getOrNull(i + 1)?.takeIf { it in TARGET_KINDS }
            val bpm = if (kind == null) TargetTokens.bpm(token, tokens[i]) else null
            when {
                kind != null -> setTarget(TargetTokens.target(token, kind, tokens[i]))

                bpm != null -> setTarget(bpm)

                else -> setCadence(
                    TargetTokens.cadence(token, tokens[i]) ?: unsupported(token, tokens[i])
                )
            }
            return if (kind != null) 2 else 1
        }

        private fun setCadence(value: CadenceTarget) {
            if (cadence != null) syntaxError("Only one cadence per step")
            cadence = value
        }

        private fun setTarget(value: StepTarget) {
            if (target != null) syntaxError("Only one target per step")
            target = value
        }

        private fun unsupported(token: String, original: String): Nothing = when {
            TargetTokens.isBarePower(token) ->
                syntaxError("Power targets are not supported: '$original' (add HR or Pace)")

            TargetTokens.isWatts(token) ->
                syntaxError("Power targets are not supported: '$original'")

            else -> syntaxError("Unrecognised '$original'")
        }
    }
}
