package com.runpro.core.sync

import com.runpro.core.fit.FitWorkoutImportResult
import com.runpro.core.fit.FitWorkoutImporter
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.ExpandedStep
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutParseResult
import com.runpro.core.model.workout.WorkoutTextParser
import com.runpro.core.model.workout.expand
import com.runpro.core.model.workout.totals
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One shared workout input received by the phone app (#154): inline text or raw file bytes. */
sealed interface SharedWorkoutInput {
    data class Text(val text: String, val fallbackName: String = WorkoutTextParser.DEFAULT_NAME) :
        SharedWorkoutInput

    data class Bytes(
        val bytes: ByteArray,
        val mimeType: String? = null,
        val fileName: String? = null
    ) : SharedWorkoutInput {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Bytes) return false
            return bytes.contentEquals(other.bytes) &&
                mimeType == other.mimeType &&
                fileName == other.fileName
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + (mimeType?.hashCode() ?: 0)
            result = 31 * result + (fileName?.hashCode() ?: 0)
            return result
        }
    }
}

/** Shared workout text and the name it gets when it has no `name:` line (#226): what the editor opens. */
data class ImportedText(val text: String, val fallbackName: String)

/**
 * Result of parsing a single shared workout input; never contains a partial workout. [text] is the shared text
 * verbatim (null for FIT files), so the phone editor can open it, even with errors.
 */
sealed interface WorkoutImportResult {
    val text: ImportedText?

    data class Parsed(
        val workout: StructuredWorkout,
        val sourceLabel: String,
        override val text: ImportedText? = null
    ) : WorkoutImportResult

    data class Failed(
        val sourceLabel: String,
        val errors: List<String>,
        override val text: ImportedText? = null
    ) : WorkoutImportResult
}

/**
 * Classifies and parses shared phone inputs using the shared pure core (#149 text, #151 FIT).
 */
object WorkoutImporter {
    /** Upper bound on bytes read from a shared URI so non-workout files cannot exhaust memory. */
    const val MAX_IMPORT_BYTES = 1024 * 1024

    private const val FIT_MIN_HEADER_BYTES = 12
    private const val FIT_HEADER_SIZE_V1 = 12
    private const val FIT_HEADER_SIZE_V2 = 14
    private const val FIT_SIGNATURE_OFFSET = 8
    private const val BYTE_MASK = 0xFF
    private val FIT_SIGNATURE = ".FIT".toByteArray(Charsets.US_ASCII)
    private val FIT_MIME_TYPES = setOf("application/vnd.ant.fit", "application/fit")

    fun import(input: SharedWorkoutInput): WorkoutImportResult = when (input) {
        is SharedWorkoutInput.Text -> parseText(
            text = input.text,
            fallbackName = fallbackName(input.fallbackName),
            sourceLabel = input.fallbackName.trim().ifEmpty { WorkoutTextParser.DEFAULT_NAME }
        )

        is SharedWorkoutInput.Bytes -> importBytes(input)
    }

    private fun importBytes(input: SharedWorkoutInput.Bytes): WorkoutImportResult {
        val label = input.fileName?.trim()?.takeIf { it.isNotEmpty() }
            ?: WorkoutTextParser.DEFAULT_NAME
        val name = fallbackName(input.fileName)
        return when {
            input.bytes.isEmpty() ->
                WorkoutImportResult.Failed(label, listOf("Shared file is empty"))

            isFitInput(input) -> parseFit(input.bytes, name, label)

            else -> decodeUtf8Strict(input.bytes)?.let { parseText(it, name, label) }
                ?: parseFit(input.bytes, name, label)
        }
    }

    private fun parseText(
        text: String,
        fallbackName: String,
        sourceLabel: String
    ): WorkoutImportResult = when (val result = WorkoutTextParser.parse(text, fallbackName)) {
        is WorkoutParseResult.Success ->
            WorkoutImportResult.Parsed(
                result.workout,
                sourceLabel,
                ImportedText(text, fallbackName)
            )

        is WorkoutParseResult.Failure -> WorkoutImportResult.Failed(
            sourceLabel,
            result.errors.map { "Line ${it.line}: ${it.message}" },
            ImportedText(text, fallbackName)
        )
    }

