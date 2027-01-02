# ADR 0036: The service keeps the post-run summary until the runner leaves it

- Status: proposed (accepted when issue #213 is merged)
- Date: 2026-12-08

## Context

Field report #213 (Galaxy Watch 5 Pro, 2026-12-08, Stop at 09:40:40): the summary, with its Save/Discard
choice (#182), lasted 7 seconds. At Stop `RecordingService.onStopped` called `leave()`, i.e. `stopSelf()`,
so the service lived only through the activity's binding. Seven seconds later the screen timed out, ambient
started, `MainActivity` moved itself to the back because `AmbientRefresh.staysInAmbient(STOPPED)` was false,
`onStop` unbound and the service was destroyed with the engine that held the stopped run. On wake a fresh
IDLE service showed Home (before #212: the recovery check): the runner never saw the summary and could not
discard the run, which was synced at the next app open anyway.

Options from the issue:

1. keep the service started in `STOPPED` until the summary is dismissed (no foreground needed);
2. rebuild the summary from the stopped journal or a small persisted summary when the activity comes back.

Option 2 needs a second summary source (journal decode or a new persisted file) that must agree with the
engine's totals, battery use and save status, and new storage to clean up. Option 1 keeps one source of
truth, the engine state the summary already shows.

## Decision

Option 1, bounded, plus the summary on the always-on screen.

- After Stop the service leaves the foreground (the notification stays, see *Amendment*; no GPS/BLE/exercise, which already follow
  the phase) but no longer calls `stopSelf()`. The stopped engine state *is* the pending summary.
- A new `ServiceCommand.DISMISS` is sent when the runner leaves the summary: **Done** on the summary, or the
  confirmed **Discard** (after `WatchHistory.delete`). `ServiceStartPolicy`: `STOPPED` → forward as
  `EngineInput.Reset`; `IDLE` → stop the service; warm-up or recording → keep running (R1).
- `SummaryHold` (`:core:recording`, like `WarmUpTimeout`) releases a summary left alone after 10 minutes:
  the ticker posts to the main thread, which submits `Reset` only if the engine is still `STOPPED` and no new
  run was requested, so the reset can never land after a new run's `Prepare`/`Start`.
- When the engine goes from `STOPPED` to `IDLE` without a new run requested, the service stops (`leave()`).
  A new run started from the summary resets the stopped run itself and keeps the service.
- `AmbientRefresh.staysInAmbient(STOPPED)` is now true: in ambient the activity shows the summary dimmed
  (`AmbientRunScreen`: phase **Stopped**, h:min, distance, average pace, average heart rate) instead of
  `moveToBack()`. If the summary ends while ambient (Done elsewhere, timeout), the activity gives the screen
  back to the watch face.

Not covered: a process death in `STOPPED`. The stopped journal is complete and not pending, so the cold
launch shows Home (never the interrupted-run screen); the run is synced at the next app open, as before.
Rebuilding the summary after a process death would be option 2 and can be added later if the field asks.

## Amendment (#311, 2027-01-02)

Field check on One UI Watch (API 36), Always On Display on: with the notification removed at Stop,
`MainActivity` no longer had an Ongoing Activity, so the system applied its 20 s *Show last app* timeout and
launched the watch face over the dimmed summary.

- At Stop the foreground is left with `STOP_FOREGROUND_DETACH` and the same notification is updated to
  **Stopped**: the Ongoing Activity has no gap. An Ongoing Activity needs an ongoing notification, not a
  foreground service, so no location, health or connected-device type stays active without a run.
- The notification goes with the summary: Done, Discard, the 10 minute hold, service destruction. A new run
  takes it over. `setTimeoutAfter` (hold + 1 minute) and a cancel in `onCreate` cover a process death.
- A recovery saved from the background has no summary on screen and keeps no notification.
- Rejected: staying in the foreground for the summary, which needs a service type with no sensor in use.
  It is the fallback if the field check shows that One UI ignores a detached Ongoing Activity.
- Without the notification permission there is no Ongoing Activity and the 20 s timeout still applies.

## Consequences

- R1: `DISMISS` and the hold act only in `STOPPED`; the engine also refuses `Reset` while a run records.
- R3: leaving the summary or the timeout deletes nothing: `Reset` in `STOPPED` only closes the engine's
  session on an already closed journal. Deletion remains the runner's confirmed Discard.
- A started service without foreground can be stopped by Android's background limits once RunPro is no
  longer visible; the summary is then lost as before, but the run is not (R3). In ambient the activity stays
  visible and bound, which covers the reported case.
- Battery: the always-on summary costs at most 10 minutes of a dark, rarely redrawn screen, then the watch
  face takes over.

## Evidence

- `SummaryHoldTest`, `ServiceStartPolicyTest`, `AmbientRefreshTest` (`:core:recording`).
- `RecordingServiceTest`: Stop keeps the service until `DISMISS`, the hold releases it after the limit and
  keeps the journal, a new run from the summary keeps the service, `DISMISS` never touches a recording run.
- `PostRunSummaryTest` (Robolectric): Stop → ambient (dimmed summary, no `moveToBack`) → onStop/unbind →
  onStart shows the same totals and Discard still works with its confirmation; Done gives ambient back to
  the watch face; a summary ending in ambient moves to the back; a cold launch after a stopped run shows Home.
- `RecordingServiceTest` (#311): the Ongoing Activity outlives Stop, ends with the summary, is taken over by a
  new run without the timeout, and one left by a killed process is removed.
- `RunProScreenTest`, `AmbientRunScreenTest`. The real screen-off/ambient timing is the owner's field check
  *Post-run summary check (#213)* in `docs/FIELD_TESTING.md`.
