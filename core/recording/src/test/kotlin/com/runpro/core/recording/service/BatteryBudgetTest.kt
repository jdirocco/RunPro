package com.runpro.core.recording.service

import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.core.recording.RunState
import com.runpro.core.recording.TestTime.at
import com.runpro.core.recording.feed
import com.runpro.core.recording.machine
import com.runpro.core.recording.pause
import com.runpro.core.recording.prepare
import com.runpro.core.recording.resume
import com.runpro.core.recording.start
import com.runpro.core.recording.stop
import com.runpro.core.recording.tick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class BatteryBudgetTest {
    private val hour = 3_600

    @Test
    fun `the budget is eight percent per hour, measured after fifteen minutes`() {
        assertEquals(8.0, BatteryUse.BUDGET_PERCENT_PER_HOUR)
        assertEquals(15.minutes, BatteryUse.MINIMUM_MEASURED)
    }

    @Test
    fun `a one hour run that uses six percent is within the budget`() {
        val machine = running(battery = 92)
        val budget = BatteryBudget()
        budget.follow(machine.state)

        val use = assertNotNull(budget.follow(machine.battery(hour, 86)))

        assertEquals(92, use.startPercent)
        assertEquals(86, use.percent)
        assertEquals(6, use.usedPercent)
        assertEquals(1.hours, use.measured)
        assertEquals(6.0, use.percentPerHour)
        assertEquals(true, use.withinBudget)
    }

    @Test
    fun `a one hour run that uses eight percent or more is over the budget`() {
        val machine = running(battery = 90)
        val budget = BatteryBudget()
        budget.follow(machine.state)

        val use = assertNotNull(budget.follow(machine.battery(hour, 82)))

        assertEquals(8.0, use.percentPerHour)
        assertEquals(false, use.withinBudget)
    }

    @Test
    fun `no rate before fifteen minutes, because one percent steps are too coarse`() {
        val machine = running(battery = 80)
        val budget = BatteryBudget()
        budget.follow(machine.state)

        val early = assertNotNull(budget.follow(machine.battery(14 * 60 + 59, 78)))
        assertEquals(2, early.usedPercent)
        assertNull(early.percentPerHour)
        assertNull(early.withinBudget)

        val measured = assertNotNull(budget.follow(machine.battery(15 * 60, 78)))
        assertEquals(8.0, measured.percentPerHour)
    }

    @Test
    fun `pauses count, because GPS and sensors stay on while paused`() {
        val machine = running(battery = 70)
        val budget = BatteryBudget()
        budget.follow(machine.state)
        machine.feed(pause(600), tick(1_800), resume(1_800))

        val use = assertNotNull(budget.follow(machine.battery(hour, 66)))

        assertEquals(1.hours, use.measured)
        assertEquals(4.0, use.percentPerHour)
    }

    @Test
    fun `the stopped run keeps its last measurement for the summary`() {
        val machine = running(battery = 50)
        val budget = BatteryBudget()
        budget.follow(machine.state)
        budget.follow(machine.battery(hour, 45))

        val stopped = machine.feed(stop(hour + 1))
        val use = assertNotNull(budget.follow(stopped))

        assertEquals(5, use.usedPercent)
        assertEquals(1.hours, use.measured)
    }

    @Test
    fun `the baseline is the first recording state with a battery reading`() {
        val machine = machine()
        machine.feed(prepare(0), start(0), tick(60))
        val budget = BatteryBudget()

        assertNull(budget.follow(machine.state), "no reading yet")
        budget.follow(machine.battery(120, 95))
        val use = assertNotNull(budget.follow(machine.battery(120 + hour, 89)))

        assertEquals(95, use.startPercent)
        assertEquals(1.hours, use.measured)
    }

    @Test
    fun `the warm-up is not measured, only the run`() {
        val machine = machine()
        machine.feed(
            EngineInput.Resources(at(0), batteryPercent = 99),
            prepare(0),
            tick(300),
            EngineInput.Resources(at(300), batteryPercent = 97)
        )
        val budget = BatteryBudget()
        assertNull(budget.follow(machine.state))

        machine.feed(start(300))
        val use = assertNotNull(budget.follow(machine.state))

        assertEquals(97, use.startPercent)
        assertEquals(0.seconds, use.measured)
    }

    @Test
    fun `charging during the run gives no rate`() {
        val machine = running(battery = 60)
        val budget = BatteryBudget()
        budget.follow(machine.state)
        budget.follow(machine.battery(600, 58))

        val use = assertNotNull(budget.follow(machine.battery(hour, 61)))

        assertTrue(use.charged)
        assertNull(use.percentPerHour)
        assertNull(use.withinBudget)
    }

    @Test
    fun `a one percent rebound is a reading wobble, not charging`() {
        val machine = running(battery = 60)
        val budget = BatteryBudget()
        budget.follow(machine.state)
        budget.follow(machine.battery(600, 58))

        val use = assertNotNull(budget.follow(machine.battery(hour, 59)))

        assertFalse(use.charged)
        assertEquals(1.0, use.percentPerHour)
    }

    @Test
    fun `a new run measures from its own start`() {
        val machine = running(battery = 90)
        val budget = BatteryBudget()
        budget.follow(machine.state)
        budget.follow(machine.battery(hour, 84))
        budget.follow(machine.feed(stop(hour)))

        machine.feed(EngineInput.Reset)
        assertNull(budget.follow(machine.state), "idle after the reset")
        machine.feed(prepare(hour + 10), start(hour + 10))
        val use = assertNotNull(budget.follow(machine.state))

        assertEquals(84, use.startPercent)
        assertEquals(0, use.usedPercent)
    }

    @Test
    fun `the log line states the readings, the rate and the budget`() {
        val within = BatteryUse(92, 86, 1.hours + 12.seconds, charged = false)
        assertEquals(
            "battery 92% -> 86% in 1:00:12: 6.0 %/h (budget 8.0 %/h, within)",
            within.logLine()
        )
        assertEquals(
            "battery 92% -> 91% in 0:10:00: no rate before 0:15:00",
            BatteryUse(92, 91, 10.minutes, charged = false).logLine()
        )
        assertEquals(
            "battery 50% -> 70% in 1:00:00: charged during the run, no rate",
            BatteryUse(50, 70, 1.hours, charged = true).logLine()
        )
        assertEquals(
            "battery 90% -> 80% in 1:00:00: 10.0 %/h (budget 8.0 %/h, over)",
            BatteryUse(90, 80, 1.hours, charged = false).logLine()
        )
    }

    private fun running(battery: Int): RecordingStateMachine = machine().also {
        it.feed(
            EngineInput.Resources(at(0), batteryPercent = battery),
            prepare(0),
            start(0)
        )
    }

    /** A battery reading at [seconds], then the tick that moves the run clock there. */
    private fun RecordingStateMachine.battery(seconds: Int, percent: Int): RunState =
        feed(EngineInput.Resources(at(seconds), batteryPercent = percent), tick(seconds))
}
