package com.runpro.core.recording

import com.runpro.core.model.HeartRate
import com.runpro.core.model.RunId
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.asCoroutineDispatcher

/** #271: sample-only batches publish only significant changes; the tick publishes the live values. */
class StatePublicationTest {
    private val executor = Executors.newSingleThreadExecutor()
    private val published = mutableListOf<RunState>()

    @AfterTest
    fun tearDown() {
        executor.shutdownNow()
    }

    private fun engine(coalesce: Boolean) = RecordingEngine(
        dispatcher = executor.asCoroutineDispatcher(),
        runIds = { RunId("run-1") },
        onProcessed = { published += it },
        coalesceSamples = coalesce
    )

    /** Submits [input] as its own batch and waits until the engine thread has processed it. */
    private fun RecordingEngine.step(input: EngineInput) {
        submit(input)
        executor.submit {}.get(5, TimeUnit.SECONDS)
        executor.submit {}.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun `samples between ticks are not published until the tick`() {
        val engine = engine(coalesce = true)
        engine.step(prepare(0))
        engine.step(start(0))
        // The first sample of each source makes it active: a significant change, published at once.
        engine.step(hr(0.1, 139))
        engine.step(dist(0.1, 0.0))
        val primed = published.size

        engine.step(hr(0.2, 140))
        engine.step(hr(0.5, 141))
        engine.step(dist(0.7, 2.0))
        assertEquals(primed, published.size)

        engine.step(tick(1))
        assertEquals(primed + 1, published.size)
        assertEquals(HeartRate(141), published.last().current.heartRate)
        assertEquals(published.last(), engine.state.value)
        engine.close()
    }

    @Test
    fun `a value that returns with a late batch is published at once (#302)`() {
        val engine = engine(coalesce = true)
        engine.step(prepare(0))
        engine.step(start(0))
        engine.step(speed(0, 3.0))
        engine.step(tick(10))
        assertEquals(null, published.last().current.speed)
        val before = published.size

        engine.step(speed(10, 3.0))

        assertEquals(before + 1, published.size)
        assertEquals(3.0, published.last().current.speed?.metersPerSecond)
        engine.close()
    }

    @Test
    fun `a lap reached by a sample is published at once`() {
        val engine = engine(coalesce = true)
        engine.step(prepare(0))
        engine.step(start(0))
        engine.step(dist(1, 0.0))
        engine.step(dist(100, 500.0))
        val before = published.size

        engine.step(dist(200, 1_001.0))

        assertEquals(before + 1, published.size)
        assertEquals(2, published.last().laps.size)
        engine.close()
    }

    @Test
    fun `commands and phase changes are always published`() {
        val engine = engine(coalesce = true)
        engine.step(prepare(0))
        engine.step(start(0))
        engine.step(hr(1, 140))
        val before = published.size

        engine.step(pause(2))
        engine.step(resume(3))
        engine.step(stop(4))

        assertEquals(before + 3, published.size)
        assertEquals(RunPhase.STOPPED, engine.state.value.phase)
        engine.close()
    }

    @Test
    fun `without coalescing every batch is published`() {
        val engine = engine(coalesce = false)
        engine.step(prepare(0))
        engine.step(start(0))
        val before = published.size

        engine.step(hr(0.2, 140))
        engine.step(hr(0.5, 141))

        assertEquals(before + 2, published.size)
        engine.close()
    }

    @Test
    fun `the published states end where the uncoalesced engine ends`() {
        val trace = SyntheticTraces.easyThirtyMinutes()
        val coalesced = engine(coalesce = true)
        trace.forEach { coalesced.step(it) }
        val plain = RecordingEngine(
            dispatcher = executor.asCoroutineDispatcher(),
            runIds = { RunId("run-1") }
        )
        trace.forEach { plain.step(it) }

        assertEquals(plain.state.value, coalesced.state.value)
        assertTrue(published.size < trace.size / 2, "published ${published.size} of ${trace.size}")
        coalesced.close()
        plain.close()
    }

    @Test
    fun `the rule ignores a repeated sample-only state and publishes a new one`() {
        val rule = StatePublication()
        val idle = RunState()

        assertTrue(rule.shouldPublish(samplesOnly = true, idle))
        assertFalse(rule.shouldPublish(samplesOnly = true, idle))
        assertTrue(rule.shouldPublish(samplesOnly = false, idle))
        assertTrue(rule.shouldPublish(samplesOnly = true, idle.copy(phase = RunPhase.PREPARING)))
    }
}
