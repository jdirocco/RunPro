package com.runpro.core.recording

import com.runpro.core.journal.JournalContents
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.model.CadenceSample
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.LocationSample
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunMode
import com.runpro.core.model.SourceId
import com.runpro.core.model.Speed
import com.runpro.core.model.WorkoutSettings
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What makes a stretch of a run clean enough to calibrate with (#220).
 *
 * @property maxAccuracy a GPS fix must be at least this accurate (and report its accuracy).
 * @property maxFixGap consecutive fixes (or watch distance readings indoors) at most this far apart.
 * @property maxSensorGap a compared sensor's readings must bracket a segment's ends within this gap.
 * @property minSpeed / [maxSpeed] the running range of every fix-to-fix step: walking, standing at a light or a
 *   GPS jump breaks the segment.
 * @property minSegment / [maxSegment] the length of one segment; long clean stretches are cut into segments of
 *   [maxSegment] so one bad stretch (multipath under trees or buildings) stands out against the others.
 * @property maxDeviation a segment whose ratio is farther than this from the median of the run is left out.
 * @property minDistance / [minDuration] the clean total a comparison needs.
 */
data class CalibrationAnalysisConfig(
    val maxAccuracy: Distance = Distance(MAX_ACCURACY_METERS),
    val maxFixGap: Duration = 5.seconds,
    val maxSensorGap: Duration = 10.seconds,
    val minSpeed: Speed = Speed(MIN_RUNNING_SPEED),
    val maxSpeed: Speed = Speed(MAX_RUNNING_SPEED),
    val minSegment: Duration = 60.seconds,
    val maxSegment: Duration = 2.minutes,
    val maxDeviation: Double = MAX_DEVIATION,
    val minDistance: Distance = Distance(MIN_CLEAN_METERS),
    val minDuration: Duration = 5.minutes
) {
    private companion object {
        const val MAX_ACCURACY_METERS = 10.0
        const val MIN_RUNNING_SPEED = 1.8
        const val MAX_RUNNING_SPEED = 7.0
        const val MAX_DEVIATION = 0.10
        const val MIN_CLEAN_METERS = 1000.0
    }
}

/**
 * A distance [measured] by a calibratable [source] against the [reference] distance on the same clean segments.
 * [factor] is the raw calibration of [source]: journals keep raw samples, so it does not depend on the factor the
 * run applied.
 */
data class DistanceComparison(
    val source: SourceId,
    val reference: Distance,
    val measured: Distance,
    val duration: Duration,
    val segments: Int
) {
    val factor: Double get() = reference.meters / measured.meters
}

/** The distance per step over [steps] steps at an average [stepsPerMinute], on clean segments. */
data class StrideMeasurement(
    val distance: Distance,
    val steps: Double,
    val stepsPerMinute: Double,
    val duration: Duration
) {
    val metersPerStep: Double get() = distance.meters / steps
}

/**
 * What a stopped run says about calibration (#220).
 *
 * @property sensors outdoors, each footpod or Stryd compared with GPS; empty indoors.
 * @property stride outdoors the runner's GPS stride; indoors the watch's step-based stride (its distance per
 *   step), compared later with an outdoor one.
 * @property calibratedOnTreadmill the runner already corrected the run to the treadmill (#219).
 */
data class CalibrationAnalysis(
    val runId: RunId,
    val mode: RunMode,
    val sensors: List<DistanceComparison>,
    val stride: StrideMeasurement?,
    val calibratedOnTreadmill: Boolean
)

/**
 * GPS-assisted calibration (#220, ADR 0039): compares the raw samples of a stopped run's journal on clean
 * segments, where the GPS is accurate and the runner runs steadily without pauses.
 *
 * - Outdoors, each footpod or Stryd's cumulative distance against the GPS track: `gps / sensor` is its factor.
 * - Outdoors, the GPS distance per step (any cadence source): the runner's stride, kept as the reference.
 * - Indoors, the watch's step-based distance per step: against an outdoor stride at a similar cadence it gives
 *   the watch's indoor factor (the watch's distance outdoors is GPS, so it cannot be compared directly).
 *
 * Pure and read-only: it never changes the journal and never applies a factor.
 */
object GpsCalibration {
    /** Reads and analyses the journal at [journal]; null when it is not a complete stopped run. */
    fun analyze(
        journal: Path,
        config: CalibrationAnalysisConfig = CalibrationAnalysisConfig()
    ): CalibrationAnalysis? = analyze(JournalReader.read(journal), config)

    /** Null when [contents] is not a complete stopped run. */
    fun analyze(
        contents: JournalContents,
        config: CalibrationAnalysisConfig = CalibrationAnalysisConfig()
    ): CalibrationAnalysis? {
        val start = contents.records.firstOrNull() as? JournalRecord.RunStarted
        if (start == null || !contents.isStopped || contents.skippedRecords != 0) return null
        val mode = (start.workout ?: WorkoutSettings()).runSettings.runMode
        val samples = contents.records.filterIsInstance<JournalRecord.Samples>()
            .flatMap { it.samples }
        val active = activeIntervals(contents.runEvents)
        val distances = samples.filterIsInstance<DistanceSample>().groupBy { it.source }
            .mapValues { (_, readings) ->
                CumulativeSeries(readings.map { it.time.nanos to it.total.meters })
            }
        val steps = StepSeries(
            samples.filterIsInstance<CadenceSample>()
                .map { it.time.nanos to it.cadence.stepsPerMinute }
        )
        val segments: List<Segment>
        val sensors: List<DistanceComparison>
        if (mode == RunMode.INDOOR) {
            segments = distances[SourceId.HEALTH_SERVICES]?.let {
                watchSegments(it, active, config)
            }.orEmpty()
            sensors = emptyList()
        } else {
            segments = gpsSegments(samples.filterIsInstance<LocationSample>(), active, config)
            sensors = distances.filterKeys { it.isBle }.mapNotNull { (source, series) ->
                compare(segments, config) {
                    series.between(it.start, it.end, config.maxSensorGap)
                }?.let {
                    DistanceComparison(
                        source,
                        it.reference,
                        it.measured,
                        it.duration,
                        it.segments
                    )
                }
            }
        }
        val stride = compare(segments, config) {
            steps.between(it.start, it.end, config.maxSensorGap)
        }?.let {
            StrideMeasurement(
                it.reference,
                it.measured.meters,
                it.measured.meters / (it.duration.inWholeMilliseconds / MILLIS_PER_MINUTE),
                it.duration
            )
        }
        return CalibrationAnalysis(
            start.runId,
            mode,
            sensors,
            stride,
            contents.distanceCalibration != null
        )
    }

    /** One clean stretch, monotonic nanos, with its reference distance. */
    private data class Segment(val start: Long, val end: Long, val meters: Double)

    private data class Comparison(
        val reference: Distance,
        val measured: Distance,
        val duration: Duration,
        val segments: Int
    )

    /**
     * Sums the segments [measure] can measure, without those whose `reference / measured` ratio is farther than
     * [CalibrationAnalysisConfig.maxDeviation] from the median; null below the minimum clean total.
     */
    private fun compare(
        segments: List<Segment>,
        config: CalibrationAnalysisConfig,
        measure: (Segment) -> Double?
    ): Comparison? {
        val measured = segments.mapNotNull { segment ->
            measure(segment)?.takeIf { it > 0.0 }?.let { segment to it }
        }
        val ratios = measured.map { (segment, value) -> segment.meters / value }.sorted()
        val median = ratios.getOrNull(ratios.size / 2) ?: return null
        val kept = measured.filter { (segment, value) ->
            abs(segment.meters / value / median - 1.0) <= config.maxDeviation
        }
        val reference = kept.sumOf { it.first.meters }
        val duration = kept.sumOf { it.first.end - it.first.start }.toDouble().let {
            (it / NANOS_PER_SECOND).seconds
        }
        val enough = reference >= config.minDistance.meters && duration >= config.minDuration
        return Comparison(
            Distance(reference),
            Distance(kept.sumOf { it.second }),
            duration,
            kept.size
        ).takeIf { enough }
    }

    /** The intervals the run was recording (start or resume to pause or stop), monotonic nanos. */
    private fun activeIntervals(events: List<RunEvent>): List<LongRange> = buildList {
        var from: Long? = null
        for (event in events) {
            when (event) {
                is RunEvent.Started, is RunEvent.Resumed -> if (from ==
                    null
                ) {
                    from = event.time.nanos
                }

                is RunEvent.Paused, is RunEvent.Stopped -> from?.let {
                    add(it..event.time.nanos)
                    from = null
                }

                else -> Unit
            }
        }
    }

    /** Clean GPS segments of the location source with the most accurate fixes (never mixing two sources). */
    private fun gpsSegments(
        fixes: List<LocationSample>,
        active: List<LongRange>,
        config: CalibrationAnalysisConfig
    ): List<Segment> {
        fun accurate(fix: LocationSample) =
            fix.horizontalAccuracy?.let { it <= config.maxAccuracy } == true
        val source = fixes.filter(::accurate).groupingBy { it.source }.eachCount()
            .maxByOrNull { it.value }?.key ?: return emptyList()
        val track = mutableListOf<TrackPoint>()
        var previous: LocationSample? = null
        for (fix in fixes.filter { it.source == source }) {
            val last = previous
            if (last == null || fix.time > last.time) {
                track += TrackPoint(
                    fix.time.nanos,
                    accurate(fix),
                    last?.let { metersBetween(it, fix) } ?: 0.0
                )
                previous = fix
            }
        }
        return segments(track, active, config)
    }

    /** Indoors, the steady stretches of the watch's own distance (its resets break a segment). */
    private fun watchSegments(
        series: CumulativeSeries,
        active: List<LongRange>,
        config: CalibrationAnalysisConfig
    ): List<Segment> = series.pieces.flatMap { piece ->
        val track = piece.mapIndexed { index, (time, meters) ->
            TrackPoint(time, true, if (index == 0) 0.0 else meters - piece[index - 1].second)
        }
        segments(track, active, config)
    }

    /** A reading on a track: [valid] when accurate enough, [meters] from the previous point. */
    private class TrackPoint(val time: Long, val valid: Boolean, val meters: Double)

    /** [track] in increasing time, cut into clean segments. */
    private fun segments(
        track: List<TrackPoint>,
        active: List<LongRange>,
        config: CalibrationAnalysisConfig
    ): List<Segment> {
        val result = mutableListOf<Segment>()
        var start: Long? = null
        var meters = 0.0
        fun close(end: Long) {
            val from = start ?: return
            if (end - from >= config.minSegment.inWholeNanoseconds) {
                result += Segment(from, end, meters)
            }
            start = null
            meters = 0.0
        }
        for ((previous, point) in track.zipWithNext()) {
            if (!isClean(previous, point, active, config)) {
                close(previous.time)
                continue
            }
            val from = start ?: previous.time.also { start = it }
            meters += point.meters
            if (point.time - from >= config.maxSegment.inWholeNanoseconds) close(point.time)
        }
        track.lastOrNull()?.let { close(it.time) }
        return result
    }

    /** The step from [from] to [to] is accurate, short, recording and at a running speed. */
    private fun isClean(
        from: TrackPoint,
        to: TrackPoint,
        active: List<LongRange>,
        config: CalibrationAnalysisConfig
    ): Boolean {
        val gap = to.time - from.time
        val usable = from.valid && to.valid && gap in 1..config.maxFixGap.inWholeNanoseconds &&
            active.any { from.time in it && to.time in it }
        val speed = to.meters / (gap / NANOS_PER_SECOND)
        return usable && speed >= config.minSpeed.metersPerSecond &&
            speed <= config.maxSpeed.metersPerSecond
    }

    private fun metersBetween(a: LocationSample, b: LocationSample): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h =
            sin(dLat / 2).let { it * it } + cos(lat1) * cos(lat2) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_METERS * asin(min(1.0, sqrt(max(0.0, h))))
    }

    private const val EARTH_RADIUS_METERS = 6_371_008.8
    private const val NANOS_PER_SECOND = 1e9
    private const val MILLIS_PER_MINUTE = 60_000.0
}

