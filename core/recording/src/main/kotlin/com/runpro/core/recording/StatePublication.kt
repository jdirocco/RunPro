package com.runpro.core.recording

import com.runpro.core.model.Metric
import com.runpro.core.model.RunId
import com.runpro.core.model.SourceId
import com.runpro.core.model.workout.ExpandedStep

/**
 * Decides which engine snapshots reach [RecordingEngine.state] and `onProcessed` (#271).
 *
 * Every batch that holds anything but samples (the service's once-a-second `Tick`/`Resources`, commands,
 * sensor events, settings, restores) is published. A batch of samples only, which arrive 10–20 times a second
 * with GPS, a strap and a footpod, is published only when it changed something that must not wait for the
 * next tick: the phase, a lap, an alert, the workout step or its 3-2-1 countdown, an active source, a
 * value that appeared or cleared, the journal state or the alert mute. Live values (pace, heart rate,
 * distance) then refresh once a second, which is what the screen shows anyway, and the main thread wakes
 * once a second instead of for every sample.
 *
 * The journal is written while each input is processed, never from snapshots, so this changes nothing that
 * is recorded (R1/R2). Not thread-safe: the engine thread only.
 */
class StatePublication {
    private var published: Key? = null

    fun shouldPublish(samplesOnly: Boolean, state: RunState): Boolean {
        val key = Key.of(state)
        if (samplesOnly && key == published) return false
        published = key
        return true
    }

    private data class Key(
        val phase: RunPhase,
        val run: RunId?,
        val laps: Int,
        val alerts: Int,
        val lastAlert: Long?,
        val step: ExpandedStep?,
        val countdown: Int?,
        val workoutCompleted: Boolean?,
        val activeSources: Map<Metric, SourceId>,
        val knownValues: Set<Metric>,
        val journalSaved: Boolean,
        val journalFailed: Boolean,
        val alertsMuted: Boolean
    ) {
        companion object {
            fun of(state: RunState) = Key(
                phase = state.phase,
                run = state.run?.id,
                laps = state.laps.size,
                alerts = state.alerts.size,
                lastAlert = state.alerts.lastOrNull()?.id,
                step = state.workout?.step,
                countdown = state.workout?.countdown,
                workoutCompleted = state.workout?.completed,
                activeSources = state.activeSources,
                knownValues = state.current.known,
                journalSaved = state.journalSaved,
                journalFailed = state.journalFailed,
                alertsMuted = state.alertsMuted
            )
        }
    }
}
