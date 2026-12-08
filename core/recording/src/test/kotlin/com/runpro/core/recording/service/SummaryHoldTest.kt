package com.runpro.core.recording.service

import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.TestTime.at
import com.runpro.core.recording.feed
import com.runpro.core.recording.machine
import com.runpro.core.recording.prepare
import com.runpro.core.recording.start
import com.runpro.core.recording.stop
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** #213: the post-run summary stays until the runner leaves it, or for a bounded time. */
class SummaryHoldTest {
    private val limitSeconds = SummaryHold.DEFAULT_LIMIT.inWholeSeconds.toInt()

    @Test
    fun `the default limit is ten minutes`() {
        assertEquals(10.minutes, SummaryHold.DEFAULT_LIMIT)
    }

    @Test
    fun `a summary left alone is released once the limit is reached, not before`() {
        val hold = SummaryHold()

        (0 until limitSeconds).forEach { second ->
            assertFalse(hold.shouldRelease(RunPhase.STOPPED, at(second)), "second $second")
        }
        assertTrue(hold.shouldRelease(RunPhase.STOPPED, at(limitSeconds)))
    }

    @Test
    fun `the limit counts from the first tick after the stop`() {
        val hold = SummaryHold(limit = 2.minutes)

        assertFalse(hold.shouldRelease(RunPhase.RUNNING, at(0)))
        assertFalse(hold.shouldRelease(RunPhase.STOPPED, at(500)))
        assertFalse(hold.shouldRelease(RunPhase.STOPPED, at(619)))
        assertTrue(hold.shouldRelease(RunPhase.STOPPED, at(620)))
    }

    @Test
    fun `the release is asked once per stopped run`() {
        val hold = SummaryHold(limit = 1.minutes)
        hold.shouldRelease(RunPhase.STOPPED, at(0))

        assertTrue(hold.shouldRelease(RunPhase.STOPPED, at(60)))
        // The reset may not be processed yet: the next tick still sees the stopped run.
        assertFalse(hold.shouldRelease(RunPhase.STOPPED, at(61)))
        assertFalse(hold.shouldRelease(RunPhase.STOPPED, at(600)))
    }

    @Test
    fun `the next stopped run gets a full limit again`() {
        val hold = SummaryHold(limit = 1.minutes)
        hold.shouldRelease(RunPhase.STOPPED, at(0))
        assertTrue(hold.shouldRelease(RunPhase.STOPPED, at(60)))
        hold.shouldRelease(RunPhase.IDLE, at(61))
        hold.shouldRelease(RunPhase.RUNNING, at(70))

        assertFalse(hold.shouldRelease(RunPhase.STOPPED, at(100)))
        assertFalse(hold.shouldRelease(RunPhase.STOPPED, at(159)))
        assertTrue(hold.shouldRelease(RunPhase.STOPPED, at(160)))
    }

    @Test
    fun `R1 - no other phase is ever released, however long it lasts`() {
        val hold = SummaryHold(limit = 1.minutes)
        val phases = listOf(RunPhase.IDLE, RunPhase.PREPARING, RunPhase.RUNNING, RunPhase.PAUSED)

        (0..(4 * 3600) step 30).forEachIndexed { index, second ->
            val phase = phases[index % phases.size]
            assertFalse(hold.shouldRelease(phase, at(second)), "$phase at $second")
        }
    }

    @Test
    fun `the reset the service sends after the limit leaves a stopped run for Home`() {
        val machine = machine()
        machine.feed(prepare(0), start(0), stop(60))
        val run = machine.state.run
        assertEquals(RunPhase.STOPPED, machine.state.phase)

        machine.feed(EngineInput.Reset)

        assertEquals(RunPhase.IDLE, machine.state.phase)
        assertNull(machine.state.run)
        // A reset ends only the engine's view; the journal was closed at the stop (R3, RecordingServiceTest).
        assertTrue(run!!.events.isNotEmpty())
    }
}
