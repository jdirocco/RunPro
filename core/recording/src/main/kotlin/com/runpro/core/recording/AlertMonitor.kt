package com.runpro.core.recording

import com.runpro.core.model.AlertSettings
import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.Metric
import com.runpro.core.model.Pace
import com.runpro.core.model.Sample
import com.runpro.core.model.SourceId
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.SwitchReason
import com.runpro.core.model.Timestamp
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal data class AlertStep(val index: Int = 0, val bounds: AlertBounds? = null)

/**
 * Evaluates HR, pace, BLE sensor and GPS alerts for one run, with per-kind monotonic rate limiting.
 *
 * Only fresh, live, admitted readings trigger HR/pace alerts (late screen-off batches do not).
 * While a HR or pace reading stays continuously out of range within the same workout step, repeats
 * back off at 1×, 2×, 4× [AlertSettings.cooldownSeconds] and then stay silent until the reading
 * returns in range or the step changes (#288). Sensor and GPS state is still tracked quietly when
 * [emit] is false (paused or journal recovery) so resuming never emits spurious historical alerts.
 */
internal class AlertMonitor(private var settings: AlertSettings = AlertSettings()) {
    private data class AlertKey(val kind: AlertKind, val source: SourceId? = null)

    private var nextId = 1L
    private val emitted = mutableListOf<RunAlert>()
    private val lastFired = mutableMapOf<AlertKey, Timestamp>()
    private val targetStreaks = mutableMapOf<AlertKind, Int>()
    private val bleConnected = mutableMapOf<SourceId, Boolean>()
    private var gpsAcquired: Boolean? = null

    val alerts: List<RunAlert> get() = emitted.toList()

    /** Keep tracking transitions while muted, and retire any banner already on screen. */
    var muted: Boolean = false
        set(value) {
            field = value
            if (value) emitted.clear()
        }

    /** Active workout step and bounds (ADR 0025). Advancing resets target backoff and cooldowns. */
    var step: AlertStep = AlertStep()
        set(value) {
            val changed = value.index != field.index
            field = value
            if (changed) {
                targetStreaks.clear()
                lastFired.keys.removeAll { it.kind.isTarget }
            }
        }

    fun configure(settings: AlertSettings) {
        this.settings = settings
    }

    fun reset(settings: AlertSettings) {
        this.settings = settings
        muted = false
        nextId = 1L
        emitted.clear()
        lastFired.clear()
        targetStreaks.clear()
        bleConnected.clear()
        gpsAcquired = null
        step = AlertStep()
    }

    fun onAdmittedSample(sample: Sample, now: Timestamp, live: Boolean, emit: Boolean) {
        if (sample.source.isBle && !(sample is HeartRateSample && sample.heartRate.bpm == 0)) {
            onBleActive(sample.source, now, emit)
        }
        if (sample.metric == Metric.LOCATION && !emit) {
            onGpsAcquired(now, emit = false)
        }
        if (live && emit && now.elapsedSince(sample.time) <= FRESHNESS_LIMIT) {
            when (sample) {
                is HeartRateSample -> checkHeartRate(sample.heartRate, now)
                is SpeedSample -> checkPace(sample.speed.pace(), now)
                else -> Unit
            }
        }
    }

    fun onBleActive(source: SourceId, time: Timestamp, emit: Boolean) {
        if (!source.isBle) return
        val wasConnected = bleConnected[source]
        bleConnected[source] = true
        if (wasConnected == false && emit && settings.sensorAlerts) {
            fire(AlertKind.SENSOR_BACK, time, source = source)
        }
    }

    fun onBleLost(source: SourceId, time: Timestamp, emit: Boolean) {
        if (!source.isBle) return
        if (bleConnected[source] != true) return
        bleConnected[source] = false
        if (emit && settings.sensorAlerts) {
            fire(AlertKind.SENSOR_LOST, time, source = source)
        }
    }

    fun onGpsAcquired(time: Timestamp, emit: Boolean) {
        val wasAcquired = gpsAcquired
        gpsAcquired = true
        if (wasAcquired == false && emit && settings.gpsAlerts) {
            fire(AlertKind.GPS_BACK, time)
        }
    }

    fun onGpsLost(time: Timestamp, emit: Boolean) {
        if (gpsAcquired != true) return
        gpsAcquired = false
        if (emit && settings.gpsAlerts) {
            fire(AlertKind.GPS_LOST, time)
        }
    }

