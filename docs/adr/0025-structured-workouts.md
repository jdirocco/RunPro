# ADR 0025: Structured workouts

- Status: accepted
- Date: 2026-12-01

## Context

Issue #24 (ADR 0011) shipped a fixed template: optional warm-up, N × (work + recovery), optional
cool-down. The owner wants real structured workouts (several blocks, cues, targets, open steps) without
building an editor on a 1.4" screen. Issue #149 adds the model and the text parser only; the engine,
watch UI, FIT workout import, phone sharing and the standalone HTML editor are separate issues.

## Owner decisions (2026-12-01)

- The lap button during a structured workout advances to the next step (and ends `lap` steps).
- Repeats are one level deep, like Gear Tracker II and intervals.icu.
- No date-planned workouts in v1.
- No workout editor in the apps. Workouts come from text or FIT workout files, written with external
  tools or the standalone HTML editor, and are shared from the phone to the watch.

## Decision

### Input formats

- **Text compatible with intervals.icu** (subset of the *Workout Builder Syntax*), plus small RunPro
  extensions (`lap` steps, absolute bpm targets, cadence, `name:` line, Italian intensity keywords).
  A running workout written in intervals.icu with the supported forms parses unchanged. The grammar is
  `docs/WORKOUT_SYNTAX.md`.
- **FIT workout files** (separate issue) cover tools that export them (intervals.icu has a FIT
  conversion endpoint; export from TrainingPeaks and Garmin Connect is not verified yet).
- Rejected: a custom DSL (nobody else writes it, no existing workouts to reuse) and editors in the watch
  or phone apps (cost, small screen, duplicated validation). The HTML editor writes the same text.
- Unsupported intervals.icu features (ramps, power targets, `freeride`, timed prompts `<!>`, nested
  repeats) are clear errors; nothing is silently dropped. Any error rejects the whole text: there are
  no partial workouts.

### Model (`:core:model`, package `com.runpro.core.model.workout`)

- `StructuredWorkout(id, name, items)`, `WorkoutItem = WorkoutStep | WorkoutRepeat(count 1..100, steps)`,
  `WorkoutStep(name?, intensity, end: Time | Distance | Lap, target?, cadence?)`. `StepIntensity`
  (warmup, active, recovery, rest, cooldown) maps 1:1 to FIT `Intensity`.
- `@Serializable` with the ADR 0003 conventions: `type` discriminators (`step`, `repeat`, `time`,
  `distance`, `lap`, `hr_zone`, `hr_percent_max`, `hr_percent_lthr`, `hr_bpm`, `pace_zone`,
  `pace_percent_threshold`, `pace`), lowercase enum names, optional fields with defaults. The journal
  will keep an immutable snapshot of the selected workout (R2), so changes must stay additive.
- Targets stay symbolic (zones, % max HR, % LTHR, % threshold pace) and are resolved at run start by the
  pure `StepTarget.resolve(profile, hrZoneMethod)` against the run's settings snapshot, using the zones of
  ADR 0020. A missing reference (no max HR, LTHR or threshold pace) gives `ResolvedTarget.Unresolved`:
  the preview warns and the step runs without a target. `% Pace` is a percentage of threshold *speed*,
  as in intervals.icu (95% is slower than threshold); this matches the 129/114/106/99% pace zones.
- `expand()` unrolls repeats into the run order with a `2/6` position; the engine, previews and the
  HTML editor fixtures use it. `IntervalWorkout.toStructuredWorkout()` converts the legacy template so
  the engine can run a single kind of workout.
- No new module: the model must sit next to `WorkoutSettings`/`RunSettings` for the journal snapshot,
  and the parser is small, pure and has no dependency beyond the standard library. A `:core:workout`
  module can be split out later if the engine part grows.

### Conformance fixtures

`testdata/workouts/<name>.txt` + `<name>.json` and `testdata/workouts/errors/<name>.txt` +
`<name>.errors` (`<line>: <message>`) are the conformance suite of the syntax, run by
`WorkoutFixturesTest` and reused by the HTML editor.

## Consequences

- No dependency is added and no recording, journal, BLE or export code changes: R1–R8 are unaffected
  by this issue. The engine issue must state how the workout snapshot is journaled (R2) and how the
  lap button advances steps without changing recorded laps (R3).
- The parser accepts a subset of intervals.icu; new forms must be added to `WORKOUT_SYNTAX.md`, the
  fixtures and the HTML editor together.

## Evidence

`:core:model` tests: `WorkoutTextParserTest` (every syntax form and error case), `StructuredWorkoutTest`
(golden JSON, round trips with `ModelJson` and `WorkoutJson`, validation, `expand`, legacy conversion,
target resolution) and `WorkoutFixturesTest` (the committed fixtures).
