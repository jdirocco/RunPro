package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.SourcePriorities
import com.runpro.core.model.SwitchReason
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.TestTime.at
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class SourcePrioritiesRecordingTest {
    private val fused = SourceId.FUSED_LOCATION

    @Test
    fun `watch-first heart rate prefers wrist over strap and falls back on staleness`() {
        val m = machine()
        val settings = WorkoutSettings(
            runSettings = RunSettings(
                sourcePriorities = SourcePriorities(heartRate = SourcePreference.WATCH_FIRST)
            )
        )
        m.feed(
            EngineInput.ConfigureWorkout(settings),
            prepare(0),
            start(0),
            hr(0, 155, STRAP),
            hr(1, 138, WATCH)
        )
        assertEquals(WATCH, m.state.activeSources[Metric.HEART_RATE])
        assertEquals(HeartRate(138), m.state.current.heartRate)

        // Wrist goes silent for 5 s while strap keeps reporting -> fallback to strap (R4/R5).
        m.feed(hr(5, 158, STRAP), tick(6))
        assertEquals(STRAP, m.state.activeSources[Metric.HEART_RATE])
        assertEquals(RunPhase.RUNNING, m.state.phase)

        // Fresh wrist reading reclaims HR.
        m.feed(hr(7, 141, WATCH))
        assertEquals(WATCH, m.state.activeSources[Metric.HEART_RATE])
        assertEquals(HeartRate(141), m.state.current.heartRate)

        val switches = m.state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
            .filter { it.metric == Metric.HEART_RATE }
        assertEquals(
            listOf(null to STRAP, STRAP to WATCH, WATCH to STRAP, STRAP to WATCH),
            switches.map { it.from to it.to }
        )
        assertEquals(SwitchReason.STALE, switches[2].reason)
        assertEquals(SwitchReason.HIGHER_PRIORITY, switches[3].reason)
    }

    @Test
    fun `GPS-first distance keeps footpod cadence and falls back to footpod on GPS loss`() {
        val m = machine()
        val settings = WorkoutSettings(
            runSettings = RunSettings(
                sourcePriorities = SourcePriorities(
                    cadence = SourcePreference.EXTERNAL_FIRST,
                    distance = SourcePreference.WATCH_FIRST,
                    speed = SourcePreference.EXTERNAL_FIRST
                )
            )
        )
        m.feed(
            EngineInput.ConfigureWorkout(settings),
            prepare(0),
            start(0),
            dist(0, 100.0, WATCH),
            dist(0, 500.0, FOOTPOD),
            dist(1, 103.5, WATCH),
            dist(1, 505.0, FOOTPOD),
            cad(1, 165.0, WATCH),
            cad(1, 178.0, FOOTPOD),
            speed(1, 3.0, WATCH),
            speed(1, 3.4, FOOTPOD)
        )
        assertEquals(WATCH, m.state.activeSources[Metric.DISTANCE])
        assertEquals(FOOTPOD, m.state.activeSources[Metric.CADENCE])
        assertEquals(FOOTPOD, m.state.activeSources[Metric.SPEED])
        assertEquals(3.5, m.state.totals.distance.meters, 1e-9)

        // Watch GPS drops while fused location is fresh: fused ranks ahead of footpod under WATCH_FIRST.
        // Distance continues from fused's own reading at 2 s (ADR 0022): 3.5 + 8 m; 1-2 s has no reading.
        m.feed(
            dist(2, 200.0, fused),
            EngineInput.SensorReceived(SensorEvent.GpsLost(at(2), WATCH)),
            dist(3, 204.0, fused),
            dist(4, 208.0, fused)
        )
        assertEquals(fused, m.state.activeSources[Metric.DISTANCE])
        assertEquals(11.5, m.state.totals.distance.meters, 1e-9)

        // Fused also loses GPS -> falls back to footpod without double counting: from its anchor (505 m at
        // 1 s) only the share after fused's last counted step (4 s) counts, 13 m x 2/5 = 5.2 m, then 3 m.
        m.feed(
            dist(5, 515.0, FOOTPOD),
            EngineInput.SensorReceived(SensorEvent.GpsLost(at(5), fused)),
            dist(6, 518.0, FOOTPOD),
            dist(7, 521.0, FOOTPOD)
        )
        assertEquals(FOOTPOD, m.state.activeSources[Metric.DISTANCE])
        assertEquals(19.7, m.state.totals.distance.meters, 1e-9)
        assertEquals(RunPhase.RUNNING, m.state.phase)
    }

    @Test
    fun `source priorities cannot change mid-run`() {
        val m = machine()
        val watchFirst = WorkoutSettings(
            runSettings = RunSettings(
                sourcePriorities = SourcePriorities(heartRate = SourcePreference.WATCH_FIRST)
            )
        )
        m.feed(EngineInput.ConfigureWorkout(watchFirst), prepare(0), start(0), hr(0, 130, WATCH))
        assertFalse(m.handle(EngineInput.ConfigureWorkout(WorkoutSettings())))
        m.feed(hr(1, 160, STRAP))
        assertEquals(WATCH, m.state.activeSources[Metric.HEART_RATE])
    }

    @Test
    fun `same-boot journal recovery preserves configured source priorities`(@TempDir dir: Path) {
        val file = dir.resolve("priorities.journal")
        val settings = WorkoutSettings(
            runSettings = RunSettings(
                sourcePriorities = SourcePriorities(
                    heartRate = SourcePreference.WATCH_FIRST,
                    distance = SourcePreference.WATCH_FIRST
                )
            )
        )
        val session = RecordingSession(
            journal = JournalWriter.create(file),
            runIds = { RunId("priorities-run") }
        )
        listOf(
            EngineInput.ConfigureWorkout(settings),
            prepare(0),
            start(0),
            hr(0, 140, WATCH),
            dist(0, 0.0, WATCH),
            dist(1, 4.0, WATCH)
        ).forEach(session::handle)
        session.close()

        JournalRecovery.restore(file, RecoveryMode.RESUME_SAME_BOOT).use { restored ->
            assertEquals(settings, restored.state.workoutSettings)
            // After crash recovery, fresh strap and footpod samples must still yield to watch sources.
            restored.handle(hr(2, 165, STRAP))
            restored.handle(hr(2, 142, WATCH))
            restored.handle(dist(2, 900.0, FOOTPOD))
            restored.handle(dist(2, 8.0, WATCH))
            assertEquals(WATCH, restored.state.activeSources[Metric.HEART_RATE])
            assertEquals(WATCH, restored.state.activeSources[Metric.DISTANCE])
            restored.handle(stop(3))
            assertTrue(restored.state.journalSaved)
            assertEquals(8.0, restored.state.totals.distance.meters, 1e-9)
            assertEquals(
                restored.state.totals,
                RecordedRun.from(JournalReader.read(file)).state.totals
            )
        }
    }

    @Test
    fun `explicit config priorities override user preference while preserving timeouts`() {
        val custom = SourcePolicy(
            mapOf(
                Metric.HEART_RATE to MetricSourcePolicy(listOf(STRAP, WATCH)),
                Metric.DISTANCE to MetricSourcePolicy()
            )
        )
        val merged = custom.withPriorities(
            SourcePriorities(
                heartRate = SourcePreference.WATCH_FIRST,
                distance = SourcePreference.WATCH_FIRST
            )
        )
        assertEquals(listOf(STRAP, WATCH), merged.forMetric(Metric.HEART_RATE).priorities)
        assertEquals(
            listOf(SourceId.HEALTH_SERVICES, SourceId.FUSED_LOCATION),
            merged.forMetric(Metric.DISTANCE).priorities
        )
    }
}
