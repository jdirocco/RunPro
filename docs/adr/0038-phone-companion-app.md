# ADR 0038: Lightweight phone companion shell and shared configuration

- Status: proposed (accepted when issue #221 is merged)
- Date: 2026-12-09

## Context

Issue #221 specifies a lightweight phone companion with Runs, Workouts and Watch tabs. The existing
Strava and workout-share activities fragment the launcher experience. Display fields, page layouts and
IMU selection must be available to the phone without importing the watch or recording engine.
This ADR records the decisions specified in #221; the ADR linked by that issue was absent when work began.

## Decision

- Move `DataField`, `FieldScope`, `FieldKind`, `FieldStatistic`, `DataScreens` and `ImuMode` into
  `:core:model`, with kotlinx.serialization JSON support. Preserve enum names, page/field limits, the
  three default data pages and accelerometer-only IMU default. Keep Android preferences in `:wear`;
  its existing semicolon/comma page storage and enum-name IMU storage do not change.
- Add the Compose compiler plugin, Activity Compose, Foundation and phone Material 3 1.5.0 to `:mobile`.
  Material 3 uses its own version rather than the Compose UI version. Watch dependencies stay unchanged.
- Use one exported, single-task `MainActivity` for the launcher, configured Strava OAuth callback and
  existing workout Share / Open-with MIME types. Exact OAuth scheme/host/path routing takes precedence
  over workout ACTION_VIEW handling. Consume OAuth only on fresh launch or a new intent, never again
  on recreation. Retain the selected tab and incoming workout intent across recreation.
- Host the existing Android View Strava and workout flows inside Compose `AndroidView` containers,
  with lifecycle-owned controllers. Preserve their worker dispatchers, explicit Send/Upload controls,
  stored tokens, upload ledger, sent library and permission grants. Future Runs and Workouts issues can
  replace these containers independently. Watch initially explains where configuration is available.
- Provide English/Italian tab labels (Runs/Corse, Workouts/Allenamenti, Watch/Orologio), accessible tab
  selection and at least 56 dp tab targets. Use flat, opaque OLED black by default, optional explicit
  white high-contrast mode, `tnum` typography, no blur, gradients or continuous animations. Store the
  phone theme independently of watch settings. Add no idle services or polling loops.

## Consequences

The phone can share configuration schemas with the watch through `:core:model`; Android settings and
numeric field evaluation remain adapters and recording logic respectively. No journal schema, source
policy, BLE transport, export or retention behavior changes (R1–R8). JVM model tests cover serialization,
bounds and defaults; existing watch tests cover preference compatibility, field evaluation and IMU
capture. Phone Robolectric tests cover intent filters, OAuth, workout parse/send/delete, tab navigation
and recreation. Physical watch behavior and future configuration sync are outside #221.
