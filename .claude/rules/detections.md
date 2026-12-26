---
paths:
  - "app/src/main/java/com/flockyou/detection/**"
  - "app/src/main/java/com/flockyou/service/**"
  - "app/src/main/java/com/flockyou/monitoring/**"
  - "app/src/main/java/com/flockyou/scanner/**"
  - "app/src/main/java/com/flockyou/shannon/**"
  - "app/src/main/java/com/flockyou/adsb/**"
  - "app/src/main/java/com/flockyou/ai/**"
  - "app/src/main/java/com/flockyou/baseline/**"
  - "app/src/main/java/com/flockyou/data/*.kt"
  - "app/src/main/java/com/flockyou/data/model/**"
  - "app/src/test/java/com/flockyou/**"
  - "docs/detections/**"
---

# Building detections: sensitivity and fidelity

- **Sensitivity**: how little evidence it takes before the app records something.
- **Fidelity**: how far a finding can be trusted: the level, the words and the count match what was measured.

They are not one dial. **Be sensitive in what is recorded, strict in what is claimed, stricter still in
what interrupts the user.** When a detector is noisy, first fix what it claims, then how it alerts, and
only last what it records.

How to add a type step by step is in CLAUDE.md ("Adding a New Detection"). This file is about judgement.

## 1. Four separate decisions

| Decision | Question | Lean | Where |
|---|---|---|---|
| Record | Is there a surveillance explanation worth keeping? | Sensitive | the detector's rule object |
| Rate | What does the evidence support by itself? | Fidelity | the rule object; `ThreatScoring.reconcile` keeps the score in the level's band |
| Link | Do independent findings support each other? | Fidelity | `ai/correlation/` |
| Alert | Is it worth a sound right now? | Fidelity, except for the types in section 5 | `AlertPrecisionPolicy`, `QuietTrackerPolicy`, `PlaceBaselinePolicy` |

- Fix a problem in the decision that causes it. Too many sounds is not a reason to stop recording. A wrong
  level is not fixed by silencing the alert.
- Alert rules never change the stored level, score or row.
- An ordinary event with no surveillance explanation is not a detection at any level. Keep it as a timeline
  event if it helps to read other findings.

## 2. The level follows the evidence

Rate what was measured, not how bad the device would be if the guess were right. The danger of the type
belongs in `ImpactFactors`, which does not set the level.

| Evidence | Highest level by itself | Examples |
|---|---|---|
| **Ordinary**: common devices do this all the time | INFO, or no row | proximity beacon, remote control |
| **Weak**: one fact with a common innocent cause | LOW | vendor-only address prefix, generic vehicle-style network name |
| **Suggestive**: a specific name, or an odd reading that needs context | MEDIUM | a product name that is also an ordinary word; neighbour list collapse |
| **Specific**: a product's own signature, or facts from independent sources that agree | HIGH | name plus the maker's address; full frame layout; same device at 3+ distinct places |
| **Direct**: the attack or the equipment itself was observed | CRITICAL | a test network code on the serving cell; a confirmed Axon signal burst; a Flock network whose name is built from its own address |

This is the default for new rules. An existing rule that differs keeps its level until the owner decides;
do not "correct" it in passing.

- **Score and level agree.** Bands: CRITICAL 90-100, HIGH 70-89, MEDIUM 50-69, LOW 30-49, INFO 0-29. The
  level is authoritative. Compare levels with `ThreatLevel.severity`, never `ordinal`.
- **A vendor is not a product.** A company ID or address prefix shared with consumer goods rates below a
  product signature.
- **Weak facts have a ceiling.** Rules that only add weight need a cap for when they stand alone, as
  `RADIO_RULES_ALONE_MAX_SCORE` (cellular) and `WEAK_INDICATORS_MAX` (GNSS) do.
- **Raise when evidence arrives.** Start at the level the first sighting supports and raise the same row
  later. Never start high and hope.

## 3. What counts as corroboration

Two facts corroborate only if one innocent cause could not produce both.

- Count distinct facts, not readings. The same fact seen again is persistence. Two rules reading one
  measurement are one fact ("signal spike" and "unusually strong signal").
- The same event on two sensors needs a reason to be connected: time, place or identity. Being near each
  other in a busy place is not a reason.
- Own devices, test data and rows from a pattern the user switched off never corroborate.
- Name the innocent causes before choosing the level: handover, tunnel, mesh node, car hotspot, commuters
  on the same road, address rotation, a phone's own oscillator, doze.

## 4. Unknown is not evidence

- A missing, stale or repeated reading is *unknown*. It neither raises nor clears a finding. Check
  `isMeasuredRssi` before any signal rule.
