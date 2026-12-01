package com.runpro.core.model.workout

import com.runpro.core.model.HrZoneMethod
import com.runpro.core.model.IntervalTarget
import com.runpro.core.model.IntervalWorkout
import com.runpro.core.model.ModelJson
import com.runpro.core.model.Pace
import com.runpro.core.model.RunSettings
import com.runpro.core.model.UserProfile
import com.runpro.core.model.WorkoutJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StructuredWorkoutTest {
    private val threshold = StructuredWorkout(
        id = "threshold-3x2km",
        name = "Threshold 3x2km",
        items = listOf(
            WorkoutStep(
                intensity = StepIntensity.WARMUP,
                end = StepEnd.Time(900),
                target = StepTarget.HeartRateZone(2, 2)
            ),
            WorkoutRepeat(
                count = 3,
                steps = listOf(
                    WorkoutStep(
                        end = StepEnd.Distance(2000.0),
                        target = StepTarget.PaceAbsolute(245.0, 255.0)
                    ),
                    WorkoutStep(
                        name = "Recovery",
                        intensity = StepIntensity.RECOVERY,
                        end = StepEnd.Time(90),
                        target = StepTarget.HeartRateZone(1, 1)
                    )
                )
            ),
            WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Time(600)),
            WorkoutStep(
                intensity = StepIntensity.COOLDOWN,
                end = StepEnd.Lap,
                cadence = CadenceTarget(170, 180)
            )
        )
    )

    @Test
    fun `golden JSON pins the wire shape`() {
        val expected = """{"id":"threshold-3x2km","name":"Threshold 3x2km","items":[""" +
            """{"type":"step","intensity":"warmup","end":{"type":"time","seconds":900},""" +
            """"target":{"type":"hr_zone","low":2,"high":2}},""" +
            """{"type":"repeat","count":3,"steps":[""" +
            """{"intensity":"active","end":{"type":"distance","meters":2000.0},""" +
            """"target":{"type":"pace",""" +
            """"fastestSecondsPerKm":245.0,"slowestSecondsPerKm":255.0}},""" +
            """{"name":"Recovery","intensity":"recovery","end":{"type":"time","seconds":90},""" +
            """"target":{"type":"hr_zone","low":1,"high":1}}]},""" +
            """{"type":"step","intensity":"cooldown","end":{"type":"time","seconds":600}},""" +
            """{"type":"step","intensity":"cooldown","end":{"type":"lap"},""" +
            """"cadence":{"minSpm":170,"maxSpm":180}}]}"""
        assertEquals(
            expected,
            ModelJson.json.encodeToString(StructuredWorkout.serializer(), threshold)
        )
        assertEquals(
            threshold,
            ModelJson.json.decodeFromString(StructuredWorkout.serializer(), expected)
        )
    }

    @Test
    fun `every target kind survives a JSON round trip in both model configurations`() {
        val targets = listOf(
            StepTarget.HeartRateZone(2, 3),
            StepTarget.HeartRatePercentMax(75.0, 80.0),
            StepTarget.HeartRatePercentLthr(90.0, 95.0),
            StepTarget.HeartRateBpm(min = 150, max = 160),
            StepTarget.HeartRateBpm(max = 150),
            StepTarget.HeartRateBpm(min = 170),
            StepTarget.PaceZone(3, 3),
            StepTarget.PacePercentThreshold(95.0, 100.0),
            StepTarget.PaceAbsolute(250.0, 250.0)
        )
        val workout = StructuredWorkout(
            id = "all",
            name = "All",
            items = targets.map { WorkoutStep(end = StepEnd.Time(60), target = it) }
        )
        listOf(ModelJson.json, WorkoutJson.json).forEach { json ->
            val text = json.encodeToString(StructuredWorkout.serializer(), workout)
            assertEquals(workout, json.decodeFromString(StructuredWorkout.serializer(), text))
        }
    }

    @Test
    fun `older readers ignore unknown fields and omitted optional fields take defaults`() {
        val text = """{"id":"w","name":"W","future":1,"items":[""" +
            """{"type":"step","end":{"type":"lap"},"extra":true}]}"""
        val decoded = ModelJson.json.decodeFromString(StructuredWorkout.serializer(), text)
        assertEquals(StructuredWorkout("w", "W", listOf(WorkoutStep(end = StepEnd.Lap))), decoded)
        assertEquals(StepIntensity.ACTIVE, (decoded.items.single() as WorkoutStep).intensity)
    }

    @Test
    fun `model rejects impossible values`() {
        assertFailsWith<IllegalArgumentException> { StepEnd.Time(0) }
        assertFailsWith<IllegalArgumentException> { StepEnd.Distance(0.0) }
        assertFailsWith<IllegalArgumentException> { StepEnd.Distance(Double.NaN) }
        assertFailsWith<IllegalArgumentException> {
            WorkoutRepeat(0, listOf(WorkoutStep(end = StepEnd.Lap)))
        }
        assertFailsWith<IllegalArgumentException> {
            WorkoutRepeat(101, listOf(WorkoutStep(end = StepEnd.Lap)))
        }
        assertFailsWith<IllegalArgumentException> { WorkoutRepeat(2, emptyList()) }
        assertFailsWith<IllegalArgumentException> { StructuredWorkout("w", "W", emptyList()) }
        assertFailsWith<IllegalArgumentException> { StepTarget.HeartRateZone(0, 2) }
        assertFailsWith<IllegalArgumentException> { StepTarget.HeartRateZone(3, 2) }
        assertFailsWith<IllegalArgumentException> { StepTarget.PaceZone(2, 6) }
        assertFailsWith<IllegalArgumentException> { StepTarget.HeartRateBpm() }
        assertFailsWith<IllegalArgumentException> { StepTarget.HeartRateBpm(min = 170, max = 150) }
        assertFailsWith<IllegalArgumentException> { StepTarget.HeartRatePercentMax(80.0, 75.0) }
        assertFailsWith<IllegalArgumentException> { StepTarget.PaceAbsolute(260.0, 250.0) }
        assertFailsWith<IllegalArgumentException> { CadenceTarget(185, 175) }
    }

    @Test
    fun `expand flattens repeats with their position`() {
        val expanded = threshold.expand()
        assertEquals(1 + 3 * 2 + 2, expanded.size)
        assertEquals((0 until expanded.size).toList(), expanded.map { it.index })
        assertNull(expanded.first().repeat)
        assertEquals(StepIntensity.WARMUP, expanded.first().step.intensity)
        val repeated = expanded.subList(1, 7)
        assertEquals(
            listOf("1/3", "1/3", "2/3", "2/3", "3/3", "3/3"),
            repeated.map {
                it.repeat?.label
            }
        )
        assertEquals(listOf(1, 1, 1, 1, 1, 1), repeated.map { it.itemIndex })
        assertEquals(
            listOf(StepIntensity.ACTIVE, StepIntensity.RECOVERY).let { it + it + it },
            repeated.map { it.step.intensity }
        )
        assertEquals(listOf(0, 1, 1, 1, 1, 1, 1, 2, 3), expanded.map { it.itemIndex })
        assertEquals(StepEnd.Lap, expanded.last().step.end)
        assertNull(expanded.last().repeat)
    }

    @Test
    fun `legacy interval workout converts to warm-up, one repeat and cool-down`() {
        val legacy = IntervalWorkout(
            warmUp = IntervalTarget(seconds = 600),
            repetitions = 6,
            work = IntervalTarget(seconds = 180),
            recovery = IntervalTarget(meters = 200.0),
            coolDown = IntervalTarget(meters = 1000.0)
        )
        val converted = legacy.toStructuredWorkout()
        assertEquals(StructuredWorkout.LEGACY_INTERVALS_ID, converted.id)
        assertEquals("Intervals 6x", converted.name)
        assertEquals(
            listOf(
                WorkoutStep(intensity = StepIntensity.WARMUP, end = StepEnd.Time(600)),
                WorkoutRepeat(
                    6,
                    listOf(
                        WorkoutStep(end = StepEnd.Time(180)),
                        WorkoutStep(
                            intensity = StepIntensity.RECOVERY,
                            end = StepEnd.Distance(200.0)
                        )
                    )
                ),
                WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Distance(1000.0))
            ),
            converted.items
        )
        assertEquals(1 + 12 + 1, converted.expand().size)
    }

    @Test
    fun `legacy interval workout without warm-up and cool-down is only the repeat`() {
        val legacy = IntervalWorkout(
            repetitions = 1,
            work = IntervalTarget(meters = 400.0),
            recovery = IntervalTarget(seconds = 60)
        )
        val converted = legacy.toStructuredWorkout(id = "x", name = "Track")
        assertEquals("x", converted.id)
        assertEquals("Track", converted.name)
        assertEquals(listOf(WorkoutRepeat::class), converted.items.map { it::class })
    }

    // --- Target resolution against the profile (ADR 0020 zones) ---

    private val profile = UserProfile(
        maxHeartRate = 200,
        lactateThresholdHeartRate = 170,
        thresholdPace = Pace(300.0)
    )

    @Test
    fun `hr zone targets resolve with the active zone method`() {
        // Max HR 200: zones start at 100/120/140/160/180.
        assertEquals(
            ResolvedTarget.HeartRateBounds(120, 139),
            StepTarget.HeartRateZone(2, 2).resolve(profile, HrZoneMethod.MAX_HR)
        )
        assertEquals(
            ResolvedTarget.HeartRateBounds(120, 159),
            StepTarget.HeartRateZone(2, 3).resolve(profile, HrZoneMethod.MAX_HR)
        )
        assertEquals(
            ResolvedTarget.HeartRateBounds(180, null),
            StepTarget.HeartRateZone(5, 5).resolve(profile, HrZoneMethod.MAX_HR)
        )
        // LTHR 170: zones start at 111/145/153/162/170.
        val settings = RunSettings(profile = profile, hrZoneMethod = HrZoneMethod.LTHR)
        assertEquals(
            ResolvedTarget.HeartRateBounds(145, 152),
            StepTarget.HeartRateZone(2, 2).resolve(settings)
        )
    }

    @Test
    fun `percentage hr targets resolve against max hr and lthr`() {
        assertEquals(
            ResolvedTarget.HeartRateBounds(150, 160),
            StepTarget.HeartRatePercentMax(75.0, 80.0).resolve(profile)
        )
        // 90% and 95% of 170 are 153 and 161.5 (rounded half up to 162).
        assertEquals(
            ResolvedTarget.HeartRateBounds(153, 162),
            StepTarget.HeartRatePercentLthr(90.0, 95.0).resolve(profile)
        )
    }

    @Test
    fun `absolute targets resolve without a profile`() {
        val empty = UserProfile()
        assertEquals(
            ResolvedTarget.HeartRateBounds(null, 150),
            StepTarget.HeartRateBpm(max = 150).resolve(empty)
        )
        assertEquals(
            ResolvedTarget.PaceBounds(245.0, 255.0),
            StepTarget.PaceAbsolute(245.0, 255.0).resolve(empty)
        )
    }

    @Test
    fun `pace zone targets use the threshold pace zones`() {
        // Threshold 5:00/km: boundaries 387/342/318/297 s/km (129/114/106/99%).
        val zones = StepTarget.PaceZone(3, 3).resolve(profile) as ResolvedTarget.PaceBounds
        assertEquals(318.0, zones.fastestSecondsPerKm!!, 1e-9)
        assertEquals(342.0, zones.slowestSecondsPerKm!!, 1e-9)
        val wide = StepTarget.PaceZone(2, 3).resolve(profile) as ResolvedTarget.PaceBounds
        assertEquals(318.0, wide.fastestSecondsPerKm!!, 1e-9)
        assertEquals(387.0, wide.slowestSecondsPerKm!!, 1e-9)
        val fastest = StepTarget.PaceZone(5, 5).resolve(profile) as ResolvedTarget.PaceBounds
        assertNull(fastest.fastestSecondsPerKm)
        assertEquals(297.0, fastest.slowestSecondsPerKm!!, 1e-9)
        val slowest = StepTarget.PaceZone(1, 1).resolve(profile) as ResolvedTarget.PaceBounds
        assertNull(slowest.slowestSecondsPerKm)
    }

    @Test
    fun `percent of threshold pace is a percentage of threshold speed`() {
        // 100% = 5:00/km; 95% of threshold speed is 300 / 0.95 s/km (slower).
        val bounds = StepTarget.PacePercentThreshold(
            95.0,
            100.0
        ).resolve(profile) as ResolvedTarget.PaceBounds
        assertEquals(300.0, bounds.fastestSecondsPerKm!!, 1e-9)
        assertEquals(300.0 / 0.95, bounds.slowestSecondsPerKm!!, 1e-9)
    }

    @Test
    fun `symbolic targets without the needed profile value are unresolved`() {
        val empty = UserProfile()
        listOf(
            StepTarget.HeartRateZone(2, 2),
            StepTarget.HeartRatePercentMax(75.0, 80.0),
            StepTarget.HeartRatePercentLthr(90.0, 95.0),
            StepTarget.PaceZone(3, 3),
            StepTarget.PacePercentThreshold(95.0, 100.0)
        ).forEach { target ->
            assertTrue(target.resolve(empty) is ResolvedTarget.Unresolved, "$target")
        }
        val lthrOnly = UserProfile(maxHeartRate = 190)
        val result = StepTarget.HeartRateZone(2, 2).resolve(lthrOnly, HrZoneMethod.LTHR)
        assertEquals(ResolvedTarget.Unresolved("LTHR is not set"), result)
    }
}