    private fun parseFit(
        bytes: ByteArray,
        fallbackName: String,
        sourceLabel: String
    ): WorkoutImportResult = when (val result = FitWorkoutImporter.parse(bytes, fallbackName)) {
        is FitWorkoutImportResult.Success -> WorkoutImportResult.Parsed(result.workout, sourceLabel)

        is FitWorkoutImportResult.Failure -> WorkoutImportResult.Failed(
            sourceLabel,
            result.errors.map { it.toString() }
        )
    }

    private fun isFitInput(input: SharedWorkoutInput.Bytes): Boolean {
        val lowerName = input.fileName?.trim()?.lowercase(Locale.ROOT)
        val lowerMime = input.mimeType?.trim()?.lowercase(Locale.ROOT)
        return when {
            hasFitSignature(input.bytes) -> true
            lowerName?.endsWith(".fit") == true -> true
            lowerMime in FIT_MIME_TYPES -> true
            lowerMime?.startsWith("text/") == true || lowerName?.endsWith(".txt") == true -> false
            else -> input.bytes.any { it == 0.toByte() }
        }
    }

    private fun hasFitSignature(bytes: ByteArray): Boolean {
        val validHeader = bytes.size >= FIT_MIN_HEADER_BYTES &&
            (bytes[0].toInt() and BYTE_MASK).let {
                it == FIT_HEADER_SIZE_V1 || it == FIT_HEADER_SIZE_V2
            }
        return validHeader && FIT_SIGNATURE.indices.all { offset ->
            bytes[FIT_SIGNATURE_OFFSET + offset] == FIT_SIGNATURE[offset]
        }
    }

    private fun fallbackName(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return WorkoutTextParser.DEFAULT_NAME
        val base = trimmed.substringAfterLast('/').substringAfterLast('\\')
        val withoutExt = base.substringBeforeLast('.', base).trim()
        return withoutExt.ifEmpty { WorkoutTextParser.DEFAULT_NAME }
    }
}

/** Pure JVM preview formatting for the phone share screen (#154): expanded steps, symbolic targets. */
object WorkoutSummaryFormatter {
    fun formatTotals(workout: StructuredWorkout): String {
        val totals = workout.totals()
        return listOfNotNull(
            totals.seconds.takeIf { it > 0 }?.let(::duration),
            totals.meters.takeIf { it > 0.0 }?.let(::distance),
            totals.lapSteps.takeIf { it > 0 }?.let { count ->
                if (count == 1) "1 lap step" else "$count lap steps"
            },
            if (totals.steps == 1) "1 step" else "${totals.steps} steps"
        ).joinToString(" · ")
    }

    fun formatExpandedSteps(workout: StructuredWorkout): List<String> =
        workout.expand().map(::formatStep)

    fun formatStep(expanded: ExpandedStep): String {
        val step = expanded.step
        val prefix = buildString {
            append("${expanded.index + 1}. ")
            expanded.repeat?.let { append("[${it.label}] ") }
            append(step.name ?: formatIntensity(step.intensity))
        }
        val details = listOfNotNull(
            formatEnd(step.end),
            step.target?.let(::formatTarget),
            step.cadence?.let(::formatCadence)
        ).joinToString(" · ")
        return "$prefix — $details"
    }

    fun formatIntensity(intensity: StepIntensity): String = when (intensity) {
        StepIntensity.WARMUP -> "Warm-up"
        StepIntensity.ACTIVE -> "Active"
        StepIntensity.RECOVERY -> "Recovery"
        StepIntensity.REST -> "Rest"
        StepIntensity.COOLDOWN -> "Cool-down"
    }

    fun formatEnd(end: StepEnd): String = when (end) {
        is StepEnd.Time -> duration(end.seconds)
        is StepEnd.Distance -> distance(end.meters)
        StepEnd.Lap -> "Lap button"
    }

