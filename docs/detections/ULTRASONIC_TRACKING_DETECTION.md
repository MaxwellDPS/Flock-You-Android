# Ultrasonic Tracking Beacon Detection System

## Table of Contents

1. [Overview](#1-overview)
2. [Detection Methods](#2-detection-methods)
3. [Known Tracking Systems](#3-known-tracking-systems)
4. [False Positive Sources](#4-false-positive-sources)
5. [Threat Scoring System](#5-threat-scoring-system)
6. [Real-World Sources](#6-real-world-sources)
7. [Runbook: Responding to Detections](#7-runbook-responding-to-detections)
8. [Privacy Impact Reference](#8-privacy-impact-reference)
9. [Known Limitations](#9-known-limitations)
10. [Mitigation Advice](#10-mitigation-advice)

---

## 1. Overview

### What is Ultrasonic Cross-Device Tracking?

Ultrasonic cross-device tracking is a surveillance technology that uses inaudible high-frequency audio signals (typically 17.5-22 kHz) to link and track users across multiple devices. These signals, embedded in TV commercials, web advertisements, or retail environments, are picked up by apps on your phone, tablet, or laptop that have microphone access.

### How It Works

1. **Beacon Emission**: A TV commercial, digital ad, or retail speaker emits an ultrasonic tone (inaudible to humans but detectable by device microphones)
2. **App Listening**: Apps with microphone permissions (often hidden in games, flashlight apps, or utility apps) continuously listen for these tones in the background
3. **Device Linking**: When the tone is detected, the app reports back to tracking servers, linking your phone to what you watched or where you visited
4. **Data Aggregation**: Multiple devices in the same household are linked together, building a comprehensive profile

### Cross-Device Tracking Flow

The following diagram illustrates how ultrasonic cross-device tracking works in practice:

```mermaid
sequenceDiagram
    participant TV as TV/Speaker
    participant Beacon as Ultrasonic Beacon
    participant Phone as Phone App
    participant Server as Tracking Server
    participant Ads as Ad Network

    TV->>Beacon: Plays commercial with embedded beacon
    Beacon->>Phone: Ultrasonic signal (18-21 kHz)
    Note over Beacon,Phone: Inaudible to humans
    Phone->>Phone: App with mic permission detects signal
    Phone->>Server: Sends Device ID + Beacon ID
    Server->>Server: Links TV viewer to phone owner
    Server->>Ads: Shares cross-device identity
    Ads->>Phone: Serves targeted ads
    Ads->>TV: Attributes conversion to TV ad
```

### Privacy Implications

- **Cross-Device Tracking**: Links your phone, tablet, laptop, and smart TV into a single identity profile
- **De-anonymization**: Can link anonymous web browsing to your real identity through your phone
- **Location History**: Tracks store visits, time spent in specific aisles, and movement patterns
- **Ad Attribution**: Determines which TV ad led to a purchase on your phone
- **Household Mapping**: Identifies all devices in your home and links them to household members

### History: The SilverPush Controversy

**2015-2017: SilverPush Scandal**
- SilverPush Technologies (India) embedded ultrasonic tracking SDK in 200+ Android apps
- Apps would silently listen for TV commercial beacons without user knowledge
- Federal Trade Commission (FTC) sent warning letters to app developers in 2016
- Center for Democracy & Technology (CDT) filed complaints with the FTC

**2017: Vizio Smart TV Settlement**
- Vizio's Inscape software collected viewing data from 11 million TVs without consent
- FTC and New Jersey AG reached $2.2 million settlement
- Established precedent that covert viewing data collection is deceptive

**2017: Alphonso Investigation**
- New York Times investigation revealed Alphonso SDK in 1,000+ apps including children's games
- Apps like "Honey Quest" and "Pool 3D" were found to be listening for TV audio fingerprints
- Led to increased FTC scrutiny of TV attribution services

---

## 2. Detection Methods

Ultrasonic detection is **disabled by default** because it uses the microphone. It runs only when all of these hold: the build has the `OEM_FEATURE_ULTRASONIC_ENABLED` flag, the user has switched it on in Privacy settings (`ultrasonicDetectionEnabled`), and the user has acknowledged the consent dialog (`ultrasonicConsentAcknowledged`) (`service/SubsystemManager.kt`, `service/ServiceSettingsCollectors.kt`; `enableUltrasonicDetection` in `data/DetectionSettings.kt` is derived from the same three). Audio is analysed in memory only: each frame is zeroed with `SecureMemory.clear` as soon as its spectrum has been taken, and nothing is written to disk or sent off the device; only frequency, level and timing figures are kept. (Older versions encrypted each frame with a per-scan Android Keystore key; `security/LegacyAudioKeySweep.kt` deletes any leftover `secure_audio_buffer_` keys once per process.) Carriers are stored as device type `ULTRASONIC_BEACON`, the jammer signature as `ULTRASONIC_JAMMER` (impact factor 1.0 for both, `detection/ImpactFactors.kt`), protocol `AUDIO`.

The detector does not identify who emits a signal. There is no table of vendor frequencies: a carrier is described only by what is measured (frequency, level, on/off timing, tones, modulation, where it was heard).

### Detection Pipeline Overview

The system uses a multi-stage pipeline to detect and classify ultrasonic carriers:

```mermaid
flowchart LR
    A[Audio Input<br/>5 s scan] --> B[Spectrum Analysis<br/>per frame]
    B --> C[Frame Tracking<br/>signals in the scan]
    C --> D[Carrier Tracking<br/>across scans]
    D --> E[Classification +<br/>Likelihood Scoring]
    E --> F{Report Decision}
    F -->|>=80| G[CRITICAL]
    F -->|60-79| H[HIGH]
    F -->|40-59| I[MEDIUM]
    F -->|<40| J[Not reported]

    style A fill:#e1f5fe
    style B fill:#e1f5fe
    style C fill:#e1f5fe
    style D fill:#fff3e0
    style E fill:#fff3e0
    style F fill:#fce4ec
    style G fill:#ffcdd2
    style H fill:#ffe0b2
    style I fill:#fff9c4
    style J fill:#e8f5e9
```

Each level drops one step when the false-positive likelihood is above 40 (see [Alert Thresholds](#alert-thresholds)). The microphone-jammer check runs beside this pipeline on the same frames (see [Microphone Jammer Signature](#microphone-jammer-signature)).

| Step | File |
|------|------|
| Capture (source, sample rate, capture health) | `service/UltrasonicCapture.kt`, `service/UltrasonicDetector.kt` |
| Spectrum per frame | `service/UltrasonicSpectrum.kt` |
| Per-bucket floor of this microphone | `service/UltrasonicMicResponse.kt` |
| Frame-by-frame signals in one scan | `service/UltrasonicFrameAnalysis.kt` |
| Coded-signal fingerprint | `service/UltrasonicFingerprint.kt` |
| Tracking, classification, scoring (`UltrasonicBeaconLogic`) | `service/UltrasonicDetectorAnalysis.kt` |
| Per-scan handling and reports | `service/UltrasonicDetectorScanProcessing.kt` |
| Wording | `service/UltrasonicDetectorDescriptions.kt` |
| Microphone-jammer signature | `service/UltrasonicJammerLogic.kt` |
| Stored-row recurrence and escalation | `service/UltrasonicRecurrencePolicy.kt` |

### Frequency Detection Range

The analysed band is **17,500-22,000 Hz** with default settings, capped at the Nyquist limit of the capture rate (`detection/config/ThresholdMapping.kt`):

```kotlin
// From ThresholdMapping.kt
const val ULTRASONIC_BUILTIN_THRESHOLD_DB = 20.0
const val ULTRASONIC_BUILTIN_LOW_HZ = 17_500
const val ULTRASONIC_BUILTIN_HIGH_HZ = 22_000
const val ULTRASONIC_MIN_BAND_HZ = 500
```

The frequency-range sliders (`UltrasonicThresholds.frequencyRangeStart`, default 18,000, and `frequencyRangeEnd`, default 22,000) shift these edges by the slider's distance from its default: low = 17,500 + (start - 18,000), high = 22,000 + (end - 22,000), high capped at Nyquist, and the band never narrower than 500 Hz. The upper slider ends at 22,000 Hz, so in the app the upper edge can only be lowered, not raised. Changing the band resets the noise floor and the learnt per-bucket floor.

### Beacon Frequency Spectrum

The detector has **no frequency-to-vendor table**. No source cited in this repository gives an emission frequency for any vendor, and frequencies are configurable in practice, so a carrier at a given frequency is never attributed to a company. Every 100 Hz bucket of the analysed band is treated the same way.

### Spectrum Analysis

Each 4096-sample frame is analysed by `UltrasonicSpectrum.analyze` (`service/UltrasonicSpectrum.kt`):

1. A **Hann window** is applied so a strong tone does not leak into every other bin.
2. **Every DFT bin** in the analysed band is evaluated (each with a Goertzel recurrence), not just a fixed grid of frequencies. Levels are in **dBFS**: a full-scale sine reads 0 dB regardless of frame length.
3. Bins are grouped into **100 Hz buckets**; the strongest bin of each bucket is kept, and its frequency is refined by parabolic interpolation so the real tone frequency can be tracked. Its **prominence** (how far it stands above the median bin of its own bucket) tells a tone (prominence >= 15 dB, `TONAL_PROMINENCE_DB`) from noise filling the bucket.
4. The **median bin level** across the band is the noise-floor estimate. The median ignores the few bins a beacon occupies, so the floor follows the room, not the signal. The detector smooths it (90% previous, 10% new) after a warm-up of 10 frames in which the quietest median is used. Silent and clipped frames do not move it.
5. **Per-bucket floor** (`UltrasonicMicResponse`): phone microphones roll off toward the top of the band, so each bucket's floor is learnt as an offset from the band median (learn rate 0.02 per frame, capped at ±12 dB). Buckets whose strongest bin is a tone, and buckets within 300 Hz of a tone in the same frame, are not learnt from. The offsets are kept in memory only and reset when the band, audio source or sample rate changes.

A bucket counts as on in a frame when its peak is more than the detection threshold above its own floor (band floor + learnt offset). Leakage of one tone into the neighbouring bucket is removed before tracking.

### FFT Configuration

```kotlin
// From UltrasonicCapture.kt / DetectionConstants.Ultrasonic
val SAMPLE_RATES = listOf(48_000, 44_100)   // 48 kHz first, 44.1 kHz fallback
const val FFT_SIZE = 4096                    // 85 ms at 48 kHz, 93 ms at 44.1 kHz
const val BUCKET_HZ = 100
```

- **Audio source**: tried in the order UNPROCESSED (only if the device reports `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED`), VOICE_RECOGNITION, MIC, each at 48 kHz then 44.1 kHz. The configuration that worked last time is tried first.
- **Bin width**: `sampleRate / FFT_SIZE`, about 11.7 Hz at 48 kHz and 10.8 Hz at 44.1 kHz.
- **Scan timing**: a 5 s scan followed by a 20 s pause by default (`ultrasonicScanDurationSeconds` / `ultrasonicScanIntervalSeconds` in `data/ScanSettings.kt`; limited to 3-15 s and 15-120 s). Frames are read back to back. The microphone listens only in these windows, so a single short burst that falls between two scans is missed.
- **Capture health** (`UltrasonicCapture.ScanHealth`), judged per scan:
  - **SILENT**: at least 90% of frames are all zeros (Android has muted the microphone for the app). The scan is not analysed and the status says so.
  - **CLIPPING**: at least 50% of frames clip (at least 0.1% of samples at or above 32,760). Clipped frames are skipped; the rest of the scan is analysed and the issue is shown.
  - Within a scan only a clipped frame is *unknown*; an all-zero (muted) frame is silent. A tone is carried across a run of unknown frames (at most about half a second) only when it is a narrow tone in the nearest known frames on both sides (and on in the frame before that), so clipping does not cut a steady tone into pulses or end a burst early.
  - **FAILED**: no frames, or 3 read errors in one scan.
  - **OK** otherwise.

### Signal-to-Noise Thresholds

```kotlin
// From ThresholdMapping.kt
const val ULTRASONIC_BUILTIN_THRESHOLD_DB = 20.0  // dB above the bucket's noise floor
```

A peak must stand **20 dB above its bucket's noise floor** to count. The amplitude slider (`UltrasonicThresholds.minAmplitude`, default -35) is relative: the threshold becomes 20 dB + (setting - (-35)), limited to 6-60 dB. Default sliders give exactly 20 dB and 17,500-22,000 Hz.

Later in the analysis a carrier's mean level above its bucket floor is used again: at least 30 dB (`STRONG_SNR_DB`) adds to the likelihood, below 25 dB (`WEAK_SNR_DB`) adds to the false-positive estimate.

### Persistence Requirements

```kotlin
// From DetectionConstants.Ultrasonic
const val MIN_FRAMES_PER_SCAN = 3            // frames to count as heard in a scan
const val MIN_ACTIVE_MS_TO_CONFIRM = 1_000L  // measured on-time inside one scan
const val MIN_SCANS_TO_CONFIRM = 5           // or heard in this many scans
const val BEACON_EXPIRY_MS = 120_000L
const val ANOMALY_COOLDOWN_MS = 60_000L
const val RECURRENCE_ALERT_GAP_MS = 30 * 60_000L
```

- A signal counts as **heard in a scan** when it is on in at least 3 frames.
- A carrier is **confirmed** when it was on for at least 1,000 ms within one scan (so a burst of a few seconds is confirmed in the scan that caught it), or when it was heard in at least 5 scans.
- A confirmed carrier is reported only if its tracking likelihood is at least 40 and its false-positive likelihood is at most 60 (`UltrasonicBeaconLogic.decide`). Otherwise the timeline notes once why it was not reported; it is re-evaluated on every later scan it is heard in, so it can still be reported or escalated later.
- The same kind of report for the same carrier is emitted at most once per minute; a report held back by the cooldown is retried on the next scan. Carriers not heard for 2 minutes are dropped from the live list.
- A carrier already stored is not alerted again if it returns within 30 minutes (its row's last-seen time and count are updated); after 30 minutes of silence, measured from when it was last heard (not last reported), it alerts again if its level is HIGH or CRITICAL. A stored row is raised (and alerts if HIGH or above) when the new report is a higher level, becomes "following you", or a plain carrier turns out to be continuous (`service/UltrasonicRecurrencePolicy.kt`).

### Modulation Pattern Detection

Across scans a signal joins a tracked carrier only when it shares a bucket and has the same shape (`sameShape`): wideband energy joins only wideband energy and a tone only a tonal carrier, a sweep only a sweep, and tone sets join a tone or another set only through a shared measured tone. Two carriers with different measured codings on one frequency stay apart. A burst of noise therefore cannot swallow a later tone. When several carriers qualify, the one with most shared buckets, then the most recently heard, wins.

Within a scan, `UltrasonicFrameAnalysis` follows each bucket frame by frame. Buckets within 1,500 Hz of each other that are on within 2 frames of each other are linked into one signal; a bucket on for (nearly) the whole scan is a carrier of its own. Per signal it measures: member buckets, tone frequencies, peak and mean level, level and frequency spread, active and total frames, on-runs (bursts) and gaps, the share of frames whose peak was a tone, and the modulation:

| Modulation | What is measured |
|------------|------------------|
| **None observed** | One tone |
| **Alternating tones** | Two or more tones, the strongest switching between them at least twice, rarely together (frequency-shift pattern) |
| **Swept frequency** | The peak moves mostly one way: steps of at least 20 Hz, at least 3 steps, 70% in one direction, over at least 200 Hz, with the buckets on in a frame next to each other (within 500 Hz). The sweep rate is reported |
| **Several tones at once** | Two or more tones sounding together |
| **Wideband energy** | Mostly non-tonal energy across several buckets at once (hiss, friction, jingling metal) |

Keying faster than about one frame, phase modulation and the data a signal carries are not resolved.

**Fingerprint** (`service/UltrasonicFingerprint.kt`). For alternating or simultaneous tones heard in at least 6 frames of a scan, the detector records a fingerprint: the tone set (rounded to 50 Hz), the symbol duration (rounded to 50 ms; not resolved for symbols shorter than about 1.5 frames) and, when a symbol sequence of 4-64 symbols is seen to repeat, that sequence. It is a description of the signal's shape, not a decoder: no vendor framing or payload is known or guessed. Swept signals are not fingerprinted. The fingerprint becomes the carrier's identity (`emitterId`) and the key of its stored row, so two differently coded signals on one frequency are kept apart. The places a fingerprinted signal with a measured symbol duration was heard at are kept **in memory only** for 24 hours (at most 64 fingerprints), so the same fingerprint heard again elsewhere can be linked. The retention period applies to them, to the anomaly list and timeline and to the places of tracked carriers; every purge path (clear history, quick wipe, screen-lock purge, nuke, leaving ephemeral mode) clears all of it and the mirrored copy the UI reads (`UltrasonicDetector.clearHistory` / `pruneOlderThan`, `syncUltrasonicMirror` in `ServiceDataPurge.kt`).

### Frequency Stability Analysis

A single tone is called stable when its measured frequency spreads by no more than 10 Hz (`FREQUENCY_STABILITY_TOLERANCE_HZ`), within the scan and from scan to scan. For a multi-tone signal only the in-scan spread is used (its strongest tone may change between scans). Swept and wideband signals are never called stable. A stable tone adds to the tracking likelihood; a wandering one adds to the false-positive estimate.

```kotlin
// From DetectionConstants.Ultrasonic
const val FREQUENCY_STABILITY_TOLERANCE_HZ = 10
```

### Microphone Jammer Signature

Ultrasonic "recording blockers" drive transducers hard, usually above 24 kHz. `UltrasonicJammerLogic` looks for the part of that a phone can capture. It needs **48 kHz capture**; at 44.1 kHz the check is skipped and the status gives the reason.

- Per frame it compares the median level of the **top band** (22 kHz to Nyquist - 200 Hz) with a **reference band** (18-21 kHz).
- A frame carries the signature when the top band stands at least 20 dB above the reference beyond this device's learnt tilt (the tilt is capped at 10 dB so learning cannot hide a jammer, and the contrast must be at least 6 dB in any case).
- A scan carries it when at least 80% of at least 20 analysed frames do. It is reported after **2 such scans** in one episode; an episode ends after 3 scans without the signature.
- A steady rise of the 1-8 kHz audible band by at least 10 dB over its earlier level (frame-to-frame spread at most 4 dB) corroborates it when it is measured in 2 of those scans. Without an earlier level, as when scanning starts next to a running jammer, it cannot corroborate. The report is **LOW** without corroboration and **MEDIUM** with it, so it never alerts by itself.
- It is a signature, not an identification: any strong emitter that fills 22-24 kHz looks the same. An emitter wholly above the capture band, or one strong enough to clip the microphone (shown as a capture issue), is not seen.

Reported as "Possible Microphone Jammer" (device type `ULTRASONIC_JAMMER`, method `ULTRASONIC_MIC_JAMMER`), toggled by the Microphone Jammer Signature pattern.

---

## 3. Known Tracking Systems

The systems below are background on how ultrasonic tracking has been deployed. **The app does not recognise or name any of them.** It reports what it measures; a report's wording never attributes a carrier to a company. Frequencies sometimes quoted for these systems are not used by the detector and are omitted here because no source in this repository confirms them.

### SilverPush

**Manufacturer**: SilverPush Technologies (India)

**History & Status**:
- SDK was embedded in Android apps that listened for beacons in TV commercials (2015-2017)
- FTC sent warning letters to developers in 2016
- Supposedly discontinued after regulatory pressure

**Privacy Impact**: Cross-device linking - connects your phone to TV ads you've been exposed to

---

### Alphonso

**Manufacturer**: Alphonso Inc (US)

**History & Status**:
- Found in 1,000+ apps including children's games
- New York Times investigation in December 2017

**Apps Found In**: Games like "Honey Quest", "Pool 3D", and various utility apps

**Privacy Impact**: Viewing habits - fingerprints TV audio to track shows and ads you watch. Audio fingerprinting of ordinary TV sound does not need an ultrasonic carrier at all, so it may leave nothing this detector can hear.

---

### LISNR

**Manufacturer**: LISNR Inc (US)

**Legitimate Uses**: Proximity payments, ticketing, event check-in

**Privacy Concern**: While LISNR has legitimate uses, the same kind of data-over-sound technology can enable covert cross-device tracking

---

### Shopkick

**Manufacturer**: Shopkick

**Mode**: In-store presence detection for a shopping rewards app

**User Consent**: Usually opt-in for a loyalty rewards program

**Privacy Impact**: Location tracking - store visits

---

### Signal360

**Manufacturer**: Signal360 (US)

**Mode**: Location-based advertising in venues such as malls and airports

**Privacy Impact**: Location verification for targeted advertising

---

### Samba TV / Inscape

**Manufacturer**: Samba TV / Inscape (Vizio)

**Mode**: Automatic Content Recognition (ACR) on smart TVs

**Legal Status**: Vizio paid a $2.2M FTC settlement in 2017 for collecting viewing data without consent

**Privacy Impact**: Tracks what is shown on the TV. ACR works on the TV's own picture and sound and does not need an ultrasonic carrier, so it is usually invisible to this detector; disable it in the TV's settings (see [Step 4](#step-4-home-tv-tracking-mitigation)).

---

### Additional Known Systems

Other companies have offered TV content recognition, viewership measurement and ad attribution (for example Zapr, TVision, Realeyes, Data Plus Math). Not all of them use ultrasonic signals, and the app does not detect any of them by name.

---

## 4. False Positive Sources

Many ordinary devices emit near-ultrasonic sound. The app has no list of such devices and does not name them; it scores the measured shape of each signal instead (see [How the System Filters False Positives](#how-the-system-filters-false-positives)). The sources below are background for judging a report.

### False Positive Decision Tree

This is how the detector decides whether a confirmed carrier is reported (`UltrasonicBeaconLogic.analyze` / `decide`):

```mermaid
flowchart TD
    A[Signal in a scan] --> B{On in >= 3 frames?}
    B -->|No| X[Ignored this scan]
    B -->|Yes| C{Confirmed?<br/>>= 1 s on in one scan<br/>or heard in >= 5 scans}
    C -->|No| W[Keep tracking]
    C -->|Yes| D{Tracking likelihood >= 40?}
    D -->|No| E[Not reported<br/>e.g. wideband noise, capped at 39]
    D -->|Yes| F{False-positive likelihood > 60?}
    F -->|Yes| G[Not reported<br/>likely noise]
    F -->|No| H[Reported]
    H --> I{False-positive likelihood > 40?}
    I -->|Yes| J[Level lowered one step]
    I -->|No| K[Level from likelihood]

    style A fill:#e3f2fd
    style E fill:#ffcdd2
    style G fill:#ffcdd2
    style H fill:#c8e6c9
    style J fill:#fff9c4
```

### CRT Monitors (15,700 - 15,800 Hz)

Older CRT TVs and monitors whine at their horizontal scan rate, about 15.75 kHz. That is below the default analysed band (17.5 kHz and up), so it is not seen unless the lower edge is moved down.

### LCD Backlight PWM (20,000 - 25,000 Hz)

LCD displays use PWM (Pulse Width Modulation) to control backlight brightness, which can emit ultrasonic frequencies. Such a steady, unmodulated tone scores as a plain tone (see below).

### Switching Power Supplies (20,000 - 100,000 Hz)

Common sources include:
- Laptop chargers
- USB power adapters
- Phone chargers
- Computer power supplies

These typically produce a steady tone without modulation.

### HVAC Ultrasonic Humidifiers (20,000 - 25,000 Hz)

Ultrasonic humidifiers run a transducer continuously; what leaks into the audible-to-ultrasonic band is typically steady. A steady carrier present for five minutes is reported as "Continuous Ultrasonic Carrier" only if that pattern is switched on (it is off by default).

### Dog/Pest Deterrents (18,000 - 25,000 Hz)

These devices intentionally emit ultrasonic tones to deter animals, continuous or pulsed, and overlap the band beacons use. A pulsed deterrent has the same measured shape as a repeating beacon and can be reported as one.

### Fluorescent Lights (20,000 - 40,000 Hz)

Electronic ballasts can generate ultrasonic tones, usually steady.

### How the System Filters False Positives

Every signal gets a false-positive likelihood (0-100) from measured traits (`UltrasonicBeaconLogic.analyze`):

| Trait | Effect |
|-------|--------|
| Energy without a distinct tone (wideband, or under 50% of frames tonal) | +40; and its tracking likelihood is capped at 39, so it is never reported |
| Frequency wanders by more than 10 Hz (not swept, not wideband) | +20 |
| Steady tone with no modulation seen | +20 ("a plain tone carries no data and is also produced by electronics") |
| Weak: under 25 dB above its bucket floor | +10 |
| Level varies irregularly (spread over 6 dB) and not pulsed or a burst | +15 |
| Only heard briefly (not confirmed in one scan and fewer than 5 scans) | +10 |
| Coded (alternating, swept or multiple tones) | -25 |
| Following you (3+ places in one continuous sighting) | -30 |
| Places linked by fingerprint | -15 |
| Pulsed | -10 |

Above 60 the carrier is not reported; above 40 its level is lowered one step. Before analysis, clipped and silent frames are discarded, leakage of a tone into the neighbouring bucket and keying splatter are removed, and each bucket is judged against its own learnt floor.

---

## 5. Threat Scoring System

### Threat Scoring State Diagram

The following state diagram shows how a carrier moves from first being heard to a report:

```mermaid
stateDiagram-v2
    [*] --> HEARD: On in >= 3 frames of a scan
    HEARD --> CONFIRMED: >= 1 s on in one scan<br/>or heard in 5 scans
    HEARD --> EXPIRED: Not heard for 2 min

    CONFIRMED --> NOT_REPORTED: Likelihood < 40<br/>or false-positive > 60
    NOT_REPORTED --> CONFIRMED: Re-evaluated next scan

    CONFIRMED --> MEDIUM: Likelihood 40-59
    CONFIRMED --> HIGH: Likelihood 60-79
    CONFIRMED --> CRITICAL: Likelihood >= 80

    MEDIUM --> HIGH: More evidence
    HIGH --> CRITICAL: Heard at 3+ places<br/>while moving

    CRITICAL --> ALERT_TRIGGERED: User notification
    HIGH --> ALERT_TRIGGERED: User notification

    note right of CRITICAL
        Reached only by following:
        without it the likelihood
        is capped at 79
    end note

    note left of MEDIUM
        Stored and listed,
        no notification
    end note
```

Levels drop one step when the false-positive likelihood is above 40.

### Tracking Likelihood Calculation

The system calculates a **tracking likelihood** (0-100) from measured traits only (`UltrasonicBeaconLogic.analyze` in `service/UltrasonicDetectorAnalysis.kt`):

```kotlin
var score = 20f
if (beacon.confirmed) score += 10f                 // >= 1 s in one scan, or 5 scans
if (stable) score += 10f                           // frequency within 10 Hz
if (snr >= STRONG_SNR_DB) score += 5f              // >= 30 dB above bucket floor
if (beacon.detectionCount >= 3) score += 5f
if (durationMs >= 60_000L) score += 5f
if (pulsed && !wideband) score += 8f
if (shortBurst && !wideband) score += 10f
if (coded) score += 20f                            // alternating, swept or multi-tone
score = score.coerceAtMost(79f)
if (wideband) score = score.coerceAtMost(TRACKING_LIKELIHOOD_LOW - 1f)   // 39
if (placesByFingerprint) {
    score = (score + 20f).coerceAtMost(TRACKING_LIKELIHOOD_HIGH - 1f)     // 79
} else if (following) {
    score += 35f
}
```

Without "following you" the likelihood never exceeds 79, so a CRITICAL level needs the same carrier heard at three or more separate places within one continuous sighting.

### Alert Thresholds

```kotlin
// From UltrasonicDetector.kt
internal const val TRACKING_LIKELIHOOD_HIGH = 80f    // CRITICAL confidence
internal const val TRACKING_LIKELIHOOD_MEDIUM = 60f  // HIGH confidence
internal const val TRACKING_LIKELIHOOD_LOW = 40f     // MEDIUM confidence; below: not reported
internal const val FALSE_POSITIVE_SUPPRESS = 60f
internal const val FALSE_POSITIVE_DOWNGRADE = 40f
```

| Likelihood | Level | Action |
|------------|-------|--------|
| >= 80 | **CRITICAL** | Notification |
| 60-79 | **HIGH** | Notification |
| 40-59 | **MEDIUM** | Stored and listed, no notification |
| < 40 | - | Not reported |

Each level drops one step (CRITICAL to HIGH, HIGH to MEDIUM, MEDIUM to LOW) when the false-positive likelihood is above 40; above 60 nothing is reported. The in-app timeline shows the same level as the stored detection (`AnomalyConfidence.toThreatLevel()`). The jammer signature is LOW, or MEDIUM when corroborated.

The stored threat score is the tracking likelihood the level was decided from, moved into the decided level's score band (`ThreatScoring.alignScore`); the jammer finding has no likelihood and uses its base score, moved the same way. The base scores of the report types (`UltrasonicAnomalyType.baseScore`) are:

| Report (display name) | Detection method | Base score | When |
|-----------------------|------------------|-----------:|------|
| Ultrasonic Carrier Following You | `ULTRASONIC_CROSS_DEVICE` | 85 | Same carrier at 3+ places at least 100 m apart in one continuous sighting |
| Coded Ultrasonic Signal | `ULTRASONIC_TRACKING_BEACON` | 80 | Alternating, swept or simultaneous tones |
| Short Ultrasonic Burst | `ULTRASONIC_AD_BEACON` | 70 | A burst that ended inside the scan, not repeating, heard in at most 2 scans, at most 10 s on in total |
| Repeating Ultrasonic Beacon | `ULTRASONIC_RETAIL_BEACON` | 65 | Pulsed (3+ on-runs in a scan) or a burst that keeps returning |
| Continuous Ultrasonic Carrier | `ULTRASONIC_CONTINUOUS` | 60 | Steady (on in at least 90% of frames) for 5 minutes or more; an extra report beside the carrier's own |
| Near-Ultrasonic Carrier | `ULTRASONIC_UNKNOWN` | 60 | A confirmed carrier with none of the above |
| Possible Microphone Jammer | `ULTRASONIC_MIC_JAMMER` | 45 | See [Microphone Jammer Signature](#microphone-jammer-signature) |

Classification order is: following, short burst, coded, pulsed, else unknown (`UltrasonicBeaconLogic.classify`).

**Settings toggles (`UltrasonicPattern` in `data/DetectionSettings.kt`).** Short Ultrasonic Bursts (`AD_TRACKING`, on), Repeating Ultrasonic Beacons (`RETAIL_ANALYTICS`, on), Ultrasonic Source Following You (`CROSS_DEVICE_LINKING`, on), Continuous Ultrasonic Carriers (`CONTINUOUS_MONITORING`, off by default) and Microphone Jammer Signature (`MIC_JAMMER`, on). Coded Ultrasonic Signal and Near-Ultrasonic Carrier have no toggle and are reported whenever ultrasonic detection is on (`DetectionSettingsGate.ultrasonicAnomalyPattern`).

### Cross-Location Detection Boost

The strongest indicator is the **same carrier heard at several separate places** (fixes within 100 m are one place):

```kotlin
// From UltrasonicBeaconLogic.analyze
val severalPlaces = locations >= FOLLOWING_MIN_LOCATIONS          // 3
val placesByFingerprint = severalPlaces && beacon.recalledPlaces &&
    /* this sighting alone has fewer than 3 places */
val following = severalPlaces && !placesByFingerprint

if (placesByFingerprint) score = (score + 20f).coerceAtMost(79f)
else if (following) score += 35f
```

- **Following** (one continuous sighting while you move; tonal carriers only, wideband energy never earns it, since rustling or keys are heard wherever a person walks): +35, the report becomes "Ultrasonic Carrier Following You", and an already reported carrier is escalated.
- **Linked by fingerprint** (the same coded signal heard at other places earlier the same day): +20, kept below CRITICAL. This is weaker evidence: the same broadcast or the same installed system gives the same fingerprint at each place.
- Only fresh location fixes count; a stale fix is not added as a place.

### False Positive Penalty Factors

See the table in [How the System Filters False Positives](#how-the-system-filters-false-positives). Coded (-25), following (-30), fingerprint-linked places (-15) and pulsed (-10) reduce the false-positive likelihood.

---

## 6. Real-World Sources

### FTC Actions and Investigations

**SilverPush Warning Letters (2016)**
- https://www.ftc.gov/news-events/news/press-releases/2016/03/ftc-issues-warning-letters-app-developers-using-silverpush-code

**Vizio $2.2M Settlement (2017)**
- https://www.ftc.gov/news-events/news/press-releases/2017/02/vizio-pay-22-million-ftc-state-new-jersey-settle-charges-it-collected-viewing-histories-11-million

### Academic Research

**"On the Privacy Risks of Ultrasonic Beacons" - Mavroudis et al. (2017)**
- Published at IEEE European Symposium on Security and Privacy
- First comprehensive study of ultrasonic tracking in mobile apps
- Found SilverPush SDK in 234 Android apps
- https://ieeexplore.ieee.org/document/7961970

**"Ultrasonic Tracking: Privacy Analysis and Protection" - Arp et al. (2017)**
- Technical University of Braunschweig
- Developed detection and blocking techniques

### Privacy Advocacy Reports

**Center for Democracy & Technology (CDT)**
- Filed FTC complaint against SilverPush in 2015
- https://cdt.org/insights/cdt-files-ftc-complaint-against-silverpush/

**Electronic Frontier Foundation (EFF)**
- Coverage of ultrasonic cross-device tracking
- https://www.eff.org/deeplinks/2016/11/ultrasonic-cross-device-tracking

### News Coverage

**New York Times: "That Game on Your Phone May Be Tracking What You're Watching on TV" (2017)**
- Investigation into Alphonso SDK in mobile games
- https://www.nytimes.com/2017/12/28/business/media/alphonso-app-tracking.html

**Wired: "How to Stop Ultrasonic Signals from Tracking You" (2016)**
- https://www.wired.com/2016/11/block-ultrasonic-signals-didnt-know-tracking/

---

## 7. Runbook: Responding to Detections

### Step 1: Identify the Source

The report says what was measured, not who sent it. Use the report type to decide what to check:

**For Short Ultrasonic Bursts and Coded Ultrasonic Signals near a TV or speaker**:
1. Check if detection correlates with TV commercials or other media playing
2. Mute the TV - detection should stop within a scan or two
3. Use another phone with an ultrasonic detector app to cross-verify

**For Repeating Ultrasonic Beacons in a shop or venue**:
1. Note if detection happens near the entrance or a particular area
2. Check whether you have shopping or loyalty apps installed that use the microphone
3. Move away - the signal should drop

**For Continuous or Near-Ultrasonic Carriers at home**:
1. Switch off nearby electronics one at a time (TV, chargers, humidifier, displays)
2. A steady tone that stops with one of them came from it
3. Check smart TV settings for ACR options

### Step 2: Check App Permissions

Go to **Settings > Privacy > Microphone** and review which apps have access:

**Red Flags**:
- Games with microphone permission
- Flashlight apps with microphone permission
- Utility apps that don't need voice features
- Apps you don't recognize

### Step 3: Retail Store Expectations

If detected in retail environments:
- **With a shopping rewards app that uses the microphone**: may be expected behavior for that app
- **Without one**: another app may have an embedded SDK, or the signal may have another source
- A beacon only affects you if an app that listens for it has microphone access

### Step 4: Home TV Tracking Mitigation

If a carrier is heard at home while the TV is on, or you want to stop TV viewing data collection (ACR), switch it off in the TV:

**Samsung TVs**:
- Settings > Support > Terms & Policy > Viewing Information Services > **Disable**

**Vizio TVs**:
- Settings > System > Reset & Admin > Viewing Data > **Disable**

**LG TVs**:
- Settings > General > LivePlus > **Disable**

**Sony TVs**:
- Settings > Device Preferences > Samba Interactive TV > **Disable**

Menu paths differ between models and firmware versions.

### Step 5: Cross-Location Detection Response

**If "Ultrasonic Carrier Following You" is reported** (the same carrier heard at three or more places at least 100 m apart while you moved):

This is reported at HIGH or CRITICAL. Immediate actions:

1. **Check your belongings** for hidden devices that could emit sound
2. **Inspect your vehicle** (wheel wells, under seats, OBD port)
3. **Review installed apps** - look for apps you don't recognize
4. **Check app permissions** - Settings > Privacy > Microphone

Consider ordinary explanations too: a carrier from something you carry (your own headphones, a second phone, a laptop) follows you as well.

If you suspect stalking, **contact local authorities** and document detection times and locations.

---

## 8. Privacy Impact Reference

This section is background on the tracking ecosystem. The app does not see any of these data flows; it only hears carriers near the phone.

### Privacy Impact Data Flow

The following diagram shows how your data can flow through the tracking ecosystem:

```mermaid
flowchart TB
    subgraph YourDevices["Your Devices"]
        Phone[Phone]
        Tablet[Tablet]
        Laptop[Laptop]
        SmartTV[Smart TV]
    end

    subgraph Detection["Beacon Sources"]
        TVBeacon[TV Commercial Beacon]
        RetailBeacon[Retail Store Beacon]
        WebBeacon[Web Ad Beacon]
    end

    subgraph Trackers["Tracking Companies"]
        SDK[App SDK vendors]
        ACR[TV ACR providers]
    end

    subgraph DataFlow["Data Aggregation"]
        AdNetwork[Ad Networks]
        DataBrokers[Data Brokers]
        DSP[Demand-Side Platforms]
    end

    subgraph Output["End Users of Data"]
        Advertisers[Advertisers]
        Political[Political Campaigns]
        Insurance[Insurance Companies]
    end

    TVBeacon --> Phone
    RetailBeacon --> Phone
    WebBeacon --> Laptop

    Phone --> SDK
    SmartTV --> ACR

    SDK --> AdNetwork
    ACR --> AdNetwork

    AdNetwork --> DataBrokers
    DataBrokers --> DSP

    DSP --> Advertisers
    DataBrokers --> Political
    DataBrokers --> Insurance

    style YourDevices fill:#e3f2fd
    style Detection fill:#fff3e0
    style Trackers fill:#fce4ec
    style DataFlow fill:#f3e5f5
    style Output fill:#ffcdd2
```

### Household Mapping Visualization

```mermaid
flowchart TB
    subgraph Home["Your Household"]
        TV[Smart TV<br/>Emits beacon]

        subgraph Family["Family Devices"]
            YourPhone[Your Phone]
            SpousePhone[Spouse's Phone]
            KidTablet[Kid's Tablet]
            Laptop[Shared Laptop]
        end
    end

    TV -->|Same beacon| YourPhone
    TV -->|Same beacon| SpousePhone
    TV -->|Same beacon| KidTablet
    TV -->|Same beacon| Laptop

    subgraph Server["Tracking Server"]
        Link[Device Linker]
        Profile[Household Profile]
    end

    YourPhone --> Link
    SpousePhone --> Link
    KidTablet --> Link
    Laptop --> Link

    Link --> Profile

    Profile --> HouseholdData["Household Data:<br/>- # of people<br/>- Device types<br/>- Viewing habits<br/>- Purchase history<br/>- Political interests"]

    style TV fill:#ffcdd2
    style Profile fill:#f3e5f5
    style HouseholdData fill:#ffcdd2
```

### Cross-Device Tracking Implications

- Cross-device tracking links phone, tablet, laptop and smart TV
- De-anonymization can link anonymous browsing to a real identity
- Location history records store visits and time spent
- Ad attribution can tell which TV ad preceded a purchase
- Household mapping identifies the devices in a home

### Privacy Impact Classifications

| Impact Type | Description | Typical Uses |
|-------------|-------------|--------------|
| Cross-device linking | Links multiple devices to single identity | TV and web ad beacons |
| Viewing habits | Tracks TV shows, movies, and ads watched | TV attribution, ACR |
| Location tracking | Tracks physical location and movement | In-store and venue beacons |

### Household Mapping

Ultrasonic beacons can identify all devices in a household by:
1. Detecting when multiple devices hear the same beacon
2. Correlating device proximity over time
3. Building household profiles linking family members
4. Targeting ads to specific household segments

### De-anonymization Risks

Anonymous web browsing can be linked to real identity:
1. Beacon embeds unique ID in TV commercial
2. Your phone app detects the beacon
3. Advertising ID on phone is linked to beacon ID
4. Your "anonymous" web session on laptop is linked through shared IP
5. Real identity established through phone's advertising profile

### Data Broker Ecosystem

Tracking data flows through multiple intermediaries:
- TV attribution and measurement companies
- Data brokers
- Demand-side platforms (DSPs)
- Advertisers

Even after app uninstall, collected data persists with data brokers.

---

## 9. Known Limitations

### Microphone Hardware Limitations

- **Frequency Response**: Most phone microphones have reduced sensitivity above 18 kHz. The learnt per-bucket floor compensates for roll-off of the noise, not for a microphone that does not pass the signal at all
- **MEMS Microphone Variance**: Different microphone models and audio sources have varying ultrasonic sensitivity; whether a device passes 18-22 kHz on any source is device dependent. The status shows the source and sample rate in use
- **Case/Cover Interference**: Phone cases can attenuate ultrasonic frequencies
- **Overload**: A loud sound that clips the microphone makes those frames unusable; they are skipped and the status reports clipping

### Background Audio Access on Android

- **Android 9+**: Background apps have limited microphone access; when Android mutes the microphone for the app (privacy switch, another app holding the input, background restriction) the capture is all zeros, which the detector reports as "delivering silence" instead of a clean scan
- **Foreground Service Required**: Continuous monitoring requires foreground service
- **Battery Impact**: The duty cycle (a 5 s scan, then a 20 s pause by default) limits but does not remove the battery cost

### Frequencies Outside Detection Range

- **Below 17.5 kHz**: Not monitored with the default frequency-range setting
- **Above 22 kHz**: Not analysed for beacons; the upper frequency slider ends at 22 kHz
- **Above 24 kHz**: Never captured; the jammer check sees only what spills into 22-24 kHz

### Encrypted/Obfuscated Beacons

- **Spread Spectrum**: Energy spread across the band without a tone scores as wideband noise and is not reported
- **Fast keying**: Symbols shorter than about 1.5 frames (~130 ms) are not resolved; such signals show as several tones at once and are fingerprinted by tone set only
- **Phase modulation and payload**: Not measured; nothing is decoded
- **Low-Power Beacons**: Very quiet beacons may fall below detection threshold
- **Changing data**: An emitter that sends changing data keeps only its tone set and symbol duration in common from burst to burst

### Environmental Interference

- **High Ambient Noise**: Noisy environments may mask beacon signals
- **Multiple Overlapping Beacons**: Signals within 1,500 Hz that come and go together are grouped as one signal
- **Building Acoustics**: Some buildings may amplify/attenuate specific frequencies
- **Places**: "Following" needs location fixes; with location off or stale, places are not counted

---

## 10. Mitigation Advice

### Mitigation Decision Tree

Use this decision tree to determine the best mitigation strategy:

```mermaid
flowchart TD
    A[Ultrasonic Carrier Reported] --> B{Where detected?}

    B -->|Home| C{Smart TV on?}
    B -->|Retail Store| D{Shopping rewards app installed?}
    B -->|Several places| E[Check for stalking indicators]

    C -->|Yes| F[Disable TV ACR settings]
    C -->|No| G[Check app permissions]

    D -->|Yes| H[Expected - disable if unwanted]
    D -->|No| I[Another app may listen for it]

    I --> G

    G --> J{Found suspicious apps?}
    J -->|Yes| K[Revoke mic permissions<br/>or uninstall app]
    J -->|No| L[Use privacy browser<br/>+ DNS blocking]

    F --> M{Still detecting?}
    M -->|Yes| G
    M -->|No| N[Issue Resolved]

    K --> N
    L --> N

    E --> O{Following You<br/>reported?}
    O -->|Yes| P[Check belongings and vehicle<br/>Contact authorities if stalking suspected]
    O -->|No| Q[Monitor and document]

    style A fill:#e3f2fd
    style N fill:#c8e6c9
    style P fill:#ef5350,color:#fff
```

### App Permission Audit

1. **Review Microphone Permissions**:
   - Settings > Privacy > Microphone
   - Revoke access from apps that don't genuinely need voice features

2. **High-Risk App Categories** (often contain tracking SDKs):
   - Free games
   - Flashlight apps
   - QR code scanners
   - Weather apps
   - Battery optimizers
   - File managers

3. **Use Permission Managers**:
   - Android: App Ops or Permission Manager apps
   - Consider per-app microphone blocking

### Microphone Access Controls

**Grant Microphone Permission Only When Needed**:
- Use "Ask every time" option when available
- Revoke permission immediately after use
- Prefer apps that don't require microphone for core features

**Consider Microphone Blockers**:
- Hardware microphone blockers (physical switches)
- Software-based ultrasonic jammers (play interfering tones)

### TV Commercial Muting

Simple but effective:
- **Mute TV during commercials** - prevents beacon reception
- Use commercial-skipping DVR features
- Consider ad-free streaming services

### Smart TV ACR Disabling

Disable Automatic Content Recognition in your smart TV:
- See [Step 4 in Runbook](#step-4-home-tv-tracking-mitigation) for TV-specific instructions
- Consider using external streaming devices (Roku, Apple TV, Fire Stick) instead of built-in smart TV apps
- Some external devices may also have ACR - check their privacy settings

### Privacy-Focused Alternatives

**App Stores**:
- F-Droid (open-source Android apps)
- Aurora Store (Google Play frontend with privacy features)

**Browsers**:
- Firefox Focus (blocks trackers by default)
- Brave (built-in ad/tracker blocking)

**DNS**:
- NextDNS, AdGuard DNS, or Pi-hole to block tracking domains

### Legal Rights

**Under GDPR** (EU):
- Right to know what data is collected
- Right to request deletion
- Ultrasonic tracking requires explicit consent

**Under CCPA** (California):
- Right to know what data is sold
- Right to opt-out of data sales
- Right to request deletion

**FTC Guidance**:
- The FTC has ruled that covert ultrasonic tracking can be deceptive
- Apps must clearly disclose this type of tracking
- Burying consent in Terms of Service may not be sufficient

---

## Appendix: Detection Constants Reference

Most constants are in `DetectionConstants.Ultrasonic` (`detection/config/DetectionConstants.kt`); band and threshold defaults in `detection/config/ThresholdMapping.kt`; likelihood thresholds and scan timing in `service/UltrasonicDetector.kt`.

```kotlin
// Audio Parameters (UltrasonicCapture.kt, UltrasonicDetector.kt)
SAMPLE_RATES = [48000, 44100]          // Hz, 48 kHz first
CHANNEL_CONFIG = CHANNEL_IN_MONO
AUDIO_FORMAT = ENCODING_PCM_16BIT
FFT_SIZE = 4096                        // Samples
BUCKET_HZ = 100                        // Hz

// Analysed Band (ThresholdMapping.kt, default sliders)
ULTRASONIC_BUILTIN_LOW_HZ = 17500      // Hz
ULTRASONIC_BUILTIN_HIGH_HZ = 22000     // Hz, capped at Nyquist
ULTRASONIC_MIN_BAND_HZ = 500           // Hz

// Detection Thresholds
ULTRASONIC_BUILTIN_THRESHOLD_DB = 20.0 // dB above the bucket's noise floor (6-60 via slider)
TONAL_PROMINENCE_DB = 15.0             // dB above own bucket median: a tone
MIN_FRAMES_PER_SCAN = 3                // Frames to count as heard in a scan
MIN_ACTIVE_MS_TO_CONFIRM = 1000        // ms on within one scan
MIN_SCANS_TO_CONFIRM = 5               // Or scans heard in
ANOMALY_COOLDOWN_MS = 60000            // Same report kind, same carrier
BEACON_EXPIRY_MS = 120000              // Dropped from live list
RECURRENCE_ALERT_GAP_MS = 1800000      // Re-alert a stored carrier after 30 min silence

// Signal Shape
STEADY_MIN_DUTY = 0.9                  // Share of frames on
SHORT_BURST_MAX_MS = 10000             // ms
PULSED_MIN_BURSTS = 3                  // On-runs in a scan
FREQUENCY_STABILITY_TOLERANCE_HZ = 10  // Hz
ERRATIC_LEVEL_STD_DB = 6.0             // dB
STRONG_SNR_DB = 30.0                   // dB
WEAK_SNR_DB = 25.0                     // dB
CONTINUOUS_MIN_MS = 300000             // 5 min
FOLLOWING_MIN_LOCATIONS = 3
FOLLOWING_LOCATION_RADIUS_M = 100.0    // m

// Alert Thresholds (UltrasonicDetector.kt)
TRACKING_LIKELIHOOD_HIGH = 80          // CRITICAL
TRACKING_LIKELIHOOD_MEDIUM = 60        // HIGH
TRACKING_LIKELIHOOD_LOW = 40           // MEDIUM; below: not reported
FALSE_POSITIVE_DOWNGRADE = 40          // Level lowered one step above this
FALSE_POSITIVE_SUPPRESS = 60           // Not reported above this

// Capture Guards
CLIP_SAMPLE_LEVEL = 32760
CLIPPED_FRAME_FRACTION = 0.001
SILENT_SCAN_FRACTION = 0.9
CLIPPING_SCAN_FRACTION = 0.5
MAX_READ_ERRORS = 3

// Fingerprint
FINGERPRINT_MIN_FRAMES = 6
FINGERPRINT_TONE_STEP_HZ = 50
FINGERPRINT_SYMBOL_STEP_MS = 50
FINGERPRINT_MIN_SEQUENCE_SYMBOLS = 4
FINGERPRINT_MAX_SEQUENCE_SYMBOLS = 64
FINGERPRINT_MEMORY_MS = 86400000       // 24 h, memory only
FINGERPRINT_MEMORY_MAX = 64

// Per-Device Microphone Response
RESPONSE_LEARN_RATE = 0.02             // Per frame
RESPONSE_MAX_OFFSET_DB = 12.0          // dB
RESPONSE_TONE_GUARD_HZ = 300           // Hz

// Microphone Jammer
JAMMER_MIN_SAMPLE_RATE = 48000         // Hz
JAMMER_TOP_LOW_HZ = 22000              // Top band up to Nyquist - 200 Hz
JAMMER_REFERENCE_LOW_HZ = 18000
JAMMER_REFERENCE_HIGH_HZ = 21000
JAMMER_TOP_RISE_DB = 20.0              // Beyond learnt tilt
JAMMER_MAX_LEARNT_TILT_DB = 10.0
JAMMER_MIN_FRAME_SHARE = 0.8
JAMMER_MIN_FRAMES = 20
JAMMER_MIN_SCANS = 2
JAMMER_AUDIBLE_RISE_DB = 10.0          // 1-8 kHz corroboration
JAMMER_AUDIBLE_MAX_STD_DB = 4.0

// Scan Timing (UltrasonicDetector.kt; user setting in ScanSettings.kt)
DEFAULT_SCAN_DURATION_MS = 5000        // Per scan (3-15 s)
DEFAULT_SCAN_INTERVAL_MS = 20000       // Between scans (15-120 s)
```

---

*Document generated from source code analysis: `service/UltrasonicDetector.kt` and its split files (`UltrasonicDetectorAnalysis.kt`, `UltrasonicDetectorDescriptions.kt`, `UltrasonicDetectorScanProcessing.kt`), `service/UltrasonicCapture.kt`, `service/UltrasonicSpectrum.kt`, `service/UltrasonicFrameAnalysis.kt`, `service/UltrasonicFingerprint.kt`, `service/UltrasonicMicResponse.kt`, `service/UltrasonicJammerLogic.kt`, `service/UltrasonicRecurrencePolicy.kt` and `detection/config/DetectionConstants.kt`.*
