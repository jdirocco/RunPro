# ADR 0023: Wear UI design system, dual theme and Compose previews

- Status: proposed (accepted when issue #130 is merged)
- Date: 2026-11-29

## Context

Issue #130 restyles the active-workout screens for extreme glanceability in motion, smooth 60 fps
rendering and dual Dark/Light support, while adopting a single theme across every Watch screen.
Previously every screen wrapped its content in stock Wear Material 3 `MaterialTheme {}` with no
RunPro colour palette, no tabular-figure numeric typography, no light sunlight option, and no
Compose previews.

## Decision

- **Single `RunProTheme` (`com.runpro.wear.theme`).** Replaces every bare `MaterialTheme {}` across
  `:wear` (`RunProScreen`, `SettingsScreen`, `DataScreenEditor`, `RunHistoryHost`,
  `DiagnosticsScreen`, `SensorScreen`). `RunProScaffold` paints an opaque edge-to-edge background
  (`#000000` in Dark, `#FFFFFF` in Light) so the dark window background never bleeds through in Light
  mode.
- **Explicit dual theme persisted with ADR 0017.** `DisplayTheme` (`DARK`, `LIGHT`) is added to
  `RunSettings` (`:core:model`) with default `DARK`. Wear OS is dark-first; Light is an explicit
  direct-sunlight setting in **Settings → Theme**, not system-following. The JSON property is
  additive with a `DARK` default so older journals and preferences decode unchanged.
- **Ambient/AOD stays strictly dark (#26).** `AmbientRunScreen` wraps itself in
  `RunProTheme(DisplayTheme.DARK)` and retains its pure black low-pixel layout regardless of the
  interactive theme choice.
- **Colour tokens and contrast budget (`RunProPalette.kt`).**
  - Dark (OLED default): `#000000` background, `#FFFFFF` primary values (21:1), `#B4BDC9` discreet
    labels (11.1:1), `#2E3540` 1 dp flat grid dividers, `#8CE63C` / `#000000` primary action,
    `#5CE072` positive, `#FFC233` warning, `#FF6B6B` danger, `#5AC8FA` info.
  - Light (direct sunlight): `#FFFFFF` background, `#0B0D10` primary values (19.5:1), `#47515E`
    discreet labels (8.1:1), `#C2C9D2` 1 dp flat grid dividers, `#0B5D27` / `#FFFFFF` primary action,
    `#0B5D27` positive, `#824600` warning, `#A8101A` danger, `#00529B` info.
  - Five distinct HR/pace zone colours (Z1 slate → Z2 blue → Z3 green → Z4 orange/amber → Z5 red)
    per theme, each >= 4.5:1 against its background and perceptually separated in both themes.
  - Primary values and key control surfaces meet WCAG AAA (>= 7:1); labels and semantic accents
    meet WCAG AA (>= 4.5:1). Enforced automatically in `RunProThemeTest`.
- **Typography (`RunProTypography.kt`).** Uses the system sans-serif family (`FontFamily.SansSerif`)
  with zero bundled font files (no extra APK size or license overhead). All display, numeral, title
  and metric styles set `fontFeatureSettings = "tnum"` (tabular figures) and `includeFontPadding =
  false` on display/metric styles so fast-updating digits (timer, pace, HR) never jitter horizontally.
- **Performance-first flat geometry and ergonomics (`RunProTokens.kt`).**
  - Flat 1 dp hairlines, solid opaque containers, crisp 2 dp / 5 dp semantic borders, lightweight
    single-path XML vector drawables (`ic_lap`, `ic_pause`, `ic_play`, `ic_stop`, `ic_alert`, plus
    theme-tinted `ic_strap` and `ic_wrist`). No blur, translucency layers, drop shadows or gradients.
  - `DataGrid` supports 1–6 fields cleanly (1–5 configurable in `DataScreens`, 6-field 3×2 layout
    supported and previewed) with non-intrusive 3 dp zone indicator bars under HR/pace fields only
    when zones are configured and live data exists.
  - Essential controls (Lap, Pause/Resume, Stop, Keep running, Stop and save) enforce >= 52 dp
    touch target height (`minTouchTarget`, above the 48 dp floor) with 10 dp separation
    (`controlGap`) for moving arms and sweaty fingers.
- **Preview dependencies (`:wear` only).** Adds `androidx.compose.ui:ui-tooling-preview` (compile
  annotations) and `debugImplementation(androidx.compose.ui:ui-tooling)` at the existing `compose`
  version (`1.12.1`) for Compose previews of 1–6 field layouts and critical states in both themes
  (`RunScreenPreviews.kt`). Zero release runtime or APK overhead.

## Consequences

- UI only: recording, journal, BLE, sync and export paths are untouched, so reliability invariants
  R1–R8 are unaffected.
- Physical readability in running motion and direct sunlight, plus 60 fps frame-rate profiling on
  the Galaxy Watch 5 Pro, remain owner verification items (*Run screen readability, themes and frame
  rate (#130)* in `docs/FIELD_TESTING.md`).
