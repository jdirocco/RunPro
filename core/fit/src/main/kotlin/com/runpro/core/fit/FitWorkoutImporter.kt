package com.runpro.core.fit

import com.garmin.fit.Decode
import com.garmin.fit.File
import com.garmin.fit.FileIdMesg
import com.garmin.fit.FitRuntimeException
import com.garmin.fit.MesgNum
import com.garmin.fit.Sport
import com.garmin.fit.WorkoutMesg
import com.garmin.fit.WorkoutStepMesg
import com.runpro.core.model.workout.StructuredWorkout
import java.io.ByteArrayInputStream

/** A file-level error, or an error at the FIT step's [messageIndex] (not its position in the file). */
data class FitWorkoutImportError(val messageIndex: Int?, val message: String) {
    override fun toString(): String = messageIndex?.let { "Step $it: $message" } ?: message
}

/** An invalid file never exposes a partially imported workout. */
sealed interface FitWorkoutImportResult {
    data class Success(val workout: StructuredWorkout) : FitWorkoutImportResult

    data class Failure(val errors: List<FitWorkoutImportError>) : FitWorkoutImportResult
}

/** Pure JVM FIT workout import using the SDK of ADR 0009. Call from an import worker. */
object FitWorkoutImporter {
    /** [fallbackName] is the share/file title; [id] can preserve the caller's library identity. */
    fun parse(
        bytes: ByteArray,
        fallbackName: String = "Workout",
        id: String? = null
    ): FitWorkoutImportResult {
        val document = FitWorkoutDocument()
        return try {
            require(Decode().checkFileIntegrity(ByteArrayInputStream(bytes))) {
                "FIT file integrity check failed (header or CRC)"
            }
            Decode().read(ByteArrayInputStream(bytes)) { message ->
                when (message.num) {
                    MesgNum.FILE_ID -> document.fileTypes += FileIdMesg(message).type
                    MesgNum.WORKOUT -> document.workouts += WorkoutMesg(message)
                    MesgNum.WORKOUT_STEP -> document.steps += WorkoutStepMesg(message)
                }
            }
            document.finish(fallbackName, id)
        } catch (e: FitRuntimeException) {
            failure("FIT file cannot be decoded: ${e.message}")
        } catch (e: IllegalArgumentException) {
            failure("FIT file cannot be decoded: ${e.message}")
        }
    }

    private fun failure(message: String) =
        FitWorkoutImportResult.Failure(listOf(FitWorkoutImportError(null, message)))
}

private class FitWorkoutDocument {
    val fileTypes = mutableListOf<File?>()
    val workouts = mutableListOf<WorkoutMesg>()
    val steps = mutableListOf<WorkoutStepMesg>()
    private val errors = mutableListOf<FitWorkoutImportError>()

    fun finish(fallbackName: String, id: String?): FitWorkoutImportResult {
        validate()
        val items = FitWorkoutItems()
        val seen = mutableSetOf<Int>()
        for (step in steps.sortedBy { it.messageIndex }) {
            val index = step.messageIndex
            when {
                index == null -> errors += FitWorkoutImportError(null, "Missing step message_index")

                !seen.add(index) ->
                    errors +=
                        FitWorkoutImportError(index, "Duplicate message_index")

                else -> try {
                    items.add(step)
                } catch (e: IllegalArgumentException) {
                    errors += FitWorkoutImportError(index, e.message.orEmpty())
                }
            }
        }
        if (errors.isNotEmpty()) return FitWorkoutImportResult.Failure(errors.toList())
        val name = workouts.single().wktName?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackName.trim().ifEmpty { "Workout" }
        val workoutId = id?.takeIf { it.isNotBlank() }
            ?: name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "workout" }
        return FitWorkoutImportResult.Success(StructuredWorkout(workoutId, name, items.values()))
    }

    private fun validate() {
        if (fileTypes != listOf(File.WORKOUT)) error("Expected one file_id with type WORKOUT")
        if (workouts.size != 1) error("Expected exactly one workout message")
        workouts.singleOrNull()?.let { workout ->
            if (workout.sport != null && workout.sport !in setOf(Sport.RUNNING, Sport.GENERIC)) {
                error("Unsupported workout sport: ${workout.sport}")
            }
            if (workout.numValidSteps != null && workout.numValidSteps != steps.size) {
                error("num_valid_steps does not match workout step count")
            }
        }
        if (steps.isEmpty()) error("Workout has no steps")
    }

    private fun error(message: String) {
        errors += FitWorkoutImportError(null, message)
    }
}
