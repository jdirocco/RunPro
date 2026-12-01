# ADR 0026: Scoped data fields and display statistics

- Status: proposed
- Date: 2026-12-01

## Decision

For #143 the stable `DataField` catalogue moves from the watch to `:core:recording`. Each entry declares
its quantity, statistic and scope; the watch retains its original preference identifiers, defaults and
Android resource labels. Recording publishes immutable derived statistics with `RunState`. The editor
continues saving display preferences separately, without sending recording commands. No dependency or
journal schema is added. FIT mappings remain the existing mappings; these additional display fields are
rebuilt from admitted samples, not new persisted aggregates.

Scopes are run, current lap, previous lap and current split. The previous lap is the penultimate entry
in the existing lap list, including after stop (the final lap is the current lap). It is unknown until
a lap has finished. A split is the current kilometre or mile on the grid from run start, using the
run's immutable distance-unit setting. It is independent of manual laps, auto-lap settings and workout
steps. Like distance laps in ADR 0011, the first admitted distance sample reaching the next grid point
closes the split; overshoot stays in that split. Sparse updates skip crossed grid points rather than
inventing empty splits or interpolated readings. The next split starts at that sample, with zero time
and distance. Splits produce no new lap events and do not advance structured workouts.

Fields include active/elapsed/moving duration, distance, pace and speed, HR, cadence, power, elevation,
gain/loss and estimated steps for those scopes. Pace/speed averages use counted distance / active time.
Other averages weight readings by known active time with the existing `maxSampleHold` cap. HR 0 and
cadence 0 end a hold; HR 0 is not a minimum. Speed/power 0 and negative elevation are valid. Min/max pace
use greatest/least positive speed, respectively; stopped speed never invents infinite pace. Steps are
the integral of admitted cadence / 60, explicitly labelled as estimates; gaps are not extrapolated
beyond the hold limit. No calorie field is offered because no calorie measurement is recorded. Display
extrema include known held readings crossing a lap boundary; existing FIT/summary maxima retain their
sample-only attribution
so committed replay golden totals and historical exports remain compatible.

The 3/5/10-second pace and power fields average known admitted readings by time, converting speed to
pace after averaging. Windows use active time, clear at pauses and source switches, and become unknown
when the live source is silent. History is bounded to ten seconds and 1,024 spans per metric; excess
high-frequency spans are dropped from the oldest end. Incomplete windows average only known time.
Snapshots project pending holds without mutating accumulators, so UI reads and ticker frequency cannot
change reconstructed statistics. Late samples follow the existing processing/lap attribution rules
(ADR 0011); this change does not repartition earlier lap totals.

## Evidence

`AdditionalDataFieldsTest` covers scope isolation, split units and boundaries, time weighting, finite
pace extrema, unknowns, pauses, silence, read-only snapshots, and real journal recovery/continuation.
`AdditionalDataFieldTest` covers formatting, units, labels and persistence of every entry plus legacy
preferences. The existing recording, replay, FIT verification and threading suites remain in the full
gate. Watch readability remains an owner field check; no physical result is claimed.
