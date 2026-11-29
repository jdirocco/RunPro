package com.runpro.core.ble

import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Whether a source's samples arrive, judged by the age of the newest one. */
enum class SourceState { RECEIVING, SILENT, NO_DATA }

/**
 * One row of the diagnostics screen (#20). [lastSampleAgeMillis] is the monotonic age of the newest sample
 * (null before the first one), [lastEvent] the last [SensorEvent] the source reported, [gpsFix] what its
 * last GPS event said. [link], [rssi], [drops] and [reconnects] are set for paired BLE sensors only.
 */
data class SourceDiagnostic(
    val source: SourceId,
    val name: String?,
    val state: SourceState,
    val lastSampleAgeMillis: Long?,
    val samples: Long,
    val lastEvent: String? = null,
    val gpsFix: Boolean? = null,
    val link: BleConnectionState? = null,
    val rssi: Int? = null,
    val drops: Int = 0,
    val reconnects: Int = 0,
    val batteryPercent: Int? = null
)

/**
 * The live view of every source: what the sensors delivered and the state of each BLE link.
 *
 * Thread safe and non-blocking: [onSample] and [onEvent] are called from the sensor listeners (R6) and
 * only update atomics; [onBleLinks] comes from the BLE thread; [snapshot] from anywhere. Times are
 * monotonic milliseconds of one boot. It observes only: nothing here reaches the recording.
 */
class SensorDiagnostics {
    private val sources = ConcurrentHashMap<SourceId, Entry>()
    private val order = AtomicLong()

    @Volatile private var links: List<BleLinkStatus> = emptyList()

    /** Forgets everything, before a new run prepares. */
    fun reset() {
        sources.clear()
        links = emptyList()
    }

    fun onSample(sample: Sample) {
        val entry = entry(sample.source)
        val millis = sample.time.elapsedRealtimeNanos / NANOS_PER_MILLI
        entry.lastSampleMillis.accumulateAndGet(millis, ::maxOf)
        entry.samples.incrementAndGet()
    }

    fun onEvent(event: SensorEvent) {
        val entry = entry(event.source)
        entry.lastEvent = describe(event)
        when (event) {
            is SensorEvent.GpsLost -> entry.gpsFix = false
            is SensorEvent.GpsAcquired -> entry.gpsFix = true
            else -> Unit
        }
    }

    /** The current status of every paired sensor's link, in pairing order. */
    fun onBleLinks(statuses: List<BleLinkStatus>) {
        links = statuses
    }

    /** Paired BLE sensors first, then the other sources in the order they first reported. */
    fun snapshot(nowMillis: Long): List<SourceDiagnostic> {
        val current = links
        val paired = current.map { status ->
            row(status.sensor.source, sources[status.sensor.source], nowMillis).copy(
                name = status.sensor.name,
                link = status.state,
                rssi = status.rssi,
                drops = status.drops,
                reconnects = status.reconnects,
                batteryPercent = status.batteryPercent
            )
        }
        val pairedIds = current.map { it.sensor.source }.toSet()
        val others = sources.entries
            .filter { it.key !in pairedIds }
            .sortedBy { it.value.order }
            .map { (source, entry) -> row(source, entry, nowMillis) }
        return paired + others
    }

    private fun row(source: SourceId, entry: Entry?, nowMillis: Long): SourceDiagnostic {
        val last = entry?.lastSampleMillis?.get()?.takeIf { it != NEVER }
        val age = last?.let { (nowMillis - it).coerceAtLeast(0) }
        val state = when {
            age == null -> SourceState.NO_DATA
            age <= SILENT_AFTER_MILLIS -> SourceState.RECEIVING
            else -> SourceState.SILENT
        }
        return SourceDiagnostic(
            source = source,
            name = null,
            state = state,
            lastSampleAgeMillis = age,
            samples = entry?.samples?.get() ?: 0,
            lastEvent = entry?.lastEvent,
            gpsFix = entry?.gpsFix
        )
    }

    private fun entry(source: SourceId): Entry =
        sources.computeIfAbsent(source) { Entry(order.incrementAndGet()) }

    private class Entry(val order: Long) {
        val lastSampleMillis = AtomicLong(NEVER)
        val samples = AtomicLong()

        @Volatile var lastEvent: String? = null

        @Volatile var gpsFix: Boolean? = null
    }

    companion object {
        /** A source without a sample for longer than this is silent (the BLE stall watchdog). */
        const val SILENT_AFTER_MILLIS = 5_000L

        private const val NEVER = Long.MIN_VALUE
        private const val NANOS_PER_MILLI = 1_000_000L

        /** A short text for [event], as the sensor log and the diagnostics screen show it. */
        fun describe(event: SensorEvent): String = when (event) {
            is SensorEvent.Connected -> "sensor_connected"

            is SensorEvent.Disconnected ->
                "sensor_disconnected" + (event.gattStatus?.let { " status=$it" } ?: "")

            is SensorEvent.GpsLost -> "gps_lost"

            is SensorEvent.GpsAcquired -> "gps_acquired"
        }
    }
}
