package com.runpro.wear

import android.app.Application
import android.os.SystemClock
import com.runpro.core.model.Timestamp
import com.runpro.core.recording.exercise.ExerciseCapabilities
import com.runpro.core.recording.exercise.ExerciseController
import com.runpro.core.recording.exercise.ExerciseData
import com.runpro.core.recording.exercise.ExerciseInspection
import com.runpro.core.recording.exercise.ExerciseOwnership
import com.runpro.core.recording.exercise.ExercisePlan
import com.runpro.core.recording.exercise.ExercisePort
import com.runpro.core.recording.exercise.ExercisePortListener
import com.runpro.core.recording.exercise.PlatformExerciseState
import com.runpro.wear.sync.WatchStorage
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowLooper

internal fun awaitRecovery(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (!condition() && System.nanoTime() < deadline) {
        ShadowLooper.idleMainLooper()
        Thread.sleep(10)
    }
    ShadowLooper.idleMainLooper()
    assertTrue("Timed out: $what", condition())
}

/** An exercise that survives service destruction, like the platform process after a kill. */
internal class RecoveryExercise : ExercisePort {
    var active = false
    var starts = 0
    var registrations = 0
    var updates: ExercisePortListener? = null

    fun controller(app: Application) = ExerciseController(
        this,
        { AndroidPermissions.granted(app) },
        { Timestamp(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis()) }
    )

    override fun inspect(done: (Result<ExerciseInspection>) -> Unit) = done(
        Result.success(
            ExerciseInspection(
                ExerciseCapabilities(true, ExerciseData.entries.toSet()),
                if (active) ExerciseOwnership.OURS else ExerciseOwnership.NONE
            )
        )
    )

    override fun setListener(listener: ExercisePortListener) {
        this.updates = listener
        registrations++
        listener.onState(PlatformExerciseState.ACTIVE, null)
    }

    override fun clearListener() {
        updates = null
    }
    override fun prepare(plan: ExercisePlan, done: (Result<Unit>) -> Unit) =
        done(Result.success(Unit))
    override fun start(plan: ExercisePlan, done: (Result<Unit>) -> Unit) {
        starts++
        active = true
        done(Result.success(Unit))
    }
    override fun pause(done: (Result<Unit>) -> Unit) = done(Result.success(Unit))
    override fun resume(done: (Result<Unit>) -> Unit) = done(Result.success(Unit))
    override fun end(done: (Result<Unit>) -> Unit) {
        active = false
        done(Result.success(Unit))
    }
}

internal fun clearRecoveryFiles(app: Application) {
    WatchStorage.journals(app).deleteRecursively()
    WatchStorage.exports(app).deleteRecursively()
    app.getSharedPreferences("journal-boots", Application.MODE_PRIVATE).edit().clear().commit()
}
