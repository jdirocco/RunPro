# Reliability invariants

These rules are the reason RunPro exists. A change that weakens one of them is not merged.
Each invariant has (or will have) a test; the test names are listed so agents can find them.

| Id | Invariant | Test |
|---|---|---|
| R1 | A started run is persisted within 1 s of the start tap | `JournalStartLatencyTest`, `RecordingJournalTest` |
| R2 | After process death at any point, restart restores the run with ≤ 5 s data loss | `CrashRecoveryReplayTest` (chaos replay) |
| R3 | A journal is deleted only after its FIT file is decoded and matches it | `ExportVerificationTest`, `PhoneSyncTest` |
| R4 | A sensor dropout never pauses or stops the recording | `SensorDropoutReplayTest` |
| R5 | Every source switch (strap ↔ wrist, footpod ↔ GPS) is recorded as a FIT event | `SourceSwitchEventTest` |
| R6 | The recording path never runs on the main thread and never waits for the UI | `RecordingThreadingTest` |
| R7 | Storage full or low battery ends the run cleanly and saves it | `LowResourceReplayTest` |
| R8 | BLE reconnect after a dropout takes < 10 s when the sensor is back in range | `BleReconnectStateMachineTest` |

## Chaos replay infrastructure

`Replayer(trace, chaos = ChaosPlan(...), faultHandler = ...)` supplies deterministic process death,
BLE disconnect (including GATT 133), silent stall, GPS loss, wall clock jump and storage-full faults.
See `docs/GUIDE.md` and ADR 0029 for declarations and scheduling semantics.

- `ChaosReplayTest` and `ChaosTimelineTest` verify the fault stimuli, source isolation, boundary timing,
  wall/monotonic clock separation, delivery order and cancellation.
- `ChaosRecordingReplayTest` runs every fault type through `RecordingEngine`, replaces closed engines
  from a journal double, and checks uninterrupted timer progression for sensor faults.
- `FaultInjectingOutputStreamTest` verifies write failures retain the existing storage prefix.

These are reusable infrastructure for R2, R4, R7 and R8, not substitutes for the invariant tests above.
The journal double persists every input immediately. That infrastructure sample does not prove clean
saving under full storage (R7), source fallback/events (R5) or BLE reconnect timing (R8). Real journal
persistence and recovery evidence follows below; R7 evidence is in the low-resource section.

## Journal recovery evidence

- `CrashRecoveryReplayTest` kills real engines at 20 seeded random offsets in the committed easy-run
  trace and restores them from actual journal files, without an orderly flush. Each restart retains
  every accepted sample older than 5 s since the preceding restart, keeps the run id and continues with
  one start and one stop. Final timer and cumulative distance match an uninterrupted baseline (R2).
- `JournalRecoveryTest` checks 20 power-loss snapshots containing only synced bytes (≤ 5 s timer loss),
  paused state, laps, totals/source gates, sensor-silent timer checkpoints and save after reboot (R2).
- `JournaledEngineTest` proves start publication follows journal sync and disk work runs on the engine
  thread without blocking submission (R1/R6); persistence failures are exposed to callers.
- `RecordingJournalTest` checks real threaded start-input-to-file latency (< 1 s), one-second sample
  flushing and five-second sync during sensor silence, exact synthetic run read-back, closure before
  stop publication, distinct files for successive runs, and no leftover journal/reserve files after a
  rejected start (while `JournalWriterTest` and `ReservedStorageTest` confirm `abort()` removes only
  newly created files that never received `RunStarted`, preserving started/resumed journals under R3).
  `EngineJournalReplayTest` compares the
  committed dropout trace's accepted samples, adapter events, run events, laps and totals after reading
  the actual engine-written journal. `RecordingServiceTest` checks the watch service writes these files
  to the phone outbox and releases reserves on stop (R1/R2/R3/R6; ADR 0032).
