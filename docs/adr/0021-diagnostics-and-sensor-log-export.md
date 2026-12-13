# ADR 0021: Diagnostics screen and sensor log export

- Status: proposed (accepted when issue #20 is merged)
- Date: 2026-11-29

## Context

Issue #20: a live view of every source (state, last sample age, RSSI, reconnect count), a rolling sensor
log on disk, the "Record debug trace" setting producing a replay trace of the run, and an export of logs
and trace to the phone. Done when a field run produces a trace that `:tools:replay` can play back.

Before this, BLE transitions only went to logcat (`RunProBle`), the debug trace of ADR 0017 could only be
copied with `adb exec-out run-as`, and nothing showed the state of a link on the watch. Field reports
need these files without a computer attached to the watch.

## Decision

- **Observing only.** Nothing added here is an input of the engine or a recording command. Every hook is
  non-blocking on the thread that calls it (R6) and swallows its own failures, so a broken log, a full
  disk or a failed export never changes the run (R4) or the journal (R3).
- **Live view (`SensorDiagnostics`, `:core:ble`).** Thread-safe counters per `SourceId` updated from the
  sensor listeners (newest sample time, count, last `SensorEvent`, GPS fix) and the BLE link statuses.
  `snapshot(now)` lists paired sensors first, then the other sources by first appearance; a source with no
  sample for 5 s (the BLE stall watchdog) is *silent*. `RecordingService` publishes a snapshot every second
  on its ticker as `LocalBinder.diagnostics`, and resets it when a new run prepares.
- **Link status (`BleSensorLink.status()`).** State, RSSI of the current connection, drops (a streaming
  link closed) and reconnects (streaming again after a drop). A stop is not a drop. RSSI is read with
  `BluetoothGatt.readRemoteRssi` every 5 s while the diagnostics or sensors screen collects the live
  view and every 60 s otherwise (#273: the value is only shown there), only while `STREAMING` (never next to a resubscription's CCCD
  writes), through `GattDevicePort.readRssi` (default `false`, so other ports are unaffected). A
  refused or throwing read is ignored; the RSSI is cleared when the link drops or stops. `WatchBle` passes
  statuses and log lines to a `BleObserver` after each GATT callback and tick.
- **Rolling sensor log (`SensorLog`, `:core:ble`; `WatchSensorLog`, `:wear`).** Text lines
  `<UTC wall clock> +<monotonic s> <message>` in `files/sensor-log/sensor-<n>.log`: every BLE transition
  and adapter note, every `SensorEvent`, phase changes and active-source hand-overs. A new file per
  process and every 256 KiB, the newest 8 kept (2 MiB at most). Lines are flushed (not synced) on a
  bounded `runpro-sensor-log` thread (queue of 512); a full queue drops lines and logs how many, an I/O
  error disables the log for the process.
- **Debug trace.** Unchanged from ADR 0017 (`DebugTrace`, plain JSONL in `files/traces`). It is the ADR
  0004 format, so `TraceReader` reads it as is. New `:tools:replay` task `traceReport` plays traces back
  through `Replayer` and summarises them; `--gzip` writes the `.jsonl.gz` form for `testdata/traces/`.
  `:wear` gains a test-only dependency on `:tools:replay` so `DebugTraceTest` proves the playback.
- **Export (`:core:sync` `DiagnosticsBundle`, `DiagnosticsUpload`, `DiagnosticsInbox`).** **Settings →
  Diagnostics → Export logs** (only outside a run) zips a `diagnostics.txt` summary (app, watch, paired
  sensors, live view), the sensor log and the traces into the watch cache, sends it on its own Data Layer
  channel path `/runpro/diagnostics` and deletes the zip. Wire format like ADR 0010: offer `RPD1`
  (version, file name, size, SHA-256, bytes), ack `RPE1` (stored, name, SHA-256, location or reason). The
  file name must be a plain `*.zip` name, so the phone cannot be made to write elsewhere. The phone
  (`DiagnosticsReceiverService`) streams into a pending MediaStore download and publishes it as
  `Download/RunPro/<name>` only when size and SHA-256 match; otherwise it is deleted. Exports are not
  retried: the screen shows the result and the owner taps again. Journals, FIT files and IMU streams are
  never part of the bundle and never touched.
- **Screen.** `DiagnosticsScreen` is reachable from Settings and, read-only, from the warm-up and the run
  screen (a quiet button under the controls), so a strap problem can be seen mid-run.

## Consequences

- A field report carries the sensor log and trace from the phone's downloads; the triage skill replays the
  trace with `traceReport` and commits it gzip-compressed.
- RSSI reads add one link-layer request per streaming sensor every 5 s while a screen shows the links,
  every 60 s otherwise (#273); R8 timing is unchanged: no GATT
  operation is queued or delayed by it, and the existing reconnect tests (`BleReconnectStateMachineTest`,
  `BleSensorLinkTest`) pass unchanged.
- The sensor log holds device addresses and timing, the traces hold location: both stay on the watch until
  the owner exports them to their own phone.
- Physical behaviour (RSSI values on the Galaxy Watch 5 Pro, MediaStore on the owner's phone, Data Layer
  transfer time of a 20 MB trace) is unverified until the field test (#22).

## Evidence

`SensorLogTest`, `SensorDiagnosticsTest`, `BleSensorLinkTest` (RSSI, drops/reconnects), `DiagnosticsTransferTest`,
`TraceReportTest`, `DebugTraceTest` (playback), `WatchSensorLogTest`, `WatchBleTest` (observer, RSSI),
`DiagnosticsExportTest`, `DiagnosticsScreenTest`, `RecordingServiceBleTest` (live view and log during a run
with a dropout that keeps recording).
