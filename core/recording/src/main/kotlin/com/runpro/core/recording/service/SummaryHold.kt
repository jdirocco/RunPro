package com.runpro.core.recording.service

import com.runpro.core.model.Timestamp
import com.runpro.core.recording.RunPhase
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Bounds the post-run summary (#213). After Stop the service keeps the stopped run, and with it the summary and
 * the Save/Discard choice, across screen-off, ambient and wake until the runner leaves it
 * ([ServiceCommand.DISMISS]). Fed with the phase at every service tick, it asks once for a release
 * (`EngineInput.Reset`, then the service stops) when the run has been stopped for [limit].
 *
 * R1: it never answers true outside [RunPhase.STOPPED]. R3: a release only ends the engine's view of a run
 * whose journal was already closed at the stop; nothing is deleted without the runner's choice.
 *
 * Not thread-safe: call it from one thread (the service ticker).
 */
class SummaryHold(val limit: Duration = DEFAULT_LIMIT) {
    private var since: Timestamp? = null
    private var released = false

    /** True once per stopped run, at the first tick [limit] after its first stopped tick. */
    fun shouldRelease(phase: RunPhase, now: Timestamp): Boolean {
        if (phase != RunPhase.STOPPED) {
            since = null
            released = false
            return false
        }
        val stoppedAt = since ?: now.also { since = it }
        val waited = (now.elapsedRealtimeNanos - stoppedAt.elapsedRealtimeNanos).nanoseconds
        val release = !released && waited >= limit
        if (release) released = true
        return release
    }

    companion object {
        val DEFAULT_LIMIT: Duration = 10.minutes
    }
}
