package com.runpro.core.recording.service

import com.runpro.core.model.RunId
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit

/**
 * Battery used by one run (#26): from [startPercent] at the first recording state with a reading to [percent]
 * after [measured] of run time (pauses included: GPS and the sensors stay on while paused).
 *
 * The watch reports whole percents, so a rate is given only after [MINIMUM_MEASURED]; [charged] means the
 * battery rose during the run and no rate is given either.
 */
data class BatteryUse(
    val startPercent: Int,
    val percent: Int,
    val measured: Duration,
    val charged: Boolean
) {
    val usedPercent: Int get() = startPercent - percent

    /** Percent per hour; null before [MINIMUM_MEASURED] or after charging. */
    val percentPerHour: Double?
        get() = if (charged || measured < MINIMUM_MEASURED) {
            null
        } else {
            usedPercent / measured.toDouble(DurationUnit.HOURS)
        }

    /** True below [BUDGET_PERCENT_PER_HOUR]; null without a rate. */
    val withinBudget: Boolean? get() = percentPerHour?.let { it < BUDGET_PERCENT_PER_HOUR }

    /** One English line for the sensor log, which the owner exports after a field test. */
    fun logLine(): String {
        val readings = "battery $startPercent% -> $percent% in ${clock(measured)}"
        val rate = percentPerHour
        return when {
            charged -> "$readings: charged during the run, no rate"

            rate == null -> "$readings: no rate before ${clock(MINIMUM_MEASURED)}"

            else -> {
                val verdict = if (withinBudget == true) "within" else "over"
                "$readings: ${decimal(
                    rate
                )} %/h (budget ${decimal(BUDGET_PERCENT_PER_HOUR)} %/h, $verdict)"
            }
        }
    }

    companion object {
        /** Target with GPS and a strap on the Galaxy Watch 5 Pro (PLAN.md, #26). */
        const val BUDGET_PERCENT_PER_HOUR = 8.0

        /** One percent over 15 minutes is 4 %/h: shorter windows say nothing about the budget. */
        val MINIMUM_MEASURED: Duration = 15.minutes

        private const val SECONDS_PER_MINUTE = 60L
        private const val SECONDS_PER_HOUR = 3_600L

        private fun clock(duration: Duration): String {
            val seconds = duration.inWholeSeconds
            return "%d:%02d:%02d".format(
                Locale.ROOT,
                seconds / SECONDS_PER_HOUR,
                seconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE,
                seconds % SECONDS_PER_MINUTE
            )
        }

        private fun decimal(value: Double) = "%.1f".format(Locale.ROOT, value)
    }
}

/**
 * Measures [BatteryUse] from the published [RunState]s of the engine: the battery reading is already an engine
 * input (`EngineInput.Resources`) and the run time is its monotonic `elapsed`, so nothing new is recorded and
 * the run never depends on it. Idle and warm-up are not measured; a stopped run keeps its last measurement.
 * A run restored after process death is measured from the restore.
 *
 * Not thread-safe: call it from one thread (the engine's `onProcessed`).
 */
class BatteryBudget {
    private var run: RunId? = null
    private var start: Int? = null
    private var startElapsed = Duration.ZERO
    private var lowest = FULL_PERCENT
    private var charged = false
    private var last: BatteryUse? = null

    fun follow(state: RunState): BatteryUse? {
        val id = state.run?.id
        val measured = id != null && state.phase in MEASURED_PHASES
        if (!measured || id != run) clear(id.takeIf { measured })
        val percent = state.resources.batteryPercent
        if (measured && state.phase != RunPhase.STOPPED && percent != null) {
            last = measure(state, percent)
        }
        return last
    }

    private fun measure(state: RunState, percent: Int): BatteryUse {
        val baseline = start ?: percent.also {
            start = it
            startElapsed = state.totals.elapsed
        }
        if (percent - lowest > WOBBLE_PERCENT) charged = true
        lowest = minOf(lowest, percent)
        return BatteryUse(baseline, percent, state.totals.elapsed - startElapsed, charged)
    }

    private fun clear(id: RunId?) {
        run = id
        start = null
        startElapsed = Duration.ZERO
        lowest = FULL_PERCENT
        charged = false
        last = null
    }

    private companion object {
        /** Readings move back up by one percent when the load drops; more than that is charging. */
        const val WOBBLE_PERCENT = 1
        const val FULL_PERCENT = 100

        /** Stopped keeps the last measurement for the summary. */
        val MEASURED_PHASES = setOf(RunPhase.RUNNING, RunPhase.PAUSED, RunPhase.STOPPED)
    }
}
