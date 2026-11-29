package com.runpro.core.model

import kotlinx.serialization.Serializable

/**
 * Whether an external BLE sensor or the watch's built-in sensors rank first for a metric (#18).
 * Arbitration still falls back automatically to the other source when the preferred one is absent
 * or stale (R4, R5, ADR 0013).
 */
@Serializable
enum class SourcePreference {
    /** Prefer paired external BLE sensor (strap, footpod, Stryd); fall back to watch sensors. */
    EXTERNAL_FIRST,

    /** Prefer watch sensors (wrist HR, watch cadence, GPS); fall back to paired BLE sensor. */
    WATCH_FIRST
}

/**
 * Per-metric source priority choices configured on the watch and snapshotted at run start (#18).
 * Defaults preserve ADR 0013's external-first ordering for heart rate, cadence, distance and speed.
 */
@Serializable
data class SourcePriorities(
    val heartRate: SourcePreference = SourcePreference.EXTERNAL_FIRST,
    val cadence: SourcePreference = SourcePreference.EXTERNAL_FIRST,
    val distance: SourcePreference = SourcePreference.EXTERNAL_FIRST,
    val speed: SourcePreference = SourcePreference.EXTERNAL_FIRST
) {
    /** The configured preference for [metric], or null when [metric] has no user priority toggle. */
    fun preferenceFor(metric: Metric): SourcePreference? = when (metric) {
        Metric.HEART_RATE -> heartRate
        Metric.CADENCE -> cadence
        Metric.DISTANCE -> distance
        Metric.SPEED -> speed
        else -> null
    }

    /** Returns a copy with [metric] updated; metrics without a user toggle return unchanged. */
    fun withPreference(metric: Metric, preference: SourcePreference): SourcePriorities =
        when (metric) {
            Metric.HEART_RATE -> copy(heartRate = preference)
            Metric.CADENCE -> copy(cadence = preference)
            Metric.DISTANCE -> copy(distance = preference)
            Metric.SPEED -> copy(speed = preference)
            else -> this
        }

    companion object {
        /** The metrics whose source priority the runner can choose on the watch. */
        val CONFIGURABLE_METRICS: List<Metric> = listOf(
            Metric.HEART_RATE,
            Metric.CADENCE,
            Metric.DISTANCE,
            Metric.SPEED
        )
    }
}
