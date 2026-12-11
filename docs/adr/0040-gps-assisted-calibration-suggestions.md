# ADR 0040: GPS-assisted calibration suggestions

- Status: proposed (accepted when issue #220 is merged)
- Date: 2026-12-10

## Context

ADR 0039 (#219) gave every footpod or Stryd and the watch's indoor (step-based) distance a calibration factor,
set by hand or by "Calibrate & save" after a treadmill run. A runner without a trustworthy treadmill display has
no reference, yet most runs are outdoors with a GPS that, on open ground and at a steady pace, measures distance
within about 1 %. A journal already keeps everything needed to compare: the GPS fixes with their accuracy, the
foot sensor's raw cumulative distance (as the active source or as the backup reading of #134) and the cadence.

A suggestion must never weaken the invariants or surprise the runner: the user's calibration is never overwritten
silently, a journal is never written, and the run reaches the phone whatever the analysis does.

Post-run scheduling and storage locking are superseded by ADR 0041 (#243).

## Decision

**Analysis (`:core:recording`, pure JVM).** `GpsCalibration.analyze(journal)` reads a complete stopped run (never
an unfinished or partly unknown one) and cuts it into clean segments:

- outdoors from the GPS track of the location source with the most accurate fixes (sources never mixed);
- indoors from the watch's own cumulative distance.

A step between two readings is clean when both fixes report an accuracy of at most 10 m, they are at most 5 s
apart, the run was recording (not paused or stopped) at both, and the speed is a running one (1.8–7 m/s); a
standing runner, walking, a GPS jump or a poor fix ends the segment. Segments last 60 s to 2 min, so a stretch of
multipath stands out: segments whose ratio is more than 10 % from the run's median are left out. A comparison
needs at least 1 km and 5 min of clean segments. On those segments:

- each footpod or Stryd's raw distance (interpolated at the segment ends, a reset leaves the segment out) gives
  `factor = gps / sensor`. Raw samples make it absolute: it does not depend on the factor the run applied;
- the steps (cadence integrated, each reading valid up to 10 s) give the stride: outdoors the GPS distance per
  step, indoors the watch's distance per step.

**Advice (`CalibrationAdvisor`, `CalibrationAdvice` in `:core:model`).** An outdoor run suggests its factor for
each foot sensor, normalised like ADR 0039 (three decimals), when it is within 0.70–1.30 and differs from the
saved factor by at least 0.01; a run that confirms the saved factor withdraws an older suggestion, an implausible
one changes nothing. It also keeps its stride as the outdoor reference. The watch's distance outdoors is GPS, so
the watch is calibrated indirectly: an indoor run, not already corrected with "Calibrate & save", at a cadence
within 8 steps/min of the outdoor reference suggests `steps × outdoor stride / watch distance`. One suggestion per
source is pending; a newer run replaces it.

**Storage.** The advice lives in its own watch preferences (`calibration-advice`), apart from `RunSettings`: it
is not snapshotted into journals, not published to the phone (#223) and has no effect on any run. Loading drops a
suggestion the saved factor already matches; forgetting a sensor drops its suggestion.

**When.** On **Save** after a manual stop, `WatchCalibrationAdvisor` reviews the run on its own thread under the
storage lock shared with the phone sync and the history (so the journal cannot be deleted meanwhile), saves the
advice, then requests the phone sync in a `finally`: a failure only loses the suggestion. Automatic stops,
discarded runs and "Calibrate & save" are not reviewed.

**Confirmation.** Never a dialog. The summary of the run that made a suggestion shows one line ("GPS suggests
foot sensor ×1.042 · Sensors"). **Sensors → sensor → Calibration** and **Settings → Indoor calibration** show the
factor with the suggestion (`×1.000 · GPS ×1.042`), and their editor offers **Apply GPS ×…** and **Dismiss GPS**
before the manual ± / Save / Reset, with a page that says what the suggestion was measured on. Applying saves the
factor exactly like a manual edit (from the next run, published to the phone); dismissing only drops it.

## Consequences

- R1: Start and recording are unchanged; a suggestion only becomes a factor when the runner applies it, and the
  factor is snapshotted at the next start as in ADR 0039.
- R2/R3: the journal is only read; the review holds the storage lock and always requests the sync afterwards.
- R6: the review runs on its own executor, never on the main or recording thread.
- The thresholds are conservative guesses; their fit on real runs (urban GPS, the cadence match for the watch) is
  the owner's field check. A treadmill calibration stays the better reference for the watch.
- The indoor watch suggestion depends on an earlier outdoor run with a usable cadence source.

## Evidence

- `CalibrationAdviceTest` (`:core:model`): replace, apply, dismiss, pending filter, validation, JSON round trip.
- `GpsCalibrationTest` (`:core:recording`): journaled replays through `RecordingSession`: pause, poor accuracy and
  multipath left out; raw factor whatever the run applied; journal unchanged; a reset leaves its segment out;
  minimum clean total; unfinished runs; the indoor watch stride against an outdoor reference, cadence mismatch and
  treadmill-calibrated runs; the `easy-run-30min` trace with a footpod 5 % short suggests ×1.053.
- `WatchCalibrationAdviceTest`, `SettingsScreenTest`, `SensorScreenTest`, `RunProScreenTest` (`:wear`,
  Robolectric).
- Physical behaviour: *GPS calibration suggestion check (#220)* in `docs/FIELD_TESTING.md`.
