# ADR 0042: Silent BLE sensors: connected on first sample, slow retries

- Status: proposed (accepted when issue #242 is merged)
- Date: 2026-12-11

## Context

On 2026-12-11 a paired Zwift RunPod accepted 92 connections during a 50m41s run, enabled its RSC
notifications every time, and never sent a single notification. Each session went Streaming → five
seconds of silence → Resubscribing → Closing, and 136 more connects timed out. Two parts of the existing
policy turned this into noise and battery drain (#242, 22.5 %/h against an 8 %/h budget):

- `BleSensorLink` reported `SensorEvent.Connected` as soon as the CCCD writes succeeded, and
  `SensorEvent.Disconnected` when that session closed. Every silent session became a sensor lost/back
  alert pair (55 lost and 54 back alerts after the 30 s rate limit), each waking the screen.
- Backoff (ADR 0033) caps at 8 s so that a sensor back in range streams again within R8's 10 s. Retries
  reset only on data, but nothing distinguished a sensor that is out of range from one that is reachable
  and silent, so the watch reconnected, discovered and wrote CCCDs every 8–14 s for the whole run.

## Decision

- **Connected means data.** `BleSensorLink` reports `Connected` with the first sample of a session,
  before delivering that sample, and `Disconnected` only when such a session closes. A session that
  subscribes but delivers no sample reports neither. Drops and reconnects on the diagnostics screen count
  only those sessions. A silent session counts as a failed setup towards the GATT cache refresh, since a
  stale cache can subscribe the wrong handle.
- **Silent sensors retry slowly.** `BleConnectionStateMachine` counts sessions that reached Streaming and
  closed without a single measurement notification. Connect, discovery or subscription failures do not
  change the count; any notification resets it to zero. From three such sessions in a row, every backoff
  (including after connect timeouts) is 15 s, then 30 s, then 60 s, repeating 60 s, and the transition is
  logged as `retry in N ms after K silent sessions`. `start` resets the count.
- The fast schedule (1/2/4/8 s) is unchanged for every other case: a sensor that streamed and dropped,
  sensors out of range (connect timeouts only), GATT 133, stalls that recover.

## Consequences

- R8 is unchanged for a sensor that has streamed: one notification ends the slow pace, and the next
  dropout reconnects on the 1 s step. A sensor that stays reachable but silent for three sessions (about
  40 s) and then starts sending data waits up to 60 s plus setup: it is not a dropout of a working sensor,
  and reconnecting every 8 s cost the radio far more than the 60 s wait costs the runner. A stationary
  footpod that does not notify at rest may hit this in the warm-up.
- R4 is unchanged: neither component issues recording commands; the run keeps its watch sources.
- Replaying the field sessions through the link (`SilentFootpodReplayTest`) gives 53 GATT sessions and
  277 s with a client open, against 229 sessions and 1 233 s in the field, with no sensor alert.
- Why the RunPod sent nothing is not known: the adapter subscribes the same way that works for the Polar
  H10 and for the RunPod on earlier runs. That needs the owner (pod on the shoe and awake, other apps).
