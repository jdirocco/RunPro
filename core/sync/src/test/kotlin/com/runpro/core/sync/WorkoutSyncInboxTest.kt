package com.runpro.core.sync

import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutStep
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** Watch-side workout sync inbox (#154): atomic writes, version gating and deletion propagation. */
class WorkoutSyncInboxTest {
    private val tempo = StructuredWorkout(
        id = "tempo-20m",
        name = "Tempo 20m",
        items = listOf(
            WorkoutStep(intensity = StepIntensity.WARMUP, end = StepEnd.Time(600)),
            WorkoutStep(intensity = StepIntensity.ACTIVE, end = StepEnd.Time(1200))
        )
    )

    @Test
    fun `changed event stores the workout atomically in the library and updates on resend`(
        @TempDir dir: Path
    ) {
        val library = WorkoutLibrary(dir)
        val inbox = WorkoutSyncInbox(library)
        val path = WorkoutSyncProtocol.pathFor(tempo.id)

        val first = inbox.applyChanged(path, WorkoutSyncProtocol.encode(tempo, 1_000L))
        assertEquals(WorkoutSyncInbox.Outcome.Saved(tempo), first)
        assertEquals(listOf(tempo), library.load().workouts)

        val updated = tempo.copy(name = "Tempo 20m updated")
        val second = inbox.applyChanged(path, WorkoutSyncProtocol.encode(updated, 2_000L))
        assertEquals(WorkoutSyncInbox.Outcome.Saved(updated), second)
        assertEquals(listOf(updated), library.load().workouts)
        assertEquals(listOf("tempo-20m.json"), dir.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `unknown schema version is rejected without crashing or altering existing workouts`(
        @TempDir dir: Path
    ) {
        val library = WorkoutLibrary(dir)
        library.save(tempo)
        val inbox = WorkoutSyncInbox(library)
        val path = WorkoutSyncProtocol.pathFor(tempo.id)
        val v2 = """{"schemaVersion":2,"workout":${WorkoutLibrary.encode(
            tempo.copy(name = "V2")
        )}}"""
            .toByteArray(Charsets.UTF_8)

        val outcome = inbox.applyChanged(path, v2)

        val rejected = assertIs<WorkoutSyncInbox.Outcome.Rejected>(outcome)
        assertTrue("2" in rejected.reason)
        assertEquals(listOf(tempo), library.load().workouts)
    }

    @Test
    fun `missing, corrupt or id-mismatched payloads are rejected without touching the library`(
        @TempDir dir: Path
    ) {
        val library = WorkoutLibrary(dir)
        val inbox = WorkoutSyncInbox(library)
        val path = WorkoutSyncProtocol.pathFor(tempo.id)

        assertIs<WorkoutSyncInbox.Outcome.Rejected>(inbox.applyChanged(path, null))
        assertIs<WorkoutSyncInbox.Outcome.Rejected>(
            inbox.applyChanged(path, "{broken".toByteArray())
        )

        val other = tempo.copy(id = "different-id")
        val mismatched = inbox.applyChanged(path, WorkoutSyncProtocol.encode(other))
        assertIs<WorkoutSyncInbox.Outcome.Rejected>(mismatched)
        assertEquals(emptyList(), library.load().workouts)
    }

    @Test
    fun `deleted event removes plain and encoded workout ids from the library`(@TempDir dir: Path) {
        val library = WorkoutLibrary(dir)
        val inbox = WorkoutSyncInbox(library)
        val tricky = tempo.copy(id = "../Track 8x400/ü")

        for (workout in listOf(tempo, tricky)) {
            val path = WorkoutSyncProtocol.pathFor(workout.id)
            assertIs<WorkoutSyncInbox.Outcome.Saved>(
                inbox.applyChanged(path, WorkoutSyncProtocol.encode(workout))
            )
            assertEquals(
                WorkoutSyncInbox.Outcome.Deleted(workout.id, existed = true),
                inbox.applyDeleted(path)
            )
            assertEquals(
                WorkoutSyncInbox.Outcome.Deleted(workout.id, existed = false),
                inbox.applyDeleted(path)
            )
        }
        assertEquals(emptyList(), library.load().workouts)
        assertEquals(emptyList(), dir.listDirectoryEntries())
    }

    @Test
    fun `unrelated Data Layer paths are ignored for both changed and deleted events`(
        @TempDir dir: Path
    ) {
        val inbox = WorkoutSyncInbox(WorkoutLibrary(dir))

        assertEquals(
            WorkoutSyncInbox.Outcome.Ignored("/runpro/other/item"),
            inbox.applyChanged("/runpro/other/item", WorkoutSyncProtocol.encode(tempo))
        )
        assertEquals(
            WorkoutSyncInbox.Outcome.Ignored("/runpro/other/item"),
            inbox.applyDeleted("/runpro/other/item")
        )
    }

    @Test
    fun `storage failure before atomic rename returns Failed and preserves previous workout`(
        @TempDir dir: Path
    ) {
        WorkoutLibrary(dir).save(tempo)
        val failingLibrary = WorkoutLibrary(dir, beforeMove = { throw IOException("disk full") })
        val inbox = WorkoutSyncInbox(failingLibrary)

        val outcome = inbox.applyChanged(
            WorkoutSyncProtocol.pathFor(tempo.id),
            WorkoutSyncProtocol.encode(tempo.copy(name = "Never written"))
        )

        val failed = assertIs<WorkoutSyncInbox.Outcome.Failed>(outcome)
        assertTrue("disk full" in failed.reason)
        assertEquals(listOf(tempo), WorkoutLibrary(dir).load().workouts)
        assertFalse(dir.listDirectoryEntries().any { it.name.startsWith(".") })
    }
}
