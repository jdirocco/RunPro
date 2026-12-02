# ADR 0024: A stale takeover keeps the backup's samples of the stale window

- Status: proposed (accepted when issue #145 is merged)
- Date: 2026-12-01
- Amends: ADR 0013 (source arbitration), ADR 0016 (silent source keeps its metric)

## Context

Field report #145, run 2 of the #14 validation (52 min, screen mostly off, Polar H10, debug trace on). The
watch delivered a position for 3 101 of 3 103 s, but the FIT kept 2 100: 43 holes of about 16 s. Distance
was right (+1.2 % against Gear Tracker, #134), but speed was missing in about 800 records.

With the screen off, Health Services delivers location in batches up to 180 s late, while fused location
(ADR 0019) stays live. Each cycle:

1. Health Services holds LOCATION/SPEED/DISTANCE and falls quiet. Until `staleAfter` passes (15 s for
   location, 5 s for speed) the fused samples are observed but not admitted.
2. The STALE switch to fused location is dated at the moment the timeout fires, so every fused sample of
   the window is older than the switch and stays out.
3. The batch arrives, its newest samples are fresh, and Health Services takes back the metric
   (`HIGHER_PRIORITY`). The batch's older samples stay out, which is right, because fused covered them.

ADR 0016 fixed the case without a backup: the silent source keeps the metric and its late batch counts. Once
a backup exists, the timeout window is lost on every round trip (55 for speed and 39 for location in this
run).

## Decision

- `SampleGate` holds the observed but not admitted samples of each metric's non-active sources, at most
  `2 × staleAfter` back and 64 per metric. DISTANCE and ELEVATION are excluded, because their trackers
  bridge switches themselves (ADR 0028, distance continuity).
- When a timeout makes the active source stale and another source takes over (`STALE`), the switch is dated
  at the new source's first held sample after the metric's last admitted sample. Those held samples are
  admitted in order, as late samples are under ADR 0016: they count, but they are not displayed and they
  do not drive auto-pause or alerts.
- A STALE switch without held samples (distance, elevation, or a backup that only just appeared) is dated
  just after the old source's last admitted sample. Run events stay in time order, and dating it at
  the timeout would push a later backfill of another metric after it and drop that backfill.
- A loss reported before the timeout (GPS lost, BLE disconnect) keeps the time of the report, as before.
- `HIGHER_PRIORITY` switches are unchanged. A late batch of the replaced source still stays out
  (ADR 0013), because the backup covers those seconds.
- Journal: no format change. The backfilled samples are written right after the switch event that admitted
  them, so recovery and export admit the same samples by replaying the recorded decisions
  (`RecordingStateMachine.backfilled`).

## Consequences

- R4 is strengthened: a source going quiet no longer drops the data a live backup delivered meanwhile.
- R5 is unchanged: every switch is still recorded, only its time moves back to when the old source fell
  silent.
- R2 is unchanged: recovery rebuilds the same samples and totals from the journal.
- Not covered: a late batch of the replaced source still cannot fill the seconds the backup skips (fused
  location skips about one second in four here), nor a gap before any backup exists (16 s of HR at the start
  of this run, before the strap connected). Both would need samples admitted out of time order.
- How often Health Services delivers with the screen off is still issue #110.

## Evidence

- `StaleWindowBackfillReplayTest` (`:tools:replay`) replays the field trace
  `2026-12-01-stale-window-backup-dropped.jsonl.gz` through a real journal. Before: 2 111 s of positions,
  longest hole 17 s. After: 2 530 s, at least as many as fused location delivered on its own, longest hole
  6 s, longest speed hole 4 s. Distance and totals are equal after recovery.
- `FusedLocationArbitrationTest`: the switch is dated at the first fused position after the last Health
  Services one, every second has a position after recovery, the replaced source's batch stays out, and held
  samples older than the last admitted one are not replayed.
- `EngineJournalReplayTest`: the journal holds exactly the accepted and backfilled samples.
