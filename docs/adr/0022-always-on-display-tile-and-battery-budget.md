# ADR 0022: Always-on run screen, start tile and battery budget

- Status: proposed (accepted when issue #26 is merged)
- Date: 2026-11-29

## Context

Issue #26 asks for an always-on (ambient) run screen with reduced updates, the Ongoing Activity chip on
the watch face, a tile to start a run, and a battery budget: a 1 h run with GPS and a strap must use less
than 8 % on the Galaxy Watch 5 Pro.

Before this, RunPro did not support ambient mode: with the wrist down the system showed the watch face,
and the Ongoing Activity of ADR 0030 (icon and stopwatch status) was the only way back to the run. The
battery level was already an engine input (`EngineInput.Resources`, ADR 0008) but nothing measured how
much a run used.

## Decision

- **Dependencies (`:wear` only).**
  - `androidx.wear:wear` 1.4.0 for `AmbientLifecycleObserver`. It drives the always-on mode through the
    watch's Wear shared library (`com.google.android.wearable`, or `wear-sdk` on newer Wear OS), so it
    works on every Wear OS version RunPro supports. Wear Compose 1.7's `AmbientModeManager` (already on the
    classpath) was not chosen: it calls `wear-sdk` only, which is not on every watch.
  - `androidx.wear.tiles:tiles` 1.6.2 and `androidx.wear.protolayout:protolayout` 1.4.2 for the tile, plus
    `androidx.concurrent:concurrent-futures` 1.3.0 (already on the runtime classpath through tiles) for the
    tile's immediate `ListenableFuture`. Plain protolayout, no Material 3 tile components: the restyle of
    #130 may revisit the look.
- **Always-on screen.** `MainActivity` registers the observer. A device without the shared library throws a
  `LinkageError`, which is logged and ignored: the screen then goes to the watch face with the Ongoing
  Activity chip, as before.
  - Only a warm-up or a run stays on the always-on screen (`AmbientRefresh.staysInAmbient`). Otherwise
    RunPro moves its task to the back on entering ambient, so a forgotten setup or summary screen never
    keeps the display busy; the watch face is the cheaper always-on screen.
  - `AmbientRunHost` shows a black screen without controls: phase, run time in hours and minutes (seconds
    would be wrong between two redraws), distance and current heart rate in large tabular numerals with
    small dim units (#252: current pace was dropped to make room for the large type; the stopped run's
    dimmed summary keeps distance, average pace and average HR, #213). The type shrinks only when a
    workout step is shown, and more on a 192 dp screen. `AmbientRefresh` (`:core:recording`, pure) lets it
    redraw a published state at most every 15 s (#252, was 10 s: 4 redraws a minute instead of 6), at once
    on a phase, lap, journal or resource-warning change, and at every system ambient update (about once a
    minute).
  - With burn-in protection the content moves by up to 4 dp at each ambient update; low-bit screens get
    white text only.
  - The interactive screens keep their saved state across ambient (`SaveableStateHolder`): the runner
    comes back to the same data page.
- **Ongoing Activity.** Unchanged from ADR 0030 (stopwatch status on the system clock, touch intent to
  `MainActivity`); now covered by a test. `MainActivity` becomes `singleTop` so the notification, the chip
  and the tile reach the open run screen instead of stacking a second one.
- **Start tile (`RunTileService`).** One button. Without a run it says **Get ready** and opens
  `MainActivity` with an extra; the activity sends `PREPARE` only once it is bound to the service, resumed,
  with the permissions granted and when `ServiceStartPolicy` would start a new warm-up. During a warm-up or
  a run the tile shows the phase and **Back to the run**, and its tap only opens the app. The tile never
  starts the service itself, so a foreground start from the background is never attempted. The service
  sets `RunTileState.phase` at every phase change and asks the system to refresh the tile.
- **Battery budget (`BatteryBudget`, `:core:recording`, pure).** It follows the published `RunState`s on
  the engine thread: the first recording state with a battery reading is the baseline, the run's monotonic
  `elapsed` (pauses included: GPS and sensors stay on) is the time. A rate (percent per hour) is given only
  after 15 minutes, because the watch reports whole percents; a rise of more than 1 % means charging and
  gives no rate. `RecordingService` publishes it as `LocalBinder.battery`, the summary shows it, and the
  sensor log gets one line at the stop (`battery 92% -> 86% in 1:00:12: 6.0 %/h (budget 8.0 %/h,
  within)`), which reaches the owner with the diagnostics export of ADR 0021. A run restored after process
  death is measured from the restore.

## Consequences

- R6: ambient and the tile only read published state and send the same commands as the buttons; the
  battery budget runs inside `onProcessed` without I/O (the log line is queued to the sensor-log thread).
- R1/R2/R4/R7: nothing in the recording path, the journal or the stop policy changes. A refused ambient
  controller, a missing tile host or a failed tile update cannot affect the run.
- New permission `WAKE_LOCK`, required by the ambient controller for its updates.
- Whether a 1 h run with GPS and a strap stays under 8 % is a field result on the Galaxy Watch 5 Pro
  (owner, *Always-on and battery budget check (#26)* in `FIELD_TESTING.md`); no number is claimed here.
- The APK grows with `androidx.wear:wear` and its transitive `recyclerview`/`swiperefreshlayout`.
