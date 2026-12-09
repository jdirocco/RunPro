package com.runpro.wear.config

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.runpro.core.recording.JournalRecovery
import com.runpro.core.recording.service.ServiceStartPolicy
import com.runpro.core.sync.ConfigOrigin
import com.runpro.core.sync.WatchConfig
import com.runpro.core.sync.WatchConfigSnapshot
import com.runpro.core.sync.WatchConfigSync
import com.runpro.core.sync.WatchConfigSyncProtocol
import com.runpro.core.sync.WatchConfigSyncState
import com.runpro.wear.DataScreenPreferences
import com.runpro.wear.WorkoutPreferences
import com.runpro.wear.imu.ImuPreferences
import com.runpro.wear.sync.WatchStorage
import com.runpro.wear.tile.RunTileState
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Writes this watch's configuration item on the Wearable Data Layer. */
fun interface WatchConfigTransport {
    /** Throws [IOException] when Play services refuses or times out. */
    fun put(payload: ByteArray)
}

/**
 * The watch side of the configuration sync (#223, ADR 0038), over [WatchConfigSync]:
 *
 * - [receive] applies a phone snapshot to the watch preferences on the calling Data Layer thread, never the
 *   main or recording thread (R6). While a run is preparing, running, paused or waiting to be recovered the
 *   snapshot is only stored as pending (R1, R2, R4): runs keep the settings snapshotted at Start.
 * - [request] runs on its own thread: it applies a pending snapshot once no run is active and publishes the
 *   saved configuration when it changed on the watch (or was never published).
 *
 * All state changes happen under one lock, so a local edit and an incoming snapshot never interleave (a
 * publish may hold it up to the Data Layer timeout; only background threads wait for it).
 */
internal object WatchConfigSyncer {
    private const val TAG = "WatchConfigSync"
    private const val PREFS = "config_sync"
    private const val KEY_STATE = "state"
    private const val PUT_TIMEOUT_S = 30L

    private val sync = WatchConfigSync(ConfigOrigin.WATCH)
    private val lock = Any()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor {
        Thread(it, "runpro-config").apply { isDaemon = true }
    }
    private val queued = AtomicBoolean(false)
    private val _revision = MutableStateFlow(0L)

    /** Increments whenever a phone snapshot changed the watch preferences; the UI reloads them. */
    val revision: StateFlow<Long> = _revision

    /** Test seam: the Data Layer item writer. */
    @Volatile var transport: (Context) -> WatchConfigTransport = ::dataLayerTransport

    /** Test seam: whether a run is preparing, running, paused or waiting to be recovered. */
    @Volatile var runActive: (Context) -> Boolean = ::isRunActive

    /** Test seam: called on the thread that persists an incoming configuration. */
    @Volatile var beforePersist: () -> Unit = {}

    /** Test seam: the wall clock stamping watch edits. */
    @Volatile var clockMillis: () -> Long = System::currentTimeMillis

    /** Any thread: queues one pass on the config thread (coalesced). */
    fun request(context: Context) {
        val app = context.applicationContext
        if (queued.compareAndSet(false, true)) {
            executor.execute {
                queued.set(false)
                pass(app)
            }
        }
    }

    /** Data Layer thread: reconciles one payload from the phone. */
    fun receive(context: Context, payload: ByteArray): WatchConfigSync.Outcome {
        val app = context.applicationContext
        val outcome = synchronized(lock) {
            val state = loadState(app)
            val received = sync.receive(state, payload, runActive(app))
            (received.outcome as? WatchConfigSync.Outcome.Applied)?.let {
                persist(app, it.snapshot.config)
            }
            if (received.state != state) saveState(app, received.state)
            received.outcome
        }
        log(outcome)
        // Mirrors an applied snapshot on the watch's own item, off this thread.
        if (outcome is WatchConfigSync.Outcome.Applied) request(app)
        return outcome
    }

