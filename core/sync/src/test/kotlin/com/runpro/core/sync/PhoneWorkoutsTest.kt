package com.runpro.core.sync

import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StepIntensity
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutParseResult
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
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** The phone's authored workout library (#226): atomic text files, watch sync, multi-select delete. */
class PhoneWorkoutsTest {
    private class FakeTransport : WorkoutDataTransport {
        val puts = mutableListOf<String>()
        val deletes = mutableListOf<String>()
        var fail = false

        override fun put(path: String, payload: ByteArray) {
            if (fail) throw IOException("watch link unavailable")
            puts += path
        }

        override fun delete(path: String) {
            if (fail) throw IOException("delete failed")
            deletes += path
        }
    }

    private val transport = FakeTransport()

    private fun workouts(dir: Path, beforeMove: (Path) -> Unit = {}) = PhoneWorkouts(
        WorkoutSourceLibrary(dir.resolve("library"), beforeMove),
        PhoneWorkoutSender(WorkoutLibrary(dir.resolve("sent")), transport, clockMillis = { 1L })
    )

    @Test
    fun `text is saved verbatim under a stable id, also while it has errors`(@TempDir dir: Path) {
        val workouts = workouts(dir)
        val id = workouts.save(null, "name: Tempo run\n- 20m Z3 HR")
        assertEquals("tempo-run", id)

        // Renaming keeps the id: the watch item and the library file stay the same workout.
        workouts.save(id, "name: Tempo renamed\n- 20m Z3 HR\n- 10m 250W")
        val item = workouts.items().single()
        assertEquals("tempo-run", item.id)
        assertEquals("Tempo renamed", item.name)
        assertNull(item.workout)
        assertEquals(listOf(3), item.errors.map { it.line })
        assertEquals("name: Tempo renamed\n- 20m Z3 HR\n- 10m 250W", item.text)
        assertEquals(
            listOf("tempo-run.txt"),
            dir.resolve("library").listDirectoryEntries().map { it.name }
        )
    }

    @Test
    fun `new ids never reuse an existing one`(@TempDir dir: Path) {
        val workouts = workouts(dir)
        assertEquals("easy", workouts.save(null, "name: Easy\n- 30m"))
        assertEquals("easy-2", workouts.save(null, "name: Easy\n- 40m"))
        assertEquals("workout", workouts.save(null, "- 10m"))
        assertEquals(listOf("Easy", "Easy", "Workout"), workouts.items().map { it.name })
    }

    @Test
    fun `a write that fails before the rename keeps the previous text and no stray file`(
        @TempDir dir: Path
    ) {
        val id = workouts(dir).save(null, "name: Easy\n- 30m")
        val failing = workouts(dir, beforeMove = { throw IOException("disk full") })

        assertFailsWith<IOException> { failing.save(id, "name: Easy\n- 45m") }

        assertEquals("name: Easy\n- 30m", workouts(dir).items().single().text)
        assertEquals(
            listOf("easy.txt"),
            dir.resolve("library").listDirectoryEntries().map {
                it.name
            }
        )
    }

    @Test
    fun `leftovers of a killed save are removed and stray files are ignored`(@TempDir dir: Path) {
        val library = dir.resolve("library")
        Files.createDirectories(library)
        library.resolve(".incoming-123.part").writeText("name: Half")
        library.resolve("Not An Id.txt").writeText("name: Stray\n- 1m")
        library.resolve("notes.md").writeText("x")

        assertEquals(emptyList(), workouts(dir).items())
        assertEquals(
            listOf("Not An Id.txt", "notes.md"),
            library.listDirectoryEntries().map { it.name }.sorted()
        )
    }

    @Test
    fun `imported text keeps its name and identical imports are not duplicated`(
        @TempDir dir: Path
    ) {
        val workouts = workouts(dir)
        val first = workouts.importText("- 20m Z2 HR", "Easy run")
        val again = workouts.importText("- 20m Z2 HR", "Easy run")
        assertEquals(first, again)
        val item = workouts.items().single()
        assertEquals("Easy run", item.name)
        assertEquals("name: Easy run\n- 20m Z2 HR", item.text)

        val named = workouts.importText("name: Own\n- 5m", "file name")
        assertEquals("name: Own\n- 5m", workouts.items().single { it.id == named }.text)
        val plain = workouts.importText("- 5m", "Workout")
        assertEquals("- 5m", workouts.items().single { it.id == plain }.text)
    }

