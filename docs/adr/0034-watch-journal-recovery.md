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
  recovery, continuation of the same run and saving without a second journal.
- The trace reconstructs the report; the original watch journal was not attached. Existing seeded
  `CrashRecoveryReplayTest` and `JournalRecoveryTest` prove the five-second loss bound and damaged-tail
  policy. Physical kill/force-stop/reboot behavior remains F3/F4 in `FIELD_TESTING.md`; no field result
  is claimed by this change.
