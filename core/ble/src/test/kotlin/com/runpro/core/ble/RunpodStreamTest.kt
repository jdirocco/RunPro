package com.runpro.core.ble

import com.runpro.core.model.RunId
import com.runpro.core.model.Timestamp
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.zip.GZIPOutputStream
import kotlin.io.path.fileSize
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunpodStreamTest {
    private val stryd = PairedSensor.of("AA:BB:CC:DD:EE:FF", BleSensorKind.STRYD, name = "Stryd")
    private val footpod = PairedSensor.of("11:22:33:44:55:66", BleSensorKind.FOOTPOD)
    private val start = Timestamp(1_000_000_000L, 1_800_000_000_000L)

    @Test
    fun `round-trips RSC and malformed notifications with raw hex`() {
        val dir = Files.createTempDirectory("runpod-stream-rsc")
        try {
            val runId = RunId("run-123")
            val rscBytes = byteArrayOf(0x07, 0x00, 0x03, 0x5A, 0x6E, 0x00, 0x10, 0x27, 0x00, 0x00)
            val badBytes = byteArrayOf(0x01, 0x02)

            RunpodStream.create(dir, runId, start).use { writer ->
                writer.append(notification(stryd, start, GattUuids.RSC_MEASUREMENT, rscBytes))
                writer.append(notification(stryd, start, GattUuids.RSC_MEASUREMENT, badBytes))
            }

            val segments = RunpodStream.segments(dir, runId)
            assertEquals(listOf("run-123.runpod.jsonl.gz"), segments.map { it.name })
            val contents = RunpodStream.read(segments.single())
            assertEquals(runId, contents.runId)
            assertFalse(contents.truncated)
            assertEquals(2, contents.notifications.size)

            val first = contents.notifications[0]
            assertEquals("0700035a6e0010270000", first.rawHex)
            assertNull(first.parseError)
            val rsc = assertNotNull(first.rsc)
            assertEquals(3.0, rsc.speedMps, 1e-6)
            assertEquals(90, rsc.cadenceStridesPerMin)
            assertEquals(180.0, rsc.cadenceStepsPerMin, 1e-6)
            assertEquals(1.1, rsc.strideLengthMeters!!, 1e-6)
            assertEquals(1000.0, rsc.totalDistanceMeters!!, 1e-6)
            assertEquals("RUNNING", rsc.motion)

            val second = contents.notifications[1]
            assertEquals("0102", second.rawHex)
            assertNotNull(second.parseError)
            assertNull(second.rsc)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `round-trips CyclingPower with all optional fields`() {
        val dir = Files.createTempDirectory("runpod-stream-power")
        try {
            val runId = RunId("run-power")
            val powerMeasurement = CyclingPowerMeasurement(
                instantaneousPowerWatts = 275,
                pedalPowerBalance = PedalPowerBalance(51.5, BalanceReference.LEFT),
                accumulatedTorque = AccumulatedTorque(640, TorqueSource.CRANK),
                wheelRevolutions = WheelRevolutions(1234L, 4096),
                crankRevolutions = CrankRevolutions(567, 2048),
                extremeForceNewtons = ExtremeValues(450, 120),
                extremeTorque32 = ExtremeValues(800, 200),
                extremeAnglesDegrees = ExtremeValues(180, 10),
                topDeadSpotAngleDegrees = 5,
                bottomDeadSpotAngleDegrees = 185,
                accumulatedEnergyKilojoules = 42,
                offsetCompensation = true
            )
            RunpodStream.create(dir, runId, start).use { writer ->
                writer.append(
                    RunpodNotification.from(
                        BleRawNotification(
                            time = start,
                            sensor = stryd,
                            sessionId = 1L,
                            characteristic = GattUuids.CYCLING_POWER_MEASUREMENT,
                            rawBytes = byteArrayOf(0x00, 0x00, 0x13, 0x01),
                            parsed = ParseResult.Parsed(powerMeasurement)
                        )
                    )
                )
            }
            val power = assertNotNull(
                RunpodStream.read(RunpodStream.segments(dir, runId).single())
                    .notifications.single().power
            )
            assertEquals(275, power.instantaneousPowerWatts)
            assertEquals(51.5, power.pedalPowerBalance!!.percent, 1e-6)
            assertEquals("LEFT", power.pedalPowerBalance.reference)
            assertEquals(20.0, power.accumulatedTorque!!.newtonMeters, 1e-6)
            assertEquals(1234L, power.wheelRevolutions!!.cumulative)
            assertEquals(567, power.crankRevolutions!!.cumulative)
            assertEquals(450, power.extremeForceNewtons!!.maximum)
            assertEquals(200, power.extremeTorque32!!.minimum)
            assertEquals(180, power.extremeAnglesDegrees!!.maximum)
            assertEquals(5, power.topDeadSpotAngleDegrees)
            assertEquals(185, power.bottomDeadSpotAngleDegrees)
            assertEquals(42, power.accumulatedEnergyKilojoules)
            assertTrue(power.offsetCompensation)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `creates numbered segments and tolerates truncated gzip tail`() {
        val dir = Files.createTempDirectory("runpod-stream-segments")
        try {
            val runA = RunId("run-a")
            val rsc = byteArrayOf(0x00, 0x00, 0x02, 0x55)
            RunpodStream.create(dir, runA, start).use {
                it.append(notification(footpod, start, GattUuids.RSC_MEASUREMENT, rsc))
            }
            RunpodStream.create(dir, runA, start).use {
                it.append(notification(footpod, start, GattUuids.RSC_MEASUREMENT, rsc))
            }
            assertEquals(
                listOf("run-a.runpod.jsonl.gz", "run-a.2.runpod.jsonl.gz"),
                RunpodStream.segments(dir, runA).map { it.name }
            )

            val gzipBytes = ByteArrayOutputStream().apply {
                GZIPOutputStream(this, true).use { gz ->
                    gz.write(
                        (
                            """{"type":"header","version":1,"runId":"run-c",""" +
                                """"startedAtElapsedNanos":100,"startedAtWallMillis":1000}""" +
                                "\n"
                            ).toByteArray()
                    )
                    gz.write(
                        (
                            """{"type":"notification","elapsedNanos":200,"wallMillis":2000,""" +
                                """"source":"ble:11:22:33:44:55:66","sensorKind":"FOOTPOD",""" +
                                """"sessionId":1,"characteristic":"c","rawHex":"0000"}""" +
                                "\n"
                            ).toByteArray()
                    )
                    gz.flush()
                }
            }.toByteArray()
            val truncatedPath = dir.resolve("run-c.runpod.jsonl.gz")
            Files.write(truncatedPath, gzipBytes.copyOf(gzipBytes.size - 4))
            val truncated = RunpodStream.read(truncatedPath)
            assertTrue(truncated.truncated)
            assertEquals(1, truncated.notifications.size)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `prunes oldest segments while preserving kept run`() {
        val dir = Files.createTempDirectory("runpod-stream-prune")
        try {
            val runA = RunId("run-a")
            val runB = RunId("run-b")
            val rsc = byteArrayOf(0x00, 0x00, 0x02, 0x55)
            RunpodStream.create(dir, runA, start).use {
                it.append(notification(footpod, start, GattUuids.RSC_MEASUREMENT, rsc))
            }
            RunpodStream.create(dir, runB, start).use { writer ->
                repeat(20) { i ->
                    writer.append(
                        notification(
                            footpod,
                            Timestamp(i.toLong(), i.toLong()),
                            GattUuids.RSC_MEASUREMENT,
                            rsc
                        )
                    )
                }
            }
            val old = RunpodStream.segments(dir, runB).single()
            Files.setLastModifiedTime(old, FileTime.from(Instant.ofEpochSecond(10)))
            Files.setLastModifiedTime(
                RunpodStream.segments(dir, runA).single(),
                FileTime.from(Instant.ofEpochSecond(20))
            )

            val maxBytes = RunpodStream.segments(dir, runA).sumOf(Path::fileSize)
            val deleted = RunpodStream.prune(dir, maxBytes = maxBytes, keep = runA)
            assertEquals(listOf(old), deleted)
            assertTrue(Files.exists(RunpodStream.segments(dir, runA).single()))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun notification(
        sensor: PairedSensor,
        time: Timestamp,
        characteristic: java.util.UUID,
        bytes: ByteArray
    ) = RunpodNotification.from(
        BleRawNotification(
            time = time,
            sensor = sensor,
            sessionId = 1L,
            characteristic = characteristic,
            rawBytes = bytes,
            parsed = GattParsers.parse(characteristic, bytes)
        )
    )
}
