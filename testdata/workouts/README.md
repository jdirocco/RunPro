# Structured workout fixtures

Conformance suite for the workout text syntax (`docs/WORKOUT_SYNTAX.md`, ADR 0025). Both the Kotlin
parser (`WorkoutFixturesTest` in `:core:model`) and the standalone HTML editor must pass it.

- `<name>.txt` parses into the model in `<name>.json` (`ModelJson` shape). The file name is the
  fallback workout name when the text has no `name:` line; the id is a slug of the name.
- `errors/<name>.txt` fails with exactly the lines of `errors/<name>.errors` (`<line>: <message>`),
  and produces no workout.

Paces are stored in seconds per kilometre; `/mi` paces are divided by 1.609344. Compare numbers as
IEEE doubles, not strings.