- `JournalReadProgressTest` and `RecoveryProgressTest` (core) prove restore progress (#250) only observes:
  sparse rising byte offsets (at most one per 64 KiB, ending at the valid length) and the same recovered
  state as a restore without progress, and that cancelling a read or restore (`JournalReadCancelledException`)
  stops promptly without changing journal bytes (R2/R3/R6). The watch `RecoveryProgressTest` checks at most
  one screen update per percent and none after the restore, and the explanation, ring, time left and Cancel
  button on 192 dp.
- `JournalResumeTest` proves intact prefixes survive truncated/corrupt tails, no extra header is written,
  and completed or unknown-record journals are refused unchanged (R3 retention; FIT verification is below).

`RecordingServiceRecoveryTest` replays the committed synthetic #199 reconstruction through a real
service, then kills it without Stop and verifies sticky resume, manual resume/save/discard, paused state,
Health Services adoption, exact retained prefix/distance/id, single start/stop, reboot/unknown-boot prompt
and sticky SAVE, cancellable restore, non-fatal restore failure, verified FIT, History and sync request without
journal deletion before ack (R1/R2/R3/R6).
`RecoveredExerciseTest` verifies SAVE ends only our surviving Health Services exercise, with no new
sensor start and no effect on another owner or a live run.
`EngineRecoveryTest` covers worker-confined, ordered idle session replacement with stable flows and keeping
the engine open when a cancelled restore returns `null`;
`MainActivityRecoveryTest` covers the fixed 192 dp choices (same-boot and reboot), confirmed discard and
ambient behavior (ADR 0034).

These are JVM/Robolectric guarantees. Physical validation remains the owner F3/F4 scenarios. Recovery policy and clock assumptions: ADR 0007.

## Low-resource saving evidence

- `LowResourceReplayTest` replays sensors through real engines, writers and file outputs. At 3% battery,
  Running and Paused runs stop with `LOW_BATTERY`, retaining all accepted samples and laps. The 15%
  warning is observable without stopping. A chaos storage-full callback makes the real file adapter's
  next write store a partial frame and throw ENOSPC. The adapter releases its 1 MiB reserve, rolls back
  the partial write and retries; the engine syncs all pending records and one `STORAGE_FULL` stop.
  Tests read the clean journal before orderly shutdown (R7).
- `ReservedStorageTest` verifies partial-write rollback, reserve release on ENOSPC during sync, complete
  synced stop records, and no retry/reserve release for unrelated I/O errors. If even the reserve cannot
  finish saving, `LowResourceReplayTest` checks observable failure and no false `journalSaved` state.
- `JournalFailureTest` injects write, sync, close and file creation errors. The engine keeps processing
  after journal I/O failure, never reuses the failed writer, and exposes `failure` and `journalFailed`.
  A stopped phase alone is not a successful save; the service checks `journalSaved` before requesting
  phone sync. Recovery SAVE still propagates errors. This refines the original fail-closed behavior
  without claiming persistence when storage is unavailable (R7, ADR 0032).
- `LowResourceTest` checks exact 15%/3%/50 MB thresholds, start rejection/retry at critical resources,
  paused runs, repeated readings and pre-start checks against actual output capacity.

- `WatchBatteryTest` checks immediate sticky battery delivery, runtime changes, malformed readings and
  receiver cleanup. `RecordingServiceResourcesTest` checks start rejection/retry, subsequent sessions,
  running/paused battery stops, one-second storage polling off the main thread, and storage-full stops
  into real journals. The fake exercise observes `journalSaved` before END and before the foreground
  service leaves. Creation/write failures remain observable and never claim a successful save.
  `RunProScreenTest` checks warning thresholds, paused visibility, clearing and rejected-start messages.

These are JVM/Robolectric guarantees, with the reserve limits in ADR 0008. Physical resource input
delivery, warning readability and platform shutdown are the owner scenario F11; no field result is claimed.

## Export verification evidence

- `HeartRateSummaryTest` (#289, synthetic edge case) rebuilds real journals with 254, 255 and 300 bpm
  and verifies encoded/decoded lap and session averages/maxima at FIT uint8 resolution: values above
  254 are absent, with representable statistics preserved independently. Missing valid summaries or
  clamped/wrapped substitutes fail disk export, remove the FIT file and retain journal bytes (R3).
- `RecordCarryTest` (#287) replays the committed synthetic jitter reconstruction through a real journal
  and verified FIT export. Existing records carry missing HR/cadence for at most two seconds from the
  original measurement to the record's last sample, using monotonic projected time. Pauses/resumes,
  metric source switches and loss of that sensor clear the hold; direct samples and journal totals
  remain authoritative. Tests cover inclusive expiry, longer gaps, same-second loss, replacement
  sources, invalid HR, late batches and wall-clock jumps, and reject tampered missing/overheld HR (R3).
  No recording, journal or source-switch event policy changes (R2/R4/R5).
- `ExportVerificationTest` writes FIT files from real journals (easy run, intervals, strap dropout,
  every record kind, crash-recovered run, wall clock jump), reads each back from storage, decodes it with
  the Garmin FIT SDK and compares run id, devices, every run event and run sensor event (a backup
  location source's fix changes stay in the journal only, #207), every record, laps and
  session with the journal. Only a match yields a `VerifiedExport`; a mismatch or damaged file is
  removed, and the journal bytes never change (R3). Source switches are FIT events carrying the exact
  RunPro event (R5; engine-generated switches are also covered by `SourceSwitchEventTest`).
- Journal deletion is in the phone sync below: only after the phone acknowledges a file whose
  `VerifiedExport` hash still matches. Strava/Garmin validator acceptance is an owner check
  (`FIELD_TESTING.md`). Format and mapping: ADR 0009.

## Indoor run evidence (#218, ADR 0037)

- The run mode is part of `RunSettings` and so of the journal's run start (`RunSettingsTest`, `JournalCodecTest`:
  round trip, and a pre-#218 workout JSON decodes as outdoor). `IndoorExportTest` restores a crashed indoor
  run as indoor (R2) and exports it as treadmill.
- `ExerciseControllerIndoorTest` and `FusedLocationControllerTest`: an indoor run never requests GPS or fused
  location; the warm-up toggle re-plans only before the start, a refused second warm-up is not a failure, and
  the mode never changes a recording exercise (R1, R4). `RecordingServiceIndoorTest` checks the same through
  the real service with `CONFIGURE`; `ServiceStartPolicyTest` forwards it only in the warm-up.
- `IndoorExportTest`: the easy-run replay without location, recorded indoor, exports a verified
  `running / treadmill` FIT without coordinates; a FIT hiding the treadmill is not verified (R3).
  Outdoor FIT bytes are unchanged (`StructuredWorkoutExportTest`).
- Physical treadmill behaviour, Health Services' indoor distance and the exports seen by Strava and Health
  Connect are the owner scenario F15; no field result is claimed.

## Distance calibration evidence (#219, ADR 0039)

- `DistanceCalibrationRecordingTest`: per-source factors scale only counted distance steps and admitted speeds;
  the journal keeps the raw samples, and recovery and the export's rebuild reach the same calibrated totals
  (R2). Across footpod ↔ watch switches each segment uses its own source's factor and the switch events are
  unchanged (R5). A post-run calibration scales distances, laps and speeds of the rebuilt run only.
- `JournalCalibrationTest`: `DistanceCalibrated` is appended and fsynced after the stop, the closed prefix
  stays byte for byte; an unfinished, already calibrated or unknown journal is refused unchanged (R3).
- `CalibratedExportTest`: the verified FIT file carries the calibrated session, laps and records and the
  runner's target; a file without the calibration, or exported before it, does not verify (R3).
  `FitOutboxTest`: a journal calibrated after its export is not deleted on that export's ack and is sent
  again calibrated (R3). `WatchCalibrationTest`: the watch appends before requesting the sync.
- Physical accuracy of the factors and the post-run flow on the watch are the owner check *Indoor calibration
  check (#219)*; no field result is claimed.

## GPS calibration suggestion evidence (#220, ADR 0040)

- `GpsCalibrationTest`: the analysis reads the journal only (its bytes unchanged) and skips unfinished runs; a
  suggestion never changes the saved calibration (R1: a run only uses factors applied before its start).
- `WatchCalibrationAdviceTest`: journal snapshot copying and analysis run outside the storage lock (R6).
  Sync is requested before analysis, even if the snapshot fails; changed/deleted originals discard advice
  and copies are cleaned (#243, ADR 0041).
- Physical accuracy is the owner check *GPS calibration suggestion check (#220)*; no field result is claimed.

## Post-run export contention evidence (#243, ADR 0041)

- `WatchCalibrationAdviceTest` reconstructs the diagnostic schedule with a synthetic 50m41s journal:
  a stalled analysis does not block `FitOutbox.sync`, and sync is requested before analysis (R3/R6).
- `RunHistoryStoreTest` proves a stalled journal read does not block verified export/ack/deletion and
  the resulting list reports SYNCED; unchanged summaries are cached, changed/removed files invalidated,
  and the latest verified export's summary avoids another journal replay (R3/R6).
- `ExportVerificationTest` checks that the bounded export-summary handoff matches the journal and is
  rejected after file/config changes. It never substitutes for FIT verification or authorizes deletion.
- `SyncWakeLockTest` checks the CPU lock is held during work, released on success/failure and expires
  after ten minutes (R6). Physical delivery latency and One UI/Doze behavior are not inferred from JVM tests.

## Phone sync evidence

- `PhoneSyncTest` sends 20 runs through an in-process link that fails half of the exchanges (phone out of
  range, channel open failure, transfer cut at a random byte, a corrupted byte, a lost ack) and restarts
  the watch and phone objects at random, for 5 seeds. After every pass each deleted journal's FIT file is
  on the phone byte for byte; at the end all 20 are there exactly once, no journal, reserve or partial file
  remains, and no run was stored twice or overwritten (R3).
- `FitOutboxTest`: no phone, a run still recording, a negative ack, an ack for other content or another
  run, and a FIT file changed after verification all keep the journal; after a restart in another time
  zone the earlier file is reused, so the phone sees the same hash. The export runs without the storage
  lock (history lists meanwhile), and a run deleted on the watch during its export is neither kept nor sent
  (#172).
- `FitInboxTest`: cut transfers store and acknowledge nothing, a hash mismatch gets a negative ack, a repeat
  offer is acked without a second file, partial files of a dead process are removed, run ids become safe,
  distinct file names.
- `ExportVerificationTest` covers `FitExporter.verifyExisting` (same bytes, a damaged file is removed).

These are JVM guarantees. The `ChannelClient` adapters and the 20-run check with the real watch and phone
are the owner field test #75; live journals are wired by #60 (ADR 0032); sync protocol is ADR 0010.

## Health Services evidence

- `ExerciseControllerTest`: an exercise ended by another app (`AUTO_END_SUPERSEDED`) or by a revoked
  permission is reported and loses the GPS fix, but later pause/resume of the run send nothing and the
  run is never paused or stopped by the adapter (R4). Failed checks, starts and registrations are reported
  and not retried in a loop; our exercise is adopted after a restart instead of started twice; the update
  listener registers after `prepare`/`start` completes so initial sensor availability is not dropped;
  requests never overlap and commands never block (R6: the listener runs on the Health Services thread).
- `ExerciseSampleMapperTest`: invalid readings are dropped at the edge, distance deltas add up, both
  clocks are set from the monotonic time.
- `HealthServicesSyntheticRunTest` (emulator, `./gradlew :wear:connectedDebugAndroidTest`) records a run
  with synthetic data through `RecordingService` and the real `ExerciseClient`, then stops it.

Watch behaviour (real GPS and wrist HR, another app taking over) is a field result (#14). ADR 0031.

## Workout evidence

- `WorkoutTest` checks real journal settings/laps survive recovery and rebuild identically for export,
  without duplicate automatic marks (R2/R3). Auto-laps count admitted active distance only; pauses,
  rejected sources and source resets do not fabricate laps, and interval completion keeps recording (R4).
- `IntervalWorkoutReplayTest` replays the committed 45-minute intervals trace into fourteen timed laps.
  Automatic marks use the existing synced event path; `JournaledEngineTest`, `RecordingThreadingTest`
  and `LowResourceReplayTest` continue to cover start-before-publication, worker isolation and emergency
  saves (R1/R6/R7). No sensor arbitration or BLE reconnect policy is changed (R5/R8).
- Structured workouts (#152, ADR 0025): `StructuredWorkoutEngineTest` rebuilds the same step, laps and
  lap steps after a process death mid-step from a real journal, including lap-button advances, and
  replays a legacy interval journal with its old semantics (R2/R3). `StructuredWorkoutReplayTest` runs
  the committed `structured-workout` trace and a chaos variant with five deaths mid-step through
  `RecordingEngine`, real journals and `JournalRecovery`: identical lap triggers, intensities and step
  indexes, timer and distance, and the export rebuild matches (R2). `ExportVerificationTest` checks FIT
  lap `intensity`/`wkt_step_index` and that legacy interval runs export without them as before (R3).
  `StructuredWorkoutExportTest` (#160) checks the `workout`/`workout_step` messages built from the
  run's snapshot, that `ExportVerifier` rejects any changed, missing, duplicate or reordered one (a
  file without them is removed and the journal kept), and that free and legacy files are byte-identical
  (R3).
- Phone workout sharing (#154, ADR 0010 addendum): `WorkoutSyncProtocolTest`, `WorkoutSyncInboxTest` and
  `WorkoutImportTest` (`:core:sync`) verify versioned canonical JSON encoding, unknown schema version
  rejection without crashing, path-id consistency, and atomic watch library storage/rollback.
  `WorkoutSyncListenerServiceTest` (`:wear`) and `WorkoutsTabTest` (`:mobile`) verify `DataClient`
  intent filters, off-main-thread I/O (R6), and that incoming workout updates or deletions never alter a
  run in progress (R2). Recording, journal, BLE and FIT export paths are unchanged (R1–R8). Delivery over
  the real Wearable Data Layer is an owner field check (`docs/FIELD_TESTING.md`, F9); no field result is
  claimed.

- Phone Workouts tab (#226, ADR 0038): `PhoneWorkoutsTest` (`:core:sync`) proves the phone library never
  loses authored text: saves are atomic (a failure before the rename keeps the previous text, no stray file),
  leftovers of a killed save are removed, drafts with errors are stored verbatim, and a failed watch delete
  keeps the workout on the phone. `WorkoutsTabTest` (`:mobile`) runs the editor and library off the main
  thread (R6) and checks that a pending edit survives activity recreation. Workouts reach the watch only
  through the existing `/runpro/workouts/<key>` path, so runs in progress keep their snapshot (R2).
  Recording, journal, BLE and FIT export are unchanged (R1, R3–R5, R7, R8).

## Watch configuration sync evidence (#223, ADR 0038)

- `WatchConfigSyncTest` (`:core:sync`) verifies the canonical `WatchConfigSnapshot` JSON (`schemaVersion = 1`,
  explicit `null` for a disabled auto-lap, the largest 10×5 page set under 10 KB), that unknown schema
  versions and malformed payloads (bad UTF-8, wrong types, unknown enums, values the model rejects, missing
  sections) are rejected without changing the local state, Last-Write-Wins (ties and older snapshots are
  stale; local edits are stamped `max(now, last + 1)`), and bootstrap safety: a phone without history never
  publishes and adopts the watch's snapshot, a watch without history publishes its current settings.
- `WatchConfigListenerServiceTest` (`:wear`) verifies the `DATA_CHANGED` filter for `/runpro/config/watch`,
  that an incoming snapshot is persisted on the Data Layer thread and published from `runpro-config`, never
  the main thread (R6), and that the selected workout and BLE pairings are kept. A snapshot arriving while a
  run is preparing, running or paused, or while an unstopped journal waits for recovery, is only stored as
  pending: preferences stay unchanged and a started run keeps its Start settings; it applies after the run
  (R1, R2, R4). Recording, journal, BLE and FIT export paths are unchanged (R3, R5, R7, R8).
- `PhoneWatchConfigSyncTest`, `WatchTabScreenTest` and `WatchConfigValidationTest` (`:mobile`, #224) verify
  the phone Watch tab's `DATA_CHANGED` filter on `/runpro/config/watch`, watch-bootstrap safety (no default
  push before receiving the watch's initial snapshot), off-main-thread `DataClient` reads/writes and preference
  persistence (R6), pending-push retry, live HR/pace zone previews, input validation bounds, and bidirectional
  UI reflection of watch-originated updates. Delivery over the real Wearable Data Layer remains an owner field
  check; no field result is claimed.

## IMU capture evidence

The IMU capture (ADR 0012) is kept out of the recording path, so it cannot weaken R1–R8:

- R1/R2/R3: IMU batches never enter the engine or the run journal. They go to separate stream files
  with their own magic (`RPIM`), which the journal reader, recovery and phone sync refuse or never list.
  `ImuStreamTest` checks the separation, that a restarted capture opens a new segment without rewriting
  the old one, that process death keeps everything flushed (1 s) and that a cut tail keeps every complete
  batch. `RecordingServiceImuTest` records a run with a shadow accelerometer and checks the journal is
  where it was and stopped, and that a watch without motion sensors or with IMU off saves the run as usual.
- R6: `ImuCapture.follow` only queues work for the IMU thread, and only when the target state changed
  (`ImuCaptureTest`: `follow only queues work...`). Sensor callbacks and stream writes run on that thread.
- R4/R7: no sensor, a platform refusal, a storage failure, free space under 100 MB and the battery warning
  each end the capture for that run, keep what was written and never throw (`ImuCaptureTest`); the
  100 MB floor leaves the journal its space. Old streams are pruned to 300 MB, never the current run's.
- `ImuCodecTest` bounds the encoding (at most 12 bytes a reading, several times smaller than samples) and
  the quantisation (1 µs, 0.001 m/s²); `ImuTraceTest` and `ImuReportTest` cover traces and the report tool.

Gaps, real rate and battery cost on the Galaxy Watch 5 Pro are field results (F10), not claimed here.

## BLE connection evidence

- `BleReconnectStateMachineTest` injects normal disconnects, GATT 133, silent stalls, slow discovery,
  missing callbacks, platform request rejection and failed close through a fake `GattPort`. It rejects
  overlapping requests and connect-before-close, checks serial subscription writes and their
  cancellation, stale/duplicate callbacks, independent devices, stop/restart and transition logging.
- Five-second silence is checked per required measurement characteristic; battery readings and other
  live streams cannot conceal a stall. Successful resubscription needs actual notifications, including
  a deadline check between ticks. Retry grows 1/2/4/8 s and resets on data, not CCCD success. Three
  sessions in a row that subscribe and close without a notification move every retry to 15/30/60 s until a
  notification arrives; connect failures neither count nor reset the silent-session count. Before the
  first measurement, three consecutive connect timeouts also enable 15/30/60 s retries (#259).
  A successful connect or other recovery cause resets that timeout streak. One required measurement
  restores the fast schedule for the rest of the lifetime, even after later timeouts or silent setups
  (R8; #242/#259, ADR 0042).
- R8 timing tests cover dropout recovery, failed/silent resubscription and 20 seeded return-to-range
  offsets during capped backoff with 1.2 s discovery. Restored data arrives in < 10 s with the fake's
  responsive setup. A platform/radio that cannot complete setup or close is outside this JVM guarantee.
  Policy and budgets: ADR 0033. Physical validation remains #22, scenarios F1/F2. The controller never issues recording commands; R4 recording evidence remains
  `SensorDropoutReplayTest` and `ChaosRecordingReplayTest`.

## BLE adapter evidence (#17, ADR 0018)

- R8: `BleSensorLinkTest` reconnects a strap after GATT 133 with `autoConnect=true` and streams again in
  < 10 s through the link (events, parsing and the bond/cache checks in the path). A cache refresh after
  repeated setup failures and discovery held while bonding stay within the controller's deadlines, so
  neither can stall recovery; a rejected held discovery recovers instead of hanging. A stale bond
  (encryption drop before streaming while bonded, #117) is removed once and the next backoff step
  reconnects, so it costs one retry of the budget instead of every one.
- R4: the link and `WatchBle` only produce samples and `Connected` / `Disconnected(status)` events.
  `Connected` comes with the first sample of a session (before it) and `Disconnected` only closes such a
  session: a sensor that subscribes but stays silent produces no event and no sensor alert (#242,
  `BleSensorLinkTest`, `SilentFootpodReplayTest`).
  `RecordingServiceBleTest` streams strap HR into a real service run (it becomes the active HR source),
  drops it with GATT 133 and checks the run keeps recording; missing permission, adapter or pairing
  leaves the run on watch sensors (`WatchBleTest`).
- R6: all GATT work runs on the `runpro-ble` thread; `follow` from the engine thread only posts.
  `AndroidGattPortTest` (Robolectric, API 30 and 34) checks every callback is posted, never inline, and
  that a closed session's callbacks are dropped.
- Not covered off the watch: real Bluetooth callback timing, the hidden cache refresh, companion
  association on the Galaxy Watch 5 Pro. The 30 min strap acceptance of #17 and F1/F2 (#22) are owner
  field tests; no field result is claimed.

## Stryd evidence (#21)

- `BleSensorKind.STRYD` reuses the link and controller unchanged, with two required measurements (RSC and
  Cycling Power). `BleSensorLinkTest` subscribes both and turns them into speed, cadence, distance and
  power samples of the Stryd's source; a Stryd whose power alone goes silent for 5 s resubscribes
  without a `Disconnected` event and streams again (R4, R8 budget unchanged).
- `StrydRunTest` drives a running engine with a Stryd over `BleSensorLink` and a watch distance that
  reads 4 % short: the Stryd is the active distance and power source, the run distance is the pod's
  increase within 1 % (its counter not starting at zero), power is current, the run keeps running.
  Source switches to and from the Stryd are the generic BLE ones of `SourceSwitchEventTest` (R5).
- `PairedSensorsTest` / `SensorScreenTest`: one foot sensor (footpod or Stryd) at a time, so two BLE
  distance sources never compete.
- Not covered: no real Stryd has been used (the owner has none). Whether the pod advertises 0x1818
  (the chooser and scan filter on it), its cadence unit and its notification rate while standing are
  unverified; F14 in `FIELD_TESTING.md`. Proprietary metrics are #125.

## Source arbitration evidence

- `SensorDropoutReplayTest` records the committed strap-dropout trace and chaos GATT 133, silent stalls
  and GPS loss into real journals. It checks uninterrupted Running/timer state, exact HR fallback/return
  counts, and recovery with identical run events, laps and totals (R4/R2).
- `SourceArbitrationTest` checks per-metric priority lists and stale deadlines (including the exact
  boundary), paused loss, zero-HR contact loss, old samples/callbacks and independent cumulative
  distance/elevation offsets. Losing a source never creates distance, ascent or a lap.
- `SourceSwitchEventTest` in recording checks initial/fallback/return decisions are persisted before
  admitted measurements and remain identical after recovery. Its FIT counterpart records real engine
  strap/wrist and footpod/GPS switches, exports and decodes a verified FIT, and checks every source
  decision exactly (R5/R3). Replay honors recorded decisions rather than generating new ones.
- `HeartRateSourceTest` observes the strap/wrist icon through fallback, return and loss of all sources.
  These are JVM/Robolectric guarantees. BLE adapter ingestion is in the section above; physical field
  results are #22 (F1/F2). Policy and limits: ADR 0013.
- `ScreenOffBatchReplayTest` replays the committed screen-off trace (#108): Health Services samples held
  back while the screen is off arrive late in one batch while the service keeps ticking. Every batched
  sample is admitted and journaled, distance and moving time match the trace, and recovery rebuilds the
  same run (R4/R2). A source with no eligible replacement keeps its metric while silent, so loss of all
  sources is no longer a recorded switch; real switches are still FIT events (R5). Policy: ADR 0016.
- `IndoorBatchReplayTest` replays a synthetic treadmill run (#302) with distance, speed and cadence delivered
  every 15–20 s and no backup: each metric enters `activeSources` once and stays, every sample is recorded
  and recovery rebuilds the same run (R2/R5). `SourceArbitrationTest` checks that a silent BLE sensor still
  leaves at 5 s and a backup still takes over at 5 s (R4); the BLE link and its reconnects are untouched
  (R8). Policy: ADR 0046.
- `StaleWindowBackfillReplayTest` replays the 52 min field trace of #145: when fused location takes over a
  stale Health Services source, the fused samples of the timeout window are admitted and journaled after the
  switch, so the track has no 15 s holes (longest 6 s) and recovery rebuilds the same totals (R4/R5/R2).
  Policy: ADR 0024.

## Fused location evidence (#96, ADR 0019)

- R4/R5: `FusedLocationArbitrationTest` covers fused location while Health Services is acquiring, the
  hand-over when Health Services fixes and the take-back when it loses the fix: three recorded switches
  per metric, no pause, no double counted distance; a footpod keeps distance; a silent fused source
  records no switch. `FusedLocationReplayTest` runs the field timeline (waits among Wi-Fi/cell fixes,
  a run with a Health Services fix in the middle) through the real gate, engine and journal: no distance
  while standing still, exactly the 1 km auto-lap, no coarse fix in the journal and identical recovery
  (R2/R3).
- Gate: `LocationFixGateTest` rejects coarse (> 20 m), missing-accuracy, mock, invalid, cached and
  out of order fixes and unconfirmed jumps; standing still with jitter adds no distance with or without
  Doppler speed. `FusedLocationControllerTest`: lifecycle, permission, acquired/lost events, failures
  reported and never thrown, late callbacks ignored.
- R6: `FusedLocationPort` posts every call to the `runpro-location` thread and Play services calls back
  there. `RecordingServiceLocationTest` (Robolectric) feeds gated fixes to a real service run and checks
  updates are removed on stop and never requested without the location permission.
- Not covered off the watch: the real fused provider near buildings, accuracy and battery cost (F13).

## Failure catalogue

Every real failure seen in the field gets a row here, a recorded trace in `testdata/traces/`, and a test.

| Date | Issue | What happened | Trace | Test |
|---|---|---|---|---|
| 2027-01-02 | #311 | Post-run summary check on One UI Watch (API 36), Always On Display on: the dimmed summary gave way to the watch face after 20 s. `onStopped` removed the foreground notification and with it the Ongoing Activity, so the system applied its 20 s *Show last app* timeout to `MainActivity` (`doLaunchHomeActivity`). The service now leaves the foreground but keeps the Ongoing Activity (**Stopped**) until the summary ends (ADR 0036, amendment). The run was saved and synced (R3); confirmed on the watch on 2027-01-02: summary kept for 2 min 44 s in ambient, no 20 s timer | none (system activity timeout, no sensor stream; logcat in the issue) | `RecordingServiceTest` (Ongoing Activity kept after Stop, removed on DISMISS and at the limit, taken over by a new run, stale one removed) |
| 2026-12-24 | #300 | Field photos on the Galaxy Watch 5 Pro showed the Italian save question clipped at the top, the summary's Done button clipped at the bottom, and a hard-to-see indoor calibration wedge. Fixed screens now constrain headers/footers to circular chords and reserve safe insets; the calibration wedge has a wider label and distinct info colours. Recording, journal, recovery policy, BLE and export are unchanged (R1–R8). | `2026-12-24-round-display-clipping.json` (reported labels and synthetic UI reproduction states; no sensor stream or original photos) | `RoundDisplayLayoutTest` (native text metrics, Italian 192/225 dp circular corner bounds), existing `RunProScreenTest` (save/discard/calibration actions) |
| 2026-12-31 | #302 | 50 min treadmill run (`f738fa91`), screen off most of the run: Health Services delivered distance, speed and cadence every 15–20 s with no backup source, so each went silent at 5 s and left `activeSources` until the next batch: 80 drops and 164 `active sources:` lines in the sensor log, no data lost. Health Services now stays listed for 30 s after its last reading; the shown value still clears at 5 s | `indoor-batching.jsonl.gz` (synthetic, delivery intervals from the issue; no debug trace attached) | `IndoorBatchReplayTest`, `SourceArbitrationTest`, `StatePublicationTest` |
| 2026-12-15 | #287 | Run `7e67a948` had no HR in 196 of 3,233 FIT records (6.1%) despite an uninterrupted strap connection; earlier strap runs had similar holes. Approximately 1 Hz jitter can put two samples in one wall second and none in the next. Export now carries missing HR/cadence for at most 2 s into existing records, clearing on pauses/resumes, metric source switches and loss of that sensor. Longer gaps remain empty; journal bytes/totals are unchanged. | `2026-12-15-fit-heart-rate-jitter.jsonl.gz` (synthetic reconstruction; original journal/trace not attached) | `RecordCarryTest` (R3: exact decoded values, expiry/boundaries, shared verification and tamper rejection; R5 events preserved by existing `SourceSwitchEventTest`) |
| 2026-12-12 | #261 | A run started at 13:46:36 CET while `./rp install` was finishing; package replacement 37 s later killed recording. The owner reported successful recovery with 0 records lost. The harness now refuses installation when any journal is present or `RecordingService` is foreground, checks again after building, and prints the installed `lastUpdateTime`. `--force` explicitly bypasses the run guard. The final ADB check and replacement remain separate operations; keep the watch idle until completion. | `2026-12-12-install-during-run.json` (reported timing, synthetic journal listing; no raw log attached) | `InstallTest` (Python harness: journals, foreground service, forced override, run starting during build; prevents an avoidable process death relevant to R2, does not alter recovery) |
| 2026-12-12 | #256 | After a reboot mid-run, the run was not recovered and repeated launches closed quickly until much later; after a force-stop, recovery felt sluggish. `RecoveryScanner.scan()` ran `JournalRecovery.restore(..., SAVE)` synchronously during the startup scan, keeping the screen in `checking = true` (where ambient called `moveToBack()`) without user choice, and failed/scan-errored restores closed `RecordingEngine` submission. Startup scanning now uses `JournalReader.status` only, cold launches prompt to **Save and finish** or **Discard** after reboot (and **Resume run** / **Save and finish** / **Discard** on the same boot), in-progress restores can be cancelled cleanly (`JournalReadCancelledException`), and `RecordingEngine` stays alive on cancel or handled failure. | none (startup scan/lifecycle, no sensor stream) | `JournalReadProgressTest`, `RecoveryProgressTest` (core & wear), `EngineRecoveryTest`, `RecordingServiceRecoveryTest`, `MainActivityRecoveryTest` (R1/R2/R3/R6) |
| 2026-12-11 | #244 | After saving the 50m41s run (#243), Home gave no feedback that FIT export was still running and History stayed blocked/empty while rebuilding the unexported journal, returning to the watch face after 20 s. Watch History now opens via non-replaying `RunHistoryStore.listQuick()` (using `JournalReader.status` with `startedAtMillis`, `FitExporter.cachedSummary`, and FIT summary cache) and shows an explicit `Finalizing run…` / `Salvataggio corsa in corso…` banner, progress indicator and detail reassurance for unexported stopped journals; `FitOutbox` notifies on verified export before phone delivery, and Watch Home displays a non-blocking finalizing pill driven by `RunHistoryStore.pendingExportCount()`. | `2026-12-11-post-run-export-contention.json` (shared with #243; UI follow-up) | `JournalStatusTest`, `RunHistoryStoreTest`, `FitOutboxTest`, `HomeScreenTest`, `RunHistoryScreenTest` (R3/R6) |
| 2026-12-11 | #243 | A 50m41s run took 5m39s from Save to delivery; calibration held `WatchStorage.lock` for 144.713 s, blocking sync and History, while repeated History refreshes rebuilt journals again. Calibration now analyses a detached copy outside the lock and requests sync first; History caches stamped journal summaries and reuses the latest verified export totals. Sync passes hold a bounded CPU wake lock after service teardown. | `2026-12-11-post-run-export-contention.json` (diagnostic schedule transcribed from the issue; regression journals contain synthetic samples) | `WatchCalibrationAdviceTest`, `RunHistoryStoreTest`, `ExportVerificationTest`, `SyncWakeLockTest` (R3/R6) |
| 2026-12-08 | #213 | After a ≈1 h run (Stop at 09:40:40) the summary with Save/Discard (#182) lasted 7 s. `onStopped` called `stopSelf()`, so the service lived only through the activity binding; at 09:40:47 the screen timed out, ambient called `moveToBack()` because `AmbientRefresh.staysInAmbient(STOPPED)` was false, `onStop` unbound and at 09:40:49 the service was destroyed with the stopped run. On wake a fresh IDLE service started: the runner never saw the summary and could not discard the run, which synced at the next app open. The service now leaves the foreground at Stop but stays started until the runner leaves the summary (`ServiceCommand.DISMISS` from Done or the confirmed Discard) or `SummaryHold` releases it after 10 min (ADR 0036); ambient shows the summary dimmed instead of going to the watch face, and gives the screen back when the summary ends. Nothing was lost (R3) | none (service/activity lifecycle, no sensor stream; field files in the #202 comment of 2026-12-08, not committed) | `PostRunSummaryTest` (Stop → ambient → onStop → onStart: same totals, confirmed Discard; cold launch after a stopped run shows Home), `RecordingServiceTest` (R1/R3: held until DISMISS or the limit, journal kept, new run keeps the service), `SummaryHoldTest`, `ServiceStartPolicyTest`, `AmbientRefreshTest`, `AmbientRunScreenTest`, `RunProScreenTest` |
| 2026-12-08 | #212 | After a ≈1 h run (Stop at 09:40:40) the screen showed "Corsa interrotta / Controllo corse salvate…" for 11 minutes again, although #202 made the scan cheap. `WatchRunRecovery` lived in each `RecordingService`; after Stop the service is bound-only, so every screen-off/ambient (`moveToBack` → unbind) destroyed it, `close()` interrupted the scan (`shutdownNow`) and dropped its result, and the next bind scanned from zero: 11 interrupted scans between 09:45 and 09:48, service lifetimes 2–14 s, until `PhoneSync` deleted the journal at 09:51. While checking, the screen already said "interrupted", Start was refused and ambient stayed on. The scan, its worker and its result are now process-scoped (`RecoveryScanner`): a teardown drops only the UI callbacks, the next bind reuses the result, and a run this process stopped with a saved journal needs no scan; a journal left unstopped (engine failure, service destroyed mid-run, unfinished recovery) makes the next check scan again. The check is neutral (nothing for 500 ms, then "Checking saved runs…"), "Interrupted run" appears only with a pending journal, and ambient may leave a check. Nothing was lost | none (service lifecycle, no sensor stream; field files in the #202 comment of 2026-12-08, not committed) | `RecordingServiceRecoveryTest` (R1/R2/R3: scan outlives the service, no re-scan, user stop needs no scan and Start is accepted, unstopped journal offered after 5 bind cycles and resumed), `MainActivityRecoveryTest` (neutral check, Home after a stopped run) |
| 2026-12-06 | #202 | After a 1 h 40 min long run (2.6 MB journal, 43 941 records, cleanly stopped) the summary was followed by "Corsa interrotta / Controllo corse salvate…" for good, also after reopening the app, and no new run could start. The startup scan decoded every record of every journal to learn whether it was stopped; on the watch the first scan had not finished after 2 min, and every later one was cut by the service's `onDestroy` (`shutdownNow`), whose `ClosedByInterruptException` was logged as an unreadable journal, so the check restarted from zero on each bind. The scan now uses `JournalReader.status` (frames and CRCs every record, decodes only run start/stop), as does the phone outbox before export, and an interrupted scan fails instead of reporting files unreadable. The journal was intact; nothing was lost | none (journal startup scan, no sensor stream; the field journal holds the owner's route and is not committed: tests build a synthetic two-hour stopped journal) | `JournalStatusTest` (status equals the full read for intact, cut and damaged journals), `JournalRecoveryTest` (R2: interrupted scan, long stopped run), `FitOutboxTest` (R3) |
| 2026-12-02 | #172 | After a 55 min interval run on the Galaxy Watch 5 Pro, History stayed on "Loading runs…". `FitOutbox.sync()` held `WatchStorage.lock` across the journal rebuild, FIT export and verification, so `RunHistoryStore.list()` waited for it; `list()` then fully decoded every FIT file in `files/exports` (19 files, more than 10 000 records and hundreds of JSON events each, plus a separate integrity pass), opening History queued two refreshes, and `WatchHistory.refresh()` had no error handling, so any failure left the screen loading for ever. History now decodes only file id, session and laps (`FitDecoder.decodeSummary`, one pass) and caches them per file stamp; the outbox and Retry export hold the lock only to list and hand over (a run deleted meanwhile leaves no FIT file and is not sent), `FitExporter` runs one export at a time; refreshes are coalesced and every history task clears loading, showing "Cannot read runs" on failure. | none (lock contention and decode cost, no sensor data) | `FitSummaryDecodeTest`, `FitOutboxTest` (R3: journal kept until ack, deleted run not sent), `RunHistoryStoreTest`, `RunHistoryScreenTest` |
| 2026-12-02 | #174 | Zwift RunPod cadence of 85–91 strides/min was treated as steps/min, halving recorded and exported cadence and jumping to watch cadence of 185 steps/min during a 98 s disconnect. `BleSamples` now converts RSC strides/min to steps/min for footpods and Stryd. Existing journals and traces keep their original values. | `2026-12-02-rsc-cadence-halved.jsonl.gz` (synthetic reconstruction of reported values and outage; original watch trace not attached) | `BleSamplesTest`, `BleSensorLinkTest`, `RscCadenceReplayTest` (R2: totals/laps rebuild from journal; R3: verified FIT cadence; R4: uninterrupted recording; R5: cadence switches preserved in FIT) |
| 2026-11-29 | #135 | 60 min run with debug trace: trace stopped at 243 s (302 KB of 10 MB cap) when Health Services delivered ~490 samples after 70 s screen-off in one batch, overflowing the `ArrayBlockingQueue(256)` worker and permanently disabling the trace without logging. Queue capacity is now 8 192 (holding up to ~20 min screen-off batches), overflows drop and count samples instead of disabling the trace, and stopping (size limit, low disk space, storage error) or dropping logs to the sensor log and logcat (`debug trace stopped: <reason>`, `debug trace: <N> samples dropped`) | `2026-11-29-hs-batch-source-switches.jsonl.gz` (field, first 243 s before overflow) | `DebugTraceTest` |
| 2026-11-29 | #136 | Health Services `LocationData.altitude` reports unavailable altitude as `Double.MAX_VALUE`: `HealthServicesReadings` copied it directly into location samples, storing `1.7976931348623157E308` into journal and trace. `HealthServicesReadings` and `ExerciseReading` now map `Double.MAX_VALUE` and non-finite altitude to `null`, and `FitRecords` and `JournalCodec` sanitize `Double.MAX_VALUE` altitude | `2026-11-29-hs-batch-source-switches.jsonl.gz` (field, first 243 s; all 209 location samples carried `Double.MAX_VALUE` altitude) | `HealthServicesMappingTest`, `ExerciseSampleMapperTest`, `ExportVerificationTest`, `JournalCodecTest` |
| 2026-11-29 | #134 | 60 min run, screen mostly off, Polar H10, Gear Tracker on the same strap as reference: 8 250 m recorded, 9 523 m on Gear Tracker (−13 %); each watch source alone was within 3 %. Health Services delivered only when the screen turned on (4–70 s late), so distance went stale after 5 s, switched to fused location and back on every batch (77 round trips), and every switch restarted the distance baseline, losing about 7 s of running each time. Distance now continues from the new source's own reading at the last counted step, and backup distance samples are journaled so recovery rebuilds the same totals (ADR 0028) | `2026-11-29-hs-batch-source-switches.jsonl.gz` (field, first 243 s; the trace then stopped, #135) | `BatchedSourceSwitchReplayTest`, `FusedLocationArbitrationTest`, `SourceArbitrationTest` |
| 2026-11-28 | #108 | Walk with watch GPS and wrist HR: no location, distance, HR or cadence while the screen was off (123–302 s of 302 s). The only source went stale, a `to = null` switch was recorded, and the late Health Services batch was rejected | `screen-off-batching.jsonl.gz` (synthetic, field screen timeline; no field trace was recorded) | `ScreenOffBatchReplayTest`, `SourceArbitrationTest` |
| 2026-11-26 | #10 | Setup screen: "Open settings" for battery did nothing on the Galaxy Watch 5 Pro. On Wear OS `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` resolves to a placeholder activity that closes at once, so the fallback never ran. Now opens the app details page. | none (UI, no sensor data) | `BatterySettingsTest` |
| 2026-11-26 | #10 | The app details page has no Battery entry on the watch either, and `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is also a placeholder: no screen can exempt RunPro. The setup screen now shows the adb command instead of a button. | none (UI, no sensor data) | `BatterySettingsTest` |
| 2026-11-27 | #12 | Warm-up screen: tapping "Start" ("Avvia") did nothing on the Galaxy Watch 5 Pro while "Back" returned to the start screen, leaving a 0-byte `.journal` file in `files/journals`. `FileJournalOutput.availableBytes` called `Files.getFileStore(path)`, which scans `/proc/mounts` and throws `IOException` ("Mount point not found") on Android `/data/user/0/...` before `RunStarted` is written; `RecordingSession` caught it, set `journalFailed` and stayed in `PREPARING` with no error shown on the warm-up screen. `FileJournalOutput` now queries `File.usableSpace` (`statvfs`), the warm-up screen shows storage errors, and `Reset` replaces a failed warm-up session. | none (pre-start storage check, no sensor data) | `ReservedStorageTest`, `JournalFailureTest`, `RunProScreenTest` |
| 2026-11-28 | #12 | Warm-up logged `W/ExerciseUpdateListener: Availability received without any requested DataTypes` on the Galaxy Watch 5 Pro and dropped initial availability events. `ExerciseController` called `setUpdateCallback` right after `inspect`, before `prepareExerciseAsync` / `startExerciseAsync` populated `ServiceBackedExerciseClient.requestedDataTypes`. The controller now registers the listener once `prepare` or `start` completes (or immediately when adopting an already-active exercise). | none (Health Services warm-up handshake, no sensor data) | `ExerciseControllerTest` |
| 2026-11-28 | #105 | IMU capture never started on the Galaxy Watch 5 Pro: at run start `ImuCapture` logged `state=OFF, problem=SENSOR_FAILED, error=SecurityException: getFileStore` and `files/imu` stayed empty, while the run itself was recorded and synced. The default `freeBytes` of `ImuCapture` called `Files.getFileStore(path).usableSpace`, the call already fixed for the journal in #12. It now queries `File.usableSpace` (`statvfs`); the Android-like file system used by both tests moved to `:tools:replay` (`noFileStorePath`) so new storage code can be checked against it. | none (pre-capture storage check, no sensor data) | `ImuCaptureTest`, `ReservedStorageTest` |
| 2026-11-28 | #96 | Warm-up near buildings during #12 on the Galaxy Watch 5 Pro: Health Services, bound to the watch's own `gps` provider, stayed in `ACQUIRING` with no location (`GnssLocationProvider_ex: SV Count: 0/2`), while Gear Tracker (fused provider, phone assisted) had `hAcc` about 14 m within 6 s. RunPro now adds `watch:fused-location` behind an accuracy gate (≤ 20 m, fresh, no jumps) as a backup that Health Services replaces when it has a fix; every hand-over is a recorded switch. | none (no field trace recorded; synthetic timeline in the test) | `FusedLocationReplayTest`, `LocationFixGateTest`, `FusedLocationArbitrationTest` |
| 2026-11-28 | #115 | Sensors → "Pair HR strap" on the Galaxy Watch 5 Pro: the search showed for a fraction of a second, then the screen came back with "Not paired". The watch reports `companion_device_setup`, so `SensorActivity` used only `CompanionDeviceManager`, which refuses third-party apps on Wear OS (`CDM_AssociationRequestsProcessor: 3p apps are not allowed to create associations on watch.`, API 36) and reported a failure at once; the `BleScan` fallback ran only without the feature. A failed or closed chooser now falls back to the filtered scan, which the screen then uses directly, and the reason is logged (`RunProBle`). Verified on the watch: the H10 was found and paired through the scan. | none (UI pairing, no sensor data) | `SensorActivityTest` |
| 2026-11-28 | #117 | Warm-up with a Polar H10 paired through the RunPro scan (#115): every session connected, logged `bond=BONDED`, then dropped during service discovery with `disconnect status=5`; after three sessions the warm-up ended without strap HR. The H10 was still in the watch's system bonded devices from an earlier pairing, but had forgotten the keys: the stack logged `Encryption failure 6` / `HCI_ERR_KEY_MISSING` and disconnected. The GATT cache refresh could not help. `BleSensorLink` now removes the bond once per link when a bonded device drops with an authentication or encryption status before streaming, and logs the manual fix when removal is refused. Verified on the watch: `removeBond()` worked (`BOND_BONDED => BOND_NONE`), the next session streamed, and the H10 later re-bonded with valid keys. | none (GATT setup, no samples; logcat excerpt in #117) | `BleSensorLinkTest`, `AndroidGattPortTest` |
| 2026-11-28 | #120 | Warm-up with a bonded Polar H10: every session connected, then closed with `DISCOVER_SERVICES timeout`; `onSearchComplete` arrived 2.03–2.2 s after `discoverServices()`, just past the 2 s deadline of ADR 0033. The H10 has 8 services and LMP 0x09 (no robust caching, so the stack explores them all) and the link encrypts first; unbonded it took 1.85 s. The discovery deadline is now 5 s; it bounds only a failing discovery, so R8's worst case is unchanged. Verified on the watch: discovery took 2.44 s and the strap streamed. | none (GATT setup, no samples; logcat excerpt in #120) | `BleReconnectStateMachineTest`, `BleSensorLinkTest` |
| 2026-12-01 | #145 | Run 2 of #14, 52 min with the screen 
| 2026-12-02 | #173 | Interval run (`8fb04339-1a32-41e1-9051-419b3d401f93.fit`) synced to the phone at 08:12, yet appeared missing at the top of the phone app list. `StravaActivity.renderRuns()` sorted runs by `fileName` descending, ordering by random UUID instead of run date. `StravaUploader.listRuns()` now extracts the FIT start/creation timestamp (falling back to file modification time) and sorts newest-first, and `StravaActivity` preserves that order and displays a human-readable date/time in each row. | none (phone UI list ordering, no sensor data) | `StravaUploaderTest`, `StravaActivityTest` |
| 2026-12-02 | #171 | The process crashed 2 s after a run was stopped on the Galaxy Watch 5 Pro (`IllegalArgumentException: Service not registered: androidx.wear.tiles.SysUiTileUpdateRequester$1`). `RecordingService` asked for a tile update right before `stopSelf()`, passing its own context to `TileService.getUpdater`; the updater binds to the system asynchronously and, when its connection came back, unbound through the already destroyed service. The crash cut off the phone sync request that follows the stop; the journal was already saved. The tile updater now always binds from the application context. | none (process crash after stop, no sensor data; stack trace in #171) | `RunTileTest` |
| 2026-12-05 | #198 | During a 7 km run on the Galaxy Watch 5 Pro with Always-On Display off (`ambient_enabled=0`), RunPro repeatedly exited to the watch face while recording continued in the background. `POST_NOTIFICATIONS` was denied on the watch while `HomeScreen.setupPending()` ignored `readiness.missingForeground`, so no warning was shown on Home and `RunNotification.update()` skipped posting the workout notification and `OngoingActivity`; in addition, `MainActivity.ambientCallback.onEnterAmbient` called `moveTaskToBack(true)` without guarding `!bound`, risking an unbound race with `IDLE`. `HomeScreen.setupPending()` now includes `readiness.missingForeground.isNotEmpty()` and Setup explicitly warns when `POST_NOTIFICATIONS` is missing (explaining Wear OS `OngoingActivity`), `onEnterAmbient` defers until bound instead of moving an unbound activity to the back, `RunNotification` populates full workout `OngoingActivity` metadata (`CATEGORY_WORKOUT`, `VISIBILITY_PUBLIC`, `FLAG_ACTIVITY_SINGLE_TOP`, title, animated icon, `#timer#` fallback template), and `RunSettings` / `SettingsScreen` add an opt-in **Keep screen on** (`FLAG_KEEP_SCREEN_ON`) toggle for runners with AOD off. | none (UI/lifecycle, no sensor data) | `RunSettingsTest`, `AlwaysOnTest`, `MainActivityTest`, `HomeScreenTest`, `SettingsScreenTest`, `SettingsTest` |
| 2026-12-05 | #199 | Force-stopping RunPro at 7 km and reopening it showed neither a resumed run nor a History entry, although the intact 1,056,927-byte journal could later be recovered/exported. The service still used `RunRecovery.NONE`, never scanned on cold bind, and History excluded the unfinished run. The service now persists boot ownership before Start, scans on idle bind/new-run requests and sticky restarts, offers Resume / Save on same-boot manual launch, auto-resumes sticky restarts, and auto-saves other/unknown boots at the last retained timestamp with verified FIT and phone sync. | `2026-12-05-force-stop-recovery.jsonl.gz` (synthetic reconstruction; original journal not attached) | `EngineRecoveryTest`, `RecordingServiceRecoveryTest`, `MainActivityRecoveryTest` |
| 2026-12-06 | #206 | After a long-run field test (`c7a35e57`), eight short `RecordingService` binds (each writing only `service started` / `service destroyed`) evicted the entire run's sensor log (BLE transitions, source switches, and the `RunBattery` stop line) because `SensorLog` created a new segment per instance and pruned strictly by file count (`DEFAULT_MAX_FILES = 8`). `SensorLog` now reuses the newest segment on open when it still fits within `maxFileBytes` and ends cleanly, rolls to a new segment only when full or torn, and caps retention by total bytes (`DEFAULT_MAX_TOTAL_BYTES = 2 MiB`). | none (log rotation, no sensor data) | `SensorLogTest` |
| 2026-12-06 | #207 | Long run c7a35e57 (1:37, Zwift RunPod) on the Galaxy Watch 5 Pro: the journal held 115 `GpsLost`/`GpsAcquired` pairs from `watch:fused-location`, the backup location source, while `watch:health-services` held LOCATION for the whole run except the 86 s pause (lost episodes up to 6 min, acquired windows of a few seconds). No GPS alert was reported, but every pair became FIT events (`comm_timeout` + `user_marker`): 230 of the 269 event messages, burying the RunPod disconnects of the pause. The journal keeps every adapter report (R1, R2); `RecordedRun.sensorEvents`, and with it the FIT, leaves out a fix change of a source that does not hold LOCATION at its time while the holder has a fix, unless a switch away from that source was journaled right before it. Recovery no longer counts a backup's journaled `GpsLost` as the run's lost fix, so a resumed run cannot fire a spurious GPS back. In the replayed window, fused location's own loss while it holds LOCATION in the pause still gives one GPS back when Health Services takes over after the resume (a replay prediction, not a field result). | `2026-12-06-backup-fused-gps-flapping.jsonl.gz` (journal window 2990–3200 s) | `BackupFixFlappingReplayTest` (`:core:fit`), `BackupFixEventsTest` (`:core:recording`, R1/R2: journal unchanged, totals rebuilt, recovered alerts) |
| 2026-12-11 | #242 | 50m41s run (`bbf82d63`, AOD on, Polar H10 + Zwift RunPod) drained 94 % → 75 % (22.5 %/h, budget 8 %/h) and spammed sensor lost/back notifications, mostly on screen wake. The H10 streamed in one session; the RunPod ran 229 GATT sessions: 92 accepted the RSC CCCD write and never sent a notification (Streaming → 5 s silence → Resubscribing → Closing), 136 connects timed out. `BleSensorLink` reported `Connected` on subscription and `Disconnected` on close, so every silent session became an alert pair (55 lost / 54 back after the 30 s rate limit), and the 8 s backoff cap reconnected every 8–14 s for the whole run. `Connected` now comes with a session's first sample and a session without samples reports nothing; three silent sessions in a row move retries to 15/30/60 s until data arrives, while a sensor that streamed keeps the 1/2/4/8 s schedule (R8). Run and distance were unaffected (R4). Why the RunPod sent nothing is not known (owner question). | `2026-12-11-silent-runpod.sensor.log.gz` (sensor log; no debug trace) | `SilentFootpodReplayTest` (`:tools:replay`: the field sessions through the link into a running session, no sensor alert, 53 sessions and 277 s of open GATT against 229 and 1 233 s), `BleReconnectStateMachineTest` (silent escalation, timeouts, reset on data, R8 after data), `BleSensorLinkTest`, `WatchBleTest` |
| 2026-12-12 | #259 | F3/F4 checks with a paired H10 and RunPod out of range: 39 attempts and 38 CONNECT timeouts per sensor across five BLE lifetimes. The silent-session counter never advanced, so retries stayed at 8 s. Three consecutive connect timeouts before the first measurement now enable 15/30/60 s backoff; a successful connect or other recovery cause resets the timeout streak. Any required measurement keeps fast retries enabled until stop/start, including after later timeouts or silent setups (R8). | `2026-12-12-out-of-range-sensors.sensor.log.gz` (original sensor log, includes restarts and reboots; no debug trace) | `OutOfRangeSensorsReplayTest` (22 attempts per sensor over the same observed windows vs 39; no events/alerts, uninterrupted RUNNING timer, R4), `BleReconnectStateMachineTest` (timeout escalation/reset, late callbacks, stop/start, fast retries after data; existing capped-backoff and 20 seeded R8 return offsets unchanged) |
| 2026-12-12 | #258 | Reboot recovery used three service instances before Save and five before Discard; the activity dropped its idle recorder binding on stop. App-open to STOPPED was 144.943 s but tap time was missing, so restore duration is unknown. Recovery now retains the binding across screen-off, reads/decodes once for both replay and continuation, and logs prompt/screen, choice, queue/execution duration, completion, cancellation/failure and confirmed deletion. Recorded timestamps and export/ack rules remain unchanged (R2/R3/R6). | `2026-12-12-reboot-recovery.json` (exact diagnostic schedule from the original `2026-12-12-out-of-range-sensors.sensor.log.gz`; no original journal or tap timestamp) | `MainActivityRecoveryTest` (observed stop/wake windows, single binding, cleanup), `RecordingServiceRecoveryTest` (real log, recovery SAVE/export), `JournalResumeTest` (callback before mutation, failure/cancel retain bytes), `RecoveryProgressTest` (one read + replay, cancellation); existing crash recovery replay tests |

## Settings evidence

- `RunSettingsTest` in recording and `RecordingServiceTest` verify that saved settings reach the next
  run, configuration cannot change an active snapshot, and settings survive real journal recovery (R2).
- `AutoPauseReplayTest` writes real journals with automatic pause/resume events, verifies exact rebuilt
  totals/events and moving time/distance after resume with speed delivered 700 ms behind one-second
  ticks and a separate HR source, and injects a silent speed sensor without causing a pause (R2/R4).
  Recording `RunSettingsTest` also covers manual pauses, hysteresis, the inclusive three-second freshness
  bound, and old batches that cannot pause or resume. Stored events remain the
  authority for recovery/export; automatic decisions are never regenerated while rebuilding.
- `DebugTraceTest` verifies opt-in raw capture and failure isolation. Trace I/O runs on its own bounded
  worker, cannot block sensor/engine submission, and never changes journal retention (R3/R6).
- `SettingsScreenTest` checks the countdown sends START once at expiry and sends nothing after cancel.
  Until then the service stays in warm-up; existing durable-start latency and worker tests cover START
  (R1/R6). Existing low-resource, source-switch and BLE suites continue to cover R5/R7/R8. ADR 0017.

## Data screen evidence (#23)

- `CurrentPowerTest` checks admitted power is published and clears on source silence while the run
  remains RUNNING (R4); no recording commands, journal format or source policy change.
- `DataPageTest` exercises rotary, touch and button page navigation while paused and checks the five-field
  layout on a 192 dp watch surface. `RunProScreenTest` retains lap/pause/resume and confirmed-stop
  coverage. The UI only reads published state; navigation never submits recording work (R6).
- `DataScreenPreferencesTest`, `DataScreenEditorTest` and `DataFieldTest` cover saved ordering and
  duplicate fields, safe fallback, page/field limits, editing, units, separate lap/run metrics and
  unknown sensor/profile values. Physical Gear Tracker reproduction/readability is the owner
  *Data screens check (#23)* in `FIELD_TESTING.md`; no field result is claimed.

## Fixed-page UI evidence (#144)

- `FixedPagesTest` checks rotary/swipe/arrows, wraparound, list shrink, the absence of scrolling,
  persistent Back and disabled radial actions via both touch and accessibility on a 192 dp surface.
- `DataPageTest` renders run/lap/previous-lap/split cells with unknown values in both themes and checks
  distinct backgrounds and metric contrast. `DataScreenEditorTest` checks scoped field selection,
  layout limits, reordering and deletion through page navigation.
- `SettingsScreenTest`, `ZonesAndAlertsScreenTest`, `SensorScreenTest` and `SensorActivityTest` now use
  watch-sized pages; save/cancel, pairing, rename, priority persistence and swipe-dismiss suppression
  remain covered. `RunHistoryScreenTest` retains real verified FIT retry and explicit deletion/cancel
  coverage. Recording, journaling, BLE transport and export implementations are unchanged (R1–R8).
- Physical colour/readability and bezel behaviour remain the owner data-screens scenario in
  `FIELD_TESTING.md`; no watch result is claimed.

## Additional data field evidence (#143, ADR 0026)

- R2: `AdditionalDataFieldsTest` compares every numeric field, lap statistics and split after real
  journal recovery, then continues the split. Snapshots project pending holds without changing them;
  statistics rebuild from admitted inputs and stored source decisions with no new journal schema.
- R4: the same suite checks silence clears rolling values without pausing, paused readings do not enter
  statistics, missing sensors remain unknown and zero HR is excluded. Existing source-switch, dropout
  replay and recovery suites continue to exercise R2/R4/R5 with these enriched totals.
  `SensorDropoutReplayTest` now also compares every numeric field and the split after journal rebuild
  for the committed strap-dropout trace and chaos disconnect/silent-stall/GPS-loss timeline.
- R6: all accumulation remains on the recording worker; bounded rolling windows publish immutable
  snapshots. `RecordingThreadingTest` and `JournaledEngineTest` cover the worker contract. Android
  formatting/preferences are covered by `DataFieldTest` and `AdditionalDataFieldTest`.
- R1/R3/R5/R7/R8 policies are unchanged; the full gate retains their existing tests. No physical watch
  or calorie estimates are claimed.

## Zones and alerts evidence (#25, ADR 0020)

- `ZonesAndAlertsTest` (`:core:model`) checks Max HR, LTHR and threshold-pace zone boundaries,
  validation, zone-to-alert helpers and additive JSON compatibility with legacy journals (R2).
- `AlertMonitorTest` (`:core:recording`) checks HR high/low, pace fast/slow, BLE sensor lost/back
  (disconnect, silent stall, 0 bpm, multi-metric deduplication), GPS lost/back (respecting fused
  backup and indoor runs), freshness/paused filtering, monotonic rate limiting across wall-clock
  jumps, and journal recovery without historical alert replay (R2/R4).
- `AlertsReplayTest` (`:tools:replay`) replays committed `strap-dropout` and `intervals-6x3min`
  traces plus chaos `BleDisconnect`, `SilentStall`, `GpsLoss` and `ClockJump` through real
  journals: alerts fire and respect cooldowns while recording never pauses or stops, and journals
  save and rebuild identically (R2/R3/R4/R5).
- `WorkoutFeedbackTest`, `DataFieldTest` and `ZonesAndAlertsScreenTest` (`:wear`) verify eight
  distinct vibration waveforms on the main thread (R6), silence on bind/pause, alert popups, LTHR
  and pace-zone formatting, and pre-run UI editing. Watch vibration feel and readability are the
  owner *Zones and alerts check (#25)* in `FIELD_TESTING.md`; no field result is claimed.

## Run controls and mute evidence (#204, ADR 0035)

Run controls and mute (#204, ADR 0035): `AlertsMuteTest` compares all journal records, events and totals
with an unmuted baseline, verifies quiet tracking/unmute without historical output and the deliberate
reset to enabled on recovery (R2/R4/R5). `AlertsReplayTest` repeats the committed easy-run trace with
BLE disconnect/stall and GPS-loss chaos while muted, with identical recording and saved totals.
`RunControlsTest` checks Cancel sends no service command (R1/R3), fixed positions, 48 dp wedge/centre
targets, English/Italian labels in both themes and paused lap behavior on a 192 dp round screen.
`RecordingServiceTest` checks the flag survives unbind/rebind and pause, and resets on the next run;
`WorkoutFeedbackTest` verifies quiet alerts with workout cues preserved. Mute uses the existing engine
queue with no new I/O (R6); R7/R8 policies are unchanged. Physical watch results are not claimed.

## Diagnostics and sensor log evidence (#20, ADR 0021)

Diagnostics only observe; none of it is an engine input or a recording command.

- `SensorDiagnosticsTest` (`:core:ble`) checks last-sample ages (late batches never age a source), the
  five-second silent state, GPS fix from events, BLE rows first with state/RSSI/drops/reconnects, reset,
  and lock-free counting from several threads (R6).
- `BleSensorLinkTest` reads the RSSI every 5 s only while streaming and only for the current session; a
  throwing RSSI read leaves the link streaming with every sample delivered (R4/R8); drops and
  reconnects are counted, a stop is not a drop. The existing reconnect tests pass unchanged (R8).
- `SensorLogTest` checks the line format (UTC wall clock, monotonic seconds, no embedded line breaks),
  rotation within the per-file and total-byte limits keeping the newest lines, reuse of the newest
  segment across restarts without overwriting (rolling when full or torn), retention of a large run
  log across many short restarts and pre-existing tiny segments (#206), other files left alone, and
  I/O errors surfaced. `WatchSensorLogTest` checks BLE
  lines, events and notes reach the file from a bounded worker, and an unwritable log never throws to
  its callers (R6).
- `RecordingServiceBleTest` runs a real service: the live view shows the strap link and its samples, the
  sensor log records phases, transitions and a GATT 133 dropout, and the run keeps recording (R4).
- `ProcessExitTest` (#260, `:core:ble`) checks strictly newer exits in timestamp order, equal timestamps,
  UTC line formatting, reason names, descriptions/subreasons and optional memory samples.
  `WatchProcessExitsTest` (`:wear`, API 30/34) checks Android history mapping, a persistent cursor across
  recreation, batch retry after failed appends, non-fatal unavailable history, real sensor-log writes
  and retry after an unwritable log; `RecordingServiceTest` checks the startup hook into the real log.
  Querying, appending and cursor persistence use only the existing
  bounded sensor-log worker (R6); the recording/journal/recovery policies are unchanged (R1–R5/R7/R8).
- `DiagnosticsTransferTest` (`:core:sync`) checks the bundle content, exact storage on the phone, a
  corrupted transfer discarded and reported, an unreachable phone, and a path-like name refused before
  anything is stored. `DiagnosticsExportTest` (`:wear`) checks the exported zip holds the summary, the
  sensor log and the traces, and that the temporary bundle is removed while traces stay; journals and
  FIT files are never read or deleted (R3).
- `DebugTraceTest` plays a trace written by the watch's `DebugTrace` back with `Trace.read` and
  `TraceReport.play`: every sample and sensor event is delivered to its source. `TraceReportTest`
  (`:tools:replay`) does the same for the exact watch line format, a trace cut by a killed recorder, and
  the `--gzip` conversion for `testdata/traces/`.
- `DiagnosticsScreenTest` and `WatchBleTest` cover the screen (rows, export only outside a run, results)
  and the BLE observer with RSSI. Physical RSSI values, MediaStore on the owner's phone and transfer time
  are the owner *Diagnostics and sensor log check (#20)* in `FIELD_TESTING.md`; no field result is claimed.

## Sensor pairing and source priorities evidence (#18, ADR 0027)

- R2/R4/R5: `SourcePrioritiesTest` (`:core:model`) checks external-first defaults, per-metric updates, JSON
  round-trip and additive legacy journal decoding. `SourcePrioritiesRecordingTest` (`:core:recording`) checks
  watch-first HR and GPS-first distance with independent footpod cadence/speed, automatic fallback and return
  without pausing (R4), recorded `SourceSwitched` events (R5), mid-run immutability, and same-boot journal
  recovery preserving configured priorities (R2).
- R4/R8: `BleSensorLinkTest` verifies optional Battery Level (`0x2A19`) reads once streaming starts, battery
  notifications, drop reset, and that a throwing/missing battery read never interrupts streaming or R8
  reconnect timing. `AndroidGattPortTest` checks API 30 and API 34 posted `onCharacteristicRead`.
  `BleSensorProbeTest` verifies single-shot RSSI + battery reads, timeout warnings and guaranteed GATT close.
- `PairedSensorsTest` (`rename`), `SensorInspectionTest` (`signalStrength`, `assessSensorWarning`),
  `SensorDiagnosticsTest` (battery propagation), `SensorScreenTest`, `SensorActivityTest` and
  `RecordingServiceBleTest` (live battery and saved priorities reaching the engine) cover the watch UI and
  service wiring. Physical conflict warnings, battery readings and watch keyboard rename are the owner
  *Sensor pairing and source priorities check (#18)* in `FIELD_TESTING.md`; no field result is claimed.

## Always-on and battery budget evidence (#26, ADR 0022)

Nothing here is an engine input or a recording command; the recording path, journal and stop policy are
unchanged (R1/R2/R4/R7).

- `AmbientRefreshTest` (`:core:recording`) checks at most one redraw per 15 s (#252) from a once-a-second run,
  immediate redraws on pause, lap, stop, journal failure and resource warnings, the system ambient update,
  and that only a warm-up or a run stays on the always-on screen.
- `BatteryBudgetTest` (`:core:recording`) drives the real state machine: 6 % in 1 h is within the 8 %/h
  budget, 8 % is over, no rate before 15 minutes, pauses counted, the warm-up not measured, the stopped
  run keeping its measurement, charging versus a 1 % wobble, a new run measured from its own start, and the
  sensor-log line.
- `AmbientRunScreenTest` (`:wear`) checks the always-on screen content without any clickable control (time,
  distance and current HR in large type, no current pace, #252), redraws throttled to 15 s through
  `AmbientRunHost`, immediate pause and system updates, burn-in shifts and the h:min clock. With real text
  metrics (Robolectric native graphics) it checks that a free run and a workout step fit the 192 dp round
  screen at every burn-in position. `AlwaysOnTest` runs a real service and activity: the Ongoing Activity is
  posted with its touch intent to `MainActivity`, the tile state follows the phases, the battery use is
  published and logged at the stop, the ambient callback swaps the run screen for the always-on screen and
  back during a run and leaves it outside a run, and the tile's **Get ready** sends `PREPARE` once bound but
  never during a run (R1: a recording run is never reset from the tile). `RunTileTest` checks the tile layout
  and launch extras per phase.
- Physical results (always-on readability, redraw cadence on the AMOLED, tile on the watch, and the 1 h
  battery use with GPS and a strap) are the owner *Always-on and battery budget check (#26)* in
  `FIELD_TESTING.md`; no field result is claimed.

## Phone data screens editor evidence (#225, ADR 0038)

- `DataScreensEditingTest` and `DataScreensEditorTest` cover 1–10 pages, 1–5 fields, ordered moves,
  deletion bounds, duplicates, all five preview layouts and catalog-derived scope/metric/statistic
  filtering. `PhoneDataScreensEntryTest` exercises the Watch entry, a saved field edit and recreation
  on API 30/34; both phone themes are exercised by the editor tests.
- `DataScreensSyncTest` queues page edits against the latest config, preserves other settings, reloads
  saved edits, retries offline updates and receives newer watch pages. A watch reconciler defers phone
  pages during a run and applies them afterwards (R2/R4); existing
  `WatchConfigListenerServiceTest` proves the actual watch preference/active-run isolation.
- `PhoneWatchConfigSyncTest` checks bootstrap safety, listener routing, stale/invalid rejection and
  off-main-thread persistence and Data Layer writes (R6). Recording, journal, BLE and export code is
  unchanged (R1/R3/R5/R7/R8). The physical scenario is *Phone data screens editor check (#225)* in
  `FIELD_TESTING.md`; no physical result is claimed.

## Phone Runs tab evidence (#222, ADR 0038)

- R3: `PhoneRunFilesTest` verifies exact-byte MediaStore publication and cleanup after failed writes /
  publication, an independent FileProvider share with read-only URI grants, selected-only phone deletion,
  unselected/journal retention and rejection of paths outside `files/runs`. `RunsScreenTest` verifies
  Cancel preserves files, confirmed selection deletes only chosen copies, and summary-cache pruning
  survives recreation. Download/share never change the received FIT bytes or the watch ack protocol.
- R6: history scanning, detail decoding, download/share preparation and deletion use the serial Strava
  worker; manual Health Connect exports share its automatic export worker. UI code only renders results.
  `RunsScreenTest` verifies Health Connect calls execute off the main thread while history remains
  selectable. No recording, sensor, journal, outbox or background polling behaviour changes (R1/R2/R4/R5/R7/R8).
- `HealthConnectExporterTest` checks read-only history status against current hashes across restart,
  replacement and deletion, without provider writes. `RunsScreenTest` covers permission failures,
  unavailable providers, successful sync badges and duplicate-free retries; existing `StravaActivityTest`
  retains OAuth, auto-upload, pending retry and activity-link coverage.
- Export ledgers deliberately retain remote identity/hash history after local deletion so a retransmitted
  FIT is still recognized; the disposable summary cache is pruned. Deletion never removes remote activities.
  Physical provider/share behaviour is the owner *Phone Runs tab check (#222)*; no field result is claimed.
- Single-run sync (#295) adds no new path to a FIT file: `StravaUploader.uploadFile` and
  `HealthConnectExporter.exportFile` read it on the same serial workers as batch and automatic sync, and the
  ledgers make a repeated request harmless. `StravaSingleRunUploadTest` (`uploadFile uploads and retries only the
  chosen run`), `StravaActivityTest` and `RunsScreenTest` check that only the chosen run is sent, that failures
  can be retried and that FIT bytes stay identical (R3); `RunsScreenTest` holds a single-run export open on
  its real worker while the list stays usable (R6).

## Pluggable phone export evidence (#317, ADR 0048)

- R3: `UploadLedgerTest` verifies legacy Strava IDs, atomic replacement and changed-hash detection;
  `LedgerExportDestinationTest` verifies opt-in, restart/resume, duplicates, deferral and unchanged FIT
  bytes. `StravaSingleRunUploadTest` and `HealthConnectExporterTest` also exercise the shared adapters
  against existing ledgers, with no duplicate provider writes. Exporters never delete phone FIT files.
- R6: `RunsScreenTest` plugs fake destinations into services, cards and details, retries one run,
  uploads a pending batch, dispatches opted-in automatic uploads and opens remote links. A held
  destination worker leaves another destination, history refresh and lap decoding usable.
  `ExportRegistryTest` checks sibling exceptions/deferrals and serialization across suspension.
  `HttpTransportTest` checks bounded responses, no redirects and read timeout on a local server;
  the existing Strava HTTP test retains form/multipart coverage. The full gate retains recording,
  journal, replay and BLE tests; R1/R2/R4/R5/R7/R8 policies are unchanged. No field result is claimed.

## Intervals.icu export evidence (#318, ADR 0047/0048)

- R3: `IntervalsDestinationTest` verifies exact multipart bytes, duplicate activity resolution,
  persisted upload skipping, hash-based replacement detection, restart/retry after failures and
  rate/auth deferrals, and unchanged FIT files. Athlete changes reset only destination metadata;
  disconnect removes the key. Credentials redact their string representation and use atomic,
  owner-only storage. Remote response bodies and transport exception messages are never persisted.
- R6: `RunsScreenTest` exercises the Intervals.icu registration through card retry, detail/card
  activity links, Services configuration, pending batch and opt-in automatic dispatch; its fake HTTP
  transport asserts calls are off the main thread. `IntervalsSettingsActivityTest` exercises saving
  and disconnecting via the shared worker on API 30/34, masked/non-saved credentials and backup/transfer
  exclusions. Existing registry isolation, recording, journal and BLE tests remain in the full gate.
- R1/R2/R4/R5/R7/R8 policies are unchanged. Live Intervals.icu acceptance remains the documented owner
  scenario in `FIELD_TESTING.md`; no remote-account or physical watch result is claimed.
