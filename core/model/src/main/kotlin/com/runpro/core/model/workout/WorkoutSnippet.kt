package com.runpro.core.model.workout

/**
 * Quick-insert text of the phone editor (#226): [BLOCKS] go after the caret line, [TEMPLATES] are whole
 * sessions that start a new workout. Every one of them parses (see the tests).
 */
enum class WorkoutSnippet(val text: String) {
    WARMUP("Warmup\n- 15m Z2 HR"),
    REPEAT("Main Set 4x\n- 3m Z3 Pace\n- Recovery 90s Z1 HR"),
    COOLDOWN("Cooldown\n- 10m Z1 HR"),
    THRESHOLD(
        "name: Threshold 3x2km\n\nWarmup\n- 15m Z2 HR\n\n" +
            "Main Set 3x\n- 2km 4:05/km-4:15/km Pace\n- Recovery 90s Z1 HR\n\n" +
            "Cooldown\n- 10m\n- lap\n"
    ),
    KILOMETERS(
        "name: 6x1km\n\nWarmup\n- 15m Z2 HR\n\n" +
            "Run 6x\n- 1km 4:10/km Pace\n- Recovery 2m Z1 HR\n\n" +
            "Cooldown\n- 10m\n"
    ),
    QUARTERS(
        "name: 10x400m\n\nWarmup\n- 10m\n\nRun 10x\n- 400mtr 4:00/km Pace\n- Recovery 60s\n\n" +
            "Cooldown\n- 10m\n"
    );

    companion object {
        val BLOCKS = listOf(WARMUP, REPEAT, COOLDOWN)
        val TEMPLATES = listOf(THRESHOLD, KILOMETERS, QUARTERS)

        /**
         * Inserts [snippet] as its own paragraph after the line holding [caret]: blank lines separate it from
         * the text around it, so a repeat block never nests in another one.
         */
        fun insert(text: String, caret: Int, snippet: WorkoutSnippet): TextEdit {
            val found = text.indexOfAny(charArrayOf('\n', '\r'), caret)
            val lineEnd = if (found < 0) text.length else found
            val before = text.substring(0, lineEnd).trimEnd()
            val after = text.substring(lineEnd).trimStart()
            val lead = if (before.isEmpty()) "" else "\n\n"
            val tail = if (after.isEmpty()) "\n" else "\n\n"
            return TextEdit(before.length, text.length - after.length, lead + snippet.text + tail)
        }
    }
}
