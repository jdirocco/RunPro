package com.runpro.tools.replay

import com.runpro.core.model.ImuBatch
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.SourceId
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.zip.GZIPOutputStream
import kotlin.io.path.inputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.time.DurationUnit

/** What a trace delivered when played back: records, samples per source, sensor events per source. */
data class TracePlayback(
    val trace: Trace,
    val delivered: Int,
    val samplesBySource: Map<SourceId, Int>,
    val eventsBySource: Map<SourceId, Map<String, Int>>,
    val imuBatches: Int = 0
)

/**
 * Plays back traces copied from the watch ("Record debug trace", #20) through [Replayer] and summarises
 * them, so a field run can be checked before it becomes a committed trace in `testdata/traces/`.
 */
object TraceReport {
    private const val TRACE_SUFFIX = ".jsonl"
    private const val GZIP_SUFFIX = ".gz"

    /** Delivers every record of [trace] (no waiting) to a listener on each of its sources. */
    fun play(trace: Trace): TracePlayback {
        val samples = linkedMapOf<SourceId, Int>()
        val events = linkedMapOf<SourceId, MutableMap<String, Int>>()
        var imu = 0
        val replayer = Replayer(trace)
        val listener = object : SensorListener {
            override fun onSample(sample: Sample) {
                samples.merge(sample.source, 1, Int::plus)
            }

            override fun onEvent(event: SensorEvent) {
                events.getOrPut(event.source) { linkedMapOf() }.merge(name(event), 1, Int::plus)
            }

            override fun onImu(batch: ImuBatch) {
                imu++
            }
        }
        replayer.sources.forEach { it.start(listener) }
        val result = replayer.run()
        return TracePlayback(trace, result.delivered, samples, events, imu)
    }

    fun describe(file: String, playback: TracePlayback): String = buildString {
        val trace = playback.trace
        val seconds = trace.duration.toDouble(DurationUnit.SECONDS).toLong()
        append(
            "$file: trace '${trace.header.name}' from ${trace.header.device ?: "unknown device"}, "
        )
        append("${trace.records.size} records over ${seconds}s")
        if (trace.truncated) append(", truncated (the recorder was cut off)")
        if (trace.skippedRecords > 0) append(", ${trace.skippedRecords} unknown records skipped")
        appendLine()
        appendLine("  played back ${playback.delivered} of ${trace.records.size} records")
        for (source in trace.sources) {
            val parts = buildList {
                add("${playback.samplesBySource[source] ?: 0} samples")
                playback.eventsBySource[source]?.forEach { (event, count) -> add("$event ×$count") }
            }
            appendLine("  $source: ${parts.joinToString(", ")}")
        }
        if (playback.imuBatches > 0) appendLine("  IMU: ${playback.imuBatches} batches")
    }

    /**
     * `./gradlew :tools:replay:traceReport --args="<file or directory>... [--gzip <dir>]"`: plays back and
     * summarises every trace (`.jsonl` or `.jsonl.gz`); `--gzip` also writes each plain trace compressed
     * into the directory, ready for `testdata/traces/`.
     */
    fun runCommandLine(args: Array<String>) {
        val gzipIndex = args.indexOf("--gzip")
        val gzipDir = if (gzipIndex >= 0) Paths.get(args.getOrElse(gzipIndex + 1) { "" }) else null
        val inputs = args.filterIndexed { i, _ ->
            gzipIndex < 0 || (i != gzipIndex && i != gzipIndex + 1)
        }
        require(inputs.isNotEmpty() && gzipDir?.toString() != "") {
            "Usage: traceReport <file or directory>... [--gzip <output directory>]"
        }
        val files = inputs.map(Paths::get).flatMap { path ->
            if (path.isDirectory()) {
                path.listDirectoryEntries().filter { isTrace(it) }.sorted()
            } else {
                listOf(path)
            }
        }
        gzipDir?.let(Files::createDirectories)
        for (file in files) {
            print(describe(file.name, play(Trace.read(file))))
            if (gzipDir != null && file.name.endsWith(TRACE_SUFFIX)) {
                val target = gzipDir.resolve(file.name + GZIP_SUFFIX)
                file.inputStream().use { input ->
                    GZIPOutputStream(target.outputStream()).use { input.copyTo(it) }
                }
                println("  -> $target")
            }
        }
    }

    private fun isTrace(file: Path) =
        file.name.endsWith(TRACE_SUFFIX) || file.name.endsWith(TRACE_SUFFIX + GZIP_SUFFIX)

    private fun name(event: SensorEvent): String = when (event) {
        is SensorEvent.Connected -> "sensor_connected"

        is SensorEvent.Disconnected ->
            "sensor_disconnected" + (event.gattStatus?.let { " status=$it" } ?: "")

        is SensorEvent.GpsLost -> "gps_lost"

        is SensorEvent.GpsAcquired -> "gps_acquired"
    }
}

fun main(args: Array<String>) = TraceReport.runCommandLine(args)
