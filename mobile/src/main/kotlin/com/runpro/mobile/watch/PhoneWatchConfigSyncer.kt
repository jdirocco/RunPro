package com.runpro.mobile.watch

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.runpro.core.sync.ConfigOrigin
import com.runpro.core.sync.WatchConfig
import com.runpro.core.sync.WatchConfigSnapshot
import com.runpro.core.sync.WatchConfigSync
import com.runpro.core.sync.WatchConfigSyncProtocol
import com.runpro.core.sync.WatchConfigSyncState
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** One connected Wear OS node reported by Play services. */
internal data class WatchNode(val id: String, val displayName: String, val isNearby: Boolean)

/** Reachability of the paired watch from the phone companion. */
internal enum class WatchConnectionStatus {
    UNKNOWN,
    CHECKING,
    CONNECTED,
    DISCONNECTED,
    ERROR
}

/** Observable state rendered by the phone Watch tab (#224, ADR 0038). */
internal data class PhoneWatchConfigUiState(
    val syncState: WatchConfigSyncState = WatchConfigSyncState(),
    val connectionStatus: WatchConnectionStatus = WatchConnectionStatus.UNKNOWN,
    val connectedNodes: List<WatchNode> = emptyList(),
    val syncing: Boolean = false,
    val syncError: String? = null
) {
    /** True while the phone has never adopted an initial snapshot from the watch (bootstrap safety). */
    val awaitingWatch: Boolean get() = syncState.last == null

    /** Active watch configuration shown on screen, or defaults while awaiting the watch. */
    val config: WatchConfig get() = syncState.last?.config ?: WatchConfig()

    /** True when a local edit or mirror still needs to be written to the Data Layer. */
    val hasPendingPush: Boolean get() = syncState.last != null && !syncState.published
}

/** Platform seam for Wearable `NodeClient` and `DataClient` operations on `/runpro/config/watch`. */
internal interface PhoneWatchConfigTransport {
    /** Connected Wear OS nodes. Throws [IOException] when Play services is unavailable or fails. */
    fun connectedNodes(): List<WatchNode>

    /** Reads all Data Layer payloads at [WatchConfigSyncProtocol.PATH]. Throws [IOException] on failure. */
    fun readAll(): List<ByteArray>

    /** Publishes this phone's configuration payload at [WatchConfigSyncProtocol.PATH]. */
    fun put(payload: ByteArray)
}

/**
 * Phone side of bidirectional watch configuration sync (#224, ADR 0038), backed by [WatchConfigSync]:
 *
 * - Runs all Data Layer calls and preference writes on the `runpro-phone-config` worker thread (or the
 *   Data Layer binder thread for [receive]), never blocking the main thread (R6).
 * - Preserves watch-bootstrap safety: before an initial watch snapshot is adopted (`syncState.last == null`),
 *   refreshing or editing never pushes default phone values (`WatchConfigSync.Publish.AwaitingWatch`).
 * - Incoming watch updates reconcile via Last-Write-Wins, update [state] immediately, and mirror verbatim
 *   on the phone's own Data Layer item without ping-pong.
 */
@Suppress("TooManyFunctions") // cohesive sync coordinator with explicit test seams
internal object PhoneWatchConfigSyncer {
    private const val TAG = "PhoneWatchConfigSync"
    private const val PREFS = "phone_watch_config_sync"
    private const val KEY_STATE = "state"
    private const val TIMEOUT_S = 30L

