package com.runpro.core.recording

import com.runpro.core.model.DistanceSample
import com.runpro.core.model.LapTrigger
import com.runpro.core.model.Metric
import com.runpro.core.model.Run
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.Speed
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.StopReason
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings

/**
 * The recording core: phases, run events, totals and laps. Pure, synchronous and deterministic, so replay
 * tests feed it directly; [RecordingEngine] runs it on its own thread for the app.
 *
 * Inputs that do not apply to the current phase are rejected ([handle] returns false) and change nothing;
 * standby or invalid-contact samples may update source availability without admitting a measurement;
 * the engine never throws for a valid input in the wrong phase.
 *
 * Distance and speed count with the calibration factor of their source (#219, ADR 0039) from the run's settings
 * snapshot; the journal keeps the raw samples, so a rebuild applies the same factors. [distanceScale] is a stopped
 * run's post-run correction ([com.runpro.core.journal.JournalRecord.DistanceCalibrated]), applied on top by the
 * export's rebuild only.
 */
// One serialized transition owner, including explicit journal restoration of those transitions.
@Suppress("TooManyFunctions")
class RecordingStateMachine(
    private val config: EngineConfig = EngineConfig(),
    private val requireStorageCheck: Boolean = false,
    internal var automaticLaps: Boolean = true,
    private val distanceScale: Double = 1.0,
    private val runIds: () -> RunId = RunId::random
) {
    private var settings = WorkoutSettings()
    private var workout = WorkoutController(settings)
    private val autoPause = AutoPause()
    private val alerts = AlertMonitor(settings.runSettings.alerts)
    private var phase = RunPhase.IDLE
    private var run: Run? = null
    private var metrics: RunMetrics? = null
    private var now: Timestamp? = null
    private var gate = SampleGate(config.sourcePolicy)
    private var resources = ResourceState()
    private var current = CurrentValues()

    /** A snapshot of the current state. */
    val state: RunState
        get() {
            val run = run
            val metrics = metrics
            val now = run?.stoppedAt ?: now
            if (run == null || metrics == null ||
                now == null
            ) {
                return RunState(
                    phase,
                    current = current,
                    resources = resources,
                    workoutSettings = settings,
                    activeSources = gate.activeSources
                )
            }
            val totals = metrics.totals(now)
            return RunState(
                phase = phase,
                run = run,
                totals = totals,
                laps = run.laps.zip(metrics.laps(now)) { lap, totals ->
                    LapTotals(lap, totals, workout.lapStep(lap.index))
                },
                current = current,
                resources = resources,
                workoutSettings = settings,
                workout = workout.progress(totals, current),
                activeSources = gate.activeSources,
                alerts = alerts.alerts,
                alertsMuted = alerts.muted,
                split = metrics.split(now),
                smoothing = metrics.sensors.smoothing(now, current)
            )
        }

    /** Applies [input]; false means a command was rejected or a measurement was not admitted. */
    fun handle(input: EngineInput): Boolean {
        backfilled = emptyList()
        // Laps due before a runner command belong before it, so pause/lap/stop never swallow them.
        if (input is EngineInput.Command) {
            autoPause.reset()
            markAutomaticLaps(input.time)
        }
        val accepted = when (input) {
            // Workout settings can change only before the run starts.
            is EngineInput.ConfigureWorkout -> configureWorkout(input.settings)

            is EngineInput.SampleReceived -> onSample(input.sample)

            is EngineInput.SetAlertsMuted -> setAlertsMuted(input.muted)

            is EngineInput.SensorReceived -> onSensor(input.event)

            is EngineInput.Tick -> onTick(input.time)

            is EngineInput.Prepare -> moveTo(RunPhase.PREPARING, RunPhase.IDLE)

            is EngineInput.Start -> start(input.time)

            is EngineInput.Reset -> reset()

            is EngineInput.Command -> record(input)

            is EngineInput.Resources -> onResources(input)
        }
        if (accepted) markAutomaticLaps()
        return accepted
    }

    private fun configureWorkout(settings: WorkoutSettings): Boolean {
        if (phase !in CONFIGURABLE_PHASES) return false
        this.settings = settings
        workout = WorkoutController(settings)
        alerts.configure(settings.runSettings.alerts)
        gate.policy = effectiveSourcePolicy()
        return true
    }

    private fun setAlertsMuted(muted: Boolean): Boolean {
        if (phase != RunPhase.RUNNING && phase != RunPhase.PAUSED) return false
        alerts.muted = muted
        return true
    }

    /** Marks every automatic lap due at [commandTime] (or the current engine time) while running. */
    private fun markAutomaticLaps(commandTime: Timestamp? = null) {
        val metrics = metrics.takeIf { automaticLaps && phase == RunPhase.RUNNING } ?: return
        commandTime?.let(::advanceClock)
        val time = now ?: return
        var event = workout.due(metrics.totals(time), time)
        while (event != null) {
            restoreEvent(event.copy(time = maxOf(event.time, run!!.events.last().time)))
            event = workout.due(metrics.totals(time), time)
        }
    }

    private fun onResources(input: EngineInput.Resources): Boolean {
        resources = resources.copy(
            batteryPercent = input.batteryPercent ?: resources.batteryPercent,
            availableBytes = input.availableBytes ?: resources.availableBytes
        )
        val reason = when {
            resources.availableBytes == 0L -> StopReason.STORAGE_FULL
            resources.batteryCritical -> StopReason.LOW_BATTERY
            else -> return true
        }
        record(EngineInput.Stop(maxOf(input.time, now ?: input.time), reason))
        return true
    }

    internal fun stopForStorageFull(): Boolean {
        resources = resources.copy(availableBytes = 0)
        return now?.let { record(EngineInput.Stop(it, StopReason.STORAGE_FULL)) } ?: false
    }

    private fun moveTo(next: RunPhase, vararg from: RunPhase): Boolean {
        val allowed = phase in from
        if (allowed) phase = next
        return allowed
    }

    private fun start(time: Timestamp): Boolean {
        if (!resources.canStart ||
            (requireStorageCheck && resources.availableBytes == null)
        ) {
            return false
        }
        val started = moveTo(RunPhase.RUNNING, RunPhase.PREPARING)
        if (started) {
            // Warmup readings are not part of the persisted run or its source choices.
            gate = SampleGate(effectiveSourcePolicy())
            current = CurrentValues()
            run = Run(runIds(), listOf(RunEvent.Started(time)))
            metrics = RunMetrics(config, time, settings.runSettings.units.distance, ::factorOf)
            workout = WorkoutController(settings)
            autoPause.reset()
            alerts.reset(settings.runSettings.alerts)
            alerts.step = AlertStep(workout.stepIndex, workout.alertBounds())
            now = time
        }
        return started
    }

    private fun reset(): Boolean {
        val reset = moveTo(RunPhase.IDLE, RunPhase.PREPARING, RunPhase.STOPPED)
        if (reset) {
            run = null
            metrics = null
            now = null
            gate = SampleGate(effectiveSourcePolicy())
            current = CurrentValues()
            alerts.reset(settings.runSettings.alerts)
        }
        return reset
    }

    /** The distance and speed factor of [source] in this run: its saved calibration and the post-run scale. */
    internal fun factorOf(source: SourceId): Double = settings.runSettings.let {
        it.calibration.activeFactor(source, it.runMode)
    } * distanceScale

    /** [sample] as the run counts it: a speed with its source's factor; other samples as they are. */
    internal fun calibrated(sample: Sample): Sample {
        if (sample !is SpeedSample) return sample
        val factor = factorOf(sample.source)
        return if (factor == 1.0) {
            sample
        } else {
            sample.copy(speed = Speed(sample.speed.metersPerSecond * factor))
        }
    }

    private fun effectiveSourcePolicy(): SourcePolicy =
        config.sourcePolicy.withPriorities(settings.runSettings.sourcePriorities)

    private fun record(command: EngineInput.Command): Boolean {
        val run = run
        val metrics = metrics
        val allowed = when (command) {
            is EngineInput.Pause -> phase == RunPhase.RUNNING
            is EngineInput.MarkLap -> phase == RunPhase.RUNNING && !ignoresLapPress(command)
            is EngineInput.Resume -> phase == RunPhase.PAUSED
            is EngineInput.Stop -> phase == RunPhase.RUNNING || phase == RunPhase.PAUSED
        }
        if (!allowed || run == null || metrics == null) return false

        val time = maxOf(command.time, run.events.last().time)
        val event = when (command) {
            is EngineInput.Pause -> {
                RunEvent.Paused(time, command.reason)
            }

            is EngineInput.Resume -> {
                RunEvent.Resumed(time)
            }

            is EngineInput.MarkLap -> {
                RunEvent.LapMarked(time, LapTrigger.MANUAL)
            }

            is EngineInput.Stop -> {
                RunEvent.Stopped(time, command.reason)
            }
        }
        restoreEvent(event)
        return true
    }

    /** A rejected press is not journaled, so recovery never sees it (ADR 0025). */
    private fun ignoresLapPress(command: EngineInput.MarkLap): Boolean =
        run?.let { workout.ignoresManualLap(maxOf(command.time, it.events.last().time)) } == true

    /** Replays an existing event exactly, including its lap trigger and sensor/source metadata. */
    internal fun restoreEvent(event: RunEvent) {
        val run = requireNotNull(run)
        val metrics = requireNotNull(metrics)
        require(phase == RunPhase.RUNNING || phase == RunPhase.PAUSED) { "Event after run stop" }
        require(event.time >= run.events.last().time) { "Run events out of order within a boot" }
        advanceClock(event.time)
        when (event) {
            is RunEvent.Started -> error("Duplicate run start")

            is RunEvent.Paused -> {
                require(phase == RunPhase.RUNNING)
                metrics.pause(event.time)
                phase = RunPhase.PAUSED
            }

            is RunEvent.Resumed -> {
                require(phase == RunPhase.PAUSED)
                metrics.resume(event.time)
                phase = RunPhase.RUNNING
            }

            is RunEvent.LapMarked -> {
                workout.marked(event, metrics.totals(event.time))
                alerts.step = AlertStep(workout.stepIndex, workout.alertBounds())
                metrics.markLap(event.time)
            }

            is RunEvent.Stopped -> {
                metrics.stop(event.time)
                phase = RunPhase.STOPPED
            }

            is RunEvent.SourceSwitched -> {
                gate.restore(event)
                metrics.sourceSwitched(event.metric, event.time, event.to)
                current = current.cleared(event.metric)
            }

            is RunEvent.SensorConnected, is RunEvent.SensorLost -> Unit
        }
        this.run = run + event
    }

    /**
     * True when the last sample was not admitted but kept as a backup distance reading (#134). The session
     * journals it so recovery bridges the same source switches.
     */
    internal var backupSample = false
        private set

    /**
     * Backup samples of a stale window admitted by the last input's STALE takeovers (#145), besides the input
     * itself. The session journals them right after the switch events, so recovery admits the same samples.
     */
    var backfilled: List<Sample> = emptyList()
        private set

    private fun onSample(sample: Sample): Boolean {
        backupSample = false
        val collecting = phase != RunPhase.IDLE && phase != RunPhase.STOPPED
        if (!collecting || run?.startedAt?.let {
                sample.time < it
            } == true || !gate.observe(sample)
        ) {
            return false
        }
        val time = maxOf(sample.time, now ?: sample.time)
        arbitrate(time, listOf(sample.metric))
        val accepted = gate.admit(sample)
        if (!accepted) {
            gate.hold(sample)
            keepBackup(sample)
        }
        // A late sample of a still silent source counts but is too old to show.
        if (accepted) {
            val live = gate.isLive(sample.metric)
            val counted = calibrated(sample)
            applySample(counted, display = live)
            if (run != null) {
                alerts.onAdmittedSample(counted, time, live, emit = phase == RunPhase.RUNNING)
            }
            if (settings.runSettings.autoPause && counted is SpeedSample) {
                autoPause.command(counted, state, time)?.let { command ->
                    markAutomaticLaps(command.time)
                    record(command)
                }
            }
        }
        return accepted
    }

    /** A distance reading of a source that does not hold the metric bridges a later switch (ADR 0028). */
    private fun keepBackup(sample: Sample) {
        val run = metrics ?: return
        if (sample !is DistanceSample) return
        run.onSample(sample, admitted = false)
        backupSample = true
    }

    private fun applySample(sample: Sample, display: Boolean = true) {
        if (display) current = current.updatedWith(sample)
        metrics?.onSample(sample)
        advanceClock(sample.time)
    }

    private fun onTick(time: Timestamp): Boolean = advanceClock(time).also { recording ->
        if (recording) arbitrate(requireNotNull(now))
    }

    private fun onSensor(event: SensorEvent): Boolean {
        if (!advanceClock(event.time)) return false
        val time = requireNotNull(now)
        val emit = phase == RunPhase.RUNNING
        gate.sensor(event)
        when (event) {
            is SensorEvent.Disconnected -> alerts.onBleLost(event.source, time, emit)
            is SensorEvent.Connected -> alerts.onBleActive(event.source, time, emit)
            else -> Unit
        }
        arbitrate(time)
        when (event) {
            is SensorEvent.GpsLost ->
                if (Metric.LOCATION !in gate.activeSources) alerts.onGpsLost(time, emit)

            is SensorEvent.GpsAcquired -> alerts.onGpsAcquired(time, emit)

            else -> Unit
        }
        return true
    }

    private fun arbitrate(time: Timestamp, metrics: Iterable<Metric> = Metric.entries) {
        val decisions = gate.switches(time, metrics)
        decisions.silenced.forEach { current = current.cleared(it) }
        decisions.switches.forEach { event ->
            if (run == null) {
                current = current.cleared(event.metric)
            } else {
                restoreEvent(event.copy(time = maxOf(event.time, run!!.events.last().time)))
                admitBackfill(decisions.backfill[event.metric].orEmpty())
            }
        }
        if (run != null) {
            alerts.onArbitration(
                time,
                decisions,
                gate.activeSources,
                emit = phase == RunPhase.RUNNING
            )
        }
    }

    /** The stale window's backup samples count but are too old to show or to drive auto-pause and alerts. */
    private fun admitBackfill(samples: List<Sample>) {
        val admitted = samples.filter(gate::admit)
        admitted.forEach { applySample(calibrated(it), display = false) }
        backfilled = backfilled + admitted
    }

    /** Journal decisions are authoritative: do not recompute switches from an admitted-only history. */
    internal fun restoreSample(sample: Sample): Boolean =
        gate.restoreSample(sample).let { restored ->
            val admitted = restored == SampleGate.Restored.ADMITTED
            if (admitted) {
                val counted = calibrated(sample)
                applySample(counted)
                alerts.onAdmittedSample(counted, sample.time, live = true, emit = false)
            } else if (restored == SampleGate.Restored.OBSERVED) {
                keepBackup(sample)
            }
            admitted
        }

    internal fun restoreSensor(event: SensorEvent) {
        gate.sensor(event)
        advanceClock(event.time)
        when (event) {
            is SensorEvent.Disconnected -> alerts.onBleLost(event.source, event.time, emit = false)

            is SensorEvent.Connected -> alerts.onBleActive(event.source, event.time, emit = false)

            // As live: a lost fix counts only when no source holds LOCATION, not a backup's (#207).
            is SensorEvent.GpsLost ->
                if (Metric.LOCATION !in gate.activeSources) {
                    alerts.onGpsLost(event.time, emit = false)
                }

            is SensorEvent.GpsAcquired -> alerts.onGpsAcquired(event.time, emit = false)
        }
    }

    internal fun restoreClock(time: Timestamp) {
        advanceClock(time)
    }

    /** Moves "now" forward while the run is recording; it never goes back. */
    private fun advanceClock(time: Timestamp): Boolean {
        val recording = phase == RunPhase.RUNNING || phase == RunPhase.PAUSED
        if (recording) now = now?.let { maxOf(it, time) } ?: time
        return recording
    }
}

/** Phases in which the workout settings of the next run can still change. */
private val CONFIGURABLE_PHASES = setOf(RunPhase.IDLE, RunPhase.PREPARING)
