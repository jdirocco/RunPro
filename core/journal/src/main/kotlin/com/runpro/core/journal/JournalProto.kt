@file:OptIn(ExperimentalSerializationApi::class)
@file:Suppress("MagicNumber") // Field numbers are the wire format.

package com.runpro.core.journal

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoPacked

// Protobuf messages of the journal payload (ADR 0006). They are private to the journal and mapped to the
// model types by JournalCodec, so the wire shape does not follow Kotlin renames. Field numbers and enum codes
// are permanent: never reuse or renumber them; add new fields with new numbers. Code 0 is never a valid enum
// value, so a missing field is detected.

/** One record: exactly one field is set. A record with none of the known fields comes from a newer writer. */
@Serializable
internal class RecordProto(
    @ProtoNumber(1) val runStarted: RunStartedProto? = null,
    @ProtoNumber(2) val samples: SampleBatchProto? = null,
    @ProtoNumber(3) val lap: LapProto? = null,
    @ProtoNumber(4) val pause: PauseProto? = null,
    @ProtoNumber(5) val resume: ResumeProto? = null,
    @ProtoNumber(6) val sourceSwitch: SourceSwitchProto? = null,
    @ProtoNumber(7) val sensorEvent: SensorEventProto? = null,
    @ProtoNumber(8) val runStopped: RunStoppedProto? = null,
    @ProtoNumber(9) val sensorStatus: SensorStatusProto? = null,
    @ProtoNumber(10) val checkpoint: TimeProto? = null,
    @ProtoNumber(11) val imu: ImuBatchProto? = null,
    @ProtoNumber(12) val distanceCalibrated: DistanceCalibratedProto? = null
)

/** The post-run distance calibration (#219): appended once after the run stop. */
@Serializable
internal class DistanceCalibratedProto(
    @ProtoNumber(1) val targetMeters: Double = 0.0,
    @ProtoNumber(2) val factor: Double = 0.0
)

@Serializable
internal class TimeProto(
    @ProtoNumber(1) val elapsedNanos: Long = 0,
    @ProtoNumber(2) val wallMillis: Long = 0
)

@Serializable
internal class RunStartedProto(
    @ProtoNumber(1) val runId: String = "",
    @ProtoNumber(2) val time: TimeProto = TimeProto(),
    @ProtoNumber(3) val workoutJson: String? = null
)

@Serializable
internal class SampleBatchProto(@ProtoNumber(1) val samples: List<SampleProto> = emptyList())

/**
 * One sample; [metric] says which fields are used: [value] for distance (cumulative metres), speed (m/s),
 * cadence (steps/min) and elevation (m); [intValue] for heart rate (bpm) and power (W); [latitude],
 * [longitude], [accuracy] and [altitude] for location; [x], [y], [z] for acceleration (m/s²).
 */
@Serializable
internal class SampleProto(
    @ProtoNumber(1) val metric: Int = 0,
    @ProtoNumber(2) val time: TimeProto = TimeProto(),
    @ProtoNumber(3) val source: String = "",
    @ProtoNumber(4) val value: Double = 0.0,
    @ProtoNumber(5) val intValue: Int = 0,
    @ProtoNumber(6) val latitude: Double = 0.0,
    @ProtoNumber(7) val longitude: Double = 0.0,
    @ProtoNumber(8) val accuracy: Double? = null,
    @ProtoNumber(9) val altitude: Double? = null,
    @ProtoNumber(10) val x: Double = 0.0,
    @ProtoNumber(11) val y: Double = 0.0,
    @ProtoNumber(12) val z: Double = 0.0
)

@Serializable
internal class LapProto(
    @ProtoNumber(1) val time: TimeProto = TimeProto(),
    @ProtoNumber(2) val trigger: Int = 0
)

@Serializable
internal class PauseProto(
    @ProtoNumber(1) val time: TimeProto = TimeProto(),
    @ProtoNumber(2) val reason: Int = 0
)

@Serializable
internal class ResumeProto(@ProtoNumber(1) val time: TimeProto = TimeProto())

@Serializable
internal class SourceSwitchProto(
    @ProtoNumber(1) val time: TimeProto = TimeProto(),
    @ProtoNumber(2) val metric: Int = 0,
    @ProtoNumber(3) val from: String? = null,
    @ProtoNumber(4) val to: String? = null,
    @ProtoNumber(5) val reason: Int = 0
)

/** A sensor adapter's report (model `SensorEvent`). */
@Serializable
internal class SensorEventProto(
    @ProtoNumber(1) val kind: Int = 0,
    @ProtoNumber(2) val time: TimeProto = TimeProto(),
    @ProtoNumber(3) val source: String = "",
    @ProtoNumber(4) val gattStatus: Int? = null
)

@Serializable
internal class RunStoppedProto(
    @ProtoNumber(1) val time: TimeProto = TimeProto(),
    @ProtoNumber(2) val reason: Int = 0
)

/** The engine's sensor decisions (`RunEvent.SensorConnected` / `RunEvent.SensorLost`). */
@Serializable
internal class SensorStatusProto(
    @ProtoNumber(1) val kind: Int = 0,
    @ProtoNumber(2) val time: TimeProto = TimeProto(),
    @ProtoNumber(3) val source: String = "",
    @ProtoNumber(4) val lossReason: Int = 0
)

/**
 * IMU readings of one sensor (ADR 0012). [time] is the first reading. [offsetDeltas] are the differences
 * between consecutive offsets from [time] in microseconds (the first is 0). Each value is quantised to
 * `1 / [unitsPerValue]` of its unit and stored as the difference from the previous reading's quantised
 * value ([x], [y], [z]; the first reading is relative to 0), zigzag encoded (`(n shl 1) xor (n shr 63)`,
 * as protobuf `sint64`: kotlinx `@ProtoType` does not apply to list elements). Packed varints keep a
 * 50 Hz second of running at about 10 bytes a reading.
 */
@Serializable
internal class ImuBatchProto(
    @ProtoNumber(1) val sensor: Int = 0,
    @ProtoNumber(2) val time: TimeProto = TimeProto(),
    @ProtoNumber(3) val source: String = "",
    @ProtoNumber(4) val unitsPerValue: Int = 0,
    @ProtoNumber(5) @ProtoPacked val offsetDeltas: List<Long> = emptyList(),
    @ProtoNumber(6) @ProtoPacked val x: List<Long> = emptyList(),
    @ProtoNumber(7) @ProtoPacked val y: List<Long> = emptyList(),
    @ProtoNumber(8) @ProtoPacked val z: List<Long> = emptyList()
)
