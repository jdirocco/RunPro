# ADR 0046: Health Services stays an active source between batches

- Status: proposed (accepted when issue #302 is merged)
- Date: 2026-12-31
- Amends: ADR 0016 (silent source keeps its metric)

## Context

On the 2026-12-31 treadmill run (#302) the screen was off most of the time and Health Services, the only
source of distance, speed and cadence, delivered every 15–20 s. ADR 0016 removes a silent source from
`RunState.activeSources` at the 5 s stale timeout, so the three metrics left and returned with every batch:
80 times in 50 min, 164 `active sources:` lines in the sensor log. No data was lost.

## Decision

- A silent Health Services source stays in `RunState.activeSources` until its last reading is 30 s old. That
  covers the observed 15–20 s with margin. After 30 s it leaves, as before.
- Only the listing changes. At `staleAfter` the source is still silent: the shown value clears, HR/pace and
  GPS alerts behave as before, and an eligible backup takes over with a recorded `STALE` switch.
- A reported loss (GPS lost, 0 bpm) removes the reading and ends the window at once.
- BLE and all other sources have no window: they stream, so silence means a dropout (R4, R8).
- `StatePublication` publishes a sample batch that makes a value appear or clear. Before, the returning
  active source caused that publication; without it a woken screen would show `--` until the next tick.

Rejected: raising `staleAfter` for Health Services, which would delay the takeover by a backup and show old
values as current; filtering only in `RunLogNotes`, which would leave the state flapping.

## Consequences

- The wrist icon can be shown without a heart rate value for up to 25 s; the value itself is never stale.
- `--` for pace and cadence can still appear on wake until the batch arrives, because the last value is old.
- Batches more than 30 s apart still produce one drop and one return each.
- Journal, FIT, totals and recovery are unchanged: `activeSources` is not persisted.

## Evidence

`IndoorBatchReplayTest`, `SourceArbitrationTest`, `StatePublicationTest`.
