# ADR 0048: Shared workout export foundation

- Status: accepted
- Date: 2027-01-02

## Context

Issue #317 implements ADR 0047's foundation. Strava already has tested token rotation, upload polling,
rate-limit handling and duplicate resolution; Health Connect uses versioned deterministic record IDs.
New platforms should reuse transport, upload state and phone controls while those behaviors survive.

## Decision

- `:core:sync`'s `export` package provides `HttpTransport` and `HttpUrlConnectionTransport`, extracted
  from Strava with the same form/multipart encoding, 15 s connect / 30 s read timeouts, disabled
  redirects and 1 MiB success/error response cap. Strava's old type names are source-compatible aliases.
  There are no new dependencies or Android imports in core.
- `UploadLedger` atomically replaces `files/<destination>/uploads.json`, forces the temporary file and
  syncs the directory. Locks are per normalized ledger path, shared across instances. Entries hold a
  SHA-256, PENDING/PROCESSING/UPLOADED/FAILED status, optional remote upload/activity identity, link and
  error. Both old numeric Strava identities and string identities are readable. `StravaUploadLedger`
  remains a compatibility facade; tokens and OAuth state keep their existing files and formats.
- `ExportDestination` exposes stable identity, configuration/auth readiness, automatic-upload policy,
  file status/link, pending batch and single-file upload/retry. All methods, including read-only
  configuration and status, belong on workers. Results distinguish completion (including duplicates),
  processing, failure, deferral and skipped automatic upload. Deferral stops that destination's batch.
- `LedgerExportDestination` is the reusable base for future HTTP destinations. It reads a detached FIT
  byte array, hashes exactly those bytes, persists processing IDs for resume, skips uploaded hashes,
  treats replacements as pending, isolates per-file I/O failures and never records a deferral as a
  failure. Providers implement readiness and `send`; a duplicate response returns `Complete` with the
  original activity identity/link. `AutoUploadPreferences` persists opt-in, default false, using the
  existing `preferences.json` format. No periodic retry scheduler is introduced.
- `StravaExportDestination` adapts existing OAuth/upload behavior to this contract and is used by phone
  manual and automatic uploads. `HealthConnectExportDestination` retains `exported.tsv` and versioned
  record identities. Existing Health Connect permissions remain its opt-in, with no new automatic
  upload switch. The built-in configuration/permission controls and localized messages are preserved.
- `ExportRegistry` in `:mobile` is the registration point for automatic dispatch and all four UI
  surfaces (services, run card status/actions, detail status/actions). Built-ins provide UI slots for
  their existing controls; other destinations use `RegisteredDestinationScreen` for configuration
  entry, opt-in, batch upload, single retry/check and remote links. A new platform needs only its core
  adapter, account/configuration entry if needed, and one registration, for example:

  ```kotlin
  ExportRegistration(
      id = "example",
      title = "Example",
      create = { context -> ExampleDestination(context.filesDir.toPath()) },
      configure = { host -> host.startActivity(exampleConfigurationIntent(host)) }
  )
  ```

  The registration owns a serial executor plus a mutex spanning suspensions, shared by its generic
  UI actions and automatic dispatch. Strava and Health Connect reuse their existing workers. Dispatch
  uses supervised sibling jobs; provider exceptions are caught independently, with only exception
  kinds logged. `FitReceiverService` dispatches only after durable inbox acknowledgement and closing
  the channel output. No export result can change that acknowledgement.
- `PhoneHistoryWorker` independently handles history scans, summaries, details, download/share and
  explicit phone-copy deletion. A slow upload cannot queue in front of history. An exporter racing an
  explicit deletion reports a read failure or finishes with its detached bytes; it never deletes a
  file itself. Remote ledgers retain identity history after local deletion.

## Reliability and evidence

R3: received FIT files are read-only to exporters. Ledger and adapter tests verify byte identity,
restart/resume, changed hashes and duplicate-free retries, including compatibility with legacy Strava
JSON and Health Connect TSV. No watch journal, verification or acknowledgement policy changes.

R6: HTTP/ledger operations remain off UI and recording threads. `RunsScreenTest` registers fake
platforms end to end (single retry, batch, opt-in automatic dispatch and card/detail activity links)
and holds one worker open while a second destination, history refresh and lap details work.
`ExportRegistryTest` exercises sibling failure/deferral isolation and serialization across suspensions.
Existing Strava, Health Connect and watch/replay suites remain in the full gate. No physical platform
or watch result is claimed; existing owner field scenarios remain applicable.
