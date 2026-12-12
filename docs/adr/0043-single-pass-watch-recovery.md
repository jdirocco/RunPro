# ADR 0043: Read interrupted journals once and retain the recovery binding

- Status: proposed (accepted when #258 is merged)
- Date: 2026-12-12

## Context

The F4 sensor log in #258 shows three service instances before Save completed and five while the
second reboot's Discard choice was pending. The activity unbound on every stop; an idle, bound-only
recorder was therefore destroyed on screen-off. The 144.943 s from opening the app to STOPPED includes
an unknown user wait: neither prompt nor tap was logged. The journal was not retained, and the saved
FIT was correct. A package replacement during the first run also preceded its same-boot recovery;
the second run had no package replacement and exhibited the same service churn.

Restore decoded every record twice, once for replay and once for writer continuation. That wastes CPU
and allocations, particularly after boot, but the log cannot attribute the reported delay to this work.

## Decision

- `MainActivity` retains its existing binding across stop/start while recovery is blocked, including
  the initial scan and error state. Registration is tracked separately from connection callbacks so
  wake does not bind twice. Normal unbinding resumes when recovery resolves; destruction always
  releases the activity's binding. This is not a foreground sensor session and starts no sensors.
- `JournalWriter.resume` owns one channel and one validated `JournalReader.read`. Its `beforeResume`
  callback rebuilds that very history before any truncation, reserve allocation or sync. Recovery uses
  this callback instead of doing a separate read. A callback exception or cancellation closes the channel
  and leaves the original bytes intact. The existing exclusive-writer contract still applies.
- Progress uses bytes for decode (0–50%), sparse record counts for replay (50–99%), and reports 100%
  only after continuation and, for SAVE, the synced stop. Unknown records, completed/unstarted files,
  invalid histories and cancellation remain refused before mutation. The damaged suffix is truncated
  only after replay succeeds. No format, boot policy, retained timestamp or export/ack policy changes.
- The bounded sensor-log worker receives prompt-ready and actual screen-shown notes, accepted choices,
  journal filename/size, prompt wait, worker start/queue wait, completion/duration/saved status, cancellation,
  failures and confirmed Discard completion/deletion. Choice time, worker time and publication time can
  now be distinguished. Logging never waits for disk on the UI or recording thread.

## Evidence and limits

`MainActivityRecoveryTest` drives stop/wake cycles from the committed field diagnostic schedule and checks
one retained binding, no duplicate registration, screen visibility and cleanup. `RecordingServiceRecoveryTest`
checks real sensor-log writes and verified SAVE/export with retained identity/time; the existing reboot,
legacy marker, cancellation, failure, Discard and sticky recovery cases still apply. `JournalResumeTest`
checks the rebuild callback receives the validated history before mutation, failure/retry and cancellation
with a damaged tail unchanged. `RecoveryProgressTest` checks read/replay progress and cancellation in each
phase; the existing crash/power-loss and replay suites retain R2/R3/R6 coverage.

These tests remove repeated work and reproduce the binding defect; they do not measure Galaxy Watch
latency after boot. F3/F4 now collect tap-to-completion timing for that physical check. No new dependency.
