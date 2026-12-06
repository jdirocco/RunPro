package com.runpro.mobile.strava

import com.runpro.core.model.Distance
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Pace
import com.runpro.core.sync.FitRunSummary
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.time.Duration

private const val METERS_PER_KILOMETER = 1000.0
private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3600
private const val MAX_PACE_SECONDS_PER_KM = 1800.0
private const val METRICS_SEPARATOR = " · "

internal val RUN_LIST_LOCALE: Locale = Locale.ITALY

/** Local date and start time in Italian format, e.g. `"sab 6 dic 2026, 07:42"`. */
internal fun formatRunDate(
    epochMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = RUN_LIST_LOCALE
): String = Instant.ofEpochMilli(epochMillis)
    .atZone(zone)
    .format(DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", locale))

/**
 * Detail line joining available metrics with middle dots (`distance · duration · pace · HR`),
 * or null when the FIT file carries no session metrics.
 */
internal fun formatRunMetrics(summary: FitRunSummary, locale: Locale = RUN_LIST_LOCALE): String? {
    val parts = listOfNotNull(
        summary.distance?.let { formatRunDistance(it, locale) },
        summary.duration?.let { formatRunDuration(it, locale) },
        summary.averagePace?.let { formatRunPace(it, locale) },
        summary.averageHeartRate?.let { formatRunHeartRate(it, locale) }
    )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(METRICS_SEPARATOR)
}

internal fun formatRunDistance(distance: Distance, locale: Locale = RUN_LIST_LOCALE): String =
    if (distance.meters >= METERS_PER_KILOMETER) {
        String.format(locale, "%.2f km", distance.kilometers)
    } else {
        String.format(locale, "%d m", distance.meters.roundToInt())
    }

internal fun formatRunDuration(duration: Duration, locale: Locale = RUN_LIST_LOCALE): String {
    val total = duration.inWholeSeconds
    val hours = total / SECONDS_PER_HOUR
    val minutes = (total % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = total % SECONDS_PER_MINUTE
    return if (hours > 0) {
        String.format(locale, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(locale, "%d:%02d", minutes, seconds)
    }
}

internal fun formatRunPace(pace: Pace, locale: Locale = RUN_LIST_LOCALE): String? {
    if (!pace.secondsPerKilometer.isFinite() ||
        pace.secondsPerKilometer <= 0.0 ||
        pace.secondsPerKilometer > MAX_PACE_SECONDS_PER_KM
    ) {
        return null
    }
    val totalSeconds = pace.secondsPerKilometer.roundToInt()
    val minutes = totalSeconds / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return String.format(locale, "%d:%02d /km", minutes, seconds)
}

internal fun formatRunHeartRate(heartRate: HeartRate, locale: Locale = RUN_LIST_LOCALE): String =
    String.format(locale, "%d bpm", heartRate.bpm)
