# ADR 0041: Post-run export lock handoffs

- Status: proposed (accepted when issue #243 is merged)
- Date: 2026-12-11

## Context

The 50m41s run in #243 took 5m39s from Save to phone delivery. The sync worker waited 144.713 s
for `WatchStorage.lock`, held by GPS calibration analysis. History also read and rebuilt entire
journals under that lock on every refresh. After the summary service exited, export had no CPU
wake lock of its own. This is the inverse of the contention fixed in #172.

## Decision

- Calibration opens a journal descriptor and captures its file stamp under the storage lock, copies
  it to a temporary cache file outside the lock, then requests sync immediately. GPS analysis reads
  that detached copy without the lock. Advice is calculated against current preferences and committed
  only if the original journal still has the same size, modification time and file key. A deletion,
  acknowledgement or post-run calibration meanwhile discards the optional advice. Normal/error exits
  remove the copy; it is disposable cache data, never an outbox journal.
- History serializes its own listings, independently of the storage lock. Journal reads, engine replays
  and FIT summary decodes run outside the storage lock. Per-file summaries are reused by size,
  modification time and file key; removed files are pruned. Open runs still stay out of history.
  A short handoff rechecks the journal stamp and derives current sync/failure state. A concurrent ack
  is reflected by the subsequent export scan rather than publishing the old pending summary.
- `FitExporter` hands its latest successfully verified `RunState` to history through a single-entry
  disposable cache keyed by journal path, file stamp and `EngineConfig`. It retains totals/laps/events,
  never the sample list or decoded journal. Reads never take the export monitor. This avoids another
  journal read/replay when export has already rebuilt the same run. A cold cache simply rebuilds;
  the cache is never evidence for verification or journal deletion.
- Each phone sync pass holds a partial CPU wake lock, released in `finally` and bounded to ten minutes.
  Retries hold no wake lock while waiting. This covers immediate work after screen/service teardown;
  it does not promise survival of process death or bypass platform Doze restrictions. The existing
  battery-optimization exemption setup and durable outbox/retry policy still apply.

No dependency, journal format, FIT format, ack/deletion protocol or recording policy changes.

## Evidence

- `WatchCalibrationAdviceTest` loads the reported diagnostic schedule, builds a synthetic 50m41s
  journal and stalls analysis with latches while a separate outbox pass exports the run. Sync was
  requested before analysis; deleted originals discard advice and temporary copies are cleaned.
- `RunHistoryStoreTest` stalls the journal read while sync exports, verifies, acknowledges and deletes
  the journal, then checks History reports SYNCED. Tests cover stamp invalidation, pruning and export
  summary reuse without a journal read.
- `ExportVerificationTest` checks summary identity against the rebuilt journal and rejects other paths,
  changed stamps, missing files and different engine configs. Existing R3 export/ack tests remain the
  authority for file retention and verification.
- `SyncWakeLockTest` checks acquisition, success/failure release and timeout. These are JVM/Robolectric
  guarantees; no physical watch latency improvement is claimed.
