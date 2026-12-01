package com.runpro.wear.workouts

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutStep
import com.runpro.core.recording.EngineInput
import com.runpro.core.recording.RecordingStateMachine
import com.runpro.core.sync.WorkoutLibrary
import com.runpro.core.sync.WorkoutSyncProtocol
import com.runpro.wear.sync.WatchStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Watch-side Data Layer listener for shared workouts (#154). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutSyncListenerServiceTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val workout = StructuredWorkout(
        id = "tempo-20m",
        name = "Tempo 20m",
        items = listOf(WorkoutStep(end = StepEnd.Time(1200)))
    )

    @Before
    fun setUp() {
        WatchStorage.workouts(context).deleteRecursively()
    }

    @Test
    fun `manifest routes Data Layer workout paths to WorkoutSyncListenerService only`() {
        val pm = context.packageManager
        val matching = Intent(
            DataClient.ACTION_DATA_CHANGED,
            Uri.parse("wear://phone-node/runpro/workouts/tempo-20m")
        ).setPackage(context.packageName)
        val resolved = requireNotNull(pm.resolveService(matching, 0))
        assertEquals(WorkoutSyncListenerService::class.java.name, resolved.serviceInfo.name)

        val unrelated = Intent(
            DataClient.ACTION_DATA_CHANGED,
            Uri.parse("wear://phone-node/runpro/other/item")
        ).setPackage(context.packageName)
        assertNull(pm.resolveService(unrelated, 0))
    }

    @Test
    fun `changed and deleted events update the watch library and reject unknown schema versions`() {
        val library = WorkoutLibrary(WatchStorage.workouts(context).toPath())
        val path = WorkoutSyncProtocol.pathFor(workout.id)

        val saved = WorkoutSyncListenerService.applyDataEvents(
            listOf(fakeEvent(DataEvent.TYPE_CHANGED, path, WorkoutSyncProtocol.encode(workout))),
            library
        )
        assertTrue(saved)
        assertEquals(listOf(workout), library.load().workouts)

        // An unknown schema version is rejected without crashing or altering the stored workout.
        val unknownVersion = """{"schemaVersion":99,"workout":${WorkoutLibrary.encode(workout)}}"""
            .toByteArray(Charsets.UTF_8)
        val rejected = WorkoutSyncListenerService.applyDataEvents(
            listOf(fakeEvent(DataEvent.TYPE_CHANGED, path, unknownVersion)),
            library
        )
        assertFalse(rejected)
        assertEquals(listOf(workout), library.load().workouts)

        // Deletion propagates cleanly.
        val deleted = WorkoutSyncListenerService.applyDataEvents(
            listOf(fakeEvent(DataEvent.TYPE_DELETED, path, null)),
            library
        )
        assertTrue(deleted)
        assertTrue(library.load().workouts.isEmpty())
    }

    @Test
    fun `syncing an update or deletion never affects a structured run in progress`() {
        val library = WorkoutLibrary(WatchStorage.workouts(context).toPath())
        val path = WorkoutSyncProtocol.pathFor(workout.id)
        library.save(workout)

        val machine = RecordingStateMachine()
        machine.handle(EngineInput.ConfigureWorkout(WorkoutSettings(structuredWorkout = workout)))
        machine.handle(EngineInput.Prepare(Timestamp(0, 0)))
        machine.handle(EngineInput.Start(Timestamp(0, 0)))

        val replacement = workout.copy(name = "Replaced from phone")
        WorkoutSyncListenerService.applyDataEvents(
            listOf(
                fakeEvent(
                    DataEvent.TYPE_CHANGED,
                    path,
                    WorkoutSyncProtocol.encode(replacement)
                )
            ),
            library
        )
        assertEquals(listOf(replacement), library.load().workouts)
        assertEquals(workout, machine.state.workoutSettings.structuredWorkout)
        assertEquals(workout.name, machine.state.workout?.workoutName)

        WorkoutSyncListenerService.applyDataEvents(
            listOf(fakeEvent(DataEvent.TYPE_DELETED, path, null)),
            library
        )
        assertTrue(library.load().workouts.isEmpty())
        assertEquals(workout, machine.state.workoutSettings.structuredWorkout)
    }

    private fun fakeEvent(type: Int, path: String, payload: ByteArray?): DataEvent {
        val uri = Uri.parse("wear://phone-node$path")
        val item = object : DataItem {
            override fun getUri(): Uri = uri
            override fun getData(): ByteArray? = payload
            override fun setData(data: ByteArray?): DataItem = this
            override fun getAssets(): MutableMap<String, DataItemAsset> = mutableMapOf()
            override fun freeze(): DataItem = this
            override fun isDataValid(): Boolean = true
        }
        return object : DataEvent {
            override fun getDataItem(): DataItem = item
            override fun getType(): Int = type
            override fun freeze(): DataEvent = this
            override fun isDataValid(): Boolean = true
        }
    }
}
