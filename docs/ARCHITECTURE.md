# Architecture

## Modules

```
:core:model        samples, units, run/lap/event types, shared configuration (pure Kotlin)
:core:recording    RecordingEngine: source arbitration, laps, derived metrics, state machine
:core:journal      append-only journal, recovery reader
:core:fit          FIT encoder/decoder wrapper, verification
:core:sync         watch outbox / phone inbox for FIT files, ack protocol (transport behind SyncChannel)
:core:ble          BLE protocol parsers (0x180D, 0x1814, 0x1818, Stryd) and the connection state machine,
                   behind a GattPort interface (fakeable); sensor log and live source diagnostics
:wear              Wear OS app: Compose UI, RecordingService, Health Services adapter, Android GATT adapter
                   and sensor pairing
:mobile            Phone companion: three-tab Compose shell, Data Layer receiver, multi-platform export
                   (Strava, Health Connect, Intervals.icu, and planned Runalyze, TrainingPeaks — ADR 0047)
:tools:replay      trace format, recorder, replayer, chaos injector (JVM)
```

Rule: everything under `:core:*` and `:tools:*` is plain Kotlin/JVM and fully unit-testable.
Android code in `:wear` and `:mobile` is a thin adapter layer.
`:core:dynamics` and post-run analysis screens were dropped by owner decision (ADR 0047); optional raw
IMU capture remains available per ADR 0012 and ADR 0045.

## Domain model (`:core:model`)

- `Sample`: one reading of one `Metric` (heart rate, location, distance, speed, cadence, power, elevation,
  acceleration) from one `SourceId` (`watch:health-services`, `watch:fused-location`, `watch:imu`, `ble:<address>`,
  `derived`).
- `Timestamp`: monotonic `elapsedRealtimeNanos` (durations, ordering within one boot) plus wall clock millis.
- `Run`: the ordered `RunEvent`s (started, paused, resumed, lap, source switched, sensor connected/lost,
  stopped); laps, start and stop are derived from them.
- Units are SI value classes with conversions for display and FIT. JSON via `ModelJson` (ADR 0003).
- `SensorEvent`: a change in a sensor's state reported by its adapter (connected, disconnected with the
  GATT status, GPS lost / acquired). Inputs to the engine, unlike `RunEvent`s, which are its decisions.
- `SensorSource` / `SensorListener`: the callback contract every producer of samples implements (Health
  Services, GATT, accelerometer, replayed trace). `start(listener)` until `stop()`; listeners never block (R6).
- `ImuBatch`: about one second of one IMU sensor (`ImuSensor`: accelerometer, gyroscope) at 50 Hz, as
  offsets and floats. Not a `Sample`: IMU data bypasses the engine (ADR 0012); `SensorListener.onImu`.

## Recording data flow

```
Health Services ExerciseClient ─┐
FusedLocationProvider (gated) ──┤
Android GATT (strap, footpod) ──┴─► SensorSource flows ─► RecordingEngine ─► Journal (disk)
                                                           │                    │
                                                           ▼                    ▼
                                                     UI state (StateFlow)   FIT export ─► phone
                                                           │ follow
SensorManager accel/gyro 50 Hz ─► ImuCapture (runpro-imu) ◄┘ ─► IMU stream files/imu/<run>.imu
```