    private val sync = WatchConfigSync(ConfigOrigin.PHONE)
    private val lock = Any()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "runpro-phone-config").apply { isDaemon = true }
    }
    private val mirrorQueued = AtomicBoolean(false)
    private val _state = MutableStateFlow(PhoneWatchConfigUiState())

    val state: StateFlow<PhoneWatchConfigUiState> = _state.asStateFlow()

    /** Test seam: Wearable Data Layer + NodeClient adapter. */
    @Volatile var transport: (
        Context
    ) -> PhoneWatchConfigTransport = ::DataLayerPhoneWatchConfigTransport

    /** Test seam: wall clock stamping phone edits. */
    @Volatile var clockMillis: () -> Long = System::currentTimeMillis

    /** Test seam: called on the thread persisting config state to SharedPreferences. */
    @Volatile var beforePersist: () -> Unit = {}

    /** Loads the persisted sync state on the worker thread without touching Play services. */
    fun loadSaved(context: Context) {
        val app = context.applicationContext
        executor.execute {
            val saved = synchronized(lock) { loadState(app) }
            _state.update { it.copy(syncState = saved) }
        }
    }

    /**
     * Checks watch reachability, pulls any newer snapshot at `/runpro/config/watch`, and pushes an
     * unpublished local snapshot or mirror when eligible (never pushes defaults before watch bootstrap).
     */
    fun refresh(context: Context) {
        val app = context.applicationContext
        _state.update {
            it.copy(
                syncing = true,
                connectionStatus = WatchConnectionStatus.CHECKING,
                syncError = null
            )
        }
        executor.execute { runRefresh(app) }
    }

    /** Data Layer thread: reconciles one incoming `/runpro/config/watch` payload from the watch. */
    fun receive(context: Context, payload: ByteArray): WatchConfigSync.Outcome {
        val app = context.applicationContext
        val outcome = synchronized(lock) {
            val current = loadState(app)
            val received = sync.receive(current, payload, runActive = false)
            if (received.state != current) {
                saveState(app, received.state)
                _state.update { it.copy(syncState = received.state, syncError = null) }
            }
            received.outcome
        }
        log(outcome)
        if (outcome is WatchConfigSync.Outcome.Applied) queueMirror(app)
        return outcome
    }

    /**
     * Applies [transform] to the synced [WatchConfig], persists the phone-stamped snapshot, and pushes it
     * over `DataClient` off the main thread. Ignored while awaiting the initial watch snapshot.
     */
    fun updateConfig(context: Context, transform: (WatchConfig) -> WatchConfig) {
        val app = context.applicationContext
        executor.execute { runLocalUpdate(app, transform) }
    }

    /** For tests: waits until all queued worker tasks have finished. */
    internal fun awaitIdle() {
        executor.submit {}.get(TIMEOUT_S, TimeUnit.SECONDS)
    }

    /** For tests: loads persisted state directly. */
    internal fun loadState(context: Context): WatchConfigSyncState =
        WatchConfigSyncState.decode(prefs(context).getString(KEY_STATE, null))

    /** For tests: clears persisted and in-memory state. */
    internal fun resetForTest(context: Context) {
        awaitIdle()
        synchronized(lock) {
            prefs(context.applicationContext).edit(commit = true) { clear() }
            _state.value = PhoneWatchConfigUiState()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun runRefresh(context: Context) {
        synchronized(lock) {
            var currentState = loadState(context)
            var nodes = emptyList<WatchNode>()
            var connectionStatus = WatchConnectionStatus.DISCONNECTED
            var errorMessage: String? = null
            val port = transport(context)

            try {
                nodes = port.connectedNodes()
                connectionStatus = if (nodes.isNotEmpty()) {
                    WatchConnectionStatus.CONNECTED
                } else {
                    WatchConnectionStatus.DISCONNECTED
                }
            } catch (e: Exception) {
                Log.w(TAG, "connectedNodes check failed", e)
                connectionStatus = WatchConnectionStatus.ERROR
                errorMessage = e.message ?: "Unable to check watch connection"
            }

            try {
                val payloads = port.readAll()
                var changed = false
                payloads.forEach { payload ->
                    val received = sync.receive(currentState, payload, runActive = false)
                    log(received.outcome)
                    if (received.state != currentState) {
                        currentState = received.state
                        changed = true
                    }
                }
                if (changed) saveState(context, currentState)
                currentState = publishIfEligible(context, port, currentState)
            } catch (e: Exception) {
                Log.w(TAG, "config refresh failed", e)
                if (errorMessage == null) {
                    errorMessage = e.message ?: "Config sync failed"
                }
            }

            _state.value = PhoneWatchConfigUiState(
                syncState = currentState,
                connectionStatus = connectionStatus,
                connectedNodes = nodes,
                syncing = false,
                syncError = errorMessage
            )
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun runLocalUpdate(context: Context, transform: (WatchConfig) -> WatchConfig) {
        synchronized(lock) {
            val currentState = loadState(context)
            val baseConfig = currentState.last?.config ?: WatchConfig()
            val updatedConfig = transform(baseConfig)
            when (val publish = sync.localChange(currentState, updatedConfig, clockMillis())) {
                is WatchConfigSync.Publish.Snapshot -> {
                    val pendingState = currentState.copy(last = publish.snapshot, published = false)
                    saveState(context, pendingState)
                    _state.update { it.copy(syncState = pendingState, syncError = null) }
                    try {
                        transport(context).put(WatchConfigSyncProtocol.encode(publish.snapshot))
                        val publishedState = sync.published(pendingState, publish.snapshot)
                        saveState(context, publishedState)
                        _state.update { it.copy(syncState = publishedState, syncError = null) }
                        Log.i(TAG, "published ${describe(publish.snapshot)}")
                    } catch (e: Exception) {
                        Log.w(TAG, "config publish failed", e)
                        _state.update {
                            it.copy(
                                syncState = pendingState,
                                syncError = e.message ?: "Failed to push settings to watch"
                            )
                        }
                    }
                }

                WatchConfigSync.Publish.UpToDate,
                WatchConfigSync.Publish.AwaitingWatch,
                WatchConfigSync.Publish.AwaitingPending ->
                    _state.update { it.copy(syncState = currentState) }
            }
        }
    }

    private fun queueMirror(context: Context) {
        if (mirrorQueued.compareAndSet(false, true)) {
            executor.execute {
                mirrorQueued.set(false)
                runMirrorPass(context)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun runMirrorPass(context: Context) {
        synchronized(lock) {
            val currentState = loadState(context)
            try {
                val published = publishIfEligible(context, transport(context), currentState)
                _state.update { it.copy(syncState = published, syncError = null) }
            } catch (e: Exception) {
                Log.w(TAG, "config mirror pass failed", e)
                _state.update {
                    it.copy(
                        syncState = currentState,
                        syncError = e.message ?: "Failed to sync settings"
                    )
                }
            }
        }
    }

    private fun publishIfEligible(
        context: Context,
        port: PhoneWatchConfigTransport,
        state: WatchConfigSyncState
    ): WatchConfigSyncState {
        val currentConfig = state.last?.config ?: WatchConfig()
        return when (val publish = sync.localChange(state, currentConfig, clockMillis())) {
            is WatchConfigSync.Publish.Snapshot -> {
                port.put(WatchConfigSyncProtocol.encode(publish.snapshot))
                val updated = sync.published(state, publish.snapshot)
                saveState(context, updated)
                Log.i(TAG, "published ${describe(publish.snapshot)}")
                updated
            }

            WatchConfigSync.Publish.UpToDate,
            WatchConfigSync.Publish.AwaitingWatch,
            WatchConfigSync.Publish.AwaitingPending -> state
        }
    }

    private fun saveState(context: Context, state: WatchConfigSyncState) {
        beforePersist()
        prefs(context).edit(commit = true) { putString(KEY_STATE, state.encode()) }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun log(outcome: WatchConfigSync.Outcome) {
        when (outcome) {
            is WatchConfigSync.Outcome.Applied ->
                Log.i(TAG, "applied ${describe(outcome.snapshot)}")

            is WatchConfigSync.Outcome.Deferred ->
                Log.i(TAG, "deferred ${describe(outcome.snapshot)}")

            is WatchConfigSync.Outcome.Stale ->
                Log.i(
                    TAG,
                    "ignored stale ${describe(outcome.snapshot)} (last ${outcome.lastEpochMillis})"
                )

            is WatchConfigSync.Outcome.Rejected ->
                Log.w(TAG, "rejected config: ${outcome.reason}")
        }
    }

    private fun describe(snapshot: WatchConfigSnapshot) =
        "${snapshot.origin} config at ${snapshot.updatedAtEpochMillis}"
}

/** Wearable `NodeClient` + `DataClient` adapter for `/runpro/config/watch`. Blocking; worker only. */
internal class DataLayerPhoneWatchConfigTransport(context: Context) : PhoneWatchConfigTransport {
    private val app = context.applicationContext
    private val nodeClient by lazy { Wearable.getNodeClient(app) }
    private val dataClient by lazy { Wearable.getDataClient(app) }

    override fun connectedNodes(): List<WatchNode> = await(nodeClient.connectedNodes).map { node ->
        WatchNode(id = node.id, displayName = node.displayName, isNearby = node.isNearby)
    }

    override fun readAll(): List<ByteArray> {
        val uri = PutDataRequest.create(WatchConfigSyncProtocol.PATH).uri
        val buffer = await(dataClient.getDataItems(uri, DataClient.FILTER_LITERAL))
        return try {
            buffer.mapNotNull { item -> item.data?.copyOf() }
        } finally {
            buffer.release()
        }
    }

    override fun put(payload: ByteArray) {
        val request = PutDataRequest.create(WatchConfigSyncProtocol.PATH)
            .setData(payload)
            .setUrgent()
        await(dataClient.putDataItem(request))
    }

    private fun <T> await(task: Task<T>): T = try {
        Tasks.await(task, CALL_TIMEOUT_S, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        throw IOException("Data Layer call failed", e.cause ?: e)
    } catch (e: TimeoutException) {
        throw IOException("Data Layer call timed out", e)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("Interrupted", e)
    }

    private companion object {
        const val CALL_TIMEOUT_S = 30L
    }
}
