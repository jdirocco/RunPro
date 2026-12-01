package com.runpro.wear.diagnostics

import android.content.Context
import android.os.Build
import android.util.Log
import com.runpro.core.ble.SensorLog
import com.runpro.core.ble.SourceDiagnostic
import com.runpro.core.sync.BundleEntry
import com.runpro.core.sync.DiagnosticsBundle
import com.runpro.core.sync.DiagnosticsProtocol
import com.runpro.core.sync.DiagnosticsUpload
import com.runpro.core.sync.PhoneLink
import com.runpro.core.sync.WorkoutLibrary
import com.runpro.wear.ble.BlePreferences
import com.runpro.wear.sync.DataLayerPhoneLink
import com.runpro.wear.sync.WatchStorage
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Where an export from the diagnostics screen stands. */
sealed interface ExportStatus {
    data object Idle : ExportStatus

    data object Working : ExportStatus

    /** The phone stored the bundle at [location], e.g. `Download/RunPro/<name>.zip`. */
    data class Delivered(val location: String) : ExportStatus

    data object PhoneUnreachable : ExportStatus

    data class Failed(val reason: String) : ExportStatus
}

/**
 * **Export logs** of the diagnostics screen (#20): zips the sensor log, the debug traces and a summary
 * of the live view ([DiagnosticsBundle]) and sends it to the phone on the `runpro-diagnostics` thread,
 * never the main or recording thread (R6). The phone saves it in its downloads folder. Journals, FIT
 * files and IMU streams are not touched.
 */
internal object DiagnosticsExport {
    private const val TAG = "DiagnosticsExport"
    private const val TRACE_SUFFIX = ".jsonl"
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)

    private val executor: ScheduledExecutorService = daemonThread("runpro-diagnostics")
    private val watchdog: ScheduledExecutorService = daemonThread("runpro-diagnostics-watchdog")
    private val busy = AtomicBoolean(false)
    private val _status = MutableStateFlow<ExportStatus>(ExportStatus.Idle)

    val status: StateFlow<ExportStatus> = _status

    fun request(context: Context, rows: List<SourceDiagnostic>) {
        val app = context.applicationContext
        if (!busy.compareAndSet(false, true)) return
        _status.value = ExportStatus.Working
        executor.execute {
            // Play services missing: the link fails when it opens, inside export.
            val link = PhoneLink {
                DataLayerPhoneLink(app, watchdog, DiagnosticsProtocol.CHANNEL_PATH).open()
            }
            try {
                _status.value = export(app, rows, link)
            } finally {
                busy.set(false)
            }
        }
    }

    /** Blocking; the bundle is a temporary file in the cache, removed afterwards. */
    @Suppress("TooGenericExceptionCaught")
    internal fun export(
        context: Context,
        rows: List<SourceDiagnostic>,
        link: PhoneLink,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())
    ): ExportStatus {
        val name = "runpro-diagnostics-${STAMP.format(now)}.zip"
        val bundle = File(context.cacheDir, "diagnostics/$name")
        return try {
            bundle.parentFile?.mkdirs()
            DiagnosticsBundle.write(bundle.toPath(), summary(context, rows, now), entries(context))
            when (val result = DiagnosticsUpload.send(link, bundle.toPath(), name)) {
                is DiagnosticsUpload.Result.Delivered -> ExportStatus.Delivered(result.location)
                DiagnosticsUpload.Result.PhoneUnreachable -> ExportStatus.PhoneUnreachable
                is DiagnosticsUpload.Result.Failed -> ExportStatus.Failed(result.reason)
            }
        } catch (e: IOException) {
            Log.w(TAG, "export failed", e)
            ExportStatus.Failed(e.message ?: "storage error")
        } catch (e: RuntimeException) {
            // Play services missing or a platform error: nothing on the watch changed.
            Log.w(TAG, "export failed", e)
            ExportStatus.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            bundle.delete()
        }.also { Log.i(TAG, "$name: $it") }
    }

    internal fun entries(context: Context): List<BundleEntry> {
        val logs = SensorLog(WatchStorage.sensorLog(context).toPath()).files()
            .map { BundleEntry("sensor-log/${it.fileName}", it) }
        val traces = WatchStorage.traces(context)
            .listFiles { file -> file.name.endsWith(TRACE_SUFFIX) }
            .orEmpty()
            .sortedBy { it.lastModified() }
            .map { BundleEntry("traces/${it.name}", it.toPath()) }
        // Workout files the library could not read (#153): kept on the watch, sent here as evidence.
        val workouts = WatchStorage.workouts(context)
        val skipped = library(context).skipped
            .map { File(workouts, it.file) }
            .filter { it.isFile }
            .map { BundleEntry("workouts/skipped/${it.name}", it.toPath()) }
        return logs + traces + skipped
    }

    private fun library(context: Context): WorkoutLibrary.Contents = try {
        WorkoutLibrary(WatchStorage.workouts(context).toPath()).load()
    } catch (e: IOException) {
        WorkoutLibrary.Contents(
            skipped = listOf(WorkoutLibrary.Skipped("workouts/", "${e.message}"))
        )
    }

    internal fun summary(
        context: Context,
        rows: List<SourceDiagnostic>,
        now: ZonedDateTime
    ): String = buildString {
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
        appendLine("RunPro diagnostics")
        appendLine("exported: $now")
        appendLine("app: ${context.packageName} ${version ?: "unknown"}")
        appendLine(
            "watch: ${Build.MANUFACTURER} ${Build.MODEL}, Android API ${Build.VERSION.SDK_INT}"
        )
        appendLine()
        appendLine("paired sensors:")
        val paired = BlePreferences.load(context)
        if (paired.isEmpty()) appendLine("  none")
        paired.forEach { appendLine("  ${it.kind} ${it.address} ${it.name.orEmpty()}") }
        appendLine()
        appendLine("sources (live view at export):")
        if (rows.isEmpty()) appendLine("  none since the service started")
        rows.forEach { appendLine("  ${describe(it)}") }
        appendLine()
        val library = library(context)
        appendLine(
            "workout library: ${library.workouts.size} workouts, ${library.skipped.size} skipped"
        )
        library.skipped.forEach { appendLine("  skipped ${it.file}: ${it.reason}") }
    }

    /** One line of the live view, as the summary file holds it. */
    internal fun describe(row: SourceDiagnostic): String = buildList {
        add(listOfNotNull(row.name, row.source.value).joinToString(" "))
        row.link?.let { add("link ${it.name.lowercase()}") }
        add(row.state.name.lowercase())
        add(row.lastSampleAgeMillis?.let { "last sample ${it}ms ago" } ?: "no sample")
        add("${row.samples} samples")
        row.rssi?.let { add("rssi $it dBm") }
        if (row.link != null) add("drops ${row.drops}, reconnects ${row.reconnects}")
        row.gpsFix?.let { add(if (it) "gps fix" else "no gps fix") }
        row.lastEvent?.let { add("last event $it") }
    }.joinToString(", ")
}

private fun daemonThread(name: String): ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor { Thread(it, name).apply { isDaemon = true } }
