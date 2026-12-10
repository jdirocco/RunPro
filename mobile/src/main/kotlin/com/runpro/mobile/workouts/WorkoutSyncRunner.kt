package com.runpro.mobile.workouts

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.runpro.core.sync.PhoneWorkoutSender
import com.runpro.core.sync.PhoneWorkouts
import com.runpro.core.sync.WorkoutDataTransport
import com.runpro.core.sync.WorkoutLibrary
import com.runpro.core.sync.WorkoutSourceLibrary
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * Runs workout import, Data Layer put/delete and sent-list storage on one background thread, keeping
 * the main thread free of disk and Play services I/O (#154).
 */
object WorkoutSyncRunner {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "runpro-workout-sync").apply { isDaemon = true }
    }

    /** Where the Workouts tab runs I/O and transfer work; tests replace it to run inline. */
    internal var dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    /** Builds the sender; tests replace it with one backed by a fake [WorkoutDataTransport]. */
    internal var senderFactory: (Context) -> PhoneWorkoutSender = ::defaultSender

    /** Phone-side record of workouts sent to the watch (`files/sent-workouts`). */
    fun sentDir(context: Context): File = File(context.filesDir, "sent-workouts")

    fun sender(context: Context): PhoneWorkoutSender = senderFactory(context.applicationContext)

    /** The phone's authored workout texts (`files/workouts`, #226). */
    fun libraryDir(context: Context): File = File(context.filesDir, "workouts")

    /** Library, import, watch sync and delete of the Workouts tab (#226). Call its methods on [dispatcher]. */
    fun workouts(context: Context): PhoneWorkouts = PhoneWorkouts(
        WorkoutSourceLibrary(libraryDir(context.applicationContext).toPath()),
        sender(context)
    )

    private fun defaultSender(context: Context): PhoneWorkoutSender = PhoneWorkoutSender(
        sentLibrary = WorkoutLibrary(sentDir(context).toPath()),
        transport = DataLayerWorkoutTransport(context)
    )
}

/** [WorkoutDataTransport] backed by Wearable `DataClient` items at `/runpro/workouts/<key>` (ADR 0010). */
internal class DataLayerWorkoutTransport(context: Context) : WorkoutDataTransport {
    private val dataClient = Wearable.getDataClient(context.applicationContext)

    override fun put(path: String, payload: ByteArray) {
        val request = PutDataRequest.create(path)
            .setData(payload)
            .setUrgent()
        await(dataClient.putDataItem(request))
    }

    override fun delete(path: String) {
        val uri = PutDataRequest.create(path).uri
        await(dataClient.deleteDataItems(uri, DataClient.FILTER_LITERAL))
    }

    private fun <T> await(task: Task<T>): T = try {
        Tasks.await(task, CALL_TIMEOUT_S, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        throw IOException("Data Layer call failed", e.cause ?: e)
    } catch (e: TimeoutException) {
        throw IOException("Data Layer call timed out", e)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("Interrupted", e)
    }

    private companion object {
        const val CALL_TIMEOUT_S = 30L
    }
}
