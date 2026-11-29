# ADR 0022: Sensor pairing management and per-metric source priorities

- Status: proposed (accepted when issue #18 is merged)
- Date: 2026-11-29

## Context

Issue #18 completes the watch sensor management flow started in ADR 0018 (#17) and ADR 0013 (#19):
scanning and adding sensors filtered by service UUID, renaming and removing them, showing battery
level and signal strength (RSSI), configuring per-metric source priorities (heart rate, cadence,
distance, speed/pace), and warning when a sensor appears connected to another device.

Before this change, `SensorActivity` could only pair or forget a strap/foot sensor, `BleScan`
discarded RSSI and connectability, `BleSensorLink` never read the optional Battery Level
characteristic (`0x2A19`), and `RecordingService` always ran with ADR 0013's fixed external-first
default `SourcePolicy`.

## Decision

- **Per-metric source priorities in `RunSettings` (`:core:model`, `:core:recording`).**
  `SourcePriorities` holds a `SourcePreference` (`EXTERNAL_FIRST` or `WATCH_FIRST`) for each
  competing metric: `heartRate`, `cadence`, `distance`, and `speed`. Defaults are `EXTERNAL_FIRST`,
  preserving ADR 0013 and old journal JSON decoding without a format version bump.
  - `SourcePolicy.withPriorities` maps `WATCH_FIRST` to `watch:health-services` (and
    `watch:fused-location` next for distance/speed) ahead of BLE sensors, while leaving any explicit
    `MetricSourcePolicy.priorities` and stale timeouts untouched. Automatic fallback to the other
    source still applies on staleness or dropout (R4), and every switch is still recorded (R5).
  - `RecordingStateMachine` applies `SourcePriorities` via `ConfigureWorkout` (only in `IDLE` and
    `PREPARING`), snapshots them into `JournalRecord.RunStarted` on `Start`, and rejects changes
    mid-run. `JournalRecovery.restore(..., RESUME_SAME_BOOT)` replays `ConfigureWorkout` before
    `Start`, preserving the run's priorities across crashes (R2).
- **Sensor renaming (`:core:ble`, `:wear`).**
  `PairedSensors.rename` updates a paired sensor's display name (trimmed, single-line, capped at 32
  characters; blank clears to fall back to address) without touching its address, stable
  `ble:<address>` `SourceId` (R5) or companion association id. `RenameSensorScreen` offers direct
  text/voice input (`BasicTextField`), one-tap presets by sensor kind, reset, save and cancel.
- **Battery level and signal strength (`:core:ble`, `:wear`).**
  - `BleScan` emits `ScannedSensor(sensor, rssi, connectable)` and updates RSSI/name live during the
    15 s scan; `signalStrength(rssi)` buckets dBm into `STRONG`/`GOOD`/`FAIR`/`WEAK`.
  - `GattDevicePort.readBattery(sessionId)` (optional, default `false`) reads `0x2A19` once
    `BleSensorLink` enters `STREAMING` (after all required CCCD writes finish) and refreshes every
    5 min while streaming, catching all errors so missing Battery Services or throws never affect
    streaming or R8 timing. `BleLinkStatus.batteryPercent` and `SourceDiagnostic.batteryPercent`
    surface it on both the Sensors and Diagnostics screens.
  - Outside a run, `SensorActivity` offers an on-demand `BleSensorProbe` that opens a single
    `TRANSPORT_LE` GATT connection with a 6 s timeout, serializes `discoverServices` →
    `readCharacteristic(0x2A19)` → `readRemoteRssi`, and always calls `disconnect()` + `close()` on
    completion, timeout or `onStop`. During an active run, `SensorActivity` binds to
    `RecordingService` and displays live battery/RSSI from `LocalBinder.diagnostics` instead of
    competing with `WatchBle`.
- **Conflict warnings (`:core:ble`, `:wear`).**
  `assessSensorWarning` evaluates signals that a single-connection BLE sensor may be held elsewhere:
  1. `CONNECTED_TO_OTHER_APP`: `BluetoothManager.getConnectedDevices(GATT)` lists the sensor while
     RunPro is not streaming it (e.g. Samsung Health or Gear Tracker on the watch). `BleSensorProbe`
     reports this immediately without competing for the link.
  2. `NOT_CONNECTABLE`: a scan advertisement reports `isConnectable == false`.
  3. `UNREACHABLE`: an on-demand probe times out or disconnects without connecting (sensor asleep or
     connected to a phone).
  4. `BONDED_IN_SYSTEM`: watch Bluetooth settings holds a bond (`BOND_BONDED`), which can interfere
     via another app or stale keys (#117).
- No new Gradle dependencies.

## Evidence and limits

- `:core:model`: `SourcePrioritiesTest` (defaults, updates, JSON round-trip, legacy JSON decoding).
- `:core:recording`: `SourcePrioritiesRecordingTest` (watch-first HR fallback/return, GPS-first
  distance with footpod cadence and fused backup, active-run immutability, same-boot journal
  recovery preserving priorities — R2, R4, R5).
- `:core:ble`: `PairedSensorsTest` (rename normalization and persistence), `SensorInspectionTest`
  (RSSI buckets and warning precedence), `BleSensorLinkTest` (optional battery read, notification,
  error isolation, drop reset — R4, R8), `SensorDiagnosticsTest` (battery propagation).
- `:wear`: `AndroidGattPortTest` (API 30/34 `readBattery`), `BleSensorProbeTest` (battery/RSSI
  read, timeout warning, clean close), `SensorScreenTest` and `SensorActivityTest` (rename,
  battery/signal display, conflict warnings, source priorities persistence),
  `RecordingServiceBleTest` (live battery in diagnostics and saved priorities reaching the engine).
- Physical watch battery/RSSI reads, real `getConnectedDevices(GATT)` conflict detection against
  Samsung Health/phone, and watch keyboard renaming remain owner checks in `docs/FIELD_TESTING.md`.
