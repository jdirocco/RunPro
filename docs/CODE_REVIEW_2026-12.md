# Code review, December 2026

A whole-codebase review before the final field tests (owner request, 2026-12-12). Goals: find dead code and
anti-patterns, make the code easier to maintain, and improve the non-functional requirements that matter during
a run: low battery use, a light app, and a UI that is easy to use while running.

The execution plan is milestone **M8 Hardening** on GitHub (see *Execution plan* at the end).

## Verdict

The codebase is in good shape for its purpose. The pure-JVM core (`:core:*`, `:tools:*`, ~22k lines) is small,
well separated and heavily tested (test lines ≥ main lines in every core module); invariants R1–R8 are
enforced by replay and chaos tests; dead code is rare. No large refactoring is needed before the final field
tests, and none is recommended: the risk of destabilising recording outweighs the gain.

The real problem is **battery**. The field logs are far over the 8 %/h budget of ADR 0022:

| Run | Setup | Measured |
| --- | --- | --- |
| 2026-12-08, 1:01 h (`1eff2e46`) | GPS, H10, footpod retries, **keep screen on**, **IMU accelerometer** | 66 % → 22 %: **43.1 %/h** |
| 2026-12-11, 0:50 h (`bbf82d63`, #242) | GPS, H10 + RunPod (229 GATT sessions), AOD | 94 % → 75 %: **22.5 %/h** |

Part of that is configuration (screen kept on for an hour, 50 Hz IMU capture) and part was the RunPod reconnect
storm fixed in #242. But the code also does avoidable work for every sample, every 100 ms on the BLE thread,
and runs a debuggable build on the watch. Those are the priorities below.

## Size and shape

| Module | Main lines | Test lines | Notes |
| --- | ---: | ---: | --- |
| `:core:recording` | 6 245 | 8 003 | engine, arbitration, laps, workouts |
| `:core:sync` | 5 755 | 5 267 | outbox/inbox, Strava, Health Connect, workouts |
| `:core:model` | 3 112 | 2 572 | |
| `:core:fit` | 1 796 | 2 336 | |
| `:core:ble` | 1 727 | 2 552 | |
| `:core:journal` | 1 708 | 1 887 | |
| `:tools:replay` | 1 622 | 3 672 | |
| `:core:dynamics` | **0** | 0 | empty placeholder for #34 |
| `:wear` | 14 807 | 11 709 | 90 files |
| `:mobile` | 6 251 | 3 542 | 36 files |

Largest Android classes: `MainActivity` (688 lines), `RecordingService` (617), `WatchRunRecovery` (595),
`RunAndAlertsScreen` (530, mobile). They are big but cohesive and covered by Robolectric tests.

## Findings

### F1. Battery: the engine publishes a full state for every sample (high)

`RecordingEngine` publishes `RecordingStateMachine.state` after **every** input. Each sample is one metric, so
one Health Services update (heart rate, distance, speed, cadence, elevation), each fused fix (location,
distance, speed), each BLE notification and each service tick (`Resources` + `Tick`) is its own snapshot:
roughly 10–20 snapshots per second with GPS, a strap and a footpod.

Each snapshot:

- rebuilds `Run.laps` by scanning every `RunEvent` of the run (`Run.kt`, a computed property);
- computes `metrics.totals(now)` twice (`totals` and `workout.progress(...)`) and copies the closed-lap list;
- emits a new `StateFlow` value (the screen recomposes when it is on);
- runs `onProcessed` and posts to the main thread (`feedback.update`), waking it 10–20 times a second.

The journal does not depend on snapshots (it is written while the input is processed), so publishing less
often does not touch R1/R2. Proposal: publish after the input queue is drained, and at most once per second
unless the phase, a lap, an alert, a workout step or the journal state changed; cache `Run.laps`; compute the
totals once.

### F2. Battery: the BLE thread ticks every 100 ms for the whole run (high)

`WatchBle` reposts its ticker every `TICK_MILLIS = 100` while any sensor is linked, and every tick publishes
the link statuses to the diagnostics (a new list each time): 36 000 wake-ups per hour. ADR 0033 asked for
"at least every 100 ms", but every deadline in `BleConnectionStateMachine` is 1 s or more (silence 5 s,
resubscribe grace 1 s, backoff 1–60 s, operation timeouts). Proposal: the machine and the link report their
next deadline and `WatchBle` schedules exactly that (or 1 s while streaming with an empty queue); publish
diagnostics only when a status changed. R8 behaviour must stay identical (replay tests on the #242 log).

### F3. Battery: RSSI read every 5 s per sensor (medium)

`BleSensorLink` reads RSSI every 5 s while streaming. It feeds only the diagnostics screen and the sensor log.
Proposal: every 60 s, and every 5 s only while the sensor/diagnostics screen is open.

### F4. Battery: fused location runs next to the Health Services GPS for the whole run (medium, needs field data)

ADR 0019 runs `PRIORITY_HIGH_ACCURACY` at 1 Hz from warm-up to stop, as a backup of the Health Services GPS,
and lists "limit it to the times Health Services has no fix" as a follow-up if F13 shows a cost. The
2026-12-08 log has 44 `fused-location gps_lost` events. Proposal: after the Health Services GPS has been
stable for 60 s, remove the fused request; request it again when the Health Services GPS goes stale (R4, R5
unchanged: hand-overs remain `SourceSwitched`). Do it after the battery measurement (F7) shows its share.

### F5. Light app: the watch runs a debuggable, unshrunk build (high)

`:wear` has no release build type, no R8 and no resource shrinking; `./rp install` installs `wear-debug.apk`
(54 MB). A debuggable build disables ART optimisations that Compose relies on, so every frame and every
recomposition costs more CPU than in a release build. Proposal: a `fieldtest` build type (non-debuggable, R8
with keep rules for kotlinx.serialization, the Garmin FIT SDK and protobuf, shrunk resources, debug signing)
installed by `./rp install`; later a baseline profile. Needs an ADR (build change).

### F6. Battery: configuration costs are invisible (medium)

The 43 %/h run had **keep screen on** (the screen never enters ambient: the always-on budget of ADR 0022 does
not apply) and the **IMU accelerometer** capture at 50 Hz, which is the default (`ImuMode.DEFAULT`), so every
run pays for it unless the runner turns it off. Whether the default should become **Off** once the IMU
reference runs of #91 are done is an owner decision. Neither setting says what it costs, and the battery
line in the sensor log does not record them, so a bad rate cannot be attributed. Proposal: one sensor-log line
at the start of each run with the battery-relevant setup (keep screen on, IMU mode, AOD available, run mode,
paired sensors, build type), and a short cost note next to both settings on the watch and on the phone.

### F7. Battery measurement (owner)

After F1, F2, F5, F6, the field test of #131 should run a small matrix of 1 h outdoor runs with GPS + H10:
(a) AOD, keep screen on off, IMU off; (b) as (a) with keep screen on; (c) as (a) with IMU accelerometer.
The new setup line makes each rate attributable. F4 is decided on these numbers.

### F8. Maintainability: one atomic-replace routine copied seven times (low)

`Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)` with the `AtomicMoveNotSupportedException` fallback is
copied in `FitExporter`, `FitInbox`, `WorkoutLibrary`, `FitRunSummary`, `PhoneWorkouts`, `StravaStores` and
`HealthConnectExporter`, each with its own `@Suppress("SwallowedException")`. Proposal: one tested helper in
`:core:model` (the only module every file writer already depends on).

### F9. Dead code and orphan files (low)

- Unused declarations: `WorkoutSync.sendAll`, `SharedIntentReader.isShareOrView`, `Replayer.isStarted`,
  `Trace.FILE_SUFFIX`, `CenteredText` (wear history), `RunProSpacing.controlGap`.
- `:core:dynamics`: an empty module in the build, documented in `ARCHITECTURE.md` as if it existed. Remove it;
  #34 adds it back with its first estimator.
- `web/workout-editor/`: the HTML prototype that ADR 0038 says the native `:mobile` editor replaces; its test is
  not part of `./rp check`.
- Repository root: field logs, FIT files, `Modelfile` and notes sit untracked at the root; they should be ignored
  or moved out (a field log that matters becomes a trace in `testdata/traces/`).

Protocol fields parsed but unused (e.g. cycling-power torque, RR intervals) are kept on purpose: the parsers
decode the whole characteristic and the tests cover them.

### F10. Maintainability: large Android entry points (low, after the field tests)

`MainActivity` mixes ambient handling, permissions, service binding, recovery observation, navigation and the
settings callbacks; `RecordingService` hosts several inner adapters. Splitting them (an ambient controller, a
service connection holder, the navigation content) would make them easier to read and test, but it touches the
start/recovery flow just before the final field tests. Postpone until those pass.

### Not findings

- Exception handling: the 22 `TooGenericExceptionCaught` and the `SwallowedException` suppressions sit in
  adapters at platform boundaries, where a crash would lose a run (R6); they are deliberate and commented.
- Deprecated GATT calls (`characteristic.value`) are needed on API 30–32 (`minSdk 30`).
- Singletons for preferences and sync revisions are simple and tested; replacing them with DI would add a
  dependency for no runtime gain.
- IMU capture is batched (1 s report latency); ambient redraws are already throttled to 15 s (ADR 0022).

## Usability during a run

The run UI already follows the right rules: large tabular numerals, few fields per page, physical-button
controls, confirmation before Stop/Discard, a dimmed always-on screen without controls. What can be improved
needs the watch, so it is left to the field tests and the owner's feedback, with two exceptions covered above:
the cost of keep screen on (F6) and the CPU cost of the debuggable build (F5), which also shows up as UI lag.

## Execution plan

Ordered by risk and value; every step is one issue and one PR through `./rp`. Battery steps land before the
battery field test (#131); structural refactoring waits for the final field tests.

| Order | Issue | Finding | Size | Gate |
| ---: | --- | --- | --- | --- |
| 1 | #268 Remove dead code, empty module, orphan files | F9 | XS | `./rp check` |
| 2 | #269 One atomic file-replace helper | F8 | S | `./rp check` |
| 3 | #270 Battery-relevant setup line, setting costs | F6 | S | `./rp check` |
| 4 | #271 Coalesce engine state publication | F1 | M | replay suite unchanged |
| 5 | #272 BLE ticks at the next deadline | F2 | M | BLE + #242 replay unchanged |
| 6 | #273 RSSI every 60 s unless diagnostics open | F3 | S | after #272 |
| 7 | #274 Field-test build type with R8 | F5 | M | ADR, owner smoke run |
| 8 | #131 Battery matrix (owner, field) | F7 | – | after 3, 4, 5, 7 |
| 9 | #275 Fused location only in GPS gaps | F4 | M-L | after #131 numbers |
| 10 | #276 Split `MainActivity` / `RecordingService` | F10 | M | after final field tests |
