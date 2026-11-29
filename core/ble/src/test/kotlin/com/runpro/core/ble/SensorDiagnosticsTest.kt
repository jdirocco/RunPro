package com.runpro.core.ble

import com.runpro.core.model.HeartRate
import com.runpro.core.model.HeartRateSample
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId
import com.runpro.core.model.Timestamp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SensorDiagnosticsTest {
    private val diagnostics = SensorDiagnostics()

    @Test
    fun `every source that delivered appears with the age of its last sample`() {
        diagnostics.onSample(hr(SourceId.HEALTH_SERVICES, 1_000))
        diagnostics.onSample(hr(SourceId.HEALTH_SERVICES, 2_000))
        diagnostics.onSample(hr(STRAP, 2_500))
        val rows = diagnostics.snapshot(nowMillis = 3_000)
        val wrist = rows.single { it.source == SourceId.HEALTH_SERVICES }
        assertEquals(1_000, wrist.lastSampleAgeMillis)
        assertEquals(2, wrist.samples)
        assertEquals(SourceState.RECEIVING, wrist.state)
        assertNull(wrist.link)
        assertEquals(500, rows.single { it.source == STRAP }.lastSampleAgeMillis)
    }

    @Test
    fun `a late batched sample never makes the last sample older`() {
        diagnostics.onSample(hr(SourceId.HEALTH_SERVICES, 5_000))
        diagnostics.onSample(hr(SourceId.HEALTH_SERVICES, 1_000))
        assertEquals(0, diagnostics.snapshot(5_000).single().lastSampleAgeMillis)
    }

    @Test
    fun `a source without samples for five seconds is silent`() {
        diagnostics.onSample(hr(SourceId.HEALTH_SERVICES, 1_000))
        assertEquals(SourceState.RECEIVING, diagnostics.snapshot(6_000).single().state)
        assertEquals(SourceState.SILENT, diagnostics.snapshot(6_001).single().state)
    }

    @Test
    fun `GPS events say whether the location provider has a fix`() {
        val source = SourceId.FUSED_LOCATION
        diagnostics.onEvent(SensorEvent.GpsAcquired(at(1_000), source))
        assertEquals(true, diagnostics.snapshot(1_000).single().gpsFix)
        assertEquals(SourceState.NO_DATA, diagnostics.snapshot(1_000).single().state)
        diagnostics.onEvent(SensorEvent.GpsLost(at(2_000), source))
        val row = diagnostics.snapshot(2_000).single()
        assertEquals(false, row.gpsFix)
        assertEquals("gps_lost", row.lastEvent)
    }

    @Test
    fun `a BLE link gives its state, RSSI, drops and reconnects, paired sensors first`() {
        diagnostics.onSample(hr(SourceId.HEALTH_SERVICES, 1_000))
        diagnostics.onEvent(SensorEvent.Disconnected(at(1_500), STRAP, 133))
        diagnostics.onBleLinks(
            listOf(
                BleLinkStatus(
                    SENSOR,
                    BleConnectionState.BACKOFF,
                    rssi = -71,
                    drops = 2,
                    reconnects = 1,
                    batteryPercent = 84
                )
            )
        )
        val rows = diagnostics.snapshot(2_000)
        assertEquals(listOf(STRAP, SourceId.HEALTH_SERVICES), rows.map { it.source })
        val strap = rows.first()
        assertEquals("Strap", strap.name)
        assertEquals(BleConnectionState.BACKOFF, strap.link)
        assertEquals(-71, strap.rssi)
        assertEquals(84, strap.batteryPercent)
        assertEquals(2, strap.drops)
        assertEquals(1, strap.reconnects)
        assertEquals("sensor_disconnected status=133", strap.lastEvent)
        assertNull(strap.lastSampleAgeMillis)
    }

    @Test
    fun `reset forgets the previous run`() {
        diagnostics.onSample(hr(SourceId.HEALTH_SERVICES, 1_000))
        diagnostics.onBleLinks(listOf(BleLinkStatus(SENSOR, BleConnectionState.STREAMING)))
        diagnostics.reset()
        assertTrue(diagnostics.snapshot(2_000).isEmpty())
    }

    @Test
    fun `samples from many threads are all counted`() {
        val pool = Executors.newFixedThreadPool(4)
        val done = CountDownLatch(4)
        repeat(4) { thread ->
            pool.execute {
                repeat(1_000) {
                    diagnostics.onSample(hr(SourceId.ble("AA:BB:CC:DD:EE:0$thread"), it.toLong()))
                }
                done.countDown()
            }
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(List(4) { 1_000L }, diagnostics.snapshot(1_000).map { it.samples })
    }

    private fun at(millis: Long) = Timestamp(millis * 1_000_000, 1_700_000_000_000 + millis)

    private fun hr(source: SourceId, millis: Long) =
        HeartRateSample(at(millis), source, HeartRate(140))

    private companion object {
        val SENSOR = PairedSensor("AA:BB:CC:DD:EE:01", BleSensorKind.HEART_RATE, "Strap")
        val STRAP = SourceId.ble("AA:BB:CC:DD:EE:01")
    }
}