    /** For tests: runs [request]'s work and waits for it. */
    internal fun awaitIdle() {
        executor.submit {}.get(PUT_TIMEOUT_S, TimeUnit.SECONDS)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun pass(context: Context) {
        try {
            synchronized(lock) {
                var state = loadState(context)
                sync.resumePending(state, runActive(context))?.let { resumed ->
                    log(resumed.outcome)
                    (resumed.outcome as? WatchConfigSync.Outcome.Applied)?.let {
                        persist(context, it.snapshot.config)
                    }
                    state = resumed.state
                    saveState(context, state)
                }
                when (val publish = sync.localChange(state, load(context), clockMillis())) {
                    is WatchConfigSync.Publish.Snapshot -> {
                        transport(context).put(WatchConfigSyncProtocol.encode(publish.snapshot))
                        saveState(context, sync.published(state, publish.snapshot))
                        Log.i(TAG, "published ${describe(publish.snapshot)}")
                    }

                    WatchConfigSync.Publish.UpToDate,
                    WatchConfigSync.Publish.AwaitingWatch,
                    WatchConfigSync.Publish.AwaitingPending -> Unit
                }
            }
        } catch (e: Exception) {
            // Play services missing or unreachable: the next edit or app start publishes again.
            Log.w(TAG, "config sync pass failed", e)
        }
    }

    /** The configuration saved in the watch preferences. */
    fun load(context: Context): WatchConfig = WatchConfig.of(
        WorkoutPreferences.load(context),
        DataScreenPreferences.load(context),
        ImuPreferences.load(context)
    )

    /** Writes [config] to disk without publishing; the selected workout and BLE pairings stay. */
    private fun persist(context: Context, config: WatchConfig) {
        beforePersist()
        WorkoutPreferences.write(
            context,
            config.applyTo(WorkoutPreferences.load(context)),
            commit = true
        )
        DataScreenPreferences.write(context, config.dataScreens, commit = true)
        ImuPreferences.write(context, config.imuMode, commit = true)
        _revision.value += 1
    }

    internal fun loadState(context: Context): WatchConfigSyncState =
        WatchConfigSyncState.decode(prefs(context).getString(KEY_STATE, null))

    private fun saveState(context: Context, state: WatchConfigSyncState) {
        prefs(context).edit(commit = true) { putString(KEY_STATE, state.encode()) }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun log(outcome: WatchConfigSync.Outcome) {
        when (outcome) {
            is WatchConfigSync.Outcome.Applied ->
                Log.i(TAG, "applied ${describe(outcome.snapshot)}")

            is WatchConfigSync.Outcome.Deferred ->
                Log.i(TAG, "run active, deferred ${describe(outcome.snapshot)}")

            is WatchConfigSync.Outcome.Stale ->
                Log.i(
                    TAG,
                    "ignored stale ${describe(outcome.snapshot)} (last ${outcome.lastEpochMillis})"
                )

            is WatchConfigSync.Outcome.Rejected -> Log.w(TAG, "rejected config: ${outcome.reason}")
        }
    }
}

private const val DATA_LAYER_TIMEOUT_S = 30L

/**
 * A run in this process is preparing, running or paused, or a journal without a stop waits to be
 * recovered (after a kill the process starts without the service). Reads only each journal's start and stop.
 */
private fun isRunActive(context: Context): Boolean =
    ServiceStartPolicy.needsForeground(RunTileState.phase) ||
        JournalRecovery.scan(WatchStorage.journals(context).toPath()).pending.isNotEmpty()

private fun dataLayerTransport(context: Context) = WatchConfigTransport { payload ->
    val request = PutDataRequest.create(WatchConfigSyncProtocol.PATH).setData(payload).setUrgent()
    try {
        Tasks.await(
            Wearable.getDataClient(context).putDataItem(request),
            DATA_LAYER_TIMEOUT_S,
            TimeUnit.SECONDS
        )
    } catch (e: ExecutionException) {
        throw IOException("Data Layer put failed", e.cause ?: e)
    } catch (e: TimeoutException) {
        throw IOException("Data Layer put timed out", e)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("interrupted", e)
    }
}

private fun describe(snapshot: WatchConfigSnapshot) =
    "${snapshot.origin} config at ${snapshot.updatedAtEpochMillis}"
