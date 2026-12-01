package com.runpro.core.sync

import com.garmin.fit.File
import com.garmin.fit.FileEncoder
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.Intensity
import com.garmin.fit.Sport
import com.garmin.fit.WktStepDuration
import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutMesg
import com.garmin.fit.WorkoutStepMesg
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.model.workout.expand
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** Phone-side workout parsing, step preview formatting and Data Layer sender (#154). */
class WorkoutImportTest {
    @Test
    fun `imports valid workout text and formats line-numbered errors without partial workouts`() {
        val valid = WorkoutImporter.import(
            SharedWorkoutInput.Text(
                text = "name: Tempo\nWarmup\n- 10m Z2 HR\n\nMain 2x\n- 1km 4:10/km Pace\n- 90s",
                fallbackName = "Ignored"
            )
        )
        val parsed = assertIs<WorkoutImportResult.Parsed>(valid)
        assertEquals("Tempo", parsed.workout.name)
        assertEquals("tempo", parsed.workout.id)
        assertEquals(5, parsed.workout.items.let { parsed.workout.expand().size })

        val invalid = WorkoutImporter.import(
            SharedWorkoutInput.Text(
                text = "Warmup\n- 10m 250W\n- 5m ramp 60-80% HR",
                fallbackName = "Broken"
            )
        )
        val failed = assertIs<WorkoutImportResult.Failed>(invalid)
        assertEquals(2, failed.errors.size)
        assertTrue(failed.errors[0].startsWith("Line 2:"))
        assertTrue(failed.errors[1].startsWith("Line 3:"))
    }

    @Test
    fun `imports text files shared as bytes even with generic octet-stream mime type`() {
        val bytes = "- 15m Z2 HR\n- lap".toByteArray(Charsets.UTF_8)
        val result = WorkoutImporter.import(
            SharedWorkoutInput.Bytes(
                bytes = bytes,
                mimeType = "application/octet-stream",
                fileName = "Easy Run.txt"
            )
        )
        val parsed = assertIs<WorkoutImportResult.Parsed>(result)
        assertEquals("Easy Run", parsed.workout.name)
        assertEquals("easy-run", parsed.workout.id)
    }

    @Test
    fun `imports valid FIT workout files by signature or mime type and rejects corrupt FIT files`(
        @TempDir dir: Path
    ) {
        val fitBytes = encodeFitWorkout(dir, "Track 4x400")
        val bySignature = WorkoutImporter.import(
            SharedWorkoutInput.Bytes(
                bytes = fitBytes,
                mimeType = "application/octet-stream",
                fileName = "workout"
            )
        )
        val parsed = assertIs<WorkoutImportResult.Parsed>(bySignature)
        assertEquals("Track 4x400", parsed.workout.name)
        assertEquals(1, parsed.workout.items.size)

        val corrupt = WorkoutImporter.import(
            SharedWorkoutInput.Bytes(
                bytes = byteArrayOf(14, 16, 0, 0, 1, 2, 3),
                mimeType = "application/vnd.ant.fit",
                fileName = "broken.fit"
            )
        )
        val failed = assertIs<WorkoutImportResult.Failed>(corrupt)
        assertTrue(failed.errors.isNotEmpty())
        assertTrue(failed.errors.first().contains("FIT", ignoreCase = true))
    }

    @Test
    fun `empty bytes are rejected`() {
        val result = WorkoutImporter.import(
            SharedWorkoutInput.Bytes(ByteArray(0), fileName = "empty.txt")
        )
        assertIs<WorkoutImportResult.Failed>(result)
    }

    @Test
    fun `summary formatter expands repeats and formats every target, end and cadence form`() {
        val workout = StructuredWorkout(
            id = "full-test",
            name = "Full Test",
            items = listOf(
                WorkoutStep(
                    name = "Easy",
                    intensity = StepIntensity.WARMUP,
                    end = StepEnd.Time(600),
                    target = StepTarget.HeartRateZone(2, 3)
                ),
                WorkoutRepeat(
                    count = 2,
                    steps = listOf(
                        WorkoutStep(
                            intensity = StepIntensity.ACTIVE,
                            end = StepEnd.Distance(1000.0),
                            target = StepTarget.PaceAbsolute(245.0, 255.0),
                            cadence = CadenceTarget(175, 185)
                        ),
                        WorkoutStep(
                            intensity = StepIntensity.RECOVERY,
                            end = StepEnd.Time(90),
                            target = StepTarget.HeartRateBpm(max = 140)
                        )
                    )
                ),
                WorkoutStep(
                    intensity = StepIntensity.COOLDOWN,
                    end = StepEnd.Lap,
                    target = StepTarget.PacePercentThreshold(95.0, 100.0)
                )
            )
        )

        val summary = WorkoutSummaryFormatter.formatTotals(workout)
        assertTrue("13:00" in summary, summary)
        assertTrue("2 km" in summary, summary)
        assertTrue("1 lap" in summary, summary)
        assertTrue("6 steps" in summary, summary)

        val lines = WorkoutSummaryFormatter.formatExpandedSteps(workout)
        assertEquals(6, lines.size)
        assertTrue(
            "1." in lines[0] && "Easy" in lines[0] && "10:00" in lines[0] && "Z2–Z3 HR" in lines[0]
        )
        assertTrue(
            "[1/2]" in lines[1] &&
                "1 km" in lines[1] &&
                "4:05–4:15 /km" in lines[1] &&
                "175–185 spm" in lines[1]
        )
        assertTrue("[1/2]" in lines[2] && "1:30" in lines[2] && "≤ 140 bpm" in lines[2])
        assertTrue("[2/2]" in lines[3])
        assertTrue("Lap button" in lines[5] && "95–100% threshold pace" in lines[5])
    }

    @Test
    fun `phone sender sends encoded payloads, tracks sent workouts and deletes from watch`(
        @TempDir dir: Path
    ) {
        val sent = mutableListOf<Pair<String, ByteArray>>()
        val deleted = mutableListOf<String>()
        var failNext = false
        val transport = object : WorkoutDataTransport {
            override fun put(path: String, payload: ByteArray) {
                if (failNext) throw IOException("watch link unavailable")
                sent += path to payload
            }

            override fun delete(path: String) {
                if (failNext) throw IOException("delete failed")
                deleted += path
            }
        }
        var now = 1_000L
        val sender = PhoneWorkoutSender(WorkoutLibrary(dir), transport, clockMillis = { now++ })
        val workout = StructuredWorkout(
            id = "tempo",
            name = "Tempo",
            items = listOf(WorkoutStep(end = StepEnd.Time(1200)))
        )

        assertIs<PhoneWorkoutSender.SendOutcome.Sent>(sender.send(workout))
        assertEquals(listOf(workout), sender.sentWorkouts())
        assertEquals(1, sent.size)
        assertEquals("/runpro/workouts/tempo", sent[0].first)
        val decoded = assertIs<WorkoutPayloadDecodeResult.Valid>(
            WorkoutSyncProtocol.decode(sent[0].second)
        )
        assertEquals(workout, decoded.workout)
        assertEquals(1_000L, decoded.sentAtEpochMillis)

        // Failed delete keeps the item listed so the owner can retry.
        failNext = true
        assertIs<PhoneWorkoutSender.DeleteOutcome.Failed>(sender.deleteFromWatch(workout.id))
        assertEquals(listOf(workout), sender.sentWorkouts())

        // Succeeding delete propagates path deletion and removes it locally.
        failNext = false
        assertIs<PhoneWorkoutSender.DeleteOutcome.Deleted>(sender.deleteFromWatch(workout.id))
        assertEquals(listOf("/runpro/workouts/tempo"), deleted)
        assertEquals(emptyList(), sender.sentWorkouts())

        // Failed send does not record the workout as sent.
        failNext = true
        assertIs<PhoneWorkoutSender.SendOutcome.Failed>(sender.send(workout))
        assertEquals(emptyList(), sender.sentWorkouts())
    }

    private fun encodeFitWorkout(dir: Path, name: String): ByteArray {
        val file = dir.resolve("sample.fit").toFile()
        val encoder = FileEncoder(file, Fit.ProtocolVersion.V2_0)
        encoder.write(FileIdMesg().apply { type = File.WORKOUT })
        encoder.write(
            WorkoutMesg().apply {
                wktName = name
                sport = Sport.RUNNING
                numValidSteps = 1
            }
        )
        encoder.write(
            WorkoutStepMesg().apply {
                messageIndex = 0
                intensity = Intensity.ACTIVE
                durationType = WktStepDuration.TIME
                durationValue = 600_000L
                targetType = WktStepTarget.OPEN
            }
        )
        encoder.close()
        return Files.readAllBytes(file.toPath())
    }
}
