package com.runpro.wear

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.runpro.core.ble.BleLinkStatus
import com.runpro.core.ble.BleLogLine
import com.runpro.core.ble.RunpodCapture
import com.runpro.core.ble.SensorDiagnostics
import com.runpro.core.ble.SourceDiagnostic
import com.runpro.core.journal.JournalReadCancelledException
import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunMode
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.StopReason
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.JournalRecovery
import com.runpro.core.recording.RecordingEngine
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RecoveryMode
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExerciseController
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.imu.ImuCapture
import com.runpro.core.recording.imu.ImuStatus
import com.runpro.core.recording.location.FusedLocationController
import com.runpro.core.recording.location.LocationStatus
import com.runpro.core.recording.service.BatterySetup
import com.runpro.core.recording.service.BatteryUse
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.recording.service.ServiceStartPolicy
import com.runpro.core.recording.service.ServiceStartPolicy.Decision
import com.runpro.core.recording.service.SummaryHold
import com.runpro.core.recording.service.WarmUpTimeout
import com.runpro.wear.ble.BleObserver
import com.runpro.wear.ble.BlePreferences
import com.runpro.wear.ble.WatchBle
import com.runpro.wear.diagnostics.RunBattery
import com.runpro.wear.diagnostics.RunLogNotes
import com.runpro.wear.diagnostics.WatchSensorLog
import com.runpro.wear.health.HealthServicesExercise
import com.runpro.wear.imu.ImuPreferences
import com.runpro.wear.imu.WatchImu
import com.runpro.wear.location.WatchLocation
import com.runpro.wear.sync.PhoneSync
import com.runpro.wear.sync.WatchStorage
import com.runpro.wear.tile.RunTileService
import com.runpro.wear.tile.RunTileState
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Foreground service (`health|location|connectedDevice`) that owns the [RecordingEngine] of a run.
 *
 * - The engine runs on its own thread (R6); this service only submits inputs, which never blocks.
 * - [ForegroundController] requests only the service types whose permissions are granted, so
 *   `startForeground` cannot throw and take the run down.
 * - `START_STICKY`: when the system kills the process during a run it recreates the service with a null
 *   intent, and [JournalRecovery] restores the run after verifying boot continuity.
 * - The Health Services exercise follows the phases of the engine ([ExerciseController.follow], #11) and
 *   its samples go to the engine. A refused or lost exercise never pauses or stops the run (R4).
 * - Paired BLE sensors ([WatchBle], #17) connect on their own thread from the warm-up to the stop; their
 *   samples and connect/disconnect events go to the engine. A sensor that drops never pauses or stops the
 *   run (R4); the engine falls back to the wrist (R5).
 * - Fused location ([FusedLocationController], #96, ADR 0019) runs on its own thread from the warm-up to
 *   the stop when location is permitted, and never in an indoor run (#218, ADR 0037): the run mode of the
 *   engine's workout settings (toggled in the warm-up with [ServiceCommand.CONFIGURE]) also picks the Health
 *   Services exercise type. Its gated fixes back up the Health Services GPS: the engine's
 *   arbitration prefers Health Services and records every hand-over (R5); losing it never affects the run.
 * - The IMU capture ([ImuCapture], #33) follows the run on its own thread into `files/imu`, apart from
 *   the journal; it never affects the run (ADR 0012).
 * - A warm-up left alone ends after [WarmUpTimeout.DEFAULT_LIMIT] (#82): the service resets the engine and
 *   leaves the foreground, so GPS and the notification do not stay on. A recording run is never affected (R1).
 * - After Stop the service leaves the foreground but stays started (#213, ADR 0036) and keeps the Ongoing
 *   Activity, so the watch does not return to the watch face after 20 s (#311): the stopped run is the
 *   post-run summary, which must outlive screen-off, ambient and the activity's unbind. The runner leaving it
 *   ([ServiceCommand.DISMISS]) or [SummaryHold.DEFAULT_LIMIT] resets the engine, and only then the service stops.
 * - Diagnostics (#20) only observe: every sample and sensor event updates [SensorDiagnostics] (atomics),
 *   BLE transitions, sensor events, phases and source hand-overs are queued to the rolling sensor log
 *   ([WatchSensorLog], its own thread), and the ticker publishes the live view once a second. None of it
 *   can block or fail the run (R4, R6).
 * - Battery budget (#26): [BatteryBudget] follows the published states on the engine thread and the sensor log
 *   gets the run's battery use at the stop. It reads the engine's own battery input, so it adds nothing to
 *   the recording path and cannot affect the run.
 * - Every phase change refreshes the start tile ([RunTileService]) from the main thread.
 * - The UI binds to it and only reads [LocalBinder.state], [LocalBinder.exercise], [LocalBinder.location],
 *   [LocalBinder.diagnostics] and [LocalBinder.battery].
 */
@Suppress("TooManyFunctions") // Thin lifecycle adapters; policy is in WatchRunRecovery.
class RecordingService : Service() {
    private lateinit var engine: RecordingEngine
    private val main = Handler(Looper.getMainLooper())
    private val ticker: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "runpro-tick").apply { isDaemon = true }
        }
    private lateinit var feedback: WorkoutFeedback
    private lateinit var notification: RunNotification
    private lateinit var exercise: ExerciseController
    private lateinit var foreground: ForegroundController
    private val imuThread = HandlerThread("runpro-imu").apply { start() }
    private lateinit var imu: ImuCapture
    private lateinit var battery: WatchBattery
    private val bleThread = HandlerThread("runpro-ble").apply { start() }
    private lateinit var ble: WatchBle
    private val runpodThread = HandlerThread("runpro-runpod").apply { start() }
    private lateinit var runpod: RunpodCapture
    private val locationThread = HandlerThread("runpro-location").apply { start() }
    private lateinit var location: FusedLocationController
    private lateinit var debugTrace: DebugTrace
    private lateinit var sensorLog: WatchSensorLog
    private val diagnostics = SensorDiagnostics()
    private val diagnosticsView = MutableStateFlow<List<SourceDiagnostic>>(emptyList())
    private lateinit var runLog: RunLogNotes

    private lateinit var runBattery: RunBattery

    internal var requestPhoneSync: () -> Unit = { PhoneSync.request(this) }

    internal var createSession: () -> RecordingSession = {
        recovery.createSession()
    }
    internal var createExercise: () -> ExerciseController = {
        HealthServicesExercise.create(this, ::now)
    }
    internal var createBle: (Looper) -> WatchBle = { looper -> WatchBle(this, looper, ::now) }
    internal var createLocation: (Looper) -> FusedLocationController = { looper ->
        WatchLocation.create(this, looper, ::now)
    }

    // Match the journal's ordinary free-byte policy; reclaimable cache is not reserved capacity.
    @SuppressLint("UsableSpace")
    internal var readAvailableBytes: () -> Long = {
        // Before the first Start the journals directory does not exist yet. Its parent is on the
        // same filesystem; never query an unrelated volume or create files on the main thread.
        val directory = WatchStorage.journals(this)
        (if (directory.exists()) directory else filesDir).usableSpace
    }

    /** Read and used only on the ticker thread; tests shorten the limit. */
    @Volatile internal var warmUpTimeout = WarmUpTimeout()

    /** Read and used only on the ticker thread; tests shorten the limit. */
    @Volatile internal var summaryHold = SummaryHold()

    /** The IMU setting of the current run, read when it starts (or is restored). */
    @Volatile private var imuMode = ImuMode.OFF
    private lateinit var recovery: WatchRunRecovery

    /** A run was started or restored; the engine may not have processed the start yet. */
    @Volatile private var requestedRun = false

    /** A sticky background restart is finalizing an unresumable journal and should stop after Save. */
    @Volatile private var backgroundSave = false

    @Volatile private var lastPhase = RunPhase.IDLE

    /** Engine thread only: the run mode the exercise and fused location last followed (#218). */
    private var lastMode = RunMode.OUTDOOR

    @Volatile private var lastJournalFailed = false

    inner class LocalBinder : Binder() {
        val state: StateFlow<RunState> get() = engine.state
        val failure: StateFlow<Throwable?> get() = engine.failure
        internal val recovery: StateFlow<RunRecoveryState>
            get() = this@RecordingService.recovery.state

        internal fun recoveryScreenShown() = this@RecordingService.recovery.screenShown()
        internal fun recoverRun(mode: RecoveryMode) = restoreRun(mode)
        internal fun cancelRecovery() = this@RecordingService.recovery.cancelRestore()
        internal fun discardRecovery() = this@RecordingService.recovery.discard { leave() }
        internal fun retryRecovery() {
            this@RecordingService.recovery.retry { mode, background ->
                restoreRun(mode, background)
            }
        }
        internal fun dismissRecoveryProblem() = this@RecordingService.recovery.dismissProblem()

        /** Logs a mid-run Keep screen on toggle to the sensor log (#301) without touching the run. */
        internal fun keepScreenOnChanged(from: Boolean, to: Boolean) =
            this@RecordingService.sensorLog.keepScreenOn(from, to)
        val exercise: StateFlow<ExerciseStatus> get() = this@RecordingService.exercise.status
        val imu: StateFlow<ImuStatus> get() = this@RecordingService.imu.status
        val location: StateFlow<LocationStatus> get() = this@RecordingService.location.status

        /** The live view of every source, refreshed once a second (#20). */
        val diagnostics: StateFlow<List<SourceDiagnostic>> get() = diagnosticsView

        /** Battery used by the current or last run, against the 8 %/h budget (#26). */
        val battery: StateFlow<BatteryUse?> get() = runBattery.use
    }

    override fun onCreate() {
        super.onCreate()
        // A restored run keeps capturing with the current setting. The capture exists before the
        // engine, so it follows the first published state.
        imuMode = ImuPreferences.load(this)
        imu = WatchImu.capture(this, imuThread, ::now)
        feedback = WorkoutFeedback(this)
        sensorLog = WatchSensorLog(WatchStorage.sensorLog(this))
        sensorLog.note("service started")
        sensorLog.previousProcessExits(this)
        debugTrace = DebugTrace(WatchStorage.traces(this), sensorLog::note)
        runLog = RunLogNotes(sensorLog)
        runBattery = RunBattery(sensorLog::note)
        recovery = WatchRunRecovery(
            this,
            main,
            finishExercise = { exercise.finishRecoveredExercise() },
            onScanFailure = { leave() },
            note = sensorLog::note
        )
        engine = RecordingEngine(
            sessionFactory = { createSession() },
            onProcessed = ::onProcessed,
            // The ticker publishes the live values once a second (#271).
            coalesceSamples = true
        )
        notification = RunNotification(this).also {
            it.createChannel()
            // A process killed during the summary leaves its notification behind (#311).
            it.cancel()
        }
        foreground = ForegroundController(this, notification)
        exercise = createExercise().also { it.start(EngineFeed()) }
        runpod = RunpodCapture(
            WatchStorage.runpod(this).toPath(),
            Executor(Handler(runpodThread.looper)::post),
            onNote = sensorLog::note
        )
        ble = createBle(bleThread.looper).also {
            it.start(EngineFeed(), BleDiagnostics(), runpod::record)
        }
        location = createLocation(locationThread.looper).also { it.start(EngineFeed()) }
        battery = WatchBattery(this) { percent ->
            engine.submit(EngineInput.Resources(now(), batteryPercent = percent))
        }.also { it.start() }
        ticker.scheduleWithFixedDelay(::tick, 0, 1, TimeUnit.SECONDS)
    }

    override fun onBind(intent: Intent?): IBinder {
        if (engine.state.value.phase == RunPhase.IDLE && !requestedRun) checkRecovery()
        return LocalBinder()
    }

    private fun checkRecovery(
        ready: (() -> Unit)? = null,
        onPending: (() -> Unit)? = null,
        sticky: Boolean = false
    ) {
        recovery.check(sticky, ready, onPending) { mode, background ->
            restoreRun(mode, background)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = if (intent == null) ServiceCommand.RESTART else commandOf(intent.action)
        if (recovery.state.value.blocked && command !in STARTUP_COMMANDS) {
            return START_STICKY
        }
        val phase = engine.state.value.phase.let {
            if (requestedRun && !ServiceStartPolicy.needsForeground(it)) RunPhase.PREPARING else it
        }
        val decision = ServiceStartPolicy.decide(command, phase)
        Log.i(TAG, "command $command in $phase: $decision")
        when (decision) {
            Decision.START_RUN -> checkBeforeStart(warmUp = false)
            Decision.PREPARE_RUN -> checkBeforeStart(warmUp = true)
            Decision.FORWARD -> forward(command)
            Decision.RECOVER -> recover()
            Decision.KEEP_RUNNING -> Unit
            Decision.STOP_SERVICE -> leave()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        // The exercise is not ended here: after a restart its owner adopts it (ExerciseController).
        exercise.stop()
        ble.close()
        bleThread.quitSafely()
        runpod.close()
        runpodThread.quitSafely()
        // Unlike the exercise, location updates are not adopted after a restart: always remove them.
        location.follow(RunPhase.IDLE)
        location.stop()
        locationThread.quitSafely()
        battery.close()
        ticker.shutdownNow()
        recovery.close()
        engine.close()
        debugTrace.close()
        sensorLog.note("service destroyed")
        sensorLog.close()
        imu.close()
        imuThread.quitSafely()
        main.removeCallbacksAndMessages(null)
        notification.cancel()
        RunTileState.phase = RunPhase.IDLE
        super.onDestroy()
    }

    /** Main thread: reads the preferences the battery-setup line of #270 reports. */
    private fun batterySetup(): BatterySetup {
        val runSettings = WorkoutPreferences.load(this).runSettings
        return BatterySetup(
            keepScreenOn = runSettings.keepScreenOn,
            imuMode = imuMode,
            runMode = runSettings.runMode,
            pairedSensors = BlePreferences.load(this).size,
            debuggableBuild = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        )
    }

    private fun checkBeforeStart(warmUp: Boolean) {
        if (engine.state.value.phase != RunPhase.IDLE) {
            startRun(warmUp)
            return
        }
        if (!foreground.enter(engine.state.value, fromBackground = false)) {
            leave()
            return
        }
        checkRecovery(
            ready = { startRun(warmUp) },
            onPending = { foreground.leave() }
        )
    }

    /**
     * A new run: with [warmUp] it stays in the warm-up (GPS and heart rate acquire, the start screen shows
     * their readiness) until [ServiceCommand.START] or [ServiceCommand.CANCEL]; otherwise it starts at once.
     */
    private fun startRun(warmUp: Boolean) {
        if (!foreground.enter(engine.state.value, fromBackground = false)) {
            leave()
            return
        }
        requestedRun = true
        imuMode = ImuPreferences.load(this)
        runBattery.setup = batterySetup()
        // The live view shows this run's sources only.
        if (!ServiceStartPolicy.needsForeground(engine.state.value.phase)) diagnostics.reset()
        if (engine.state.value.phase == RunPhase.STOPPED) engine.submit(EngineInput.Reset)
        val now = now()
        engine.submit(EngineInput.Resources(now, batteryPercent = battery.percent))
        engine.submit(EngineInput.ConfigureWorkout(WorkoutPreferences.load(this)))
        engine.submit(EngineInput.Prepare(now))
        if (!warmUp) {
            recovery.starting()
            engine.submit(EngineInput.Start(now))
        }
    }

    private fun forward(command: ServiceCommand?) {
        if (command == ServiceCommand.START &&
            !foreground.enter(engine.state.value, fromBackground = false)
        ) {
            leave()
            return
        }
        val now = now()
        val input = when (command) {
            ServiceCommand.START -> {
                recovery.starting()
                engine.submit(EngineInput.Resources(now, batteryPercent = battery.percent))
                engine.submit(EngineInput.ConfigureWorkout(WorkoutPreferences.load(this)))
                EngineInput.Start(now)
            }

            // The policy forwards it only during the warm-up; the engine refuses it once the run records (R1).
            ServiceCommand.CONFIGURE -> EngineInput.ConfigureWorkout(WorkoutPreferences.load(this))

            ServiceCommand.CANCEL -> EngineInput.Reset

            ServiceCommand.PAUSE -> EngineInput.Pause(now)

            ServiceCommand.RESUME -> EngineInput.Resume(now)

            ServiceCommand.LAP -> EngineInput.MarkLap(now)

            ServiceCommand.STOP -> EngineInput.Stop(now)

            ServiceCommand.MUTE_ALERTS -> EngineInput.SetAlertsMuted(true)

            ServiceCommand.UNMUTE_ALERTS -> EngineInput.SetAlertsMuted(false)

            // The policy forwards it only for a stopped run with no new run requested: the reset ends the summary.
            ServiceCommand.DISMISS -> EngineInput.Reset

            else -> return
        }
        engine.submit(input)
    }

    private fun recover() {
        if (!foreground.enter(engine.state.value, fromBackground = true)) {
            Log.w(TAG, "restarted after a kill; no foreground type allowed from the background")
            // Still save old/unknown-boot runs. No unsafe resume without a foreground service.
            checkRecovery()
            leave()
            return
        }
        checkRecovery(sticky = true, ready = { leave() })
    }

    /** The engine serializes restore with sensor delivery; its state flow survives the recovery. */
    @Suppress("TooGenericExceptionCaught") // Publish restore failures without killing the engine.
    private fun restoreRun(mode: RecoveryMode, fromBackground: Boolean = false) {
        if (!recovery.state.value.pending || (
                mode == RecoveryMode.RESUME_SAME_BOOT &&
                    !foreground.enter(engine.state.value, fromBackground)
                )
        ) {
            return
        }
        val candidate = recovery.choose(mode) ?: return
        requestedRun = true
        runBattery.setup = batterySetup()
        backgroundSave = fromBackground && mode == RecoveryMode.SAVE
        // A cold launch created a bound-only service. Keep it started after the activity unbinds;
        // the null-action start is a no-op while requestedRun/recording is active.
        if (!fromBackground) startService(Intent(this, RecordingService::class.java))
        engine.restore {
            recovery.restoreStarted(candidate)
            try {
                JournalRecovery.restore(
                    candidate.file,
                    mode,
                    clock = SystemClock::elapsedRealtimeNanos,
                    progress = recovery.progress,
                    cancelled = recovery.isRestoreCancelled
                )
            } catch (_: JournalReadCancelledException) {
                main.post {
                    if (!recovery.state.value.restoring) return@post
                    requestedRun = false
                    backgroundSave = false
                    foreground.leave()
                    stopSelf()
                    recovery.cancelled(candidate)
                }
                null
            } catch (error: Exception) {
                main.post {
                    requestedRun = false
                    backgroundSave = false
                    foreground.leave()
                    stopSelf()
                    recovery.failed(error, candidate)
                }
                null
            }
        }
        if (mode == RecoveryMode.RESUME_SAME_BOOT) {
            engine.submit(EngineInput.Resources(now(), batteryPercent = battery.percent))
            engine.submit(EngineInput.Tick(now()))
        }
    }

    private fun leave() {
        requestedRun = false
        foreground.leave()
        stopSelf()
    }

    private fun tick() {
        val phase = lastPhase
        val time = now()
        diagnosticsView.value = diagnostics.snapshot(time.elapsedRealtimeNanos / NANOS_PER_MILLI)
        // The diagnostics and sensors screens collect this view; only then is a 5 s RSSI worth it (#273).
        ble.watchRssi(diagnosticsView.subscriptionCount.value > 0)
        // R1: only a warm-up is cancelled; the engine also ignores a reset once the run records.
        if (warmUpTimeout.shouldCancel(phase, time)) {
            Log.i(TAG, "warm-up left alone for ${warmUpTimeout.limit}: cancelled")
            engine.submit(EngineInput.Reset)
            return
        }
        if (summaryHold.shouldRelease(phase, time)) {
            Log.i(TAG, "summary left alone for ${summaryHold.limit}: released")
            main.post(::releaseSummary)
            return
        }
        if (ServiceStartPolicy.needsForeground(phase)) {
            engine.submit(EngineInput.Resources(time, battery.percent, readAvailableBytes()))
            engine.submit(EngineInput.Tick(time))
        }
    }

    /**
     * Main thread, like every start: a run requested meanwhile resets the stopped run itself, so this reset can
     * never land after its Prepare or Start (R1).
     */
    private fun releaseSummary() {
        if (!requestedRun &&
            engine.state.value.phase == RunPhase.STOPPED
        ) {
            engine.submit(EngineInput.Reset)
        }
    }

    /** Engine thread: must not block (R6), so the notification work goes to the main thread. */
    private fun onProcessed(state: RunState) {
        debugTrace.follow(state)
        val previous = lastPhase
        val changed = state.phase != previous
        val newlyFailed = state.journalFailed && !lastJournalFailed
        lastPhase = state.phase
        lastJournalFailed = state.journalFailed
        runLog.follow(state)
        runBattery.follow(state, changed)
        // Lock-free: a run left unstopped by this process makes the next recovery check scan again (#212).
        recovery.follow(state)
        // Clear restoring only after the engine published the restored run so the UI never flashes Home.
        if (state.phase != RunPhase.IDLE &&
            recovery.state.value.restoring
        ) {
            recovery.restored(state.journalSaved)
        }
        followRun(state, changed)
        // Only queues to the IMU and runpod threads, and only when something changed.
        imu.follow(state, imuMode)
        runpod.follow(
            runId = state.run?.id,
            running = state.phase == RunPhase.RUNNING,
            active = state.phase == RunPhase.RUNNING || state.phase == RunPhase.PAUSED,
            lowBattery = state.resources.lowBattery
        )
        main.post {
            feedback.update(state)
            if (newlyFailed && state.phase != RunPhase.STOPPED) {
                Log.e(TAG, "journal failed in ${state.phase}", engine.failure.value)
            }
            if (!changed) return@post
            RunTileService.requestUpdate(this)
            onPhaseChanged(state, previous)
        }
    }

    private fun onPhaseChanged(state: RunState, previous: RunPhase) {
        when {
            ServiceStartPolicy.needsForeground(state.phase) -> notification.update(state)

            state.phase == RunPhase.STOPPED -> onStopped(state)

            // The warm-up was cancelled: no run, so no foreground and no notification.
            state.phase == RunPhase.IDLE && previous == RunPhase.PREPARING -> leave()

            // The summary was left or timed out (#213); a new run resets it too, and keeps the service.
            state.phase == RunPhase.IDLE &&
                previous == RunPhase.STOPPED &&
                !requestedRun -> {
                if (RecoveryScanner.of(this).known()?.primary != null) {
                    foreground.leave()
                    checkRecovery()
                } else {
                    leave()
                }
            }

            else -> Unit
        }
    }

    /**
     * Engine thread: the sensors follow the run. The warm-up toggle (#218) changes the mode without a phase
     * change; a restored run brings its own. Each call only queues work (R6).
     */
    private fun followRun(state: RunState, changed: Boolean) {
        val mode = state.workoutSettings.runSettings.runMode
        val modeChanged = mode != lastMode
        lastMode = mode
        if (changed) {
            RunTileState.phase = state.phase
            // Only posts to the BLE thread: paired sensors connect from the warm-up to the stop.
            ble.follow(state.phase)
        }
        if (changed || modeChanged) {
            // Non-blocking: the controller only queues requests to Health Services. Indoor: treadmill, no GPS.
            exercise.follow(exercisePhase(state), mode)
            // Only posts to the location thread: fused updates from the warm-up to the stop, never indoors.
            location.follow(state.phase, mode)
        }
    }

    /**
     * Main thread: a successfully closed journal can be exported; a failed one stays recoverable. The service
     * leaves the foreground but stays started, with its Ongoing Activity, for the summary (#213, #311)
     * until [ServiceCommand.DISMISS] or [summaryHold] resets the stopped run.
     */
    private fun onStopped(state: RunState) {
        requestedRun = false
        // A background save has no summary on screen: it leaves completely below.
        if (!backgroundSave) {
            foreground.leaveForSummary(state, summaryHold.limit + SUMMARY_TIMEOUT_MARGIN)
        }
        val stopReason = (state.run?.events?.lastOrNull() as? RunEvent.Stopped)?.reason
        if (state.journalSaved &&
            stopReason == StopReason.RECOVERY
        ) {
            exercise.finishRecoveredExercise()
        }
        if (state.journalSaved && stopReason != StopReason.USER) requestPhoneSync()
        if (state.journalFailed) {
            Log.e(TAG, "journal failed; retained file needs recovery", engine.failure.value)
        }
        if (backgroundSave) {
            backgroundSave = false
            leave()
        }
    }

    /** Health Services, fused location and BLE samples and events go to the engine, which journals both (#60). */
    private inner class EngineFeed : SensorListener {
        override fun onSample(sample: Sample) {
            engine.submit(EngineInput.SampleReceived(sample))
            debugTrace.onSample(sample)
            diagnostics.onSample(sample)
        }

        override fun onEvent(event: SensorEvent) {
            engine.submit(EngineInput.SensorReceived(event))
            debugTrace.onEvent(event)
            diagnostics.onEvent(event)
            sensorLog.event(event)
        }
    }

    /** BLE thread: hands the link status and log lines to the diagnostics, never blocking it (#20). */
    private inner class BleDiagnostics : BleObserver {
        override fun log(line: BleLogLine) = sensorLog.ble(line)

        override fun links(statuses: List<BleLinkStatus>) = diagnostics.onBleLinks(statuses)
    }

    companion object {
        private const val TAG = "RecordingService"

        /** The service's own [SummaryHold] ends the summary first; the system timeout is only a backstop. */
        private val SUMMARY_TIMEOUT_MARGIN = 1.minutes
        private const val NANOS_PER_MILLI = 1_000_000L
        private val STARTUP_COMMANDS =
            setOf(ServiceCommand.START, ServiceCommand.PREPARE, ServiceCommand.RESTART)

        fun actionOf(command: ServiceCommand) = "com.runpro.wear.action.${command.name}"

        fun intent(context: Context, command: ServiceCommand): Intent =
            Intent(context, RecordingService::class.java).setAction(actionOf(command))
    }
}

private fun commandOf(action: String?): ServiceCommand? =
    ServiceCommand.entries.firstOrNull { action == RecordingService.actionOf(it) }

private fun now() = Timestamp(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())
