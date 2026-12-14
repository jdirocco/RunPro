# ADR 0045: Per-run raw runpod capture and on-demand raw IMU/runpod download

- Status: accepted
- Date: 2026-12-14

## Context

ADR 0012 stores 50 Hz watch IMU streams in per-run segment files (`files/imu/<runId>[.<n>].imu`),
apart from run journals so R1–R3 are untouched, and previously required `adb` to pull them off the
watch. For running analysis and external-sensor validation, the owner also wants per-run raw foot
sensor data (footpod RSC and Stryd RSC + Cycling Power) — including both decoded measurement fields
and raw BLE notification bytes — and wants to download each run's native raw IMU and runpod files
directly from the mobile companion app into `Download/RunPro`.

## Decision

- **Raw runpod stream (`:core:ble` `RunpodStream` / `RunpodCapture`)**:
  - `BleSensorLink` emits `BleRawNotification(time, sensor, sessionId, characteristic, rawBytes, parsed)`
    on an optional non-throwing `onRawNotification` callback while streaming.
  - `RunpodCapture` filters `SensorSlot.FOOT` sensors (`FOOTPOD`, `STRYD`), runs on its own
    single-threaded `HandlerThread` (`runpro-runpod`), and creates segment files lazily on the first
    foot-sensor notification while `RUNNING` (runs without a footpod create no files).
  - Segments are gzipped JSON Lines (`files/runpod/<runId>.runpod.jsonl.gz`, `<runId>.2.runpod.jsonl.gz`,
    ...) with a version-1 header line and one notification line per BLE packet containing timestamps,
    source/sensor metadata, characteristic UUID, lowercase `rawHex`, optional `parseError`, and full
    decoded `RawRsc` and `RawPower` fields.
  - Flushing happens every 1 s and on pause (`syncFlush = true`), and segments are closed cleanly at
    stop (`!active`). Low battery, free space below 100 MB, or I/O errors stop capture for that run
    only; old segments are LRU-pruned to 50 MB without deleting the active run (R4, R7, R8).
- **On-demand Data Layer transfer (`:core:sync` `RawDataProtocol` / `RawDataServer` / `RawDataClient`)**:
  - Rather than automatically pushing raw streams after every run or merging them into FIT sync, the
    phone pulls them on demand over Wearable `ChannelClient` on `/runpro/raw-data`.
  - Protocol (`RPRQ` request with `runId` and `RawDataKind` bitmask; `RPRS` response header + per-file
    header with `kind`, validated basename, size, SHA-256, and raw bytes; `RPRA` ack) verifies
    every byte and SHA-256 before committing to the phone sink.
  - Watch `RawDataProviderService` reads `files/imu` and `files/runpod` under a wake lock and never
    modifies or deletes watch files, journals, or FIT exports.
- **Phone download UI (`:mobile` `PhoneRawDataDownloader` / `RunHistoryActions`)**:
  - The run detail dialog adds **Download IMU** and **Download Runpod** buttons that pull the native
    `.imu` or `.runpod.jsonl.gz` segment files on the `runpro-raw-download` worker and publish them
    to `Download/RunPro/` via `MediaStore.Downloads` (`IS_PENDING = 1 -> 0`) with the run's
    timestamp/workout prefix (`PhoneRunFiles.rawExportName`), without adding storage permissions.

## Consequences

- FIT sync, `RecordingEngine`, run journals, crash recovery (R1–R3), and `RunPro`'s non-blocking
  recording path (R6) remain completely unchanged.
- Raw IMU and runpod files stay on the watch until pruned by their size caps, so the user can pull
  any retained run from the phone whenever the watch is nearby.
- Both native formats remain directly usable by `:tools:replay:imuReport` (`.imu`) and standard
  JSONL/gzip tooling (`.runpod.jsonl.gz`).
