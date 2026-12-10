package com.runpro.core.sync

import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutParseError
import com.runpro.core.model.workout.WorkoutParseResult
import com.runpro.core.model.workout.WorkoutTextParser
import com.runpro.core.model.workout.WorkoutTextWriter
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * The phone's authored workouts (#226, ADR 0038): one `<id>.txt` file of workout text per workout in
 * [directory]. The text is the source of truth, kept verbatim even while it has errors, so a draft is never
 * lost. A save writes a temporary file, forces it to storage and renames it into place: a killed process
 * leaves the old or the new text, never half of it. Ids are slugs (`[a-z0-9-]`, at most [MAX_ID] characters)
 * fixed at creation, so renaming a workout keeps its watch item. Disk work: call on a worker thread.
 *
 * [beforeMove] is a test hook called with the temporary file just before the rename.
 */
class WorkoutSourceLibrary(
    private val directory: Path,
    private val beforeMove: (Path) -> Unit = {}
) {
    /** One stored workout text. */
    data class Entry(val id: String, val text: String) {
        fun parse(): WorkoutParseResult = WorkoutTextParser.parse(text, id = id)
    }

    /** Every stored text, in file name order; partial files of a killed save are removed. */
    fun list(): List<Entry> = synchronized(LOCK) {
        if (!Files.isDirectory(directory)) return emptyList()
        directory.listDirectoryEntries(
            "$INCOMING_PREFIX*$INCOMING_SUFFIX"
        ).forEach(Files::deleteIfExists)
        directory.listDirectoryEntries("*$SUFFIX")
            .filter { it.isRegularFile() && isValidId(it.name.removeSuffix(SUFFIX)) }
            .sortedBy { it.name }
            .map { Entry(it.name.removeSuffix(SUFFIX), it.readText()) }
    }

    fun get(id: String): Entry? = synchronized(LOCK) {
        val file = file(id)
        if (Files.isRegularFile(file)) Entry(id, file.readText()) else null
    }

    /** Stores [text] as workout [id], replacing it. Throws [IOException] when nothing was stored. */
    fun save(id: String, text: String) = synchronized(LOCK) {
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, INCOMING_PREFIX, INCOMING_SUFFIX)
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE).use { channel ->
                val bytes = ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8))
                while (bytes.hasRemaining()) channel.write(bytes)
                channel.force(true)
            }
            beforeMove(temp)
            try {
                Files.move(
                    temp,
                    file(id),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (@Suppress("SwallowedException") e: AtomicMoveNotSupportedException) {
                Files.move(temp, file(id), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** True when the workout was there and is now gone. */
    fun delete(id: String): Boolean = synchronized(LOCK) { Files.deleteIfExists(file(id)) }

    /** A new id from [name] that no stored workout uses (`easy`, `easy-2`, ...). */
    fun newId(name: String, taken: Set<String> = emptySet()): String = synchronized(LOCK) {
        val base = WorkoutTextParser.slug(name).take(MAX_ID - SUFFIX_ROOM).trim('-').ifEmpty {
            "workout"
        }
        generateSequence(1) { it + 1 }
            .map { if (it == 1) base else "$base-$it" }
            .first { it !in taken && !Files.exists(file(it)) }
    }

    private fun file(id: String): Path {
        require(isValidId(id)) { "Invalid workout id '$id'" }
        return directory.resolve("$id$SUFFIX")
    }

    companion object {
        const val MAX_ID = 64
        private const val SUFFIX_ROOM = 8
        private const val SUFFIX = ".txt"
        private const val INCOMING_PREFIX = ".incoming-"
        private const val INCOMING_SUFFIX = ".part"
        private val ID = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
        private val LOCK = Any()

        fun isValidId(id: String): Boolean = id.length <= MAX_ID && ID.matches(id)
    }
}

/**
 * The phone Workouts tab (#226, ADR 0038) without Android: the text library, imports from Share/Open-with,
 * sending to the watch through [sender] (`/runpro/workouts/<id>`) and multi-select delete from both devices.
 * Workouts sent before the library existed are adopted as text the first time the list is read.
 */
class PhoneWorkouts(
    private val library: WorkoutSourceLibrary,
    private val sender: PhoneWorkoutSender
) {
    /** Whether the watch has this workout, and whether it is the current text. */
    enum class WatchState { NOT_SENT, ON_WATCH, CHANGED }

    /** One library workout: [workout] is null while the text has [errors]. */
    data class Item(
        val id: String,
        val text: String,
        val name: String,
        val workout: StructuredWorkout?,
        val errors: List<WorkoutParseError>,
        val watch: WatchState
    ) {
        fun parse(): WorkoutParseResult = WorkoutSourceLibrary.Entry(id, text).parse()
    }

    sealed interface SendResult {
        data class Sent(val workout: StructuredWorkout) : SendResult

        data class Failed(val workout: StructuredWorkout, val reason: String) : SendResult

        /** The text has errors: nothing was sent. */
        data class Invalid(val id: String, val errors: List<WorkoutParseError>) : SendResult
    }

    sealed interface DeleteResult {
        data class Deleted(val id: String, val fromWatch: Boolean) : DeleteResult

        /** The watch copy could not be deleted: the phone keeps the workout so the delete can be retried. */
        data class Failed(val id: String, val reason: String) : DeleteResult
    }

    /** Every workout by name, after adopting sent workouts the library does not have yet. */
    fun items(): List<Item> {
        val sent = sender.sentWorkouts().associateBy { it.id }
        val stored = library.list().map { it.id }.toSet()
        sent.values
            .filter { it.id !in stored && WorkoutSourceLibrary.isValidId(it.id) }
            .forEach { library.save(it.id, WorkoutTextWriter.write(it)) }
        return library.list()
            .map { item(it, sent[it.id]) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Item::name).thenBy { it.id })
    }

    fun item(id: String): Item? = library.get(id)?.let { entry ->
        item(entry, sender.sentWorkouts().firstOrNull { it.id == id })
    }

    /** Saves [text] as workout [id], or as a new workout when [id] is null. Returns the id. */
    fun save(id: String?, text: String): String {
        val target = id ?: library.newId(nameOf(text))
        library.save(target, text)
        return target
    }

    /**
     * Adds shared workout text; without a `name:` line [fallbackName] (file name or share title) becomes one.
     * Sharing the same text again returns the workout already there.
     */
    fun importText(text: String, fallbackName: String): String {
        val named = withName(text, fallbackName)
        return library.list().firstOrNull { it.text == named }?.id ?: save(null, named)
    }

    /** Adds a workout that has no text (a FIT workout file), written as text. */
    fun importWorkout(workout: StructuredWorkout): String =
        importText(WorkoutTextWriter.write(workout), workout.name)

    /** Sends the current text of [id] to the watch; null when there is no such workout. */
    fun send(id: String): SendResult? {
        val entry = library.get(id) ?: return null
        return when (val result = entry.parse()) {
            is WorkoutParseResult.Failure -> SendResult.Invalid(id, result.errors)

            is WorkoutParseResult.Success -> when (val outcome = sender.send(result.workout)) {
                is PhoneWorkoutSender.SendOutcome.Sent -> SendResult.Sent(outcome.workout)

                is PhoneWorkoutSender.SendOutcome.Failed -> SendResult.Failed(
                    outcome.workout,
                    outcome.reason
                )
            }
        }
    }

    /**
     * Deletes [ids] from both devices. A workout on the watch is deleted there first (`DataClient` delete), and
     * from the phone only when that worked.
     */
    fun delete(ids: Collection<String>): List<DeleteResult> {
        val sent = sender.sentWorkouts().map { it.id }.toSet()
        return ids.map { id ->
            val onWatch = id in sent
            val watchFailure = if (onWatch) {
                sender.deleteFromWatch(id) as? PhoneWorkoutSender.DeleteOutcome.Failed
            } else {
                null
            }
            if (watchFailure != null) {
                DeleteResult.Failed(id, watchFailure.reason)
            } else {
                library.delete(id)
                DeleteResult.Deleted(id, fromWatch = onWatch)
            }
        }
    }

    private fun item(entry: WorkoutSourceLibrary.Entry, sent: StructuredWorkout?): Item {
        val result = entry.parse()
        val workout = (result as? WorkoutParseResult.Success)?.workout
        return Item(
            id = entry.id,
            text = entry.text,
            name = workout?.name ?: nameOf(entry.text).ifEmpty { WorkoutTextParser.DEFAULT_NAME },
            workout = workout,
            errors = (result as? WorkoutParseResult.Failure)?.errors.orEmpty(),
            watch = when {
                sent == null -> WatchState.NOT_SENT
                sent == workout -> WatchState.ON_WATCH
                else -> WatchState.CHANGED
            }
        )
    }

    private companion object {
        val NAME = Regex("""^\s*name\s*:(.*)$""", RegexOption.IGNORE_CASE)

        /** The `name:` value of the first non-blank line, or empty. */
        fun nameOf(text: String): String = text.lineSequence().firstOrNull { it.isNotBlank() }
            ?.let { NAME.matchEntire(it)?.groupValues?.get(1)?.trim() }
            .orEmpty()

        fun withName(text: String, fallbackName: String): String {
            val name = fallbackName.trim().replace(Regex("""\s+"""), " ")
            return if (nameOf(text).isNotEmpty() || name.isEmpty() ||
                name == WorkoutTextParser.DEFAULT_NAME
            ) {
                text
            } else {
                "name: $name\n$text"
            }
        }
    }
}
