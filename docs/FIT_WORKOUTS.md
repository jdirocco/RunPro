# FIT workout import

`FitWorkoutImporter.parse(bytes, fallbackName, id)` in `:core:fit` reads a FIT **workout**, using the
existing Garmin SDK (ADR 0009), into the structured model of ADR 0025. It returns
`FitWorkoutImportResult.Success(workout)` or `Failure(errors)`. A failure never contains a partial
workout. Each step error carries the original FIT `message_index`; file-level errors have no index.
The caller supplies bytes on an import worker. Phone sharing and watch library UI are separate work.

The header and CRC must be intact, `file_id.type` must be `WORKOUT`, and there must be exactly one
`workout` message. Sport must be running, generic or absent. `num_valid_steps`, when present, must
match the number of step messages. Steps are ordered by `message_index`; missing or duplicate indexes
are errors.

| FIT field/form | Model |
|---|---|
| `wkt_name` | Workout name; otherwise the trimmed fallback name, then `Workout` |
| `wkt_step_name`, otherwise `notes` | Step cue (blank strings ignored) |
| `intensity` | Warm-up, active, recovery, rest, cool-down; interval/other/absent become active |
| `TIME`, raw milliseconds | `StepEnd.Time` in whole seconds (1 s to 24 h) |
| `DISTANCE`, raw centimetres | `StepEnd.Distance` in metres (up to 1000 km) |
| `OPEN` duration | `StepEnd.Lap` |
| `REPEAT_UNTIL_STEPS_CMPLT` | `duration_value` references the first step through the preceding step; `target_value` (`repeat_steps`) is the total count, 1..100 |
| `SPEED`, target 1..5 | Symbolic pace zone |
| `SPEED`, target 0 | Custom low/high speed in m/s → pace range in s/km, fastest bound first |
| `HEART_RATE`, target 1..5 | Symbolic HR zone |
| `HEART_RATE`, target 0 | Custom values >100 are bpm +100; values 1..100 are percent of max HR |
| `CADENCE`, target 0 | Custom low/high cadence in steps/minute |
| `OPEN` target | No target |

The default id is a slug of the workout name; callers can supply a library id. Zones and HR percentages
remain symbolic until run start, using the runner's settings as described in `WORKOUT_SYNTAX.md`.

Repeat markers wrap the referenced preceding steps, without adding an extra iteration. A repeat inside
a repeat (including overlapping repeat ranges) is rejected. Other duration conditions, power/other
targets, cadence zones, mixed HR percentage/bpm bounds, and secondary targets are errors. Fractional
seconds are rejected because the model stores integer seconds; no duration or target is rounded into a
different workout. Custom bounds must be present, positive and ordered.

`FitWorkoutImporterTest` and `FitWorkoutImportErrorsTest` encode their fixtures with the SDK before
importing them. They cover supported durations, all intensities, every zone and custom target form,
repeat expansion, corrupt files and validation failures. No external tool export is claimed verified;
owner-provided real files can be committed under `testdata/workouts/fit/` when available.
