package com.runpro.core.sync

import com.runpro.core.model.ModelJson
import com.runpro.core.model.workout.CadenceTarget
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StepTarget
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Payload codec, schema versioning and Data Layer path mapping for workout sync (#154, ADR 0010). */
class WorkoutSyncProtocolTest {
    private val sample = StructuredWorkout(
        id = "threshold-3x2km",
        name = "Threshold 3x2km",
        items = listOf(
            WorkoutStep(
                name = "Easy jog",
                intensity = StepIntensity.WARMUP,
                end = StepEnd.Time(900),
                target = StepTarget.HeartRateZone(2)
            ),
            WorkoutRepeat(
                count = 3,
                steps = listOf(
                    WorkoutStep(
                        intensity = StepIntensity.ACTIVE,
                        end = StepEnd.Distance(2000.0),
                        target = StepTarget.PaceAbsolute(245.0, 255.0),
                        cadence = CadenceTarget(175, 185)
                    ),
                    WorkoutStep(
                        name = "Jog",
                        intensity = StepIntensity.RECOVERY,
                        end = StepEnd.Time(90),
                        target = StepTarget.HeartRateBpm(max = 140)
                    )
                )
            ),
            WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Lap)
        )
    )

    @Test
    fun `encode and decode round-trips canonical workout JSON with schema version and timestamp`() {
        val bytes = WorkoutSyncProtocol.encode(sample, sentAtEpochMillis = 1_700_000_000_000L)
        val json = bytes.toString(Charsets.UTF_8)

        assertTrue("\"schemaVersion\":1" in json)
        assertTrue(WorkoutLibrary.encode(sample) in json)

        val decoded = assertIs<WorkoutPayloadDecodeResult.Valid>(WorkoutSyncProtocol.decode(bytes))
        assertEquals(WorkoutSyncProtocol.SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals(1_700_000_000_000L, decoded.sentAtEpochMillis)
        assertEquals(sample, decoded.workout)
    }

    @Test
    fun `re-encoding the same workout later yields different bytes for DataClient`() {
        val first = WorkoutSyncProtocol.encode(sample, sentAtEpochMillis = 1_000L)
        val second = WorkoutSyncProtocol.encode(sample, sentAtEpochMillis = 2_000L)

        assertNotEquals(first.toList(), second.toList())
        val d1 = assertIs<WorkoutPayloadDecodeResult.Valid>(WorkoutSyncProtocol.decode(first))
        val d2 = assertIs<WorkoutPayloadDecodeResult.Valid>(WorkoutSyncProtocol.decode(second))
        assertEquals(d1.workout, d2.workout)
    }

    @Test
    fun `decode accepts minimal v1 payload without sentAtEpochMillis and ignores additive keys`() {
        val workoutJson = WorkoutLibrary.encode(sample)
        val raw = """{"schemaVersion":1,"futureField":"ignored","workout":$workoutJson}"""

        val decoded = assertIs<WorkoutPayloadDecodeResult.Valid>(
            WorkoutSyncProtocol.decode(raw.toByteArray(Charsets.UTF_8))
        )
        assertEquals(sample, decoded.workout)
        assertNull(decoded.sentAtEpochMillis)
    }

    @Test
    fun `every committed workout fixture round-trips through the sync codec`() {
        val committed = Path.of(System.getProperty("runpro.workouts"))
            .listDirectoryEntries("*.json")
        assertTrue(committed.isNotEmpty())
        for (file in committed) {
            val workout = ModelJson.json.decodeFromString(
                StructuredWorkout.serializer(),
                file.readText()
            )
            val bytes = WorkoutSyncProtocol.encode(workout, sentAtEpochMillis = 42L)
            val decoded = assertIs<WorkoutPayloadDecodeResult.Valid>(
                WorkoutSyncProtocol.decode(bytes)
            )
            assertEquals(workout, decoded.workout, "Mismatch for ${file.fileName}")
        }
    }

    @Test
    fun `unknown schema versions are rejected cleanly without throwing`() {
        val workoutJson = WorkoutLibrary.encode(sample)
        for (version in listOf(-1, 0, 2, 99)) {
            val raw = """{"schemaVersion":$version,"workout":$workoutJson}"""
            val result = WorkoutSyncProtocol.decode(raw.toByteArray(Charsets.UTF_8))
            val unsupported = assertIs<WorkoutPayloadDecodeResult.UnsupportedVersion>(result)
            assertEquals(version, unsupported.version)
        }
    }

    @Test
    fun `malformed, missing version, invalid workout and oversize payloads are rejected`() {
        val workoutJson = WorkoutLibrary.encode(sample)
        val badTimestamp =
            """{"schemaVersion":1,"sentAtEpochMillis":"abc","workout":$workoutJson}"""
        val invalidPayloads = listOf(
            ByteArray(0),
            "not json".toByteArray(),
            "[]".toByteArray(),
            """{"workout":$workoutJson}""".toByteArray(),
            """{"schemaVersion":"1","workout":$workoutJson}""".toByteArray(),
            """{"schemaVersion":1.5,"workout":$workoutJson}""".toByteArray(),
            """{"schemaVersion":true,"workout":$workoutJson}""".toByteArray(),
            """{"schemaVersion":1}""".toByteArray(),
            badTimestamp.toByteArray(),
            """{"schemaVersion":1,"workout":{"id":"x","name":"Empty","items":[]}}""".toByteArray(),
            ByteArray(WorkoutSyncProtocol.MAX_PAYLOAD_BYTES + 1) { ' '.code.toByte() }
        )
        for (payload in invalidPayloads) {
            assertIs<WorkoutPayloadDecodeResult.Invalid>(WorkoutSyncProtocol.decode(payload))
        }
    }

    @Test
    fun `encode rejects payloads larger than the DataClient limit`() {
        val hugeCue = "x".repeat(WorkoutSyncProtocol.MAX_PAYLOAD_BYTES)
        val huge = StructuredWorkout(
            id = "huge",
            name = "Huge",
            items = listOf(WorkoutStep(name = hugeCue, end = StepEnd.Lap))
        )
        assertFailsWith<IllegalArgumentException> {
            WorkoutSyncProtocol.encode(huge)
        }
    }

    @Test
    fun `path mapping uses plain segments for slugs and reversible hex encoding for unsafe ids`() {
        assertEquals(
            "/runpro/workouts/threshold-3x2km",
            WorkoutSyncProtocol.pathFor("threshold-3x2km")
        )
        assertEquals(
            "threshold-3x2km",
            WorkoutSyncProtocol.idFromPath("/runpro/workouts/threshold-3x2km")
        )

        val trickyIds = listOf(
            "../Mi Workout/ü",
            "u-starts-with-prefix",
            "100% effort",
            "a/b/c",
            "x".repeat(80)
        )
        for (id in trickyIds) {
            val path = WorkoutSyncProtocol.pathFor(id)
            assertTrue(
                path.startsWith("/runpro/workouts/u-"),
                "Expected encoded path for $id: $path"
            )
            assertTrue(path.removePrefix("/runpro/workouts/").matches(Regex("u-[0-9a-f]+")))
            assertEquals(id, WorkoutSyncProtocol.idFromPath(path))
        }

        assertNull(WorkoutSyncProtocol.idFromPath("/runpro/workouts/"))
        assertNull(WorkoutSyncProtocol.idFromPath("/runpro/workouts"))
        assertNull(WorkoutSyncProtocol.idFromPath("/runpro/other/threshold"))
        assertNull(WorkoutSyncProtocol.idFromPath("/runpro/workouts/nested/path"))
        assertNull(WorkoutSyncProtocol.idFromPath("/runpro/workouts/u-"))
        assertNull(WorkoutSyncProtocol.idFromPath("/runpro/workouts/u-abc"))
        assertNull(WorkoutSyncProtocol.idFromPath("/runpro/workouts/u-zzzz"))
    }
}
