package com.runpro.core.fit

import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Cadence
import com.runpro.core.model.CadenceSample
import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorLossReason
import com.runpro.core.model.Speed
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.StopReason
import com.runpro.core.model.SwitchReason
import com.runpro.core.recording.RecordedRun
import com.runpro.tools.replay.Trace
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class RecordCarryTest {
    @Test
    fun `jittered one Hz samples fill every existing second and verify`(@TempDir dir: Path) {
        val trace = Trace.read(
            Path.of(
                System.getProperty("runpro.traces"),
                "2026-12-15-fit-heart-rate-jitter.jsonl.gz"
            )
        )
        val journal = dir.resolve("jitter.journal")
        recordJournal(trace, listOf(stop(10.0)), journal)
        val before = Files.readAllBytes(journal)
        val run = RecordedRun.from(JournalReader.read(journal))
        val fit = FitDecoder.decode(
            Files.readAllBytes(FitExporter.export(journal, dir.resolve("jitter.fit")).fit)
        )

        assertEquals(10, fit.records.size)
        assertEquals(
            listOf(141, 141, 143, 143, 145, 145, 147, 147, 149, 149),
            fit.records.map { it.heartRateBpm }
        )
        assertEquals(
            listOf(171.0, 171.0, 173.0, 173.0, 175.0, 175.0, 177.0, 177.0, 179.0, 179.0),
            fit.records.map { it.cadenceStepsPerMinute }
        )
        assertTrue(ExportVerifier.verify(run, fit).isVerified)
        assertContentEquals(before, Files.readAllBytes(journal))
        val missing = fit.copy(
            records = fit.records.mapIndexed { i, record ->
                if (i == 1) record.copy(heartRateBpm = null) else record
            }
        )
        assertFalse(ExportVerifier.verify(run, missing).isVerified)
    }

    @Test
    fun `two second freshness is inclusive and a three second gap stays empty`(@TempDir dir: Path) {
        val fit = export(
            dir,
            listOf(hr(0.1), cadence(0.1)) +
                listOf(1.1, 2.1, 3.1, 4.1).map(::speed)
        )
        assertEquals(listOf(140, 140, 140, null, null), fit.records.map { it.heartRateBpm })
        assertEquals(
            listOf(172.0, 172.0, 172.0, null, null),
            fit.records.map { it.cadenceStepsPerMinute }
        )
    }

    @Test
    fun `freshness uses exact sample time rather than rounded seconds`(@TempDir dir: Path) {
        val fit = export(dir, listOf(hr(0.1), cadence(0.1), speed(2.101)))
        assertNull(fit.records.last().heartRateBpm)
        assertNull(fit.records.last().cadenceStepsPerMinute)
        val invented = fit.copy(records = fit.records.map { it.copy(heartRateBpm = 140) })
        val run = RecordedRun.from(JournalReader.read(dir.resolve("run.journal")))
        assertFalse(ExportVerifier.verify(run, invented).isVerified)
    }

    @Test
    fun `a short pause prevents carry after resume until new samples arrive`(@TempDir dir: Path) {
        val fit = export(
            dir,
            listOf(hr(0.1), cadence(0.1), speed(1.5), hr(2.1), cadence(2.1), speed(3.1)),
            listOf(RunEvent.Paused(at(0.8)), RunEvent.Resumed(at(1.2)))
        )
        assertEquals(listOf(140, null, 140, 140), fit.records.map { it.heartRateBpm })
        assertEquals(
            listOf(172.0, null, 172.0, 172.0),
            fit.records.map { it.cadenceStepsPerMinute }
        )
    }

    @Test
    fun `sensor lost clears only values from that source even within the previous second`(
        @TempDir dir: Path
    ) {
        val fit = export(
            dir,
            listOf(hr(0.1), cadence(0.1), speed(1.1)),
            listOf(RunEvent.SensorLost(at(0.8), STRAP, SensorLossReason.NO_DATA))
        )
        assertNull(fit.records.last().heartRateBpm)
        assertEquals(172.0, fit.records.last().cadenceStepsPerMinute)
    }

    @Test
    fun `sensor loss after a sample in the same millisecond still clears its hold`(
        @TempDir dir: Path
    ) {
        val fit = export(
            dir,
            listOf(hr(0.1001), cadence(0.1001), speed(1.1)),
            listOf(RunEvent.SensorLost(at(0.1009), STRAP, SensorLossReason.DISCONNECTED))
        )
        assertNull(fit.records.last().heartRateBpm)
        assertEquals(172.0, fit.records.last().cadenceStepsPerMinute)
    }

    @Test
    fun `source switches clear only that metric even when the new source has no sample`(
        @TempDir dir: Path
    ) {
        for (metric in listOf(Metric.HEART_RATE, Metric.CADENCE)) {
            val fit = export(
                Files.createDirectory(dir.resolve(metric.name)),
                listOf(hr(0.1), cadence(0.1), speed(1.1)),
                listOf(
                    RunEvent.SourceSwitched(
                        at(0.8),
                        metric,
                        if (metric == Metric.HEART_RATE) STRAP else FOOTPOD,
                        WATCH,
                        SwitchReason.USER
                    )
                )
            )
            assertEquals(
                if (metric == Metric.HEART_RATE) null else 140,
                fit.records.last().heartRateBpm
            )
            assertEquals(
                if (metric == Metric.CADENCE) null else 172.0,
                fit.records.last().cadenceStepsPerMinute
            )
        }
    }

    @Test
    fun `new source readings replace the hold and unrelated events do not clear it`(
        @TempDir dir: Path
    ) {
        val fit = export(
            dir,
            listOf(
                hr(0.1),
                cadence(0.1),
                HeartRateSample(at(1.1), WATCH, HeartRate(130)),
                speed(2.1)
            ),
            listOf(
                RunEvent.SourceSwitched(
                    at(1.1),
                    Metric.HEART_RATE,
                    STRAP,
                    WATCH,
                    SwitchReason.USER
                ),
                RunEvent.SensorLost(at(1.2), STRAP, SensorLossReason.DISCONNECTED)
            )
        )
        assertEquals(listOf(140, 130, 130), fit.records.map { it.heartRateBpm })
        assertEquals(172.0, fit.records.last().cadenceStepsPerMinute)
    }

    @Test
    fun `invalid heart rate cannot resurrect an earlier valid value`(@TempDir dir: Path) {
        for (bpm in listOf(0, 255, 300)) {
            val run = journalRun(
                Files.createDirectory(dir.resolve("bpm-$bpm")),
                listOf(hr(0.1), hr(1.1, bpm), speed(2.1))
            )
            assertNull(recordContents(run).last().heartRateBpm)
        }
    }

    @Test
    fun `carry does not create records in seconds without any samples`(@TempDir dir: Path) {
        val fit = export(dir, listOf(hr(0.1), cadence(0.1), speed(4.1)))
        assertEquals(2, fit.records.size)
        assertNull(fit.records.last().heartRateBpm)
    }

    @Test
    fun `carry follows monotonic time through a wall clock jump without backfilling`(
        @TempDir dir: Path
    ) {
        val fit = export(
            dir,
            listOf(
                speed(0.1),
                hr(1.1),
                cadence(1.1),
                SpeedSample(at(2.1, wallJumpMillis = 3_600_000), WATCH, Speed(3.0))
            )
        )
        assertEquals(listOf(null, 140, 140), fit.records.map { it.heartRateBpm })
        assertEquals(listOf(null, 172.0, 172.0), fit.records.map { it.cadenceStepsPerMinute })
        assertEquals(
            listOf(0L, 1000L, 2000L),
            fit.records.map {
                it.timeMillis!! -
                    ORIGIN_WALL_MILLIS
            }
        )
    }

    @Test
    fun `late sensor batches seed holds by measurement time`(@TempDir dir: Path) {
        val journal = dir.resolve("batched.journal")
        JournalWriter.create(journal).use { writer ->
            writer.append(JournalRecord.RunStarted(RunId("batched"), at(0.0)))
            writer.append(JournalRecord.Samples(listOf(speed(0.5), speed(1.5), speed(2.5))))
            writer.append(JournalRecord.Samples(listOf(hr(0.1), hr(0.99, 145))))
            writer.append(JournalRecord.Samples(listOf(cadence(0.1), cadence(0.99))))
            writer.append(JournalRecord.Event(RunEvent.Stopped(at(3.0), StopReason.USER)))
        }
        val run = RecordedRun.from(JournalReader.read(journal))
        val fit = FitDecoder.decode(FitEncoder.encode(run))
        assertEquals(listOf(145, 145, 145), fit.records.map { it.heartRateBpm })
        assertEquals(listOf(172.0, 172.0, 172.0), fit.records.map { it.cadenceStepsPerMinute })
        assertTrue(ExportVerifier.verify(run, fit).isVerified)
    }

    private fun export(
        dir: Path,
        samples: List<Sample>,
        events: List<RunEvent> = emptyList()
    ): FitActivity {
        val run = journalRun(dir, samples, events)
        val fit = FitDecoder.decode(FitEncoder.encode(run))
        val verification = ExportVerifier.verify(run, fit)
        assertTrue(verification.isVerified, verification.problems.toString())
        return fit
    }

    private fun journalRun(
        dir: Path,
        samples: List<Sample>,
        events: List<RunEvent> = emptyList()
    ): RecordedRun {
        val journal = dir.resolve("run.journal")
        val inputs = samples.map { it.time to JournalRecord.Samples(listOf(it)) } +
            events.map { it.time to JournalRecord.Event(it) }
        JournalWriter.create(journal).use { writer ->
            writer.append(JournalRecord.RunStarted(RunId("carry"), at(0.0)))
            // Decisions precede samples at the same timestamp, as in an engine-written journal.
            inputs.sortedWith(compareBy({ it.first }, { it.second is JournalRecord.Samples }))
                .forEach { writer.append(it.second) }
            writer.append(JournalRecord.Event(RunEvent.Stopped(at(5.0), StopReason.USER)))
        }
        return RecordedRun.from(JournalReader.read(journal))
    }

    private fun hr(seconds: Double, bpm: Int = 140) =
        HeartRateSample(at(seconds), STRAP, HeartRate(bpm))
    private fun cadence(seconds: Double) = CadenceSample(at(seconds), FOOTPOD, Cadence(172.0))
    private fun speed(seconds: Double) = SpeedSample(at(seconds), WATCH, Speed(3.0))
}
