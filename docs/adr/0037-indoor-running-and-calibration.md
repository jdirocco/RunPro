# ADR 0037: Indoor (treadmill) running mode

- Status: proposed (accepted when issue #218 is merged)
- Date: 2026-12-09

## Context

RunPro recorded every run as an outdoor run: Health Services `ExerciseType.RUNNING` with GPS, fused location
as backup (ADR 0019) and a FIT session `running / generic`. On a treadmill this keeps GPS on for nothing
(battery), lets a drifting indoor fix add distance, and uploads an activity that Strava and Health Connect
show as an outdoor run with a scribbled or empty map.

The owner's capability check on the Galaxy Watch 5 Pro (#217, Health Services 0.99.6, 2026-12-08) found
`ExerciseType.RUNNING_TREADMILL` supported with heart rate, distance, speed, steps per minute and step count,
and without `LOCATION`, `PACE` or elevation types. Its live behaviour during a treadmill run (how distance and
speed are estimated with `gpsEnabled = false`) is still to be observed on the watch.

This ADR covers the indoor mode MVP (#218). Calibration of the wrist (step-based) distance against the
treadmill or a footpod is future work and not decided here.

## Decision

**Run mode.** `RunSettings.runMode` (`:core:model`): `OUTDOOR` (default) or `INDOOR`. Like every pre-run
choice it lives in the saved `WorkoutSettings` and is copied into `JournalRecord.RunStarted` at the start, so a
journal says how its run was recorded. Journals written before #218 have no `runMode` in their workout JSON
and decode as `OUTDOOR` (R2). The mode cannot change while a run records: the engine accepts
`ConfigureWorkout` only while idle or warming up.

**Choice in the warm-up.** Home is unchanged. In the warm-up the GPS chip is a one-tap toggle: outdoor shows
the GPS readiness as before; indoor shows a treadmill and the pace source (`steps` from the watch, `footpod`
when a footpod or Stryd is the speed or distance source, `footpod…` while a paired one is still connecting).
The tap saves the new mode in the preferences (it is the default of the next run, for free runs and structured
workouts alike) and sends `ServiceCommand.CONFIGURE`; `ServiceStartPolicy` forwards it only during the warm-up
as `ConfigureWorkout` with the saved settings, the same input Start already sends. **Settings → Run mode**
sets the same default. The chip shows the engine's mode, never a guess of the UI.

**Health Services.** `ExerciseCapabilities` reports the `RUNNING_TREADMILL` support and data types beside
`RUNNING`. `ExercisePlan.of(capabilities, permissions, mode)`:

- outdoor: unchanged (`RUNNING`, every supported and permitted data type, GPS with location);
- indoor: never `LOCATION` or `ELEVATION`, `gpsEnabled = false`; `RUNNING_TREADMILL` with its own supported
  data types when the watch has it, otherwise `RUNNING` without GPS (automatic fallback). Location and
  elevation are not reported as missing, and no location permission is needed.

`ExerciseController.follow(phase, mode)` applies the mode before the phase, so a toggle published together
with the start still starts in the chosen mode. A mode change after the warm-up was prepared re-sends
`prepareExercise` with the new type and warm-up sensors; if Health Services refuses a second warm-up the first
one stays (not a failure) and the start still uses the chosen mode. Once the start is requested, or an exercise
is adopted after a restart, the mode no longer changes the exercise.

**Fused location** (`FusedLocationController.follow(phase, mode)`) is never requested in an indoor run, and a
switch to indoor during the warm-up removes its updates. `RecordingService` passes the engine's mode to both on
every phase change and on every mode change.

**Export.**

- FIT: session `sport = running`, `sub_sport = treadmill`; laps carry `sub_sport = treadmill`. Outdoor files are
  byte-identical to before (session `generic`, no lap sub sport). The verifier checks both (R3). An indoor run has
  no position because none is recorded (no Health Services location, no fused location).
- Health Connect: `EXERCISE_TYPE_RUNNING_TREADMILL`, active segments `EXERCISE_SEGMENT_TYPE_RUNNING_TREADMILL`
  (the only running segment that type accepts), pauses unchanged.
- Strava: a FIT file whose session is `treadmill` is uploaded with `trainer=1`.

## Consequences

- R1: the toggle acts only in the warm-up; a recording run keeps its snapshot. Start is unchanged.
- R2: the mode is in the journal's run start; crash recovery restores it, and a restored indoor run restarts
  neither GPS nor fused location. Old journals stay readable.
- R3: the FIT sub sport is part of the verification; outdoor files do not change.
- R4: an indoor run never depends on GPS; losing the footpod falls back to the watch's distance as before.
- R5: source switches are unchanged (footpod ↔ watch distance and speed); no location source exists indoors.
- R6: the toggle is a service command and an engine input; the controllers only queue work.
- An app version older than #218 cannot read a journal that has `runMode` (its workout JSON parser rejects
  unknown keys). Journals are never shared between versions except through an update, which is forward only.
- Indoor distance and pace depend on Health Services' step-based estimate (or a footpod) and are not
  calibrated yet; that, and re-warming up on the real watch, are for the owner's field check.

## Evidence

- `RunSettingsTest` (`:core:model`), `JournalCodecTest` (`:core:journal`): snapshot round trip, legacy decode.
- `ExercisePlanTest`, `ExerciseControllerIndoorTest`, `FusedLocationControllerTest`, `ServiceStartPolicyTest`
  (`:core:recording`).
- `IndoorExportTest` (`:core:fit`): the easy-run replay without location as an indoor run exports a verified
  `running / treadmill` FIT without coordinates; a tampered sub sport is not verified; a crashed indoor run is
  restored as indoor and exports as treadmill. Outdoor bytes: `StructuredWorkoutExportTest`.
- `FitToHealthConnectMapperTest`, `StravaUploaderTest` (`:core:sync`), `HealthConnectRecordMapperTest`
  (`:mobile`, Robolectric with the real SDK constructors).
- `HealthServicesMappingTest`, `RecordingServiceIndoorTest`, `RunProScreenTest`, `SettingsScreenTest`
  (`:wear`, Robolectric).
- Physical behaviour: *Indoor run check (#218)* in `docs/FIELD_TESTING.md`.
