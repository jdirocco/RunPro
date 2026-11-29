# ADR 0022: Distance continues across source switches

- Status: proposed (accepted when issue #134 is merged)
- Date: 2026-11-29
- Amends: ADR 0013 (distance baselines), ADR 0019 (uncovered seconds at a hand-over)

## Context

Field report #134 (2026-11-29, 60 min run on the Galaxy Watch 5 Pro, screen mostly off, Gear Tracker on
the same strap as reference): RunPro recorded 8 250 m, Gear Tracker 9 523 m (−13 %). Each watch source alone
was within 3 % of the reference.

With the screen off Health Services delivers only when the screen turns on (batches 4–70 s late, #110).
Distance and speed go stale after 5 s and switch to `watch:fused-location`, which stays live; the batch
switches them back. ADR 0013 restarted the distance baseline at every switch: the first reading of the new
source only set its offset. Each round trip lost the stale window plus a sample interval, about 7 s of
running; 77 round trips cost 1 272 m. ADR 0019 had accepted "the uncovered seconds at a switch boundary"
as negligible, which holds for rare GPS hand-overs, not for one every screen-on.

## Decision

- `DistanceTracker` keeps, for every source that does not hold distance, an **anchor**: its last reading at
  or before the end of the last counted step. On a switch the new source continues from its anchor; of its
  first step only the share after the last counted step is kept (linear in time), so the hand-over neither
  loses the gap nor counts the overlap twice. Counter offsets are never added: only each source's own
  increments count.
- A bridge faster than 12 m/s is no distance (a footpod reconnecting with a new offset): that step starts a
  new segment as before. A decrease still means a reset; a bridge across a pause is still dropped.
- Distance samples observed but not admitted (backups) are **journaled**, after the switch decisions as
  before, so recovery and export rebuild the same anchors and totals (R2). They are not admitted on
  restore: FIT records, the displayed value and the alerts see only admitted samples. Journals written
  before this change have no backup samples: a switch back to a source that held distance earlier continues
  from its last reading, any other switch starts from the first reading as before.
- Source selection, `staleAfter`, switch events (R5) and elevation are unchanged.

## Consequences

- The 2026-11-29 field trace (`2026-11-29-hs-batch-source-switches.jsonl.gz`) records 626 m where fused
  location alone measured 632 m (was 519 m). `BatchedSourceSwitchReplayTest` and the round trip in
  `FusedLocationArbitrationTest` pin this; two unit expectations that encoded the lost seconds changed.
- The journal grows by one distance sample per second of a live backup source (fused location while Health
  Services is active), about 60 bytes/s.
- Position gaps at the same hand-overs (late Health Services fixes are not written to the FIT, ~16 s per
  round trip) are a separate problem and are not addressed here.
