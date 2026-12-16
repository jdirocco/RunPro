package com.runpro.core.fit

import com.garmin.fit.BufferEncoder
import com.garmin.fit.Decode
import com.garmin.fit.Fit
import com.garmin.fit.LapMesg
import com.garmin.fit.MesgNum
import com.garmin.fit.SessionMesg
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.Speed
import com.runpro.core.model.SpeedSample
import com.runpro.core.model.StopReason
import com.runpro.core.recording.EngineConfig
import com.runpro.core.recording.RecordedRun
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class HeartRateSummaryTest {
    @Test
    fun `254 bpm summaries round trip unchanged`(@TempDir dir: Path) {
        checkConstant(dir, 254, 254)
    }

    @Test
    fun `255 bpm summaries are omitted rather than encoded as the invalid sentinel`(
        @TempDir dir: Path
    ) {
        checkConstant(dir, 255, null)
    }

    @Test
    fun `300 bpm summaries are omitted rather than wrapped to 44`(@TempDir dir: Path) {
        checkConstant(dir, 300, null)
    }

    @Test
    fun `unrepresentable maximum does not discard a representable average`(@TempDir dir: Path) {
        for (bpm in listOf(255, 300)) {
            val journal = journal(dir.resolve("mixed-$bpm.journal"), 140, bpm)
            val run = RecordedRun.from(JournalReader.read(journal))
            val fit = FitDecoder.decode(FitEncoder.encode(run))
            val average = assertNotNull(run.state.totals.averageHeartRate).bpm
            assertTrue(average in 140..254)
            assertEquals(bpm, run.state.totals.maxHeartRate?.bpm)
            for (totals in fit.laps + assertNotNull(fit.session)) {
                assertEquals(average, totals.averageHeartRateBpm)
                assertEquals(null, totals.maxHeartRateBpm)
            }
            assertEquals(listOf(140, null, null), fit.records.map { it.heartRateBpm })
            val result = ExportVerifier.verify(run, fit)
            assertTrue(result.isVerified, result.problems.toString())
        }
    }

    @Test
    fun `missing clamped or wrapped summaries fail export and retain journal bytes`(
        @TempDir dir: Path
    ) {
        for (bpm in listOf(254, 255, 300)) {
            val journal = journal(dir.resolve("tamper-$bpm.journal"), bpm, bpm)
            val before = Files.readAllBytes(journal)
            for (message in listOf(MesgNum.LAP, MesgNum.SESSION)) {
                for (field in heartRateFields(message)) {
                    val target = dir.resolve("tamper-$bpm-$message-$field.fit")
                    val failure = assertFailsWith<ExportVerificationException> {
                        FitExporter.export(journal, target, EngineConfig()) { run ->
                            val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0)
                            Decode().read(ByteArrayInputStream(FitEncoder.encode(run))) { mesg ->
                                if (mesg.num == message) {
                                    when (bpm) {
                                        254 -> mesg.removeField(mesg.getField(field))
                                        255 -> mesg.setFieldValue(field, 254)
                                        300 -> mesg.setFieldValue(field, 44)
                                    }
                                }
                                encoder.write(mesg)
                            }
                            encoder.close()
                        }
                    }
                    assertTrue(failure.problems.any { it.contains("heart rate") })
                    assertFalse(Files.exists(target))
                    assertFalse(Files.exists(target.resolveSibling("${target.fileName}.tmp")))
                    assertContentEquals(before, Files.readAllBytes(journal))
                }
            }
        }
    }

    private fun checkConstant(dir: Path, bpm: Int, expected: Int?) {
        val journal = journal(dir.resolve("run.journal"), bpm, bpm)
        val before = Files.readAllBytes(journal)
        val run = RecordedRun.from(JournalReader.read(journal))
        assertEquals(bpm, run.state.totals.averageHeartRate?.bpm)
        assertEquals(bpm, run.state.totals.maxHeartRate?.bpm)
        val fit = FitDecoder.decode(FitEncoder.encode(run))
        if (expected == null) {
            Decode().read(ByteArrayInputStream(FitEncoder.encode(run))) { mesg ->
                if (mesg.num == MesgNum.LAP || mesg.num == MesgNum.SESSION) {
                    heartRateFields(mesg.num).forEach { assertNull(mesg.getField(it)) }
                }
            }
        }
        for (totals in fit.laps + assertNotNull(fit.session)) {
            assertEquals(expected, totals.averageHeartRateBpm)
            assertEquals(expected, totals.maxHeartRateBpm)
        }
        val result = ExportVerifier.verify(run, fit)
        assertTrue(result.isVerified, result.problems.toString())
        val export = FitExporter.export(journal, dir.resolve("run.fit"))
        assertEquals(fit, FitDecoder.decode(Files.readAllBytes(export.fit)))
        assertTrue(FitExporter.isUnchanged(export))
        assertContentEquals(before, Files.readAllBytes(journal))
    }

    private fun heartRateFields(message: Int): List<Int> = if (message == MesgNum.LAP) {
        listOf(LapMesg.AvgHeartRateFieldNum, LapMesg.MaxHeartRateFieldNum)
    } else {
        listOf(SessionMesg.AvgHeartRateFieldNum, SessionMesg.MaxHeartRateFieldNum)
    }

    private fun journal(path: Path, first: Int, second: Int): Path {
        JournalWriter.create(path).use { writer ->
            writer.append(JournalRecord.RunStarted(RunId("hr-summary"), at(0.0)))
            writer.append(
                JournalRecord.Samples(
                    listOf(
                        HeartRateSample(at(0.1), STRAP, HeartRate(first)),
                        HeartRateSample(at(1.1), STRAP, HeartRate(second)),
                        SpeedSample(at(2.1), WATCH, Speed(3.0))
                    )
                )
            )
            writer.append(JournalRecord.Event(RunEvent.Stopped(at(3.0), StopReason.USER)))
        }
        return path
    }
}
