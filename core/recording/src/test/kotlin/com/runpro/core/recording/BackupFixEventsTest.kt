package com.runpro.core.recording

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.LocationSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

/**
 * #207: the fix changes of a backup location source that does not hold LOCATION are journaled (R1, R2) but
 * are not run sensor events: in the field 230 of the 269 FIT event messages were a backup's lost/acquired.
 */
class BackupFixEventsTest {
    @Test
    fun `a flapping backup location source is journaled but not exported`(@TempDir dir: Path) {
        val file = dir.resolve("run.journal")
        val hsAcquired = SensorEvent.GpsAcquired(TestTime.at(0.5), WATCH)
        val disconnected = SensorEvent.Disconnected(TestTime.at(10.5), STRAP, 8)
        val connected = SensorEvent.Connected(TestTime.at(12.5), STRAP)
        val flapping = listOf(
            SensorEvent.GpsAcquired(TestTime.at(2.5), FUSED),
            SensorEvent.GpsLost(TestTime.at(7.5), FUSED),
            SensorEvent.GpsAcquired(TestTime.at(20.5), FUSED),
            SensorEvent.GpsLost(TestTime.at(25.5), FUSED)
        )
        val live = RecordingSession(journal = JournalWriter.create(file))
        live.use { session ->
            session.handle(prepare(0))
            session.handle(start(0))
            session.handle(EngineInput.SensorReceived(hsAcquired))
            for (second in 1..30) {
                session.handle(hr(second, 140, STRAP))
                session.handle(location(second, WATCH))
                flapping.filter {
                    it.time > TestTime.at(second) && it.time < TestTime.at(second + 1)
                }
                    .forEach { session.handle(EngineInput.SensorReceived(it)) }
                if (second == 10) session.handle(EngineInput.SensorReceived(disconnected))
                if (second == 12) session.handle(EngineInput.SensorReceived(connected))
                session.handle(tick(second))
            }
            session.handle(stop(31))
        }
        // Only the strap's own disconnect is alerted, never the backup's fix.
        assertEquals(
            listOf(AlertKind.SENSOR_LOST, AlertKind.SENSOR_BACK),
            live.state.alerts.map { it.kind }
        )

        val contents = JournalReader.read(file)
        // The journal keeps every adapter report: recovery replays the gate exactly as before (R2).
        assertEquals(
            listOf(hsAcquired) + flapping.take(2) + listOf(disconnected, connected) +
                flapping.drop(2),
            contents.records.filterIsInstance<JournalRecord.Sensor>().map { it.event }
        )
        val recorded = RecordedRun.from(contents)
        assertEquals(listOf(hsAcquired, disconnected, connected), recorded.sensorEvents)
        assertEquals(live.state.totals, recorded.state.totals)
        assertEquals(live.state.run, recorded.state.run)
    }

    @Test
    fun `fix changes of the location source, its takeover and a regained fix are exported`(
        @TempDir dir: Path
    ) {
        val file = dir.resolve("run.journal")
        val backupAcquired = SensorEvent.GpsAcquired(TestTime.at(1.5), FUSED)
        val watchLost = SensorEvent.GpsLost(TestTime.at(6.5), WATCH)
        val fusedLost = SensorEvent.GpsLost(TestTime.at(11.5), FUSED)
        val watchAcquired = SensorEvent.GpsAcquired(TestTime.at(15.5), WATCH)
        val backupAgain = SensorEvent.GpsAcquired(TestTime.at(17.5), FUSED)
        RecordingSession(journal = JournalWriter.create(file)).use { session ->
            session.handle(prepare(0))
            session.handle(start(0))
            for (second in 1..20) {
                if (second <= 6 || second >= 16) session.handle(location(second, WATCH))
                if (second <= 11) session.handle(location(second, FUSED))
                when (second) {
                    1 -> backupAcquired
                    6 -> watchLost
                    11 -> fusedLost
                    15 -> watchAcquired
                    17 -> backupAgain
                    else -> null
                }?.let { session.handle(EngineInput.SensorReceived(it)) }
                session.handle(tick(second))
            }
            session.handle(stop(21))
            // Fused location held LOCATION between the two switches.
            assertEquals(
                listOf(WATCH, FUSED, WATCH),
                session.state.run!!.events.filterIsInstance<RunEvent.SourceSwitched>()
                    .filter { it.metric == Metric.LOCATION }.map { it.to }
            )
        }

        // The watch loses its fix (its switch to fused location is journaled first), fused location loses
        // the fix it holds, and the watch regains a fix while nobody has one. The backup's fixes while the
        // watch holds LOCATION with a fix stay out.
        assertEquals(
            listOf(watchLost, fusedLost, watchAcquired),
            RecordedRun.from(JournalReader.read(file)).sensorEvents
        )
    }

    @Test
    fun `a recovered run does not alert for the backup's lost fix`(@TempDir dir: Path) {
        val file = dir.resolve("run.journal")
        val inputs = listOf(
            prepare(0),
            start(0),
            location(1, WATCH),
            EngineInput.SensorReceived(SensorEvent.GpsAcquired(TestTime.at(1.5), FUSED)),
            location(2, WATCH),
            EngineInput.SensorReceived(SensorEvent.GpsLost(TestTime.at(2.5), FUSED))
        )
        val live = machine()
        inputs.forEach(live::handle)
        RecordingSession(journal = JournalWriter.create(file)).use { session ->
            inputs.forEach(session::handle)
        }

        // The watch kept LOCATION with a fix: the live run never counted the backup's loss.
        JournalRecovery.restore(file, RecoveryMode.RESUME_SAME_BOOT).use { recovered ->
            recovered.handle(location(4, WATCH))
            live.handle(location(4, WATCH))
            assertEquals(emptyList(), live.state.alerts)
            assertEquals(live.state.alerts, recovered.state.alerts)
        }
    }

    private fun location(seconds: Int, source: SourceId) =
        EngineInput.SampleReceived(LocationSample(TestTime.at(seconds), source, 42.0, 12.0))

    private companion object {
        val FUSED = SourceId.FUSED_LOCATION
    }
}
