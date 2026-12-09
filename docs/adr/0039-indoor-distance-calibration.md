# ADR 0039: Distance calibration per source and the post-run treadmill correction

- Status: proposed (accepted when issue #219 is merged)
- Date: 2026-12-09

## Context

An indoor run (ADR 0037) measures distance and pace with the watch's step-based estimate (Health Services,
no GPS) or with a footpod or Stryd. Both are off by a few percent per runner and shoe, and the treadmill
display is the only reference the runner has. RunPro had no way to correct either: the FIT file, Strava and
Health Connect showed the uncorrected distance, and every following run repeated the error.

A correction must not weaken the invariants. The journal holds the raw samples and is replayed for recovery
(R2) and export (R3); a stopped journal is closed and only deleted after the phone acknowledged its verified
FIT file; source switches are recorded and must not jump the distance (R5).

## Decision

**Factors per source.** `RunSettings.calibration` (`DistanceCalibration`, `:core:model`) holds one
multiplicative factor per source id, `0.70..1.30` with three decimals, `1.000` (no entry) by default:
`ble:<address>` for a footpod or Stryd, `watch:health-services` for the watch. The watch factor applies only
to an `INDOOR` run (outdoors the watch distance is GPS); a footpod's applies to every run. GPS and fused
location are never calibrated. The factors live in the watch preferences with the other run settings and are
snapshotted with them into the journal's `RunStarted` at Start, so a run, its recovery and its export always
use the factors it started with. Older settings and journals decode without factors (all `1.000`).

**Recording.** `RecordingStateMachine` applies the active factor of a sample's source when it counts it:
`DistanceTracker` multiplies each counted distance step by the factor of the source that measured it (its
readings, anchors and the bridge plausibility stay in the source's own units), and an admitted `SpeedSample`
is scaled before it reaches the current values, statistics, alerts and auto-pause. The journal keeps the raw
samples; a replay applies the same factors deterministically. At a source switch each segment keeps its own
source's factor and the hand-over is unchanged (no jump, the same switch event).

**Post-run "Calibrate and save".** After a manual stop of an `INDOOR` run of at least 500 m whose journal was
saved, the post-stop choice offers **Calibrate & save** beside **Save** and **Discard** (while the phone sync
is still deferred until Save). The runner sets the treadmill's distance in 0.01 steps of the display unit with
the crown or − / +, between half and one and a half times the recorded distance; a change of more than 20 %
shows a warning. Save runs `RunCalibration.calibrate` on a worker thread under the storage lock shared with the
phone sync and the history:

1. the journal is rebuilt (`RecordedRun`) and `factor = target / recorded`;
2. `JournalWriter.appendAfterStop` appends one `JournalRecord.DistanceCalibrated(targetMeters, factor)` after
   `RunEvent.Stopped` and fsyncs it. The closed prefix is never rewritten; only a damaged tail after it (a
   calibration cut by a power loss) is truncated first. A journal that is not stopped, already calibrated or
   holds unknown records is refused unchanged;
3. the source that measured most of the run's distance gets `factor used by the run × run factor` (clamped)
   in the saved settings, for the next runs;
4. only then is the phone sync requested.

A failure keeps the run as recorded and still sends it.

**Export.** `RecordedRun.from` reads the calibration and rebuilds the run with it as an extra scale on top of
the per-source factors, so session, lap and record distances, speeds and averages are all corrected; the FIT
encoder and `ExportVerifier` use the same rebuild, and the verifier also checks that the session distance is
the runner's target. A FIT file exported before the calibration no longer verifies and is written again. The
phone sync never deletes a journal that grew after its export (`VerifiedExport.journalBytes`): if the
uncalibrated file was acknowledged meanwhile, the journal is kept and the calibrated file is sent and replaces
it on the phone.

**Manual calibration.** **Settings → Indoor calibration** views, edits (±0.005) and resets the watch factor;
**Sensors → footpod/Stryd → Calibration** does the same for the paired foot sensor. Forgetting a sensor drops
its factor. Edits apply from the next run.

## Consequences

- R1: Start is unchanged; the factors are part of the settings snapshot the start already journals.
- R2: recovery replays raw samples with the snapshotted factors and restores the same calibrated totals. A
  calibration record is only valid after the stop; recovery never sees one.
- R3: the calibration is an fsynced append; the prefix stays byte for byte. Exports are verified against the
  calibrated rebuild, and a journal that changed after its export is never deleted on that export's ack.
- R5: source switches keep their events and continuity; each segment counts with its own source's factor.
- An app version older than #219 skips the calibration record as unknown and refuses to export that journal;
  journals only move forward through updates.
- The physical accuracy of the factors (watch vs footpod vs treadmill) is the owner's field check.

## Evidence

- `DistanceCalibrationTest` (`:core:model`): limits, rounding, indoor-only watch factor, run factor, warning,
  settings snapshot and legacy decode.
- `JournalCalibrationTest` (`:core:journal`): codec, append after stop with the prefix unchanged, cut tail,
  refusals leave the file unchanged.
- `DistanceCalibrationRecordingTest` (`:core:recording`): per-source factors across switches, outdoor watch
  uncalibrated, speed, raw journal samples, recovery and rebuild totals, post-run scale of distances, laps and
  speeds, `RunCalibration` (dominant source, refusals, only once, indoor and 500 m gate).
- `CalibratedExportTest` (`:core:fit`): calibrated FIT session, laps and records; an earlier file no longer
  verifies; a file without the calibration is rejected. `FitOutboxTest` (`:core:sync`): a journal calibrated
  after its export is kept and sent again calibrated.
- `RunProScreenTest`, `SettingsScreenTest`, `SensorScreenTest`, `WatchCalibrationTest` (`:wear`, Robolectric).
- Physical behaviour: *Indoor calibration check (#219)* in `docs/FIELD_TESTING.md`.