    fun formatTarget(target: StepTarget): String = when (target) {
        is StepTarget.HeartRateZone -> formatZoneRange(target.low, target.high, "HR")

        is StepTarget.HeartRatePercentMax -> formatPercentRange(target.low, target.high, "max HR")

        is StepTarget.HeartRatePercentLthr -> formatPercentRange(target.low, target.high, "LTHR")

        is StepTarget.HeartRateBpm -> formatBpm(target.min, target.max)

        is StepTarget.PaceZone -> formatZoneRange(target.low, target.high, "Pace")

        is StepTarget.PacePercentThreshold ->
            formatPercentRange(target.low, target.high, "threshold pace")

        is StepTarget.PaceAbsolute -> formatPaceRange(
            target.fastestSecondsPerKm,
            target.slowestSecondsPerKm
        )
    }

    /** A target made concrete for the synced profile (#226), or why it could not be. */
    fun formatResolved(target: ResolvedTarget): String = when (target) {
        is ResolvedTarget.HeartRateBounds -> formatBpm(target.minBpm, target.maxBpm)

        is ResolvedTarget.PaceBounds -> {
            val fastest = target.fastestSecondsPerKm
            val slowest = target.slowestSecondsPerKm
            when {
                fastest != null && slowest != null -> formatPaceRange(fastest, slowest)
                fastest != null -> "≥ ${formatPace(fastest)} /km"
                slowest != null -> "≤ ${formatPace(slowest)} /km"
                else -> "—"
            }
        }

        is ResolvedTarget.Unresolved -> target.reason
    }

    fun formatDuration(totalSeconds: Int): String = duration(totalSeconds)

    fun formatDistance(meters: Double): String = distance(meters)

    fun formatCadence(cadence: CadenceTarget): String = if (cadence.minSpm == cadence.maxSpm) {
        "${cadence.minSpm} spm"
    } else {
        "${cadence.minSpm}–${cadence.maxSpm} spm"
    }
}

private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3600
private const val METERS_PER_KM = 1000.0
private const val WHOLE_TOLERANCE = 1e-6

private fun duration(totalSeconds: Int): String {
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

private fun distance(meters: Double): String {
    if (meters < METERS_PER_KM) {
        return "${meters.roundToInt()} m"
    }
    val km = meters / METERS_PER_KM
    val rounded = km.roundToInt().toDouble()
    return if (abs(km - rounded) < WHOLE_TOLERANCE) {
        "${km.roundToInt()} km"
    } else {
        String.format(Locale.ROOT, "%.2f km", km)
    }
}

private fun formatZoneRange(low: Int, high: Int, suffix: String): String = if (low == high) {
    "Z$low $suffix"
} else {
    "Z$low–Z$high $suffix"
}

private fun formatPercentRange(low: Double, high: Double, suffix: String): String {
    val lowText = formatNumber(low)
    val highText = formatNumber(high)
    return if (lowText == highText) {
        "$lowText% $suffix"
    } else {
        "$lowText–$highText% $suffix"
    }
}

private fun formatNumber(value: Double): String {
    val rounded = value.roundToInt().toDouble()
    return if (abs(value - rounded) < WHOLE_TOLERANCE) {
        value.roundToInt().toString()
    } else {
        String.format(Locale.ROOT, "%.1f", value)
    }
}

private fun formatBpm(min: Int?, max: Int?): String = when {
    min != null && max != null && min == max -> "$min bpm"
    min != null && max != null -> "$min–$max bpm"
    min != null -> "≥ $min bpm"
    else -> "≤ $max bpm"
}

private fun formatPaceRange(fastestSecondsPerKm: Double, slowestSecondsPerKm: Double): String {
    val fast = formatPace(fastestSecondsPerKm)
    val slow = formatPace(slowestSecondsPerKm)
    return if (fast == slow) "$fast /km" else "$fast–$slow /km"
}

private fun formatPace(secondsPerKm: Double): String {
    val total = secondsPerKm.roundToInt()
    val minutes = total / SECONDS_PER_MINUTE
    val seconds = total % SECONDS_PER_MINUTE
    return String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
}
