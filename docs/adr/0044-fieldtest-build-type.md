# ADR 0044: A shrunk, non-debuggable fieldtest build for the watch

- Status: proposed (accepted when #274 is merged)
- Date: 2026-12-13

## Context

Code review 2026-12, finding F5 (`docs/CODE_REVIEW_2026-12.md`). `:wear` had no release-like build
type, so `./rp install` put the debuggable, unshrunk `wear-debug.apk` (54 MB) on the watch for every
field test. A debuggable app runs with ART optimisations reduced and keeps the whole of Compose, Play
services and the FIT SDK. Every frame and every sample costs more CPU than it will in the shipped app,
so field battery numbers (budget 8 %/h, measured 22–43 %/h) overstate the real cost and hide which
changes help. There is no Play release of `:wear` yet, and its release signing key does not exist.

## Decision

- **New build type `fieldtest` in `:wear`.** It starts from `release` (`initWith`): not debuggable, R8
  minification and resource shrinking with `proguard-android-optimize.txt` plus `wear/proguard-rules.pro`.
  It is signed with the **debug key** and keeps the same `applicationId`, so it replaces the debug build
  with `adb install -r` (data kept, no uninstall) and the debug build can replace it back.
  `versionNameSuffix = "-fieldtest"` tells the two apart in `dumpsys package`.
- **Keep rules** protect what a run writes or reads back (R1/R2): the documented kotlinx.serialization
  rules for `com.runpro.**` (journal protobuf, settings JSON, workouts, phone sync), kept explicitly even
  though the library ships them, and the whole Garmin FIT SDK, whose messages and profile tables are
  looked up by number. Enum `values()`/`valueOf` are kept by the default optimize rules. Health Services and
  Play services bring their own consumer rules. Class renaming is safe here: protobuf uses
  `@ProtoNumber`, and the serial names in descriptors are string constants written by the plugin.
- **`./rp install` installs `fieldtest` by default.** `--debug` installs the debuggable build, which is
  only needed when a test copies files with `adb ... run-as` (IMU streams, pushed workout fixtures).
  Sensor logs and debug traces reach the Mac through the diagnostics export with either build.
- **Tests stay on the debug variant.** The fieldtest variant compiles the same sources; its JVM unit tests
  are disabled so `./rp check` does not run every `:wear` test twice. The `release` build type stays as
  the default AGP one, unsigned, until a Play release needs it.

## Consequences

- The APK on the watch goes from 54 MB to about 5 MB, and the runtime is the optimised one, so field
  battery results describe the real app.
- `run-as` does not work on the fieldtest build. The install check in `./rp install` then cannot list
  `files/journals` and relies on the foreground `RecordingService` check alone. A retained journal is
  not at risk: `install -r` keeps app data, and the next launch recovers it as before (ADR 0043).
- R8 removes code that is not referenced. Anything that is later loaded by reflection or by name
  needs a keep rule. Each fieldtest change still needs the owner's smoke check on the watch: install,
  a short run, save, then export logs and confirm the FIT on the phone.
- Field tests that need `run-as` run on the debug build and their battery numbers are not compared
  with fieldtest runs.
