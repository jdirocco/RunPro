# ADR 0038: Phone Companion App and Bidirectional Watch Config Sync

- Status: accepted (2026-12-12: implemented by #221, #222, #224, #225, #226; phone recording deferred by owner decision; 2027-01-02: phone-side analysis #45 dropped and multi-platform export added by ADR 0047)
- Date: 2026-12-09

## Context

RunPro's watch app (`:wear`) is a standalone running computer built around reliability invariants R1–R8
(ADR 0001). Today `:mobile` is a minimal utility with three separate surfaces:

- `FitReceiverService` and `DiagnosticsReceiverService` receiving FIT files (`files/runs/*.fit`) and
  diagnostics bundles (`Download/RunPro/*.zip`) over the Wearable `ChannelClient`.
- `StravaActivity` (launcher) for Strava OAuth, auto-upload, manual upload/retry, and Health Connect
  sync.
- `WorkoutShareActivity` (`ACTION_SEND` / `ACTION_VIEW`) for pushing `.txt`/`.fit` structured workouts
  to the watch over `DataClient` without an editor.

All watch configuration—user profile, HR/pace zones, alert bounds, auto-lap/auto-pause, countdown,
sensor priorities, display theme, IMU capture, and the 1–10 configurable data pages—currently lives
only in `:wear` preferences and must be edited on the small round watch display. Furthermore, the owner
needs a direct way to export individual FIT files from phone history and delete old runs or workouts
in bulk, plus a built-in workout editor replacing the external HTML prototype (`web/workout-editor/`, removed from the repository in #268).

At the same time, the owner wants RunPro's core philosophy preserved on both devices:

1. **Lightweight**: fast to use, minimal battery drain, zero idle background services, no unnecessary
   animations or visual bloat.
2. **Reliable**: never lose recorded runs or authored workouts.
3. **Sport-usable**: high-contrast, legible, uncomplicated UI, without adding complexity or risk to
   `:wear`.

Phone-side workout recording (M7) is intentionally deferred: `:mobile` should work cleanly as a
companion app today while keeping the domain and storage structure compatible if phone recording is
added later, without compromising `:wear` simplicity or reliability.

## Decision

- **Companion-only `:mobile` now, future-proof without touching `:wear` recording.**
  `:mobile` remains a lightweight companion app with no recording service, GPS tracking, or BLE GATT
  stack. Recorded watch runs continue to land in `files/runs/*.fit` via `FitInbox` /
  `FitReceiverService` (ADR 0010). If phone-side recording is introduced later, it can reuse
  `:core:recording`, `:core:journal`, and `:core:ble` and write into the exact same `files/runs/`
  store without altering `:wear`.

- **Shared pure Kotlin configuration models in `:core:model`.**
  Move `DataField` (`:core:recording`), `DataScreens` (`:wear`), and `ImuMode` (`:core:recording`)
  into `:core:model` (keeping typealiases where appropriate during migration if needed, or updating
  imports cleanly). `:mobile` depends on `:core:model` and `:core:sync` without pulling in
  `:core:recording`, `:core:journal`, or `:core:ble`.

- **Lightweight Compose Material 3 shell on `:mobile` (3 tabs).**
  Add Jetpack Compose Material 3 dependencies to `:mobile` only (`:wear` UI and dependencies stay
  untouched). Replace the fragmented activities with a single `MainActivity` hosting three top-level
  tabs, preserving the Strava OAuth callback (`runpro://<host>/oauth/callback`) and workout
  Share/Open-with intents (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`, `ACTION_VIEW`):
  - **Theme**: flat OLED dark default (`#000000`) with an optional high-contrast light mode, tabular
    numerals (`tnum`), generous touch targets, and no blurs, gradients, or continuous animations.
  - **Zero idle background work**: all Wear Data Layer reads/writes and file I/O run on demand on
    worker dispatchers; only existing Play services `WearableListenerService` entry points wake up
    when the watch transfers files or updates config.

- **Tab 1 — Runs (`Corse`): history, single FIT download/share, multi-select delete, exports.**
  - Displays runs from `files/runs/*.fit` using `FitRunSummaryCache` (newest-first, totals + lap
    table detail view).
  - **Single-run FIT export**: saves a single `.fit` to `Download/RunPro/<date>_<name>_<id>.fit` via
    `MediaStore.Downloads` (no storage permission required, following `DiagnosticsReceiverService`),
    and offers system Share via `FileProvider`.
  - **Multi-select delete**: allows selecting multiple local runs and deleting them after explicit
    confirmation (updating caches/ledgers cleanly without touching watch journals already acked).
  - Integrates Strava (connect, auto-upload, upload/retry, link to activity) and Health Connect
    (permission status, sync trigger/status).

- **Tab 2 — Workouts (`Allenamenti`): native text editor, durable library, multi-select delete.**
  - **Native text editor**: ports the capabilities of `web/workout-editor/` into `:mobile` on top of
    `WorkoutTextParser` (`:core:model`). Pure Kotlin syntax tokenizer and caret autocompletion engine
    live in `:core:model` and are verified on the JVM against `testdata/workouts/`. Provides real-time
    syntax highlighting, error-line highlighting, contextual caret completions (e.g., `Z2 ` →
    `HR`/`Pace`, `90-95%` → `% HR`/`% LTHR`/`% Pace`), quick-insert snippets (warm-up, repeats,
    cool-down), clickable error list, and live expanded step preview with targets resolved against
    the synced `UserProfile`.
  - **Durable local library**: edits save atomically (temp file + fsync + rename) in phone storage
    so authored workouts are never lost across app kills.
  - **Watch sync & multi-select delete**: pushes/updates workouts via `WorkoutSyncProtocol`
    (`/runpro/workouts/<key>`, ADR 0010 addendum), supports incoming Share/Open-with `.txt`/`.fit`
    imports into the library, and supports multi-select deletion with confirmation that removes
    selected workouts from both phone and watch (`DataClient` delete).

- **Tab 3 — Watch (`Orologio`): bidirectional configuration sync and data screens editor.**
  - **Protocol (`WatchConfigSyncProtocol` in `:core:sync`)**: exchanges a versioned canonical JSON
    snapshot (`WatchConfigSnapshot`, `schemaVersion = 1`, < 10 KB) over Wearable `DataClient` at path
    `/runpro/config/watch`.
  - **Snapshot contents**: `RunSettings` (units, `UserProfile`, `hrZoneMethod`, `alerts`, `autoPause`,
    `countdownSeconds`, `sourcePriorities`, `theme`, `keepScreenOn`, `debugTrace`, `runMode`),
    `autoLap` settings (`WorkoutSettings` auto-lap fields), `DataScreens` (1–10 pages of 1–5
    `DataField`s), and `ImuMode`. BLE device pairing/bonding (`BlePreferences`) remains watch-local.
  - **Bidirectional conflict resolution (Last-Write-Wins + Watch Bootstrap)**:
    - Each snapshot carries `updatedAtEpochMillis` and `origin` (`WATCH` or `PHONE`).
    - Updates apply only when incoming `updatedAtEpochMillis` is strictly newer than the last applied
      timestamp (unknown `schemaVersion` or malformed payloads are safely rejected).
    - **Bootstrap safety**: when `:mobile` is freshly installed with no local config timestamp, it
      waits to read the watch's published snapshot instead of pushing phone defaults, preventing a
      new phone install from ever overwriting watch settings.
  - **Watch-side UI & editors**:
    - Watch connection/sync status indicator.
    - Settings sections for Profile & live 5 HR/Pace zones preview, Run & Alerts (units, auto-lap,
      auto-pause, countdown, HR/pace limits, sensor/GPS alerts, cooldown), Sensor Priorities
      (external vs watch per metric), and Display/IMU/Debug.
    - Visual **Data Screens Editor**: manage 1–10 pages, preview grid layout, add/reorder/delete
      pages, and edit slots via a guided `scope -> metric -> statistic` picker.

## Reliability invariants (R1–R8)

- **R1 / R2 / R4 (Active run isolation)**: `:wear`'s `WatchConfigListenerService` persists incoming
  snapshots to watch preferences on a background worker and never mutates an active run. Running and
  recovering sessions continue to use the immutable `RunSettings`, `DataScreens` reading, and
  `ImuMode` snapshotted at `Start`.
- **R3 (Verified export & storage integrity)**: `FitReceiverService` / `FitInbox` semantics are
  unchanged. Deleting a run on the phone removes only the phone's local `.fit` copy after user
  confirmation; FIT download copies bytes without altering `files/runs/`.
- **R6 (Non-blocking threads)**: All Data Layer sync, FIT summary scanning, MediaStore writes, and
  atomic workout library writes run off the UI and recording threads.
- **R5 / R7 / R8**: Unchanged (`:wear` recording, BLE state machine, and low-resource handling are not
  altered).

## Consequences

- Editing data screens, zones, alerts, and structured workouts becomes fast and comfortable on the
  phone without adding a single UI screen or recording dependency to `:wear`.
- `:mobile` gains Jetpack Compose Material 3 (`:wear` continues using Wear Compose Material 3).
- `DataField`, `DataScreens`, and `ImuMode` become core domain types in `:core:model`, making them
  reusable across `:wear`, `:mobile`, and `:core:sync` without pulling `:core:recording` into the
  phone module.
- Phone-side run recording remains cleanly deferred: if needed later, `:mobile` already owns the
  canonical `RunSettings`, `DataScreens`, `StructuredWorkout`, and `files/runs/*.fit` ecosystem.

## Runs tab implementation (#222)

The existing Strava view is hosted inside the Compose shell with history first, followed by Strava and
Health Connect controls. Detail decodes FIT summary/lap messages on demand. Download uses a pending
MediaStore row and publishes only after the stream closes; failure removes the pending row. Share uses
an independent cache snapshot exposed only through a non-exported FileProvider with temporary read
access. Local deletion prunes summary cache entries on the next scan. Export ledgers retain remote
identity/hash history to recognize retransmissions and avoid duplicate Strava uploads / Health Connect
inserts; phone deletion never requests remote deletion. All file operations use worker dispatchers.

The XML view was replaced by Compose Material 3 in #295: run cards stay primary, Strava and Health Connect
controls moved to a *Services & Sync* bottom sheet, and each run can be uploaded or exported alone from its
card or detail sheet. Workers, ledgers and file rules above are unchanged.

## Workouts tab implementation (#226)

The library stores workout **text**, not model JSON: one `<id>.txt` per workout in `files/workouts`, saved
verbatim (also with errors, so drafts are never lost) by temp file + fsync + rename. Ids are slugs fixed at
creation, so renaming a workout updates the same watch item. What is sent is always the parse of the current
text. FIT imports and workouts sent before the library existed are converted to text by
`WorkoutTextWriter`; text cannot hold every FIT value exactly (paces round to whole seconds, an intensity
not implied by a cue or section becomes a cue keyword), and the editor shows the result before anything is
sent. Edits save after a short pause in typing, on Save, on leaving the editor and when the activity stops.
Multi-select delete asks for confirmation, deletes from the watch first (`DataClient` delete) and from the
phone only when that worked. The preview resolves targets with the profile synced from the watch (#224) and
says so when none has synced.
