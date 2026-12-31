package com.runpro.wear

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.wear.ambient.AmbientLifecycleObserver
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.SourceDiagnostic
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.Distance
import com.runpro.core.model.ImuMode
import com.runpro.core.model.RunId
import com.runpro.core.model.RunMode
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.recording.RecoveryMode
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.display.AmbientRefresh
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.location.LocationStatus
import com.runpro.core.recording.service.BatteryAdvice
import com.runpro.core.recording.service.BatteryGuidance
import com.runpro.core.recording.service.BatteryUse
import com.runpro.core.recording.service.PermissionReadiness
import com.runpro.core.recording.service.RunPermission
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.recording.service.ServicePermissions
import com.runpro.core.recording.service.ServiceStartPolicy
import com.runpro.wear.ambient.AmbientDisplay
import com.runpro.wear.ambient.AmbientRunHost
import com.runpro.wear.ble.BlePreferences
import com.runpro.wear.ble.SensorActivity
import com.runpro.wear.config.WatchConfigSyncer
import com.runpro.wear.diagnostics.DiagnosticsExport
import com.runpro.wear.diagnostics.DiagnosticsScreen
import com.runpro.wear.history.RunHistoryHost
import com.runpro.wear.history.WatchHistory
import com.runpro.wear.imu.ImuPreferences
import com.runpro.wear.sync.PhoneSync
import com.runpro.wear.tile.RunTile
import com.runpro.wear.workouts.WatchWorkoutSync
import com.runpro.wear.workouts.WatchWorkouts
import com.runpro.wear.workouts.WorkoutLibraryState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Binds to [RecordingService] and shows [RunProScreen], [RunHistoryHost] and diagnostics (#20).
 *
 * Always-on (#26): during a warm-up, a run or its post-run summary (#213) the always-on screen shows
 * [AmbientRunHost] with fewer redraws; otherwise RunPro gives the screen back to the watch face, also when the
 * summary ends (left or timed out) while the screen is already always-on. The start tile opens this activity
 * and asks for **Get ready**, which is sent only once bound, with the permissions granted and no run in progress.
 */
@Suppress("TooManyFunctions") // one thin host per screen over the service state
class MainActivity : ComponentActivity() {
    private var workoutSettings by mutableStateOf(WorkoutSettings())
    private var imuMode by mutableStateOf(ImuPreferences.DEFAULT)
    private var readiness by mutableStateOf(ServicePermissions.readiness(emptySet()))
    private var advice by mutableStateOf(emptyList<BatteryAdvice>())
    private var runState by mutableStateOf<StateFlow<RunState>>(MutableStateFlow(RunState()))
    private var exercise by mutableStateOf<StateFlow<ExerciseStatus>>(
        MutableStateFlow(ExerciseStatus())
    )
    private var location by mutableStateOf<StateFlow<LocationStatus>>(
        MutableStateFlow(LocationStatus())
    )
    private var diagnostics by mutableStateOf<StateFlow<List<SourceDiagnostic>>>(
        MutableStateFlow(emptyList())
    )
    private var battery by mutableStateOf<StateFlow<BatteryUse?>>(MutableStateFlow(null))
    private var ambient by mutableStateOf<AmbientDisplay?>(null)
    private var pendingAmbient: AmbientLifecycleObserver.AmbientDetails? = null
    private var recovery by mutableStateOf<StateFlow<RunRecoveryState>>(
        MutableStateFlow(RunRecoveryState())
    )
    private var chooseRecovery: (RecoveryMode) -> Unit = {}
    private var recoveryScreenShown: () -> Unit = {}
    private var cancelRecovery: () -> Unit = {}
    private var discardRecovery: () -> Unit = {}
    private var retryRecovery: () -> Unit = {}
    private var dismissRecoveryProblem: () -> Unit = {}
    private var keepScreenOnChanged: (Boolean, Boolean) -> Unit = { _, _ -> }
    private var bound = false
    private var bindingRegistered = false
    private var started = false
    private var recoveryObservation: Job? = null
    private var resumed = false
    private var getReadyFromTile = false

    /** Internal for tests: Robolectric's ShadowActivity does not expose moveTaskToBack calls. */
    internal var moveToBack: () -> Boolean = { moveTaskToBack(true) }
    private var backgroundLocationSkipped by mutableStateOf(false)
    private var strapPaired by mutableStateOf(false)
    private var footpodPaired by mutableStateOf(false)
    private var showingSettings by mutableStateOf(false)
    private var showingHistory by mutableStateOf(false)
    private var showingDataScreens by mutableStateOf(false)
    private var showingDiagnostics by mutableStateOf(false)
    private var dataScreens by mutableStateOf(DataScreens.DEFAULT)
    private var calibrationAdvice by mutableStateOf(CalibrationAdvice())
    private lateinit var history: WatchHistory
    private lateinit var workouts: WatchWorkouts

    private val askPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh() }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            (binder as? RecordingService.LocalBinder)?.let {
                runState = it.state
                exercise = it.exercise
                location = it.location
                diagnostics = it.diagnostics
                battery = it.battery
                recovery = it.recovery
                observeRecovery(it.recovery)
                chooseRecovery = it::recoverRun
                recoveryScreenShown = it::recoveryScreenShown
                cancelRecovery = it::cancelRecovery
                discardRecovery = it::discardRecovery
                retryRecovery = it::retryRecovery
                dismissRecoveryProblem = it::dismissRecoveryProblem
                keepScreenOnChanged = it::keepScreenOnChanged
                bound = true
                pendingAmbient?.let { details ->
                    pendingAmbient = null
                    applyEnterAmbient(details)
                }
                getReadyIfAsked()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            recoveryObservation?.cancel()
            runState = MutableStateFlow(RunState())
            exercise = MutableStateFlow(ExerciseStatus())
            location = MutableStateFlow(LocationStatus())
            diagnostics = MutableStateFlow(emptyList())
            battery = MutableStateFlow(null)
            recovery = MutableStateFlow(RunRecoveryState())
            chooseRecovery = {}
            recoveryScreenShown = {}
            cancelRecovery = {}
            discardRecovery = {}
            retryRecovery = {}
            dismissRecoveryProblem = {}
            keepScreenOnChanged = { _, _ -> }
            bound = false
        }
    }

    /** Internal for tests: Robolectric has no Wear shared library, so no observer calls it there. */
    internal val ambientCallback = object : AmbientLifecycleObserver.AmbientLifecycleCallback {
        override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
            if (!bound) {
                pendingAmbient = ambientDetails
                return
            }
            applyEnterAmbient(ambientDetails)
        }

        override fun onUpdateAmbient() {
            ambient = ambient?.let { it.copy(updates = it.updates + 1) }
        }

        override fun onExitAmbient() {
            pendingAmbient = null
            ambient = null
        }
    }

    private fun applyEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
        // A found run waits on screen for the choice. A check alone does not: leaving no longer cuts it (#212).
        if (recovery.value.blocked && !recovery.value.checking) return
        if (!AmbientRefresh.staysInAmbient(runState.value.phase)) {
            // No run: the watch face is the cheaper always-on screen.
            moveToBack()
            return
        }
        ambient = AmbientDisplay(
            burnInProtection = ambientDetails.burnInProtectionRequired,
            lowBit = ambientDetails.deviceHasLowBitAmbient
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observeAmbient()
        askedFromTile(intent)
        workoutSettings = WorkoutPreferences.load(this)
        dataScreens = DataScreenPreferences.load(this)
        imuMode = ImuPreferences.load(this)
        history = WatchHistory.forContext(this)
        workouts = WatchWorkouts.forContext(this)
        // The interval template saved before the library (#24, #152) becomes a library workout, once.
        workouts.migrate(workoutSettings.structuredWorkout)
        // Runs waiting for the phone are sent again whenever the app opens (#30).
        PhoneSync.request(this)
        setContent {
            KeepScreenOnEffect(runState, workoutSettings.runSettings.keepScreenOn)
            // The interactive screens keep their saved state (data page, stop confirmation) across ambient.
            val saved = rememberSaveableStateHolder()
            val display = ambient
            val recoveryState by recovery.collectAsState()
            LaunchedEffect(recoveryState.pending, recoveryState.blocked) {
                recoveryChanged(recoveryState)
            }
            // Swipe-to-dismiss is off (#142): the back button closes the open screen, the topmost first.
            BackHandler(
                enabled =
                    showingDiagnostics || showingDataScreens || showingSettings || showingHistory
            ) {
                when {
                    showingDiagnostics -> showingDiagnostics = false
                    showingDataScreens -> showingDataScreens = false
                    showingSettings -> showingSettings = false
                    else -> showingHistory = false
                }
            }
            when {
                recoveryState.blocked -> RecoveryScreen(
                    recoveryState,
                    resume = { chooseRecovery(RecoveryMode.RESUME_SAME_BOOT) },
                    save = { chooseRecovery(RecoveryMode.SAVE) },
                    discard = discardRecovery,
                    cancel = cancelRecovery,
                    retry = retryRecovery,
                    dismissProblem = dismissRecoveryProblem
                )

                display != null -> {
                    AmbientRunHost(runState, display)
                    LeaveAmbientWithoutRun(runState)
                }

                showingDiagnostics -> saved.SaveableStateProvider("diagnostics") {
                    DiagnosticsContent()
                }

                else -> saved.SaveableStateProvider("run") { RunProContent() }
            }
        }
    }

    /**
     * The ambient controller lives in the watch's Wear shared library. Without it (not a watch, or a test) the
     * screen simply goes to the watch face with the Ongoing Activity chip, as before #26.
     */
    private fun observeAmbient() {
        try {
            lifecycle.addObserver(AmbientLifecycleObserver(this, ambientCallback))
        } catch (e: LinkageError) {
            Log.w(TAG, "no always-on support on this device", e)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        askedFromTile(intent)
    }

    private fun askedFromTile(intent: Intent?) {
        if (intent?.getStringExtra(RunTile.EXTRA_ACTION) == RunTile.ACTION_GET_READY) {
            getReadyFromTile = true
            // The runner wants the run, not a screen opened before.
            showingSettings = false
            showingHistory = false
            showingDataScreens = false
            showingDiagnostics = false
        }
    }

    /** The tile's **Get ready**: like the button, only with the permissions and without a run (#26). */
    private fun getReadyIfAsked() {
        if (!getReadyFromTile || !bound || !resumed) return
        if (recovery.value.blocked) return
        getReadyFromTile = false
        val decision = ServiceStartPolicy.decide(ServiceCommand.PREPARE, runState.value.phase)
        if (readiness.canStart && decision == ServiceStartPolicy.Decision.PREPARE_RUN) {
            // Like the Free run button of Home: a workout is started from its preview only (#153).
            selectWorkout(null)
            send(ServiceCommand.PREPARE)
        }
    }

    /** The summary was reset (left or timed out, #213) while always-on: the watch face takes the screen back. */
    @Composable
    private fun LeaveAmbientWithoutRun(stateFlow: StateFlow<RunState>) {
        LaunchedEffect(stateFlow) {
            stateFlow.first { !AmbientRefresh.staysInAmbient(it.phase) }
            moveToBack()
        }
    }

    /**
     * The saved setting, not the run's copy, so the controls' toggle applies at once mid-run (#251); the flag
     * still clears outside warm-up and run.
     */
    @Composable
    private fun KeepScreenOnEffect(stateFlow: StateFlow<RunState>, enabled: Boolean) {
        val currentRun by stateFlow.collectAsState()
        val keepScreenOn = ServiceStartPolicy.needsForeground(currentRun.phase) && enabled
        DisposableEffect(keepScreenOn) {
            if (keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            onDispose {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    @Composable
    private fun RunProContent() {
        val currentRun by runState.collectAsState()
        val syncRevision by PhoneSync.revision.collectAsState()
        val workoutSyncRevision by WatchWorkoutSync.revision.collectAsState()
        val configRevision by WatchConfigSyncer.revision.collectAsState()
        val canShowHistory =
            currentRun.phase == RunPhase.IDLE || currentRun.phase == RunPhase.STOPPED
        LaunchedEffect(canShowHistory) {
            if (!canShowHistory) {
                showingHistory = false
                showingSettings = false
                showingDataScreens = false
            } else {
                // A phone configuration that waited for the run to end applies now (#223).
                WatchConfigSyncer.request(this@MainActivity)
            }
        }
        LaunchedEffect(configRevision) {
            // Applied by the config thread only while no run is active (#223): reload the saved settings.
            if (configRevision > 0L) reloadConfig()
        }
        LaunchedEffect(showingHistory, canShowHistory, syncRevision, currentRun.phase) {
            if (canShowHistory) {
                if (showingHistory) history.refresh() else history.refreshPendingExports()
            }
        }
        LaunchedEffect(workoutSyncRevision) {
            if (workoutSyncRevision > 0L) workouts.refresh()
        }
        val theme = workoutSettings.runSettings.theme
        if (showingDataScreens && canShowHistory) {
            DataScreenEditor(
                dataScreens,
                update = {
                    dataScreens = it
                    DataScreenPreferences.save(this, it)
                },
                close = { showingDataScreens = false },
                theme = theme
            )
        } else if (showingSettings && canShowHistory) {
            SettingsContent()
        } else if (showingHistory && canShowHistory) {
            RunHistoryHost(
                historyState = history.state,
                onRetryExport = history::retryExport,
                onDelete = history::delete,
                onClearFeedback = history::clearFeedback,
                onClose = { showingHistory = false },
                theme = theme
            )
        } else {
            RunScreen()
        }
    }

    /** Settings, with the pending GPS calibration suggestion for the watch (#220). */
    @Composable
    private fun SettingsContent() {
        SettingsScreen(
            workoutSettings.runSettings,
            update = {
                workoutSettings = workoutSettings.copy(runSettings = it)
                WorkoutPreferences.save(this, workoutSettings)
            },
            close = { showingSettings = false },
            openDiagnostics = { showingDiagnostics = true },
            advice = calibrationAdvice,
            updateAdvice = {
                calibrationAdvice = it
                CalibrationAdvicePreferences.save(this, it)
            }
        )
    }

    @Composable
    private fun RunScreen() {
        val library by workouts.state.collectAsState()
        val historyState by history.state.collectAsState()
        RunProScreen(
            SetupState(
                readiness,
                advice,
                backgroundLocationSkipped,
                workoutSettings,
                imuMode,
                strapPaired,
                footpodPaired,
                library,
                calibrationAdvice,
                historyState.pendingExports
            ),
            runState,
            exercise,
            setupActions(),
            location,
            dataScreens,
            battery
        )
    }

    /** Any phase: the live view helps during a warm-up or a run; export only outside a run (#20). */
    @Composable
    private fun DiagnosticsContent() {
        val phase = runState.collectAsState().value.phase
        DiagnosticsScreen(
            rows = diagnostics,
            export = DiagnosticsExport.status,
            onExport = if (phase == RunPhase.IDLE || phase == RunPhase.STOPPED) {
                { DiagnosticsExport.request(this, diagnostics.value) }
            } else {
                null
            },
            close = { showingDiagnostics = false },
            theme = workoutSettings.runSettings.theme
        )
    }

    private fun setupActions() = SetupActions(
        askForeground = { ask(readiness.missingForeground) },
        askBackgroundLocation = { ask(listOf(RunPermission.BACKGROUND_LOCATION)) },
        skipBackgroundLocation = { backgroundLocationSkipped = true },
        confirmSleepingApps = {
            prefs().edit { putBoolean(KEY_SLEEPING_APPS_CHECKED, true) }
            refresh()
        },
        command = ::send,
        configureWorkout = {
            workoutSettings = it
            WorkoutPreferences.save(this, it)
        },
        refreshWorkouts = workouts::refresh,
        deleteWorkout = workouts::delete,
        configureImu = {
            imuMode = it
            ImuPreferences.save(this, it)
        },
        openSettings = { showingSettings = true },
        openDataScreens = { showingDataScreens = true },
        // The LaunchedEffect on showingHistory refreshes the list (#172).
        openHistory = { showingHistory = true },
        openSensors = {
            startActivity(Intent(this, SensorActivity::class.java))
        },
        openDiagnostics = { showingDiagnostics = true },
        toggleKeepScreenOn = ::toggleKeepScreenOn,
        // Review GPS calibration suggestions (#220); sync starts before the analysis (#243).
        saveRun = { runId ->
            history.refreshPendingExports()
            if (runId == null) {
                PhoneSync.request(this)
            } else {
                WatchCalibrationAdvisor(this, requestSync = { PhoneSync.request(this) })
                    .review(runId) { calibrationAdvice = it }
            }
        },
        discardRun = history::delete,
        // The calibration requests the sync itself, once it is in the journal (#219).
        calibrateRun = { runId, target ->
            history.refreshPendingExports()
            WatchCalibration(this, requestSync = { PhoneSync.request(this) })
                .calibrate(runId, target) { workoutSettings = WorkoutPreferences.load(this) }
        },
        selectRunMode = ::selectRunMode
    )

    /** The last choice is the next run's default (#218); the service applies it to the warm-up. */
    private fun selectRunMode(mode: RunMode) {
        workoutSettings = workoutSettings.copy(
            runSettings = workoutSettings.runSettings.copy(runMode = mode)
        )
        WorkoutPreferences.save(this, workoutSettings)
        send(ServiceCommand.CONFIGURE)
    }

    /**
     * The run controls' toggle (#251): saved as the setting and applied to the window at once. Display only:
     * no command is sent, so the run, its journal and its copy of the settings stay unchanged (R1, R2, R6).
     * Logs the transition to the sensor log (#301) so battery logs reflect mid-run changes.
     */
    private fun toggleKeepScreenOn() {
        val runSettings = workoutSettings.runSettings
        val previous = runSettings.keepScreenOn
        val next = !previous
        workoutSettings = workoutSettings.copy(
            runSettings = runSettings.copy(keepScreenOn = next)
        )
        WorkoutPreferences.save(this, workoutSettings)
        keepScreenOnChanged(previous, next)
    }

    /** The workout of the next run; the service copies the saved settings into the run at the start. */
    private fun selectWorkout(workout: StructuredWorkout?) {
        workoutSettings = workoutSettings.copy(workout = null, structuredWorkout = workout)
        WorkoutPreferences.save(this, workoutSettings)
    }

    private fun recoveryChanged(state: RunRecoveryState) {
        if (state.pending) recoveryScreenShown()
        if (!state.blocked) getReadyIfAsked()
    }

    private fun observeRecovery(states: StateFlow<RunRecoveryState>) {
        recoveryObservation?.cancel()
        // Unlike the window recomposer this collector also runs while the screen is off, so an empty
        // scan or completed recovery releases the idle binding without waiting for another wake.
        recoveryObservation = lifecycleScope.launch {
            states.collect { if (!it.blocked && !started) releaseBinding() }
        }
    }

    override fun onDestroy() {
        releaseBinding()
        history.close()
        workouts.close()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        started = true
        val intent = Intent(this, RecordingService::class.java)
        if (!bindingRegistered) {
            bindingRegistered = bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh() // the runner may come back after the adb exemption or the phone settings
        // Publishes the watch configuration if the phone has not got it yet (#223, off the main thread).
        WatchConfigSyncer.request(this)
        val phase = runState.value.phase
        if (phase == RunPhase.IDLE || phase == RunPhase.STOPPED) history.refreshPendingExports()
        resumed = true
        getReadyIfAsked()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onStop() {
        started = false
        pendingAmbient = null
        // A recovery prompt/restore has no foreground run yet. Screen-off must not destroy its only
        // service and recreate every worker on wake (#258). Release on leaving recovery or destruction.
        if (!recovery.value.blocked) releaseBinding()
        super.onStop()
    }

    private fun releaseBinding() {
        if (!bindingRegistered) return
        bindingRegistered = false
        bound = false
        recoveryObservation?.cancel()
        unbindService(connection)
    }

    private fun reloadConfig() {
        workoutSettings = WorkoutPreferences.load(this)
        dataScreens = DataScreenPreferences.load(this)
        imuMode = ImuPreferences.load(this)
    }

    private fun refresh() {
        // The runner comes back here from the sensors screen (paired sensors & source priorities).
        workoutSettings = WorkoutPreferences.load(this)
        calibrationAdvice = CalibrationAdvicePreferences.load(this)
        val paired = BlePreferences.load(this)
        strapPaired = paired.any { it.kind == BleSensorKind.HEART_RATE }
        footpodPaired = paired.any {
            it.kind == BleSensorKind.FOOTPOD || it.kind == BleSensorKind.STRYD
        }
        readiness = ServicePermissions.readiness(AndroidPermissions.granted(this))
        val power = getSystemService(PowerManager::class.java)
        advice = BatteryGuidance.advice(
            ignoringOptimizations = power.isIgnoringBatteryOptimizations(packageName),
            manufacturer = Build.MANUFACTURER,
            sleepingAppsChecked = prefs().getBoolean(KEY_SLEEPING_APPS_CHECKED, false)
        )
    }

    private fun ask(permissions: List<RunPermission>) {
        val platform = permissions.flatMap { AndroidPermissions.platform(it) }
        if (platform.isEmpty()) refresh() else askPermissions.launch(platform.toTypedArray())
    }

    private fun send(command: ServiceCommand) {
        val intent = RecordingService.intent(this, command)
        // These may enter the foreground; the others only reach a service that already is.
        if (command == ServiceCommand.PREPARE || command == ServiceCommand.START) {
            ContextCompat.startForegroundService(this, intent)
        } else {
            startService(intent)
        }
    }

    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private companion object {
        const val TAG = "MainActivity"
        const val PREFS = "setup"
        const val KEY_SLEEPING_APPS_CHECKED = "sleeping_apps_checked"
    }
}

/** What the setup part of the screen shows. */
data class SetupState(
    val readiness: PermissionReadiness,
    val advice: List<BatteryAdvice>,
    val backgroundLocationSkipped: Boolean,
    val workoutSettings: WorkoutSettings = WorkoutSettings(),
    val imuMode: ImuMode = ImuPreferences.DEFAULT,
    /** A heart rate strap is paired: the warm-up says when it is not streaming yet (#123). */
    val strapPaired: Boolean = false,
    /** A footpod (or Stryd) is paired: an indoor warm-up says when it is not streaming yet (#218). */
    val footpodPaired: Boolean = false,
    /** The workout library (#153). */
    val library: WorkoutLibraryState = WorkoutLibraryState(),
    /** Pending GPS calibration suggestions (#220): the summary of the run that made one mentions it. */
    val calibrationAdvice: CalibrationAdvice = CalibrationAdvice(),
    /** Stopped runs whose FIT export is still pending (#244): shown on Home without blocking controls. */
    val pendingExports: Int = 0
)

class SetupActions(
    val askForeground: () -> Unit,
    val askBackgroundLocation: () -> Unit,
    val skipBackgroundLocation: () -> Unit,
    val confirmSleepingApps: () -> Unit,
    val command: (ServiceCommand) -> Unit,
    val configureWorkout: (WorkoutSettings) -> Unit = {},
    val configureImu: (ImuMode) -> Unit = {},
    val openHistory: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val openSensors: () -> Unit = {},
    val openDataScreens: () -> Unit = {},
    val openDiagnostics: () -> Unit = {},
    /** The run controls' Keep screen on toggle (#251): display only, never a service command. */
    val toggleKeepScreenOn: () -> Unit = {},
    val refreshWorkouts: () -> Unit = {},
    val deleteWorkout: (String) -> Unit = {},
    /** Save: the stopped run (null if unknown) is reviewed for calibration suggestions (#220), then sent. */
    val saveRun: (RunId?) -> Unit = {},
    val discardRun: (RunId) -> Unit = {},
    /** "Calibrate and save" (#219): corrects the stopped run to the treadmill's distance, then sends it. */
    val calibrateRun: (RunId, Distance) -> Unit = { _, _ -> },
    /** The warm-up run mode toggle (#218): saved as the next default and applied to the warm-up. */
    val selectRunMode: (RunMode) -> Unit = {}
)
