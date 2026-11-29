package com.runpro.wear

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.SourceDiagnostic
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.exercise.ExerciseStatus
import com.runpro.core.recording.imu.ImuMode
import com.runpro.core.recording.location.LocationStatus
import com.runpro.core.recording.service.BatteryAdvice
import com.runpro.core.recording.service.BatteryGuidance
import com.runpro.core.recording.service.PermissionReadiness
import com.runpro.core.recording.service.RunPermission
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.core.recording.service.ServicePermissions
import com.runpro.wear.ble.BlePreferences
import com.runpro.wear.ble.SensorActivity
import com.runpro.wear.diagnostics.DiagnosticsExport
import com.runpro.wear.diagnostics.DiagnosticsScreen
import com.runpro.wear.history.RunHistoryHost
import com.runpro.wear.history.WatchHistory
import com.runpro.wear.imu.ImuPreferences
import com.runpro.wear.sync.PhoneSync
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Binds to [RecordingService] and shows [RunProScreen], [RunHistoryHost] and diagnostics (#20). */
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
    private var backgroundLocationSkipped by mutableStateOf(false)
    private var strapPaired by mutableStateOf(false)
    private var showingSettings by mutableStateOf(false)
    private var showingHistory by mutableStateOf(false)
    private var showingDataScreens by mutableStateOf(false)
    private var showingDiagnostics by mutableStateOf(false)
    private var dataScreens by mutableStateOf(DataScreens.DEFAULT)
    private lateinit var history: WatchHistory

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
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            runState = MutableStateFlow(RunState())
            exercise = MutableStateFlow(ExerciseStatus())
            location = MutableStateFlow(LocationStatus())
            diagnostics = MutableStateFlow(emptyList())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        workoutSettings = WorkoutPreferences.load(this)
        dataScreens = DataScreenPreferences.load(this)
        imuMode = ImuPreferences.load(this)
        history = WatchHistory.forContext(this)
        // Runs waiting for the phone are sent again whenever the app opens (#30).
        PhoneSync.request(this)
        setContent { if (showingDiagnostics) DiagnosticsContent() else RunProContent() }
    }

    @Composable
    private fun RunProContent() {
        val currentRun by runState.collectAsState()
        val syncRevision by PhoneSync.revision.collectAsState()
        val canShowHistory =
            currentRun.phase == RunPhase.IDLE || currentRun.phase == RunPhase.STOPPED
        LaunchedEffect(canShowHistory) {
            if (!canShowHistory) {
                showingHistory = false
                showingSettings = false
                showingDataScreens = false
            }
        }
        LaunchedEffect(showingHistory, canShowHistory, syncRevision) {
            if (showingHistory && canShowHistory) history.refresh()
        }
        if (showingDataScreens && canShowHistory) {
            DataScreenEditor(
                dataScreens,
                update = {
                    dataScreens = it
                    DataScreenPreferences.save(this, it)
                },
                close = { showingDataScreens = false }
            )
        } else if (showingSettings && canShowHistory) {
            SettingsScreen(
                workoutSettings.runSettings,
                update = {
                    workoutSettings = workoutSettings.copy(runSettings = it)
                    WorkoutPreferences.save(this, workoutSettings)
                },
                close = { showingSettings = false },
                openDiagnostics = { showingDiagnostics = true }
            )
        } else if (showingHistory && canShowHistory) {
            RunHistoryHost(
                historyState = history.state,
                onRetryExport = history::retryExport,
                onDelete = history::delete,
                onClearFeedback = history::clearFeedback,
                onClose = { showingHistory = false }
            )
        } else {
            RunProScreen(
                SetupState(
                    readiness,
                    advice,
                    backgroundLocationSkipped,
                    workoutSettings,
                    imuMode,
                    strapPaired
                ),
                runState,
                exercise,
                setupActions(),
                location,
                dataScreens
            )
        }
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
            close = { showingDiagnostics = false }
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
        configureImu = {
            imuMode = it
            ImuPreferences.save(this, it)
        },
        openSettings = { showingSettings = true },
        openDataScreens = { showingDataScreens = true },
        openHistory = {
            showingHistory = true
            history.refresh()
        },
        openSensors = {
            startActivity(Intent(this, SensorActivity::class.java))
        },
        openDiagnostics = { showingDiagnostics = true }
    )

    override fun onDestroy() {
        history.close()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        val intent = Intent(this, RecordingService::class.java)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    override fun onResume() {
        super.onResume()
        refresh() // the runner may come back after the adb exemption or the phone settings
    }

    override fun onStop() {
        unbindService(connection)
        super.onStop()
    }

    private fun refresh() {
        // The runner comes back here from the sensors screen (paired sensors & source priorities).
        workoutSettings = WorkoutPreferences.load(this)
        strapPaired = BlePreferences.load(this).any { it.kind == BleSensorKind.HEART_RATE }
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
    val strapPaired: Boolean = false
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
    val openDiagnostics: () -> Unit = {}
)
