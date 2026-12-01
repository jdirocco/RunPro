package com.runpro.core.fit

import com.garmin.fit.BufferEncoder
import com.garmin.fit.Decode
import com.garmin.fit.Fit
import com.garmin.fit.Mesg
import com.garmin.fit.MesgNum
import com.garmin.fit.WktStepDuration
import com.garmin.fit.WktStepTarget
import com.garmin.fit.WorkoutMesg
import com.garmin.fit.WorkoutStepMesg
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.IntervalTarget
import com.runpro.core.model.IntervalWorkout
import com.runpro.core.model.Pace
import com.runpro.core.model.RunId
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.recording.EngineConfig
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordedRun
import com.runpro.core.recording.RecordingSession
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** `workout` and `workout_step` messages of structured runs (#160). */
class StructuredWorkoutExportTest {
    private val workout = StructuredWorkout(
        "track",
        "Track session è",
        listOf(
            WorkoutStep(
                "Warm up",
                StepIntensity.WARMUP,
                StepEnd.Time(600),
                StepTarget.HeartRatePercentMax(60.0, 70.0)
            ),
            WorkoutRepeat(
                4,
                listOf(
                    WorkoutStep(
                        "Work",
                        end = StepEnd.Distance(400.25),
                        target = StepTarget.PacePercentThreshold(100.0, 120.0),
                        cadence = CadenceTarget(170, 190)
                    ),
                    WorkoutStep(
                        "Recover",
                        StepIntensity.RECOVERY,
                        StepEnd.Time(60),
                        StepTarget.HeartRatePercentLthr(70.0, 80.0)
                    )
                )
            ),
            WorkoutStep(
                "Drills",
                StepIntensity.REST,
                StepEnd.Lap,
                cadence = CadenceTarget(160, 180)
            ),
            WorkoutStep("Cool down", StepIntensity.COOLDOWN, StepEnd.Time(300))
        )
    )

    // Max HR 200, LTHR 180, threshold pace 5:00/km.
    private val settings = WorkoutSettings(
        structuredWorkout = workout,
        runSettings = RunSettings(
            profile = UserProfile(
                maxHeartRate = 200,
                lactateThresholdHeartRate = 180,
                thresholdPace = Pace(300.0)
            )
        )
    )

    @Test
    fun `exported file embeds the workout and verifies without touching the journal`(
        @TempDir dir: Path
    ) {
        val journal = dir.resolve("structured.journal")
        val run = record(journal, settings)
        val before = Files.readAllBytes(journal)
        val exported = FitExporter.export(journal, dir.resolve("structured.fit"))
        val bytes = Files.readAllBytes(exported.fit)

        val header = WorkoutMesg(messages(bytes).single { it.num == MesgNum.WORKOUT })
        assertEquals("Track session è", header.wktName)
        assertEquals("RUNNING", header.sport.name)
        assertEquals(6, header.numValidSteps)
        assertEquals(6, workoutSteps(bytes).size)
        assertTrue(ExportVerifier.verify(run, FitDecoder.decode(bytes)).isVerified)
        assertContentEquals(before, Files.readAllBytes(journal))
    }

    @Test
    fun `steps follow the FIT layout with repeat until steps complete`(@TempDir dir: Path) {
        val steps = workoutSteps(FitEncoder.encode(record(dir.resolve("a.journal"), settings)))

        assertEquals((0..5).toList(), steps.map { it.messageIndex })
        assertEquals(
            listOf("Warm up", "Work", "Recover", null, "Drills", "Cool down"),
            steps.map { it.wktStepName }
        )
        assertEquals(
            listOf("WARMUP", "ACTIVE", "RECOVERY", null, "REST", "COOLDOWN"),
            steps.map { it.intensity?.name }
        )
        assertEquals(
            listOf(
                WktStepDuration.TIME,
                WktStepDuration.DISTANCE,
                WktStepDuration.TIME,
                WktStepDuration.REPEAT_UNTIL_STEPS_CMPLT,
                WktStepDuration.OPEN,
                WktStepDuration.TIME
            ),
            steps.map { it.durationType }
        )
        // ms, cm, ms, first step of the repeat, open, ms.
        assertEquals(
            listOf(600_000L, 40_025L, 60_000L, 1L, 0L, 300_000L),
            steps.map { it.durationValue }
        )
        assertEquals(WktStepTarget.OPEN, steps[3].targetType)
        assertEquals(4L, steps[3].targetValue)
    }

    @Test
    fun `targets are the ranges resolved at the start with cadence as secondary target`(
        @TempDir dir: Path
    ) {
        val steps = workoutSteps(FitEncoder.encode(record(dir.resolve("a.journal"), settings)))

        // 60-70% of max HR 200 = 120-140 bpm, written as bpm + 100.
        assertTarget(steps[0], WktStepTarget.HEART_RATE, 220L, 240L)
        // 100-120% of threshold speed: 5:00-4:10/km = 3.333-4.000 m/s, in mm/s.
        assertTarget(steps[1], WktStepTarget.SPEED, 3333L, 4000L)
        assertEquals(WktStepTarget.CADENCE, steps[1].secondaryTargetType)
        assertEquals(0L, steps[1].secondaryTargetValue)
        assertEquals(170L, steps[1].secondaryCustomTargetValueLow)
        assertEquals(190L, steps[1].secondaryCustomTargetValueHigh)
        // 70-80% of LTHR 180 = 126-144 bpm.
        assertTarget(steps[2], WktStepTarget.HEART_RATE, 226L, 244L)
        // A cadence range alone is the primary target.
        assertTarget(steps[4], WktStepTarget.CADENCE, 160L, 180L)
        assertNull(steps[4].secondaryTargetType)
        assertEquals(WktStepTarget.OPEN, steps[5].targetType)
        assertNull(steps[5].customTargetValueLow)
    }

    @Test
    fun `zones and open bounds leave the open side out`(@TempDir dir: Path) {
        val targets = listOf(
            StepTarget.HeartRateZone(5),
            StepTarget.PaceZone(1),
            StepTarget.HeartRateBpm(max = 150),
            StepTarget.HeartRateBpm(min = 170),
            StepTarget.PaceAbsolute(240.0, 300.0)
        )
        val zones = workout.copy(
            items = targets.map {
                WorkoutStep(end = StepEnd.Lap, target = it)
            }
        )
        val run = record(dir.resolve("zones.journal"), settings.copy(structuredWorkout = zones))
        val steps = workoutSteps(FitEncoder.encode(run))

        // Z5 of max HR 200 starts at 180 bpm and has no upper bound.
        assertTarget(steps[0], WktStepTarget.HEART_RATE, 280L, null)
        // Pace Z1 (slower than 129% of threshold = 6:27/km) has no lower speed bound.
        assertTarget(steps[1], WktStepTarget.SPEED, null, 2584L)
        assertTarget(steps[2], WktStepTarget.HEART_RATE, null, 250L)
        assertTarget(steps[3], WktStepTarget.HEART_RATE, 270L, null)
        assertTarget(steps[4], WktStepTarget.SPEED, 3333L, 4167L)
        assertTrue(ExportVerifier.verify(run, FitDecoder.decode(FitEncoder.encode(run))).isVerified)
    }

    @Test
    fun `unresolved targets are open as the engine ran them`(@TempDir dir: Path) {
        val run =
            record(dir.resolve("unresolved.journal"), WorkoutSettings(structuredWorkout = workout))
        val bytes = FitEncoder.encode(run)
        val steps = workoutSteps(bytes)

        assertEquals(WktStepTarget.OPEN, steps[0].targetType)
        assertTarget(steps[1], WktStepTarget.CADENCE, 170L, 190L)
        assertNull(steps[1].secondaryTargetType)
        assertEquals(WktStepTarget.OPEN, steps[2].targetType)
        assertTrue(ExportVerifier.verify(run, FitDecoder.decode(bytes)).isVerified)
    }

    @Test
    fun `verifier rejects every changed workout field`(@TempDir dir: Path) {
        val run = record(dir.resolve("verify.journal"), settings)
        val original = messages(FitEncoder.encode(run))
        val header = original.single { it.num == MesgNum.WORKOUT }
        val step = workoutStep(original, 1)
        val repeat = workoutStep(original, 3)
        // Field numbers of the FIT profile; every value differs from the exported one.
        val edits = listOf<Pair<Mesg, Map<Int, Any>>>(
            header to mapOf(WKT_NAME to "Wrong", SPORT to 2, NUM_VALID_STEPS to 99),
            step to mapOf(
                MESSAGE_INDEX to 99, STEP_NAME to "Wrong", DURATION_TYPE to 5,
                DURATION_VALUE to 999L, TARGET_TYPE to 2, TARGET_VALUE to 2L,
                TARGET_LOW to 9L, TARGET_HIGH to 99L, INTENSITY to 3, SECONDARY_TYPE to 2,
                SECONDARY_VALUE to 2L, SECONDARY_LOW to 9L, SECONDARY_HIGH to 99L
            ),
            repeat to mapOf(DURATION_VALUE to 0L, TARGET_VALUE to 5L)
        )
        for ((message, fields) in edits) {
            for ((field, value) in fields) {
                val changed = original.map {
                    if (it === message) Mesg(it).apply { setFieldValue(field, value) } else it
                }
                assertFalse(verified(run, changed), "${message.name} field $field")
            }
        }
    }

    @Test
    fun `verifier rejects missing duplicate or reordered workout messages`(@TempDir dir: Path) {
        val run = record(dir.resolve("verify.journal"), settings)
        val original = messages(FitEncoder.encode(run))
        val header = original.single { it.num == MesgNum.WORKOUT }
        val step = workoutStep(original, 1)
        val repeat = workoutStep(original, 3)
        val variants = mapOf(
            "no workout" to original.filter { it.num != MesgNum.WORKOUT },
            "no steps" to original.filter { it.num != MesgNum.WORKOUT_STEP },
            "missing step" to original.filter { it !== step },
            "duplicate workout" to original + header,
            "duplicate step" to original + step,
            "swapped steps" to original.map {
                when {
                    it === step -> repeat
                    it === repeat -> step
                    else -> it
                }
            }
        )
        assertTrue(verified(run, original))
        variants.forEach { (name, changed) -> assertFalse(verified(run, changed), name) }
    }

    @Test
    fun `missing workout fails disk verification and retains the journal`(@TempDir dir: Path) {
        val journal = dir.resolve("missing.journal")
        record(journal, settings)
        val before = Files.readAllBytes(journal)
        val fit = dir.resolve("missing.fit")

        assertFailsWith<ExportVerificationException> {
            FitExporter.export(journal, fit, EngineConfig()) { run ->
                encode(messages(FitEncoder.encode(run)).filter { it.num != MesgNum.WORKOUT })
            }
        }
        assertFalse(Files.exists(fit))
        assertContentEquals(before, Files.readAllBytes(journal))
    }

    @Test
    fun `free and legacy activity bytes are unchanged`(@TempDir dir: Path) {
        val legacy = WorkoutSettings(
            workout = IntervalWorkout(
                repetitions = 2,
                work = IntervalTarget(seconds = 2),
                recovery = IntervalTarget(seconds = 1)
            )
        )
        // SHA-256 of the files written before #160.
        val baselines = mapOf(
            "free" to (WorkoutSettings() to FREE_SHA256),
            "legacy" to (legacy to LEGACY_SHA256)
        )
        for ((name, baseline) in baselines) {
            val bytes = FitEncoder.encode(record(dir.resolve("$name.journal"), baseline.first))
            assertEquals(baseline.second, sha256(bytes), name)
            assertTrue(
                messages(bytes).none { it.num == MesgNum.WORKOUT || it.num == MesgNum.WORKOUT_STEP }
            )
        }
    }

    private fun assertTarget(step: WorkoutStepMesg, type: WktStepTarget, low: Long?, high: Long?) {
        assertEquals(type, step.targetType)
        assertEquals(0L, step.targetValue, "custom range, not a zone")
        assertEquals(low, step.customTargetValueLow)
        assertEquals(high, step.customTargetValueHigh)
    }

    private fun record(path: Path, value: WorkoutSettings): RecordedRun {
        RecordingSession(
            runIds = { RunId("structured-export") },
            journal = JournalWriter.create(path)
        ).use {
            it.handle(EngineInput.ConfigureWorkout(value))
            it.handle(EngineInput.Prepare(at(0.0)))
            it.handle(EngineInput.Start(at(0.0)))
            it.handle(EngineInput.Tick(at(10.0)))
            it.handle(EngineInput.Stop(at(10.0)))
        }
        return RecordedRun.from(JournalReader.read(path))
    }

    private fun verified(run: RecordedRun, messages: List<Mesg>): Boolean =
        ExportVerifier.verify(run, FitDecoder.decode(encode(messages))).isVerified

    private fun workoutStep(messages: List<Mesg>, index: Int): Mesg = messages.first {
        it.num == MesgNum.WORKOUT_STEP && WorkoutStepMesg(it).messageIndex == index
    }

    private fun workoutSteps(bytes: ByteArray): List<WorkoutStepMesg> =
        messages(bytes).filter { it.num == MesgNum.WORKOUT_STEP }.map(::WorkoutStepMesg)

    private fun messages(bytes: ByteArray): List<Mesg> = buildList {
        Decode().read(ByteArrayInputStream(bytes)) { add(it) }
    }

    private fun encode(messages: List<Mesg>): ByteArray =
        BufferEncoder(Fit.ProtocolVersion.V2_0).run {
            messages.forEach(::write)
            close()
        }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val FREE_SHA256 = "9f519eda61ea1c07bc6a25732f3d154aa927693549d680a050d1ec510fb556cc"
        const val LEGACY_SHA256 = "281e5b6e6b09b19534167980412c8b7ba20361f7b39f3f6dc8d21c84d0370e6b"

        const val WKT_NAME = 8
        const val SPORT = 4
        const val NUM_VALID_STEPS = 6
        const val MESSAGE_INDEX = 254
        const val STEP_NAME = 0
        const val DURATION_TYPE = 1
        const val DURATION_VALUE = 2
        const val TARGET_TYPE = 3
        const val TARGET_VALUE = 4
        const val TARGET_LOW = 5
        const val TARGET_HIGH = 6
        const val INTENSITY = 7
        const val SECONDARY_TYPE = 19
        const val SECONDARY_VALUE = 20
        const val SECONDARY_LOW = 21
        const val SECONDARY_HIGH = 22
    }
}
