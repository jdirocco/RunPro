# Temporary workout text editor

Open `index.html` directly in a desktop browser. On Android Chrome, download/copy the file to the
phone and open it with Chrome from Files. The HTML contains all CSS and JavaScript: no installation,
build, server, libraries, fonts or network connection is needed. It lives outside the Android apps
and the Kotlin `tools/` modules.

Write in **Workout text**: the editing area itself is line-numbered and highlights headers, repeats,
cues, end conditions, targets/cadence, and marks error lines in place (a highlighted layer sits exactly
behind a transparent textarea, so the native caret, selection and mobile keyboard keep working). Tap an
error in the list to select its source line. Completions pop up next to the caret, filtered by the token
being typed (for example `Z2 ` offers `HR`/`Pace`, `90-95%` offers `% HR`/`% LTHR`/`% Pace`); choosing one
replaces the whole token. They work with touch or a keyboard (Ctrl+Space shows all; Tab inserts the
first suggestion; Escape dismisses suggestions so Tab can move focus). Full-session snippets
replace the text; repeat and warm-up/cool-down blocks insert at the selection. Normal text editing
and selection remain available on mobile. `m` means minutes; metres use `mtr`.

The preview expands repeats, resolves targets using the optional profile, and warns about missing
profile values. HR zones use the selected Max HR or LTHR method; pace zones use threshold pace.
Only the profile is stored in `localStorage`, when permitted; the workout is not saved automatically.
Copy or download it before closing. Absolute paces supply midpoint estimates; unknown time/distance
and open steps are explicitly excluded from the known totals. The chart has one bar per expanded
step; its height represents target intensity or the step category, not an absolute physiological scale.

Invalid text produces no preview or export. Use **Copy text**, **Download .txt**, or **Share** after
validation. Share sends the plain text and workout name to the browser's system share sheet. RunPro
appears when the installed phone app supports workout text import. Web Share and clipboard APIs
depend on browser permissions/context (including restrictions on local files); download and manual
copy remain available. No share is sent automatically.

Run the optional dependency-free conformance suite from the repository root:

```sh
node web/workout-editor/test.cjs
node web/workout-editor/test.cjs /path/to/testdata/workouts
```

It executes the exact parser embedded in the HTML, checks the grammar examples, expansion,
profile resolution, estimates, rejections, highlighting and caret completions, and recursively runs
every `.txt` fixture paired with expected model `.json` or line-numbered `.errors` under
`testdata/workouts/` (the directory must exist; exact error messages must match).
Model comparison includes every field and the expanded steps; numeric values allow 1e-9
for IEEE floating-point rounding. Missing pairs or unexpected fields fail the suite. This optional
Node suite is intentionally outside `./rp check`.

The supported running syntax follows issue #150 and the
[Intervals.icu quick guide](https://forum.intervals.icu/t/workout-builder-syntax-quick-guide/123701).
The shared parser reference is `docs/WORKOUT_SYNTAX.md` and the fixtures from issue #149 when present.
Ramps, power targets, freeride, timed prompts and nested repeats are rejected. This page never
records a run, changes app settings or reads a journal; R1–R8 are unaffected.
