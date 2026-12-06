# ADR 0035: Run alert muting and controls

- Status: proposed
- Date: 2026-12-06

## Decision

Issue #204 adds four equal, fixed run-control wedges: Pause/Resume at the top, Stop on the right,
Lap/Next step at the bottom (disabled while paused), and Mute alerts on the left. The centre is
**Cancel**, which only closes the overlay and preserves the selected data page. It never submits
`ServiceCommand.CANCEL`, resets, stops or discards a run. Diagnostics moves to a separate circular
button to the right of the top dismiss handle. Swipe down, handle and Back dismissal remain available.
The 192 dp round layout gives Cancel and each wedge a target of at least 48 dp; Diagnostics has a
40 dp control in the header. Labels wrap within their wedge, including Italian **Disattiva avvisi**.

The service forwards idempotent `MUTE_ALERTS` / `UNMUTE_ALERTS` commands to the engine as
`EngineInput.SetAlertsMuted`, accepted only while running or paused. `RunState.alertsMuted` is the
single published source of truth: reopening the overlay/activity and turning the screen off do not
reset it. Muting retires existing alert banners and suppresses all eight HR, pace, sensor and GPS
alert outputs. The monitor continues tracking sensor/GPS transitions and admits all samples as usual.
Unmuting emits nothing by itself; only new live samples/transitions may alert, subject to the existing
freshness and cooldown rules. Lap and structured-workout countdown cues, and resource warnings,
remain available. There is currently no alert sound output; muting gates alert production before
the vibration/banner adapters, including any future sound adapter using those alerts.

Mute is deliberately **not journaled**. Like alert history, it is transient feedback state, separate
from workout data and the immutable pre-run settings. Every new run and crash-recovered run starts
with alerts enabled according to its saved settings. This keeps the journal schema and FIT content
unchanged and ensures crash recovery cannot silently inherit a muted output preference. The owner
guide documents this reset explicitly. Persisting the preference across crashes would require a
separate durability decision; it is not necessary to recover workout data under R2.

## Reliability and evidence

- R1/R3: Cancel never commands the service or deletes anything. `RunControlsTest` tests real centre
  taps and confirmed Stop; existing durable-start and export verification tests remain in the gate.
- R2/R4/R5: `AlertsMuteTest` compares every actual journal record, run event and total against an
  unmuted baseline, restores the muted journal and verifies fresh alerts with no historical output.
  `AlertsReplayTest` adds a muted replay of the committed easy-run trace with BLE disconnect, silent
  stall and GPS loss: recording never pauses, totals/events match and the stopped journal is saved.
- R6: Mute goes through the existing non-blocking engine queue. No new I/O, Android dependency in
  core, thread or sensor command is introduced. `RecordingServiceTest` covers unbind/rebind, pause,
  unmute and the next run; existing worker/threading tests remain in the gate.
- `RunControlsTest` covers fixed geometry, touch and accessibility, complete English/Italian labels
  in both themes and the disabled paused lap on a 192 dp round surface. `WorkoutFeedbackTest` checks
  silent alerts and retained workout countdown vibrations. R7/R8 policies are unchanged.
- Physical readability and vibration feel remain owner checks under *Zones and alerts check (#25)*
  in `docs/FIELD_TESTING.md`; these tests make no physical watch claim.
