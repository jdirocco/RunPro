package com.runpro.wear

import android.Manifest
import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.ble.BleConnectionState
import com.runpro.core.ble.BleSensorKind
import com.runpro.core.ble.GattUuids
import com.runpro.core.ble.PairedSensor
import com.runpro.core.ble.RunpodStream
import com.runpro.core.model.HeartRate
import com.runpro.core.model.Metric
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.SourcePriorities
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RunPhase
import com.runpro.core.recording.service.ServiceCommand
import com.runpro.wear.ble.FakeGattPort
import com.runpro.wear.ble.WatchBle
import com.runpro.wear.sync.WatchStorage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The service connects the paired strap for the run and feeds its heart rate to the engine (#17). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingServiceBleTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val ports = CopyOnWriteArrayList<FakeGattPort>()
    private var controller: ServiceController<RecordingService>? = null
    private lateinit var binder: RecordingService.LocalBinder

    @After
    fun destroy() {
        controller?.destroy()
        WatchStorage.sensorLog(app).deleteRecursively()
        WatchStorage.runpod(app).deleteRecursively()
    }

    private fun create(sensors: List<PairedSensor> = listOf(STRAP)): RecordingService {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACTIVITY_RECOGNITION,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        val controller = Robolectric.buildService(RecordingService::class.java)
        this.controller = controller
        val service = controller.get()
        service.createBle = { looper ->
            WatchBle(
                app,
                looper,
                clock = {
                    Timestamp(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())
                },
                sensors = { sensors },
                allowed = { true },
                ports = { _, events, post -> FakeGattPort(events, post).also { ports += it } }
            )
        }
        controller.create()
        binder = service.onBind(null) as RecordingService.LocalBinder
        return service
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue("$what: ${binder.state.value}", condition())
    }

    @Test
    fun `a run streams the strap's heart rate and a dropout never stops it`() {
        val service = create()
        assertTrue(ports.isEmpty())
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running") { binder.state.value.phase == RunPhase.RUNNING }
        await("strap connected") { ports.size == 1 && ports.single().requests.size >= 3 }

        val strap = ports.single()
        await("strap heart rate") {
            strap.notify(byteArrayOf(0x00, 0x8C.toByte()))
            binder.state.value.current.heartRate == HeartRate(140)
        }
        assertEquals(STRAP.source, binder.state.value.activeSources[Metric.HEART_RATE])

        strap.drop(133)
        Thread.sleep(100)
        ShadowLooper.idleMainLooper()
        assertEquals(RunPhase.RUNNING, binder.state.value.phase)

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        await("stopped") { binder.state.value.phase == RunPhase.STOPPED }
        await("strap closed") { strap.closed.isNotEmpty() }
    }

    @Test
    fun `the live view shows the strap link and the sensor log records the dropout`() {
        val service = create()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("strap connected") { ports.size == 1 && ports.single().requests.size >= 3 }
        val strap = ports.single()
        await("strap in the live view") {
            strap.notify(byteArrayOf(0x00, 0x8C.toByte()))
            binder.diagnostics.value.firstOrNull()?.let {
                it.source == STRAP.source && it.link == BleConnectionState.STREAMING &&
                    it.samples > 0
            } == true
        }
        assertEquals("Strap", binder.diagnostics.value.first().name)
        await("strap battery in live view") {
            binder.diagnostics.value.firstOrNull()?.batteryPercent == 82
        }

        strap.drop(133)
        val log = WatchStorage.sensorLog(app)
        await("dropout logged") {
            log.listFiles().orEmpty().flatMap { it.readLines() }
                .any { it.contains("${STRAP.source} sensor_disconnected status=133") }
        }
        val lines = log.listFiles().orEmpty().flatMap { it.readLines() }
        // One engine batch may cover the warm-up, so the first phase change can skip PREPARING.
        assertTrue(lines.any { it.contains("phase IDLE -> ") })
        assertTrue(lines.any { it.contains("session=1") && it.contains("-> STREAMING") })
        assertEquals(RunPhase.RUNNING, binder.state.value.phase)
    }

    @Test
    fun `no run means no connection`() {
        create()
        Thread.sleep(100)
        assertTrue(ports.isEmpty())
    }

    @Test
    fun `saved source priorities reach the recording engine on start`() {
        val priorities = SourcePriorities(
            heartRate = SourcePreference.WATCH_FIRST,
            distance = SourcePreference.WATCH_FIRST
        )
        WorkoutPreferences.save(
            app,
            WorkoutSettings(runSettings = RunSettings(sourcePriorities = priorities))
        )
        val service = create()
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running with saved source priorities") {
            binder.state.value.phase == RunPhase.RUNNING &&
                binder.state.value.workoutSettings.runSettings.sourcePriorities == priorities
        }
        WorkoutPreferences.save(app, WorkoutSettings())
    }

    @Test
    fun `stryd notifications are captured into the per-run raw runpod stream`() {
        val service = create(sensors = listOf(STRYD))
        service.onStartCommand(RecordingService.intent(app, ServiceCommand.START), 0, 1)
        await("running") { binder.state.value.phase == RunPhase.RUNNING }
        await("stryd connected") { ports.size == 1 && ports.single().requests.size >= 4 }
        val runId = binder.state.value.run!!.id
        val strydPort = ports.single()

        strydPort.notify(byteArrayOf(0x00, 0x00, 0x03, 0x5A), GattUuids.RSC_MEASUREMENT)
        strydPort.notify(byteArrayOf(0x00, 0x00, 0x10, 0x01), GattUuids.CYCLING_POWER_MEASUREMENT)
        await("stryd power in state") { binder.state.value.current.power?.watts == 272 }

        service.onStartCommand(RecordingService.intent(app, ServiceCommand.STOP), 0, 2)
        await("stopped") { binder.state.value.phase == RunPhase.STOPPED }
        await("runpod file closed") {
            val segments = RunpodStream.segments(WatchStorage.runpod(app).toPath(), runId)
            segments.size == 1 && runCatching { RunpodStream.read(segments.single()) }.isSuccess
        }
        val contents = RunpodStream.read(
            RunpodStream.segments(WatchStorage.runpod(app).toPath(), runId).single()
        )
        assertEquals(2, contents.notifications.size)
        assertEquals("0000035a", contents.notifications[0].rawHex)
        assertEquals(272, contents.notifications[1].power?.instantaneousPowerWatts)
    }

    private companion object {
        val STRAP = PairedSensor("AA:BB:CC:DD:EE:01", BleSensorKind.HEART_RATE, "Strap")
        val STRYD = PairedSensor("AA:BB:CC:DD:EE:03", BleSensorKind.STRYD, "Stryd")
    }
}
