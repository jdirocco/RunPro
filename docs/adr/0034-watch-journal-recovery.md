# ADR 0034: Watch startup journal recovery and boot continuity

- Status: proposed (accepted when issue #199 is merged)
- Date: 2026-12-05

## Context

The 2026-12-05 Galaxy Watch 5 Pro field report (#199) retained an intact 7 km journal after force-stop,
but the service still used `RunRecovery.NONE` and only asked for recovery on sticky restarts. History
correctly excludes unfinished journals, so the run remained invisible. ADR 0007 already implements
journal reconstruction; Android must supply boot continuity, exclusive ownership and startup policy.

## Decision

- `WatchRunRecovery` scans on the first idle bind, sticky restart or new-run request. Scanning and
  automatic finalization use a dedicated worker. New-run commands wait for this scan and cannot bypass
  an outstanding recovery choice. Repeated binds and duplicate taps never reopen a live writer.
  Amended by #212: the scan, its worker and its result are process-scoped (`RecoveryScanner`), see below.
- Before its session can write `RunStarted`, the engine factory commits the journal's unique run id
  and `Settings.Global.BOOT_COUNT` in private `journal-boots` preferences. `RecordingSession.create`
  accepts that id. Failed marker persistence fails the factory before the run starts. Missing boot
  identity (including journals created before this change) always selects SAVE. A matching boot count,
  never a comparison of uptime or wall time, authorizes same-boot continuation of the marked journal.
  Obsolete marker entries are pruned on a successful scan; allocated sessions are excluded from pruning.
- The latest modified marked, same-boot unfinished journal is the resume candidate. Other unfinished
  runs are finalized separately. At most one run resumes; no files are deleted by recovery.
- A sticky restart automatically resumes that candidate, entering the foreground with the background
  permission policy. A cold manual launch offers a fixed **Resume run** / **Save and finish** screen.
  Resume keeps the bound service started across UI unbind and preserves Running/Paused and workout
  settings. Health Services follows the recovered phase,
  adopting RunPro's surviving exercise through the existing ownership check rather than starting twice.
- Different/unknown-boot journals automatically SAVE at the latest retained timestamp, as do manual
  **Save and finish** choices. Each successfully finalized run requests `PhoneSync`: its existing outbox
  verifies the FIT export and retains the journal until the phone acknowledges those exact bytes (R3).
  The stopped journal is immediately eligible for History, even before export or phone availability.
  SAVE also asks `ExerciseController.finishRecoveredExercise` to inspect and end a surviving exercise
  only when RunPro owns it; it never starts sensors or touches another app's exercise. Automatic saving
  skips this cleanup while another same-boot run is waiting to resume.
- `RecordingEngine.restore(factory)` queues an idle-only session replacement on the recording worker.
  It retains the existing state/failure flows and orders restoration with sensor inputs. Running,
  Preparing and Stopped sessions reject replacement. Restoration failures remain observable; journal
  validation refuses incompatible input before modifying it. The startup screen reports failure and
  preserves files for a later retry; it never silently creates a competing run.
- No new dependencies or journal schema changes. The synchronous `RunRecovery.NONE` placeholder is
  retired. The foreground service and sensor/reconnect policies are otherwise unchanged.

## Amendment 2026-12-08 (#212): one scan per process

After Stop the service is bound-only, so every screen-off destroyed it, and with it the per-service scan
worker (`shutdownNow`) and its result: the field log shows 11 interrupted scans in 3 minutes while the
screen said "Interrupted run". Now:

- `RecoveryScanner` (one per application object) owns the worker, the boot markers and the last result.
  A service teardown only drops its `WatchRunRecovery` callbacks; the scan finishes and the next bind
  reuses its result. Side effects of a scan (phone sync after an automatic SAVE, ending an orphaned
  exercise) run once, on the first live service that takes the result.
- The result stays valid until this process leaves a journal unstopped. The engine's published states
  (`WatchRunRecovery.follow`) record every run journal of this process until `journalSaved`; a submitted
  Start counts until its run is published; a recovery choice claims its file. A run stopped with a saved
  journal therefore needs no scan, while an engine failure, a destroyed service mid-run or an unfinished
  recovery makes the next check scan again (R1, R2). A failed scan is not cached.
- The check itself never claims an interruption: the screen shows nothing for 500 ms, then a neutral
  "Checking saved runs…". **Interrupted run** appears only with a pending journal (or its restore), and
  ambient may leave a check for the watch face, since leaving no longer cuts it.
- A restore of a long run still reads the journal twice (#250): once in `JournalRecovery.restore` to rebuild
  the run, once in `FileJournalOutput.resume` to find the prefix the writer continues. Instead of changing
  that path, the screen explains the wait: `JournalReader` reports its byte offset at most once per 64 KiB,
  `RestoreProgress` maps the two reads to `0..0.5` and `0.5..1`, and `WatchRunRecovery` publishes at most
  one state per whole percent with a time left from `RecoveryEstimate` (journal size at a conservative
  20 kB/s, then the measured pace once 5 % took 2 s).

## Amendment 2026-12-12 (#256): scan-only startup, user-controlled Discard, and cancellable restore

Replaying and finalizing a long unstopped journal inside `RecoveryScanner.scan()` after a reboot blocked app
startup under `checking = true`, during which ambient sent the activity to the watch face and repeated
launches appeared to close immediately; meanwhile, users could neither discard an unclosed run nor interrupt
a long restore in progress, and a restore failure closed the `RecordingEngine` queue. Now:

- `RecoveryScanner.scan()` only inspects journals with `JournalReader.status` and orders pending candidates
  (latest same-boot journal first with `canResume = true`, others with `canResume = false`). It never runs
  `JournalRecovery.restore(..., SAVE)` during the scan.
- On cold launch, any pending run is presented immediately on `RecoveryScreen`: same-boot candidates offer
  **Resume run**, **Save and finish**, and **Discard**; different-boot or legacy candidates offer **Save and
  finish** and **Discard** (never **Resume run**). Sticky background restarts with an unknown boot still
  auto-finalize via `RecoveryMode.SAVE`.
- **Discard** opens the two-step `ConfirmDiscardScreen` and deletes the journal and its `.reserve` file on
  `runpro-recovery` under `WatchStorage.lock` (clearing its boot marker and ending an orphaned exercise).
- `JournalReader.read`, `replayJournal`, `FileJournalOutput.resume`, and `JournalRecovery.restore` accept a
  `cancelled` predicate and throw `JournalReadCancelledException` before mutating the file. The restoring
  screen exposes **Cancel** (`BackHandler` and `recovery-cancel`), returning to the recovery prompt with the
  journal bytes untouched.
- `RecordingEngine.restore` accepts a nullable session factory: a cancelled or handled failure returns `null`,
  leaving the `IDLE` engine alive and open for retry, discard, or a new run. `WatchRunRecovery.restored()`
  clears `restoring` only after `onProcessed` sees the restored non-`IDLE` run published, avoiding a Home
  screen flash.

## Amendment 2026-12-12 (#258): one read, stable prompt binding and timings

ADR 0043 supersedes the double-read implementation above: the writer's validated read supplies the
history to rebuild before any mutation. Progress covers byte decoding, sparse replay counts and the
synced finish. The activity retains its binding across stop/start while recovery is blocked, releases
it on destruction, and avoids duplicate registration on wake. The sensor log now records prompt-ready
and screen-shown times, choices, journal bytes, queue/execution duration, completion, cancellation/failure
and confirmed deletion, separating the unmeasured user wait in the original F4 report from restore work.

## Evidence

- `EngineRecoveryTest`: worker isolation, nonblocking submission during a blocked restore, stable state
  flow, ordered subsequent inputs, preserved run id/timer, successful save, active-run replacement refused.
- `RecordingServiceRecoveryTest`: a real service replays the committed synthetic 7 km reconstruction,
  dies without Stop, then resumes on sticky restart or cold bind; retained bytes, distance, identity,
  paused state, single start/stop and Health Services adoption are checked. SAVE verifies retained stop
  time, History, verified FIT, phone-sync request and journal retention without an ack. Reboot with a
  numerically larger uptime and unknown boot identity both SAVE rather than resume (R1/R2/R3/R6).
- `RecoveredExerciseTest`: SAVE cleanup ends only our surviving exercise, without registering sensors;
  another/no owner, a live recording and an inspection failure never trigger an end/retry.
- `MainActivityRecoveryTest`: both choices on a 192 dp non-scrolling screen, no ambient dismissal of
  recovery, continuation of the same run and saving without a second journal. Since #212 also: a check
  never shows **Interrupted run** and ends on Home; after a stopped run a new bind shows Home at once.
- `RecordingServiceRecoveryTest` (#212): a scan outlives the service that started it and the next bind
  takes its result without a second scan; a user-stopped run needs no scan and Start is accepted; a real
  unstopped same-boot journal is offered after five bind/unbind cycles with one scan and then resumes.
- The trace reconstructs the report; the original watch journal was not attached. Existing seeded
  `CrashRecoveryReplayTest` and `JournalRecoveryTest` prove the five-second loss bound and damaged-tail
  policy. Physical kill/force-stop/reboot behavior remains F3/F4 in `FIELD_TESTING.md`; no field result
  is claimed by this change.
