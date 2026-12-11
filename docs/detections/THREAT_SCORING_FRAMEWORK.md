# Threat Scoring and Detection Framework

## Table of Contents

1. [Overview](#1-overview)
2. [Core Scoring Formula](#2-core-scoring-formula)
3. [Impact Factors](#3-impact-factors)
4. [Confidence Adjustments](#4-confidence-adjustments)
5. [Base Likelihood Estimates](#5-base-likelihood-estimates)
6. [Severity Level Mapping](#6-severity-level-mapping)
7. [Aggregate Threat Calculation](#7-aggregate-threat-calculation)
8. [Detection Handler Architecture](#8-detection-handler-architecture)
9. [Detection Registry](#9-detection-registry)
10. [Real-World Calibration](#10-real-world-calibration)
11. [Debug Output](#11-debug-output)
12. [Known Issues and Tradeoffs](#12-known-issues-and-tradeoffs)
13. [Extending the System](#13-extending-the-system)

---

## 1. Overview

### Why Proper Threat Scoring Matters

Surveillance detection is a high-stakes domain where both false positives and false negatives have serious consequences:

- **False positives** erode user trust and cause alert fatigue. A user who sees "CRITICAL: IMSI Catcher Detected!" when their phone simply changed to a different legitimate cell tower will stop taking alerts seriously.

- **False negatives** leave users vulnerable. Missing a real tracking device or cell site simulator defeats the entire purpose of the application.

The Flock-You threat scoring framework is designed to balance these concerns by producing **calibrated severity levels** that actually correspond to the probability and potential impact of real threats.

### Problems with Naive Scoring

Many surveillance detection apps use simplistic scoring that leads to poor user experience:

1. **Pattern match = HIGH threat**: Just because a device name matches a suspicious pattern does not mean it is actually a threat. A Ring doorbell at a neighbor's house is not the same as a targeted surveillance operation.

2. **Ignoring confidence**: A single, brief detection at weak signal strength should not produce the same alert as a persistent detection with multiple confirming indicators.

3. **Ignoring context**: GPS signal anomalies in an urban canyon are usually multipath reflections, not spoofing attacks. Context matters.

4. **Score inflation**: Stacking bonuses for multiple matches without proper calibration leads to maximum scores for benign situations.

### Design Principles

The Flock-You threat scoring framework follows these principles:

1. **Severity = Probability x Impact**: A CRITICAL alert means there is a high probability of a high-impact threat. Not just that a pattern matched.

2. **Conservative by default**: The system is calibrated to reduce false positives at the cost of potentially missing some real threats. Users can increase sensitivity if desired.

3. **Transparent reasoning**: Every score includes a full breakdown of how it was calculated, enabling debugging and user understanding.

4. **Extensible**: New detection types and protocols can be added without modifying the core scoring logic.

### What the App Uses Today

Not every part of this framework is on the live detection path. As of v0.0.14:

| Part | Where | Used by the running app |
|------|-------|-------------------------|
| Severity bands (score to level) | `ThreatScoring.scoreToSeverity()`, `scoreToThreatLevel()` in `data/model/Detection.kt` | Yes. Pattern matches take the `threatScore` of the matched pattern (pattern tables in `data/model/`) and derive the level from it (for example `BleDetectionHandler`, `WifiDetectionHandler`, `CustomRuleMatcher`). |
| Level / score consistency | `ThreatScoring.scoreBand()`, `alignScore()`, `reconcile()` | Yes. Applied by the repositories on every write and by the alert path (see [Section 6](#6-severity-level-mapping)). |
| Impact factors | `detection/ImpactFactors.kt` | Yes. Used by `calculateThreatLevel()` in `Detection.kt` and by `AlertPrecisionPolicy` (loud vs. quiet alerts). |
| `calculateThreatLevel(baseLikelihood, deviceType, ...)` | `data/model/Detection.kt` | Yes, by `BleAddressTracker`. Same formula, with a shorter list of confidence adjustments. |
| Full formula `ThreatScoring.calculateThreat(ThreatInput)` | `detection/ThreatScoring.kt` | No caller in the app code; exercised by `ThreatScoringTest`. |
| `BaseDetectionHandler.calculateProperThreatScore()` | `detection/handler/DetectionHandler.kt` | No caller in the app code. |
| Aggregate threat (`ThreatScoring.calculateAggregateThreat`, `DetectionRegistry.calculateAggregateThreat`) | `detection/` | No caller in the app code. |

The protocol handlers and monitors (cellular, GNSS, satellite, ultrasonic, RF, rogue WiFi, tracker analysis) compute their own scores and levels; those are described in the per-protocol documents. Sections 2 to 5 and 7 below describe what the `ThreatScoring` code computes when it is called.

---

## 2. Core Scoring Formula

The threat scoring system uses the following formula:

```
threat_score = base_likelihood x impact_factor x confidence
```

### Visual Formula Representation

```mermaid
flowchart LR
    subgraph Inputs
        L["base_likelihood<br/>(0-100%)"]
        I["impact_factor<br/>(0.5-2.0)"]
        C["confidence<br/>(0.1-1.0)"]
    end

    subgraph Calculation
        M["MULTIPLY"]
    end

    subgraph Output
        S["threat_score<br/>(0-100)"]
    end

    L --> M
    I --> M
    C --> M
    M --> S

    style L fill:#e1f5fe
    style I fill:#fff3e0
    style C fill:#f3e5f5
    style S fill:#e8f5e9
```

### Formula Components

| Component | Range | Description |
|-----------|-------|-------------|
| `base_likelihood` | 0-100% | Probability this detection represents a real threat |
| `impact_factor` | 0.5-2.0 | Potential harm if the threat is real |
| `confidence` | 0.1-1.0 | Quality/reliability of the detection |

### Why This Formula Was Chosen

The multiplicative formula ensures that **all three factors must be significant** for a high threat score:

- A 20% likelihood with 2.0 impact and 0.5 confidence = score of 20 (LOW)
- A 70% likelihood with 2.0 impact and 0.8 confidence = score of 112, capped at 100 (CRITICAL)

This prevents the naive problem where "IMSI catcher detected!" produces a CRITICAL alert even when the actual likelihood is only 20%.

### Scoring Pipeline Flowchart

```mermaid
flowchart TD
    A[Detection Event] --> B[Calculate Base Likelihood]
    B --> C{Lookup Device Type}
    C --> D[Apply Impact Factor]
    D --> E[Gather Confidence Indicators]
    E --> F[Adjust Confidence]
    F --> G[Multiply Components]
    G --> H{Score > 100?}
    H -->|Yes| I[Cap at 100]
    H -->|No| J[Use Raw Score]
    I --> K[Map to Severity Level]
    J --> K
    K --> L[Generate Alert]

    style A fill:#ffcdd2
    style L fill:#c8e6c9
```

### Example Calculations

The confidence values in Examples 2 and 3 are illustrative inputs. Section 4 lists the adjustments `calculateThreat()` actually applies.

**Example 1: Likely false positive**
```
Scenario: Single cell tower change while stationary
- base_likelihood: 25% (normal network optimization is common)
- impact_factor: 2.0 (IMSI catchers intercept communications)
- confidence: 0.1 (0.5 - 0.3 single indicator - 0.2 brief detection = 0.0, clamped to the 0.1 minimum)

Score = 25 x 2.0 x 0.1 = 5 (INFO)
```

```mermaid
flowchart LR
    L1["25%"] --> M1["x"]
    I1["2.0"] --> M1
    C1["0.1"] --> M1
    M1 --> S1["= 5"]
    S1 --> SEV1["INFO"]

    style S1 fill:#e3f2fd
    style SEV1 fill:#bbdefb
```

**Example 2: Moderate concern**
```
Scenario: Unknown cell tower in familiar area, persistent
- base_likelihood: 35% (could be new tower or threat)
- impact_factor: 2.0 (IMSI catchers intercept communications)
- confidence: 0.7 (persistent, moderate signal, known area)

Score = 35 x 2.0 x 0.7 = 49 (LOW)
```

```mermaid
flowchart LR
    L2["35%"] --> M2["x"]
    I2["2.0"] --> M2
    C2["0.7"] --> M2
    M2 --> S2["= 49"]
    S2 --> SEV2["LOW"]

    style S2 fill:#fff9c4
    style SEV2 fill:#ffee58
```

**Example 3: Confirmed threat**
```
Scenario: Encryption downgrade + unknown cell + cross-protocol correlation
- base_likelihood: 75% (encryption downgrade is strong indicator)
- impact_factor: 2.0 (IMSI catchers intercept communications)
- confidence: 0.9 (multiple indicators, cross-protocol confirmed)

Score = 75 x 2.0 x 0.9 = 135, capped at 100 (CRITICAL)
```

```mermaid
flowchart LR
    L3["75%"] --> M3["x"]
    I3["2.0"] --> M3
    C3["0.9"] --> M3
    M3 --> S3["= 135"]
    S3 --> CAP["Cap at 100"]
    CAP --> SEV3["CRITICAL"]

    style S3 fill:#ffcdd2
    style SEV3 fill:#ef5350
```

---

## 3. Impact Factors

Impact factors represent the **potential harm** if a detected threat is real. Higher impact means more severe consequences.

The single source of the values is `detection/ImpactFactors.kt` (`ImpactFactors.get(deviceType)`); `ThreatScoring.getImpactFactor()` delegates to it. Every `DeviceType` must have an entry (enforced by `ImpactFactorsTest`); a type without one would get 1.0.

### Impact Factor Hierarchy

```mermaid
graph TD
    subgraph "Maximum Impact (2.0)"
        MAX["IMSI Catcher<br/>Forensics Device<br/>MitM Attack"]
    end

    subgraph "High Impact (1.7-1.8)"
        HIGH["GPS Spoofer/Jammer<br/>RF Jammer<br/>WiFi Pineapple<br/>Rogue AP"]
    end

    subgraph "Hacking Tools (1.5-1.9)"
        HACK["Flipper Zero (1.5)<br/>Flipper BLE Spam (1.9)<br/>Hak5 tools, HackRF, Proxmark"]
    end

    subgraph "Significant Impact (1.4-1.5)"
        SIG["AirTag/Tile/SmartTag<br/>Surveillance Van<br/>Vehicle TPMS<br/>Drone"]
    end

    subgraph "Moderate Impact (1.2-1.3)"
        MOD["Hidden Camera<br/>Packet Sniffer<br/>ALPR/Facial Recognition"]
    end

    subgraph "Standard Impact (1.0)"
        STD["Body Camera<br/>Police Vehicle<br/>CCTV Camera"]
    end

    subgraph "Lower Impact (0.7-0.8)"
        LOW["Ring/Nest/Wyze<br/>Amazon Sidewalk<br/>Consumer IoT"]
    end

    subgraph "Minimal Impact (0.5-0.6)"
        MIN["Speed Camera<br/>Toll Reader<br/>Traffic Sensor"]
    end

    MAX --> HIGH --> HACK --> SIG --> MOD --> STD --> LOW --> MIN

    style MAX fill:#d32f2f,color:#fff
    style HIGH fill:#f57c00,color:#fff
    style HACK fill:#fb8c00,color:#fff
    style SIG fill:#fbc02d
    style MOD fill:#ffeb3b
    style STD fill:#cddc39
    style LOW fill:#8bc34a
    style MIN fill:#4caf50,color:#fff
```

### Impact Factor Scale

| Factor | Meaning | Examples |
|--------|---------|----------|
| 2.0 | Maximum impact - intercepts all communications, can cause physical harm | IMSI catcher, forensics device, MitM |
| 1.7-1.8 | High impact - can cause physical harm via misdirection or denial, active attack tools | GPS spoofer/jammer, RF jammer, WiFi Pineapple, rogue AP |
| 1.5-1.9 | Hacking tools - context-dependent | Flipper Zero (1.5), Flipper in BLE spam mode (1.9), Hak5 tools, HackRF, Proxmark |
| 1.4-1.5 | Significant impact - stalking/tracking concern | AirTag, Tile, SmartTag, surveillance van, vehicle TPMS, drone |
| 1.2-1.3 | Moderate impact - privacy violations | Hidden camera, smart glasses, LPR, facial recognition |
| 1.0 | Standard impact - surveillance but known type | Body camera, CCTV, police equipment |
| 0.7-0.8 | Lower impact - consumer IoT devices | Ring doorbell, Nest camera, Sidewalk |
| 0.5-0.6 | Minimal impact - traffic/infrastructure | Speed camera, toll reader, traffic sensor |

### Complete Impact Factor Table

#### Maximum Impact (2.0)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `STINGRAY_IMSI` | 2.0 | Intercepts all cellular communications |
| `CELLEBRITE_FORENSICS` | 2.0 | Full device extraction capability |
| `GRAYKEY_DEVICE` | 2.0 | Bypasses device encryption |
| `MAN_IN_MIDDLE` | 2.0 | Intercepts all network traffic |

#### High Impact (1.7-1.8)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `GNSS_SPOOFER` | 1.8 | Can cause physical harm via misdirection |
| `GNSS_JAMMER` | 1.8 | Denies navigation capability |
| `RF_JAMMER` | 1.8 | Denies all wireless communications |
| `WIFI_PINEAPPLE` | 1.8 | Network attack platform |
| `ROGUE_AP` | 1.7 | Credential theft capability |

#### Hacking Tools (1.5-1.9)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `FLIPPER_ZERO_SPAM` | 1.9 | Flipper Zero in active BLE spam mode |
| `USB_RUBBER_DUCKY` | 1.8 | Keystroke injection |
| `BASH_BUNNY` | 1.8 | Multi-function attack platform |
| `KEYCROC` | 1.8 | Keylogger |
| `PROXMARK` | 1.7 | RFID cloning and analysis |
| `LAN_TURTLE` | 1.7 | Covert network access |
| `SHARK_JACK` | 1.7 | Network attack tool |
| `HACKRF_SDR` | 1.6 | Software-defined radio |
| `SCREEN_CRAB` | 1.6 | HDMI capture |
| `FLIPPER_ZERO` | 1.5 | Multi-tool, context-dependent |
| `GENERIC_HACKING_TOOL` | 1.5 | Unclassified hacking tool |

#### Significant Impact (1.4-1.5)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `AIRTAG` | 1.5 | Stalking/tracking concern |
| `TILE_TRACKER` | 1.5 | Stalking/tracking concern |
| `SAMSUNG_SMARTTAG` | 1.5 | Stalking/tracking concern |
| `GENERIC_BLE_TRACKER` | 1.5 | Stalking/tracking concern |
| `TRACKING_DEVICE` | 1.5 | General tracking concern |
| `SURVEILLANCE_VAN` | 1.5 | Mobile surveillance platform |
| `VEHICLE_TPMS` | 1.5 | Vehicle that keeps reappearing along the user's route (physical following) |
| `DRONE` | 1.4 | Aerial surveillance capability |

#### Moderate Impact (1.2-1.3)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `HIDDEN_CAMERA` | 1.3 | Covert video recording |
| `SMART_GLASSES` | 1.3 | Wearable camera that can record bystanders |
| `HIDDEN_TRANSMITTER` | 1.3 | Covert audio/data transmission |
| `PACKET_SNIFFER` | 1.3 | Network traffic capture |
| `FLOCK_SAFETY_CAMERA` | 1.2 | ALPR/vehicle tracking |
| `LICENSE_PLATE_READER` | 1.2 | Vehicle tracking |
| `FACIAL_RECOGNITION` | 1.2 | Biometric identification |
| `CLEARVIEW_AI` | 1.2 | Mass facial recognition |
| `PALANTIR_DEVICE` | 1.2 | Data aggregation |
| `RAVEN_GUNSHOT_DETECTOR` | 1.2 | Audio surveillance |
| `SHOTSPOTTER` | 1.2 | Audio surveillance |

#### Standard Impact (1.0)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `BODY_CAMERA` | 1.0 | Overt recording |
| `POLICE_VEHICLE` | 1.0 | Known surveillance platform |
| `POLICE_RADIO` | 1.0 | Communications equipment |
| `MOTOROLA_POLICE_TECH` | 1.0 | Police communications |
| `AXON_POLICE_TECH` | 1.0 | Police technology |
| `L3HARRIS_SURVEILLANCE` | 1.0 | Known surveillance vendor |
| `CCTV_CAMERA` | 1.0 | Overt surveillance |
| `PTZ_CAMERA` | 1.0 | Overt surveillance |
| `THERMAL_CAMERA` | 1.0 | Specialized imaging |
| `NIGHT_VISION` | 1.0 | Specialized imaging |
| `ULTRASONIC_BEACON` | 1.0 | Cross-device tracking |
| `SATELLITE_NTN` | 1.0 | Satellite communications |
| `UNKNOWN_SURVEILLANCE` | 1.0 | Unclassified surveillance device |
| `PENGUIN_SURVEILLANCE` | 1.0 | Known surveillance vendor |
| `PIGVISION_SYSTEM` | 1.0 | Known surveillance vendor |

#### Lower Impact (0.7-0.8)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `RING_DOORBELL` | 0.8 | Consumer IoT - not targeted |
| `NEST_CAMERA` | 0.8 | Consumer IoT - not targeted |
| `WYZE_CAMERA` | 0.8 | Consumer IoT - not targeted |
| `ARLO_CAMERA` | 0.8 | Consumer IoT - not targeted |
| `EUFY_CAMERA` | 0.8 | Consumer IoT - not targeted |
| `BLINK_CAMERA` | 0.8 | Consumer IoT - not targeted |
| `SIMPLISAFE_DEVICE` | 0.8 | Consumer security system |
| `ADT_DEVICE` | 0.8 | Consumer security system |
| `VIVINT_DEVICE` | 0.8 | Consumer security system |
| `AMAZON_SIDEWALK` | 0.7 | Mesh network, not targeted |
| `BLUETOOTH_BEACON` | 0.7 | Retail/location tracking |
| `RETAIL_TRACKER` | 0.7 | Commercial tracking |
| `CROWD_ANALYTICS` | 0.7 | Aggregate analysis |

#### Minimal Impact (0.5-0.6)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `SPEED_CAMERA` | 0.6 | Traffic enforcement |
| `RED_LIGHT_CAMERA` | 0.6 | Traffic enforcement |
| `TOLL_READER` | 0.6 | Infrastructure |
| `SURVEILLANCE_INFRASTRUCTURE` | 0.6 | General infrastructure |
| `TRAFFIC_SENSOR` | 0.5 | Non-identifying |
| `FLEET_VEHICLE` | 0.5 | Commercial tracking |
| `RF_INTERFERENCE` | 0.5 | Environmental, not attack |
| `RF_ANOMALY` | 0.5 | May be benign |

---

## 4. Confidence Adjustments

Confidence represents how reliable the detection is. The system starts at a **neutral confidence of 0.5** and applies adjustments based on various factors.

### Confidence Adjustment Flow

```mermaid
flowchart TD
    START["Base Confidence<br/>0.5"] --> CHECK{Evaluate<br/>Indicators}

    CHECK --> POS["Positive Adjustments"]
    CHECK --> NEG["Negative Adjustments"]

    subgraph Positive[" "]
        POS --> P1["+0.3 Cross-protocol correlation"]
        POS --> P2["+0.2 Multiple indicators"]
        POS --> P3["+0.2 Persistence over time"]
        POS --> P4["+0.15 Known threat pattern"]
        POS --> P5["+0.1 High signal strength"]
        POS --> P6["+0.1 Behavioral match"]
    end

    subgraph Negative[" "]
        NEG --> N1["-0.5 Known false positive"]
        NEG --> N2["-0.3 Single weak indicator"]
        NEG --> N3["-0.3 Multipath likely"]
        NEG --> N4["-0.2 Very low signal"]
        NEG --> N5["-0.2 Consumer device"]
        NEG --> N6["-0.2 Brief detection"]
    end

    P1 --> SUM["Sum All Adjustments"]
    P2 --> SUM
    P3 --> SUM
    P4 --> SUM
    P5 --> SUM
    P6 --> SUM
    N1 --> SUM
    N2 --> SUM
    N3 --> SUM
    N4 --> SUM
    N5 --> SUM
    N6 --> SUM

    SUM --> CLAMP{"Clamp to<br/>0.1 - 1.0"}
    CLAMP --> FINAL["Final Confidence"]

    style START fill:#e3f2fd
    style FINAL fill:#c8e6c9
    style Positive fill:#e8f5e9
    style Negative fill:#ffebee
```

### Positive Adjustments (Increase Confidence)

| Factor | Adjustment | Condition |
|--------|------------|-----------|
| Multiple confirming indicators | +0.2 | More than one pattern matched |
| High signal strength | +0.1 | RSSI > -50 dBm |
| Good signal strength | +0.05 | RSSI > -60 dBm |
| Persistence over time | +0.2 | Seen more than 3 times or detected for more than 5 minutes |
| Cross-protocol correlation | +0.3 | Same threat seen on multiple protocols (strongest indicator) |
| Known threat pattern | +0.15 | Constant `KNOWN_THREAT_PATTERN`; not applied by `calculateThreat()`, which uses the `EXACT` match quality bonus below instead |
| Behavioral match | +0.1 | Constant `BEHAVIORAL_MATCH`; defined but not applied by `calculateThreat()` |

The signal strength adjustments (positive and negative) are applied only to a measured RSSI. An RSSI of 0 means "unknown" (subsystem and anomaly detections) and gets no signal adjustment.

### Negative Adjustments (Decrease Confidence)

| Factor | Adjustment | Condition |
|--------|------------|-----------|
| Single weak indicator | -0.3 | Only one pattern matched (significant penalty) |
| Known false positive pattern | -0.5 | Matches known benign pattern |
| Low signal strength | -0.1 | RSSI < -80 dBm |
| Very low signal strength | -0.2 | RSSI < -90 dBm |
| Common consumer device | -0.2 | Known consumer IoT device type |
| Stationary in known area | -0.15 | Device is stationary in a known safe area |
| Brief detection | -0.2 | Seen only once briefly (< 30 seconds) |
| Multipath likely | -0.3 | `GNSS_SPOOFER` or `GNSS_JAMMER` detection while the environment is flagged urban or indoor |

Either the "multiple confirming indicators" bonus or the "single weak indicator" penalty is always applied: `calculateThreat()` adds +0.2 when `hasMultipleIndicators` is set and -0.3 otherwise.

### Match Quality Bonuses

The quality of pattern matching also affects confidence:

| Match Quality | Bonus | Description |
|---------------|-------|-------------|
| `EXACT` | +0.15 | Exact match to known threat signature |
| `STRONG` | +0.10 | Multiple patterns matched |
| `PARTIAL` | +0.00 | Single pattern matched (neutral) |
| `WEAK` | -0.10 | Partial pattern match |
| `HEURISTIC` | -0.20 | Only behavioral/heuristic match |

### Confidence Calculation Example

```
Starting confidence: 0.5

Detection: AirTag seen 5 times over 10 minutes, RSSI -55 dBm
+ Good signal strength: +0.05
+ Persistence: +0.2
- Single indicator: -0.3

Final confidence: 0.5 + 0.05 + 0.2 - 0.3 = 0.45
```

### Final Score Adjustments

After `likelihood x impact x confidence` is capped to 0-100 (`rawScore`), `calculateThreat()` applies two edge-case adjustments to get `adjustedScore`, which is the score mapped to a severity:

| Condition | Effect |
|-----------|--------|
| Multiple indicators AND cross-protocol correlation AND confidence > 0.7 | Score x 1.1 (capped at 100) |
| Seen once AND RSSI < -80 dBm AND no multiple indicators | Score x 0.7 |

```mermaid
flowchart LR
    B["0.5<br/>Base"] --> A1["+0.05<br/>Signal"]
    A1 --> A2["+0.2<br/>Persist"]
    A2 --> A3["-0.3<br/>Single"]
    A3 --> F["0.45<br/>Final"]

    style B fill:#e3f2fd
    style A1 fill:#c8e6c9
    style A2 fill:#c8e6c9
    style A3 fill:#ffcdd2
    style F fill:#fff9c4
```

---

## 5. Base Likelihood Estimates

Base likelihood represents the **probability that a detection of this type is a real threat**. Values are conservative to reduce false positives.

### High Confidence Detection Methods (70-85%)

| Detection Method | Likelihood | Rationale |
|------------------|------------|-----------|
| Exact known threat match | 85% | Known malicious signature |
| Encryption downgrade (2G) | 75% | Strong IMSI catcher indicator |
| Active GNSS spoofing | 70% | Multiple spoofing indicators present |

### Medium Confidence Detection Methods (35-55%)

| Detection Method | Likelihood | Rationale |
|------------------|------------|-----------|
| Tracker following | 55% | Same tracker at multiple locations |
| Suspicious cell parameters | 50% | Unusual but not conclusive cell data |
| GNSS signal anomaly | 40% | Could be spoofing or environmental |
| Unknown cell tower | 35% | Cell not in database, could be new |

### Lower Confidence Detection Methods (15-30%)

| Detection Method | Likelihood | Rationale |
|------------------|------------|-----------|
| Single pattern match | 30% | One pattern matched, no confirmation |
| Cell change while stationary | 25% | Often normal network optimization |
| Brief ultrasonic | 20% | Short detection, uncertain source |
| GNSS multipath | 15% | Usually just reflection, not attack |

### Informational Detection Methods (5-15%)

| Detection Method | Likelihood | Rationale |
|------------------|------------|-----------|
| Bluetooth beacon (retail) | 15% | Common in stores, not targeted |
| Known consumer device | 10% | Ring doorbell, smart home camera |
| Normal network handoff | 5% | Expected cellular behavior |

---

## 6. Severity Level Mapping

The final threat score maps to severity levels with specific thresholds:

### Severity Level State Diagram

```mermaid
stateDiagram-v2
    [*] --> INFO : Score 0-29
    INFO --> LOW : Score >= 30
    LOW --> MEDIUM : Score >= 50
    MEDIUM --> HIGH : Score >= 70
    HIGH --> CRITICAL : Score >= 90

    INFO --> INFO : Score < 30
    LOW --> INFO : Score drops < 30
    LOW --> LOW : 30 <= Score < 50
    MEDIUM --> LOW : Score drops < 50
    MEDIUM --> MEDIUM : 50 <= Score < 70
    HIGH --> MEDIUM : Score drops < 70
    HIGH --> HIGH : 70 <= Score < 90
    CRITICAL --> HIGH : Score drops < 90
    CRITICAL --> CRITICAL : Score >= 90

    note right of INFO
        No action needed
        Informational only
    end note

    note right of LOW
        Log and watch
        Monitor for patterns
    end note

    note right of MEDIUM
        Monitor closely
        Investigate if persists
    end note

    note right of HIGH
        Investigate immediately
        Check surroundings
    end note

    note right of CRITICAL
        Immediate action needed
        Consider leaving area
    end note
```

### Severity Thresholds

| Severity | Score Range | User Action |
|----------|-------------|-------------|
| CRITICAL | 90-100 | Immediate action needed |
| HIGH | 70-89 | Investigate immediately |
| MEDIUM | 50-69 | Monitor closely |
| LOW | 30-49 | Log and watch |
| INFO | 0-29 | Notable but not threatening |

### Level and Score Are Kept Consistent

A detection's threat **level** is authoritative, and its stored score is kept inside the band of that level:

- `ThreatScoring.scoreBand(level)` returns the range from the table above.
- `ThreatScoring.alignScore(score, level)` clamps a score into that range.
- `ThreatScoring.reconcile(detection)` returns the detection with its score moved into its level's band. The repositories apply it on every write (insert, escalation, update) and the alert path applies it before alerting, so a stored or alerted detection never shows a score from another level's band.

The level wins because every alert decision is made on it (notification settings, subsystem "alert on HIGH/CRITICAL", popups, automation minimum level), and several sources set it deliberately below what a raw type score says. For example `RogueWifiMonitor` derives the level from its confidence in the evidence while the score is the anomaly type's base score. Clamping the score changes no alert and no level.

### Comparing Threat Levels in Code

The `ThreatLevel` enum is declared most severe first (`CRITICAL, HIGH, MEDIUM, LOW, INFO`), so `ordinal` and `compareTo` run backwards. Code compares and sorts on `ThreatLevel.severity` (INFO = 0 ... CRITICAL = 4), for example `level.severity >= ThreatLevel.HIGH.severity`.

### Severity Level Visual Scale

```mermaid
graph LR
    subgraph scale[" "]
        direction LR
        I["INFO<br/>0-29"]
        L["LOW<br/>30-49"]
        M["MEDIUM<br/>50-69"]
        H["HIGH<br/>70-89"]
        C["CRITICAL<br/>90-100"]
    end

    I --> L --> M --> H --> C

    style I fill:#e3f2fd,stroke:#1976d2
    style L fill:#fff9c4,stroke:#f9a825
    style M fill:#ffe0b2,stroke:#ef6c00
    style H fill:#ffccbc,stroke:#e64a19
    style C fill:#ffcdd2,stroke:#c62828
```

### CRITICAL (90-100)

**Definition**: Confirmed active threat requiring immediate action.

**What it means**: High probability of a real, high-impact threat with strong confirming evidence.

**Examples**:
- Active IMSI catcher with encryption downgrade and cross-protocol correlation
- Confirmed GPS spoofing attack affecting navigation
- Known forensics device actively scanning
- Tracker following user for extended period with multiple sightings

**User guidance**: Take immediate protective action. Consider leaving the area, turning off wireless radios, or contacting authorities.

### HIGH (70-89)

**Definition**: High probability threat requiring immediate investigation.

**What it means**: Strong indicators of a real threat, but not fully confirmed.

**Examples**:
- Encryption downgrade to 2G with unknown cell tower
- Tracker seen at 3+ different locations over time
- Multiple surveillance devices detected in unusual configuration
- GNSS anomalies consistent with spoofing in non-urban area

**User guidance**: Investigate the situation. Check surroundings, verify detection details, prepare to take action.

### MEDIUM (50-69)

**Definition**: Moderate concern requiring close monitoring.

**What it means**: Possible threat with some concerning indicators, but also plausible benign explanations.

**Examples**:
- Unknown cell tower in familiar area
- New tracker detected nearby (first sighting)
- Suspicious WiFi network at multiple locations
- Unusual but not conclusive RF activity

**User guidance**: Monitor the situation. If indicators persist or strengthen, escalate to HIGH.

### LOW (30-49)

**Definition**: Possible concern that should be logged and watched.

**What it means**: Detection has some threat characteristics, but most likely benign.

**Examples**:
- Single cell change while stationary (normal optimization)
- Brief ultrasonic detection (could be TV ad beacon)
- Weak signal detection at edge of range
- Consumer device with slightly unusual characteristics

**User guidance**: Log for future reference. Watch for patterns over time.

### INFO (0-29)

**Definition**: Notable observation that is not threatening.

**What it means**: Detection is interesting for awareness but not a security concern.

**Examples**:
- Neighbor's Ring doorbell
- Retail Bluetooth beacon
- Known Amazon Sidewalk bridge
- Normal cellular handoff

**User guidance**: No action needed. Informational only.

---

## 7. Aggregate Threat Calculation

When multiple detections occur, the framework can calculate an **aggregate threat level** that is smarter than simply taking the maximum or counting HIGH threats.

There are two implementations of the same algorithm: `DetectionRegistry.calculateAggregateThreat(detections, timeWindowMs)` works on stored `Detection` rows and returns `AggregateThreatResult` (described below), and `ThreatScoring.calculateAggregateThreat(AggregateInput)` works on `ThreatResult` summaries and returns `AggregateResult`. Neither is called by the app code in v0.0.14. Cross-detection correlation shown in the app comes from `ai/correlation/CrossDomainAnalyzer.kt`.

### Aggregate Threat Calculation Flow

```mermaid
flowchart TD
    A["Multiple Detections"] --> B["Filter by Time Window<br/>(default 30 min)"]
    B --> C["Group by Incident<br/>(time + location proximity)"]
    C --> D{"Detect Patterns"}

    D --> E["Check Recurring Types<br/>(same device 3+ times)"]
    D --> F["Check Cross-Protocol<br/>(multiple protocols)"]

    E --> G["Apply Correlation Boost"]
    F --> G

    G --> H{"Apply Multipliers"}
    H --> I["Cross-protocol: x1.2"]
    H --> J["Recurring: x1.15"]
    H --> K["Recent HIGH/CRIT: x1.1"]

    I --> L["Weight by Recency"]
    J --> L
    K --> L

    L --> M["Clamp to 0-100"]
    M --> N["Final Aggregate Score"]

    style A fill:#e3f2fd
    style N fill:#c8e6c9
```

### Aggregation Algorithm

```kotlin
fun calculateAggregateThreat(detections: List<Detection>, timeWindowMs: Long = 30 * 60 * 1000L): AggregateThreatResult
```

#### Step 1: Filter Recent Detections

Only detections within the specified time window (default 30 minutes) are considered.

#### Step 2: Group Into Incidents

Detections are grouped into "incidents" based on spatial and temporal proximity:
- **Same incident**: Within 5 minutes of the previous detection AND within ~50 meters (latitude and longitude each differ by less than 0.0005 degrees); detections without a location count as the same place
- This prevents a single surveillance device seen multiple times from artificially inflating the threat level

#### Step 3: Pattern Detection

The system looks for concerning patterns:
- **Recurring types**: Same device type seen 3+ times (suggestive of targeted surveillance)
- **Cross-protocol correlation**: The recent detections come from more than one protocol

#### Step 4: Calculate Aggregate Score

```
Starting score = highest individual threat score

If cross-protocol correlation: score *= 1.2 (+20%)
If recurring pattern: score *= 1.15 (+15%)
If very recent HIGH/CRITICAL (last 5 min): score *= 1.1 (+10%)

Final score = clamped to 0-100
```

### Aggregate Result Fields

| Field | Description |
|-------|-------------|
| `overallSeverity` | Final aggregated severity level |
| `overallScore` | Numerical score (0-100) |
| `incidentCount` | Number of unique incidents (deduplicated) |
| `detectionCount` | Total raw detection count |
| `highestThreatDetection` | The single most severe detection |
| `correlatedProtocols` | Set of protocols that detected threats |
| `hasCorrelation` | Whether cross-protocol correlation exists |
| `hasRecurringPattern` | Whether recurring patterns detected |
| `reasoning` | Human-readable explanation |

### Example Aggregate Calculation

```
Detections in last 30 minutes:
1. AirTag at Location A, 10:00 AM, score 45 (LOW)
2. AirTag at Location A, 10:02 AM, score 45 (LOW) - same incident
3. AirTag at Location B, 10:30 AM, score 55 (MEDIUM)
4. Unknown BLE at Location B, 10:31 AM, score 40 (LOW)

Incidents: 2 (A and B)
Cross-protocol: No (all BLE)
Recurring pattern: Yes (AirTag seen 3x)

Aggregate score:
- Start with highest: 55
- Recurring pattern bonus: 55 * 1.15 = 63
- Final: 63 (MEDIUM)

Result: MEDIUM aggregate threat, 2 incidents, recurring tracker pattern
```

```mermaid
flowchart LR
    subgraph Input["Detections"]
        D1["AirTag @ A<br/>10:00 - 45"]
        D2["AirTag @ A<br/>10:02 - 45"]
        D3["AirTag @ B<br/>10:30 - 55"]
        D4["Unknown @ B<br/>10:31 - 40"]
    end

    subgraph Group["Incidents"]
        I1["Incident A<br/>(D1 + D2)"]
        I2["Incident B<br/>(D3 + D4)"]
    end

    subgraph Calc["Calculation"]
        MAX["Max: 55"]
        BOOST["x1.15<br/>Recurring"]
        FINAL["= 63<br/>MEDIUM"]
    end

    D1 --> I1
    D2 --> I1
    D3 --> I2
    D4 --> I2

    I1 --> MAX
    I2 --> MAX
    MAX --> BOOST
    BOOST --> FINAL

    style FINAL fill:#ffe0b2
```

---

## 8. Detection Handler Architecture

The detection system uses a handler-based architecture where each protocol has a dedicated handler.

Two sets of classes exist, and they are easy to confuse:

- **Protocol handlers** do the detection work: `BleDetectionHandler`, `WifiDetectionHandler`, `CellularDetectionHandler`, `GnssDetectionHandler`, `UltrasonicDetectionHandler`, `RfDetectionHandler`, `SatelliteDetectionHandler` (all in `detection/handler/`). They are called by the scanning service and its monitors, use their own context types (`BleDetectionContext`, `WifiDetectionContext`, ...) and do **not** implement the `DetectionHandler<T>` interface.
- **Registry adapters** implement `DetectionHandler<T>` by extending `BaseDetectionHandler<T>`: `BleRegistryHandler`, `WifiRegistryHandler`, `CellularRegistryHandler`, `SatelliteRegistryHandler`, `UltrasonicRegistryHandler`, `GnssRegistryHandler`, `RfRegistryHandler` (`detection/handler/RegistryHandlerAdapters.kt`). They give the `DetectionRegistry` a uniform view (protocol, device types, device profiles) and wrap the protocol handler where one is injected. `BleRegistryHandler.analyze()` returns null: BLE analysis is done by the scanning service through `BleDetectionHandler`.

### Detection Handler Class Diagram

```mermaid
classDiagram
    class DetectionHandler~T~ {
        <<interface>>
        +protocol: DetectionProtocol
        +supportedDeviceTypes: Set~DeviceType~
        +supportedMethods: Set~DetectionMethod~
        +handlerId: String
        +displayName: String
        +analyze(context: T): DetectionResult?
        +getDeviceProfile(deviceType: DeviceType): DeviceTypeProfile?
        +generatePrompt(detection: Detection, enrichedData: Any?): String
        +getThresholds(): DetectionThresholds
        +matchesPattern(scanResult: Any): PatternMatch?
        +canHandle(context: DetectionContext): Boolean
        +cleanup()
        +startMonitoring()
        +stopMonitoring()
        +updateLocation(latitude: Double, longitude: Double)
        +destroy()
        +getProfile(deviceType: DeviceType): DeviceTypeProfile?
    }

    class BaseDetectionHandler~T~ {
        <<abstract>>
        #deviceProfiles: MutableMap~DeviceType, DeviceTypeProfile~
        +updateThresholds(newThresholds: DetectionThresholds)
        #registerProfile(profile: DeviceTypeProfile)
        #registerProfiles(profiles: DeviceTypeProfile...)
        #createResult(): DetectionResult
        #calculateAggregateConfidence(matches): Float
        #calculateAggregateThreatScore(matches): Int
        #calculateProperThreatScore(): ThreatCalculationResult
    }

    class BleRegistryHandler {
        +protocol: BLUETOOTH_LE
        +analyze(context: BluetoothLe): DetectionResult?
    }

    class WifiRegistryHandler {
        +protocol: WIFI
        +analyze(context: WiFi): DetectionResult?
        +getHandler(): WifiDetectionHandler
    }

    class CellularRegistryHandler {
        +protocol: CELLULAR
        +getHandler(): CellularDetectionHandler
    }

    class GnssRegistryHandler {
        +protocol: GNSS
        +getHandler(): GnssDetectionHandler
    }

    class UltrasonicRegistryHandler {
        +protocol: AUDIO
        +getHandler(): UltrasonicDetectionHandler
    }

    class RfRegistryHandler {
        +protocol: RF
        +getHandler(): RfDetectionHandler
    }

    class SatelliteRegistryHandler {
        +protocol: SATELLITE
        +getHandler(): SatelliteDetectionHandler
    }

    DetectionHandler <|.. BaseDetectionHandler
    BaseDetectionHandler <|-- BleRegistryHandler
    BaseDetectionHandler <|-- WifiRegistryHandler
    BaseDetectionHandler <|-- CellularRegistryHandler
    BaseDetectionHandler <|-- GnssRegistryHandler
    BaseDetectionHandler <|-- UltrasonicRegistryHandler
    BaseDetectionHandler <|-- RfRegistryHandler
    BaseDetectionHandler <|-- SatelliteRegistryHandler
```

### Base Handler Interface

```kotlin
interface DetectionHandler<T : DetectionContext> {
    val protocol: DetectionProtocol
    val supportedDeviceTypes: Set<DeviceType>
    val supportedMethods: Set<DetectionMethod>
    val handlerId: String        // default: "${protocol.name}_handler"
    val displayName: String      // default: "${protocol.displayName} Detection Handler"

    fun analyze(context: T): DetectionResult?
    fun getDeviceProfile(deviceType: DeviceType): DeviceTypeProfile?
    fun generatePrompt(detection: Detection, enrichedData: Any? = null): String
    fun getThresholds(): DetectionThresholds
    fun matchesPattern(scanResult: Any): PatternMatch?
    fun canHandle(context: DetectionContext): Boolean   // default: context type matches protocol

    // Lifecycle methods (default: no-op)
    fun cleanup()
    fun startMonitoring()
    fun stopMonitoring()
    fun updateLocation(latitude: Double, longitude: Double)
    fun destroy()

    fun getProfile(deviceType: DeviceType): DeviceTypeProfile?   // delegates to getDeviceProfile
}
```

### Detection Context Hierarchy

Each protocol has a specific context type containing protocol-appropriate data:

| Context Type | Protocol | Key Fields |
|--------------|----------|------------|
| `BluetoothLe` | BLUETOOTH_LE | deviceName, macAddress, serviceUuids, manufacturerData, advertisementData, isConnectable, txPowerLevel |
| `WiFi` | WIFI | ssid, bssid, channel, frequency, capabilities, isHidden, seenCount |
| `Cellular` | CELLULAR | mcc, mnc, lac, cid, psc, arfcn, networkType, isRoaming, previousCellInfo |
| `Gnss` | GNSS | satellites, hdop, pdop, fixType, cn0DbHz, agcLevel |
| `Audio` | AUDIO | frequencyHz, amplitudeDb, duration, spectralPeaks, modulationType, isUltrasonic |
| `RfSpectrum` | RF | frequencyHz, bandwidthHz, powerDbm, modulationType, signalType, isAnomaly |
| `Satellite` | SATELLITE | satelliteId, orbitType, elevation, azimuth, expectedTiming, actualTiming, handoffReason |

These are the subclasses of the sealed class `DetectionContext` in `DetectionHandler.kt`. Every context also carries `timestamp`, `rssi`, `latitude` and `longitude`.

```mermaid
classDiagram
    class DetectionContext {
        <<sealed>>
        +timestamp: Long
        +rssi: Int
        +latitude: Double?
        +longitude: Double?
    }

    class BluetoothLe {
        +deviceName: String?
        +macAddress: String
        +serviceUuids: List~String~
        +manufacturerData: Map~Int, ByteArray~
        +advertisementData: ByteArray?
        +isConnectable: Boolean
        +txPowerLevel: Int?
    }

    class WiFi {
        +ssid: String
        +bssid: String
        +channel: Int
        +frequency: Int
        +capabilities: String
        +isHidden: Boolean
        +seenCount: Int
    }

    class Cellular {
        +mcc: Int
        +mnc: Int
        +lac: Int
        +cid: Long
        +psc: Int?
        +arfcn: Int?
        +networkType: String
        +isRoaming: Boolean
        +previousCellInfo: CellSnapshot?
    }

    class Gnss {
        +satellites: List~SatelliteInfo~
        +hdop: Float?
        +pdop: Float?
        +fixType: GnssFixType
        +cn0DbHz: Float?
        +agcLevel: Float?
    }

    class Audio {
        +frequencyHz: Int
        +amplitudeDb: Double
        +duration: Long
        +spectralPeaks: List~Int~
        +modulationType: String?
        +isUltrasonic: Boolean
    }

    class RfSpectrum {
        +frequencyHz: Long
        +bandwidthHz: Long
        +powerDbm: Double
        +modulationType: String?
        +signalType: String?
        +isAnomaly: Boolean
    }

    class Satellite {
        +satelliteId: String
        +orbitType: String
        +elevation: Float
        +azimuth: Float
        +expectedTiming: Long?
        +actualTiming: Long?
        +handoffReason: String?
    }

    DetectionContext <|-- BluetoothLe
    DetectionContext <|-- WiFi
    DetectionContext <|-- Cellular
    DetectionContext <|-- Gnss
    DetectionContext <|-- Audio
    DetectionContext <|-- RfSpectrum
    DetectionContext <|-- Satellite
```

### Base Detection Handler

The `BaseDetectionHandler<T>` abstract class provides common functionality:

- Threshold storage (`getThresholds()`, `updateThresholds()`; starts with `DefaultDetectionThresholds`)
- Device profile registration and lookup (`registerProfile()`, `registerProfiles()`)
- A default AI prompt for LLM analysis (`generatePrompt()`)
- Aggregate confidence and threat score calculation over pattern matches
- Threat calculation using the formula (`calculateProperThreatScore()`, returns `ThreatCalculationResult`)

`calculateProperThreatScore()` has its own private impact table that lists fewer device types than `ImpactFactors.kt` (types it does not list, including all hacking tools, get 1.0), and it has no caller in the app code.

### Handler Registration

The registry adapters are provided into a Hilt multibinding set (`@IntoSet` in `di/DetectionModule.kt`) and injected into the `DetectionRegistry` constructor as `Set<DetectionHandler<*>>`. The registry indexes each one by:
- Which protocol it handles (one handler per protocol; a later one replaces the earlier)
- Which device types it lists in `supportedDeviceTypes`

---

## 9. Detection Registry

The `DetectionRegistry` is the central coordination point for all detection handlers.

The registry is a lookup service. It is **not** on the path of a detection: scan results go from the scanning service to the protocol handlers directly, and stored detections go through `DetectionProcessor` and the repositories. In v0.0.14 the registry is used by the AI analysis code (`ai/DetectionAnalyzer.kt`, `ai/PatternAnalyzer.kt`, `ai/AnalysisHelpers.kt`), which reads device profiles from it with `getProfile(deviceType)`.

### Detection Flow

```mermaid
sequenceDiagram
    participant Scanner as Protocol Scanner / Monitor
    participant Service as ScanningService
    participant Handler as Protocol handler (e.g. BleDetectionHandler)
    participant Processor as DetectionProcessor
    participant Repo as Detection repository
    participant UI as Alert System

    Scanner->>Service: Scan result / anomaly
    Service->>Handler: Analyze
    Handler->>Handler: Match patterns, set score and level
    Handler-->>Service: Detection
    Service->>Processor: Handle detection
    Processor->>Repo: Store (ThreatScoring.reconcile on every write)
    Processor->>UI: Alert if the alert policies allow it
```

### Responsibilities

1. **Handler Management**: Maintains mappings from protocols and device types to handlers
2. **Lookup Services**: Provides efficient lookup by protocol or device type
3. **Lifecycle Coordination**: Starts/stops all handlers together
4. **Aggregate Calculation**: Calculates aggregate threat from multiple detections
5. **Statistics**: Provides threat statistics for dashboard displays

### Key Methods

```kotlin
// Get handler by protocol
fun getHandler(protocol: DetectionProtocol): DetectionHandler<*>?

// Get handler that can detect a device type
fun getHandlerForDeviceType(deviceType: DeviceType): DetectionHandler<*>?

// Register custom handler at runtime
fun registerCustomHandler(handler: DetectionHandler<*>)

// Get the profile for a device type from the handler mapped to it
fun getProfile(deviceType: DeviceType): DeviceTypeProfile?

// Calculate aggregate threat
fun calculateAggregateThreat(detections: List<Detection>, timeWindowMs: Long = 30 * 60 * 1000L): AggregateThreatResult

// Get threat statistics
fun getThreatStatistics(detections: List<Detection>): ThreatStatistics
```

### Thread Safety

The registry uses `ConcurrentHashMap` for handler storage and is safe for concurrent access from multiple scanning threads.

### Custom Handler Registration

The system supports runtime registration of custom handlers for extensibility:

```kotlin
registry.registerCustomHandler(myCustomBleHandler)
```

A custom handler replaces the registered handler for the same protocol. Nothing in the app calls `registerCustomHandler()` in v0.0.14; there is no plugin mechanism that uses it.

---

## 10. Real-World Calibration

### Calibration Feedback Loop

```mermaid
flowchart TD
    A["Detection Event"] --> B["User Alert"]
    B --> C{"User Feedback"}

    C -->|"Confirm Threat"| D["Increase likelihood<br/>for similar patterns"]
    C -->|"False Positive"| E["Decrease likelihood<br/>Add to FP patterns"]
    C -->|"No Feedback"| F["No change"]

    D --> G["Update Thresholds"]
    E --> G
    F --> H["Continue monitoring"]

    G --> I["Improved Accuracy"]
    I --> J["Better Detections"]
    J --> A

    H --> A

    style A fill:#e3f2fd
    style I fill:#c8e6c9
    style J fill:#c8e6c9
```

The loop above describes how the project tunes its constants between releases; it is not an in-app learning mechanism. Marking a detection as a false positive or confirming it as a threat in the app updates that stored detection only. The likelihood, impact and confidence values are compile-time constants.

### How Thresholds Were Determined

The threat scoring thresholds are based on:

1. **Published research** on cell site simulator detection and tracker identification
2. **Field testing** in various environments (urban, suburban, rural)
3. **False positive analysis** from beta users
4. **Threat model analysis** considering attacker capabilities and user risk profiles

### Testing Methodology

Calibration involved:

1. **Baseline collection**: Recording normal device behavior across diverse environments
2. **Known threat testing**: Testing against actual AirTags, WiFi Pineapples, and simulated cellular anomalies
3. **Environmental variation**: Testing in urban canyons, indoor, outdoor, moving vs stationary
4. **Threshold tuning**: Adjusting until false positive rate was acceptable without missing known threats

### Sensitivity Presets

`DetectionHandler.kt` defines three `DetectionThresholds` presets. `BaseDetectionHandler` starts with `DefaultDetectionThresholds`; nothing in the app selects the other two in v0.0.14 (`updateThresholds()` has no caller). The sensitivity the user chooses in the app is a **protection preset** (`ESSENTIAL`, `BALANCED`, `PARANOID`, `CUSTOM` in `data/ProtectionPreset.kt`) plus the per-protocol threshold sliders in Detection Settings, which reach the detectors through `detection/config/ThresholdMapping.kt`.

```mermaid
graph LR
    subgraph Presets["Sensitivity Presets"]
        LOW["Low Sensitivity<br/>Min False Positives"]
        DEF["Default<br/>Balanced"]
        HIGH["High Sensitivity<br/>Max Detection"]
    end

    LOW --- DEF --- HIGH

    style LOW fill:#c8e6c9
    style DEF fill:#fff9c4
    style HIGH fill:#ffcdd2
```

#### Default Thresholds
```kotlin
minRssi = -90
minConfidence = 0.3f
minThreatScore = 20
cacheExpiryMs = 30 minutes
minSightingsRequired = 1
sightingWindowMs = 1 minute
reportLowConfidence = true
```

#### High Sensitivity (Maximum Detection)
```kotlin
minRssi = -95
minConfidence = 0.15f
minThreatScore = 10
cacheExpiryMs = 60 minutes
minSightingsRequired = 1
sightingWindowMs = 2 minutes
reportLowConfidence = true
```
**Tradeoff**: More detections, more false positives

#### Low Sensitivity (Minimum False Positives)
```kotlin
minRssi = -80
minConfidence = 0.6f
minThreatScore = 50
cacheExpiryMs = 15 minutes
minSightingsRequired = 2
sightingWindowMs = 30 seconds
reportLowConfidence = false
```
**Tradeoff**: Fewer false positives, may miss some real threats

### Ongoing Tuning

Thresholds may be adjusted based on:
- User feedback on false positive rates
- New threat research and attack techniques
- Device-specific quirks discovered in the field
- Regional variations in cellular network behavior

---

## 11. Debug Output

The threat scoring system provides comprehensive debug output for troubleshooting and verification.

### Debug Output Structure

```mermaid
classDiagram
    class ThreatCalculationResult {
        +rawScore: Int
        +severity: ThreatLevel
        +likelihood: Int
        +impactFactor: Double
        +confidence: Double
        +confidenceFactors: List~String~
        +reasoning: String
        +isSignificantThreat: Boolean
        +isLikelyFalsePositive: Boolean
        +toDebugMap(): Map~String, Any~
    }

    class ThreatResult {
        +rawScore: Int
        +adjustedScore: Int
        +severity: ThreatLevel
        +likelihood: Int
        +impactFactor: Double
        +confidence: Double
        +confidenceFactors: List~String~
        +reasoning: String
    }

    class AggregateThreatResult {
        +overallSeverity: ThreatLevel
        +overallScore: Int
        +incidentCount: Int
        +detectionCount: Int
        +highestThreatDetection: Detection?
        +correlatedProtocols: Set~DetectionProtocol~
        +hasCorrelation: Boolean
        +hasRecurringPattern: Boolean
        +reasoning: String
        +requiresImmediateAction: Boolean
        +requiresMonitoring: Boolean
        +toDebugMap(): Map~String, Any~
    }
```

`ThreatResult` is returned by `ThreatScoring.calculateThreat()` and exported with `ThreatScoring.generateDebugExport(result)`. `ThreatCalculationResult` is returned by `BaseDetectionHandler.calculateProperThreatScore()`. `AggregateThreatResult` is returned by `DetectionRegistry.calculateAggregateThreat()`. The three are independent types.

### ThreatResult Debug Export

```kotlin
fun generateDebugExport(result: ThreatResult): Map<String, Any>
```

Returns a map containing:

| Field | Type | Description |
|-------|------|-------------|
| `raw_score` | Int | Raw calculated score (0-100) |
| `adjusted_score` | Int | Score after edge case adjustments |
| `severity` | String | ThreatLevel enum name |
| `severity_display` | String | Human-readable severity |
| `likelihood_percent` | Int | Base likelihood used |
| `impact_factor` | Double | Impact factor for device type |
| `confidence_percent` | Int | Final confidence percentage |
| `confidence_factors` | List<String> | Factors that affected confidence |
| `reasoning` | String | Human-readable calculation breakdown |
| `calculation_formula` | String | The actual formula with values |

### ThreatCalculationResult Debug Export

```kotlin
fun toDebugMap(): Map<String, Any>
```

Returns:

| Field | Type | Description |
|-------|------|-------------|
| `raw_score` | Int | Calculated score |
| `severity` | String | ThreatLevel name |
| `severity_display` | String | Display name |
| `likelihood_percent` | Int | Base likelihood |
| `impact_factor` | Double | Impact multiplier |
| `confidence_percent` | Int | Confidence percentage |
| `confidence_factors` | List<String> | Applied adjustments |
| `reasoning` | String | Full explanation |
| `is_significant_threat` | Boolean | MEDIUM or higher |
| `is_likely_false_positive` | Boolean | Score below 30 and confidence below 0.4 |
| `formula` | String | Calculation formula |

### Debug Data Flow

```mermaid
flowchart LR
    subgraph Input
        TI["ThreatInput<br/>- likelihood<br/>- deviceType<br/>- rssi<br/>- indicators"]
    end

    subgraph Processing
        CALC["Calculate Score"]
        ADJ["Apply Adjustments"]
        MAP["Map to Severity"]
    end

    subgraph Output
        TR["ThreatResult"]
        DEBUG["Debug Map"]
    end

    TI --> CALC
    CALC --> ADJ
    ADJ --> MAP
    MAP --> TR
    TR --> DEBUG

    DEBUG --> F1["raw_score"]
    DEBUG --> F2["severity"]
    DEBUG --> F3["confidence_factors"]
    DEBUG --> F4["reasoning"]
    DEBUG --> F5["formula"]

    style DEBUG fill:#fff9c4
```

### AggregateThreatResult Debug Export

```kotlin
fun toDebugMap(): Map<String, Any>
```

Returns:

| Field | Type | Description |
|-------|------|-------------|
| `overall_severity` | String | Aggregate severity name |
| `overall_severity_display` | String | Display name |
| `overall_score` | Int | Aggregate score |
| `incident_count` | Int | Deduplicated incidents |
| `detection_count` | Int | Total detections |
| `correlated_protocols` | List<String> | Protocol names |
| `has_cross_protocol_correlation` | Boolean | Multi-protocol detected |
| `has_recurring_pattern` | Boolean | Same type recurring |
| `requires_immediate_action` | Boolean | HIGH/CRITICAL |
| `requires_monitoring` | Boolean | MEDIUM |
| `highest_threat_device` | String | Top threat device name ("none" if there is none) |
| `highest_threat_score` | Int | Top threat score |
| `reasoning` | String | Full breakdown |

### Interpreting Debug Data

When troubleshooting an unexpected score:

1. **Check likelihood**: Is the base likelihood appropriate for the detection method?
2. **Check impact**: Is the impact factor correct for the device type?
3. **Check confidence factors**: Which adjustments were applied? Any unexpected ones?
4. **Check reasoning**: Does the human-readable explanation make sense?
5. **Compare formula**: Does `likelihood * impact * confidence = raw_score`?

---

## 12. Known Issues and Tradeoffs

### False Positive vs False Negative Balance

The current calibration prioritizes **reducing false positives** at the cost of potentially missing some real threats. This decision was made because:

- False positives erode user trust faster than missed detections build it
- Users can increase sensitivity if they prefer more alerts
- Most users are not under active targeted surveillance

**If you are a high-risk individual**, consider the Paranoid protection preset (all patterns enabled, more sensitive thresholds) and accepting more false positives.

### Environmental Sensitivity

The system may produce different results in different environments:

| Environment | Effect | Mitigation |
|-------------|--------|------------|
| Urban canyon | More GNSS false positives | Multipath penalty applied |
| Dense WiFi | More WiFi false positives | Consumer device recognition |
| Indoor | Weaker signals, more variability | Signal strength adjustments |
| Moving | More cell changes | Movement context considered |

### Device-Specific Variations

Some devices report different RSSI ranges or have BLE scanning quirks:

- Older Android devices may have less accurate RSSI
- Some devices truncate manufacturer data
- Background scanning restrictions vary by Android version

The system uses conservative thresholds that work across devices, but optimal calibration may vary.

### Known Limitations

1. **Cell tower database**: Unknown towers may be legitimate new installations
2. **Consumer device identification**: New IoT devices may not be recognized
3. **Regional variations**: Cellular network behavior varies by country/carrier
4. **Sophisticated attacks**: Advanced threats may evade pattern-based detection

---

## 13. Extending the System

### Adding New Detection Types

To add a new device type:

1. Add the type to `DeviceType` enum in `Detection.kt`
2. Add impact factor in `detection/ImpactFactors.kt` (`ImpactFactorsTest` fails for a `DeviceType` without an entry)
3. Add detection method to `DetectionMethod` enum if needed
4. Update relevant handler to detect the new type

### Adding a New Handler

To add a handler for a new protocol:

1. Create a context class extending `DetectionContext` (a sealed class in `DetectionHandler.kt`; also add the new case to `DetectionHandler.canHandle()`)
2. Implement `DetectionHandler<YourContext>`
3. Extend `BaseDetectionHandler` for common functionality
4. Register with dependency injection: add an `@IntoSet` provider in `di/DetectionModule.kt`

```kotlin
@Singleton
class MyProtocolHandler @Inject constructor() : BaseDetectionHandler<DetectionContext.MyProtocol>() {

    override val protocol = DetectionProtocol.MY_PROTOCOL
    override val supportedDeviceTypes = setOf(DeviceType.MY_DEVICE)
    override val supportedMethods = setOf(DetectionMethod.MY_METHOD)

    override fun analyze(context: DetectionContext.MyProtocol): DetectionResult? {
        // Your detection logic here
        val threatResult = calculateProperThreatScore(   // returns ThreatCalculationResult
            baseLikelihood = 50,
            deviceType = DeviceType.MY_DEVICE,
            rssi = context.rssi,
            hasMultipleIndicators = false
        )
        // Return DetectionResult
    }

    override fun matchesPattern(scanResult: Any): PatternMatch? {
        // Pattern matching logic
    }
}
```

### Calibrating Impact Factors

When adding a new device type, consider:

1. **What is the worst case if this is a real threat?**
   - Physical harm possible: 1.8-2.0
   - Communications intercepted: 2.0
   - Privacy violated: 1.2-1.5
   - Inconvenience only: 0.5-0.8

2. **Is the harm targeted or incidental?**
   - Targeted at individual: Higher impact
   - Mass surveillance: Moderate impact
   - Passive infrastructure: Lower impact

3. **Can the user mitigate it?**
   - No mitigation possible: Higher impact
   - Easy to avoid: Lower impact

### Testing New Heuristics

When developing new detection heuristics:

1. **Collect baseline data**: Record normal behavior
2. **Test against known threats**: Verify detection
3. **Calculate false positive rate**: Run against baseline
4. **Adjust thresholds**: Tune until FP rate acceptable
5. **Document likelihood**: Add to base likelihood table

---

## Appendix: Code References

### Main Source Files

| File | Description |
|------|-------------|
| `detection/ThreatScoring.kt` | Core threat calculation logic, severity bands, level/score consistency |
| `detection/ImpactFactors.kt` | Impact factor per device type |
| `detection/handler/DetectionHandler.kt` | Handler interface, base class, contexts, threshold presets |
| `detection/handler/RegistryHandlerAdapters.kt` | Registry adapters (the `DetectionHandler<T>` implementations) |
| `detection/DetectionRegistry.kt` | Central handler lookup, aggregate threat |
| `data/model/Detection.kt` | Data models and enums, `scoreToThreatLevel()`, `calculateThreatLevel()` |
| `service/AlertPrecisionPolicy.kt` | Which alerts are delivered loud or quiet (uses impact factors) |

All paths are relative to `app/src/main/java/com/flockyou/`.

### Key Classes

| Class | Purpose |
|-------|---------|
| `ThreatScoring` | Singleton with all scoring logic |
| `ThreatInput` | Input data for threat calculation |
| `ThreatResult` | Complete calculation result |
| `ThreatCalculationResult` | Result of `BaseDetectionHandler.calculateProperThreatScore()` |
| `ImpactFactors` | Singleton with the impact factor table |
| `DetectionHandler<T>` | Protocol handler interface |
| `BaseDetectionHandler<T>` | Common handler functionality |
| `DetectionRegistry` | Handler coordination |
| `AggregateThreatResult` | Multi-detection analysis |

### Configuration Objects

| Object | Purpose |
|--------|---------|
| `ConfidenceAdjustments` | Confidence modifier constants |
| `BaseLikelihoods` | Base likelihood constants |
| `DefaultDetectionThresholds` | Standard sensitivity |
| `HighSensitivityThresholds` | Maximum detection |
| `LowSensitivityThresholds` | Minimum false positives |

---

*Document Version: 1.1*
*Last Updated: 2026-01-21*
*Framework Version: Based on ThreatScoring.kt and related detection classes*
