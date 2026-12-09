package com.runpro.wear.health

import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DataTypeAvailability
import androidx.health.services.client.data.ExerciseCapabilities as HsCapabilities
import androidx.health.services.client.data.ExerciseState
import androidx.health.services.client.data.ExerciseType
import androidx.health.services.client.data.ExerciseTypeCapabilities
import androidx.health.services.client.data.HeartRateAccuracy
import androidx.health.services.client.data.IntervalDataPoint
import androidx.health.services.client.data.LocationAccuracy
import androidx.health.services.client.data.LocationAvailability
import androidx.health.services.client.data.LocationData
import androidx.health.services.client.data.SampleDataPoint
import com.runpro.core.model.RunMode
import com.runpro.core.recording.exercise.DataAvailability
import com.runpro.core.recording.exercise.ExerciseCapabilities
import com.runpro.core.recording.exercise.ExerciseData
import com.runpro.core.recording.exercise.ExerciseOwnership
import com.runpro.core.recording.exercise.ExercisePlan
import com.runpro.core.recording.exercise.ExerciseReading
import com.runpro.core.recording.exercise.ExerciseReading.HeartRateQuality
import com.runpro.core.recording.exercise.PlatformExerciseState
import com.runpro.core.recording.service.RunPermission
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HealthServicesMappingTest {
    private val bundle = android.os.Bundle()

    @Test
    fun `data points become raw readings with boot time in nanoseconds`() {
        val metrics = DataPointContainer(
            listOf(
                SampleDataPoint(
                    DataType.HEART_RATE_BPM,
                    142.0,
                    Duration.ofSeconds(10),
                    bundle,
                    HeartRateAccuracy(HeartRateAccuracy.SensorStatus.ACCURACY_HIGH)
                ),
                SampleDataPoint(
                    DataType.LOCATION,
                    LocationData(45.0, 9.0, 120.0, 0.0),
                    Duration.ofSeconds(11),
                    bundle,
                    LocationAccuracy(5.0, 3.0)
                ),
                IntervalDataPoint(
                    DataType.DISTANCE,
                    12.5,
                    Duration.ofSeconds(5),
                    Duration.ofSeconds(11),
                    bundle,
                    null
                ),
                SampleDataPoint(
                    DataType.STEPS_PER_MINUTE,
                    170L,
                    Duration.ofSeconds(11),
                    bundle,
                    null
                )
            )
        )

        assertEquals(
            listOf(
                ExerciseReading.HeartRate(10_000_000_000, 142.0, HeartRateQuality.HIGH),
                ExerciseReading.Location(11_000_000_000, 45.0, 9.0, 120.0, 5.0),
                ExerciseReading.DistanceDelta(5_000_000_000, 11_000_000_000, 12.5),
                ExerciseReading.StepsPerMinute(11_000_000_000, 170)
            ),
            HealthServicesReadings.of(metrics)
        )
    }

    @Test
    fun `Double MAX_VALUE or non-finite altitude is mapped to null`() {
        val metrics = DataPointContainer(
            listOf(
                SampleDataPoint(
                    DataType.LOCATION,
                    LocationData(45.0, 9.0, Double.MAX_VALUE, 0.0),
                    Duration.ofSeconds(1),
                    bundle,
                    LocationAccuracy(5.0, 3.0)
                ),
                SampleDataPoint(
                    DataType.LOCATION,
                    LocationData(45.1, 9.1, Double.NaN, 0.0),
                    Duration.ofSeconds(2),
                    bundle,
                    LocationAccuracy(5.0, 3.0)
                ),
                SampleDataPoint(
                    DataType.LOCATION,
                    LocationData(45.2, 9.2, Double.POSITIVE_INFINITY, 0.0),
                    Duration.ofSeconds(3),
                    bundle,
                    LocationAccuracy(5.0, 3.0)
                ),
                SampleDataPoint(
                    DataType.ABSOLUTE_ELEVATION,
                    Double.MAX_VALUE,
                    Duration.ofSeconds(4),
                    bundle,
                    null
                )
            )
        )

        assertEquals(
            listOf(
                ExerciseReading.Location(1_000_000_000, 45.0, 9.0, null, 5.0),
                ExerciseReading.Location(2_000_000_000, 45.1, 9.1, null, 5.0),
                ExerciseReading.Location(3_000_000_000, 45.2, 9.2, null, 5.0)
            ),
            HealthServicesReadings.of(metrics)
        )
    }

    @Test
    fun `the exercise config requests the planned data, GPS with location and no auto-pause`() {
        val plan = ExercisePlan.of(
            ExerciseCapabilities(runningSupported = true, supported = ExerciseData.entries.toSet()),
            RunPermission.entries.toSet()
        )

        val config = HealthServicesMapping.exerciseConfig(plan)

        assertEquals(ExerciseType.RUNNING, config.exerciseType)
        assertEquals(6, config.dataTypes.size)
        assertTrue(DataType.ABSOLUTE_ELEVATION in config.dataTypes)
        assertTrue(config.isGpsEnabled)
        assertFalse(config.isAutoPauseAndResumeEnabled)
        assertEquals(
            setOf(DataType.HEART_RATE_BPM, DataType.LOCATION),
            HealthServicesMapping.warmUpConfig(plan).dataTypes
        )
    }

    @Test
    fun `capabilities report the treadmill type and its data separately (#218)`() {
        val hs = HsCapabilities(
            mapOf(
                ExerciseType.RUNNING to typeCapabilities(
                    DataType.HEART_RATE_BPM,
                    DataType.LOCATION,
                    DataType.DISTANCE,
                    DataType.ABSOLUTE_ELEVATION
                ),
                ExerciseType.RUNNING_TREADMILL to typeCapabilities(
                    DataType.HEART_RATE_BPM,
                    DataType.DISTANCE,
                    DataType.SPEED,
                    DataType.STEPS_PER_MINUTE
                )
            )
        )

        val mapped = HealthServicesMapping.capabilities(hs)

        assertTrue(mapped.runningSupported)
        assertTrue(mapped.treadmillSupported)
        assertEquals(
            setOf(
                ExerciseData.HEART_RATE,
                ExerciseData.LOCATION,
                ExerciseData.DISTANCE,
                ExerciseData.ELEVATION
            ),
            mapped.supported
        )
        assertEquals(
            setOf(
                ExerciseData.HEART_RATE,
                ExerciseData.DISTANCE,
                ExerciseData.SPEED,
                ExerciseData.STEPS_PER_MINUTE
            ),
            mapped.treadmillData
        )
        val noTreadmill = HealthServicesMapping.capabilities(
            HsCapabilities(mapOf(ExerciseType.RUNNING to typeCapabilities(DataType.HEART_RATE_BPM)))
        )
        assertFalse(noTreadmill.treadmillSupported)
        assertTrue(noTreadmill.treadmillData.isEmpty())
    }

    @Test
    fun `an indoor plan starts and warms up RUNNING_TREADMILL without GPS (#218)`() {
        val plan = ExercisePlan.of(
            ExerciseCapabilities(
                runningSupported = true,
                supported = ExerciseData.entries.toSet(),
                treadmillSupported = true,
                treadmillData = ExerciseData.entries.toSet()
            ),
            RunPermission.entries.toSet(),
            RunMode.INDOOR
        )

        val config = HealthServicesMapping.exerciseConfig(plan)

        assertEquals(ExerciseType.RUNNING_TREADMILL, config.exerciseType)
        assertFalse(config.isGpsEnabled)
        assertFalse(DataType.LOCATION in config.dataTypes)
        assertFalse(DataType.ABSOLUTE_ELEVATION in config.dataTypes)
        assertFalse(config.isAutoPauseAndResumeEnabled)
        val warmUp = HealthServicesMapping.warmUpConfig(plan)
        assertEquals(ExerciseType.RUNNING_TREADMILL, warmUp.exerciseType)
        assertEquals(setOf(DataType.HEART_RATE_BPM), warmUp.dataTypes)
    }

    @Test
    fun `without the treadmill type an indoor plan is RUNNING with GPS off`() {
        val plan = ExercisePlan.of(
            ExerciseCapabilities(runningSupported = true, supported = ExerciseData.entries.toSet()),
            RunPermission.entries.toSet(),
            RunMode.INDOOR
        )

        val config = HealthServicesMapping.exerciseConfig(plan)

        assertEquals(ExerciseType.RUNNING, config.exerciseType)
        assertFalse(config.isGpsEnabled)
        assertFalse(DataType.LOCATION in config.dataTypes)
    }

    private fun typeCapabilities(vararg types: DataType<*, *>) =
        ExerciseTypeCapabilities(types.toSet(), emptyMap(), emptyMap(), false)

    @Test
    fun `availability, ownership, states and end reasons are translated`() {
        assertEquals(
            DataAvailability.AVAILABLE,
            HealthServicesMapping.availability(LocationAvailability.ACQUIRED_UNTETHERED)
        )
        assertEquals(
            DataAvailability.ACQUIRING,
            HealthServicesMapping.availability(LocationAvailability.ACQUIRING)
        )
        assertEquals(
            DataAvailability.OFF_BODY,
            HealthServicesMapping.availability(DataTypeAvailability.UNAVAILABLE_DEVICE_OFF_BODY)
        )
        assertEquals(ExerciseOwnership.OTHER_APP, HealthServicesMapping.ownership(OTHER_APP))
        assertEquals(ExerciseOwnership.OURS, HealthServicesMapping.ownership(OWNED))
        assertEquals(ExerciseOwnership.NONE, HealthServicesMapping.ownership(NONE))
        assertEquals(
            PlatformExerciseState.PAUSED,
            HealthServicesMapping.state(ExerciseState.USER_PAUSED)
        )
        assertEquals(PlatformExerciseState.ENDED, HealthServicesMapping.state(ExerciseState.ENDED))
        assertNull(HealthServicesMapping.state(ExerciseState.USER_PAUSING))
        assertEquals(
            ExerciseData.ELEVATION,
            HealthServicesMapping.exerciseData(DataType.ABSOLUTE_ELEVATION)
        )
        assertEquals(
            com.runpro.core.recording.exercise.ExerciseEndReason.SUPERSEDED,
            HealthServicesMapping.endReason(SUPERSEDED)
        )
    }

    private companion object {
        // ExerciseTrackedStatus and ExerciseEndReason values (their companions are restricted for lint).
        const val OTHER_APP = 1
        const val OWNED = 2
        const val NONE = 3
        const val SUPERSEDED = 5
    }
}
