package com.runpro.core.fit

import com.runpro.core.model.CadenceSample
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.Sample
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.RecordedRun

private const val MAX_HOLD_MILLIS = 2000L

/**
 * Fill only missing HR/cadence fields in existing records, using a sample at most two seconds old at
 * the record's exact last-sample time. Times use the run's monotonic projection, never the raw wall
 * clock. Sorting inputs also handles late batches in journal order. Events precede samples at the
 * same instant, so a new source's first reading can seed a fresh hold.
 */
internal fun carryRecordMetrics(
    run: RecordedRun,
    records: List<RecordContent>
): List<RecordContent> {
    val inputs = (
        run.run.events.map { HoldInput(it.time, event = it) } +
            run.samples.mapNotNull { recorded ->
                recorded.sample.takeIf { it is HeartRateSample || it is CadenceSample }?.let {
                    HoldInput(it.time, sample = it)
                }
            }
        ).sortedBy { it.time }
    val held = HeldMetrics()
    var index = 0
    return records.map { record ->
        while (index < inputs.size &&
            run.wallClockMillis(inputs[index].time) <= record.sortMillis
        ) {
            held.accept(inputs[index++])
        }
        held.fill(record, run)
    }
}

private data class HoldInput(
    val time: Timestamp,
    val sample: Sample? = null,
    val event: RunEvent? = null
)

private class HeldMetrics {
    private var heartRate: HeartRateSample? = null
    private var cadence: CadenceSample? = null

    fun accept(input: HoldInput) {
        when (val sample = input.sample) {
            is HeartRateSample -> heartRate = sample.takeIf {
                it.heartRate.bpm in 1..RunProFit.MAX_UINT8
            }

            is CadenceSample -> cadence = sample

            else -> Unit
        }
        when (val event = input.event) {
            is RunEvent.Paused, is RunEvent.Resumed, is RunEvent.Stopped -> {
                heartRate = null
                cadence = null
            }

            is RunEvent.SourceSwitched -> when (event.metric) {
                Metric.HEART_RATE -> heartRate = null
                Metric.CADENCE -> cadence = null
                else -> Unit
            }

            is RunEvent.SensorLost -> {
                if (heartRate?.source == event.source) heartRate = null
                if (cadence?.source == event.source) cadence = null
            }

            else -> Unit
        }
    }

    fun fill(record: RecordContent, run: RecordedRun): RecordContent = record.copy(
        heartRateBpm = record.heartRateBpm ?: heartRate?.takeIf {
            record.sortMillis - run.wallClockMillis(it.time) in 0..MAX_HOLD_MILLIS
        }?.heartRate?.bpm,
        cadenceStepsPerMinute = record.cadenceStepsPerMinute ?: cadence?.takeIf {
            record.sortMillis - run.wallClockMillis(it.time) in 0..MAX_HOLD_MILLIS
        }?.cadence?.stepsPerMinute
    )
}