- `RecordingService` is a foreground service (`health|location|connectedDevice`) with an Ongoing Activity.
  It owns the engine. The UI binds to it and only reads `StateFlow`s. The decisions are pure Kotlin in
  `:core:recording` (`service` package, ADR 0030): `ServicePermissions` picks only the service types whose
  permissions are granted (fewer from the background), `ServiceStartPolicy` maps start commands, and a
  `START_STICKY` restart (null intent) and idle startup bind scan through `WatchRunRecovery` (ADR 0034); the scan and its result are
  process-scoped (`RecoveryScanner`, #212), so a service teardown never cuts it. The service supplies the journal
  directory (`files/journals`) and Android boot clock; the core creates one file per run on Start.
  `BatteryGuidance` lists the battery
  settings the setup screen asks the runner to change (battery optimisation, exempted with adb because the
  watch has no screen for it, and Samsung "Sleeping apps").
- Run UI (`RunProScreen`, #12): one screen by phase. Idle: setup checks and **Get ready**, which sends
  `PREPARE` (foreground, engine `Prepare`, Health Services warm-up). Preparing: GPS and heart-rate
  readiness from `ExerciseStatus` (the GPS chip is the indoor/outdoor toggle: `RunSettings.runMode`, saved as
  the next default and applied with `CONFIGURE`; indoor runs use Health Services `RUNNING_TREADMILL`, or
  `RUNNING` without GPS, never fused location, and export as treadmill, ADR 0037),
  **Start** (`START`, forwarded as engine `Start`) or **Back** (`CANCEL`,
  engine `Reset`; the service then leaves the foreground). `CANCEL` is ignored once the run records, and a
  journaled session accepts `Reset` only while it has no run, so a run is never discarded. A warm-up left
  alone ends after 10 minutes without Start (`WarmUpTimeout`, #82): the service ticker sends `Reset` and the
  service leaves the foreground, so GPS and the notification do not stay on; it never fires outside
  `PREPARING` (R1). Running/paused:
  time, distance, pace, heart rate, lap, pause/resume; **Stop** asks for a confirmation whose first choice
  keeps running. Stopped: a manual stop asks whether to **Save** or **Discard** (with a second confirmation
  before deleting the stopped run, deferring `PhoneSync` until Save; a saved indoor run of at least 500 m also
  offers **Calibrate & save**, which appends `DistanceCalibrated` to the journal before the sync, ADR 0039);
  automatic stops and failed journals go
  straight to the summary that says whether the journal was saved. The service leaves the foreground at Stop
  but stays started, and keeps the Ongoing Activity so One UI Watch does not return to the watch face after
  20 s (#311), while the summary is pending (#213, ADR 0036): screen-off, ambient (which shows the
  summary dimmed) and an unbind keep it. **Done** or the confirmed **Discard** sends `DISMISS` (engine
  `Reset` in `STOPPED` only), and `SummaryHold` releases a summary left alone after 10 minutes; then the
  service stops and ambient goes back to the watch face.
- Source arbitration: per metric a priority list (e.g. HR: strap → wrist; location: Health Services →
  fused location, ADR 0019). A source is *stale* after a
  timeout; the engine switches to the next one and writes a source-switch event (R5). `SourcePolicy`
  configures priorities/timeouts independently; fresh BLE measurements win by default, and
  `RunSettings.sourcePriorities` (`SourcePriorities`, #18, ADR 0027) lets the runner choose external-first
  or watch-first per metric (HR, cadence, distance, speed) before Start, snapshotted in the journal for
  same-boot recovery. With no
  other eligible source a stale source keeps its metric while *silent*: the value clears, no
  switch is recorded, and its late batches (Health Services with the screen off) still count (ADR 0016).
  A silent source also leaves `RunState.activeSources` (icon, `active sources:` log lines), at once for BLE and
  30 s after its last reading for Health Services, so 15–20 s batches do not flap it (ADR 0046).
  When a backup takes over after the timeout, the switch is dated when the old source fell silent and the
  backup's samples of that window count; they are journaled after the switch (ADR 0024).
  The journal stores decisions before admitted samples; recovery/export replay them exactly. Elevation
  baselines restart across switches; distance continues from the new source's own reading at the last
  counted step (backup distance samples are journaled for this, ADR 0028). `RunState.activeSources` drives the HR
  strap/wrist icon. Defaults, late data and recovery semantics: ADR 0013.
- Calibration (#219, ADR 0039): `RunSettings.calibration` holds a factor per source (footpod/Stryd always, the
  watch only indoors), snapshotted at Start. The engine scales counted distance steps and admitted speeds of
  each source; the journal keeps raw samples.
- GPS-assisted suggestions (#220, ADR 0040): after Save, `CalibrationAdvisor` (`GpsCalibration` analysis) reads
  a detached copy of the stopped journal outside the storage lock and keeps per-source suggestions
  (footpod/Stryd vs GPS; watch indoor stride vs the outdoor GPS stride) in watch-only preferences. Sync starts before analysis; a changed/deleted journal
  discards the optional advice (ADR 0041). Only the runner applies suggestions, in Sensors or Settings.

## IMU capture (`:core:recording` imu / `:core:journal` / `:wear` imu)

`ImuCapture` follows the published `RunState` on its own executor (the `runpro-imu` thread): sensors on
while running, off while paused, stream closed on stop. `ImuPort` is the platform seam (`AndroidImuPort`:
`SensorManager`, 20 ms period, 1 s report latency, wake-up sensors preferred). `ImuBatcher` makes one
batch per sensor and second; `ImuStream` writes them as compact `JournalRecord.Imu` records (delta encoded,
packed, about 10 bytes a reading) into per-run segment files with the `RPIM` magic, apart from the run
journal: recovery and phone sync never touch them. No sensor, a storage error, free space under 100 MB or
the battery warning end the capture for that run only (`ImuStatus.problem`); the run never depends on it.
Old streams are pruned to 300 MB. The runner picks accelerometer, accelerometer + gyroscope or off on the
setup screen. `./gradlew :tools:replay:imuReport` summarises and exports streams copied from the watch.
Decisions: ADR 0012.

## Raw runpod capture and on-demand raw transfer (`:core:ble` / `:core:sync` / `:wear` / `:mobile`)

- `BleSensorLink` forwards every streaming notification as `BleRawNotification` (`onRawNotification`,
  R4/R8-isolated). `RunpodCapture` (`:core:ble`, `runpro-runpod` thread in `RecordingService`) filters
  `SensorSlot.FOOT` notifications (`FOOTPOD`, `STRYD`) and lazily writes gzipped JSONL segments
  (`files/runpod/<runId>[.<n>].runpod.jsonl.gz`) containing full decoded `RawRsc`/`RawPower` fields,
  lowercase `rawHex`, and any parse error. Flushes every 1 s and on pause, closes at stop, disables
  for the run on low battery / < 100 MB free, and LRU-prunes to 50 MB.
- `RawDataProtocol` (`/runpro/raw-data`), `RawDataServer` (watch `RawDataProviderService`) and
  `RawDataClient` (`:mobile` `PhoneRawDataDownloader` on `runpro-raw-download`) let the phone pull a
  run's native `.imu` or `.runpod.jsonl.gz` segments on demand with SHA-256 verification and publish
  them via `MediaStore.Downloads` into `Download/RunPro/` from the run detail sheet (`RunHistoryActions`).
  Watch files, journals, and FIT sync are never modified. Decisions: ADR 0045.

## Replay traces (`:tools:replay`)

A trace is gzip-compressed JSON Lines: a `trace_header` line, then one `Sample`, `SensorEvent` or
`imu_batch` per line in delivery order (ADR 0004, ADR 0012). `TraceRecorder` is a `SensorListener` that writes one (thread safe, gzip sync
flush); `TraceReader` reads it back and keeps every complete record of a trace whose recorder was killed.
`Replayer` exposes one fake `SensorSource` per source in the trace and delivers the records in file order,
paced by a `ReplayClock` at real time, N× or without waiting. Traces live in `testdata/traces/`.

```
testdata/traces/*.jsonl.gz ─► TraceReader ─► Trace ─► Replayer ─► ReplaySensorSource (one per SourceId)
                                                                          │ SensorListener
real or replayed SensorSource ─► TraceRecorder ─► *.jsonl.gz              ▼
                                                                 engine / test consumer
```

## BLE protocol parsers (`:core:ble`)

`GattParsers.parse(characteristic, bytes)` decodes Heart Rate Measurement (0x2A37: uint8/uint16 value,
sensor contact, energy expended, RR intervals in 1/1024 s), RSC Measurement (0x2A53: speed, cadence,
stride length, total distance, walking/running), Cycling Power Measurement (0x2A63, every optional field;
Stryd sends running power here) and Battery Level (0x2A19). UUIDs are in `GattUuids`. Parsers never
throw: a value that ends early is `ParseResult.Malformed` (for the sensor log); reserved flag bits and
extra trailing bytes are ignored, and a dangling half RR interval is skipped so the heart rate is kept.
`BleSamples.from` maps measurements to model samples and drops what the model cannot hold at the edge:
heart rate above 300 bpm and negative power are dropped, lost skin contact becomes 0 bpm, RSC cadence is
converted from strides per minute to the model's steps per minute (×2) for both footpods and Stryd,
battery level gives no sample.

## BLE connection state machine

```
Idle → Connecting → DiscoveringServices → Subscribing → Streaming
Streaming --(no data 5 s)--> Resubscribing --(fail)--> Reconnecting
any --(disconnect / GATT 133)--> Closing → Backoff(1,2,4,8 s, repeat 8 s) → Connecting (autoConnect=true)
before first data, after 3 silent setups or consecutive connect timeouts: Backoff(15,30,60 s, repeat 60 s)
```

All GATT operations go through one serial queue per device with timeouts. `BluetoothGatt.close()` is always
called before a new `connectGatt`. Every transition is written to the sensor log (exportable from the
diagnostics screen and attached to field reports).

`BleConnectionStateMachine` in `:core:ble` implements this policy behind `GattPort`, with a
`GattOperationQueue` (one in flight), per-request deadlines, session/request ids that reject stale
callbacks, and a required `BleTransition` log sink. The adapter serializes calls and ticks at the
links' next deadline (`nextDeadlineMillis`, 50 ms to 1 s apart, #272) using monotonic milliseconds. Each required measurement characteristic has its own
five-second watchdog; resubscription must restore real notifications within one second after its last
CCCD write. Backoff resets only after every required stream sends data. A sensor that keeps subscribing
without a single notification (three such sessions in a row), or times out three consecutive connects,
retries after 15, 30, then 60 s before its first measurement (ADR 0042, #242/#259). Once any required
measurement arrives, the fast schedule remains in force until stop/start, preserving R8 even across
later timeouts and silent setups. `BleSensorLink` reports `SensorEvent.Connected` with a session's first sample,
not when it subscribes, so a silent session raises no connected/disconnected pair and no sensor alert.
Failed close stays in Closing; stop cancels pending work and retries. Defaults, port contract and R8 timing
limits: ADR 0033.
The sensor log is persisted and exported by the diagnostics screen (#20, below).

## BLE adapter and pairing (`:core:ble` link, `:wear` ble)

```
SensorActivity ─► CompanionDeviceManager (or BleScan) ─► BlePreferences (PairedSensors, one per slot)
                                                                │ read when a run prepares
RecordingService ─► WatchBle (runpro-ble thread, deadline tick) ─┘
                        │ one per paired sensor
                        ▼
                  BleSensorLink ─► BleConnectionStateMachine ─► AndroidGattPort ─► BluetoothGatt (TRANSPORT_LE)
                        │ parsed samples, Connected / Disconnected(status)
                        ▼
                  engine feed (same as Health Services) ─► source arbitration (ADR 0013)
```

Paired kinds (`BleSensorKind`): `HEART_RATE` (0x180D, chest slot), `FOOTPOD` (0x1814, RSC) and `STRYD`
(found by 0x1818, streams RSC and Cycling Power: speed, cadence, distance, running power), both in the
foot slot. One sensor per slot, so two BLE distance sources never compete. Stryd's proprietary metrics
are not read (#125).

`BleSensorLink` (pure) adds to the controller what is policy: samples only while streaming and from the
current session, connect/disconnect `SensorEvent`s, a GATT cache refresh before discovery after two
consecutive sessions that never streamed, discovery held while the device is bonding, and a stale bond
removed once when a bonded device drops on encryption before streaming (#117). The Android
`AndroidGattPort` posts every `BluetoothGattCallback` (one per session) to the BLE thread, so nothing
completes inline and closed sessions stay silent; the first connect uses `autoConnect=false`, reconnects
`true`. `WatchBle` follows the run phases: links from the warm-up to the stop. Pairing (**Sensors** on
the setup screen) uses a `CompanionDeviceManager` association where the watch supports it, which also
grants the companion background rights, and a short filtered scan otherwise or when the chooser fails
or closes (#115). `SensorActivity` (#18, ADR 0027) also renames paired sensors (`PairedSensors.rename`),
shows scan RSSI and non-connectable warnings, displays live battery/RSSI from `RecordingService` during a
run or runs a bounded single-shot `BleSensorProbe` outside a run, warns when a sensor is connected to
another watch app or bonded in system Bluetooth (`BleSystemInspection` / `assessSensorWarning`), and
edits per-metric `SourcePriorities` saved in `WorkoutPreferences`. `BleSensorLink` optionally reads
Battery Level (`0x2A19`) once streaming starts (refreshed every 5 min, best-effort) and exposes it on
`BleLinkStatus` and `SourceDiagnostic`. Decisions: ADR 0018, ADR 0027.

## Journal format (`:core:journal`)

Length-prefixed protobuf records with CRC32: `RunStarted`, `Sample(batch)`, `Lap`, `Pause`, `Resume`,
`SourceSwitch`, `SensorEvent`, `RunStopped`, the engine's sensor status (connected / lost), timer
checkpoints during sensor silence, and the post-run `DistanceCalibrated` (only after `RunStopped`, appended
by `JournalWriter.appendAfterStop`, ADR 0039). A reader stops at the first corrupt record and keeps everything
before it. On app start, any journal without `RunStopped` is offered for recovery (and auto-recovered if
the service was killed during a run). Details: ADR 0006 and ADR 0007.

```
file:    "RPJN" | version (int32) | record | record | ...
record:  length (int32) | CRC32 (int32) | protobuf Record { one of: run_started, samples, lap, ... }
```

- `JournalWriter` (thread safe, no own thread): run start and run events are written and fsynced before
  `append` returns (R1); samples and sensor events are buffered, written every 1 s and fsynced every 5 s,
  checked on each `append` and `tick()`. `JournalWriter.create` never overwrites a file.
- `JournalReader` returns `JournalContents`: the intact records, how the file ended (`Clean`, `Truncated`,
  `Corrupt`), the valid length, the run events and whether the run stopped. Intact records it cannot decode
  (newer writer) are skipped and counted.
- `JournalOutput` is the storage seam (`write` reaches the OS, `sync` reaches the flash); tests use a fake
  that models process death and power loss.

## Recording engine (`:core:recording`)

- `RecordingStateMachine` is pure and deterministic: phases (Idle → Preparing → Running ⇄ Paused → Stopped,
  Reset back to Idle), run events, manual laps and totals (elapsed, timer, moving time, distance, average and
  max HR, average pace, cadence, ascent and descent). Inputs carry their own monotonic timestamps; samples
  are judged by their timestamp against the run timeline, so late batched samples still count.
- `RecordingEngine` runs it on its own thread (R6): `submit` never blocks, and the state is published as a
  `StateFlow<RunState>` that never waits for the UI. Design and defaults: ADR 0005. In the watch service
  (`coalesceSamples`, #271) a batch of samples only is published only when it changed the phase, a lap, an
  alert, the workout step or countdown, an active source, the journal state or the mute
  (`StatePublication`); live values follow the once-a-second tick, so the main thread and the screen no
  longer wake for every sample. The journal is written while inputs are processed, so nothing recorded
  changes. `Run.laps` is computed once per `Run`.

## Crash recovery (`:core:recording`)

`RecordingSession` connects the engine to `JournalWriter`: accepted run samples, run events and tick
checkpoints are persisted before publication. Supply it through `RecordingEngine.sessionFactory` so
creation/recovery and journal I/O run on the recording thread. Submit ticks at least once a second.
`EngineInput.SensorReceived` retains adapter reports while running or paused. The stopped journal is
synced and closed before publishing `RunState.journalSaved`. A stopped phase alone is not proof of a save.
Journal I/O failures disable further writes, retain the readable prefix and appear in
`RecordingEngine.failure` and `RunState.journalFailed`; in-memory processing and submission continue.
Factory/recovery or unexpected processing failures close submission. Reset after Stopped creates a fresh
session/file through the factory. Details and evidence: ADR 0032.

At startup, `JournalRecovery.scan(directory)` finds unfinished `.journal` files without changing them.
`JournalRecovery.restore(file)` reads/decodes once through `JournalWriter.resume` and rebuilds that
validated history in its `beforeResume` callback before any mutation (ADR 0043, #258). It saves with
`StopReason.RECOVERY` at the latest retained
time. A service restart that verifies the same boot and run ownership can instead select
`RecoveryMode.RESUME_SAME_BOOT`, retaining Running/Paused state and appending after the valid prefix.
After reboot or when boot continuity is unknown, manual launch offers Save/Discard; sticky restarts save.
Never compare timestamps across boots.
Unknown records are refused, completed journals are not reopened, and recovery never deletes a file.
The activity retains its service binding across screen-off while recovery is blocked; it avoids duplicate
binds on wake and always releases the binding on destruction. Recovery prompt/screen, choices,
worker queue/execution timing, outcomes and confirmed deletions go to the bounded sensor-log worker.
The watch adapter commits each journal's boot count before Start, scans on idle bind/new-run requests
and sticky restarts, and offers a fixed Resume / Save choice on same-boot manual launch. Sticky restarts
auto-resume; different/unknown boots on sticky restart auto-save and request phone sync. `RecordingEngine.restore` performs
idle-only session replacement on its worker without replacing the state flow. Policy and evidence:
ADRs 0007 and 0034.

## Health Services exercise (`:core:recording` exercise / `:wear` health)

`ExerciseController` drives the `ExerciseClient` running exercise through `ExercisePort` (fakeable; the
`:wear` adapter is `HealthServicesExercisePort`) and is a `SensorSource` of `watch:health-services`.
`RecordingService` calls `follow(phase)` on every engine phase change: warm-up while preparing, start,
pause, resume, end when stopped. One request is in flight at a time; `ExerciseSession` picks the next.

```
engine phase ─► ExerciseController.follow ─► ExerciseSession.next ─► ExercisePort ─► ExerciseClient
                         ▲                                                              │ updates
                         └─ ExerciseSampleMapper (Samples) / ExerciseSignals (GPS events) ◄┘
```

- `ExercisePlan` requests only data types that are supported and permitted; no auto-pause.
- Our exercise still running after a restart is adopted; another app's exercise is reported during
  warm-up and taken over at the start; an exercise ended by the platform is reported in
  `ExerciseStatus`, loses the GPS fix and never pauses or stops the run (R4).
- The mapper drops invalid readings and sums distance deltas into the cumulative `DistanceSample`.
  Decisions: ADR 0031.

## Fused location (`:core:recording` location / `:wear` location)

Health Services binds to the watch's own `gps` provider and can stay acquiring near buildings; the fused
provider gets a phone-assisted fix there (#96). `FusedLocationController` is the `SensorSource` of
`watch:fused-location`: from the warm-up to the stop, with the location permission, it requests updates
through `LocationPort` (`:wear` `FusedLocationPort`: `PRIORITY_HIGH_ACCURACY`, 1 Hz, no batching, on the
`runpro-location` thread, R6).

```
FusedLocationProviderClient ─► FusedLocationPort ─► LocationFixGate (per run) ─► location/distance/speed
         (runpro-location)          │ LocationFix         │ rejected: coarse > 20 m, stale, mock, jump
                                    ▼                     ▼
                            GpsAcquired / GpsLost    engine arbitration: BLE → Health Services → fused
```

- The gate admits fixes with accuracy ≤ 20 m, measured ≤ 10 s before arrival, newer than the last one and
  at a plausible speed (a jump needs 3 agreeing fixes and then adds no distance). It derives its own
  cumulative distance: every fix while the Doppler speed says moving, otherwise only displacements beyond
  twice the combined accuracy, so standing still adds nothing.
- Arbitration (ADR 0013) prefers Health Services; every hand-over is a recorded switch (R5) and
  distance continues across it from each source's own increments, so the counters never add up and the
  hand-over loses nothing (ADR 0028). The warm-up GPS line shows the better of the
  two (`ExerciseStatus.withLocation`). Decisions: ADR 0019.

## Low resources (`:core:recording` / `:core:journal`)

`EngineInput.Resources` supplies battery and journal-filesystem capacity. `RunState.resources` exposes
warnings at <= 15% battery and < 50 MB (50,000,000 bytes). At <= 3% or zero space, Running/Paused stops
and the stop is synced before publication. Journal sessions query space before each valid start attempt.
`FileJournalOutput` holds a physically allocated 1 MiB reserve beside each journal. ENOSPC releases it,
rolls back a partial write and retries once; the session immediately saves with `STORAGE_FULL`. Other
I/O failures and exhausted reserves remain observable unsaved states with a recoverable prefix; the
engine continues processing inputs without writing to the failed journal. ADR 0008
explains the limits. The watch service registers for sticky and changing `ACTION_BATTERY_CHANGED`
readings and submits the latest battery before each Start, including after session reset. Its
`runpro-tick` worker refreshes journal-filesystem usable space every second while preparing, running
or paused, alongside the existing journal ticks. Disk queries never run on the main thread.
The UI observes the resource warnings and rejected-start reasons; summaries explain automatic stops.
Platform exercise/IMU shutdown follows the engine's published state, after persistence was handled;
foreground shutdown and phone sync follow on the main thread, with sync gated on `journalSaved`.
The existing failure flow and `journalFailed` state expose allocation/write failures without claiming
a save. Watch verification is scenario F11 in `FIELD_TESTING.md`.

## Phone sync (`:core:sync`)

The stopped journals in the watch's `files/journals` are the outbox. `FitOutbox.sync(link)` exports each
to a verified FIT file in `files/exports` (re-verifying an existing one after a restart), offers it on its
own `SyncChannel` and deletes the journal only when the phone's ack names the same run id and SHA-256 and
the file is unchanged (R3). `FitInbox.receive` on the phone stores the file durably in `files/runs` before
acking and recognises a run it already has, so retries never duplicate it. `:wear` adapts `ChannelClient`
(`DataLayerPhoneLink`) and schedules passes (`PhoneSync`: app open, run stop, phone capability change,
backoff 30 s to 15 min); `:mobile` receives in `FitReceiverService`. Both apps share the application id
`com.runpro.wear`. Protocol and decisions: ADR 0010.

Watch history (`RunHistoryStore` in `:core:sync`, `WatchHistory` and `RunHistoryHost` in `:wear`) reads
the same `files/journals` and `files/exports` directories on its own worker thread (`runpro-history`, R6),
deriving each finished run's sync state (`PENDING_EXPORT`, `PENDING_SYNC`, `SYNCED`, `EXPORT_FAILED`)
directly from disk without a separate index. Open journals are excluded and cannot be exported or deleted
from history. Retry export re-verifies or writes the FIT file without removing the journal (R3) and triggers
`PhoneSync`; delete requires explicit confirmation (with a warning when unsynced).
History reads each FIT file only for its file id, session and laps (`FitDecoder.decodeSummary`) and keeps
that summary until the file changes (size, modification time, file key). For the watch UI (#244),
`WatchHistory` lists via `RunHistoryStore.listQuick()`, which never replays unexported journals on open:
stopped journals without a FIT file appear immediately as `PENDING_EXPORT` ("Finalizing run…" with progress
indicator) from `JournalReader.status`, while `FitOutbox.onExported` bumps `PhoneSync.revision` as soon as
a verified FIT file is handed over so History upgrades from `FitExporter.cachedSummary` / FIT summary without
a redundant replay. Watch Home also queries `RunHistoryStore.pendingExportCount()` on `runpro-history` to
show a non-blocking finalizing pill (tapping through to History) whenever stopped runs are still exporting.
`WatchStorage.lock` guards only
listing, hand-over and deletion: `FitOutbox` and Retry export write and verify FIT files outside it (one
export at a time in `FitExporter`), then under the lock drop the file if the run was deleted meanwhile
(#172). A failing listing clears the loading state and says so on the screen.

## Health Connect export (`:core:sync` healthconnect / `:mobile` healthconnect)

`FitToHealthConnectMapper` (`:core:sync`) maps a decoded `FitActivity` to a validated `HealthConnectRun`
(running session bounds, de-overlapped laps, active/pause segments, GPS route in `[startTime, endTime)`,
3,600-sample HR chunks, distance, and active-only cadence-derived steps). `HealthConnectExporter` scans
`files/runs/*.fit`, writes through `HealthConnectPort` with deterministic `clientRecordId`s, and tracks
exported SHA-256 hashes and versions in `files/health-connect/exported.tsv` without modifying or deleting
the FIT files. `:mobile` provides `HealthConnectRecordMapper`, `AndroidHealthConnectPort` (write-only
permissions via `HealthConnectClient`), `PermissionsRationaleActivity` (API 30–33 rationale and API 34+
`ViewPermissionUsageActivity` alias), and schedules background export from `FitReceiverService` after
`FitInbox` has stored and acknowledged the FIT file. Decisions: ADR 0014.

## Strava upload (`:core:sync` strava / `:mobile` strava)

`StravaAccount` (`:core:sync`) runs Strava OAuth with a durable single-use `state` and stores the tokens in
`files/strava`; `StravaUploader` uploads `files/runs/*.fit` as Run activities (`POST /uploads`, bounded
polling of `GET /uploads/{id}`), refreshes and rotates tokens, and keeps an atomic ledger of each file's
SHA-256, upload id and activity id so retries resume instead of duplicating. For the phone run list (#205),
`FitRunSummaryExtractor` decodes only the FIT summary messages (`FitDecoder.decodeSummary`) and
`FitRunSummaryCache` caches date, workout name and session totals per file stamp in
`files/strava/run-summaries.json`. HTTP goes through
`StravaHttpTransport` (`HttpURLConnection` in production, fakes in tests). `:mobile` provides
the Compose Runs tab: `RunsTabScreen` draws run cards, the run detail sheet and the *Services & Sync* sheet
from the state holders `StravaScreen` (connect, opt-in auto upload, batch and single-run upload/retry,
activity links), `HealthConnectScreen` (permissions, batch and single-run export) and `RunHistoryActions`
(laps, download/share, raw data, multi-select delete). `MainActivity` owns the `runpro://<host>/oauth/callback` target.
`StravaUploadRunner` provides the serial Strava worker; the shared export registry schedules it
after `FitInbox` has stored and acknowledged a run. Credentials come from
git-ignored `local.properties` for a private owner-only build. Decisions: ADR 0015.

## Pluggable phone export (`:core:sync` export / `:mobile` export, #317)

`ExportDestination` supplies readiness, opt-in, file status/link and batch/single-run/automatic upload.
`HttpTransport` and the atomic SHA-256 `UploadLedger` are shared; `LedgerExportDestination` handles
retries, processing resume, replacements, duplicate resolution and rate-limit deferral for new
providers. Strava's existing transport names and ledger are compatibility facades; Health Connect
retains its versioned TSV ledger and permission-based automatic export.

`ExportRegistry` registers each destination once for receiver dispatch, services, run cards and details.
New destinations use the shared `RegisteredDestinationScreen`; built-in account/permission controls
remain specialized. Every registration has an isolated serial worker; a mutex also serializes generic
operations across suspensions. Automatic dispatch uses supervised jobs after inbox acknowledgement and
output close. History, details and explicit phone file actions use `PhoneHistoryWorker`, so provider
polling never blocks the run list. Exporters only read FIT files; deletion by the user can yield a
read failure, while already detached upload bytes stay valid. See ADR 0048 for the registration example
and compatibility guarantees.

## Intervals.icu upload (`:core:sync` intervals / `:mobile` intervals, #318)

`IntervalsDestination` uses `LedgerExportDestination` and the shared HTTP transport to POST immutable
FIT bytes as multipart `file` to `/api/v1/athlete/{id}/activities`. HTTP Basic uses `API_KEY:<key>`.
201/200 response arrays resolve new/duplicate activities to their remote ID and
`https://intervals.icu/activities/<id>` link; 401/403 and 429 defer the batch without marking it failed.
Other HTTP, network and malformed-response failures remain retryable. Raw response bodies and network
exception messages never enter the ledger or UI, so credentials cannot be echoed there.

`files/intervals/uploads.json` is the shared atomic SHA-256 ledger. Private, owner-only atomic
`credentials.json` stores athlete ID and key; `athlete-id` retains the last ledger owner across
disconnects. Changing athlete clears only this destination's ledger and automatic-upload opt-in.
Disconnect removes the credentials and disables automatic upload. Android backup and device transfer
exclude all app files (including temporary credential files), and the credential model redacts its
string representation. The non-exported configuration activity masks keys, omits them from saved
instance state/intents and uses the registration's serial worker for all credential and ledger I/O.

One `IntervalsExport` registration supplies Services & Sync, card/detail upload/retry and activity
links, manual pending batches and opt-in automatic upload after inbox acknowledgement. No watch
recording or FIT acknowledgement path changes. Protocol sources:
[API access](https://forum.intervals.icu/t/api-access-to-intervals-icu/609/69) and
[API integration cookbook](https://forum.intervals.icu/t/intervals-icu-api-integration-cookbook/80090).

## Auto-lap and intervals (`:core:recording`)

`ConfigureWorkout` selects a free run (default 1 km auto-lap) or warm-up, repeated work/recovery,
and cool-down by time or distance. The recording thread emits ordinary TIME/DISTANCE lap events.
Since #152 the template is saved as a structured workout (below), in which the lap button advances
the step; only legacy journals keep manual laps as splits. `RunState.workout` exposes the step and
remaining target.
Settings are retained in the journal start, and recovery/export replay existing marks without
regenerating them. The service handles countdown/transition haptics independently of the activity;
Compose observes countdown and lap summaries. Semantics and durability: ADR 0011.

## Settings and user profile (`:core:model` / `:wear`)

`WorkoutSettings.runSettings` contains optional HR/weight profile values, display units, auto-pause,
start countdown and debug tracing. The existing pre-start configuration path copies preferences into
the journal start; active runs and recovery use that immutable snapshot. Only fresh admitted speed
readings can auto-pause/resume; sensor silence cannot pause recording. Health Services continues to
collect speed during automatic pauses. The countdown remains in warm-up until START is sent.
`DebugTrace` writes optional raw replay JSONL on a bounded, separate worker to `files/traces` and fails
independently of recording. Units change presentation; measurements/export remain SI. ADR 0017.

## Configurable data screens (`:wear`, #23)

`DataScreens` holds 1–10 ordered pages of 1–5 catalogue fields. The pre-run watch editor saves stable
field names in separate display preferences, with a bounded parser and default fallback. Selecting
a page shows the same `DataGrid` used during a run with placeholder values (#188). Its optional
cell-click callback opens the scrollable scope → metric → statistic picker for that slot; the
run grid remains passive. A compact footer provides Back and page options (field count, page
ordering and deletion) without shrinking the grid relative to the run layout. `DataPage`
reads the existing `RunState` snapshot, formats active-run units/profile and wraps pages with rotary,
horizontal swipes or arrows. Swiping up from the bottom on any page (or tapping the bottom handle) opens
the run controls overlay (#142, dismissed by swiping down or Back); stop
still requires confirmation. No layout setting or navigation action is sent to the engine. Current power
joins the snapshot using the same admitted-sample/source-silence path as other metrics; journal and
export formats are unchanged. `HR_ZONE` and `PACE_ZONE` read the run's configured zones from the
immutable snapshot; a missing profile value never produces an assumed zone.

The pure Kotlin `DataField` catalogue (#143, ADR 0026) declares field kind, statistic and scope. Run,
current lap, previous lap and independent kilometre/mile split statistics are published by the engine;
the watch formats SI values in run units and persists the original field names. Time-weighted
power/elevation/HR/cadence statistics, pace/speed extrema, cadence-derived estimated steps and bounded
3/5/10-second pace/power windows use admitted active readings. Split boundaries use the same
sample/overshoot rule as distance laps, without producing lap events or advancing workout steps.

## Watch UI theme and glanceability (`:wear`, #130)

Every interactive Wear screen uses `RunProTheme` and `RunProScaffold` (`com.runpro.wear.theme`) in
place of stock `MaterialTheme {}`. `DisplayTheme` (`DARK` OLED default `#000000`, or explicit
sunlight `LIGHT` `#FFFFFF`) lives in `RunSettings` (ADR 0017) and toggles in **Settings → Theme**.
All numeric/metric styles use system sans-serif with tabular figures (`tnum`) to eliminate digit
jitter; `DataGrid` supports 1–6 fields with 1 dp flat dividers and optional 3 dp HR/pace zone bars
when zones are configured; critical controls (Lap, Pause/Resume, Stop) use >= 52 dp touch targets
with 10 dp spacing; overlays (`AlertPopup`, `LapSummaryPopup`) use opaque flat borders and vector
icons without blur or gradients. `AmbientRunScreen` always forces `DisplayTheme.DARK`. Decisions:
ADR 0023.

## Fixed screens and radial controls (`:wear`, #142, #144)

No run-phase screen scrolls: Home, warm-up, run, stop confirmation and summary each fit the round
display. `RadialButtons` draws 2–4 equal wedges on one canvas (first wedge centred on top, then
clockwise) with an optional centre hole; `wedgeAt` maps a tap to its wedge and is unit tested. Home is
four wedges (Workouts, Sensors, History, Settings) around **Free run** (#153); the run controls are four
fixed wedges (Pause/Resume top, Stop right, Lap/Next step bottom, Mute alerts left) around **Cancel**
(#204). Cancel only dismisses the overlay; Diagnostics is beside the top dismiss handle, mirrored on
the left by Keep screen on (#251): a display-only toggle of the saved `RunSettings.keepScreenOn` that
`MainActivity` applies to `FLAG_KEEP_SCREEN_ON` at once and logs to the sensor log (#301) without
sending a recording command (the run keeps its own copy of the settings). Open controls
from any run page by swiping up; dismiss by Cancel, handle, swipe down or Back. The
stop confirmation is two halves. `MainActivity` turns off system swipe-to-dismiss
(`Theme.RunPro.Pager`), so horizontal page swipes never close the app; the back button closes the open
screen. Settings, history/detail/laps/delete, sensors/scan/rename/source priorities and data-screen
browsing use scrollable `ListScreen` menus (#187). The selected data page uses the fixed, tappable `DataGrid` preview and a separate page-options menu (#188).
Numeric editors and zone previews retain `FixedPages` and `PagedMenu` (#144), with rotary/swipe/arrows,
a page count and a persistent Back/Cancel. Data-field selection narrows scope → metric → statistic
without changing preference identifiers.
Run cells keep the theme background; lap, previous-lap and split cells use blue, violet and amber
containers with explicit scope labels in both themes, including when values are unknown.
Previous-lap values and labels meet WCAG AAA (>= 7:1) against their dedicated container in both themes.
Workout library/preview, setup checks and diagnostics retain their existing layouts.

## Zones and alerts (`:core:model` / `:core:recording` / `:wear`, #25)

`UserProfile` holds optional `lactateThresholdHeartRate` and `thresholdPace` alongside `maxHeartRate`.
`RunSettings` adds `hrZoneMethod` (`MAX_HR`: 50/60/70/80/90%, or `LTHR`: 65/85/90/95/100%) and
`alerts: AlertSettings` (optional HR high/low and pace fast/slow limits, sensor/GPS alert toggles,
and monotonic `cooldownSeconds`). `PaceZones` derives five zones from threshold pace
(129/114/106/99%). `AlertMonitor` inside `RecordingStateMachine` emits transient `RunAlert` values
on `RunState.alerts` while `RUNNING` for fresh live HR/pace excursions, per-device BLE dropouts and
recoveries (disconnect, stall or 0 bpm), and GPS loss/recovery (respecting fused-location backup).
Alerts are rate-limited on monotonic time, never pause/stop recording (R4), and are not replayed
from journals on crash recovery. While an HR or pace reading stays continuously out of range within
one step, repeats back off at 1×, 2×, 4× `cooldownSeconds` and then fall silent until the value
returns in range or the workout step changes (#288). `WorkoutFeedback` vibrates eight distinct waveforms on the main
thread (R6); `AlertPopup` shows the latest alert for 4 s (tap to dismiss). Pre-run configuration
lives under **Settings → Zones and alerts**. Decisions: ADR 0020.

During a run, Mute alerts toggles the service-owned `RunState.alertsMuted` through the engine queue.
The monitor keeps tracking sensor/GPS state while suppressing output and clears existing alert banners,
so unmuting never replays historical alerts. Lap/countdown cues and resource warnings remain available.
This transient flag is not journaled: a new run or crash recovery starts with alerts enabled according
to the saved alert settings. Workout samples, events, recovery totals and FIT content are unchanged.
Decision and tests: ADR 0035.

## Structured workouts (`:core:model`, #149)

`com.runpro.core.model.workout` holds `StructuredWorkout(id, name, items)`: `WorkoutStep`s (cue,
FIT intensity, end by time/distance/lap, optional target and cadence) and one-level `WorkoutRepeat`s.
`WorkoutTextParser` reads intervals.icu-compatible text (`docs/WORKOUT_SYNTAX.md`) into a workout or a
list of `(line, message)` errors, never a partial workout. Targets stay symbolic until
`StepTarget.resolve(profile, hrZoneMethod)` makes them concrete with the ADR 0020 zones at run start.
`expand()` unrolls repeats for the engine and previews; `IntervalWorkout.toStructuredWorkout()` converts
the #24 template. `testdata/workouts/` is the conformance suite shared with the HTML editor.

`WorkoutController` (#152) runs `WorkoutSettings.structuredWorkout` on the recording thread: steps end
by active time, distance or lap button, each end is a `LapMarked` event, and recovery/export rebuild the
step from those events. `RunState.workout` publishes step, resolved target and status, remaining
time/metres, next step and countdown; `LapTotals.step` gives each lap its step for FIT `intensity` and
`wkt_step_index`; the activity file also embeds the run's workout as `workout`/`workout_step` messages
with the targets resolved at start (#160), checked by `ExportVerifier`. An active step target replaces
the global HR/pace alert bounds in `AlertMonitor`.
Decisions: ADR 0025.

`FitWorkoutImporter` in `:core:fit` imports running/generic FIT workout files using the existing
Garmin SDK into the same model. Header/CRC, metadata, step ranges and targets are validated before
returning a workout; errors carry the FIT step `message_index`. Supported mappings and API:
`docs/FIT_WORKOUTS.md`. This import API has no recording or journal side effects.

**Watch library and screens (#153).** `WorkoutLibrary` (`:core:sync`) keeps one model-JSON file per
workout in `files/workouts/` (`<id>.json`, a hash for unsafe ids): temp file, `force`, atomic rename; leftover
temp files are removed, undecodable files are skipped, kept and listed (`Contents.skipped`), and
`migrateOnce` moves the pre-library interval template into the library once (marker file). `WatchWorkouts`
runs it on the `runpro-workouts` thread for Home → **Workouts** (list with `totals()`, preview with
`expand()` and targets resolved against the current profile, delete with confirmation). **Free run** and
a preview's **Start** save the choice in `WorkoutPreferences` and send `PREPARE`; the service copies it
into the run settings, so the journal snapshot (not the library) drives the run. During the run
`StructuredWorkoutPage` is the first data page, data pages carry a one-line step strip, and the ambient
screen shows step and target. The diagnostics export lists skipped files and includes them under
`workouts/skipped/`. There is no editor on the watch.

**Phone sharing and workout sync (#154).** `WorkoutSyncProtocol` (`:core:sync`) wraps canonical model JSON
with `schemaVersion = 1` and `sentAtEpochMillis` at Wearable `DataClient` paths `/runpro/workouts/<key>`
(plain slugs verbatim, other ids as reversible `u-<hex>`). `WorkoutImporter` and `WorkoutSummaryFormatter`
parse shared text (#149) and FIT workout files (#151) and format expanded steps or line-numbered errors.
In `:mobile`, `MainActivity` routes share (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`) and "Open with"
(`ACTION_VIEW`) intents to the Workouts tab; sends go through `PhoneWorkoutSender` and
`DataLayerWorkoutTransport` on `runpro-workout-sync`, which records sent workouts in `files/sent-workouts`. In `:wear`, `WorkoutSyncListenerService` listens on
`DATA_CHANGED` for `/runpro/workouts`, writes/deletes through `WorkoutSyncInbox` into `WorkoutLibrary` with
the same atomic rules (rejecting unknown schema versions without crashing), and bumps
`WatchWorkoutSync.revision` so `MainActivity` refreshes; runs in progress are never touched. Decisions:
ADR 0010 addendum and ADR 0025.

**Phone Workouts tab (#226, ADR 0038).** `:core:model` holds the editor logic as pure Kotlin:
`WorkoutSyntax` (highlighting tokens with the parser's rules), `WorkoutCompletions` (caret completions),
`WorkoutSnippet` (blocks and templates), `WorkoutTextWriter` (model to text, so FIT imports and earlier sent
workouts become editable text) and `estimate()` (preview totals with targets resolved against a profile).
`PhoneWorkouts` and `WorkoutSourceLibrary` (`:core:sync`) keep the phone library as one `<id>.txt` per
workout in `files/workouts` (temp file, fsync, rename; text kept verbatim even with errors; ids fixed at
creation), import shared text/FIT, send the parsed text through `PhoneWorkoutSender`, and delete selected
workouts from the watch first and the phone second. In `:mobile`, `WorkoutsController` runs all of it on
`runpro-workout-sync`; `WorkoutsTab` renders the library (multi-select, confirmation dialog) and the
Compose editor (line numbers, `WorkoutHighlightTransformation`, completion bar, snippets, tappable errors,
preview resolved with the profile synced by `PhoneWatchConfigSyncer`).

**Watch configuration sync (#223, #224, ADR 0038).** `WatchConfigSyncProtocol` (`:core:sync`) encodes a
`WatchConfigSnapshot` (`RunSettings`, auto-lap distance, `DataScreens`, `ImuMode`, plus `updatedAtEpochMillis`
and `origin`) as canonical JSON with `schemaVersion = 1` at `/runpro/config/watch`; each device owns one
`DataClient` item there. `WatchConfigSync` reconciles with Last-Write-Wins (strictly newer applies), keeps a
snapshot received during a run pending, and never lets a phone without history publish (it adopts the
watch's snapshot first). In `:wear`, the preference objects' `save` queues `WatchConfigSyncer.request` on the
`runpro-config` thread, which publishes the saved configuration when it changed; `WatchConfigListenerService`
applies phone snapshots on the Data Layer thread (deferred while `RunTileState.phase` needs the foreground
or an unstopped journal exists), mirrors them on the watch's item, and bumps `WatchConfigSyncer.revision`
so `MainActivity` reloads its settings. In `:mobile`, the Watch tab (`WatchTabScreen`) shows watch reachability,
last sync timestamp/origin, manual sync, and four configuration screens (Profile & Zones with live 5 HR/pace
zone previews, Run & Alerts, Sensor Priorities, Display & Advanced) backed by `PhoneWatchConfigSyncer`
(`runpro-phone-config` thread, R6) and `PhoneWatchConfigListenerService` (`DATA_CHANGED` on
`/runpro/config/watch`). BLE pairings and the selected workout stay watch-local.

**Phone data screens editor (#225, ADR 0038).** `WatchTabScreen` opens `PhoneDataScreensScreen` from the
Watch overview. `DataScreensEditor` previews the watch's 1/1+1/1+2/2+2/1+2+2 row layouts; bounded immutable
page operations and the scope → metric → statistic picker use `:core:model`'s `DataScreens` and
`DataField` catalog. Each edit transforms only `dataScreens` in the latest saved configuration on
`PhoneWatchConfigSyncer`'s serial worker. The sync adapter and listener are shared with #224; there is
one phone config store and one Data Layer item, with no polling or new recording dependencies.
A fresh phone waits for the watch snapshot, failed publishes keep durable pending edits, and Refresh
retries them. Watch-originated updates reload the editor; changing pages closes an open field picker.

## Diagnostics and sensor log (`:core:ble` / `:core:sync` / `:wear` diagnostics / `:mobile`, #20)

```
sensor listeners ─► SensorDiagnostics (atomics) ◄─ BleObserver.links ◄─ WatchBle (BleSensorLink.status: state,
       │                    │ snapshot every 1 s (runpro-tick)              RSSI every 5 s on screen, else 60 s,
       │                    ▼                                               drops, reconnects)
       │          LocalBinder.diagnostics ─► DiagnosticsScreen (Settings, warm-up, run)
       │                                              │ Export logs (outside a run)
       ▼                                              ▼
WatchSensorLog (runpro-sensor-log) ─► files/sensor-log    DiagnosticsExport (runpro-diagnostics)
  BLE transitions, sensor events,         │ + files/traces (DebugTrace)   │ zip: diagnostics.txt, logs, traces
  phases, source hand-overs               └───────────────────────────────┤ /runpro/diagnostics (RPD1/RPE1)
                                                                          ▼
                                     phone DiagnosticsReceiverService ─► Download/RunPro/<name>.zip
```

- Observing only: nothing here is an engine input; every hook is non-blocking on its caller's thread (R6)
  and its failures stay inside it (R4). Journals, FIT files and IMU streams are never touched.
- `SensorLog` (pure, blocking, one thread) writes `<UTC wall clock> +<monotonic s> <message>` lines into
  `sensor-<n>.log`, reusing the newest file on open while under 256 KiB, rolling per 256 KiB, and
  pruning oldest segments only once total bytes exceed 2 MiB (#206). `WatchSensorLog` queues
  lines to its bounded thread; a full queue drops lines (counted), an I/O error disables it.
- At service creation, that same worker queries Android's retained `ApplicationExitInfo` history (#260).
  `ProcessExit` (pure Kotlin) filters strictly newer timestamps and formats UTC exit time, reason,
  description (including the public subreason name), importance and sampled PSS/RSS. `WatchProcessExits`
  persists the newest timestamp in private preferences only after the whole batch reaches the log;
  failed writes leave it retryable. History/cursor failures stay diagnostic-only. A process death
  between append and cursor commit can repeat a line; ordinary service recreation does not.
- `SensorDiagnostics.snapshot` lists paired sensors first (name, link state, RSSI, drops, reconnects),
  then every other source; each row has the age of its newest sample, its count, its last sensor event
  and GPS fix. Silent after 5 s without a sample.
- `DiagnosticsBundle`/`DiagnosticsUpload`/`DiagnosticsInbox` (`:core:sync`) zip and transfer one bundle;
  the phone publishes it only when size and SHA-256 match the offer. `./gradlew :tools:replay:traceReport`
  plays the exported traces back (`--gzip` for `testdata/traces/`). Decisions: ADR 0021.

## Always-on screen, start tile and battery budget (`:core:recording` / `:wear`, #26)

```
RecordingService.onProcessed (engine thread) ─► BatteryBudget ─► LocalBinder.battery ─► run summary
       │                                            └─► sensor log line at the stop ("battery 92% -> 86% ...")
       ├─► RunTileState.phase ─► RunTileService (Get ready / Back to the run) ─► MainActivity (extra)
       ▼                                                                        │ PREPARE once bound,
LocalBinder.state ─► MainActivity ─┬─ interactive: RunProScreen               │ permitted, no run
                                   └─ ambient (AmbientLifecycleObserver): AmbientRunHost ◄─ AmbientRefresh
```

- Ambient: only a warm-up or a run stays on the always-on screen; otherwise RunPro gives the screen back to
  the watch face. `AmbientRunHost` is black, without controls, with time in h:min, distance and current HR in
  large type (#252). `AmbientRefresh` (pure) redraws at most every 15 s, at once on phase, lap, journal or
  resource-warning changes, and at each system ambient update; burn-in protection shifts the content by up to
  4 dp. Interactive screens keep their saved state (data page) across ambient. Without the Wear shared library
  the observer is skipped and the watch face with the Ongoing Activity chip (ADR 0030) is shown.
- Tile: `RunTileService` shows **Get ready** without a run, the phase and **Back to the run** during one.
  It only opens `MainActivity`; the activity sends `PREPARE` like the button, never during a run.
- Battery budget: `BatteryBudget` (pure) measures percent per hour from the engine's own battery input and
  run `elapsed` (pauses included), after 15 min, against 8 %/h; charging gives no rate. Decisions: ADR 0022.

## Phone companion shell (#221)

`MainActivity` is the single launcher, Strava callback and workout share/Open-with entry point.
Its Compose Material 3 shell hosts Runs, Workouts and Watch, with the existing Strava/workout views in
lifecycle-owned controllers. OLED black is the default; Watch offers an explicit light theme.
`DataField`, its scope/kind/statistic catalogue, `DataScreens` and `ImuMode` are serializable pure
`:core:model` types. Field evaluation stays in `:core:recording`; preference I/O stays in `:wear`.
No services are started by the shell. Decisions: ADR 0038.
