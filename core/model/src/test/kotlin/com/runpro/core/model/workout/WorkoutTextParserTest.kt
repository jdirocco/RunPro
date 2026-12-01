package com.runpro.core.model.workout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.fail

class WorkoutTextParserTest {
    private fun parse(text: String, fallbackName: String = "Fallback"): StructuredWorkout =
        when (val result = WorkoutTextParser.parse(text, fallbackName)) {
            is WorkoutParseResult.Success -> result.workout
            is WorkoutParseResult.Failure -> fail("Unexpected errors: ${result.errors}")
        }

    private fun errors(text: String): List<String> =
        when (val result = WorkoutTextParser.parse(text)) {
            is WorkoutParseResult.Success -> fail("Expected errors, parsed ${result.workout}")
            is WorkoutParseResult.Failure -> result.errors.map { it.toString() }
        }

    private fun step(line: String): WorkoutStep = parse("- $line").items.single() as WorkoutStep

    private fun stepError(line: String): String = errors("- $line").single()

    @Test
    fun `issue example parses into the expected model`() {
        val text = """
            name: Threshold 3x2km

            Warmup
            - 15m Z2 HR

            Main Set 3x
            - 2km 4:05/km-4:15/km Pace
            - Recovery 90s Z1 HR

            Cooldown
            - 10m
            - lap
        """.trimIndent()
        assertEquals(
            StructuredWorkout(
                id = "threshold-3x2km",
                name = "Threshold 3x2km",
                items = listOf(
                    WorkoutStep(
                        intensity = StepIntensity.WARMUP,
                        end = StepEnd.Time(900),
                        target = StepTarget.HeartRateZone(2, 2)
                    ),
                    WorkoutRepeat(
                        3,
                        listOf(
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
                    WorkoutStep(intensity = StepIntensity.COOLDOWN, end = StepEnd.Lap)
                )
            ),
            parse(text)
        )
    }

    @Test
    fun `name falls back to the given name and id is a slug of the name`() {
        val workout = parse("- 10m", fallbackName = "Easy Run (Tuesday)")
        assertEquals("Easy Run (Tuesday)", workout.name)
        assertEquals("easy-run-tuesday", workout.id)
        assertEquals(
            "custom",
            (
                WorkoutTextParser.parse(
                    "- 1m",
                    id = "custom"
                ) as WorkoutParseResult.Success
                ).workout.id
        )
        assertEquals("workout", parse("- 1m", fallbackName = "!!!").id)
    }

    @Test
    fun `name line may follow leading blank lines and is case-insensitive`() {
        assertEquals("Hills", parse("\n\nName:  Hills  \n- 1m").name)
    }

    // --- End conditions ---

    @Test
    fun `time end conditions`() {
        mapOf(
            "1h" to 3600,
            "10m" to 600,
            "30s" to 30,
            "1h2m30s" to 3750,
            "2m30s" to 150,
            "1h30s" to 3630,
            "1.5m" to 90,
            "5'" to 300,
            "30\"" to 30,
            "1'30\"" to 90,
            "10M" to 600
        ).forEach { (token, seconds) ->
            assertEquals(StepEnd.Time(seconds), step(token).end, token)
        }
    }

    @Test
    fun `distance end conditions`() {
        mapOf(
            "400mtr" to 400.0,
            "2km" to 2000.0,
            "0.4km" to 400.0,
            "1mi" to 1609.344,
            "1.5KM" to 1500.0
        ).forEach { (token, meters) ->
            assertEquals(StepEnd.Distance(meters), step(token).end, token)
        }
    }

    @Test
    fun `lap is an open step`() {
        assertEquals(StepEnd.Lap, step("lap").end)
        assertEquals(StepEnd.Lap, step("LAP Z1 HR").end)
    }

    @Test
    fun `text before the end condition is the cue`() {
        val step = step("Strides on the flat 20s")
        assertEquals("Strides on the flat", step.name)
        assertEquals(StepEnd.Time(20), step.end)
        assertNull(step("20s").name)
    }

    // --- Targets ---

    @Test
    fun `heart rate targets`() {
        mapOf(
            "Z2 HR" to StepTarget.HeartRateZone(2, 2),
            "z2-z3 hr" to StepTarget.HeartRateZone(2, 3),
            "Z3-Z2 HR" to StepTarget.HeartRateZone(2, 3),
            "75-80% HR" to StepTarget.HeartRatePercentMax(75.0, 80.0),
            "75% HR" to StepTarget.HeartRatePercentMax(75.0, 75.0),
            "90-95% LTHR" to StepTarget.HeartRatePercentLthr(90.0, 95.0),
            "92.5% LTHR" to StepTarget.HeartRatePercentLthr(92.5, 92.5),
            "150-160bpm" to StepTarget.HeartRateBpm(min = 150, max = 160),
            "155bpm" to StepTarget.HeartRateBpm(min = 155, max = 155),
            "<150bpm" to StepTarget.HeartRateBpm(max = 150),
            ">170bpm" to StepTarget.HeartRateBpm(min = 170),
            "150-160BPM" to StepTarget.HeartRateBpm(min = 150, max = 160)
        ).forEach { (target, expected) ->
            assertEquals(expected, step("10m $target").target, target)
        }
    }

    @Test
    fun `pace targets`() {
        val mile = 1.609344
        mapOf(
            "Z3 Pace" to StepTarget.PaceZone(3, 3),
            "Z2-Z3 pace" to StepTarget.PaceZone(2, 3),
            "95-100% Pace" to StepTarget.PacePercentThreshold(95.0, 100.0),
            "4:10/km Pace" to StepTarget.PaceAbsolute(250.0, 250.0),
            "4:05/km-4:15/km Pace" to StepTarget.PaceAbsolute(245.0, 255.0),
            "4:15/km-4:05/km Pace" to StepTarget.PaceAbsolute(245.0, 255.0),
            "4:05-4:15/km Pace" to StepTarget.PaceAbsolute(245.0, 255.0),
            "5:00 Pace" to StepTarget.PaceAbsolute(300.0, 300.0),
            "8:00/mi Pace" to StepTarget.PaceAbsolute(480.0 / mile, 480.0 / mile),
            "7:00/mi-8:00/mi Pace" to StepTarget.PaceAbsolute(420.0 / mile, 480.0 / mile),
            "7:00-8:00/mi Pace" to StepTarget.PaceAbsolute(420.0 / mile, 480.0 / mile)
        ).forEach { (target, expected) ->
            assertEquals(expected, step("1km $target").target, target)
        }
    }

    @Test
    fun `cadence with or without a target`() {
        assertEquals(CadenceTarget(175, 185), step("5m 175-185spm").cadence)
        assertEquals(CadenceTarget(180, 180), step("5m 180rpm").cadence)
        val both = step("5m Z2 HR 175-185spm")
        assertEquals(StepTarget.HeartRateZone(2, 2), both.target)
        assertEquals(CadenceTarget(175, 185), both.cadence)
        val reversed = step("5m 175-185SPM 4:30/km Pace")
        assertEquals(StepTarget.PaceAbsolute(270.0, 270.0), reversed.target)
        assertEquals(CadenceTarget(175, 185), reversed.cadence)
    }

    // --- Repeats ---

    @Test
    fun `bare repeat line and header repeat line`() {
        val workout = parse(
            """
            3x
            - 1km
            - 2m

            Sprints 10X
            - 20s
            - Rest 40s
            """.trimIndent()
        )
        assertEquals(listOf(3, 10), workout.items.map { (it as WorkoutRepeat).count })
        assertEquals(2, (workout.items[1] as WorkoutRepeat).steps.size)
    }

    @Test
    fun `a blank line or a header closes the repeat block`() {
        val workout = parse(
            """
            4x
            - 400mtr
            - Recovery 90s

            - 10m

            2x
            - 1km
            Cooldown
            - 5m
            """.trimIndent()
        )
        assertEquals(
            listOf(
                WorkoutRepeat::class,
                WorkoutStep::class,
                WorkoutRepeat::class,
                WorkoutStep::class
            ),
            workout.items.map { it::class }
        )
        assertEquals(StepIntensity.COOLDOWN, (workout.items[3] as WorkoutStep).intensity)
    }

    @Test
    fun `repeat count bounds`() {
        assertEquals(1, (parse("1x\n- 1m").items.single() as WorkoutRepeat).count)
        assertEquals(100, (parse("100x\n- 1m").items.single() as WorkoutRepeat).count)
    }

    // --- Intensity ---

    @Test
    fun `intensity comes from the cue, else the nearest header, else active`() {
        val workout = parse(
            """
            Riscaldamento
            - 10m
            - Recupero 1m

            Main set 2x
            - 1km
            - rec 2m
            - riposo 1m

            Defaticamento
            - Pausa 1m
            - 5m
            """.trimIndent()
        )
        val intensities = workout.items.flatMap { item ->
            when (item) {
                is WorkoutStep -> listOf(item.intensity)
                is WorkoutRepeat -> item.steps.map { it.intensity }
            }
        }
        assertEquals(
            listOf(
                StepIntensity.WARMUP,
                StepIntensity.RECOVERY,
                StepIntensity.ACTIVE,
                StepIntensity.RECOVERY,
                StepIntensity.REST,
                StepIntensity.REST,
                StepIntensity.COOLDOWN
            ),
            intensities
        )
    }

    @Test
    fun `intensity keywords in english`() {
        mapOf(
            "Warmup 1m" to StepIntensity.WARMUP,
            "warm up 1m" to StepIntensity.WARMUP,
            "Warm-up 1m" to StepIntensity.WARMUP,
            "Cooldown 1m" to StepIntensity.COOLDOWN,
            "cool down 1m" to StepIntensity.COOLDOWN,
            "Recover 1m" to StepIntensity.RECOVERY,
            "Recovery jog 1m" to StepIntensity.RECOVERY,
            "Rec 1m" to StepIntensity.RECOVERY,
            "Rest 1m" to StepIntensity.REST,
            "Restart 1m" to StepIntensity.ACTIVE,
            "Record 1m" to StepIntensity.ACTIVE,
            "Tempo 1m" to StepIntensity.ACTIVE
        ).forEach { (line, intensity) -> assertEquals(intensity, step(line).intensity, line) }
    }

    @Test
    fun `a bare repeat line resets the header intensity`() {
        val workout = parse("Warmup\n- 10m\n3x\n- 1km")
        val repeat = workout.items[1] as WorkoutRepeat
        assertEquals(StepIntensity.ACTIVE, repeat.steps.single().intensity)
    }

    @Test
    fun `windows line endings and indentation are accepted`() {
        val workout = parse("name: X\r\n  Warmup\r\n   - 10m Z2 HR\r\n")
        assertEquals(StepIntensity.WARMUP, (workout.items.single() as WorkoutStep).intensity)
    }

    // --- Errors ---

    @Test
    fun `step errors`() {
        mapOf(
            "" to "1: Missing duration, distance or lap",
            "Easy jog" to "1: Missing duration, distance or lap",
            "10m Z2" to "1: Power targets are not supported: 'Z2' (add HR or Pace)",
            "10m 75%" to "1: Power targets are not supported: '75%' (add HR or Pace)",
            "10m 200w" to "1: Power targets are not supported: '200w'",
            "10m 75% FTP" to "1: Power targets are not supported: '75%' (add HR or Pace)",
            "10m ramp 50-75% HR" to "1: Ramps are not supported",
            "10m freeride" to "1: freeride is not supported",
            "10m 75% HR <!> push" to "1: Timed prompts (<!>) are not supported",
            "10m easy" to "1: Unrecognised 'easy'",
            "10m 5m" to "1: Unrecognised '5m'",
            "10m Z2 HR Z3 Pace" to "1: Only one target per step",
            "10m 170spm 180spm" to "1: Only one cadence per step",
            "10m Z6 HR" to "1: Zones are Z1 to Z5: 'Z6'",
            "10m Z0-Z2 Pace" to "1: Zones are Z1 to Z5: 'Z0-Z2'",
            "10m foo HR" to "1: Invalid HR target 'foo'",
            "10m 4:00/km LTHR" to "1: Invalid LTHR target '4:00/km'",
            "10m fast Pace" to "1: Invalid pace target 'fast'",
            "10m 0% HR" to "1: Percentages must be in 1..200: '0%'",
            "10m 4:75/km Pace" to "1: Invalid pace '4:75/km'",
            "10m 0:30/km Pace" to "1: Pace must be between 1:00 and 30:00 per km: '0:30/km'",
            "10m 10-500bpm" to "1: Heart rate must be in 30..250 bpm: '10-500bpm'",
            "10m 5-400spm" to "1: Cadence must be in 30..300 spm: '5-400spm'",
            "0m" to "1: Duration must be positive: '0m'",
            "0km" to "1: Distance must be positive: '0km'",
            "1.25s" to "1: Duration must be whole seconds: '1.25s'",
            "25h" to "1: Duration must be at most 24h: '25h'",
            "1001km" to "1: Distance must be at most 1000km: '1001km'"
        ).forEach { (line, expected) -> assertEquals(expected, stepError(line), "- $line") }
    }

    @Test
    fun `structure errors`() {
        assertEquals(listOf("1: Workout has no steps"), errors(""))
        assertEquals(listOf("1: Workout has no steps"), errors("name: Only a name\n\nWarmup"))
        assertEquals(listOf("1: Workout name is empty"), errors("name:\n- 10m"))
        assertEquals(listOf("2: name: must be the first line"), errors("- 10m\nname: Late"))
        assertEquals(listOf("1: Repeat has no steps"), errors("3x\n\n- 10m"))
        assertEquals(listOf("1: Repeat count must be in 1..100: 0x"), errors("0x\n- 1m"))
        assertEquals(listOf("1: Repeat count must be in 1..100: 101x"), errors("Main 101x\n- 1m"))
        assertEquals(
            listOf("3: Nested repeats are not supported"),
            errors("3x\n- 1km\n2x\n- 200mtr")
        )
        assertEquals(listOf("2: Nested repeats are not supported"), errors("3x\n2x\n- 200mtr"))
    }

    @Test
    fun `all errors are reported and no partial workout is produced`() {
        val text = """
            Warmup
            - 10m Z2
            - 5m

            4x
            - ramp 1km
            - 1m 200w
        """.trimIndent()
        assertEquals(
            listOf(
                "2: Power targets are not supported: 'Z2' (add HR or Pace)",
                "6: Ramps are not supported",
                "7: Power targets are not supported: '200w'"
            ),
            errors(text)
        )
    }
}
