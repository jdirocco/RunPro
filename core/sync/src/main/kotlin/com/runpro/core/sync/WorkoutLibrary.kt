package com.runpro.core.sync

import com.runpro.core.model.ModelJson
import com.runpro.core.model.workout.StructuredWorkout
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlinx.serialization.SerializationException

/**
 * The watch's workout library (#153, ADR 0025): one JSON file per [StructuredWorkout] in [directory], named
 * after its id ([fileName]). A save writes a temporary file, forces it to storage and renames it into place,
 * so a killed process leaves either the old or the new workout, never half of one. Files that do not decode
 * are skipped and reported ([Contents.skipped]) but kept, as evidence for the diagnostics export.
 *
 * A run never reads the library: the selected workout is copied into the run's settings and journaled at the
 * start (R2), so saving or deleting here never changes a run in progress. Disk work: call on a worker thread.
 *
 * [beforeMove] is a test hook called with the temporary file just before the rename.
 */
class WorkoutLibrary(private val directory: Path, private val beforeMove: (Path) -> Unit = {}) {
    /** A file that was not loaded, and why. */
    data class Skipped(val file: String, val reason: String)

    /** The workouts by name, and the files that could not be read. */
    data class Contents(
        val workouts: List<StructuredWorkout> = emptyList(),
        val skipped: List<Skipped> = emptyList()
    )

    /** Every readable workout, sorted by name; partial files of a killed save are removed. */
    fun load(): Contents = synchronized(LOCK) {
        if (!Files.isDirectory(directory)) return Contents()
        removeIncomplete()
        val workouts = mutableListOf<StructuredWorkout>()
        val skipped = mutableListOf<Skipped>()
        directory.listDirectoryEntries("*$SUFFIX")
            .filter { it.isRegularFile() && !it.name.startsWith(".") }
            .sortedBy { it.name }
            .forEach { file ->
                when (val read = read(file)) {
                    is Read.Loaded -> workouts += read.workout
                    is Read.Failed -> skipped += Skipped(file.name, read.reason)
                }
            }
        Contents(workouts.sortedWith(BY_NAME), skipped)
    }

    /** Adds or replaces the workout with the same id. Throws [IOException] when nothing was stored. */
    fun save(workout: StructuredWorkout) = synchronized(LOCK) {
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, INCOMING_PREFIX, INCOMING_SUFFIX)
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE).use { channel ->
                val bytes = ByteBuffer.wrap(encode(workout).toByteArray(Charsets.UTF_8))
                while (bytes.hasRemaining()) channel.write(bytes)
                channel.force(true)
            }
            beforeMove(temp)
            moveIntoPlace(temp, directory.resolve(fileName(workout.id)))
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** True when the workout was there and is now gone. */
    fun delete(id: String): Boolean = synchronized(LOCK) {
        Files.deleteIfExists(directory.resolve(fileName(id)))
    }

    /**
     * Adds the workout of the pre-library settings ([legacy], the #24 interval template migrated by #152) the
     * first time the library is used, unless a workout with its id is already there. Later calls do nothing,
     * so a migrated workout the runner deleted never comes back. True when it was added.
     */
    fun migrateOnce(legacy: StructuredWorkout?): Boolean = synchronized(LOCK) {
        val marker = directory.resolve(MIGRATED_MARKER)
        if (Files.exists(marker)) return false
        val added = legacy != null && !Files.exists(directory.resolve(fileName(legacy.id)))
        if (added) save(checkNotNull(legacy))
        // A death before the marker repeats the check above, which then finds the saved file.
        Files.createDirectories(directory)
        Files.write(marker, ByteArray(0))
        added
    }

    private sealed interface Read {
        data class Loaded(val workout: StructuredWorkout) : Read
        data class Failed(val reason: String) : Read
    }

    private fun read(file: Path): Read = try {
        val workout = decode(file.readText())
        if (fileName(workout.id) == file.name) {
            Read.Loaded(workout)
        } else {
            // Delete works by id: a workout stored under another name could never be deleted.
            Read.Failed("id ${workout.id} does not match the file name")
        }
    } catch (e: SerializationException) {
        Read.Failed("not a workout: ${e.message.orEmpty().lineSequence().first()}")
    } catch (e: IllegalArgumentException) {
        // The model's own validation (empty steps, bad ranges) also lands here.
        Read.Failed("invalid workout: ${e.message.orEmpty().lineSequence().first()}")
    } catch (e: IOException) {
        Read.Failed("unreadable: ${e.message}")
    }

    /** Temporary files of a save that never reached its rename (the process was killed). */
    private fun removeIncomplete() {
        directory.listDirectoryEntries("$INCOMING_PREFIX*$INCOMING_SUFFIX")
            .forEach(Files::deleteIfExists)
    }

    private fun moveIntoPlace(temp: Path, target: Path) {
        try {
            Files.move(
                temp,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (@Suppress("SwallowedException") e: AtomicMoveNotSupportedException) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        /** One library per app: the activity and a phone listener must not interleave their writes. */
        private val LOCK = Any()
        private const val SUFFIX = ".json"
        private const val INCOMING_PREFIX = ".incoming-"
        private const val INCOMING_SUFFIX = ".part"
        private const val MIGRATED_MARKER = ".legacy-migrated"
        private const val HASH_HEX_CHARS = 32
        private const val MAX_PLAIN_ID = 64
        private val SAFE_ID = Regex("[A-Za-z0-9_-]+")
        private val BY_NAME = compareBy<StructuredWorkout, String>(String.CASE_INSENSITIVE_ORDER) {
            it.name
        }.thenBy { it.id }

        /** `<id>.json` for plain ids, otherwise a stable hash of the id (`w-<hex>.json`). */
        fun fileName(id: String): String {
            val plain = id.length <= MAX_PLAIN_ID && SAFE_ID.matches(id) && !id.startsWith("w-")
            if (plain) return "$id$SUFFIX"
            val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }.take(HASH_HEX_CHARS)
            return "w-$hex$SUFFIX"
        }

        fun encode(workout: StructuredWorkout): String = ModelJson.json.encodeToString(
            StructuredWorkout.serializer(),
            workout
        )

        fun decode(text: String): StructuredWorkout =
            ModelJson.json.decodeFromString(StructuredWorkout.serializer(), text)
    }
}
