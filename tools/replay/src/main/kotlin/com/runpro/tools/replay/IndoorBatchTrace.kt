package com.runpro.tools.replay

import com.runpro.core.model.Metric
import com.runpro.core.model.Sample
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import kotlin.time.Duration.Companion.seconds

/**
 * 10 min on a treadmill with a strap and the screen off after 15 s, as in #302: distance, speed and cadence come only
 * from Health Services, in batches 15-20 s apart ([deliveredAt]) grouped by data type. The strap streams.
 * Built from the first 10 min of [SyntheticTraces.easyRun] and committed with the other synthetic traces.
 */
object IndoorBatchTrace {
    const val FILE = "indoor-batching.jsonl.gz"

    private const val SECONDS = 10 * 60
    private const val SCREEN_OFF_AT = 15
    private val WATCH_METRICS = setOf(Metric.DISTANCE, Metric.SPEED, Metric.CADENCE)

    /** Seconds between two Health Services deliveries, repeated in this order. */
    private val BATCH_SECONDS = listOf(15, 18, 20, 16)

    /** Seconds from the start at which Health Services delivers a batch; the last one ends the trace. */
    private val DELIVERIES: List<Int> = generateSequence(0) { it + 1 }
        .map { BATCH_SECONDS[it % BATCH_SECONDS.size] }
        .runningFold(SCREEN_OFF_AT, Int::plus)
        .drop(1)
        .takeWhile { it < SECONDS }
        .toList() + SECONDS

    /** When the platform delivered [sample]: the strap at once, the watch with its batch once the screen is off. */
    fun deliveredAt(sample: Sample): Timestamp {
        val second = sample.time.elapsedSince(SyntheticTraces.START).inWholeSeconds
        if (sample.source != SourceId.HEALTH_SERVICES || second < SCREEN_OFF_AT) return sample.time
        return SyntheticTraces.START + DELIVERIES.first { it > second }.seconds
    }

    fun generate(): Trace {
        val run = SyntheticTraces.easyRun()
        val end = SyntheticTraces.START + SECONDS.seconds
        val connected = run.records.filterIsInstance<TraceRecord.EventRecord>()
            .filter { it.event.source == SyntheticTraces.STRAP }
        val samples = run.samples.filter {
            it.time < end &&
                (it.source == SyntheticTraces.STRAP || it.metric in WATCH_METRICS)
        }
        return Trace(
            TraceHeader(
                name = "indoor-batching",
                description = "10 min treadmill run, strap HR; screen off from 0:15 with " +
                    "distance, speed and cadence from Health Services in batches " +
                    "15-20 s apart",
                device = "synthetic"
            ),
            connected + samples.sortedWith(
                compareBy<Sample> { deliveredAt(it).elapsedRealtimeNanos }
                    .thenBy { it.metric }
                    .thenBy { it.time.elapsedRealtimeNanos }
            ).map(TraceRecord::SampleRecord)
        )
    }
}
