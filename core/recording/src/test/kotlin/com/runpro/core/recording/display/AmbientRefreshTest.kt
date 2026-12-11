package com.runpro.core.recording.display

import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.RunState
import com.runpro.core.recording.TestTime.at
import com.runpro.core.recording.dist
import com.runpro.core.recording.feed
import com.runpro.core.recording.hr
import com.runpro.core.recording.lap
import com.runpro.core.recording.pause
import com.runpro.core.recording.runningMachine
import com.runpro.core.recording.stop
import com.runpro.core.recording.tick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class AmbientRefreshTest {
    private val machine: RecordingStateMachine = runningMachine()

    @Test
    fun `the ambient screen redraws at most every fifteen seconds`() {
        // #252: 4 redraws a minute instead of 6, still a timely HR and distance for the < 8 %/h budget (ADR 0022).
        assertEquals(15.seconds, AmbientRefresh.DEFAULT_INTERVAL)
        val refresh = AmbientRefresh()
        assertTrue(refresh.shouldRedraw(machine.at(0), nanos(0)), "the first state is drawn")

        val redrawn = (1..45).filter { second ->
            refresh.shouldRedraw(machine.at(second), nanos(second))
        }

        assertEquals(listOf(15, 30, 45), redrawn)
    }

    @Test
    fun `a once a second run state gives four redraws in a minute, not sixty`() {
        val refresh = AmbientRefresh()
        var redraws = 0
        (0..59).forEach { second ->
            machine.feed(hr(second, 150), dist(second, second * 3.0))
            if (refresh.shouldRedraw(machine.at(second), nanos(second))) redraws++
        }

        assertEquals(4, redraws) // 0, 15, 30 and 45 s
    }

    @Test
    fun `a phase change redraws at once`() {
        val refresh = AmbientRefresh()
        refresh.shouldRedraw(machine.at(0), nanos(0))

        machine.feed(pause(3))

        assertTrue(refresh.shouldRedraw(machine.state, nanos(3)))
        assertEquals(RunPhase.PAUSED, machine.state.phase)
        assertFalse(refresh.shouldRedraw(machine.at(4), nanos(4)))
    }

    @Test
    fun `a new lap redraws at once`() {
        val refresh = AmbientRefresh()
        refresh.shouldRedraw(machine.at(0), nanos(0))

        machine.feed(lap(2))

        assertTrue(refresh.shouldRedraw(machine.state, nanos(2)))
    }

    @Test
    fun `a stop or a journal failure redraws at once`() {
        val refresh = AmbientRefresh()
        refresh.shouldRedraw(machine.at(0), nanos(0))

        assertTrue(refresh.shouldRedraw(machine.feed(stop(1)), nanos(1)))
        assertTrue(refresh.shouldRedraw(machine.state.copy(journalFailed = true), nanos(2)))
    }

    @Test
    fun `a resource warning redraws at once`() {
        val refresh = AmbientRefresh()
        refresh.shouldRedraw(machine.at(0), nanos(0))

        machine.feed(EngineInput.Resources(at(1), batteryPercent = 15))

        assertTrue(refresh.shouldRedraw(machine.state, nanos(1)))
    }

    @Test
    fun `the system's ambient update redraws and restarts the interval`() {
        val refresh = AmbientRefresh()
        refresh.shouldRedraw(machine.at(0), nanos(0))

        refresh.redrawn(machine.at(7), nanos(7))

        assertFalse(refresh.shouldRedraw(machine.at(15), nanos(15)))
        assertTrue(refresh.shouldRedraw(machine.at(22), nanos(22)))
    }

    @Test
    fun `after a reset the next state is drawn at once`() {
        val refresh = AmbientRefresh()
        refresh.shouldRedraw(machine.at(0), nanos(0))

        refresh.reset()

        assertTrue(refresh.shouldRedraw(machine.at(1), nanos(1)))
    }

    @Test
    fun `a warm-up, a run or its summary stays on screen in ambient`() {
        assertTrue(AmbientRefresh.staysInAmbient(RunPhase.PREPARING))
        assertTrue(AmbientRefresh.staysInAmbient(RunPhase.RUNNING))
        assertTrue(AmbientRefresh.staysInAmbient(RunPhase.PAUSED))
        // #213: the stopped run is the summary the runner has not left yet; the watch face would lose it.
        assertTrue(AmbientRefresh.staysInAmbient(RunPhase.STOPPED))
        assertFalse(AmbientRefresh.staysInAmbient(RunPhase.IDLE))
    }

    private fun RecordingStateMachine.at(second: Int): RunState = feed(tick(second))

    private fun nanos(second: Int): Long = at(second).elapsedRealtimeNanos
}
