package com.runpro.core.recording

/** Bounded time-weighted window over admitted samples. Unknown gaps carry no invented readings. */
internal class RollingMetric(private val maxHold: Long) {
    private data class Span(val start: Long, val end: Long, val value: Double)
    private val spans = ArrayDeque<Span>()
    private var time: Long? = null
    private var value: Double? = null

    fun sample(timer: Long, reading: Double?) {
        val previous = time
        val held = value
        if (previous != null && held != null && timer > previous) {
            spans.addLast(Span(previous, minOf(timer, previous + maxHold), held))
        }
        while (spans.isNotEmpty() &&
            (spans.first().end <= timer - WINDOW || spans.size > MAX_SPANS)
        ) {
            spans.removeFirst()
        }
        time = timer
        value = reading
    }

    fun clear() {
        spans.clear()
        time = null
        value = null
    }

    fun means(timer: Long): Map<Int, Double> =
        listOf(SHORT_WINDOW, MEDIUM_WINDOW, LONG_WINDOW).mapNotNull { seconds ->
            val from = timer - seconds * NANOS_PER_SECOND
            var sum = 0.0
            var weight = 0L
            fun add(start: Long, end: Long, reading: Double) {
                val nanos = (minOf(timer, end) - maxOf(from, start)).coerceAtLeast(0)
                sum += reading * nanos
                weight += nanos
            }
            spans.forEach { add(it.start, it.end, it.value) }
            val latest = time
            val reading = value
            if (latest != null && reading != null) add(latest, latest + maxHold, reading)
            if (weight > 0) seconds to sum / weight else null
        }.toMap()

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val WINDOW = 10 * NANOS_PER_SECOND
        const val MAX_SPANS = 1024
    }
}
