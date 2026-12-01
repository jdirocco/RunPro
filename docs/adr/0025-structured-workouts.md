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

### Engine (#152, `:core:recording`)

- `WorkoutSettings.structuredWorkout` holds the selected workout; `run_started` journals it inside the
  settings JSON, so the snapshot is additive and older journals decode with it absent. The legacy
  `WorkoutSettings.workout` (#24 template) is kept only to replay journals written before #152, and the
  two are mutually exclusive. `WorkoutSettings.migrateLegacyWorkout()` turns saved settings into the
  equivalent structured workout; the watch applies it when loading its preferences, so every new run
  executes a `StructuredWorkout`.
- One `WorkoutController` runs both kinds over `expand()`. Time steps end on the active timer, with
  catch-up to the exact boundary; distance steps end at the first admitted sample reaching the
  distance; `lap` steps never end by themselves. Each end is an ordinary `LapMarked` event
  (TIME/DISTANCE/MANUAL), so FIT lap triggers are unchanged. After the last step the run keeps
  recording and later manual laps are plain splits; free-run auto-laps stay off.
- **Lap button**: in a structured workout every `LapMarked` advances one step while steps remain, the
  manual ones included. In legacy journals manual laps keep their old meaning (a split that does not
  advance the stage). Recovery and export replay the journaled lap events through the same
  `marked()` call, so the step index and step baselines (timer, distance) are rebuilt exactly; nothing
  is inferred from timing.
- **Double-press guard**: a lap press less than 2 s (monotonic) after an automatic step end is
  rejected (`handle` returns false) and not journaled. The 1 s tick can deliver a time step end just
  after the runner pressed lap to end that same step; without the guard the press would skip the next
  step. Because rejected presses never reach the journal, replay is unaffected.
- **Targets** are resolved once from the run's settings snapshot. While a step with a resolved HR or
  pace target is active, that target replaces *both* global HR and pace alert bounds of ADR 0020 (the
  other metric is off for that step: a recovery step in Z1 should not trigger a global "too slow"
  alert). Steps without a target, with an unresolved one, and the time after the last step use the
  global bounds. Alert kinds, cooldown, freshness, paused silence and silent recovery are unchanged.
  Cadence ranges are exposed as `cadenceStatus` only; there are no cadence alerts (no global cadence
  alert exists to override).
- **Progress** (`RunState.workout`): workout name, current `ExpandedStep` (with repeat position),
  step count, resolved target and in/below/above status (for pace, below = slower), cadence status,
  remaining time or metres (none for `lap` steps), next step and `countdown`.
- **Countdown**: 3-2-1 in the last three seconds of a time step (as in #24) and, for distance steps,
  one pulse per 15 m in the last 45 m (3 at ≤ 45 m, 2 at ≤ 30 m, 1 at ≤ 15 m). 15 m is about 4 s at
  4:00/km, so a 1 Hz distance source does not skip a band at running speed. The watch feedback
  vibrates on `countdown` changes and never runs while paused.
- **Laps** carry `LapTotals.step` (expanded index and intensity) in structured runs only; free runs and
  legacy journals have none, so their FIT files stay byte-identical and earlier exports still verify.

### Watch library and screens (#153)

- **Storage** (`WorkoutLibrary`, `:core:sync`, next to the other file stores the phone sharing issue will
  reuse): one `ModelJson` file per workout in `files/workouts/`, named `<id>.json` for ids of
  `[A-Za-z0-9_-]` (up to 64 chars), `w-<32 hex of SHA-256>.json` otherwise. A save writes
  `.incoming-*.part`, forces it and renames it over the target (atomic move, plain replace as fallback),
  so a killed process leaves the old or the new workout. Loading removes leftover temp files and skips,
  without deleting, any file that does not decode, fails model validation or whose id does not map to its
  file name (delete works by id); skipped files are counted on the list screen and reported, with their
  bytes, by the diagnostics export.
- **Migration**: the pre-library interval template (saved settings migrated by #152) becomes a library
  entry once; a marker file makes it one-shot, so a deleted entry never returns.
- **Selection**: the library is never read by a run. **Free run**, the tile's **Get ready** and a
  preview's **Start** save `WorkoutSettings.structuredWorkout` (null for a free run) and send `PREPARE`;
  the service passes the saved settings to the engine, which refuses configuration after the start, and
  `run_started` journals the snapshot (R2). Deleting or replacing a workout never changes a run in
  progress or its export.
- **Screens**: no editor (owner decision). Home → **Workouts** lists name, planned time/distance and step
  count (`StructuredWorkout.totals()`), then the options of every run (free-run auto-lap, IMU, data
  screens); the preview expands the steps with intensity colour, end, the target resolved against the
  current profile or a "no target" warning, **Start** and **Delete** (with confirmation). The old interval
  editor is removed.
- **Run**: a structured workout adds a first page (step `n/N` and repetition, remaining time/distance or
  "Tap Next step to continue", target range with in/below/above words, next step) and a one-line strip
  above the data pages. The lap wedge reads **Next step** while steps remain, **Lap** after completion.
  The always-on screen (ADR 0022) shows step and target without a countdown; a step change is a lap and
  redraws at once.

### Phone sharing (#154)

- **Share & Open-with target** (`:mobile` `WorkoutShareActivity`): accepts `ACTION_SEND`,
  `ACTION_SEND_MULTIPLE` and `ACTION_VIEW` for `text/plain` and FIT workout files (`*.fit`,
  `application/vnd.ant.fit`, `application/fit`, `application/octet-stream`), also reachable from the phone
  launcher (**Workouts on watch**) to manage sent workouts. `WorkoutImporter` (`:core:sync`) routes text to
  `WorkoutTextParser` (#149) and FIT files (by `.FIT` header signature, `.fit` name or MIME type) to
  `FitWorkoutImporter` (#151), with a 1 MiB stream limit. The screen shows the expanded step list
  (`WorkoutSummaryFormatter`) or line-numbered/step errors with one **Send to watch** button and no editor,
  plus the list of sent workouts (`files/sent-workouts`) with **Delete from watch**.
- **Transfer**: `DataClient` items at `/runpro/workouts/<key>` carrying canonical model JSON wrapped with
  `schemaVersion = 1` and `sentAtEpochMillis` (details in ADR 0010 addendum). On the watch,
  `WorkoutSyncListenerService` applies changes and deletions through `WorkoutSyncInbox` into
  `WorkoutLibrary` with the same atomic rules and bumps `WatchWorkoutSync.revision`; unknown versions are
  rejected without crashing and active runs are never touched.

### FIT laps

Structured laps write `intensity` (1:1 from `StepIntensity`) and `wkt_step_index`. The index follows
the FIT `workout_step` layout: a repeat lists its steps once followed by its own "repeat until" step, so
the steps after a repeat move one index further (`RunProFit.workoutStepIndexes`). `ExportVerifier`
checks both fields.

Since #160 the activity file of a structured run also holds the `workout` message (name, sport running,
`num_valid_steps`) and one `workout_step` per FIT step, after the `device_info` messages: step name,
intensity, duration (time in ms, distance in cm, `open` for `lap` steps) and, for a repeat, a
`repeat_until_steps_cmplt` step whose `duration_value` is its first step and `target_value` the count.
Targets are written as custom ranges (`target_value` 0) resolved from the run's settings snapshot, i.e.
the bounds the engine used: heart rate as bpm + 100, pace as speed in mm/s, cadence in steps per minute
(the units `FitWorkoutImporter` reads). An open bound (Z5, `<150bpm`) is left out; an unresolved target
is written as `open`, as the step ran. A cadence range is the secondary target when the step has an HR
or pace target, otherwise the primary one. Free and legacy runs carry no workout messages, so their files
stay byte-identical. `FitWorkoutExport` builds the messages for both `FitEncoder` and `ExportVerifier`,
which requires the decoded messages to match exactly, in order (R3). How Garmin Connect and Strava show
them is an owner check (`docs/FIELD_TESTING.md`).

### Conformance fixtures

`testdata/workouts/<name>.txt` + `<name>.json` and `testdata/workouts/errors/<name>.txt` +
`<name>.errors` (`<line>: <message>`) are the conformance suite of the syntax, run by
`WorkoutFixturesTest` and reused by the HTML editor.

## Consequences

- #149 added no dependency and changed no recording, journal, BLE or export code. #152 changes
  recording, the journal snapshot and export: the snapshot is additive (R2), recovery rebuilds the step
  from journaled laps (R2), lap triggers and legacy exports are unchanged and the new lap fields are
  verified (R3). No sensor, BLE or threading code changes (R4–R8).
- The parser accepts a subset of intervals.icu; new forms must be added to `WORKOUT_SYNTAX.md`, the
  fixtures and the HTML editor together.

## Evidence

#154: `WorkoutSyncProtocolTest` (`:core:sync`: canonical JSON round-trip, `schemaVersion = 1`,
`sentAtEpochMillis` byte uniqueness for re-sends, committed fixtures round-trip, unknown schema versions
rejected without throwing, malformed/oversize payloads rejected, plain and reversible hex path mapping),
`WorkoutSyncInboxTest` (atomic watch-side save/replace, version rejection leaving existing workouts
untouched, path-id mismatch rejection, deletion propagation, failed atomic rename rollback),
`WorkoutImportTest` (text and FIT classification/parsing, line-numbered errors, expanded step summary
formatting, `PhoneWorkoutSender` send/delete/failure retention), `WorkoutSyncListenerServiceTest` (`:wear`:
manifest `DATA_CHANGED` filter, save/reject/delete into `WatchStorage.workouts`, isolation from an active
`RecordingStateMachine` run) and `WorkoutShareActivityTest` (`:mobile`: manifest resolution for
`ACTION_SEND`, `ACTION_SEND_MULTIPLE` and `ACTION_VIEW` across text and FIT inputs, expanded step preview
with no `EditText`, line-numbered error display, FIT open-with, batch send, transport error handling,
Delete from watch, and launcher navigation).

#153: `WorkoutLibraryTest` (`:core:sync`: round trip, replace, failed write before the rename keeps the old
file, leftover temp file, corrupt/invalid/misnamed files skipped and kept, hashed ids, one-shot migration,
committed fixtures load), `WorkoutTotalsTest` (`:core:model`), `WatchWorkoutsTest` (migration, skipped
files, deleting the running workout leaves the run unchanged) and `WorkoutLibraryScreenTest` (list, empty
and skipped states, preview targets and warnings, Start/Free run selection, delete confirmation, run page
states, step strip, Next step control, previews in both themes).

#160: `StructuredWorkoutExportTest` (`:core:fit`: workout and step messages, repeat layout, resolved
and open target bounds, unresolved targets, verifier rejection of every changed field and of missing,
duplicate or reordered messages, disk export removing a file without the workout, free and legacy file
hashes unchanged).

#152: `StructuredWorkoutEngineTest` (`:core:recording`: step ends, lap-button advance on every step type,
double-press guard, progress and countdown, pause, sparse distance, target resolution and status, alert
override and restore, recovery mid-step from a real journal, legacy journal replay, free runs),
`WorkoutSettingsMigrationTest` (`:core:model`), `StructuredWorkoutReplayTest` (`:tools:replay`: the
committed `structured-workout` trace, and five process deaths mid-step through real journals and
`JournalRecovery`), `ExportVerificationTest` (FIT lap intensity and `wkt_step_index`, legacy export
unchanged) and the watch `WorkoutFeedbackTest`/`WorkoutScreenTest` (distance countdown, preference
migration, interval editor round trip).

#149:

`:core:model` tests: `WorkoutTextParserTest` (every syntax form and error case), `StructuredWorkoutTest`
(golden JSON, round trips with `ModelJson` and `WorkoutJson`, validation, `expand`, legacy conversion,
target resolution) and `WorkoutFixturesTest` (the committed fixtures).
