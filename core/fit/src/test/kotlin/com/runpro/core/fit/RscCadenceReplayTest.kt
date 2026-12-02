package com.runpro.core.fit

import com.runpro.core.ble.BleSamples
import com.runpro.core.ble.ParseResult
import com.runpro.core.ble.RscMeasurement
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.CadenceSample
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.Sample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SensorListener
import com.runpro.core.model.SourceId
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RecordingSession
import com.runpro.core.recording.RunPhase
import com.runpro.tools.replay.Replayer
import com.runpro.tools.replay.Trace
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

/** #174: replay the reported units and 98 s outage, reconstructed synthetically, through BLE and FIT. */
class RscCadenceReplayTest {
    @Test
    fun `footpod watch fallback and return keep steps per minute through journal and FIT`(
        @TempDir dir: Path
    ) {
        val trace = Trace.read(
            Path.of(System.getProperty("runpro.traces"), "2026-12-02-rsc-cadence-halved.jsonl.gz")
        )
        val pod = SourceId.ble("3C:E4:B0:73:DD:0B")
        val journal = dir.resolve("cadence.journal")
        RecordingSession(journal = JournalWriter.create(journal)).use { session ->
            val start = trace.records.first().time
            session.handle(EngineInput.Prepare(start))
            session.handle(EngineInput.Start(start))
            val replayer = Replayer(trace)
            replayer.sources.forEach { source ->
                source.start(object : SensorListener {
                    override fun onSample(sample: Sample) {
                        // Debug traces are downstream of BleSamples. Reconstruct the RSC cadence byte
                        // from the pre-fix readings so this replay exercises the adapter conversion.
                        val samples = if (sample is CadenceSample && sample.source == pod) {
                            val packet = byteArrayOf(
                                0x04,
                                0x00,
                                0x03,
                                sample.cadence.stepsPerMinute.toInt().toByte()
                            )
                            val rsc = assertIs<ParseResult.Parsed<RscMeasurement>>(
                                RscMeasurement.parse(packet)
                            )
                            BleSamples.from(rsc.value, sample.time, sample.source)
                        } else {
                            listOf(sample)
                        }
                        samples.forEach { session.handle(EngineInput.SampleReceived(it)) }
                        session.handle(EngineInput.Tick(sample.time))
                        assertEquals(RunPhase.RUNNING, session.state.phase)
                        val cadence = assertNotNull(session.state.current.cadence).stepsPerMinute
                        if (sample.source == pod && sample is CadenceSample) {
                            assertEquals(sample.cadence.stepsPerMinute * 2, cadence)
                        }
                        assertTrue(cadence in 170.0..185.0, "Unexpected cadence: $cadence")
                    }

                    override fun onEvent(event: SensorEvent) {
                        session.handle(EngineInput.SensorReceived(event))
                        assertEquals(RunPhase.RUNNING, session.state.phase)
                    }
                })
            }
            replayer.run()
            session.handle(EngineInput.Stop(trace.records.last().time + 1.seconds))
            assertTrue(session.state.journalSaved)
            assertEquals(218.seconds, session.state.totals.timer)
            assertTrue(session.state.totals.averageCadence!!.stepsPerMinute in 170.0..185.0)
            assertEquals(185.0, session.state.totals.maxCadence!!.stepsPerMinute)

            val events = session.state.run!!.events
            assertTrue(events.none { it is RunEvent.Paused || it is RunEvent.Resumed })
            val switches = events.filterIsInstance<RunEvent.SourceSwitched>()
                .filter { it.metric == Metric.CADENCE }
            assertEquals(listOf(pod, SourceId.HEALTH_SERVICES, pod), switches.map { it.to })

            val rebuilt = RecordedRun.from(JournalReader.read(journal)).state
            assertEquals(session.state.totals, rebuilt.totals)
            assertEquals(session.state.laps, rebuilt.laps)
            assertEquals(events, rebuilt.run!!.events)

            val export = FitExporter.export(journal, dir.resolve("cadence.fit"))
            val fit = FitDecoder.decode(Files.readAllBytes(export.fit))
            val cadences = fit.records.mapNotNull { it.cadenceStepsPerMinute }
            assertTrue(cadences.isNotEmpty())
            assertTrue(cadences.all { it in 170.0..185.0 })
            assertTrue(cadences.any { it == 185.0 })
            val totals = assertNotNull(fit.session)
            assertEquals(
                session.state.totals.averageCadence!!.stepsPerMinute,
                totals.averageCadenceStepsPerMinute!!,
                0.02
            )
            assertEquals(185.0, totals.maxCadenceStepsPerMinute)
            assertEquals(
                switches,
                fit.events.mapNotNull { it.runEvent as? RunEvent.SourceSwitched }
                    .filter { it.metric == Metric.CADENCE }
            )
        }
    }
}
