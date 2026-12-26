# GNSS Spoofing and Jamming Detection System

## Table of Contents

1. [Overview](#1-overview)
2. [Detection Methods](#2-detection-methods)
3. [Known Attack Patterns](#3-known-attack-patterns)
4. [Constellation Reference](#4-constellation-reference)
5. [Threat Scoring System](#5-threat-scoring-system)
6. [Real-World Sources](#6-real-world-sources)
7. [Runbook: Responding to Detections](#7-runbook-responding-to-detections)
8. [Environmental Context](#8-environmental-context)
9. [Known Limitations](#9-known-limitations)
10. [Technical Reference](#10-technical-reference)

---

## 1. Overview

### What is GNSS?

GNSS (Global Navigation Satellite System) is the umbrella term for satellite-based navigation systems including GPS (USA), GLONASS (Russia), Galileo (EU), BeiDou (China), and regional systems like QZSS (Japan) and IRNSS/NavIC (India).

### Spoofing vs Jamming vs Meaconing

Understanding the differences between these attack types is critical for proper detection and response.

```mermaid
flowchart TB
    subgraph Attack["GNSS Attack Types"]
        direction TB

        subgraph Jamming["Jamming"]
            J1[Broadcast RF Noise] --> J2[Blocks All Signals]
            J2 --> J3[No Position Fix]
            J3 --> J4["Result: Device Lost"]
        end

        subgraph Spoofing["Spoofing"]
            S1[Broadcast Fake Signals] --> S2[Overpower Real Signals]
            S2 --> S3[Receiver Locks On]
            S3 --> S4["Result: Wrong Position"]
        end

        subgraph Meaconing["Meaconing"]
            M1[Record Real Signals] --> M2[Replay with Delay]
            M2 --> M3[Time Shift Applied]
            M3 --> M4["Result: Shifted Position"]
        end
    end

    style Jamming fill:#ff6b6b,stroke:#c92a2a,color:#000
    style Spoofing fill:#ffd43b,stroke:#fab005,color:#000
    style Meaconing fill:#69db7c,stroke:#37b24d,color:#000
```

### GPS/GNSS Spoofing

**Spoofing** is the broadcast of fake satellite signals that overpower legitimate signals, causing a receiver to compute an incorrect position. The receiver "locks onto" the stronger fake signals and reports a position chosen by the attacker.

**Key characteristics:**
- Position fix is acquired, but the position is WRONG
- Signals appear healthy (good C/N0, proper modulation)
- Position may "jump" when spoofing starts or stops
- A single-antenna spoofer sends every "satellite" over one path, so signal strength barely varies across the sky

### GPS/GNSS Jamming

**Jamming** is the broadcast of radio noise on GNSS frequencies that drowns out legitimate satellite signals, preventing the receiver from acquiring any position fix.

**Key characteristics:**
- No position fix possible
- Receiver reports "no satellites" or very weak signals
- Noise floor rises across all frequencies
- The receiver turns its gain down: the reported AGC (Automatic Gain Control) level falls, while an obstruction leaves it unchanged or raises it
- Recovery is immediate when jamming stops

### Meaconing

**Meaconing** (a type of sophisticated spoofing) involves recording real GNSS signals and replaying them with modified timing. This is harder to detect because the signals are genuine but time-shifted.

**Key characteristics:**
- Signals are genuine but delayed
- Position error is proportional to time delay
- Formula: `position_error_meters = time_error_seconds x 299,792,458 (speed of light)`
- 1 microsecond delay = approximately 300 meters position error

### Why Detection Matters

1. **Navigation Safety**: Incorrect position can lead vehicles, ships, or aircraft to wrong locations
2. **Location Privacy**: Spoofing can be used to mask true location from tracking systems
3. **Time Synchronization**: GNSS provides timing for cellular networks, financial systems, and power grids
4. **Security**: Attackers can use spoofing to bypass geofences or location-based access controls

---

## 2. Detection Methods

The system implements multiple detection methods, each targeting different aspects of GNSS spoofing and jamming attacks.

### Implementation Status: What Runs on the Device

GNSS detection is **disabled by default** (`enableGnssDetection = false` in `data/DetectionSettings.kt`); only the PARANOID preset (all `GnssPattern`s, including Multipath) or the GNSS master toggle turns it on. ESSENTIAL selects only the Spoofing and Jamming patterns but leaves GNSS detection off. While on, the monitor keeps the GPS receiver running (a fix every few seconds), which uses noticeably more battery; the settings text says so. Clear history and every purge path clear the monitor's in-memory state (`ScanningService.clearGnssMemory`).

All paths below are relative to `app/src/main/java/com/flockyou/`. Detection runs in `monitoring/GnssSatelliteMonitor.kt` (lifecycle, receiver callbacks, `applyThresholds`, `anomalyToDetection`) and its split files:

- `GnssSatelliteMonitorAnalysis.kt` - per-frame analysis (`processSatelliteFrame`), interference episodes, spoofing evidence, `reportAnomaly`
- `GnssSatelliteMonitorCrossChecks.kt` - network position, raw measurements, dual band, barometer
- `GnssSatelliteMonitorMeasurements.kt` - raw measurements, receiver clock, multipath flags, AGC
- `GnssSatelliteMonitorConversion.kt` - analysis text and the false-positive figure for the UI and LLM
- `GnssSatelliteMonitorPatterns.kt` - environment and sky-geometry description (raises nothing itself)
- `GnssSatelliteMonitorDiagnostics.kt` - lines for the service dump
- `GnssAuxSources.kt` (passive network-fix listener, pressure sensor), `GnssMotionSensor.kt` (accelerometer, about 5 Hz)

The rules themselves are pure objects in `detection/gnss/`: `GnssCn0Flatness`, `GnssSpoofingScorer`, `GnssSignalTimeline`, `GnssSignalLossClassifier`, `GnssAgcTracker`, `GnssConstellationMatcher`, `GnssGeometry.kt` (`GnssDop`, `GnssConstellationDropout`), `GnssClockAnalyzer`, `GnssPositionJumpDetector.kt` (+ `InertialStillnessTracker`), `GnssPositionCrossCheck`, `GnssRawConsistency`, `GnssDualBandCheck`, `GnssBaroAltitudeCheck` and `GnssReportGate`. In test mode `testmode/scanner/GnssTestFeed.kt` replays a scenario's sky through the real monitor (`processSatelliteFrame`) without starting it, so test detections pass the same rules and gates.

The monitor reports these anomalies. Jamming-type anomalies (`JAMMING_DETECTED`, `SUDDEN_SIGNAL_LOSS`, `CONSTELLATION_DROPOUT`, `MULTIPATH_SEVERE`) have the attacker type `GNSS_JAMMER`, all others `GNSS_SPOOFER`. Below HIGH, `SUDDEN_SIGNAL_LOSS`, `MULTIPATH_SEVERE` and `MEASUREMENT_INCONSISTENCY` are stored with the neutral type `GNSS_ANOMALY` instead (`detection/ObservationDeviceTypes.kt`). The impact factor is 1.8 for all three (`detection/ImpactFactors.kt`).

| Anomaly | Pattern | Reported when | Reported at |
|---------|---------|---------------|-------------|
| `SPOOFING_DETECTED` | Spoofing | Spoofing score >= 60 (see 5.1) | HIGH; CRITICAL when every counted frame of the run was >= 80 |
| `JAMMING_DETECTED` / `SUDDEN_SIGNAL_LOSS` | Jamming | Sudden total loss or collapse of signal strength (see 2.3) | LOW to CRITICAL, by AGC and movement evidence |
| `SIGNAL_UNIFORMITY` | Signal Anomaly | C/N0 FLAT across the sky, or NEAR_FLAT with a spoofing score >= 40; not while spoofing is reported or jamming is flagged | MEDIUM (flat) or LOW (near flat) |
| `CN0_SPIKE` | Signal Anomaly | Two or more signals above 55 dB-Hz | MEDIUM |
| `ELEVATION_ANOMALY` | Geometry Anomaly | More than 5 satellites below 5 degrees elevation with C/N0 over 40 dB-Hz | HIGH |
| `IMPOSSIBLE_GEOMETRY` | Geometry Anomaly | Two or more satellites with ephemeris below -5 degrees elevation at >= 30 dB-Hz | HIGH |
| `CLOCK_ANOMALY` | Clock Anomaly | GNSS time steps against the phone's clock, or receiver clock bias steps (see 2.5) | HIGH or MEDIUM |
| `CONSTELLATION_DROPOUT` | Constellation Cross-Check | One constellation disappears while another carries on (see 2.4) | MEDIUM; HIGH if receiver gain fell |
| `POSITION_JUMP` | Position Jump | Teleport, impossible speed step, or moving while the accelerometer says still (see 2.9) | HIGH (teleport) or MEDIUM |
| `POSITION_MISMATCH` | Network Position Cross-Check | GNSS keeps disagreeing with the network-derived position (see 2.10) | HIGH if they agreed within the last 10 minutes at this place, else MEDIUM |
| `MEASUREMENT_INCONSISTENCY` | Raw Measurement Consistency | Doppler common mode or code/carrier mismatch (see 2.11) | LOW with another cross-check agreeing; MEDIUM when both; not reported alone |
| `DUAL_BAND_MISMATCH` | Dual-Frequency Check | Second band missing or band gap shift (see 2.12) | LOW, only with another cross-check agreeing |
| `ALTITUDE_MISMATCH` | Barometer Altitude Check | GNSS altitude moved and the barometer did not (see 2.13) | LOW, only with another cross-check agreeing |
| `MULTIPATH_SEVERE` | Multipath (off by default) | See 2.7 | LOW or MEDIUM |

The cross-check anomalies (position mismatch, measurement inconsistency, dual band, altitude) are only reported on their own when no spoofing report goes out in the same frame; otherwise they appear as indicators in the spoofing report.

Every anomaly passes two gates before it is reported (`GnssReportGate`, called from `reportAnomaly` in `GnssSatelliteMonitorAnalysis.kt`):

1. **Confirmation**: repeated observations inside a window, counted at most once per 800 ms - spoofing 30 in 2 minutes (about 30 s); jamming, impossible geometry, CN0 spike, measurement inconsistency and altitude mismatch 6 in 2 minutes; signal uniformity, elevation anomaly, constellation dropout and dual band 8 in 5 minutes; clock anomaly 10 in 5 minutes; multipath 10 in 10 minutes; sudden signal loss 4 in 1 minute; position jump and position mismatch 1 (they are already validated by their own detectors). At CRITICAL confidence 3 observations are enough, except for spoofing and signal uniformity (`SUSTAINED_TYPES`), which always need their full run. Clock steps skip this stage (each step is a discrete, validated event).
2. **Cooldown**: one report per anomaly type per 5 minutes (`DEFAULT_COOLDOWN_MS`, a fixed constant), except that a report more severe than the previous one of its type is let through. An interference episode (one continuous loss) is reported once, plus once per escalation, however long it lasts; while it lasts it is republished to the UI every 60 s (`EPISODE_KEEPALIVE_MS`) without creating new detections.

A condition of any other type that goes on (its next report comes within 10 minutes, `CONTINUATION_MS`) keeps the row of its first report: last seen and the count carry on, and a stronger report raises the row and alerts. Position jumps are events and always have their own row.

`adb shell dumpsys activity service com.flockyou/.service.ScanningService` has a "GNSS checks" section with what every check currently measures (clock rate and steps, raw-measurement residuals, gain, bands, barometer), without coordinates.

The diagrams below are conceptual. In particular the reported threat level is taken from the anomaly's confidence (CRITICAL/HIGH/MEDIUM/LOW), and the state machine's timings stand in for the confirmation and cooldown rules above.

### Detection Pipeline Overview

The following diagram illustrates how incoming satellite data flows through the detection system:

```mermaid
flowchart LR
    subgraph Input["Data Input"]
        SAT[GnssStatus frames]
        RAW[Raw measurements + clock + AGC]
        LOC[GNSS fixes]
        AUX[Passive network fixes,\nbarometer, accelerometer]
    end

    subgraph Analysis["Signal Analysis"]
        direction TB
        A1[C/N0 flatness across the sky]
        A2[Horizon / below-horizon signals]
        A3[Signal-loss timeline + AGC]
    end

    subgraph CrossVal["Cross-Validation"]
        direction TB
        C1[Constellation match and dropout]
        C2[Clock steps]
        C3[Position jumps]
        C4[Network position, raw, dual band, baro]
    end

    subgraph Scoring["Threat Assessment"]
        direction TB
        SC1[Additive spoofing score]
        SC2[Grade signal loss]
        SC3[Confirmation + cooldown gate]
    end

    subgraph Output["Detection Output"]
        direction TB
        T1{Spoofing score}
        T1 -->|">= 80"| CRIT[CRITICAL]
        T1 -->|">= 60"| HIGH[HIGH]
        T1 -->|">= 40"| MED[MEDIUM risk, not reported alone]
        T1 -->|">= 20"| LOW[LOW risk]
        T1 -->|"< 20"| INFO[NONE]
    end

    SAT --> A1
    SAT --> A2
    SAT --> A3
    RAW --> A3
    RAW --> C2
    LOC --> C3
    AUX --> C4

    A1 --> SC1
    A2 --> SC1
    A3 --> SC2
    C1 --> SC1
    C2 --> SC1
    C3 --> SC1
    C4 --> SC1
    SC1 --> SC3
    SC2 --> SC3
    SC3 --> T1

    style CRIT fill:#c92a2a,stroke:#862e2e,color:#fff
    style HIGH fill:#e03131,stroke:#c92a2a,color:#fff
    style MED fill:#fd7e14,stroke:#e8590c,color:#000
    style LOW fill:#ffd43b,stroke:#fab005,color:#000
    style INFO fill:#69db7c,stroke:#37b24d,color:#000
```

### 2.1 Signal Uniformity Analysis

Real GNSS signals vary in strength due to:
- Different satellite elevation angles (higher = stronger)
- Atmospheric conditions
- Antenna gain patterns
- Multipath environment

**Detection Logic:**

A single spoofing transmitter produces signals with nearly identical strength for all "satellites", whatever elevation their navigation data claims. `GnssCn0Flatness` (`detection/gnss/`) tests for that; the old "variance < 0.15" rule is gone.

```kotlin
// Thresholds from GnssCn0Flatness.kt
const val MIN_SATELLITES = 6                 // per group
const val MIN_ELEVATION_SPAN_DEG = 30.0      // claimed elevations must span this much
const val FLAT_STDDEV_DB = 1.5               // standard deviation of C/N0, dB
const val NEAR_FLAT_STDDEV_DB = 2.5
const val FLAT_MAX_ELEVATION_EFFECT_DB = 2.0 // fitted rise of C/N0 from lowest to highest satellite
const val MIN_MEAN_CN0_DBHZ = 25.0           // below this, uniform = attenuation, not a transmitter

// Decision per group (only satellites with almanac or ephemeris, so elevation is real):
// - std <= 1.5 dB and least-squares C/N0-vs-elevation rise <= 2 dB over the span = FLAT
// - std <= 2.5 dB and rise <= 2 dB = NEAR_FLAT
// - FLAT/NEAR_FLAT with mean C/N0 < 25 dB-Hz = WEAK_UNIFORM (indoor attenuation, not evidence)
// - fewer than 6 signals or span < 30 degrees = NOT_ASSESSABLE
// Groups: each frequency band pooled, and each constellation within a band; the worst wins.
// A per-constellation FLAT counts as FLAT only when most assessable groups (strictly more than
// half, at least 2) are FLAT, or the group alone has 10+ satellites; otherwise it is NEAR_FLAT.
```

A single transmitter flattens every signal it produces, while a scrambled sky under a roof comes out flat in a small group now and then. FLAT therefore needs the whole sky of a band, most constellation groups, or a group of 10 or more satellites, and the report needs a run of frames (`GnssReportGate.SUSTAINED_TYPES`): 8 for `SIGNAL_UNIFORMITY`, where one analysed frame without the condition starts the count again, and 30 (about 30 s) for `SPOOFING_DETECTED`, which survives up to 2 misses in a row and at most one miss per 5 counted frames. A gap with no frames is not a miss. A spoofer of one constellation with fewer than ten of its satellites in view next to real signals is no longer reported by flatness alone; its position, clock and raw-measurement effects can still carry it to a report.

**Normal vs Suspicious:**
| C/N0 standard deviation (with >= 30 degrees of elevation span) | Assessment |
|-----------------|------------|
| <= 1.5 dB, no rise with elevation | FLAT - strong spoofing indicator (score +60) |
| <= 2.5 dB, no rise with elevation | NEAR_FLAT - weak indicator (score +30) |
| Either, but mean below 25 dB-Hz | WEAK_UNIFORM - attenuation, not counted |
| Larger, or C/N0 rising with elevation | NORMAL (open sky is typically 3-6 dB) |

The thresholds are calibrated from published open-sky phone measurements, not from logs recorded with this app. `SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD` in `GnssSatelliteMonitor` is kept only for the UI (it is `FLAT_STDDEV_DB` squared, 2.25 dB²).

### 2.2 Elevation Angle Anomaly Detection

Satellites at low elevation angles (near the horizon) should have weak signals due to:
- Longer atmospheric path
- More attenuation
- Higher multipath susceptibility

**Detection Logic:**

Low elevation satellites with high signal strength are physically implausible without a nearby terrestrial transmitter.

```kotlin
// Thresholds from GnssSatelliteMonitor.kt
const val SPOOFING_ELEVATION_THRESHOLD = 5.0         // degrees
const val LOW_ELEVATION_HIGH_SIGNAL_CN0 = 40.0       // dB-Hz
const val BELOW_HORIZON_ELEVATION = -5.0             // degrees
const val BELOW_HORIZON_MIN_CN0 = 30.0               // dB-Hz

// Horizon: count satellites with -5 <= elevation < 5 degrees AND C/N0 > 40 dB-Hz
// (only satellites with ephemeris or almanac: elevation reads 0 before that)
// More than 2: spoofing score +10 each (at most +40)
// More than 5: ELEVATION_ANOMALY reported at HIGH
//
// Below the horizon: satellites with ephemeris at elevation < -5 degrees and C/N0 >= 30 dB-Hz
// Two or more: IMPOSSIBLE_GEOMETRY reported at HIGH (signals and orbit data do not belong together)
```

### 2.3 Jamming Detection

True jamming prevents satellite acquisition entirely.

`GnssSignalTimeline` (`detection/gnss/`) keeps time-stamped frames and compares a baseline (median of the frames 60 s to 8 s ago) with the median of the recent 5 s (median to median, so a true 10 dB collapse measures 10 dB; the best recent frame read 9-9.5 dB and missed it at the default threshold). Signal strength is the mean C/N0 of the strongest four tracked satellites, because weak satellites drop out first and would raise a plain mean. Frames taken while the receiver gain is depressed never enter the baseline, and the baseline in force when the gain fell is held until it recovers, so a jammer that ramps up slowly is not learnt as normal.

```kotlin
// From GnssSignalTimeline.assessChange (drop threshold = jammingMinSignalDropDb, default 10 dB)
// Baseline had >= minSatellitesForFix tracked, strongest-four C/N0 fell >= 10 dB, and:
//   fewer than minSatellitesForFix still tracked  -> TOTAL_LOSS (only with gap-free frames
//                                                    over the recent 5 s)
//   otherwise                                     -> PARTIAL_COLLAPSE
// The episode lasts while satellites stay lost or signals stay >= half the drop threshold below baseline.
```

**Jamming versus a tunnel:** a sudden total loss looks the same on C/N0 and satellite counts whether the cause is a jammer or a tunnel, car park or lift, so `GnssSignalLossClassifier` grades the episode by evidence a structure cannot produce:

| Evidence | Total loss | Partial collapse |
|----------|-----------|------------------|
| Receiver gain (AGC) fell >= 5 dB below its baseline in some band (`AGC_JAMMING_DROP_DB`) | `JAMMING_DETECTED` CRITICAL | `JAMMING_DETECTED` HIGH; MEDIUM when the device was moving and the fall is under 10 dB (`AGC_STRONG_DROP_DB`) |
| AGC fell >= 5 dB and C/N0 fell >= 5 dB (`AGC_CORROBORATED_MIN_DROP_DB`) but less than the collapse threshold | - | `JAMMING_DETECTED` MEDIUM (the two agree that in-band power rose) |
| Responsive AGC fell < 2 dB or rose (`AGC_COUNTER_MAX_DROP_DB`): obstruction | `SUDDEN_SIGNAL_LOSS` LOW; device moving: timeline event only | same |
| Device stationary at onset, loss lasted >= 20 s (`STATIONARY_CONFIRM_MS`) | `JAMMING_DETECTED` HIGH | `JAMMING_DETECTED` MEDIUM (no duration needed) |
| Device stationary at onset, shorter | `JAMMING_DETECTED` MEDIUM | (as above) |
| None of the above | `SUDDEN_SIGNAL_LOSS` MEDIUM, worded as possibly environmental | `SUDDEN_SIGNAL_LOSS` LOW |

A loss without interference evidence is stored as a signal loss (`GNSS_SIGNAL_LOSS`), not jamming: the cross-detector jamming rule counts `GNSS_JAMMING` as a jammed band and a signal loss as supporting evidence only.

"Stationary at onset" means the last 3 fixes with a speed in the 12 s before the onset (at least 2) were all below 0.5 m/s, or, without them, the accelerometer had been still for 15 s before the onset (`stationaryAtOnset`). The accelerometer vetoes it: while it delivers data and shows the device moving at any point after the onset (not at rest, or at rest only since after the onset), the device is not stationary (`movedDuringLoss`), so a phone carried into a building is not graded HIGH. Duration alone no longer raises the level; after 3 minutes (`STRUCTURE_ENTRY_WINDOW_MS`) only the wording changes.

**One row per episode** (`service/GnssEpisodeRowPolicy.kt`): every report of one interference episode carries the row key of its first report, so an escalation (MEDIUM, then HIGH; or a signal loss later graded as jamming) raises that row instead of storing a second one. Level and score only go up; HIGH and above alert.

AGC (`GnssAgcTracker`) is tracked per constellation and band - L1, E6, L2, E5b, L5, by carrier frequency - because levels differ between front ends. A band's baseline is a plain mean of its first 5 samples, then a slow average (2% weight per sample), and it only follows the level while a fix is held and no loss is in progress, so a jammer cannot drag it down. Samples older than 10 s are ignored, and a band whose level has never moved by 0.5 dB is not accepted as counter-evidence. Before API 33 AGC only arrives with tracked signals, so on devices that report AGC an episode is held back (graded but not reported) until every fresh sample postdates the onset, unless a 5 dB drop has already been seen. Many devices do not report AGC; on those the level cannot exceed HIGH.

### 2.4 Cross-Constellation Validation

Different satellite constellations should provide consistent positions. If one constellation behaves differently, it may indicate selective interference.

```kotlin
// Constellation Cross-Check pattern:
// - Flatness (2.1) is also judged per constellation; two or more constellations each FLAT
//   adds +10 to the spoofing score
// - Missing expected constellations adds +10 (GnssConstellationMatcher, below)
// - One constellation dropping out while another carries on: CONSTELLATION_DROPOUT
```

**Expected constellations:** `GnssConstellationMatcher` compares the tracked constellations with those expected at the location (GPS, GLONASS, Galileo and BeiDou everywhere; QZSS and NavIC in their service areas; SBAS never required). A match below 50% counts as "missing expected constellations". The comparison is not scored when fewer than 4 satellites are tracked or nothing is observed, and a constellation the receiver has never reported is not expected.

**Constellation dropout** (`GnssConstellationDropout` in `GnssGeometry.kt`): a constellation that had at least 4 satellites at a mean of at least 28 dB-Hz drops to at most 1, while a witness constellation keeps at least 75% of its satellites and loses no more than 3 dB. An obstruction removes satellites of every system alike; losing one system points to interference on its frequency or a receiver captured on another system. Not checked during an interference episode. Reported MEDIUM (a receiver saving power can drop a constellation by itself), HIGH when receiver gain fell >= 5 dB at the same time.

### 2.5 Clock Drift Analysis

GNSS provides highly accurate timing. Clock anomalies can indicate signal manipulation. `GnssClockAnalyzer` (`detection/gnss/`) runs two checks on the raw `GnssClock` samples:

```kotlin
// Thresholds from GnssClockAnalyzer.kt
var jumpThresholdNs = 100_000L                       // 100 microseconds (default; follows the clock-drift slider)
const val RATE_TOLERANCE_NS_PER_S = 500.0            // added per elapsed second
const val TIME_STEP_THRESHOLD_NS = 250_000_000L      // 250 ms
const val MAX_SAMPLE_GAP_MS = 10_000L

// A. Bias step: fullBiasNanos + biasNanos is predicted from the recent drift rate;
//    off by more than jumpThresholdNs + 500 ns per elapsed second, and then back at the
//    old rate = a step. Three such samples in a row that agree on another rate are a new
//    rate: it is learnt and nothing is reported.
//    Gaps over 10 s or a changed hardware discontinuity count restart the estimate.
// B. GNSS time step: GNSS time minus elapsedRealtime changing by more than 250 ms
//    between two samples taken while a fix is held. Uses the receiver's own timestamp
//    (GnssClock.elapsedRealtimeNanos, API 29+); without it check B is skipped, because the
//    callback's arrival time can be delayed by more than 250 ms.
```

Reporting (`processClockSample` in `GnssSatelliteMonitorMeasurements.kt`): a GNSS time step is HIGH; three bias steps within a minute are HIGH; a single bias step of at least `maxClockDriftNs` (1 ms by default) is MEDIUM. A step is known one sample after it happened. A smaller single step is not reported by itself but counts as spoofing evidence for a minute (+20, or +40 for a GNSS time step). Neither check can see a spoofer synchronised to true GNSS time well under these thresholds.

### 2.6 Geometry Anomaly Detection

Real satellites are distributed across the sky at varying elevations and azimuths.

```kotlin
// analyzeGeometry (GnssSatelliteMonitorPatterns.kt) - description only, raises nothing:
// elevation variance < 100 deg^2 and mean > 30 deg = "Clustered"; < 200 = "Narrow"; else "Normal"
// azimuth coverage = share of twelve 30-degree sectors holding a satellite
```

The reported geometry anomalies are the horizon and below-horizon checks in 2.2. Sky geometry itself is context for the anomaly text: Android exposes no receiver DOP, so `GnssDop` (`GnssGeometry.kt`) computes HDOP/VDOP/PDOP from the azimuth and elevation of the satellites used in the fix, and the geometry score shown in the analysis comes from PDOP (or azimuth coverage without a fix).

### Satellite Geometry: Normal vs Spoofed

The following diagram illustrates the difference between healthy satellite geometry and suspicious spoofing signatures:

```mermaid
flowchart TB
    subgraph Good["Good Geometry - Normal Operation"]
        direction TB
        G1["Satellites spread across sky"]
        G2["Varied elevation angles: 15-75 degrees"]
        G3["Good azimuth distribution: 0-360 degrees"]
        G4["Signal strength varies with elevation"]
        G1 --> G2 --> G3 --> G4
    end

    subgraph Poor["Poor Geometry - Environmental"]
        direction TB
        P1["Satellites clustered in one direction"]
        P2["Limited azimuth coverage"]
        P3["May be urban canyon or obstruction"]
        P4["Position accuracy degraded"]
        P1 --> P2 --> P3 --> P4
    end

    subgraph Spoof["Spoofing Signature"]
        direction TB
        S1["Strong signals at or below the horizon"]
        S2["Uniform signal strength across all"]
        S3["C/N0 std <= 1.5 dB over >= 30 degrees of elevation"]
        S4["Physically impossible geometry"]
        S1 --> S2 --> S3 --> S4
    end

    style Good fill:#69db7c,stroke:#37b24d,color:#000
    style Poor fill:#ffd43b,stroke:#fab005,color:#000
    style Spoof fill:#ff6b6b,stroke:#c92a2a,color:#000
```

**Geometry Score Calculation:**
- Geometry score ranges from 0.0 to 1.0
- With a fix: PDOP 1 = 1.0, PDOP 10 or worse = 0.0 (linear in between)
- Without a fix: the azimuth coverage share
- The score and the elevation distribution are shown in the analysis; they do not add to the spoofing score

### 2.7 Multipath Detection

Multipath occurs when signals reach the receiver via multiple paths (direct + reflections).

```kotlin
// Thresholds from GnssSatelliteMonitor.kt
const val MULTIPATH_MIN_RATIO = 0.85f               // 85% of signals flagged by the receiver
const val MULTIPATH_SUPPRESS_ABOVE_SATELLITES = 15

// Multipath is NORMAL in:
// - Urban environments (buildings reflect signals)
// - Indoor locations
// - Near water, vehicles, or metal structures
// - Areas with trees or vegetation
```

The input is the receiver's own multipath indicator on raw measurements. `MULTIPATH_SEVERE` is reported only when more than 85% of measurements are flagged, at least `minSatellitesForFix` measurements exist, the position is suffering (no fix, or fewer than 10 satellites used), fewer than 30 satellites are in the fix, and either every constellation (with 3+ measurements) is affected alike - flagged shares above 70% and within 20% of each other - or there is no fix. MEDIUM when there is no fix and all constellations are alike, otherwise LOW. The Multipath pattern is disabled by default. The flagged share is always recorded, for the environment description (section 8).

### 2.8 Gradual Drift Detection (Iranian-Style Attack)

Describes steady position drift in one direction - characteristic of "lead-away" spoofing.

The old direction-consistency drift analyser has been removed: without an independent motion reference, walking or driving in a straight line is indistinguishable from this attack. Its sound form is the "moving while at rest" check of the Position Jump pattern (2.9): when the accelerometer says the device is lying still, the GNSS position must stay put. A slow drift while the device really is moving is not detected by it; the network position cross-check (2.10) can catch the accumulated offset.

### 2.9 Position Jump

`GnssPositionJumpDetector` (`detection/gnss/`) checks consecutive fixes from the satellite receiver only:

```kotlin
// Thresholds from GnssPositionJumpDetector.kt
const val DEFAULT_THRESHOLD_M = 100.0     // follows the position-jump slider
const val ACCURACY_SIGMAS = 2.0
const val KINEMATIC_MAX_GAP_S = 30.0
const val MAX_ACCELERATION_MPS2 = 10.0
const val MAX_SPEED_MPS = 350.0
const val SPEED_STEP_MAX_GAP_S = 3.0
const val MAX_SPEED_STEP_MPS2 = 40.0

// 1. Teleport (HIGH): distance - 2 sigma of both accuracies, against
//    max(speed) * dt + 10 * dt^2 / 2   (gaps <= 30 s, both fixes with speed)
//    or 350 m/s * dt                   (otherwise)
//    reported when the excess is over the threshold (100 m).
// 2. Speed step (MEDIUM): Doppler speed changing > 40 m/s^2 between fixes <= 3 s apart.
// 3. Moving while at rest (MEDIUM): the accelerometer (InertialStillnessTracker: std of
//    |a| <= 0.05 m/s^2 over 2 s buckets) says still, and the fix moved beyond its
//    uncertainty plus the threshold from where the stillness began.
```

A jump in the last minute also adds +30 to the spoofing score. A fix from a mock location provider is noted in the report and adds +10 to the spoofing score as software location spoofing.

### 2.10 Network Position Cross-Check

`GnssPositionCrossCheck` compares the GNSS position with the platform's network-derived position (cell towers and Wi-Fi), which does not depend on the satellite signals. The app does not request network locations and does not call `getLastKnownLocation`: `GnssNetworkFixSource` (`GnssAuxSources.kt`) listens on the `PASSIVE_PROVIDER`, keeps only fixes from the network provider, drops mock fixes, and runs only while the pattern is on. When nothing else on the phone is using location, nothing is compared.

```kotlin
// Thresholds from GnssPositionCrossCheck.kt
const val MAX_PAIR_GAP_MS = 15_000L           // GNSS and network fix paired within 15 s
const val ACCURACY_SIGMAS = 3.0
const val ASSUMED_SPEED_MPS = 35.0
const val DEFAULT_MIN_DIVERGENCE_M = 500.0
const val SUSTAINED_MIN_COMPARISONS = 3
const val SUSTAINED_MIN_MS = 60_000L
const val MAX_NETWORK_ACCURACY_M = 3_000.0    // worse network fixes are not compared
const val MAX_GNSS_ACCURACY_M = 200.0         // worse GNSS fixes are not compared

// allowance = 3 * (gnssAccuracy + networkAccuracy) + max(speed, 35 m/s) * |dt|
// divergent = distance - allowance >= 500 m
// SUSTAINED = 3 consecutive divergent comparisons over >= 60 s
```

Sustained disagreement is reported as `POSITION_MISMATCH`: HIGH when the two positions agreed shortly before at this place (at most 10 minutes before the divergence began, `AGREEMENT_MAX_AGE_MS`, with the agreed position within 1 km of the current GNSS or network position, `AGREEMENT_MAX_DISTANCE_M`), MEDIUM otherwise (a relocated Wi-Fi access point is reported at its old place, from the first comparison). Score weights: sustained after agreement +60, sustained +40, a single divergent comparison +15.

### 2.11 Raw Measurement Consistency

`GnssRawConsistency` runs two checks on raw GNSS measurements (chipset dependent):

- **Code against carrier**: over a 10 s window the change of the code-derived pseudorange must equal the integrated carrier pseudorange rate. A residual of at least 3 m/s and 5 sigma on at least 3 of at least 4 satellites is a mismatch (+20). An offset common to every satellite is the receiver's own oscillator and does not count: at least 3 satellites and a third of them must differ from the median of all. A coherent simulator does not break this, so a clean result says nothing.
- **Doppler common mode**: the second difference of each satellite's pseudorange rate is fitted to a motion part (direction-dependent) and a part common to all satellites. Signals from one transmitter share one direction, so motion lands in the common part. Reported when, over 30 s with at least 15 epochs and 6 satellites, the median common term is at least 0.5 m/s² and the motion part at most half of it (+25). It only sees a single transmitter while the phone or the transmitter is moving.

Reported as `MEASUREMENT_INCONSISTENCY`: MEDIUM when both fire, LOW when another cross-check agrees with one of them. One alone only adds to the spoofing score.

### 2.12 Dual-Frequency Check

`GnssDualBandCheck` compares L1 with the lower bands on receivers that report carrier frequencies:

- **SECOND_BAND_MISSING** (+20): at least 4 satellites known to transmit a second band are strong on L1 (>= 35 dB-Hz) and none is tracked on L5/E5a or another lower band. Galileo and QZSS satellites count once the receiver is known to track that constellation's lower band; GPS and BeiDou satellites only once seen on both bands this session.
- **BAND_GAP_SHIFT** (+10): the median L1 minus second-band C/N0 over at least 3 dual-band satellites has risen 10 dB above this session's baseline (formed over 30 frames).

Reported as `DUAL_BAND_MISMATCH`, LOW, only when another cross-check agrees; alone it only adds to the spoofing score: receivers switch the second band off to save power, and a hand can shade one antenna.

### 2.13 Barometric Altitude Check

`GnssBaroAltitudeCheck` compares the change of GNSS altitude with the change of barometric altitude (`GnssPressureSensor` in `GnssAuxSources.kt`) between now (last 10 s) and 30-90 s ago. A mismatch needs the difference to exceed 2 sigma of both vertical accuracies plus 30 m, and the GNSS change to exceed the barometric one by 30 m: only "GNSS moved, the barometer did not" is reported. Skipped above 60 m/s (pressurised cabins). Adds +15; reported as `ALTITUDE_MISMATCH`, LOW, only when another cross-check agrees.

### Signal Analysis State Machine

The detection system operates as a state machine, transitioning based on observed anomalies:

```mermaid
stateDiagram-v2
    [*] --> NORMAL: System Start

    NORMAL --> ANOMALY_DETECTED: Flat C/N0\nOR horizon / below-horizon signals\nOR clock step OR signal loss

    ANOMALY_DETECTED --> INVESTIGATING: Seen repeatedly\n(confirmation window)
    ANOMALY_DETECTED --> NORMAL: Anomaly clears\nwithin threshold

    INVESTIGATING --> CONFIRMED_THREAT: Multiple indicators\nScore >= 60
    INVESTIGATING --> FALSE_POSITIVE: Environmental factor\nidentified (weak signals,\nAGC did not fall)
    INVESTIGATING --> NORMAL: All indicators clear

    CONFIRMED_THREAT --> NORMAL: Threat clears
    FALSE_POSITIVE --> NORMAL: Conditions change

    note right of NORMAL
        Continuous monitoring
        All constellations healthy
        Normal signal spread
    end note

    note right of INVESTIGATING
        Cross-validation active
        Environmental check
        Historical comparison
    end note

    note right of CONFIRMED_THREAT
        Alert raised
        5-minute cooldown per type
        unless severity rises
    end note
```

---

## 3. Known Attack Patterns

### 3.1 Kremlin Circle Pattern (Russian GPS Spoofing)

**Real-world documentation:** Since 2017, ships in the Black Sea have reported being "teleported" to Vnukovo Airport, 37km from the Kremlin.

**Characteristics:**
- Creates circular spoofing zone centered on protected location
- GPS satellites show anomalies (signal uniformity, position errors)
- GLONASS satellites remain NORMAL (Russian system not targeted)
- Affects GPS L1 C/A code primarily

**Detection:** there is no dedicated Kremlin-pattern check (the old analyser was removed). Parts of the picture are covered by other checks: flatness is judged per constellation (2.1), so a GPS-only spoofer leaving GLONASS real can still come out FLAT; a constellation that drops out while another carries on is reported (2.4); and the position jump (2.9) and network position cross-check (2.10) see the teleport itself.

### 3.2 Iranian RQ-170 Capture Technique (Gradual Drift)

**Real-world documentation:** The 2011 capture of the US RQ-170 drone allegedly used gradual GPS spoofing.

**Characteristics:**
- Gradually shifts position to lead aircraft to wrong location
- Uses "meaconing" - record and replay real signals with modified timing
- Position drift is gradual (meters per second) to avoid detection
- Requires persistent signal manipulation

**Detection (see 2.8):**
- GNSS position moving while the accelerometer says the device is still (2.9)
- GNSS position drifting away from the network-derived position (2.10)
- GNSS time stepping against the phone's own clock (2.5)

### 3.3 Shanghai Port Interference

**Real-world documentation:** Documented GPS interference in Shanghai Huangpu River area affecting commercial shipping.

**Characteristics:**
- Regional pattern affecting multiple vessels simultaneously
- May be inadvertent from nearby military installations
- Affects commercial GPS receivers

**Detection (manual; the app sees only its own receiver):**
- Multiple devices in same area affected
- Check if anomaly correlates with geographic location

### 3.4 Trucking/Fleet Spoofing (Personal Privacy Devices)

**Real-world documentation:** Drivers hiding location from employer tracking systems.

**Characteristics:**
- Typically single-frequency, affects GPS L1 only
- Low power, affects only the vehicle with the device
- Used to avoid fleet tracking

**Detection:**
- On a dual-frequency phone, an L1-only device leaves the second band without a match (2.12)
- Manual: single device affected while others nearby are normal

### 3.5 Consumer Spoofing (Pokemon GO / Gaming)

**Real-world documentation:** Software-based location spoofing for gaming.

**Characteristics:**
- Consumer-grade, very weak signal
- Typically software-only (mock location providers)
- Does NOT affect raw GNSS measurements, only Location API
- Weak spoofing signal from personal privacy device

**Detection:**
- Fixes from a mock location provider are flagged (+10 to the spoofing score, noted in position-jump reports); a mock fix is never used in the network position cross-check
- Raw GNSS measurements normal

---

## 4. Constellation Reference

### GNSS Constellation Coverage Map

The following diagram shows the regional coverage focus of each constellation:

```mermaid
flowchart TB
    subgraph Global["Global Coverage Constellations"]
        direction LR
        GPS["GPS (USA)\n31 satellites\nGlobal coverage"]
        GLONASS["GLONASS (Russia)\n24 satellites\nGlobal coverage"]
        GALILEO["Galileo (EU)\n30 satellites\nGlobal coverage\n+ OSNMA Auth"]
        BEIDOU["BeiDou (China)\n45+ satellites\nGlobal coverage\nEnhanced Asia-Pacific"]
    end

    subgraph Regional["Regional Coverage Constellations"]
        direction LR
        QZSS["QZSS (Japan)\n4 satellites\nAsia-Oceania\nLat: -50 to 55\nLon: 90 to 180"]
        IRNSS["IRNSS/NavIC (India)\n7 satellites\nIndia region\nLat: -10 to 50\nLon: 50 to 115"]
    end

    subgraph SBAS["Augmentation Systems (SBAS)"]
        direction LR
        WAAS["WAAS\nUSA"]
        EGNOS["EGNOS\nEurope"]
        MSAS["MSAS\nJapan"]
        GAGAN["GAGAN\nIndia"]
        SDCM["SDCM\nRussia"]
    end

    style GPS fill:#4dabf7,stroke:#1c7ed6,color:#000
    style GLONASS fill:#69db7c,stroke:#37b24d,color:#000
    style GALILEO fill:#ffd43b,stroke:#fab005,color:#000
    style BEIDOU fill:#ff8787,stroke:#fa5252,color:#000
    style QZSS fill:#da77f2,stroke:#be4bdb,color:#000
    style IRNSS fill:#ffa94d,stroke:#fd7e14,color:#000
```

### 4.1 GPS (United States)

| Property | Value |
|----------|-------|
| Operator | US Space Force |
| Satellites | 31 operational |
| Orbital Altitude | ~20,200 km |
| Frequencies | L1 (1575.42 MHz), L2 (1227.60 MHz), L5 (1176.45 MHz) |
| Coverage | Global |
| Code Type | CDMA |
| Authentication | None (civil), P(Y) encrypted (military) |

**Spoofing Notes:**
- Most commonly spoofed constellation
- L1 C/A code is publicly documented
- Military P(Y) codes are encrypted and very hard to spoof

### 4.2 GLONASS (Russia)

| Property | Value |
|----------|-------|
| Operator | Russian Space Forces |
| Satellites | 24 operational |
| Orbital Altitude | ~19,100 km |
| Frequencies | G1 (1602 MHz band), G2 (1246 MHz band), G3 (1202.025 MHz) |
| Coverage | Global |
| Code Type | FDMA (frequency division) |
| Authentication | None |

**Spoofing Notes:**
- FDMA-based - harder to spoof all frequencies simultaneously
- Often unaffected in Russian GPS spoofing operations (Kremlin pattern)
- Compare with GPS for cross-validation (the app judges flatness per constellation and watches for one constellation dropping out, see 2.4)

### 4.3 Galileo (European Union)

| Property | Value |
|----------|-------|
| Operator | European Union Agency for the Space Programme |
| Satellites | 30 (28 operational) |
| Orbital Altitude | ~23,222 km |
| Frequencies | E1 (1575.42 MHz), E5a/E5b (1176.45/1207.14 MHz), E6 (1278.75 MHz) |
| Coverage | Global |
| Code Type | CDMA |
| Authentication | **OSNMA (since August 2023)** |

**Spoofing Notes:**
- **OSNMA (Open Service Navigation Message Authentication)** provides cryptographic proof of signal authenticity
- Authentication failure = CONFIRMED spoofing
- Requires OSNMA-capable receiver
- ~10-15 minutes of data needed for initial authentication
- Flock-You does **not** use OSNMA; this is background only

### 4.4 BeiDou (China)

| Property | Value |
|----------|-------|
| Operator | China National Space Administration |
| Satellites | 45+ (including regional GEO satellites) |
| Orbital Altitude | MEO: ~21,528 km, GEO: ~35,786 km |
| Frequencies | B1 (1561.098 MHz), B2 (1207.14 MHz), B3 (1268.52 MHz) |
| Coverage | Global (enhanced in Asia-Pacific) |
| Code Type | CDMA |
| Authentication | None (civil) |

**Expected Visibility:**
```kotlin
// Expected everywhere (GnssConstellationMatcher.expectedConstellations), like GPS, GLONASS and Galileo
```

### 4.5 QZSS (Japan)

| Property | Value |
|----------|-------|
| Operator | Japan Cabinet Office |
| Satellites | 4 |
| Orbital Altitude | Quasi-zenith orbit (35,786 km apogee) |
| Frequencies | L1, L2, L5, L6 |
| Coverage | Japan and surrounding area |
| Code Type | CDMA (GPS-compatible) |

**Expected Visibility:**
```kotlin
// Expected when: latitude -50..55 AND longitude 90..180 (Asia-Oceania service area)
// GnssConstellationMatcher.inQzssServiceArea
```

### 4.6 IRNSS/NavIC (India)

| Property | Value |
|----------|-------|
| Operator | Indian Space Research Organisation |
| Satellites | 7 (3 GEO, 4 GSO) |
| Orbital Altitude | ~36,000 km |
| Frequencies | L5 (1176.45 MHz), S (2492.028 MHz) |
| Coverage | India and surrounding area (1500 km radius) |
| Code Type | CDMA |

**Expected Visibility:**
```kotlin
// Expected when: latitude -10..50 AND longitude 50..115 (India and surroundings)
// GnssConstellationMatcher.inNavicServiceArea
```

### 4.7 SBAS (Augmentation Systems)

| System | Region |
|--------|--------|
| WAAS | United States |
| EGNOS | Europe |
| MSAS | Japan |
| GAGAN | India |
| SDCM | Russia |

Provides differential corrections for improved accuracy. Never required by the constellation matcher: many phone chipsets never report SBAS satellites.

---

## 5. Threat Scoring System

### 5.1 Spoofing Likelihood Calculation

The system calculates a spoofing score from 0 to 100 (`GnssSpoofingScorer`). It is a plain sum of evidence, capped at 100; there are no multipliers. A strong fix neither raises nor lowers it (a spoofer's purpose is to hand the receiver a strong, clean fix, so the old "many satellites in the fix" reductions were removed).

**Contributing Factors (Positive):**

| Factor | Score Addition |
|--------|---------------|
| C/N0 FLAT across the sky (2.1) | +60 |
| ... and two or more constellations each FLAT | +10 |
| C/N0 NEAR_FLAT | +30 |
| Low-elevation high-signal satellites (more than 2) | +10 per satellite, at most +40 |
| Any signal above 55 dB-Hz | +15 |
| Position jump in the last minute | +30 |
| GNSS time step in the last minute | +40 |
| Otherwise, receiver clock bias step in the last minute | +20 |
| Receiver gain fell >= 5 dB while the fix stayed healthy | +20 |
| Fix held, no tracked satellite has ephemeris | +10 |
| Missing expected constellations (Constellation Cross-Check) | +10 |
| Fixes from a mock location provider | +10 |
| Network position: sustained disagreement after agreeing recently at this place | +60 |
| Network position: sustained disagreement | +40 |
| Network position: one divergent comparison | +15 |
| Doppler common mode | +25 |
| Code/carrier mismatch | +20 |
| Second band missing | +20 |
| Band gap shift | +10 |
| Altitude mismatch with barometer | +15 |

Each factor only counts while its pattern is enabled. Uniformly weak signals (WEAK_UNIFORM, mean below 25 dB-Hz) add nothing.

**Weak indicators are capped** at 50 together (`WEAK_INDICATORS_MAX`, MEDIUM, below HIGH): near-flat strength, the AGC drop with a healthy fix, no ephemeris, missing constellations, mock provider, a single divergent network comparison, Doppler common mode, code/carrier mismatch, second band missing, band gap shift and the altitude mismatch. Under a roof or in a car several of them occur together for ordinary reasons. Strong indicators (flat sky, low-elevation strong signals, signals over 55 dB-Hz, position jump, clock or GNSS time step, sustained network disagreement) are added in full on top. Flat plus a second indicator of weight 20 or more reaches CRITICAL; flat plus only a 10-15 point indicator stays HIGH.

**Reducing Factors (Strong fix evidence against spoofing):**

| Factor | Score Multiplier |
|--------|-----------------|
| None | - |

The risk level shown in the UI comes from the same score: CRITICAL >= 80, HIGH >= 60, MEDIUM >= 40, LOW >= 20, otherwise NONE (UNKNOWN when too few satellites are tracked). `SPOOFING_DETECTED` is reported at HIGH from 60 and CRITICAL when the score stayed at 80 or more for the whole confirmation run, so FLAT alone reaches HIGH.

### 5.2 Jamming Likelihood Calculation

There is no separate jamming score; jamming is graded by `GnssSignalLossClassifier` (2.3). For the analysis text and the UI, `GnssSatelliteMonitorConversion.kt` turns the grade into a jamming likelihood:

**Contributing Factors:**

| Grade | Likelihood |
|--------|---------------|
| `JAMMING_DETECTED` CRITICAL | 95% |
| `JAMMING_DETECTED` HIGH | 75% |
| `JAMMING_DETECTED` MEDIUM | 50% |
| `SUDDEN_SIGNAL_LOSS` (any level) | 15% |
| No episode, or a collapse not reported | 0% |

### 5.3 Severity Level Mapping

Stored detections take their threat level from the anomaly's confidence (`reportAnomaly`: CRITICAL/HIGH/MEDIUM/LOW confidence map to the same threat level) and their score from `anomalyToDetection` in `GnssSatelliteMonitor.kt`: CRITICAL 95, HIGH 75, MEDIUM 50, LOW 25 (`ThreatScoring.reconcile` then raises LOW to 30, the bottom of its band, when the row is written). Which confidence each anomaly is reported at is listed in section 2.

### 5.4 Anomaly Confidence Levels

| Confidence | Description | Minimum Factors |
|------------|-------------|-----------------|
| CRITICAL | Active attack highly likely | 4+ contributing factors |
| HIGH | Strong indication of attack | 3 contributing factors |
| MEDIUM | Suspicious, investigate | 2 contributing factors |
| LOW | Minor anomaly, monitor | 1 contributing factor |

The factor counts are the `minFactors` values declared on `AnomalyConfidence`; the monitor does not count factors to pick a level. Each check assigns its confidence directly (see the table in section 2).

---

## 6. Real-World Sources

### Academic Papers and Research

1. **"GPS Spoofing and Detection"** - University of Texas at Austin
   - https://radionavlab.ae.utexas.edu/research/gps-spoofing-and-detection
   - Foundational research on civil GPS spoofing techniques

2. **"Assessing the Spoofing Threat: Development of a Portable GPS Civilian Spoofer"** - Humphreys et al., 2008
   - ION GNSS 2008 Conference
   - First public demonstration of civil GPS spoofing

3. **"Detection and Localization of Multiple Spoofing Attackers"** - Psiaki & Humphreys
   - IEEE Transactions on Aerospace and Electronic Systems

### Government and Official Reports

4. **C4ADS Report: "Above Us Only Stars"** (2019)
   - https://c4ads.org/reports/above-us-only-stars/
   - Comprehensive analysis of GPS spoofing around Russian military installations

5. **US Department of Homeland Security GPS Interference Reports**
   - https://www.dhs.gov/science-and-technology/gps-rfi
   - Official government resources on GPS interference

6. **European GNSS Agency (GSA/EUSPA) OSNMA Documentation**
   - https://www.gsc-europa.eu/galileo/services/galileo-open-service-navigation-message-authentication-osnma
   - Official Galileo authentication documentation

### News and Incident Reports

7. **Maritime GPS Spoofing - Black Sea Incidents**
   - https://www.navigation-institute.org/gps-spoofing
   - Documentation of ships reporting false positions

8. **Newark Airport GPS Jammer Incident (2013)**
   - FAA reports of GPS jamming affecting Ground Based Augmentation System
   - Traced to truck driver's personal privacy device

9. **Shanghai Port GPS Interference**
   - MIT Technology Review coverage
   - https://www.technologyreview.com/

### Technical Standards

10. **3GPP TS 38.101-5, TS 36.102**
    - NTN (Non-Terrestrial Network) specifications
    - Defines NTN frequency bands and timing characteristics

11. **GPS Interface Control Document (ICD)**
    - https://www.gps.gov/technical/icwg/
    - Official GPS signal specifications

---

## 7. Runbook: Responding to Detections

### Response Decision Flowchart

The following flowchart guides the response process based on detection type:

```mermaid
flowchart TB
    START[Detection Alert Received] --> TYPE{Detection Type?}

    TYPE -->|Spoofing| SPOOF_START[Spoofing Response]
    TYPE -->|Jamming| JAM_START[Jamming Response]
    TYPE -->|Multipath| MULTI_START[Multipath Response]

    subgraph SpoofResponse["Spoofing Response Protocol"]
        SPOOF_START --> S1[Read the listed indicators]
        S1 --> S2{Map position matches\nwhere you are?}
        S2 -->|Yes| S3[Check network position\ncross-check result]
        S2 -->|No| S4[Treat GNSS position as wrong]
        S3 --> S5[Note which indicators fired]
        S4 --> S5
        S5 --> S6[Log incident details]
        S6 --> S7[Use landmarks / offline map\nuntil GNSS agrees again]
    end

    subgraph JamResponse["Jamming Response Protocol"]
        JAM_START --> J1{Indoor/Obstructed?}
        J1 -->|Yes| J2[Likely environmental]
        J1 -->|No| J3[Move to different location]
        J3 --> J4[Wait 30 seconds]
        J4 --> J5{Signal recovered?}
        J5 -->|Yes| J6[Resume normal operation]
        J5 -->|No| J7[Report suspected jamming]
        J7 --> J8[Use alternative navigation]
    end

    subgraph MultiResponse["Multipath Response Protocol"]
        MULTI_START --> M1{10+ satellites in fix?}
        M1 -->|Yes| M2[Not reported - normal multipath]
        M1 -->|No| M3{Urban environment?}
        M3 -->|Yes| M4[Expect degraded accuracy]
        M3 -->|No| M5[Monitor for changes]
        M4 --> M6[Continue with degraded accuracy]
        M5 --> M6
    end

    style SPOOF_START fill:#ff6b6b,stroke:#c92a2a,color:#000
    style JAM_START fill:#ffd43b,stroke:#fab005,color:#000
    style MULTI_START fill:#69db7c,stroke:#37b24d,color:#000
```

### 7.1 Signal Uniformity Anomaly

**Symptoms:** All satellites showing identical or nearly identical signal strength.

**Verification Steps:**

1. **Check the standard deviation and elevation span in the details:**
   - FLAT (<= 1.5 dB over >= 30 degrees of elevation) = Highly suspicious
   - NEAR_FLAT (<= 2.5 dB) = Monitor closely
   - Open sky is typically 3-6 dB

2. **Cross-validate with other positioning:**
   - Check the Network Position Cross-Check result in the GNSS details (it only has data when other apps use location)
   - Check if position matches visible landmarks

3. **Check environment:**
   - Are you indoors? (Uniformly weak signals are attenuation and are not counted)
   - Are you in a parking garage or tunnel?

4. **Multi-device check:**
   - Ask nearby users if they see same anomaly
   - Single device = possible device issue
   - Multiple devices = possible regional spoofing

### 7.2 Jamming Detection

**Symptoms:** Very few satellites visible, no position fix, degraded signal strength.

**Verification Steps:**

1. **Check the grading evidence in the details:**
   - Receiver gain fell = interference (CRITICAL/HIGH; MEDIUM for a small fall, see 2.3)
   - Receiver gain did not fall = obstruction (signal loss, LOW; on a moving device only an event in the timeline); no gain data and no stillness = signal loss, MEDIUM
   - Gain not available = the app cannot tell blocking from jamming by gain

2. **Confirm environment is suitable for GNSS:**
   - Move to open sky area
   - Exit buildings, parking garages, tunnels
   - Get away from overhead obstructions

3. **Check if truly no signal:**
   - Indoor = expected signal loss (NOT jamming)
   - Parking garage = expected signal loss
   - Open sky with no signal = suspicious

4. **Check other devices:**
   - If only your device affected = likely device issue
   - If multiple devices affected = possible active jamming

5. **Move away from suspected source:**
   - Jammers typically have limited range (5-500m)
   - Try moving 100+ meters and recheck

6. **Report suspected jamming:**
   - In US: FCC (illegal, fines up to $100K)
   - In EU: National spectrum authority

### 7.3 Kremlin-Style Pattern (GPS Anomalous, GLONASS Normal)

**Symptoms:** GPS shows spoofing indicators while GLONASS remains healthy.

**Verification Steps:**

1. **Confirm constellation disparity:**
   - Check whether the flatness group in the details names GPS only (e.g. "GPS L1")
   - Check for a constellation dropout report

2. **Check geographic context:**
   - Are you near a government facility or protected site?
   - This pattern is consistent with state-level spoofing

3. **Cross-validate position:**
   - Check the network position cross-check and visible landmarks

4. **Document for reporting:**
   - Screenshot the anomaly
   - Note time, location, circumstances
   - Report to relevant authorities

### 7.4 Gradual Drift Attack

**Symptoms:** Position slowly drifting in consistent direction over time.

**Verification Steps:**

1. **Compare with visual landmarks:**
   - Can you see the building/street the GPS shows?
   - Is position drifting away from your known location?

2. **Check velocity sanity:**
   - Put the phone down and leave it still: the app reports GNSS movement while the accelerometer shows rest (2.9)
   - If GPS shows movement but you're stationary = spoofing

3. **Airplane mode reset:**
   - Enable airplane mode for 30 seconds
   - Disable and watch GPS re-acquire
   - Note if position "jumps" when re-acquiring

4. **Check time:**
   - Look for a clock anomaly: the app compares GNSS time with the phone's own monotonic clock (2.5)
   - Meaconing shifts time proportionally to position error

### 7.5 When to Take Action

**Take immediate action if:**
- Navigation is actively affected (wrong turn directions)
- Multiple independent indicators present
- Position clearly wrong vs visual reference
- Safety-critical navigation (aviation, maritime)

**Monitor and document if:**
- Single indicator present
- Position appears correct
- Environmental factors may explain anomaly

---

## 8. Environmental Context

### Environmental Context Decision Tree

The following decision tree describes how the environment is classified (it explains alerts; it does not suppress them):

```mermaid
flowchart TB
    START[Signal Anomaly Detected] --> ENV{Check Environment}

    ENV --> INDOOR{Indoor?}
    ENV --> URBAN{Built-up?}
    ENV --> OPEN{Open Sky?}

    INDOOR -->|Yes| IND_CHECK{Mean C/N0 < 25 dB-Hz\nAND fewer satellites in fix\nthan needed?}
    IND_CHECK -->|Yes| IND_SUPPRESS[Described as indoor\nenvironment confidence 20%\nheld 5 minutes]
    IND_CHECK -->|No| INVESTIGATE[Investigate Further]

    URBAN -->|Yes| URB_CHECK{Receiver flags >= 50%\nof signals as multipath?}
    URB_CHECK -->|Yes| URB_SUPPRESS[Described as built-up\nenvironment confidence 60%]
    URB_CHECK -->|No| URB_ALERT[Possible Spoofing\nUrban spoofing rare]

    OPEN -->|Yes| OPEN_CHECK{C/N0 FLAT across the sky?}
    OPEN_CHECK -->|Yes| OPEN_ALERT[HIGH PRIORITY ALERT\nOpen sky + uniform signals\n= Strong spoofing indicator]
    OPEN_CHECK -->|No| NORMAL[Normal Operation]

    subgraph Suppression["Environment confidence"]
        direction LR
        SUP1["Indoor: 20%"]
        SUP2["Built-up: 60%"]
        SUP3["Natural obstruction: 70%"]
        SUP4["Open sky: 100%"]
    end

    style IND_SUPPRESS fill:#69db7c,stroke:#37b24d,color:#000
    style URB_SUPPRESS fill:#ffd43b,stroke:#fab005,color:#000
    style OPEN_ALERT fill:#ff6b6b,stroke:#c92a2a,color:#000
```

**How this is applied in the code:** `assessEnvironmentContext` (`GnssSatelliteMonitorPatterns.kt`) computes a suppression factor (0.8 indoor, 0.4 built-up, 0.3 natural obstruction - no satellite with known position below 30 degrees - otherwise 0). It is shown in the UI and given to the LLM prompt as environment confidence (1 minus the factor); it is not multiplied into the score or the threat level. What actually keeps environmental cases down is in the rules themselves: uniformly weak signals are WEAK_UNIFORM and add nothing (2.1), a responsive AGC that did not fall demotes a loss to LOW signal loss (2.3), and duration alone no longer raises a loss above MEDIUM. The analysis also carries a false-positive likelihood built from measured explanations (weak uniform signals, AGC counter-evidence, moving at onset, built-up surroundings, obstruction), for display only.

### 8.1 Urban Canyon Behavior

**Characteristics:**
- Tall buildings on both sides of street
- Common in downtown areas
- Signal reflections off glass/steel

**Expected GNSS behavior:**
- High signal variance (multipath)
- Reduced satellite visibility
- Position errors of 1-5 meters typical

**False positive risk:** HIGH - Multipath causes signal variations that can look like spoofing.

**Automatic classification:**
```kotlin
// From GnssSatelliteMonitorPatterns.kt
val likelyUrban = multipathRatio >= URBAN_MULTIPATH_RATIO   // 0.5: receiver's own multipath flags,
                                                            // from raw measurements no older than 10 s
// Sets a 0.4 suppression factor (environment confidence 60%); see the note above
// Without raw measurements this is unknown and reported as not built-up
```

### 8.2 Indoor/Tunnel Behavior

**Characteristics:**
- Inside buildings - signals heavily attenuated
- Parking garages - near-total blockage
- Tunnels - complete signal loss

**Expected GNSS behavior:**
- Very weak or no signal
- Few satellites visible
- Position fix unlikely

**False positive risk:** VERY HIGH - Signal loss is normal, NOT jamming.

**Automatic classification:**
```kotlin
// From GnssSatelliteMonitorPatterns.kt
val weakNow = avgCn0 < INDOOR_SIGNAL_THRESHOLD          // 25.0 dB-Hz
              && satellitesUsedInFix < minSatellitesForFix  // 4 by default

// Sets a 0.8 suppression factor (environment confidence 20%); see the note above
// The indoor state is held for 5 minutes after indoor detection
const val INDOOR_SUPPRESSION_DURATION_MS = 300_000L
```

### 8.3 Near Water Reflections

**Characteristics:**
- Lake, ocean, river, or other large water body
- Specular (mirror-like) reflections

**Expected GNSS behavior:**
- Strong multipath
- Signal variance moderately elevated
- Position fix usually maintained

**False positive risk:** MODERATE

### 8.4 Forest/Vegetation

**Characteristics:**
- Dense tree canopy
- Signal attenuation from foliage

**Expected GNSS behavior:**
- Signal attenuation of 10-20 dB
- Reduced satellite visibility
- Position fix may be degraded

### 8.5 When Multipath is NORMAL vs Suspicious

**Normal Multipath (not reported):**
- Position fix maintained with 10+ satellites
- Multipath varies by constellation
- Urban/indoor environment
- Near water or vehicles

**Suspicious Multipath (investigate):**
- ALL constellations affected uniformly
- Very high multipath ratio (>85%)
- No position fix despite open sky
- Multipath pattern inconsistent with environment

---

## 9. Known Limitations

### 9.1 Attacks That Cannot Be Detected

1. **Sophisticated Meaconing:**
   - High-quality replay attacks with correct carrier phase
   - Attacks that maintain time coherence
   - Would need an external time reference or authenticated signals (e.g. Galileo OSNMA), which the app does not use

2. **Multi-Transmitter Spoofing:**
   - Coordinated attack with multiple transmitters
   - Can create realistic signal variance
   - Very expensive and difficult to implement

3. **Simulator-Based Spoofing:**
   - Professional GNSS simulators produce realistic signals
   - May include correct ephemeris and realistic geometry
   - A coherent simulator passes the code/carrier check; only the network position, barometer and motion checks compare with sources outside the GNSS signals

4. **Software Mock Location:**
   - Mock location providers bypass raw measurements
   - Not a radio attack - device-level manipulation
   - Raw measurements show normal operation; the app only flags that fixes come from a mock provider (+10)

### 9.2 False Positive Scenarios

1. **Indoor environments:**
   - Weak signals and reduced variance
   - Uniformly weak signals (mean below 25 dB-Hz) are not counted as flat

2. **Device calibration issues:**
   - Some receivers have AGC that normalizes signal levels
   - May cause artificial signal uniformity

3. **Cold start:**
   - Transient signal anomalies during acquisition
   - Allow time for signals to stabilize

4. **Single constellation visible:**
   - In some regions, not all constellations available
   - QZSS and IRNSS are regional only

5. **Relocated Wi-Fi access points:**
   - The network position can be wrong from the first comparison; such a mismatch is reported at MEDIUM, not HIGH

### 9.3 Hardware Limitations

1. **Consumer-grade receivers:**
   - Limited to civil signals (no military P(Y) code)
   - No access to authenticated signals without OSNMA support
   - Limited multipath mitigation

2. **Raw measurement availability:**
   - Not all Android devices provide raw GNSS measurements
   - API level 24+ required for raw measurements
   - Some OEMs disable raw measurement access
   - Without them the clock, raw-consistency and multipath checks do not run, and AGC is often unavailable

3. **Frequency limitations:**
   - Most consumer devices only receive L1/E1 signals
   - Multi-frequency analysis requires compatible hardware (the dual-frequency check is never assessed on single-band receivers)

4. **Optional sensors and sources:**
   - The barometer check needs a pressure sensor; the stillness checks need an accelerometer
   - The network position cross-check only has data when other apps or the system cause network fixes

5. **Calibration:**
   - The flatness thresholds come from published open-sky phone measurements, not from logs recorded with this app

---

## 10. Technical Reference

### 10.1 C/N0 Signal Strength Reference

C/N0 (Carrier-to-Noise density ratio) is measured in dB-Hz.

| C/N0 (dB-Hz) | Signal Quality | Description |
|--------------|----------------|-------------|
| > 55 | SUSPICIOUS | Too strong for space-based signals |
| 45-55 | EXCELLENT | Best possible conditions |
| 35-45 | GOOD | Typical open sky |
| 25-35 | MEDIUM | Partial obstruction or multipath |
| 15-25 | WEAK | Heavy attenuation (indoor, forest) |
| 0-15 | VERY WEAK | Barely usable |
| < 0 | NOISE | No usable signal |

```kotlin
// From GnssSatelliteMonitor.kt
const val MAX_VALID_CN0_DBH = 55.0  // Above this is suspicious
```

### 10.2 Expected Satellite Counts by Environment

| Environment | Visible Satellites | Used in Fix |
|-------------|-------------------|-------------|
| Open sky | 20-40 | 15-35 |
| Suburban | 15-30 | 10-25 |
| Urban canyon | 8-20 | 5-15 |
| Light forest | 12-25 | 8-18 |
| Dense forest | 5-15 | 3-10 |
| Indoor | 0-5 | 0-3 |
| Parking garage | 0-2 | 0 |

```kotlin
// Thresholds from GnssSatelliteMonitor.kt
const val MIN_SATELLITES_FOR_FIX = 4     // follows the minimum-satellites slider
const val GOOD_FIX_SATELLITES = 10
const val STRONG_FIX_SATELLITES = 30
```

### 10.3 Timing and Latency Reference

**GPS Timing Accuracy:**
- GPS provides time accurate to ~100 nanoseconds
- The app compares GNSS time with the phone's monotonic clock (`elapsedRealtimeNanos`); a step of more than 250 ms while a fix is held is reported (2.5)

**Time-Position Relationship:**
```
Position error (meters) = Time error (seconds) x 299,792,458 m/s

Examples:
- 1 nanosecond error = 0.3 meters position error
- 1 microsecond error = 300 meters position error
- 1 millisecond error = 300 kilometers position error
```

### 10.4 Ephemeris and Almanac Basics

**Ephemeris:**
- Precise orbital parameters for each satellite
- Valid for approximately 4 hours
- Broadcast by each satellite in 30-second frames
- Contains: satellite position (X, Y, Z), velocity, clock corrections
- Cold start requires ~30 seconds to download
- Hot start uses cached ephemeris

**Almanac:**
- Coarse orbital parameters for entire constellation
- Valid for several weeks
- Allows receiver to predict which satellites are visible
- Takes ~12.5 minutes to download complete almanac

**Spoofing Relevance:**
- Spoofed signals must provide valid ephemeris to be believable
- A fix held with no tracked satellite having ephemeris adds +10 to the spoofing score
- Satellites tracked strongly while the receiver's own orbit data places them below the horizon are reported (2.2)

### 10.5 PRN Codes

PRN (Pseudo-Random Noise) codes are unique binary sequences that identify each satellite.

```
GPS C/A code: 1023 chips, 1 millisecond period
Each satellite has unique PRN (PRN 1-32 for GPS)
```

**Spoofing Relevance:**
- GPS C/A codes are publicly documented (easy to spoof)
- Military P(Y) codes are encrypted (very hard to spoof)
- Galileo OSNMA adds cryptographic authentication (not used by the app)

### 10.6 RAIM (Receiver Autonomous Integrity Monitoring)

Background only: RAIM runs inside receivers; the app does not implement it.

```
- Requires 5+ satellites to DETECT a single faulty signal
- Requires 6+ satellites to EXCLUDE the faulty signal
- Computes position using different satellite subsets
- Inconsistent subsets indicate faulty measurement
```

**Limitations:**
- Cannot detect multiple simultaneous faults
- Assumes at most one satellite is faulty
- May not detect sophisticated coordinated spoofing

---

## Appendix: Detection Method Constants Quick Reference

```kotlin
// Signal flatness (GnssCn0Flatness)
const val MIN_SATELLITES = 6
const val MIN_ELEVATION_SPAN_DEG = 30.0               // degrees
const val FLAT_STDDEV_DB = 1.5                        // dB
const val NEAR_FLAT_STDDEV_DB = 2.5                   // dB
const val FLAT_MAX_ELEVATION_EFFECT_DB = 2.0          // dB
const val MIN_MEAN_CN0_DBHZ = 25.0                    // dB-Hz

// Spoofing score (GnssSpoofingScorer)
const val CRITICAL_THRESHOLD = 80f
const val HIGH_THRESHOLD = 60f                        // SPOOFING_DETECTED reported from here
const val MEDIUM_THRESHOLD = 40f                      // NEAR_FLAT uniformity reported from here
const val LOW_THRESHOLD = 20f

// C/N0 thresholds
const val MAX_VALID_CN0_DBH = 55.0                    // dB-Hz

// Satellite count thresholds
const val MIN_SATELLITES_FOR_FIX = 4
const val GOOD_FIX_SATELLITES = 10
const val STRONG_FIX_SATELLITES = 30

// Geometry thresholds
const val SPOOFING_ELEVATION_THRESHOLD = 5.0          // degrees
const val LOW_ELEVATION_HIGH_SIGNAL_CN0 = 40.0        // dB-Hz
const val BELOW_HORIZON_ELEVATION = -5.0              // degrees
const val BELOW_HORIZON_MIN_CN0 = 30.0                // dB-Hz

// Clock (GnssClockAnalyzer; MAX_CLOCK_DRIFT_NS in the monitor)
const val MAX_CLOCK_DRIFT_NS = 1_000_000L             // 1 ms: single step reported alone
var jumpThresholdNs = 100_000L                        // 100 us: smallest step counted
const val RATE_TOLERANCE_NS_PER_S = 500.0
const val TIME_STEP_THRESHOLD_NS = 250_000_000L       // 250 ms

// Environmental description
const val INDOOR_SIGNAL_THRESHOLD = 25.0              // dB-Hz
const val INDOOR_SUPPRESSION_DURATION_MS = 300_000L   // 5 minutes

// Jamming detection
const val JAMMING_MIN_SIGNAL_DROP_DB = 10.0           // dB, strongest-four C/N0

// Signal-loss grading (GnssSignalLossClassifier, GnssAgcTracker)
const val AGC_JAMMING_DROP_DB = 5.0                   // dB
const val AGC_STRONG_DROP_DB = 10.0                   // dB
const val AGC_COUNTER_MAX_DROP_DB = 2.0               // dB
const val STATIONARY_CONFIRM_MS = 20_000L
const val STATIONARY_MAX_SPEED_MPS = 0.5
const val STRUCTURE_ENTRY_WINDOW_MS = 180_000L        // 3 minutes, wording only
const val SAMPLE_MAX_AGE_MS = 10_000L                 // AGC
const val BASELINE_ALPHA = 0.02                       // AGC

// Position (GnssPositionJumpDetector, GnssPositionCrossCheck)
const val DEFAULT_THRESHOLD_M = 100.0                 // position jump
const val MAX_SPEED_MPS = 350.0
const val MAX_SPEED_STEP_MPS2 = 40.0
const val DEFAULT_MIN_DIVERGENCE_M = 500.0            // network cross-check
const val MAX_PAIR_GAP_MS = 15_000L

// Report gate (GnssReportGate)
const val DEFAULT_COOLDOWN_MS = 300_000L              // 5 minutes per type
const val CRITICAL_CONFIRMATION_COUNT = 3             // not for SUSTAINED_TYPES
const val SPOOFING_CONFIRMATION_COUNT = 30
const val MIN_COUNT_SPACING_MS = 800L
```

The constants above are in the `GnssSatelliteMonitor` companion object or the `detection/gnss/` object noted. The threshold sliders map through `detection/config/ThresholdMapping.kt` (default sliders reproduce these values): C/N0 deviation (`cn0DeviationThreshold`) sets the jamming signal drop (`JAMMING_MIN_SIGNAL_DROP_DB`); clock drift (`clockDriftThreshold`) sets both `MAX_CLOCK_DRIFT_NS` and the clock analyzer's `jumpThresholdNs`; minimum satellites sets `MIN_SATELLITES_FOR_FIX`; position jump (`positionJumpThreshold`) sets the position-jump threshold.

---

*Document generated from Flock-You-Android source code analysis. Last updated: December 2026.*
