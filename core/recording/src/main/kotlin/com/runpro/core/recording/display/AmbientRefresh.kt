package com.runpro.core.recording.display

import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.service.ServiceStartPolicy
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * When the always-on (ambient) run screen redraws (#26). The engine publishes a state at least once a second;
 * in ambient the screen draws one at most every [interval], plus at once when something the runner must see
 * changes (phase, lap, saved or failed journal, a resource warning), plus at each ambient update of the system
 * ([redrawn], about once a minute). Fewer frames keep the CPU and the display asleep longer.
 *
 * Display only: it never touches the engine, so a skipped frame cannot affect the recording (R6).
 * Not thread-safe: call it from the main thread.
 */
class AmbientRefresh(val interval: Duration = DEFAULT_INTERVAL) {
    private var shown: RunState? = null
    private var shownAt = 0L

    /** True when [state] should be drawn now; it is then the shown state. [nowNanos] is monotonic. */
    fun shouldRedraw(state: RunState, nowNanos: Long): Boolean {
        val previous = shown
        val redraw = previous == null ||
            mustShowAtOnce(previous, state) ||
            nowNanos - shownAt >= interval.inWholeNanoseconds
        if (redraw) redrawn(state, nowNanos)
        return redraw
    }

    /** [state] was drawn at [nowNanos] anyway (the system's ambient update): the interval restarts. */
    fun redrawn(state: RunState, nowNanos: Long) {
        shown = state
        shownAt = nowNanos
    }

    /** Leaving ambient: the next ambient period starts by drawing the current state. */
    fun reset() {
        shown = null
    }

    private fun mustShowAtOnce(previous: RunState, next: RunState): Boolean =
        previous.phase != next.phase ||
            previous.run?.id != next.run?.id ||
            previous.laps.size != next.laps.size ||
            previous.journalSaved != next.journalSaved ||
            previous.journalFailed != next.journalFailed ||
            previous.resources.lowBattery != next.resources.lowBattery ||
            previous.resources.lowStorage != next.resources.lowStorage

    companion object {
        /**
         * At most 4 redraws a minute (#252): HR and distance stay timely while the AMOLED and the CPU sleep
         * longer than at 10 s, within the < 8 %/h budget of ADR 0022.
         */
        val DEFAULT_INTERVAL: Duration = 15.seconds

        /**
         * A warm-up, a run or its post-run summary keeps RunPro on the always-on screen; otherwise the watch face
         * is the cheaper ambient screen. A stopped run is the summary the runner has not left yet (#213): the
         * service resets it when the runner leaves it or after `SummaryHold.limit`, so it cannot stay forever.
         */
        fun staysInAmbient(phase: RunPhase): Boolean =
            ServiceStartPolicy.needsForeground(phase) || phase == RunPhase.STOPPED
    }
}
