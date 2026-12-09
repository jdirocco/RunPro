package com.runpro.core.sync

import com.runpro.core.model.AlertSettings
import com.runpro.core.model.DataField
import com.runpro.core.model.DataScreens
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.HrZoneMethod
import com.runpro.core.model.ImuMode
import com.runpro.core.model.Pace
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.SourcePriorities
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.model.workout.StepEnd
import com.runpro.core.model.workout.StructuredWorkout
import com.runpro.core.model.workout.WorkoutStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Watch configuration snapshot codec and Last-Write-Wins sync (#223, ADR 0038). */
class WatchConfigSyncTest {
    private val custom = WatchConfig(
        runSettings = RunSettings(
            units = DisplayUnits.IMPERIAL,
            profile = UserProfile(
                maxHeartRate = 190,
                restingHeartRate = 48,
                weightKg = 68.5,
                lactateThresholdHeartRate = 172,
                thresholdPace = Pace(250.0)
            ),
            autoPause = true,
            countdownSeconds = 5,
            debugTrace = true,
            hrZoneMethod = HrZoneMethod.LTHR,
            alerts = AlertSettings(
                hrLowBpm = 120,
                hrHighBpm = 175,
                paceFast = Pace(240.0),
                paceSlow = Pace(330.0),
                sensorAlerts = false,
                gpsAlerts = true,
                cooldownSeconds = 60
            ),
            sourcePriorities = SourcePriorities(heartRate = SourcePreference.WATCH_FIRST),
            theme = DisplayTheme.LIGHT,
            keepScreenOn = true,
            runMode = RunMode.INDOOR
        ),
        autoLapMeters = null,
        dataScreens = DataScreens(
            listOf(
                listOf(DataField.TIME, DataField.DISTANCE),
                listOf(DataField.LAP_MAX_POWER)
            )
        ),
        imuMode = ImuMode.ACCELEROMETER_AND_GYROSCOPE
    )

    private fun snapshot(
        config: WatchConfig = custom,
        at: Long = 1_000L,
        origin: ConfigOrigin = ConfigOrigin.PHONE
    ) = WatchConfigSnapshot(config, updatedAtEpochMillis = at, origin = origin)

    private fun payload(
        config: WatchConfig = custom,
        at: Long = 1_000L,
        origin: ConfigOrigin = ConfigOrigin.PHONE
    ) = WatchConfigSyncProtocol.encode(snapshot(config, at, origin))

    // --- Serialization and schema versioning ---

    @Test
    fun `encode and decode round-trip every synced setting`() {
        val bytes = payload(at = 1_765_000_000_000L, origin = ConfigOrigin.WATCH)
        val decoded = assertIs<WatchConfigDecodeResult.Valid>(WatchConfigSyncProtocol.decode(bytes))

        assertEquals(
            snapshot(at = 1_765_000_000_000L, origin = ConfigOrigin.WATCH),
            decoded.snapshot
        )
        assertEquals(WatchConfigSyncProtocol.SCHEMA_VERSION, decoded.snapshot.schemaVersion)
    }

    @Test
    fun `encoding is canonical and carries the envelope fields`() {
        val first = payload().toString(Charsets.UTF_8)
        val second = payload().toString(Charsets.UTF_8)
        assertEquals(first, second)

        assertTrue(
            first.startsWith("""{"schemaVersion":1,"updatedAtEpochMillis":1000,"origin":"PHONE",""")
        )
        // A disabled auto-lap is an explicit null, not an omitted key that would decode as the default.
        assertTrue(""""autoLap":{"meters":null}""" in first)
        assertTrue(""""imuMode":"ACCELEROMETER_AND_GYROSCOPE"""" in first)
    }

    @Test
    fun `default auto-lap distance survives the round trip`() {
        val bytes = payload(config = WatchConfig())
        val decoded = assertIs<WatchConfigDecodeResult.Valid>(WatchConfigSyncProtocol.decode(bytes))
        assertEquals(WorkoutSettings.DEFAULT_AUTO_LAP_METERS, decoded.snapshot.config.autoLapMeters)
        assertEquals(WatchConfig(), decoded.snapshot.config)
    }

    @Test
    fun `the largest possible configuration stays under 10 KB`() {
        val longest = DataField.entries.maxBy { it.name.length }
        val largest = custom.copy(
            dataScreens = DataScreens(
                List(DataScreens.MAX_PAGES) { List(DataScreens.MAX_FIELDS) { longest } }
            )
        )
        val bytes = payload(config = largest, at = Long.MAX_VALUE)
        assertTrue(bytes.size < WatchConfigSyncProtocol.MAX_PAYLOAD_BYTES, "${bytes.size} bytes")
        assertIs<WatchConfigDecodeResult.Valid>(WatchConfigSyncProtocol.decode(bytes))
    }

    @Test
    fun `an unknown schema version is reported as unsupported`() {
        val future = payload().toString(Charsets.UTF_8)
            .replace("\"schemaVersion\":1", "\"schemaVersion\":2")
            .toByteArray(Charsets.UTF_8)
        assertEquals(
            WatchConfigDecodeResult.UnsupportedVersion(2),
            WatchConfigSyncProtocol.decode(future)
        )
    }

    @Test
    fun `unknown extra keys within version 1 are ignored`() {
        val extended = payload().toString(Charsets.UTF_8)
            .replaceFirst("{", """{"futureField":{"a":1},""")
            .toByteArray(Charsets.UTF_8)
        val decoded =
            assertIs<WatchConfigDecodeResult.Valid>(WatchConfigSyncProtocol.decode(extended))
        assertEquals(snapshot(), decoded.snapshot)
    }

    @Test
    fun `malformed payloads are rejected without throwing`() {
        val valid = payload().toString(Charsets.UTF_8)
        val malformed = listOf(
            ByteArray(0),
            byteArrayOf(0xC3.toByte(), 0x28),
            "not json".toByteArray(),
            "[1,2]".toByteArray(),
            "{}".toByteArray(),
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\"").toByteArray(),
            valid.replace(
                "\"updatedAtEpochMillis\":1000",
                "\"updatedAtEpochMillis\":0"
            ).toByteArray(),
            valid.replace(
                "\"updatedAtEpochMillis\":1000",
                "\"updatedAtEpochMillis\":\"x\""
            ).toByteArray(),
            valid.replace("\"origin\":\"PHONE\"", "\"origin\":\"TABLET\"").toByteArray(),
            valid.replace(
                "\"imuMode\":\"ACCELEROMETER_AND_GYROSCOPE\"",
                "\"imuMode\":\"MAGNETOMETER\""
            )
                .toByteArray(),
            valid.replace("\"countdownSeconds\":5", "\"countdownSeconds\":99").toByteArray(),
            valid.replace("\"LAP_MAX_POWER\"", "\"NOT_A_FIELD\"").toByteArray(),
            valid.replace("[\"LAP_MAX_POWER\"]", "[]").toByteArray(),
            valid.replace(
                "\"autoLap\":{\"meters\":null}",
                "\"autoLap\":{\"meters\":-5}"
            ).toByteArray(),
            valid.replace("\"autoLap\":{\"meters\":null}", "\"autoLap\":{}").toByteArray(),
            valid.replace(",\"imuMode\":\"ACCELEROMETER_AND_GYROSCOPE\"", "").toByteArray(),
            ByteArray(WatchConfigSyncProtocol.MAX_PAYLOAD_BYTES + 1) { ' '.code.toByte() }
        )
        malformed.forEachIndexed { index, bytes ->
            assertIs<WatchConfigDecodeResult.Invalid>(
                WatchConfigSyncProtocol.decode(bytes),
                "case $index: ${bytes.take(80).toByteArray().toString(Charsets.UTF_8)}"
            )
        }
    }

    @Test
    fun `a snapshot needs a positive timestamp`() {
        assertFailsWith<IllegalArgumentException> { snapshot(at = 0) }
    }

    @Test
    fun `config applies to workout settings without touching the selected workout`() {
        val workout = StructuredWorkout(
            id = "easy",
            name = "Easy",
            items = listOf(WorkoutStep(end = StepEnd.Time(600)))
        )
        val saved = WorkoutSettings(structuredWorkout = workout)

        val updated = custom.applyTo(saved)

        assertEquals(workout, updated.structuredWorkout)
        assertEquals(custom.runSettings, updated.runSettings)
        assertNull(updated.autoLapMeters)
        assertEquals(custom, WatchConfig.of(updated, custom.dataScreens, custom.imuMode))
    }

    // --- Last-Write-Wins ---

    private val watch = WatchConfigSync(ConfigOrigin.WATCH)
    private val phone = WatchConfigSync(ConfigOrigin.PHONE)

    @Test
    fun `only strictly newer snapshots apply`() {
        val state = WatchConfigSyncState(last = snapshot(config = WatchConfig(), at = 2_000L))

        val older = watch.receive(state, payload(at = 1_999L))
        assertIs<WatchConfigSync.Outcome.Stale>(older.outcome)
        assertEquals(state, older.state)

        val tie = watch.receive(state, payload(at = 2_000L))
        assertIs<WatchConfigSync.Outcome.Stale>(tie.outcome)
        assertEquals(state, tie.state)

        val newer = watch.receive(state, payload(at = 2_001L))
        val applied = assertIs<WatchConfigSync.Outcome.Applied>(newer.outcome)
        assertEquals(custom, applied.snapshot.config)
        assertEquals(snapshot(at = 2_001L), newer.state.last)
        // The receiver mirrors what it applied on its own Data Layer item.
        assertFalse(newer.state.published)
    }

    @Test
    fun `rejected payloads leave the local state unchanged`() {
        val state =
            WatchConfigSyncState(
                last = snapshot(config = WatchConfig(), at = 2_000L),
                published = true
            )
        val future = payload(at = 9_000L).toString(Charsets.UTF_8)
            .replace("\"schemaVersion\":1", "\"schemaVersion\":7")
            .toByteArray()

        val unsupported = watch.receive(state, future)
        assertEquals(
            WatchConfigSync.Outcome.Rejected("Unsupported schema version 7"),
            unsupported.outcome
        )
        assertEquals(state, unsupported.state)

        val garbage = watch.receive(state, "{".toByteArray())
        assertIs<WatchConfigSync.Outcome.Rejected>(garbage.outcome)
        assertEquals(state, garbage.state)
    }

    @Test
    fun `a newer snapshot during a run waits as pending and applies after it`() {
        val state =
            WatchConfigSyncState(
                last = snapshot(config = WatchConfig(), at = 2_000L),
                published = true
            )

        val during = watch.receive(state, payload(at = 3_000L), runActive = true)
        assertIs<WatchConfigSync.Outcome.Deferred>(during.outcome)
        // The current configuration is untouched while the run lasts (R1, R2).
        assertEquals(state.last, during.state.last)
        assertEquals(snapshot(at = 3_000L), during.state.pending)

        // An older one cannot replace the waiting snapshot.
        val older = watch.receive(
            during.state,
            payload(config = WatchConfig(), at = 2_500L),
            runActive = true
        )
        assertIs<WatchConfigSync.Outcome.Stale>(older.outcome)
        assertEquals(during.state, older.state)

        assertNull(watch.resumePending(during.state, runActive = true))

        val after =
            assertIs<WatchConfigSync.Received>(watch.resumePending(during.state, runActive = false))
        assertEquals(WatchConfigSync.Outcome.Applied(snapshot(at = 3_000L)), after.outcome)
        assertEquals(snapshot(at = 3_000L), after.state.last)
        assertNull(after.state.pending)
    }

    @Test
    fun `a local edit made after a deferred snapshot arrived wins over it`() {
        val base =
            WatchConfigSyncState(
                last = snapshot(config = WatchConfig(), at = 2_000L),
                published = true
            )
        val deferred = watch.receive(base, payload(at = 3_000L), runActive = true).state
        // The warm-up toggle saves the run mode on the watch while the phone's snapshot waits.
        val edited = WatchConfig(runSettings = RunSettings(runMode = RunMode.INDOOR))
        val publish = assertIs<WatchConfigSync.Publish.Snapshot>(
            watch.localChange(deferred, edited, nowMillis = 4_000L)
        )
        val afterEdit = watch.published(deferred, publish.snapshot)

        val resumed =
            assertIs<WatchConfigSync.Received>(watch.resumePending(afterEdit, runActive = false))
        assertIs<WatchConfigSync.Outcome.Stale>(resumed.outcome)
        assertEquals(publish.snapshot, resumed.state.last)
        assertNull(resumed.state.pending)
    }

    @Test
    fun `local edits publish with a timestamp newer than anything applied`() {
        val state =
            WatchConfigSyncState(
                last = snapshot(config = WatchConfig(), at = 5_000L),
                published = true
            )

        // The local clock is behind the last applied snapshot: the edit must still win.
        val publish =
            assertIs<WatchConfigSync.Publish.Snapshot>(
                watch.localChange(state, custom, nowMillis = 1_000L)
            )
        assertEquals(5_001L, publish.snapshot.updatedAtEpochMillis)
        assertEquals(ConfigOrigin.WATCH, publish.snapshot.origin)
        assertEquals(custom, publish.snapshot.config)

        val ahead =
            assertIs<WatchConfigSync.Publish.Snapshot>(
                watch.localChange(state, custom, nowMillis = 9_000L)
            )
        assertEquals(9_000L, ahead.snapshot.updatedAtEpochMillis)
    }

    @Test
    fun `nothing is published when the configuration did not change`() {
        val state = WatchConfigSyncState(last = snapshot(at = 5_000L), published = true)
        assertEquals(
            WatchConfigSync.Publish.UpToDate,
            watch.localChange(state, custom, nowMillis = 9_000L)
        )
    }

    @Test
    fun `an applied snapshot is mirrored verbatim, then echoes are stale`() {
        val applied = watch.receive(WatchConfigSyncState(), payload(at = 7_000L)).state

        val mirror =
            assertIs<WatchConfigSync.Publish.Snapshot>(
                watch.localChange(applied, custom, nowMillis = 9_000L)
            )
        assertEquals(snapshot(at = 7_000L), mirror.snapshot)
        val mirrored = watch.published(applied, mirror.snapshot)
        assertTrue(mirrored.published)

        // The phone gets its own snapshot back through the watch's item: no ping-pong.
        val phoneState = WatchConfigSyncState(last = snapshot(at = 7_000L), published = true)
        assertIs<WatchConfigSync.Outcome.Stale>(
            phone.receive(phoneState, WatchConfigSyncProtocol.encode(mirror.snapshot)).outcome
        )
    }

    // --- Bootstrap ---

    @Test
    fun `a fresh phone never pushes its defaults and adopts the watch snapshot`() {
        val fresh = WatchConfigSyncState()

        assertEquals(
            WatchConfigSync.Publish.AwaitingWatch,
            phone.localChange(fresh, WatchConfig(), nowMillis = 9_999_999L)
        )
        assertEquals(
            WatchConfigSync.Publish.AwaitingWatch,
            phone.localChange(fresh, custom, nowMillis = 9_999_999L)
        )

        // Even an old watch snapshot is adopted: the phone has nothing to compare with.
        val adopted = phone.receive(fresh, payload(at = 1L, origin = ConfigOrigin.WATCH))
        assertEquals(
            WatchConfigSync.Outcome.Applied(snapshot(at = 1L, origin = ConfigOrigin.WATCH)),
            adopted.outcome
        )

        // From then on phone edits publish normally.
        val edit = assertIs<WatchConfigSync.Publish.Snapshot>(
            phone.localChange(adopted.state, WatchConfig(), nowMillis = 9_999_999L)
        )
        assertEquals(ConfigOrigin.PHONE, edit.snapshot.origin)
        assertEquals(9_999_999L, edit.snapshot.updatedAtEpochMillis)
    }

    @Test
    fun `a watch without sync history publishes its current settings`() {
        val publish = assertIs<WatchConfigSync.Publish.Snapshot>(
            watch.localChange(WatchConfigSyncState(), custom, nowMillis = 42L)
        )
        assertEquals(snapshot(at = 42L, origin = ConfigOrigin.WATCH), publish.snapshot)
    }

    @Test
    fun `a watch without history does not publish over a snapshot waiting for the run to end`() {
        val deferred = watch.receive(
            WatchConfigSyncState(),
            payload(at = 5_000L),
            runActive = true
        ).state

        assertEquals(
            WatchConfigSync.Publish.AwaitingPending,
            watch.localChange(deferred, WatchConfig(), nowMillis = 9_000L)
        )

        val applied =
            assertIs<WatchConfigSync.Received>(watch.resumePending(deferred, runActive = false))
        assertEquals(WatchConfigSync.Outcome.Applied(snapshot(at = 5_000L)), applied.outcome)
    }

    @Test
    fun `sync state round-trips through its stored form`() {
        val state = WatchConfigSyncState(
            last = snapshot(at = 5_000L, origin = ConfigOrigin.WATCH),
            pending = snapshot(config = WatchConfig(), at = 6_000L),
            published = true
        )
        assertEquals(state, WatchConfigSyncState.decode(state.encode()))
        assertEquals(
            WatchConfigSyncState(),
            WatchConfigSyncState.decode(WatchConfigSyncState().encode())
        )
        // A corrupt store starts over as a device without sync history.
        assertEquals(WatchConfigSyncState(), WatchConfigSyncState.decode("{broken"))
    }
}
