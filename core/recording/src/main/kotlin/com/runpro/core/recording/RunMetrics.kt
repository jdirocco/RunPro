package com.runpro.core.recording

import com.runpro.core.model.DistanceSample
import com.runpro.core.model.DistanceUnit
import com.runpro.core.model.ElevationSample
import com.runpro.core.model.Metric
import com.runpro.core.model.Sample
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Totals of one run and of its laps, fed with the samples of the active sources.
 *
 * Every contribution goes to the run and to the current lap. Distance, moving time and ascent between two
 * samples go to the lap in which the second sample arrives; held values (heart rate, cadence) are split
 * exactly at the lap mark.
 */
internal class RunMetrics(
    config: EngineConfig,
    private val startedAt: Timestamp,
    private val splitUnit: DistanceUnit,
    /** The calibration factor of each source's distance (#219); 1 for an uncalibrated source. */
    private val factorOf: (SourceId) -> Double = { 1.0 }
) {
    private val timeline = RunTimeline(startedAt.elapsedRealtimeNanos)
    private val run = TotalsAccumulator()
    private var lap = TotalsAccumulator()
    private var lapStart = startedAt
    private val closedLaps = mutableListOf<Totals>()
    private var stopped = false
    private var split = TotalsAccumulator()
    private var splitStart = startedAt
    private var nextSplit = splitUnit.meters
    val sensors = SensorMetrics(config, timeline) { listOf(run, lap, split) }
    private val distance = DistanceTracker(config.minMovingSpeed.metersPerSecond)
    private val elevation = ElevationTracker(config.elevationThreshold.meters)

    /**
     * An admitted [sample] counts. A distance sample that was not [admitted] (its source does not hold the
     * metric) is only kept to bridge a later switch to its source (ADR 0028).
     */
    fun onSample(sample: Sample, admitted: Boolean = true) {
        val time = sample.time.elapsedRealtimeNanos
        if (!admitted) {
            if (sample is DistanceSample) distance.observe(sample.source, time, sample.total.meters)
            return
        }
        sensors.onSample(sample)
        when (sample) {
            is DistanceSample -> distance.update(
                time,
                sample.total.meters,
                timeline,
                factorOf(sample.source)
            )?.let { step ->
                both {
                    meters += step.meters
                    movingNanos += step.movingNanos
                }
                if (run.meters >= nextSplit) {
                    sensors.advanceTo(sample.time)
                    split = TotalsAccumulator()
                    splitStart = sample.time
                    nextSplit =
                        (kotlin.math.floor(run.meters / splitUnit.meters) + 1) * splitUnit.meters
                }
            }

            is ElevationSample -> {
                val change = elevation.update(time, sample.elevation.meters, timeline)
                if (change > 0.0) both { ascent += change }
                if (change < 0.0) both { descent -= change }
            }

            else -> Unit
        }
    }

    fun sourceSwitched(metric: Metric, time: Timestamp, to: SourceId?) {
        sensors.sourceSwitched(metric, time)
        when (metric) {
            Metric.DISTANCE -> distance.switchTo(to)
            Metric.ELEVATION -> elevation.reset()
            else -> Unit
        }
    }

    fun pause(time: Timestamp) {
        timeline.pause(time.elapsedRealtimeNanos)
        sensors.pause()
    }

    fun resume(time: Timestamp) = timeline.resume(time.elapsedRealtimeNanos)

    /** Closes the current lap at [time] and opens the next one. */
    fun markLap(time: Timestamp) {
        sensors.advanceTo(time)
        closedLaps += lapTotals(time)
        lap = TotalsAccumulator()
        lapStart = time
    }

    /** Ends the timeline at [time] and closes the last lap. */
    fun stop(time: Timestamp) {
        timeline.stop(time.elapsedRealtimeNanos)
        sensors.advanceTo(time)
        markLap(time)
        stopped = true
    }

    fun totals(now: Timestamp): Totals = run.totals(
        elapsed = now.elapsedSince(startedAt),
        timer = timeline.timerAt(now.elapsedRealtimeNanos).nanoseconds,
        pending = sensors.pending(now)
    )

    /** The totals of every lap; the last one is the open lap, up to [now], unless the run is stopped. */
    fun laps(now: Timestamp): List<Totals> = if (stopped) {
        closedLaps.toList()
    } else {
        closedLaps +
            lapTotals(now)
    }

    fun split(now: Timestamp): Totals = split.totals(
        elapsed = now.elapsedSince(splitStart),
        timer = (
            timeline.timerAt(now.elapsedRealtimeNanos) -
                timeline.timerAt(splitStart.elapsedRealtimeNanos)
            ).nanoseconds,
        pending = sensors.pending(now)
    )

    private fun lapTotals(now: Timestamp): Totals = lap.totals(
        elapsed = now.elapsedSince(lapStart),
        timer = (
            timeline.timerAt(now.elapsedRealtimeNanos) -
                timeline.timerAt(lapStart.elapsedRealtimeNanos)
            ).nanoseconds,
        pending = sensors.pending(now)
    )

    private inline fun both(block: TotalsAccumulator.() -> Unit) {
        run.block()
        lap.block()
        split.block()
    }
}
