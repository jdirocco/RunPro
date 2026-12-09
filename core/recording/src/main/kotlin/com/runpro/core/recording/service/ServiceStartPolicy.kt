package com.runpro.core.recording.service

import com.runpro.core.recording.RunPhase

/** Why `RecordingService.onStartCommand` was called. */
enum class ServiceCommand {
    /** Warm up GPS and heart rate before the start (the start screen shows their readiness). */
    PREPARE,

    /** Start the run: the prepared one, or a new one without a warm-up. */
    START,

    /**
     * The pre-run selection changed during the warm-up (the run mode toggle, #218): the engine takes the
     * saved settings again. A recording run keeps the snapshot it started with (R1, R2).
     */
    CONFIGURE,

    /** Leave the warm-up without starting; never ends a run that records. */
    CANCEL,
    PAUSE,
    RESUME,
    LAP,
    STOP,

    /** Idempotent output controls, accepted only while running or paused. */
    MUTE_ALERTS,
    UNMUTE_ALERTS,

    /**
     * The runner left the post-run summary (Done, or a confirmed Discard, #213): the stopped run is reset and the
     * service stops. Never touches a warm-up or a run that records (R1).
     */
    DISMISS,

    /** `START_STICKY` restart: the system recreated the service after killing the process (null intent). */
    RESTART
}

/** What the service does with a start command, given the phase of its engine. */
object ServiceStartPolicy {
    enum class Decision {
        /** Enter the foreground and start a new run (after a reset, if the last run is stopped). */
        START_RUN,

        /** Enter the foreground and warm up the sensors for a new run (after a reset, if needed). */
        PREPARE_RUN,

        /** Pass the command to the engine. */
        FORWARD,

        /** The process was killed during a run: enter the foreground and restore the run from its journal. */
        RECOVER,

        /** Nothing to do; the service keeps its current state. */
        KEEP_RUNNING,

        /** No run to work on: leave the foreground and stop, so no empty notification stays behind. */
        STOP_SERVICE
    }

    fun decide(command: ServiceCommand?, phase: RunPhase): Decision = when (command) {
        ServiceCommand.PREPARE ->
            byPhase(phase, idle = Decision.PREPARE_RUN, preparing = Decision.KEEP_RUNNING)

        ServiceCommand.START ->
            byPhase(phase, idle = Decision.START_RUN, preparing = Decision.FORWARD)

        // R1: cancel only discards a warm-up; a recording run is stopped and saved instead.
        ServiceCommand.CANCEL ->
            byPhase(phase, idle = Decision.STOP_SERVICE, preparing = Decision.FORWARD)

        ServiceCommand.RESTART ->
            byPhase(phase, idle = Decision.RECOVER, preparing = Decision.KEEP_RUNNING)

        ServiceCommand.MUTE_ALERTS, ServiceCommand.UNMUTE_ALERTS ->
            byPhase(
                phase,
                idle = Decision.STOP_SERVICE,
                preparing = Decision.KEEP_RUNNING,
                recording = Decision.FORWARD
            )

        // The warm-up has no run to pause, lap or stop.
        ServiceCommand.PAUSE, ServiceCommand.RESUME, ServiceCommand.LAP, ServiceCommand.STOP ->
            byPhase(
                phase,
                idle = Decision.STOP_SERVICE,
                preparing = Decision.KEEP_RUNNING,
                recording = Decision.FORWARD
            )

        ServiceCommand.CONFIGURE -> configure(phase)

        ServiceCommand.DISMISS -> when (phase) {
            RunPhase.STOPPED -> Decision.FORWARD
            RunPhase.IDLE -> Decision.STOP_SERVICE
            RunPhase.PREPARING, RunPhase.RUNNING, RunPhase.PAUSED -> Decision.KEEP_RUNNING
        }

        null -> byPhase(phase, idle = Decision.STOP_SERVICE, preparing = Decision.KEEP_RUNNING)
    }

    /** Only a warm-up takes new settings; a recording run or a summary keeps its snapshot (R1). */
    private fun configure(phase: RunPhase): Decision = when (phase) {
        RunPhase.PREPARING -> Decision.FORWARD
        RunPhase.IDLE -> Decision.STOP_SERVICE
        RunPhase.RUNNING, RunPhase.PAUSED, RunPhase.STOPPED -> Decision.KEEP_RUNNING
    }

    /** [idle] without a run (idle or stopped), [preparing] in the warm-up, [recording] while it records. */
    private fun byPhase(
        phase: RunPhase,
        idle: Decision,
        preparing: Decision,
        recording: Decision = Decision.KEEP_RUNNING
    ): Decision = when (phase) {
        RunPhase.IDLE, RunPhase.STOPPED -> idle
        RunPhase.PREPARING -> preparing
        RunPhase.RUNNING, RunPhase.PAUSED -> recording
    }

    /** A run is in progress: the service must stay in the foreground. */
    fun needsForeground(phase: RunPhase): Boolean =
        phase == RunPhase.PREPARING || phase == RunPhase.RUNNING || phase == RunPhase.PAUSED
}