private val com.runpro.core.model.Timestamp.nanos: Long get() = elapsedRealtimeNanos

/**
 * A source's cumulative distance in journal order, split into [pieces] where it reset (a decrease: the sensor
 * reconnected and counts from zero again).
 */
private class CumulativeSeries(readings: List<Pair<Long, Double>>) {
    val pieces: List<List<Pair<Long, Double>>> = buildList {
        var piece = mutableListOf<Pair<Long, Double>>()
        for (reading in readings) {
            val last = piece.lastOrNull()
            if (last != null && reading.first <= last.first) continue
            if (last != null && reading.second < last.second) {
                add(piece)
                piece = mutableListOf()
            }
            piece += reading
        }
        if (piece.isNotEmpty()) add(piece)
    }

    /** The distance counted from [start] to [end] within one piece, interpolated; null when unknown. */
    fun between(start: Long, end: Long, maxGap: Duration): Double? {
        val piece = pieces.firstOrNull { it.first().first <= start && it.last().first >= end }
            ?: return null
        val from = valueAt(piece, start, maxGap)
        val to = valueAt(piece, end, maxGap)
        return if (from != null && to != null) to - from else null
    }

    private fun valueAt(piece: List<Pair<Long, Double>>, time: Long, maxGap: Duration): Double? {
        val index = piece.indexOfFirst { it.first >= time }
        val next = piece.getOrNull(index)
        val previous = piece.getOrNull(index - 1)
        return when {
            next == null -> null

            next.first == time -> next.second

            previous == null || next.first - previous.first > maxGap.inWholeNanoseconds -> null

            else -> previous.second + (next.second - previous.second) *
                (time - previous.first).toDouble() / (next.first - previous.first)
        }
    }
}

/** Cadence readings (steps per minute), each holding until the next one, at most a gap apart. */
private class StepSeries(readings: List<Pair<Long, Double>>) {
    private val readings = readings.sortedBy { it.first }.distinctBy { it.first }

    /** The steps taken from [start] to [end]; null when a reading is missing for longer than [maxGap]. */
    fun between(start: Long, end: Long, maxGap: Duration): Double? {
        val first = readings.indexOfLast { it.first <= start }
        val spans = if (first < 0) {
            emptyList()
        } else {
            (first until readings.size).takeWhile { readings[it].first < end }
        }
        val complete = spans.isNotEmpty() && spans.all { index ->
            val next = readings.getOrNull(index + 1)?.first
            next != null && next - readings[index].first <= maxGap.inWholeNanoseconds
        }
        return if (complete) {
            spans.sumOf { index ->
                val (time, spm) = readings[index]
                val to = min(readings[index + 1].first, end)
                spm * (to - max(time, start)) / NANOS_PER_MINUTE
            }
        } else {
            null
        }
    }

    private companion object {
        const val NANOS_PER_MINUTE = 60e9
    }
}
