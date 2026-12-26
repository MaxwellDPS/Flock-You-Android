# Threat Scoring and Detection Framework

## Table of Contents

1. [Overview](#1-overview)
2. [Impact Factors](#2-impact-factors)
3. [Severity Level Mapping](#3-severity-level-mapping)
4. [Real-World Calibration](#4-real-world-calibration)
5. [Known Issues and Tradeoffs](#5-known-issues-and-tradeoffs)
6. [Extending the System](#6-extending-the-system)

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

1. **The level is a claim about evidence.** A CRITICAL finding needs strong evidence, not just a matched pattern.
2. **Each detector scores what it reports.** It knows its evidence best; there is no global formula.
3. **Level and score never disagree.** Every write clamps the score into its level's band.

### How Scores Are Made

| Part | Where | Role |
|------|-------|------|
| Score to level | `ThreatScoring.scoreToSeverity()`, `scoreToThreatLevel()` in `data/model/Detection.kt` | Signature matches take the `threatScore` of the matched pattern (tables in `data/model/`) and derive the level from it. |
| Level / score consistency | `ThreatScoring.scoreBand()`, `alignScore()`, `reconcile()` | Applied by the repositories on every write and by the alert path. |
| Impact factors | `detection/ImpactFactors.kt` | Used by `AlertPrecisionPolicy` (loud or quiet alerts) and shown in the UI. They do not enter any stored score. |

The protocol handlers and monitors (cellular, GNSS, satellite, ultrasonic, RF, rogue WiFi, tracker analysis) set their own scores and levels: a per-pattern constant for BLE / WiFi signature matches, the IMSI-catcher score for cellular (with the downgrade and corroboration floors of `service/CellularScoring.kt`), the confidence mapped to 95 / 75 / 50 / 25 for GNSS, the anomaly type's base score with the monitor's confidence as level for WiFi, RF and ultrasonic anomalies, and a severity base plus context bonuses for satellite. `ThreatScoring.reconcile` then keeps the score inside the band of its level on every write. Details are in the per-protocol documents. Sections 2 and 3 below describe `ImpactFactors` and `ThreatScoring`.

---

## 2. Impact Factors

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
| `CELLULAR_ANOMALY` | 2.0 | Cell change, switching or neighbourhood finding below HIGH |
| `CELLEBRITE_FORENSICS` | 2.0 | Full device extraction capability |
| `GRAYKEY_DEVICE` | 2.0 | Bypasses device encryption |
| `MAN_IN_MIDDLE` | 2.0 | Intercepts all network traffic |

#### High Impact (1.7-1.8)
| Device Type | Impact | Reason |
|-------------|--------|--------|
| `GNSS_SPOOFER` | 1.8 | Can cause physical harm via misdirection |
| `GNSS_JAMMER` | 1.8 | Denies navigation capability |
| `GNSS_ANOMALY` | 1.8 | GNSS observation that is not graded as an attack |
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
| `APPLE_FIND_MY_DEVICE` | 1.5 | Stalking/tracking concern |
| `TILE_TRACKER` | 1.5 | Stalking/tracking concern |
| `SAMSUNG_SMARTTAG` | 1.5 | Stalking/tracking concern |
| `GENERIC_BLE_TRACKER` | 1.5 | Stalking/tracking concern |
| `TRACKING_DEVICE` | 1.5 | General tracking concern |
| `SURVEILLANCE_VAN` | 1.5 | Mobile surveillance platform |
| `VEHICLE_TPMS` | 1.5 | Vehicle that keeps reappearing along the user's route (physical following) |
| `DRONE` | 1.4 | Aerial surveillance capability |
| `SURVEILLANCE_AIRCRAFT` | 1.4 | Aerial surveillance capability |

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
| `ULTRASONIC_JAMMER` | 1.0 | Blocks sound recording |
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

## 3. Severity Level Mapping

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
- Active IMSI catcher: downgrade to 2G with cross-protocol correlation
- Confirmed GPS spoofing attack affecting navigation
- Known forensics device actively scanning
- Tracker following user for extended period with multiple sightings

**User guidance**: Take immediate protective action. Consider leaving the area, turning off wireless radios, or contacting authorities.

### HIGH (70-89)

**Definition**: High probability threat requiring immediate investigation.

**What it means**: Strong indicators of a real threat, but not fully confirmed.

**Examples**:
- Downgrade to 2G onto an unknown cell tower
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
- Neighbor's Ring doorbell or an Amazon Sidewalk device

**User guidance**: Log for future reference. Watch for patterns over time.

### INFO (0-29)

**Definition**: Notable observation that is not threatening.

**What it means**: Detection is interesting for awareness but not a security concern.

**Examples**:
- Retail Bluetooth beacon
- Sub-GHz remote or sensor that belongs to the place

**User guidance**: No action needed. Informational only.

---

## 4. Real-World Calibration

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

The loop above describes how the project tunes its constants between releases; it is not an in-app learning mechanism. Marking a detection as a false positive or confirming it as a threat in the app updates that stored detection only; with "Feedback Learning" on, verdicts on a device type also move the confidence shown with an AI analysis (`ai/AnalysisFeedbackTracker.kt`), never a level or score. Scores and impact factors are compile-time constants.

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

### Sensitivity

The user picks a protection preset (`ESSENTIAL`, `BALANCED`, `PARANOID`, `CUSTOM` in `data/ProtectionPreset.kt`) and can move the per-sensor threshold sliders, which reach the detectors through `detection/config/ThresholdMapping.kt`.

### Ongoing Tuning

Thresholds may be adjusted based on:
- User feedback on false positive rates
- New threat research and attack techniques
- Device-specific quirks discovered in the field
- Regional variations in cellular network behavior

---

## 5. Known Issues and Tradeoffs

### False Positive vs False Negative Balance

> The rule in force is `.claude/rules/detections.md`; where the paragraph below differs, that one applies.

The current calibration prioritizes **reducing false positives** at the cost of potentially missing some real threats. This decision was made because:

- False positives erode user trust faster than missed detections build it
- Users can increase sensitivity if they prefer more alerts
- Most users are not under active targeted surveillance

**If you are a high-risk individual**, consider the Paranoid protection preset (all patterns except the opt-in WiFi Aware Remote ID, more sensitive thresholds) and accepting more false positives.

### Environmental Sensitivity

The system may produce different results in different environments:

| Environment | Effect | Mitigation |
|-------------|--------|------------|
| Urban canyon | More GNSS false positives | Multipath pattern off by default; a spoofing report needs a sustained run of frames |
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

## 6. Extending the System

### Adding New Detection Types

To add a new device type:

1. Add the type to `DeviceType` enum in `Detection.kt`
2. Add impact factor in `detection/ImpactFactors.kt` (`ImpactFactorsTest` fails for a `DeviceType` without an entry)
3. Add detection method to `DetectionMethod` enum if needed
4. Update relevant handler to detect the new type
5. Add the profile, plain wording and advice; the full list is in [docs/dev/adding-detections.md](../dev/adding-detections.md)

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
5. **Justify the score**: say in a comment what evidence the level rests on

---

## Appendix: Code References

| File | Description |
|------|-------------|
| `detection/ThreatScoring.kt` | Severity bands, level/score consistency |
| `detection/ImpactFactors.kt` | Impact factor per device type |
| `data/model/Detection.kt` | Data models and enums, `scoreToThreatLevel()` |
| `service/AlertPrecisionPolicy.kt` | Which alerts are delivered loud or quiet (uses impact factors) |
| `service/CellularScoring.kt` | Cellular (IMSI-catcher) score |

All paths are relative to `app/src/main/java/com/flockyou/`.
