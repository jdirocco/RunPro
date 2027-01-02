# ADR 0047: Recording-first scope and multi-platform workout export

- Status: accepted (2027-01-02, owner decision)
- Date: 2027-01-02

## Context

Earlier plans included in-app post-run analysis and wrist-IMU running dynamics estimation:

- Milestone **M5 Running analysis** planned pure Kotlin IMU running dynamics estimators (#34, waiting on
  reference runs in #91) and watch/phone post-run analysis screens (#35).
- Milestone **M7 Phone companion** planned phone-side run analysis, overlaid run comparisons, and weekly
  trends (#45) on top of the watch runs synced to `files/runs/*.fit`.

The owner decided that RunPro should focus strictly on what it does best: reliable workout recording,
live in-run visibility on the watch, watch and structured-workout configuration from the phone, and
exporting verified FIT files to external platforms. Post-run workout analysis belongs in specialized
third-party platforms such as Strava, TrainingPeaks, Intervals.icu, and Runalyze, as well as Health
Connect.

## Decision

1. **Drop post-run analysis and IMU dynamics estimation.**
   - Retire milestone **M5 Running analysis**.
   - Close issues #34, #35, #91, and #45 as not planned.
   - Re-home #125 (Stryd extra metrics from proprietary BLE characteristics) to **M2 BLE sensors**,
     because reading live sensor metrics and writing them to FIT is a recording capability rather than
     post-run analysis.
   - Keep the existing optional raw IMU capture (`ImuCapture`, ADR 0012) and on-demand raw transfer
     (`RawDataProtocol`, ADR 0045) intact as diagnostic/raw-data tools, without building dynamics
     estimators or analysis UI on top of them.

2. **Introduce a pluggable multi-platform workout export architecture (`:core:sync` and `:mobile`).**
   - Keep `files/runs/*.fit` on the phone as the single immutable source of truth for recorded watch
     runs (R3).
   - Extract a shared HTTP transport (from `StravaHttpTransport`), a reusable atomic SHA-256 upload
     ledger, and an `ExportDestination` abstraction in `:core:sync`.
   - Generalize `:mobile`'s *Services & Sync* sheet (`ServicesSheet`), run cards and detail sheet
     (`RunsTabScreen`, `RunDetailSheet`, `RunSyncComponents`), and `FitReceiverService` auto-upload
     dispatch so multiple export destinations share one uniform pattern: per-destination auth or
     configuration, opt-in auto-upload after `FitInbox` acknowledgement, batch upload of pending runs,
     single-run upload/retry, remote activity links, and isolated worker threads and failure handling.
   - Preserve existing Strava (ADR 0015) and Health Connect (ADR 0014) ledgers and behavior without
     breaking compatibility or duplicating uploads.

3. **Target export platforms (alongside FIT download/share, Strava, and Health Connect).**
   - **Intervals.icu**: REST FIT upload (`POST /api/v1/athlete/{id}/activities`), starting with athlete
     ID and personal API key (HTTP Basic `API_KEY:<key>`); OAuth2 can be added later if needed. This
     aligns naturally with RunPro's existing Intervals.icu-compatible workout syntax
     (`docs/WORKOUT_SYNTAX.md`).
   - **Runalyze**: Personal API FIT upload (`POST /api/v1/activities/uploads`) authenticated with a
     personal API token stored in app-private storage.
   - **TrainingPeaks**: Partner API using OAuth2 authorization, token refresh/rotation, and FIT upload.
     Implementation is blocked pending TrainingPeaks Partner API approval and credentials from the
     owner. For private owner builds, credentials will be read from git-ignored `local.properties`
     (mirroring ADR 0015); any public Play distribution requires backend token exchange.

## Reliability invariants (R1–R8)

- Watch recording, journal durability, FIT verification, and Data Layer acknowledgement are untouched
  (R1, R2, R4, R5, R7, R8 unchanged).
- **R3**: `files/runs/*.fit` is read-only for every exporter. Each destination keeps its own atomic
  ledger under `files/<destination>/` and never modifies or deletes FIT files.
- **R6**: All HTTP requests, credential handling, and ledger I/O run off the UI and recording threads;
  a failure or rate limit on one destination never blocks another destination or the run list.

## Consequences

- Both `:wear` and `:mobile` stay leaner and focused on recording reliability, live feedback, workout
  management, and reliable export.
- Adding a new export destination later becomes a self-contained `:core:sync` adapter plus minimal
  registration in `:mobile`, reusing the shared HTTP transport, ledger, and sync UI.
- Users get one-stop push from recorded watch runs to Strava, Health Connect, Intervals.icu, Runalyze,
  and (once Partner API access is granted) TrainingPeaks.