    @Test
    fun `imported FIT workouts become editable text`(@TempDir dir: Path) {
        val workouts = workouts(dir)
        val fit = StructuredWorkout(
            "track",
            "Track",
            listOf(WorkoutStep(intensity = StepIntensity.WARMUP, end = StepEnd.Time(600)))
        )
        val id = workouts.importWorkout(fit)
        val item = workouts.items().single { it.id == id }
        assertEquals("name: Track\n\nWarmup\n- 10m\n", item.text)
        assertEquals(fit.copy(id = id), item.workout)
    }

    @Test
    fun `send pushes the parsed workout and tracks whether the watch copy is current`(
        @TempDir dir: Path
    ) {
        val workouts = workouts(dir)
        val id = workouts.save(null, "name: Easy\n- 30m")
        assertEquals(PhoneWorkouts.WatchState.NOT_SENT, workouts.items().single().watch)

        assertIs<PhoneWorkouts.SendResult.Sent>(workouts.send(id))
        assertEquals(listOf("/runpro/workouts/easy"), transport.puts)
        assertEquals(PhoneWorkouts.WatchState.ON_WATCH, workouts.items().single().watch)

        workouts.save(id, "name: Easy\n- 35m")
        assertEquals(PhoneWorkouts.WatchState.CHANGED, workouts.items().single().watch)

        workouts.save(id, "name: Easy\n- 35m 999W")
        assertIs<PhoneWorkouts.SendResult.Invalid>(workouts.send(id))
        assertEquals(1, transport.puts.size)
        assertNull(workouts.send("missing"))
    }

    @Test
    fun `workouts sent before the library existed are adopted as text`(@TempDir dir: Path) {
        val sent =
            StructuredWorkout(
                "legacy",
                "Legacy",
                listOf(WorkoutStep(end = StepEnd.Distance(5000.0)))
            )
        WorkoutLibrary(dir.resolve("sent")).save(sent)

        val item = workouts(dir).items().single()
        assertEquals("legacy", item.id)
        assertEquals("name: Legacy\n\n- 5km\n", dir.resolve("library/legacy.txt").readText())
        assertEquals(PhoneWorkouts.WatchState.ON_WATCH, item.watch)
    }

    @Test
    fun `multi-select delete removes sent workouts from the watch first, then from the phone`(
        @TempDir dir: Path
    ) {
        val workouts = workouts(dir)
        val easy = workouts.save(null, "name: Easy\n- 30m")
        val tempo = workouts.save(null, "name: Tempo\n- 20m Z3 HR")
        val draft = workouts.save(null, "name: Draft\n- oops")
        workouts.send(easy)
        workouts.send(tempo)

        val results = workouts.delete(listOf(easy, draft))

        assertEquals(
            listOf(
                PhoneWorkouts.DeleteResult.Deleted(easy, fromWatch = true),
                PhoneWorkouts.DeleteResult.Deleted(draft, fromWatch = false)
            ),
            results
        )
        assertEquals(listOf("/runpro/workouts/easy"), transport.deletes)
        assertEquals(listOf(tempo), workouts.items().map { it.id })
    }

    @Test
    fun `a failed watch delete keeps the workout on the phone`(@TempDir dir: Path) {
        val workouts = workouts(dir)
        val easy = workouts.save(null, "name: Easy\n- 30m")
        val draft = workouts.save(null, "name: Draft\n- 5m")
        workouts.send(easy)
        transport.fail = true

        val results = workouts.delete(listOf(easy, draft))

        assertIs<PhoneWorkouts.DeleteResult.Failed>(results[0])
        assertEquals(PhoneWorkouts.DeleteResult.Deleted(draft, fromWatch = false), results[1])
        val left = workouts.items().single()
        assertEquals(easy, left.id)
        assertEquals(PhoneWorkouts.WatchState.ON_WATCH, left.watch)
    }

    @Test
    fun `every text item parses with its library id`(@TempDir dir: Path) {
        val workouts = workouts(dir)
        val id = workouts.save(null, "name: A\n- 1m")
        workouts.save(id, "name: B\n- 1m")
        val result = workouts.items().single()
        assertEquals("a", result.workout?.id)
        assertTrue(WorkoutSourceLibrary.isValidId(id))
        assertIs<WorkoutParseResult.Success>(result.parse())
    }
}
