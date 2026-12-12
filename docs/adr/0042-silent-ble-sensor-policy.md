# ADR 0042: Silent BLE sensors: connected on first sample, slow retries

- Status: proposed (accepted when issue #242 is merged)
- Date: 2026-12-11
- Updated: 2026-12-12 (#259)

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

The 2026-12-12 F3/F4 log (#259) shows another case: a paired H10 and RunPod left out of range
made 39 attempts and 38 connect timeouts each across five BLE lifetimes. Timeouts did not count as
silent sessions, so neither sensor left the 8 s retry cap despite never delivering a measurement.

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
- **Never-seen sensors back off on connect timeouts too (#259).** Three consecutive CONNECT deadlines
  move retries to 15/30/60 s, repeating 60 s. A successful connect or another recovery cause resets
  this timeout streak; late successful callbacks at the deadline still count as timeouts. Close retries
  do not count again. The slower of the silent-session and timeout schedules applies, logged with its
  cause (`retry in N ms after K consecutive connect timeouts`). Stop/start resets both counters.
- **A measurement protects the fast schedule for the lifetime.** After any required measurement
  notification, slow retries stay disabled until stop/start, even if later sessions time out or subscribe
  silently many times. The 1/2/4/8 s progression still resets only when all required streams notify.
  This covers R8 after a sensor has worked during warm-up or recording. Explicit GATT errors alone
  retain the fast schedule.
- Keep bounded `autoConnect=true` reconnects and the close barrier. Leaving an Android background
  connection pending indefinitely would change the GATT lifecycle and require platform evidence about
  discovery, watchdog recovery and R8. The deterministic timeout policy addresses the supplied log
  without making that unverified platform change.

## Consequences

- R8 is unchanged for a sensor that has streamed: one notification ends the slow pace, and the next
  dropout reconnects on the 1 s step when all required streams have notified. A sensor that has never
  notified and stays silent for three sessions, or times out three consecutive connects, waits up to
  60 s plus setup when it becomes available: it is not a dropout of a working sensor,
  and reconnecting every 8 s cost the radio far more than the 60 s wait costs the runner. A stationary
  footpod that does not notify at rest may hit this in the warm-up.
- R4 is unchanged: neither component issues recording commands; the run keeps its watch sources.
- Replaying the field sessions through the link (`SilentFootpodReplayTest`) reduces both GATT sessions
  and time with a client open by at least fourfold against 229 sessions and 1 233 s in the field, with
  no sensor alert.
- `OutOfRangeSensorsReplayTest` replays each of the five lifetimes of the original F3/F4 log separately
  (including its reboot clock resets): 22 attempts per sensor in the same observed windows instead of
  39, with no samples/events/alerts and an uninterrupted running timer (R4). These counts measure
  requests in virtual time, not physical battery savings. `BleReconnectStateMachineTest` covers timeout
  escalation, streak reset, late callbacks, stop/start and fast retries after data; the existing capped
  backoff and 20 seeded return-to-range tests pass unchanged (R8).
- Why the RunPod sent nothing is not known: the adapter subscribes the same way that works for the Polar
  H10 and for the RunPod on earlier runs. That needs the owner (pod on the shoe and awake, other apps).
