package com.runpro.core.model

import kotlinx.serialization.Serializable

/** Which IMU sensors a run records (a runner setting; ADR 0012). */
@Serializable
enum class ImuMode(val sensors: Set<ImuSensor>) {
    OFF(emptySet()),
    ACCELEROMETER(setOf(ImuSensor.ACCELEROMETER)),
    ACCELEROMETER_AND_GYROSCOPE(setOf(ImuSensor.ACCELEROMETER, ImuSensor.GYROSCOPE));

    companion object {
        val DEFAULT = ACCELEROMETER
    }
}