    fun onArbitration(
        time: Timestamp,
        decisions: Arbitration,
        activeSources: Map<Metric, SourceId>,
        emit: Boolean
    ) {
        val activeBle = activeSources.values.filterTo(mutableSetOf()) { it.isBle }
        activeBle.forEach { onBleActive(it, time, emit) }
        val staleBle = decisions.switches
            .filter { it.reason == SwitchReason.STALE }
            .mapNotNull { it.from }
            .filter { it.isBle } +
            decisions.silencedSources.filter { it.isBle }
        staleBle.distinct().forEach { source ->
            if (source !in activeBle) onBleLost(source, time, emit)
        }
        if (Metric.LOCATION in activeSources) {
            onGpsAcquired(time, emit)
        } else if (Metric.LOCATION in decisions.silenced) {
            onGpsLost(time, emit)
        }
    }

    private fun checkHeartRate(heartRate: HeartRate, time: Timestamp) {
        if (heartRate.bpm == 0) return
        val (low, high) = step.bounds?.let { it.hrLowBpm to it.hrHighBpm }
            ?: (settings.hrLowBpm to settings.hrHighBpm)
        when {
            high != null && heartRate.bpm > high -> {
                targetStreaks.remove(AlertKind.HR_LOW)
                fire(AlertKind.HR_HIGH, time, heartRate = heartRate)
            }

            low != null && heartRate.bpm < low -> {
                targetStreaks.remove(AlertKind.HR_HIGH)
                fire(AlertKind.HR_LOW, time, heartRate = heartRate)
            }

            else -> {
                targetStreaks.remove(AlertKind.HR_HIGH)
                targetStreaks.remove(AlertKind.HR_LOW)
            }
        }
    }

    private fun checkPace(pace: Pace?, time: Timestamp) {
        if (pace == null || pace.secondsPerKilometer > MAX_VALID_PACE_SECONDS_PER_KM) return
        val (fast, slow) = step.bounds?.let { it.fastestSecondsPerKm to it.slowestSecondsPerKm }
            ?: (settings.paceFast?.secondsPerKilometer to settings.paceSlow?.secondsPerKilometer)
        val seconds = pace.secondsPerKilometer
        when {
            fast != null && seconds < fast -> {
                targetStreaks.remove(AlertKind.PACE_TOO_SLOW)
                fire(AlertKind.PACE_TOO_FAST, time, pace = pace)
            }

            slow != null && seconds > slow -> {
                targetStreaks.remove(AlertKind.PACE_TOO_FAST)
                fire(AlertKind.PACE_TOO_SLOW, time, pace = pace)
            }

            else -> {
                targetStreaks.remove(AlertKind.PACE_TOO_FAST)
                targetStreaks.remove(AlertKind.PACE_TOO_SLOW)
            }
        }
    }

    private fun fire(
        kind: AlertKind,
        time: Timestamp,
        source: SourceId? = null,
        heartRate: HeartRate? = null,
        pace: Pace? = null
    ) {
        val cooldown = if (muted) {
            null
        } else {
            requiredCooldown(kind, targetStreaks[kind] ?: 0, settings.cooldownSeconds.seconds)
        } ?: return
        val key = AlertKey(
            kind,
            source = source.takeIf {
                kind == AlertKind.SENSOR_LOST || kind == AlertKind.SENSOR_BACK
            }
        )
        val previous = lastFired[key]
        if (previous != null && time.elapsedSince(previous) < cooldown) return
        lastFired[key] = time
        if (kind.isTarget) {
            targetStreaks[kind] = (targetStreaks[kind] ?: 0) + 1
        }
        emitted += RunAlert(
            id = nextId++,
            time = time,
            kind = kind,
            source = source,
            heartRate = heartRate,
            pace = pace
        )
    }

    private companion object {
        val FRESHNESS_LIMIT = 3.seconds
        const val MAX_VALID_PACE_SECONDS_PER_KM = 1800.0
    }
}

private val TARGET_REPEAT_MULTIPLIERS = intArrayOf(1, 2, 4)

private val AlertKind.isTarget: Boolean
    get() = when (this) {
        AlertKind.HR_HIGH,
        AlertKind.HR_LOW,
        AlertKind.PACE_TOO_FAST,
        AlertKind.PACE_TOO_SLOW -> true

        AlertKind.SENSOR_LOST,
        AlertKind.SENSOR_BACK,
        AlertKind.GPS_LOST,
        AlertKind.GPS_BACK -> false
    }

/** Returns the cooldown required before the next [kind] alert, or null once backed off to silence. */
private fun requiredCooldown(kind: AlertKind, streak: Int, base: Duration): Duration? = when {
    !kind.isTarget || streak == 0 -> base
    else -> TARGET_REPEAT_MULTIPLIERS.getOrNull(streak - 1)?.let { base * it }
}
