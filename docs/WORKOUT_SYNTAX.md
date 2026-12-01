# Workout text syntax

RunPro reads structured running workouts written as plain text. The syntax is a subset of the
intervals.icu *Workout Builder Syntax*
([quick guide](https://forum.intervals.icu/t/workout-builder-syntax-quick-guide/123701)) with a few
RunPro extensions. A running workout written in intervals.icu that only uses the forms below works
unchanged. Decisions: ADR 0025. Conformance fixtures: `testdata/workouts/`.

## Example

```text
name: Threshold 3x2km

Warmup
- 15m Z2 HR

Main Set 3x
- 2km 4:05/km-4:15/km Pace
- Recovery 90s Z1 HR

Cooldown
- 10m
- lap
```

This is a 15 min warm-up in HR zone 2, three times 2 km at 4:05–4:15/km with 90 s recovery in zone 1,
10 min of cool-down, then an open step that ends when you press lap.

## Lines

| Line | Meaning |
|------|---------|
| `name: <text>` | Workout name (RunPro extension). Only as the first non-empty line. Without it the name comes from the file name or share title. |
| `- <step>` | A step (see below). |
| `Nx` or `<header> Nx` | Repeat: the following steps, up to the next blank line or header, run N times (N in 1..100). Example: `4x`, `Main Set 4x`. |
| blank line | Ends a repeat block. |
| any other text | Section header (`Warmup`, `Main set`, `Cooldown`). It sets the intensity of the steps below it. |

Repeats are **one level deep**: a repeat inside a repeat block is an error.

## Steps

```text
- [cue text] <end> [target] [cadence]
```

The text before the end condition is the step cue (shown on the watch). Target and cadence are optional,
in any order, at most one of each.

### End condition

| Form | Examples |
|------|----------|
| Time (`h`, `m` = minutes, `s`) | `1h`, `10m`, `30s`, `1h2m30s`, `1.5m` (whole seconds only) |
| Time with primes | `5'` (5 min), `30"` (30 s), `1'30"` |
| Distance (`mtr` = metres) | `400mtr`, `2km`, `0.4km`, `1mi` |
| Lap (RunPro extension) | `lap`: open step, ended by the lap button |

`m` always means minutes: write `400mtr`, not `400m`. Time is at most 24h, distance at most 1000 km.
During a structured workout the lap button always advances to the next step; a press within 2 s of an
automatic step end only ends that step (ADR 0025).

### Targets

| Target | Examples | Resolved with |
|--------|----------|---------------|
| HR zone | `Z2 HR`, `Z2-Z3 HR` | HR zones of the active zone method (max HR or LTHR) |
| % of max HR | `75-80% HR`, `75% HR` | Max HR |
| % of LTHR | `90-95% LTHR` | Lactate threshold HR |
| Heart rate (RunPro extension) | `150-160bpm`, `155bpm`, `<150bpm`, `>170bpm` | — |
| Pace zone | `Z3 Pace`, `Z2-Z3 Pace` | Pace zones from threshold pace |
| % of threshold pace | `95-100% Pace` | Threshold pace (percent of threshold *speed*: 95% is slower, 105% faster) |
| Pace | `4:10/km Pace`, `4:05/km-4:15/km Pace`, `4:05-4:15/km Pace`, `5:00 Pace` (per km), `8:00/mi Pace` | — |

Zones are Z1 to Z5. Keywords and units are case-insensitive. Zones and percentages are resolved when
the run starts, with the profile of that run; if the needed value is missing (for example no threshold
pace) the preview shows a warning and the step runs with no target.

### Cadence (RunPro extension)

`175-185spm` or `180spm` (steps per minute). `rpm` is accepted as a synonym.

## Step intensity

Each step gets a FIT intensity from keywords in its cue, otherwise in the nearest header above it
(a bare `Nx` line counts as a header without keywords), otherwise *active*. Whole words,
case-insensitive, English and Italian:

| Intensity | Keywords |
|-----------|----------|
| Warm-up | `warmup`, `warm up`, `warm-up`, `riscaldamento` |
| Cool-down | `cooldown`, `cool down`, `cool-down`, `defaticamento` |
| Recovery | `recovery`, `recover`, `rec`, `recupero` |
| Rest | `rest`, `riposo`, `pausa` |

## Not supported (errors)

Ramps (`ramp`), power targets (`Z2` or `75%` without `HR`/`Pace`, `200w`, `% FTP`), `freeride`, timed
prompts (`<!>`) and nested repeats. Every error reports its line number; a text with any error is
rejected as a whole.

| Message | Cause |
|---------|-------|
| `Missing duration, distance or lap` | Step without an end condition |
| `Unrecognised '<token>'` | Unknown text after the end condition |
| `Only one target per step` / `Only one cadence per step` | Two targets or two cadences |
| `Zones are Z1 to Z5` | `Z6`, `Z0` |
| `Repeat count must be in 1..100` | `0x`, `101x` |
| `Repeat has no steps` | `Nx` followed by a blank line |
| `Nested repeats are not supported` | `Nx` inside a repeat block |
| `name: must be the first line` | `name:` after steps or headers |
| `Workout has no steps` | Only headers or empty text |
