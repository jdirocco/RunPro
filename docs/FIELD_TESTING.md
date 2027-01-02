# Field testing on the Galaxy Watch 5 Pro

Agents cannot run on the watch. Field tests are done by the owner; the results come back as GitHub issues
(`field-report` template) so agents can turn them into traces and tests.

## Before a test run

Watch setup step by step (in Italian, for the owner): `docs/it/CONFIGURAZIONE_OROLOGIO.md`.

1. Install the build from the PR (`./rp install` with the watch on Wi-Fi ADB; see [WATCH_SETUP.md](WATCH_SETUP.md)) or from Play internal testing.
   `./rp install` puts the optimised **fieldtest** build on the watch (ADR 0044); battery and smoothness
   results only count on it. Use `./rp install --debug` only for the steps below that need `run-as`.
2. Check: RunPro not in "Sleeping apps", background activity allowed, Location on. If running with
   Always On Display off, set **Settings → Display → Show last app → Within 1 hour** (or enable
   **Settings → Display → Always On Display**) so One UI Watch does not return to the watch face 20 s
   after screen-off (#175; recording continues either way and the Ongoing Activity chip reopens RunPro).
3. Make sure the strap is **not** connected to the phone, Samsung Health or Gear Tracker at the same time,
   and do not pair it in the watch's Bluetooth settings (forget it there if it is listed). Pair it once in
   RunPro (**Sensors → Pair HR strap**, #17): wear the strap, the screen lists what RunPro's own scan finds
   (Wear OS refuses the system chooser to third-party apps, #115). If the watch still holds an old bond
   the strap has forgotten, RunPro removes it on the first failed connection (`removed the stale bond` in
   the log, #117). The link state is on **Settings → Diagnostics** (also from the warm-up and run
   screens); the connection log is in the exported sensor log, and live in `adb logcat -s RunProBle`.
4. In warm-up (**Get ready**) wait for the strap icon below "Heart rate" before **Start**: "HR strap:
   connecting" means the strap is not the heart rate source yet (#123). "Heart rate: ready" alone is the
   wrist sensor.
5. Enable "Record debug trace" in RunPro settings.

## Standard scenarios

| Id | Scenario | What to check | Status |
|---|---|---|---|
| F1 | 30 min easy run, strap + GPS | No HR gaps > 10 s, distance vs known route | Passed (#14, closed 2026-12-31) |
| F2 | Strap dropout: take the strap off for 60 s mid-run, put it back | Switch to wrist HR, return to strap < 10 s | Pending re-check (#22) |
| F3 | Force stop the app during a run (Settings → Apps → Force stop), reopen | Fixed **Resume run** / **Save and finish** / **Discard** prompt (2-step discard confirmation); **Cancel** interrupts an in-progress restore without losing the journal; **Resume run** retains run and ≤ 5 s lost; **Save and finish** appears in History and queues sync | Passed 2026-12-31 (#14; 2× force-stop + same-boot resume) |
| F4 | Reboot the watch during a run | Immediate **Save and finish** / **Discard** prompt (never **Resume run**) without ambient closing the app; **Save and finish** closes at last retained time (visible in History, queued for sync) and **Discard** removes it and returns to Home | Passed 2026-12-31 (#14; reboot + Save and finish) |
| F5 | 2–3 h long run | Battery %/h (summary and sensor log, #26), no drops, file exported | Pending (#22; 3 h run) |
| F6 | Track or treadmill with footpod | Footpod distance vs GPS vs real | Partial — pending streaming footpod re-check (#22) |
| F18 | Silent or absent paired sensors (#242/#259): 20 min run with AOD, first with a paired footpod in range but off the shoe; repeat with a paired strap/footpod not worn and out of range | No sensor lost/back alerts for a sensor that never sends data; after three silent sessions or consecutive CONNECT timeouts, log shows 15/30/60 s retries with the cause. Compare battery %/h with F1. Then wear/wake the sensor and bring it into range: allow up to 60 s plus setup for its first data. After it streams, take it out of range for several minutes and return it: retries stay at 1/2/4/8 s and data returns in < 10 s (R8), with recording uninterrupted throughout (R4) | Partial — first half (silent/out-of-range backoff) passed 2026-12-27/29/31 (#22); second half pending streaming footpod |
| F14 | Run with a Stryd (#21, see below) | Power on the data screen and in the FIT; RunPro distance within 1 % of the Stryd app | Waiting for Stryd |
| F7 | Run with the phone left at home | Watch-only GPS, sync later | Pending |
| F9 | Auto-lap and structured workouts | Correct lap summaries, countdowns and haptics with screen on/off; pauses freeze targets (see below) | Passed 2026-12-14 (#155) |
| F8 | Phone sync: phone app installed, several runs with the phone out of range for some of them, then in range | Every run in the phone's `files/runs` once, journals gone from the watch (see below) | In progress — 14/20 delivered (#75); phone-out-of-range runs & final count pending |
| F10 | IMU capture and battery cost (see below) | 50 Hz without gaps, battery %/h with IMU off, accelerometer, accelerometer + gyroscope | In progress — 3/10 ref runs, 0/3 standalone battery runs (#91) |
| F11 | Low-resource warnings and automatic saving (see below) | Initial battery, running/paused warnings, saved automatic stop and exercise shutdown | Low-battery passed 2027-01-02 (#71); storage exhaustion emulator-only |
| F12 | Screen off (#108): 10 min walk or run with watch GPS and wrist HR only, wrist down so the screen stays off for at least 3 min at a time | Continuous track, distance, HR and cadence in the FIT and on Strava, including the screen-off stretches | Passed (#14) |
| F13 | Fused location near buildings (#96, see below) | GPS ready during warm-up where Health Services stays acquiring; no distance while standing; switch events; battery %/h | Pending |
| F15 | Treadmill run in indoor mode (#218, see below) | No GPS, treadmill exercise type, distance vs treadmill display, FIT `treadmill`, Strava trainer, Health Connect treadmill | Partial — 4 treadmill runs passed (#14/#75); step 4 (streaming footpod) & screenshots pending |
| F16 | Indoor calibration (#219, see below) | Calibrate & save corrects the run and the next runs; manual factors in Settings and Sensors | Partial — `Calibrate & save` confirmed 2026-12-29 (#219); full multi-speed & footpod check pending |
| F17 | GPS calibration suggestion (#220, see below) | An open-sky outdoor run suggests the footpod/Stryd factor; an indoor run suggests the watch's; nothing changes until applied | Pending |
| F9 | Start a workout in Gear Tracker (or another Health Services app), then a RunPro run; during it start a workout in the other app again | RunPro takes over at its start; when the other app takes over, the run keeps recording (timer, strap) without wrist HR and GPS, and the log shows it | Passed (owner-confirmed with Samsung Health in parallel) |

## Crash and force-stop recovery (F3/F4, #199, #256)

1. Record for a few minutes, note distance/time/run id, force-stop RunPro and reopen it without rebooting.
   Check the fixed **Interrupted run** screen shows **Resume run**, **Save and finish**, and **Discard**, with no
   scrolling or fresh run replacing it. After choosing **Resume run** or **Save and finish** on a long run
   (≥ 50 min), note whether the progress ring moves, the "about N min left" estimate against the real restore
   time, and that the restore is not slower than before (#250). Also check tapping **Cancel** (`Interrompi`)
   during restore: it must return to the choice screen with the journal intact, and tapping **Discard** (with the
   second confirmation) must delete the unfinished journal and return to Home ready for a new run. Resume must
   keep the original run id, distance and settings; a paused run stays paused. If Health Services kept RunPro's
   exercise, it is adopted. Complete the run and verify one start/stop in the journal and one FIT/History entry.
2. Repeat, choosing **Save and finish**. The stop must be at the latest retained timestamp rather than
   the reopen time. With the phone out of range, History must still show the run and its journal must
   remain; bring the phone back and verify the existing F8 sync/ack flow.
3. For F4 (#256), reboot during a run and launch RunPro. It must immediately show **Interrupted run** with
   **Save and finish** and **Discard** (never **Resume run** across boots), and ambient must not close the
   screen back to the watch face while waiting for the choice. Choose **Save and finish**, then check History
   and subsequent phone sync; reboot downtime must not be added to the run. Repeat and choose **Discard**
   (confirmed) to verify the unfinished journal is deleted and a new run can start immediately. Journals from
   builds without a boot marker also offer **Save and finish** / **Discard** on cold launch (while sticky
   background restarts with an unknown boot still auto-save).
   For #258, use a short (4–5 min) run immediately after boot. Let the screen go off/on several times
   while the choice is pending: the sensor log should show one service lifetime, a `recovery prompt`
   and `recovery screen shown`, then `recovery choice=SAVE`, `recovery restore started` and
   `recovery restore completed` with the same journal, bytes, `wait_ms`, `queue_ms`, `duration_ms`,
   `total_ms` and `journal_saved=true`. Record tap-to-summary latency (expected a few seconds), separating
   user wait from execution. Repeat with confirmed Discard and check `recovery choice=DISCARD` and
   `recovery discard completed ... deleted=true`; Cancel or failed recovery must retain the journal.
4. Separately exercise system process death (without force-stop) during a run. A `START_STICKY` restart
   in the same boot must resume automatically without a new start tap, using only the foreground types
   allowed from the background. Inspect `RecordingService` / `RunRecovery` and sensor logs for errors.
5. After a long run (#202, #212), Stop it with the phone out of range, then let the screen go off and on
   several times over a few minutes. Every wake must show Home with Start usable, never **Interrupted
   run**; at most a short **Checking saved runs…** without a title. The sensor log must not show a
   `RunRecovery` unreadable journal.

Status (2026-12-31, #14 closed): F3 (two force-stops with same-boot resume) and F4 (mid-run reboot with **Save and finish**, no **Resume** offered across boots, single service lifetime, #256/#258 timing logs, #20 exit log) passed on Galaxy Watch 5 Pro (`0.1.0-fieldtest`). Still unexercised on device: confirmed **Discard**, **Cancel** mid-restore, and `START_STICKY` system process death. The committed #199 trace remains a synthetic reconstruction.

## Auto-lap and interval check (F9)

When the sensor adapter delivers distance, open **Workouts** and leave **Auto lap: 1000 m** (under
*Options of every run*), then start with **Free run** and cross a kilometre. Check one vibration pattern
and a five-second lap summary with distance/time; a manual lap must not reset the next kilometre target.
Repeat with auto-lap off.

Structured workouts (#153, #154). Neither app has an editor. With both apps installed (same debug or
release signing key, see F8), share a workout text (from the HTML editor, notes, or intervals.icu) or a
`.fit` workout file to **Send workout to RunPro** on the phone (or open a `.fit` / `.txt` file with
RunPro): check that valid workouts show their expanded step list with no text editor and one **Send to
watch** button, while invalid text shows line-numbered errors and disables sending. Tap **Send to watch**
(also try with the watch temporarily out of Bluetooth range, then back in range): the workout must appear
in **Workouts** on the watch at the next sync. From the phone's **Workouts on watch** list, tap **Delete
from watch** and confirm it disappears from the watch library. You can also push fixture JSON files
directly with adb (useful for testing broken JSON skipped files; the fixtures' ids are their file names,
except `cues-cadence-intensity.json`, whose id is `ripetute-in-salita`; `run-as` needs the debug build,
`./rp install --debug`):

```bash
adb push testdata/workouts/threshold-3x2km.json /data/local/tmp/threshold-3x2km.json
adb shell run-as com.runpro.wear sh -c \
  'mkdir -p files/workouts && cp /data/local/tmp/threshold-3x2km.json files/workouts/'
```

An interval workout set up before #153 appears once in the list as *Intervals 6x* (or its count).
Check: **Workouts** lists each workout with planned time and distance; the preview shows every step with
its colour, end and target, and **No target** when the profile lacks max HR, LTHR or threshold pace;
**Delete** asks first and **Keep** changes nothing; a file with broken JSON is not listed, the list says one
file could not be read, and the diagnostics export has it under `workouts/skipped/`. **Start** a workout
with short steps (30 s, 100 m work with timed recovery, one open step). The first run page shows step
`n/N`, repetition, remaining time/distance or *Tap Next step to continue*, target and status, next step;
data pages show a one-line strip. The control wedge reads **Next step** until the last step ends, then
**Lap**. Check the 3–2–1 countdown vibrations and the step change vibration with the screen off, and the
always-on screen (step and target, no countdown). Pause mid-step: the countdown must freeze. Completion
must show that recording continues until Stop. A **Next step** press within 2 s of an automatic step end
only ends that step; distance steps vibrate at 45, 30 and 15 m left. Delete the running workout from the
list after the run: the saved run and its FIT laps must be unchanged. Report actual observations.
Status (2026-12-14, #155): structured workouts and auto-lap verified on Galaxy Watch 5 Pro.

## IMU capture and reference runs (F10)

The end of the **Workouts** list has **IMU: accelerometer** (default), **IMU: accel + gyro** and **IMU: Off**; a run keeps
the setting it started with. Streams stay on the watch in `files/imu` (phone sync does not send them).

1. Battery cost: three runs of the same length (≥ 45 min) and conditions, one per setting, all with GPS
   and the strap as usual. Write down the battery % at start and stop (the log also prints it:
   `adb logcat -s ImuCapture` shows each capture change with `battery=..%`).
2. After each run copy the streams to the Mac and check them (`run-as` needs the debug build: install
   with `./rp install --debug` for these runs, and note it, since the debuggable build costs more
   battery than the fieldtest build):

   ```bash
   adb exec-out run-as com.runpro.wear tar -c files/imu > imu.tar && tar -xf imu.tar
   ./gradlew :tools:replay:imuReport --args="$PWD/files/imu --csv $PWD/imu-csv"
   ```

   Each sensor should show about 50.0 Hz and `0 gaps`; report the lines as they are, including gaps,
   with the screen off most of the run.
3. Reference runs for #34: record 10 runs with IMU on, each with a reference for the same run: Stryd
   recorded by its own app (phone), or Galaxy Health data. A Samsung Health workout cannot run on the watch
   next to RunPro (only one app owns the Health Services exercise), so Galaxy Health data must come from a
   source that does not start a second workout on the watch. Keep, per run: the `.imu` file(s) (named by
   run id), the FIT from the phone and the reference export. Report them on the field-test issue; nothing
   about accuracy is claimed until #34 compares them.

## Fused location check (F13)

Phone paired over Bluetooth with location on. Keep `adb logcat -s RunProLocation RecordingService` and the
debug trace on.

1. Stand next to a tall building (where Health Services stayed acquiring in #12) and choose **Get ready**.
   **GPS: ready** should appear within about 10 s. Note the time.
2. Start, stand still for 2 min, then run 10 min, partly in the open, and stand still for 2 min at the end.
   The distance must not grow while standing; the pace must look plausible while running.
3. After the run, check in the FIT file (or the debug trace) the source switches for location, distance
   and speed between `watch:fused-location` and `watch:health-services`, and that the track has no jumps
   of 50 m or more.
4. Repeat a 30 min run in the open with and without the phone (F7): compare battery %/h with an F1 run.

Report the build, the times, the distance against a known route, the switches and the battery numbers.
These are procedures awaiting physical results; no field result is claimed by #96.

## Low-resource check (F11)

Use a short test run with the phone out of range, so its journal stays on the watch for inspection.
Battery levels can be simulated through adb without draining the watch:

```bash
adb shell dumpsys battery unplug
adb shell dumpsys battery set level 15
```

1. Open RunPro and choose **Get ready**. The initial 15% reading must show the low-battery warning.
   Start a run: it must continue recording at 15%. Set the level to 16: the warning must clear.
2. Set the level to 3 during the run. The summary must explain the automatic battery stop and show
   **Saved**; the Ongoing Activity disappears and RunPro's Health Services exercise ends. Check the
   `.journal` remains in `files/journals` and its `.reserve` is gone. Copy the journal for the report.
3. Set 16, start another run and pause it. Repeat 15 then 3: the warning and automatic save must also
   work while paused. Repeat with the screen off, then reopen RunPro and inspect the summary.
4. While still at 3, choose **Get ready**, then **Start**: it must stay in warm-up and explain the
   rejected start. Set 16 and retry **Start**: a new run must begin normally.
5. Always restore real battery reporting after the check:

   ```bash
   adb shell dumpsys battery reset
   ```

Storage checks belong on a disposable Wear OS emulator with no valuable data: consume space on the
journal's `/data` filesystem with a removable test file. Below 50,000,000 bytes the warning must appear
within the next one-second refresh, including while paused. At zero ordinary free bytes the engine
must attempt a clean automatic stop using its reserve. Check **Saved**, a retained stopped journal,
removed reserve, and exercise/foreground shutdown. A start at zero must remain in warm-up with a
storage explanation (or the storage error if reserve allocation fails). Remove the test file and
retry. Do not fill the owner's watch for this check. ENOSPC retry and exhausted-reserve failures also
have deterministic real-file JVM coverage in `LowResourceReplayTest` and `ReservedStorageTest`.

Report the build, simulated levels, screen/paused state, summary and journal observations as a field
report. Status (2027-01-02, #71): the simulated low-battery checks (15% warning in warm-up/running, 16%
clear, 3% automatic stop while running and while paused with screen off, 3% rejected start in warm-up, and
phone sync) passed on Galaxy Watch 5 Pro (`0.1.0-fieldtest`). Storage-exhaustion steps remain emulator-only.

## Stryd check (F14)

Needs a Stryd; the owner has none, so this waits for one (#21 is JVM-tested only).

1. Remove the Stryd from the phone's Stryd app and any other watch or app that connects to it while you
   run (it may accept one BLE connection). In RunPro: **Sensors → Pair Stryd**, wake the pod (shake it or
   walk), choose it. A paired footpod must be forgotten first: one foot sensor at a time.
2. Run at least 5 km outdoors with the Stryd app recording nothing else; note the Stryd's distance from
   the Stryd app (synced afterwards) or the pod's own run record.
3. Check during the run: a power field shows watts and changes with effort; pace and cadence follow the
   Stryd (cadence must be steps/min, about 160–190, not half of that); power reads `--` within a few
   seconds if the pod is out of range and returns when it is back, without pausing the run.
4. Afterwards: RunPro distance within 1 % of the Stryd's; the FIT file has a power record every second
   and one source-switch event per Stryd dropout (`adb logcat -s RunProBle` shows the reconnects).
5. Report the Stryd model and firmware, cadence plausibility and the distance difference in a field
   report. Form power, ground time, vertical oscillation and leg spring stiffness are not read yet
   (#125).

## FIT file acceptance (no watch needed)

`./rp check` writes `core/fit/build/fit-samples/easy-run-30min.fit`, `every-record.fit` and
`structured-workout.fit` (a 44-minute structured run with `workout`/`workout_step` messages, #160).

1. Open each file in Garmin's FIT File Tools / FitCSVTool (FIT SDK) or https://www.fitfileviewer.com:
   no errors, one running session, laps and events present.
2. Upload `easy-run-30min.fit` to Strava (Upload activity → File): it is accepted as a run of about
   4.91 km, 30:00 elapsed, 3 laps, average HR 139 (Strava computes its own moving time). Delete it afterwards.
3. Report the result on the export issue (#28): accepted or the exact error message.
4. Structured workout (#160): run `structured-workout.fit` through the Garmin FIT validator / FitCSVTool
   (no errors; one `workout` "Structured 4x1km" with 6 `workout_step` messages, the fourth a
   "repeat until steps complete" ×4; laps carry `wkt_step_index`). Upload it to Strava and to Garmin
   Connect (Import data): both accept it as a run of 12 laps. Report on #160 whether either shows the
   workout or step names, and any error message.

## Phone sync check (F8)

The recording service writes journals during a run (#60). Watch and phone apps must be the same kind of build (both debug
from this Mac, or both release): the Data Layer pairs them by application id and signing key.

1. Install the phone app: `./gradlew :mobile:installDebug` with only the phone on adb (or
   `ANDROID_SERIAL=<phone serial>`), and the watch app with `./rp install`.
2. Record runs; for some, keep the phone away (or Bluetooth off) until after the stop. Open RunPro on the
   watch or bring the phone back: the runs move within a minute or two.
3. Check on the phone: `adb -s <phone> shell run-as com.runpro.wear ls files/runs` lists one `.fit` per run.
   On the watch (debug build, `./rp install --debug`): `adb -s <watch> shell run-as com.runpro.wear ls
   files/journals` is empty.
4. `adb logcat -s PhoneSync FitReceiver` on each device shows the passes; report the counts on the field-test
   issue.
5. Post-save contention regression (#243): after a run of at least 50 minutes, keep the phone reachable,
   tap Save, turn the screen off and reopen History during export. Record Save → History and Save →
   phone-delivery times, whether the UI responds, and any `WatchStorage` monitor contention / activity
   stop timeouts in logcat. Repeat with the phone away, then bring it back; journals must remain until ack.
   Report observations rather than assuming a latency target from JVM results.

## Health Connect check (#32)

Physical verification on the phone is an owner check (unit and Robolectric tests do not talk to the
live Health Connect provider or Samsung Health):

1. Install the phone build (`./gradlew :mobile:installDebug`) and sync at least one outdoor run with GPS,
   heart rate, cadence and laps from the watch (see F8 above).
2. Open **RunPro → Runs → Services & Sync** and tap **Grant Health Connect permissions** (exercise, exercise route,
   heart rate, distance, steps). You can also use Android Settings → Health Connect → App permissions
   → RunPro, or open the rationale screen directly:

   ```bash
   adb -s <phone> shell am start -n com.runpro.wear/com.runpro.mobile.healthconnect.PermissionsRationaleActivity
   ```

   Tap **Grant Health Connect permissions** (or **Export pending runs** for runs synced earlier).
3. Check `adb -s <phone> logcat -s HealthConnectExport` and open Health Connect → Data and access →
   Activity → Exercise to verify the run appears as Running with route, HR series, distance, steps and
   laps. Re-tapping **Export pending runs** must not create duplicates.
4. If Samsung Health is configured to read workouts from Health Connect, confirm whether the run appears
   in Samsung Health and report actual observations on issue #32.

## Strava check (#31)

Needs a phone build with Strava credentials. Add to the git-ignored `local.properties` (root of the checkout,
or `mobile/local.properties`), never to a tracked file or an issue:

```properties
strava.clientId=205420
strava.clientSecret=<from https://www.strava.com/settings/api>
strava.callbackHost=localhost
```

1. Install the phone build (`./gradlew :mobile:installDebug`) and open **RunPro → Runs → Services & Sync**. Without
   the keys it says Strava is not configured.
2. Tap **Connect Strava**, approve in the browser or Strava app (upload permission): back in RunPro the
   status reads "Connected to Strava as <name>".
3. Sync a run from the watch (F8). With **Upload new runs automatically** on, it is uploaded within a minute;
   otherwise tap **Upload pending runs**. Check `adb -s <phone> logcat -s StravaUpload`.
4. Tap **Open on Strava** for the run: the activity is a Run whose distance and elapsed time match the
   watch summary (Strava computes its own moving time). Tapping **Upload pending runs** again must not
   create a second activity.
5. Report the run id, watch distance/time and Strava distance/time on issue #31 (20 runs for M4).

## After the run

1. With the phone near and the RunPro phone app installed: **Settings → Diagnostics → Export logs**. The
   watch sends one zip (`diagnostics.txt`, `sensor-log/`, `traces/`) and shows "Saved on the phone:
   Download/RunPro/runpro-diagnostics-<date>-<time>.zip". "Phone not reachable": bring it closer, retry.
2. Open a `field-report` issue, attach the zip from the phone's **Download/RunPro**, fill in the scenario
   id and what went wrong.

## Intervals.icu upload check (#318)

Use a personal Intervals.icu account and a verified watch run already received by the phone.

1. Open **Runs → Services & Sync → Intervals.icu → Configure**. Enter the athlete ID and personal API
   key from Intervals.icu settings, then Save. Automatic upload initially stays off.
2. Upload one pending run from its card; check distance/time on Intervals.icu and open the activity
   from both the card and detail sheet. Repeat the action and restart the app: no duplicate activity.
3. Try another pending run while offline, then retry online. Upload the remaining pending batch.
   An invalid key must report an authentication deferral; correcting it permits retry.
4. Enable automatic upload, receive another saved watch run and check its activity. Disconnect:
   automatic uploads stop and the key is removed; local FIT files remain available for sharing.
5. Report run IDs, matching remote totals, retry/duplicate outcomes and phone version. Never attach
   API keys or credential files. This is a manual acceptance scenario; no live result is claimed.

## Phone Runs tab check (#222)

Use two already received disposable runs on a phone (API 30+), including a structured run with laps.
This scenario checks Android/provider behaviour; automated tests do not claim device results.

1. Open **RunPro → Runs** (Italian: **Corse**). Check newest-first dates, workout names, distance,
   timer time, pace, HR and separate Strava / Health Connect status labels. Receive another saved run,
   then tap the **Refresh runs** icon and verify it appears. Check both dark and light themes.
2. Tap a run card to open its details. Compare totals and each lap's distance/time/pace/HR against the FIT. Check
   the lap table scrolls horizontally on a narrow phone and remains readable at larger text sizes.
3. Tap **Download FIT**. Find `Download/RunPro/<date>_<name>_<id>.fit` in Files, compare its bytes
   with the phone's original, and confirm no storage permission was requested. Repeat once.
4. Tap **Share FIT** and choose a FIT-capable recipient. Confirm it receives a readable single FIT
   attachment. Cancel a second share and confirm the history entry remains.
5. Tap **Select** (or long-press a card), select both disposable runs, tap **Delete selected**, then Cancel: both must remain. Deselect one,
   confirm deletion, reopen RunPro and verify only that phone copy disappeared. Check the unselected
   file, downloaded copies and already exported remote activities remain. This never deletes watch
   journals or outbox files; do not infer watch retention from deleting a phone copy.
6. In **Runs → Services & Sync**, complete the existing Strava check (OAuth, auto-upload, pending retry, activity link).
   For Health Connect, deny permissions once, try export and check the missing-permission message;
   grant permissions and export again. Check exported badges and repeat export without duplicates.
   Repeat after revoking permissions in Android Settings and returning to Runs.
7. Single-run sync (#295): with two pending runs, tap **Upload to Strava** on one card and **Export to
   Health Connect** on the other. Only the chosen run and service must change status. Then turn the network
   off, upload the other run from its details, check the error, turn the network on and tap
   **Retry Strava upload**. **Open on Strava** must open that run's activity.

Report phone model/API, locale/theme, recipient, actual filenames, provider results and screenshots.

## Diagnostics and sensor log check (#20)

1. Pair the strap (and a footpod or Stryd if you have one). **Get ready**, then tap **Diagnostics** at the
   bottom of the warm-up screen. Each paired sensor shows "Link: streaming", an RSSI that changes when you
   move the sensor away (closer to 0 dBm is stronger), "Drops 0 · reconnects 0" and a last-sample age
   under 2 s; the watch sources (`watch:health-services`, `watch:fused-location`) show their own age.
   Back returns to the warm-up.
2. **Start** a run with "Record debug trace" on. During it open **Diagnostics** from the run screen, take
   the strap off for 60 s (F2), then put it back: the strap row goes silent with a link state other than
   streaming, then streams again with "Drops 1 · reconnects 1". The run keeps recording throughout (no
   pause, timer running). Back returns to the run screen; Stop still asks for confirmation.
3. Stop and save, then **Settings → Diagnostics → Export logs** (above). Inside the zip, the sensor log
   lines are `<UTC time> +<seconds since boot> ...`; the dropout appears as
   `ble:<address> sensor_disconnected` and the transitions `STREAMING -> CLOSING` / `-> STREAMING`, with the
   phase changes and `active sources: HEART_RATE=...` hand-overs around them.
4. Play the trace back on the Mac (done-when of #20):

   ```sh
   unzip runpro-diagnostics-*.zip -d diagnostics
   ./gradlew :tools:replay:traceReport --args="$PWD/diagnostics/traces"
   ```

   It prints the run id, duration and per-source sample and event counts, and "played back N of N
   records". Report the output, the RSSI range you saw and the export time on the field-report issue.
5. On a test run, force-stop RunPro (F3), reopen it and recover/save the run, then export logs again.
   After `service started`, expect a line such as
   `previous process exit 2026-12-12T12:47:13Z reason=USER_REQUESTED importance=100`.
   The exit time is UTC, distinct from the line's logging time. Crash/ANR or package-update tests should
   instead show `CRASH` / `ANR` / `PACKAGE_UPDATED` (older Android versions may report an update as
   `USER_REQUESTED`). The system description in parentheses retains the subreason name when available;
   `pss=...kB` / `rss=...kB` appear only if Android sampled memory. Close/reopen RunPro and export once
   more: previously logged exits must not repeat. Android retains a limited history; an unavailable
   history or a full/unwritable sensor log must never interrupt recording.

## Settings check (#27)

1. Before a run, open **Settings**. Set units to Imperial, maximum/resting HR, weight, auto-pause on,
   countdown 3 s and debug trace on. Close/reopen RunPro; verify every value remains. Switch units and
   check weight converts between kg/lb without changing the profile. Clear a value and verify it stays
   unspecified. Restore Metric if desired.
2. **Get ready**, then **Start**. During the countdown cancel it: no run starts. Try again and verify
   recording starts at expiry. Leaving the activity during the countdown must cancel it. With countdown
   off, Start must retain its immediate behavior.
3. Run with speed data; stand still for at least 5 s and verify automatic pause. Move above 1 m/s and
   verify resume and increasing distance/moving time afterward. Normal delivery latency (up to 3 s)
   must allow both transitions; a screen-off batch older than 3 s must not trigger either transition.
   Manually pause and move: it must remain paused until Resume. A GPS/speed dropout must
   never itself cause a pause. Stop/save and confirm distance/pace units in the summary.
4. Copy the optional raw traces (debug build only, `./rp install --debug`; otherwise use **Export logs**)
   and inspect/replay the JSONL. They contain location when GPS is available:

   ```sh
   adb exec-out run-as com.runpro.wear tar -c files/traces > traces.tar
   tar -xf traces.tar
   ```

   Debug tracing off on the next run must create no new trace. Trace segments are capped at 10 MB;
   old traces are pruned before a new segment. They are separate from journals and phone sync. Attach
   relevant traces to a field report; **Settings → Diagnostics → Export logs** sends them to the phone
   (see *Diagnostics and sensor log check (#20)*).

Record the watch observations in a field report. Status (2027-01-02, #27): steps 1 (settings persistence,
unit conversion, clearing profile values) and 2 (countdown cancel/leave/expire) passed on Galaxy Watch 5 Pro.
Steps 3 and 4 (auto-pause with speed/GPS, summary units, debug trace on/off) remain pending.

## Data screens check (#23, #143, #144, #188)

1. Before **Get ready**, open **Data screens**. Select a page and check the fixed preview matches the run layout
   (placeholder values, labels, scope tints and dividers). Tap each metric cell directly, choose its
   scope (Run / Lap / Prev lap / Split), then its metric and statistic; verify the preview updates
   immediately, including when several cells show the same metric. Open **⋯ (Page options)** to
   add/remove fields (1–5), move pages earlier/later or remove a page; **Back** returns to the preview,
   and **‹** returns to the page list, where pages can be added (1–10). Changes save
   immediately. Recreate the owner's Gear Tracker layout, then close/reopen the app and verify the
   field and page order. Check layouts with each of 1, 2, 3, 4 and 5 fields in both Dark and Light themes
   on the round watch.
2. Start a run. Each page must fit its fields together. Turn the bezel in both directions, swipe
   horizontally, or use the arrows: page numbers wrap at the ends. The page after the last data page
   holds Lap, Pause/Resume and Stop; Stop must still ask for confirmation. Check navigation while paused and after
   leaving/reopening the activity. Verify readability while running and with long timers (> 1 hour).
3. Compare current pace, average pace and lap pace; mark a lap and check only lap values reset. Check
   Metric and Imperial display units on separate runs. Cadence is steps/min, power is watts, elevation
   is absolute altitude (m/ft), clock is local 24-hour time, battery is watch percentage.
4. HR zone uses the saved maximum HR: zone 0 below 50%, then zones 1–5 starting at 50/60/70/80/90%.
   Without maximum HR or current HR it reads `--`. Missing/stale sensor values, including power without
   a compatible sensor, must also read `--`; no dropout may pause or stop recording. Power comes from
   a Stryd paired as **Pair Stryd** (F14).

5. Choose run, lap, previous-lap and split fields for time/distance and min/avg/max HR, pace, speed,
   cadence, elevation and (with a power sensor) power. Before the first completed lap, previous-lap
   fields read `--`. Mark a lap away from a kilometre/mile boundary: lap fields reset and previous-lap
   fields retain the finished values; split fields continue. Cross the next kilometre/mile: split
   fields restart at the first distance sample past the boundary. Repeat with a structured workout:
   splits must not advance its steps. Check 3/5/10 s pace/power smoothing, unknowns during sensor silence,
   min/max elevation below sea level where available, and estimated steps from cadence. Pause for a
   minute: timer/steps/distance exclude the pause while elapsed duration includes it. Check long labels
   on the round display and verify the extra fields/order survive reopening.

6. In both Dark and Light themes, put Run, Lap, Prev lap and Split fields together. Run fields use the
   normal background; Lap is blue, Prev lap violet and Split amber. Check each tint remains distinct
   with `--` values, long labels and five fields. Labels still identify the scope without colour.
7. Navigate Settings (including profile and alert editors), History (including summaries, laps and
   deletion), Sensors (including scan results, rename and source priorities) and Data screens by
   horizontal swipe, bezel and arrows. No list should scroll; Back/Cancel stays visible. Check the
   unsynced-run warning before opening the radial delete confirmation, cancel once, then delete a
   disposable run. Open a paired sensor to inspect battery/signal and warnings. Check that arriving
   scan results or a removed history entry never leaves a blank page.

Record the reproduced Gear Tracker layout and actual readability/navigation observations in a field
report. JVM/Robolectric coverage does not claim physical acceptance or bezel timing on the watch.

## Zones and alerts check (#25)

1. Before **Get ready**, open **Settings**. Set **Max HR**, **LTHR**, and **Threshold pace**; open
   **Zones and alerts** and check the computed Z1–Z5 HR bands for **Max HR** and **LTHR** as well as
   the five pace zones (verify Metric and Imperial formatting).
2. Add **HR zone** and **Pace zone** to a data screen and verify both update during a run (`--` when
   stopped or without the corresponding profile value).
3. Configure tight **HR high/low** and **Pace fast/slow** alert limits with a short **Alert cooldown**
   (e.g., 15 s) and keep **Sensor alerts** and **GPS alerts** on. Start a run:
   - Cross the HR high and low limits and verify distinct vibration patterns and the 4 s on-screen
     alert popup (tap dismisses); stay out of range and confirm repeats back off (1×, 2×, 4× the
     cooldown, then silence until returning in range or changing step).
   - Cross the fast and slow pace limits and verify distinct vibrations and popups.
   - Take the paired HR strap off (or walk out of range) and put it back on: confirm one **Sensor
     lost** vibration/popup and one **Sensor back** vibration/popup without pausing the run.
   - Enter a tunnel or indoor area until GPS is lost, then step back outside: confirm **GPS lost**
     and **GPS back** vibrations/popups (when no fused location backup remains).
   - Pause the run and verify no alert vibrates while paused.
4. Close and reopen the watch app mid-run: confirm old alerts do not re-vibrate.
5. Open run controls from a data page (#204). Check the four fixed wedges in running and paused states:
   Pause/Resume top, Stop right, Lap/Next step bottom, Mute alerts left. Tap **Cancel** in the centre:
   confirm the panel closes to the same data page and the run continues. Open **Diagnostics** beside
   the top handle and return; recording must continue. With Always On Display off, tap the sun button
   left of the handle (#251): it turns coloured, the panel stays open, and the screen no longer times
   out while running or paused; tap it again and the screen times out as usual. The run, its laps and
   its time must be unaffected, and **Settings → Keep screen on** shows the last choice after the run. Check English/Italian readability in both themes.
6. Tap **Mute alerts** and repeat HR/pace excursions and sensor/GPS loss/return: no alert vibration or
   popup, while time, samples and source fallback continue. Close/reopen controls and turn the screen
   off/on: the wedge must still say **Enable alerts**. Tap it: no historical alert should fire; a new
   live excursion/transition should alert. Lap and workout countdown cues remain active while muted.
   Start a new run and confirm alerts are enabled. After deliberate process-death recovery (F3),
   confirm the recovered workout is intact and alerts are enabled again (mute is not journaled).

Report actual vibration distinguishability, screen-off behaviour and alert timing in a field report.
JVM/Robolectric and replay tests do not claim physical watch results.

## Sensor pairing and source priorities check (#18)

1. Open **Sensors** before a run. Tap **Pair HR strap** (and **Pair footpod** or **Pair Stryd** if
   available): confirm found devices list signal strength (`dBm`) and flag any non-connectable sensor.
   Add the strap (and footpod).
2. Tap **Rename** on a paired sensor, enter a custom name (or tap a preset), **Save**, close and reopen
   **Sensors**: confirm the new name persists and appears in **Diagnostics** during warm-up.
3. Tap **Check battery & signal** while the strap is awake: confirm battery % (if supported by the sensor)
   and RSSI appear. Connect the strap to Samsung Health or your phone and check again: confirm RunPro warns
   that the sensor appears connected to another app/device (or not responding).
4. Open **Source priorities**: set **HR: Wrist → Strap** (or **Distance: GPS → Footpod** with a footpod),
   then start a run. Confirm the chosen source wins when both report, falls back automatically when lost
   without pausing (R4), and records the switch in the FIT file (R5). Restore preferred priorities afterwards.

Report observed battery/RSSI values, conflict warning behaviour and priority switches in a field report.
JVM/Robolectric tests do not claim physical watch results.

## Post-run summary check (#213)

1. With **Always On Display** on, run a few minutes, Stop with **Stop run**, and leave the wrist down on
   **Save this run?** until the screen dims. The always-on screen must show **Stopped**, h:min, distance,
   average pace and average HR (not the watch face), and must still show it after **at least 2 minutes**:
   One UI Watch used to leave after 20 s (#311). **Notifications** must be granted to RunPro. Raise the wrist: **Save this run?** comes back with the
   same totals; **Discard** still asks for the confirmation.
2. Repeat, tap **Save**, lower the wrist on **Run done**, wait one minute, raise it: the summary is still there.
   Tap **Done**: Home, and the RunPro icon leaves the watch face. Lower the wrist: the watch face takes over.
3. Repeat and leave the summary alone for more than 10 minutes: the watch face takes over, the run is in
   History and reaches the phone. It is never discarded without the confirmation.
4. With **Always On Display** off, Stop and let the screen go off; wake it within a minute: the summary
   should still be there (Android may stop the background service later; the run is never lost).

Report the build, Always On Display on/off and what each step showed, with the exported logs (the sensor
log has `service destroyed` only after Done, Discard or the 10 minutes).

Status (2027-01-02, #213, #311): step 1 (including ≥ 2 min dimmed summary in ambient on PR #314 / #311),
step 2 (**Save** → **Run done** → **Done**), and step 4 (AOD off, wake within 1 min) passed on Galaxy Watch 5
Pro (API 36). Step 3 (10-minute timeout) and a step 4 re-check after #311 remain pending.

## Indoor run check (#218, F15)

Treadmill with a distance display. Keep `adb logcat -s HealthServices RecordingService RunProLocation` and the
debug trace on; pair a footpod for step 4 only.

1. **Free run**: the warm-up GPS chip shows the GPS readiness. Tap it: it turns into a treadmill with
   **steps**; the logcat shows a second `prepare` (or a refusal, which is fine) and `RunProLocation` removes its
   updates. Tap again: GPS comes back and searches; tap once more for indoor. Leave the app and come back:
   **Settings → Run mode** shows **Indoor (treadmill)**.
2. Start and run 20 min at steady speeds (e.g. 10, 12 and 14 km/h, 5 min each, 2 min walking between). No
   GPS icon or GPS alert should appear; note RunPro's distance and the treadmill's at each speed change.
   `adb shell dumpsys activity service com.google.android.wearable.healthservices` should show
   `RUNNING_TREADMILL` with GPS off (or `RUNNING` with GPS off if the watch lacked the treadmill type).
3. Stop and save. On the phone: the FIT is `running / treadmill` with no map (Garmin FIT viewer or
   `fitdump`), Strava shows a treadmill (trainer) run without a map, Health Connect shows *Treadmill running*.
4. Repeat 10 min with a paired footpod: the chip shows **footpod…** until it streams, then **footpod**;
   compare footpod, watch and treadmill distances.
5. Start an indoor structured workout and check the chip and the mode behave the same; then switch back to
   outdoor in the warm-up and make sure the next outdoor run uses GPS again.

Report the build, the exercise type seen, distances per speed (RunPro vs treadmill, with and without footpod),
whether the second warm-up was refused, and screenshots of Strava and Health Connect. Status (2026-12-31, #14,
#75, #22): four full indoor treadmill runs (2026-12-24, 27, 29, 31) passed on Galaxy Watch 5 Pro (no GPS, FIT
`running / treadmill` with 0 GPS coordinates, Polar H10 + watch distance/cadence). Step 4 (streaming footpod)
and Strava/Health Connect screenshots remain pending.

## Indoor calibration check (#219)

Treadmill with a distance display; ideally its own accuracy checked once (belt length × revolutions). Debug
trace on.

1. **Settings → Indoor calibration** shows **×1.000**. Run 2 km indoor without footpod at a steady speed, Stop.
   The post-stop choice shows **Save**, **Calibrate & save** and **Discard**. In Italian, check that
   **Salvare questa corsa?** fits inside the top circle edge, and that **Calibra e salva** is fully readable
   in its distinct blue/info-coloured wedge (#300). Tap **Calibrate & save**: the
   picker starts at RunPro's distance; set the treadmill's with the crown and − / + (0.01 steps). Push it more
   than 20 % away once to see the warning, then set the real value and **Save**. The summary shows the
   treadmill's distance. Check the picker title, warning, Cancel/Save buttons and summary's **Done**
   (**Fatto**) button remain fully visible inside the circle, including the bottom edge.
2. On the phone the FIT session, laps and Strava show the treadmill's distance. **Settings → Indoor
   calibration** now shows the new factor (treadmill ÷ RunPro, e.g. ×1.042).
3. Run another 2 km at a different speed: compare RunPro's live distance with the treadmill (it should now be
   within about 2 %). Run outdoors once: the watch distance must not be scaled (GPS).
4. With a paired footpod: repeat step 1; **Sensors → Footpod → Calibration** shows the footpod's new factor and
   the watch factor is unchanged. Edit it with + / −, reset it to ×1.000.
5. A run shorter than 500 m or an outdoor run must not offer **Calibrate & save**.

Report the build, distances (RunPro before and after calibration vs treadmill) per speed, the factors shown,
and screenshots of the picker and Strava. Status (2027-01-02, #219, #300, #312): post-stop **Calibrate & save**
was partially confirmed on 2026-12-29 (#219); round-display step 1 (**Confirm stop**, 2-wedge **Save/Discard**,
**Confirm discard**) passed on 2027-01-02 (#300) and follow-up UI fixes for `WarmUpScreen` / `SummaryScreen`
**Done** merged in #312. Pending: indoor ≥ 500 m 3-wedge **Calibra e salva** and > 20% warning check, exact
before/after distances per speed, and footpod calibration (step 4).

## GPS calibration suggestion check (#220)

Open sky (track or park, no tall buildings or dense trees), footpod or Stryd paired, debug trace on.

1. Note **Sensors → footpod → Calibration** (e.g. ×1.000). Run at least 3 km outdoors at a steady pace, with one
   manual pause, Stop and **Save**. If the footpod's distance differs from GPS by 1 % or more the summary shows
   "GPS suggests foot sensor ×… · Sensors"; Sensors shows a note and the row `Calibration: ×1.000 · GPS ×…`.
2. Open it: the detail page says the GPS and footpod distances. **Dismiss GPS**: the factor is unchanged and the
   suggestion is gone. Repeat the run and **Apply GPS ×…**: the factor is saved and shown on the phone (#223).
3. A third run with the applied factor should make no suggestion (within 1 %). Compare the footpod's distance with
   the GPS track on Strava.
4. Watch indoor: after an outdoor run with good GPS (step 1, any cadence source), run at least 2 km on a treadmill
   without footpod at a similar cadence and **Save** (not Calibrate & save). **Settings → Indoor calibration**
   may show a GPS suggestion; compare it with the treadmill's distance before applying.
5. A short run, a run under trees or between buildings, Discard, an automatic stop and Calibrate & save must not
   make a suggestion out of nowhere; the run reaches the phone in every case.

Report the build, the GPS, footpod and treadmill distances, the suggested and applied factors and the
screenshots. No field result is claimed by #220.

## Always-on and battery budget check (#26)

Done when a 1 h run with watch GPS and the HR strap uses less than 8 % of the battery.

1. On the watch enable **Settings → Display → Always On Display**. Add the RunPro tile (**Start a run**)
   from the watch face (swipe to the last tile, **+**).
2. Tap the tile without a run: RunPro opens and the warm-up starts (GPS and heart rate). Tap it again
   during the warm-up: it shows **Starting** and **Back to the run**, and only opens the app.
3. Charge to about 90–100 %, unplug, note the start percentage, pair the strap (see *Before a test run*),
   keep the IMU at its default and **Record debug trace** off (it adds disk writes). Start a 60-minute run
   and keep the watch in its normal use: wrist down most of the time, a glance now and then.
4. With the wrist down the always-on screen must show the phase, h:min, distance and HR in large type (no
   current pace, #252), readable at a glance, updating about every 15 s; pause and resume once and check the
   phase changes at once. Raise the wrist: the normal run screen comes back on the same data page. The RunPro
   icon on the watch face must bring you back to the run from the watch face.
5. During the run open the tile: it must show **Recording** (or **Paused**) and **Back to the run**.
6. Stop after 60 minutes. The summary shows `Battery <start>% → <end>% · <rate> %/h`. Export the logs
   (**Settings → Diagnostics → Export logs**): the sensor log has the line
   `battery <start>% -> <end>% in 1:00:xx: <rate> %/h (budget 8.0 %/h, within|over)`, and at the start the line
   `battery setup: <keep screen on|always-on screen>, imu <mode>, <outdoor|indoor>, <n> paired sensors, <debuggable|release> build`
   (#270); report both.
7. After the run, back on the setup screen, lower the wrist: the watch face must take over (RunPro does not
   stay on the always-on screen without a run).

Report the start/end percentages, the rate, the strap and GPS used, Always On Display on/off, the watch
face, and readability of the always-on screen in a field report with the exported zip. If the budget is
missed, repeat once with Always On Display off to separate the display cost from GPS and BLE (set
**Settings → Display → Show last app → Within 1 hour** to keep RunPro on screen when waking the watch
with Always On Display off, #175).
JVM/Robolectric tests do not claim any battery or display result.

## Run screen readability, themes and frame rate (#130)

1. Open **Settings → Theme** on the Galaxy Watch 5 Pro and verify **Dark** (default `#000000` OLED)
   and **Light** (`#FFFFFF` high-contrast sunlight) switch immediately and persist across reopening
   RunPro, including on **Data screens**, **Sensors**, **History** and **Diagnostics**.
2. Configure **Max HR** and **Threshold pace** so zone bars appear under HR and Pace, and configure
   pages with 1, 2, 3, 4 and 5 fields. Start a run in both themes while simulating arm motion and in
   direct sunlight:
   - Confirm values are readable at a glance, labels stay discreet, and timer/pace digits do not
     jitter horizontally as seconds tick.
   - Confirm the 5 zone colours stay distinguishable in both Dark and Light themes.
   - Scroll to **Lap**, **Pause/Resume** and **Stop** while moving: confirm comfortable taps without
     hitting the neighbouring control, clear **Paused** state banner, and crisp **Stop confirmation**,
     **Lap summary** and **Alert** popups.
3. With **Light** theme selected and Always On Display enabled, lower the wrist during a run: confirm
   the always-on screen stays pure black/low-pixel (no light theme in ambient) and returns to the
   Light interactive run screen when raising the wrist.
4. Check frame smoothness (60 fps target) during a live run with `adb shell dumpsys gfxinfo
   com.runpro.wear framestats` (or Android Studio profiler / `JankStats` on the watch) while paging
   and across timer ticks. Report observed jank/frame times and readability notes on issue #130;
   JVM/Robolectric tests do not claim physical display or watch GPU results.



## Phone workout editor check (#293)

1. On the phone, open **Workouts → New workout**, insert several repeat blocks, and type rapidly
   at the end of the document. Check that typing and cursor moves stay responsive; validation and the
   expanded preview update after a short pause. While checking, **Send to watch** stays disabled.
2. With the soft keyboard open, add lines at the bottom, move the cursor to earlier lines and back,
   and rotate the phone. The active line must remain above the keyboard. Completion chips and the
   **+ Warm-up / + Repeat / + Cool-down** buttons must remain reachable without covering that line.
3. Apply a completion and insert a snippet at the current cursor. Add an invalid target (`250W`), wait
   for validation, and tap the error to select its line. Correct it and check the preview and Send state.
   Repeat in both phone themes. Record phone model, Android version, keyboard and any visible stutter.

These are physical phone checks; the automated tests simulate a shrinking viewport with real text
layout on API 30/34, but do not measure typing latency on a device.

Status (2027-01-02, #315): a field regression where the soft keyboard covered the editor text area after #294
was fixed in #315 (PR #316); awaiting phone re-test of steps 1–3.

## Phone data screens editor check (#225)

Use matching phone/watch builds and finish any run before installing.

1. On a fresh phone installation, open **Watch → Data screens** before opening RunPro on the watch:
   editing must wait for the watch snapshot. Open the watch app, then **Refresh sync** on the phone.
   Verify the watch's existing page order and fields appear without being replaced by phone defaults.
2. Add pages up to ten; the next Add must be disabled. Move pages up/down, delete down to one and
   verify the last page cannot be deleted. Resize a page from one to five fields and compare each grid
   with the watch, including the full-width first row for three/five fields.
3. Tap slots and select Run / Current Lap / Previous Lap / Split, then a metric and statistic.
   Check previous-lap power offers min/average/max without current or smoothing, while run power
   also offers current and 3/5/10 s. Cancel the picker and verify the field stays unchanged.
4. Check the same pages on the watch before the next run. Change pages on the watch and verify the
   phone editor refreshes. Confirm unrelated profile, alerts, auto-lap and IMU settings stay intact.
5. Disconnect the phone from the watch, edit a page, close/reopen the phone app and verify it remains.
   Reconnect and refresh; verify it arrives on the watch. A Data Layer publish may queue while offline;
   the phone must never claim that the watch has already applied it.
6. During a running or paused watch run, edit phone pages. The active run must keep its pages and
   recording; after finishing, the next run must use the new pages. Repeat in both phone themes and
   English/Italian. Report observed results; automated tests do not establish physical delivery.