- A gap in observation is not a disappearance: scan throttling, doze, a paused radio and a service restart
  all look like one. Compare only observations made under the same conditions.
- "New here" needs a baseline that was loaded and old enough. Nothing is "never seen" just after a start.
- "Followed" needs real motion and fixes accurate enough to separate the places (`DistinctPlaces`).
- An identity is only as good as its key. Never merge BLE devices across addresses by name, type or maker.

## 5. Where a miss costs more than a false alarm

Interception, forensics, trackers that follow, jamming and spoofing. For these:

- Record weak evidence at a low level instead of dropping it.
- Never silence them because of a name, a place or a familiar brand: the other side chooses its name. An
  evil twin called "xfinitywifi" must still alert. That is why a false-positive score that rests only on
  what the transmitter controls is capped at 0.75, below the 0.8 at which alerts stop.
- The app's own precision rules never quiet CRITICAL or behavioural findings, or types with impact 1.5 or
  more. The exceptions are documented policy: the user's notification settings, Quiet trackers, the user's
  own devices, and routine radio traffic at LOW or INFO.

For infrastructure (toll readers, traffic sensors, fleet vehicles) and consumer devices it is the other way
round: record them, keep them low, post them quietly.

## 6. One condition, one row, one alert

Repeats are the most common noise and the cheapest to fix, because merging loses nothing.

- One row per device, or per episode for a condition without an address. A repeat updates last seen, count
  and text; it never vanishes.
- Alert on a new row or a raised level, not because a cooldown ran out.
- Define when an episode ends. A detector must be able to recover from a wrong estimate: `GnssClockAnalyzer`
  once reported the same false clock step every five minutes because it could never relearn the rate.
- A later, weaker report never lowers the row.

## 7. Say only what was measured

- Describe the observation, then the possible explanation, then what would settle it. "Possible" belongs in
  the title when the level is MEDIUM or below.
- Do not name what the phone cannot see: no cipher for a 2G downgrade without modem data, no deauth attack
  without deauth frames, no vendor for an ultrasonic tone, no spectrum from Wi-Fi scans.
- Counts and durations in the text are measured values. If only a lower bound is known, say "at least".
- Give the innocent explanation when there is a common one.

## 8. Changing sensitivity

**Raising it** (new pattern, lower threshold): state the expected false matches, add negative tests for the
closest innocent devices, and rate by section 2.

**Lowering it** (higher threshold, lower level, suppressed or merged report): ask the owner first, unless the
request already named that change. Try these in order and stop at the first that works:

1. Fix a wrong measurement or a stuck state.
2. Merge repeats into one row.
3. Correct the wording or the level.
4. Post it quietly.
5. Require a second fact, and let the finding still count as support for others.
6. Raise the threshold or drop the report.

Every lowering change carries a comment at the change:

```kotlin
// Detection-lowering change, justification: <what was seen, how often, on what data>.
// Still reported: <the real threat and the rule that catches it>.
// Can be missed: <what this no longer finds>.
```

If "Can be missed" is empty, it has not been thought through. Repeat that list in the pull request.

- Decide on data, not on one annoying alert: say how many rows, over what time, and how many had an innocent
  cause. Unlabelled rows are not false positives; write "cause unknown".
- A slider's default must reproduce the built-in constant exactly (`ThresholdMapping`). Presets shift
  sensitivity; they never change what a level means.
- Never tune to one phone, one city or one drive without saying so in the comment.

## 9. Evidence for the change

- Keep the rule in a pure object with time passed in, and test that object, never a copy of the rule.
- Every rule has these tests: the real threat reports at the intended level; the closest innocent case does
  not reach it; unknown or missing input; the value just below and at the threshold; a repeat does not make a
  second row; recovery after the condition ends.
- A fix for a false alarm starts with a test that reproduces it on the old code, and keeps a test showing
  that the real threat still reports.
- For BLE and Wi-Fi matching, replay a capture through `CaptureRegressionHarness`. Fixtures are synthetic or
  redacted; never commit a real drive.
- Say what was checked on a device and what was only unit tested.

## 10. Before opening the pull request

- [ ] What was measured, and the most likely innocent cause
- [ ] Evidence class and level (section 2); score inside the band
- [ ] Behaviour with missing data, after a restart, in doze, while driving
- [ ] Row key, end of the episode, when it alerts again
- [ ] Toggle in `DetectionSettingsGate`, preset membership, slider mapping if there is one
- [ ] Text claims nothing that was not measured
- [ ] Tests of section 9
- [ ] For a lowering change: owner's approval, comment, "Can be missed" in the pull request
- [ ] No new transmission, and no address, name or position in a log line
