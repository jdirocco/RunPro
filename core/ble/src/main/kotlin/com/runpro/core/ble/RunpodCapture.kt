package com.runpro.core.ble

import com.runpro.core.model.RunId
import com.runpro.core.model.Timestamp
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

/**
 * Records raw BLE notifications from a paired foot sensor ([SensorSlot.FOOT]: footpod or Stryd) into
 * per-run [RunpodStream] files while a run is running.
 *
 * - Never touches the run journal or the recording engine; a storage failure, low storage or low
 *   battery only stops capture for the remainder of that run (R4, R7, R8).
 * - Segments are created lazily on the first foot-slot notification while running, so runs without
 *   a footpod or Stryd create no empty files.
 * - [follow] and [record] only enqueue work onto the single-threaded [executor] and never block (R6).
 */
class RunpodCapture(
    private val directory: Path,
    private val executor: Executor,
    private val minFreeBytes: Long = DEFAULT_MIN_FREE_BYTES,
    private val maxStoredBytes: Long = DEFAULT_MAX_STORED_BYTES,
    private val freeBytes: (Path) -> Long = { it.toFile().usableSpace },
    private val onNote: (String) -> Unit = {}
) : AutoCloseable {
    private val requested = AtomicReference<Target?>(null)

    // Executor confined.
    private var currentRun: RunId? = null
    private var capturing = false
    private var disabledForRun = false
    private var writer: RunpodStreamWriter? = null
    private var lastFlushNanos = 0L
    private var lastSpaceCheckNanos = 0L
    private var closed = false

    /**
     * Updates the capture lifecycle from the recording state: [active] is true while running or
     * paused, [running] is true only while running. Repeated targets are ignored without queuing.
     * Never blocks.
     */
    fun follow(
        runId: RunId?,
        running: Boolean,
        active: Boolean = running,
        lowBattery: Boolean = false
    ) {
        val target = Target(runId, running, active, lowBattery)
        if (requested.getAndSet(target) != target) {
            executor.execute { guarded { apply(target) } }
        }
    }

    /** Queues one BLE notification if it came from a foot sensor. Never blocks. */
    fun record(notification: BleRawNotification) {
        if (notification.sensor.kind.slot != SensorSlot.FOOT) return
        executor.execute { guarded { append(notification) } }
    }

    /** Flushes and closes any open segment. Queued on [executor]. */
    override fun close() {
        executor.execute {
            guarded { finishRun() }
            closed = true
        }
    }

    private fun apply(target: Target) {
        if (closed) return
        if (target.runId != currentRun) {
            finishRun()
            currentRun = target.runId
            disabledForRun = false
            capturing = false
        }
        val runId = currentRun
        when {
            runId == null || !target.active -> {
                finishRun()
                capturing = false
            }

            disabledForRun -> capturing = false

            target.lowBattery -> {
                disableForRun("low battery")
            }

            !target.running -> {
                if (capturing) {
                    capturing = false
                    flushWriter()
                }
            }

            else -> capturing = true
        }
    }

    private val canCapture: Boolean get() = !closed && capturing && !disabledForRun

    private fun append(notification: BleRawNotification) {
        val runId = currentRun
        val out = if (runId != null && canCapture) {
            writer ?: openSegment(runId, notification.time)
        } else {
            null
        } ?: return
        try {
            out.append(RunpodNotification.from(notification))
            val nowNanos = notification.time.elapsedRealtimeNanos
            if (nowNanos - lastFlushNanos >= FLUSH_INTERVAL_NANOS) {
                lastFlushNanos = nowNanos
                out.flush()
            }
            if (nowNanos - lastSpaceCheckNanos >= SPACE_CHECK_INTERVAL_NANOS) {
                lastSpaceCheckNanos = nowNanos
                if (freeBytes(directory) < minFreeBytes) {
                    disableForRun("low storage")
                }
            }
        } catch (error: IOException) {
            disableForRun("write failed: ${error.message}")
        }
    }

    private fun openSegment(runId: RunId, time: Timestamp): RunpodStreamWriter? = try {
        RunpodStream.prune(directory, maxStoredBytes, keep = runId)
        Files.createDirectories(directory)
        if (freeBytes(directory) < minFreeBytes) {
            disableForRun("low storage")
            null
        } else {
            RunpodStream.create(directory, runId, time).also { created ->
                writer = created
                lastFlushNanos = time.elapsedRealtimeNanos
                lastSpaceCheckNanos = time.elapsedRealtimeNanos
                onNote("runpod capture opened ${created.file.fileName}")
            }
        }
    } catch (error: IOException) {
        disableForRun("open failed: ${error.message}")
        null
    }

    private fun flushWriter() {
        val out = writer ?: return
        try {
            out.flush()
        } catch (error: IOException) {
            disableForRun("flush failed: ${error.message}")
        }
    }

    private fun disableForRun(reason: String) {
        capturing = false
        disabledForRun = true
        finishRun()
        onNote("runpod capture stopped for $currentRun: $reason")
    }

    private fun finishRun() {
        val out = writer ?: return
        writer = null
        try {
            out.close()
        } catch (error: IOException) {
            onNote("runpod capture close failed: ${error.message}")
        }
    }

    // Never let a storage or capture error propagate to the executor thread.
    @Suppress("TooGenericExceptionCaught")
    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (error: RuntimeException) {
            if (!closed) {
                disableForRun("${error::class.simpleName}: ${error.message}")
            }
        }
    }

    private data class Target(
        val runId: RunId?,
        val running: Boolean,
        val active: Boolean,
        val lowBattery: Boolean
    )

    companion object {
        const val DEFAULT_MIN_FREE_BYTES = 100_000_000L
        const val DEFAULT_MAX_STORED_BYTES = 50_000_000L
        private val FLUSH_INTERVAL_NANOS = 1.seconds.inWholeNanoseconds
        private val SPACE_CHECK_INTERVAL_NANOS = 30.seconds.inWholeNanoseconds
    }
}
