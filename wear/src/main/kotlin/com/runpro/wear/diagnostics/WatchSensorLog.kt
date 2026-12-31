package com.runpro.wear.diagnostics

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.runpro.core.ble.BleLogLine
import com.runpro.core.ble.SensorDiagnostics
import com.runpro.core.ble.SensorLog
import com.runpro.core.model.Metric
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import java.io.File
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The watch's rolling [SensorLog] in `files/sensor-log` (#20). Callers (engine, BLE and sensor threads)
 * only queue a line; the file I/O runs on its own bounded `runpro-sensor-log` thread, so a slow disk
 * drops log lines instead of delaying a sensor or the recording (R6). A storage error disables the log
 * and never reaches the run.
 */
internal class WatchSensorLog(
    directory: File,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime
) : AutoCloseable {
    private val log = SensorLog(directory.toPath())
    private val worker = ThreadPoolExecutor(
        1,
        1,
        0,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(QUEUE_CAPACITY),
        { task -> Thread(task, "runpro-sensor-log").apply { isDaemon = true } }
    )
    private val dropped = AtomicInteger()

    @Volatile private var disabled = false

    /** A line from RunPro itself (phase changes, source hand-overs). */
    fun note(message: String) = enqueue(wallClock(), elapsed(), message)

    /** A mid-run Keep screen on toggle (#301), so battery logs reflect screen-on changes. */
    fun keepScreenOn(from: Boolean, to: Boolean) {
        if (from != to) note("keep screen on: $from -> $to")
    }

    /** Query, append and persist the cursor on this worker, never on the service/recording thread. */
    fun previousProcessExits(context: Context) {
        val app = context.applicationContext
        val wall = wallClock()
        val bootMillis = elapsed()
        enqueueWork { WatchProcessExits(app).logNew { write(wall, bootMillis, it) } }
    }

    /** A BLE transition or adapter note, at its own monotonic time. */
    fun ble(line: BleLogLine) {
        val now = elapsed()
        val wall = wallClock() - (now - line.atMillis)
        enqueue(wall, line.atMillis, "${line.source} session=${line.sessionId} ${line.message}")
    }

    fun event(event: SensorEvent) = enqueue(
        event.time.wallClockMillis,
        event.time.elapsedRealtimeNanos / NANOS_PER_MILLI,
        "${event.source} ${SensorDiagnostics.describe(event)}"
    )

    private fun enqueue(wall: Long, elapsedMillis: Long, message: String) {
        enqueueWork { write(wall, elapsedMillis, message) }
    }

    private fun enqueueWork(task: () -> Unit) {
        if (disabled) return
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
            dropped.incrementAndGet()
        }
    }

    private fun write(wall: Long, elapsedMillis: Long, message: String): Boolean {
        if (disabled) return false
        return try {
            val lost = dropped.getAndSet(0)
            if (lost > 0) log.append(wall, elapsedMillis, "sensor log: $lost lines dropped")
            log.append(wall, elapsedMillis, message)
            true
        } catch (e: IOException) {
            fail(e)
            false
        } catch (e: SecurityException) {
            fail(e)
            false
        }
    }

    private fun fail(error: Exception) {
        disabled = true
        Log.w(TAG, "Sensor log stopped; recording continues", error)
        try {
            log.close()
        } catch (_: IOException) {
            // Already disabled.
        }
    }

    /** Queued lines are still written; the caller never waits for the disk. */
    override fun close() {
        try {
            worker.execute {
                try {
                    log.close()
                } catch (e: IOException) {
                    Log.w(TAG, "Sensor log close failed", e)
                }
            }
        } catch (_: RejectedExecutionException) {
            // Full queue: the daemon thread ends with the process; every line already reached the OS.
        }
        worker.shutdown()
    }

    private companion object {
        const val TAG = "SensorLog"
        const val QUEUE_CAPACITY = 512
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

/**
 * Engine thread: notes phase changes and active-source hand-overs of the published state in the sensor
 * log, so BLE lines can be read against the run (#20). Only queues; cheap enough for every state.
 */
internal class RunLogNotes(private val log: WatchSensorLog) {
    private var phase = RunPhase.IDLE
    private var sources: Map<Metric, SourceId> = emptyMap()

    fun follow(state: RunState) {
        if (state.phase != phase) log.note("phase $phase -> ${state.phase}")
        phase = state.phase
        if (state.activeSources == sources) return
        sources = state.activeSources
        val active = sources.entries.joinToString { (metric, source) -> "$metric=$source" }
        log.note("active sources: ${active.ifEmpty { "none" }}")
    }
}
