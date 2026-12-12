package com.runpro.core.recording

import com.runpro.core.model.RunId
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir

class EngineRecoveryTest {
    @Test
    fun `restore uses the worker and keeps the flow and input order`(@TempDir directory: Path) =
        runBlocking {
            val id = RunId.random()
            RecordingSession.create(directory, runId = id).use {
                it.handle(prepare(0))
                it.handle(start(0))
                it.handle(pause(10))
            }
            val file = directory.resolve("$id.journal")
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val caller = Thread.currentThread().threadId()
            val engine = RecordingEngine()
            val state = engine.state
            try {
                assertTrue(
                    engine.restore {
                        assertTrue(Thread.currentThread().threadId() != caller)
                        entered.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                        JournalRecovery.restore(file, RecoveryMode.RESUME_SAME_BOOT)
                    }
                )
                assertTrue(entered.await(10, TimeUnit.SECONDS))
                assertEquals(RunPhase.IDLE, state.value.phase)
                assertTrue(engine.submit(resume(20)))
                assertTrue(engine.submit(stop(25)))
                release.countDown()
                withTimeout(10.seconds) { state.first { it.phase == RunPhase.STOPPED } }
                assertEquals(id, state.value.run!!.id)
                assertEquals(15.seconds, state.value.totals.timer)
                assertTrue(state.value.journalSaved)
            } finally {
                release.countDown()
                engine.close()
            }
        }

    @Test
    fun `restore never replaces a running or stopped run`() = runBlocking {
        val engine = RecordingEngine()
        try {
            engine.submit(prepare(0))
            engine.submit(start(0))
            withTimeout(10.seconds) { engine.state.first { it.phase == RunPhase.RUNNING } }
            var called = false
            engine.restore {
                called = true
                RecordingSession()
            }
            engine.submit(stop(5))
            withTimeout(10.seconds) { engine.state.first { it.phase == RunPhase.STOPPED } }
            assertFalse(called)
            assertEquals(5.seconds, engine.state.value.totals.timer)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `a cancelled restore returning null keeps the engine idle and ready for a new run`() =
        runBlocking {
            val engine = RecordingEngine()
            try {
                assertTrue(engine.restore { null })
                assertTrue(engine.submit(prepare(0)))
                assertTrue(engine.submit(start(0)))
                withTimeout(10.seconds) { engine.state.first { it.phase == RunPhase.RUNNING } }
                assertTrue(engine.submit(stop(5)))
                withTimeout(10.seconds) { engine.state.first { it.phase == RunPhase.STOPPED } }
                assertEquals(5.seconds, engine.state.value.totals.timer)
            } finally {
                engine.close()
            }
        }
}
