package com.runpro.core.sync

import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutRepeat
import com.runpro.core.model.workout.WorkoutStep
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** The watch's workout library (#153): one JSON file per workout, written atomically, never partially read. */
class WorkoutLibraryTest {
    private val threshold = StructuredWorkout(
        "threshold-3x2km",
        "Threshold 3x2km",
        listOf(
            WorkoutStep(intensity = StepIntensity.WARMUP, end = StepEnd.Time(900)),
            WorkoutRepeat(
                3,
                listOf(
                    WorkoutStep(end = StepEnd.Distance(2000.0)),
                    WorkoutStep(intensity = StepIntensity.RECOVERY, end = StepEnd.Time(120))
                )
            ),
            WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Lap)
        )
    )
    private val easy =
        StructuredWorkout("easy", "easy run", listOf(WorkoutStep(end = StepEnd.Time(1800))))

    @Test
    fun `saved workouts load back sorted by name, one file each`(@TempDir dir: Path) {
        val library = WorkoutLibrary(dir)

        library.save(threshold)
        library.save(easy)

        val contents = library.load()
        assertEquals(listOf(easy, threshold), contents.workouts)
        assertEquals(emptyList(), contents.skipped)
        assertEquals(
            listOf("easy.json", "threshold-3x2km.json"),
            dir.listDirectoryEntries().map { it.name }.sorted()
        )
    }

    @Test
    fun `saving the same id replaces the workout`(@TempDir dir: Path) {
        val library = WorkoutLibrary(dir)
        library.save(threshold)

        library.save(threshold.copy(name = "Threshold renamed"))

        assertEquals(listOf("Threshold renamed"), library.load().workouts.map { it.name })
        assertEquals(listOf("threshold-3x2km.json"), dir.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a write that fails before the rename keeps the previous version and leaves no file behind`(
        @TempDir dir: Path
    ) {
        WorkoutLibrary(dir).save(threshold)
        val failing = WorkoutLibrary(dir, beforeMove = { throw IOException("disk full") })

        assertFailsWith<IOException> { failing.save(threshold.copy(name = "Never stored")) }

        assertEquals(listOf(threshold), WorkoutLibrary(dir).load().workouts)
        assertEquals(listOf("threshold-3x2km.json"), dir.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a partial temporary file left by a killed process is ignored and removed`(
        @TempDir dir: Path
    ) {
        val library = WorkoutLibrary(dir)
        library.save(threshold)
        val partial = dir.resolve(".incoming-123.part")
        partial.writeText("{\"id\":\"threshold-3x2km\",\"name\":\"Cut")

        val contents = library.load()

        assertEquals(listOf(threshold), contents.workouts)
        assertEquals(emptyList(), contents.skipped)
        assertFalse(Files.exists(partial))
    }

    @Test
    fun `corrupt files are skipped, reported and kept on disk`(@TempDir dir: Path) {
        val library = WorkoutLibrary(dir)
        library.save(threshold)
        dir.resolve("broken.json").writeText("{\"id\":\"broken\",\"name\":")
        dir.resolve(
            "empty-steps.json"
        ).writeText("{\"id\":\"empty-steps\",\"name\":\"Empty\",\"items\":[]}")
        dir.resolve("renamed.json").writeText(WorkoutLibrary.encode(easy))

        val contents = library.load()

        assertEquals(listOf(threshold), contents.workouts)
        assertEquals(
            listOf("broken.json", "empty-steps.json", "renamed.json"),
            contents.skipped.map { it.file }
        )
        assertTrue(contents.skipped.all { it.reason.isNotBlank() })
        assertTrue("easy" in contents.skipped.last().reason)
        assertTrue(Files.exists(dir.resolve("broken.json")))
    }

    @Test
    fun `delete removes only that workout`(@TempDir dir: Path) {
        val library = WorkoutLibrary(dir)
        library.save(threshold)
        library.save(easy)

        assertTrue(library.delete(threshold.id))
        assertFalse(library.delete(threshold.id))

        assertEquals(listOf(easy), library.load().workouts)
    }

    @Test
    fun `ids that are not safe file names get a stable hashed file name`(@TempDir dir: Path) {
        val odd = easy.copy(id = "../Mi Workout/ü")
        val library = WorkoutLibrary(dir)

        library.save(odd)

        val name = WorkoutLibrary.fileName(odd.id)
        assertEquals(name, WorkoutLibrary.fileName(odd.id))
        assertTrue(name.matches(Regex("w-[0-9a-f]{32}\\.json")))
        assertEquals(listOf(name), dir.listDirectoryEntries().map { it.name })
        assertEquals(listOf(odd), library.load().workouts)
        assertTrue(library.delete(odd.id))
        assertEquals(emptyList(), dir.listDirectoryEntries())
    }

    @Test
    fun `the legacy workout is migrated once, and never again after it is deleted`(
        @TempDir dir: Path
    ) {
        val library = WorkoutLibrary(dir)

        assertTrue(library.migrateOnce(threshold))
        assertEquals(listOf(threshold), library.load().workouts)
        assertFalse(library.migrateOnce(threshold))

        library.delete(threshold.id)
        assertFalse(WorkoutLibrary(dir).migrateOnce(threshold))
        assertEquals(emptyList(), library.load().workouts)
    }

    @Test
    fun `migration with nothing to migrate is also done once`(@TempDir dir: Path) {
        val library = WorkoutLibrary(dir)

        assertFalse(library.migrateOnce(null))
        assertFalse(library.migrateOnce(threshold))
        assertEquals(emptyList(), library.load().workouts)
    }

    @Test
    fun `migration keeps a library workout with the same id`(@TempDir dir: Path) {
        val library = WorkoutLibrary(dir)
        library.save(threshold.copy(name = "From the phone"))

        assertFalse(library.migrateOnce(threshold))

        assertEquals(listOf("From the phone"), library.load().workouts.map { it.name })
    }

    @Test
    fun `the committed workout fixtures load as library files named after their id`(
        @TempDir dir: Path
    ) {
        // FIELD_TESTING.md F9 pushes these files to the watch with adb, renamed to <id>.json.
        val committed = Path.of(
            System.getProperty("runpro.workouts")
        ).listDirectoryEntries("*.json")
        val fixtures = committed.map { WorkoutLibrary.decode(it.readText()) }
        committed.zip(fixtures).forEach { (file, workout) ->
            Files.copy(file, dir.resolve(WorkoutLibrary.fileName(workout.id)))
        }

        val contents = WorkoutLibrary(dir).load()

        assertEquals(emptyList(), contents.skipped)
        assertEquals(fixtures.map { it.id }.sorted(), contents.workouts.map { it.id }.sorted())
    }

    @Test
    fun `the stored file is the model JSON of the workout`(@TempDir dir: Path) {
        WorkoutLibrary(dir).save(easy)

        assertEquals(WorkoutLibrary.encode(easy), dir.resolve("easy.json").readText())
        assertEquals(easy, WorkoutLibrary.decode(WorkoutLibrary.encode(easy)))
    }
}
