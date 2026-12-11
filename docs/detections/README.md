# Flock-You Detection System Documentation

## Master Index

> **Last Updated:** January 2026
> **Version:** 1.0.0

---

## Visual Overview

### Detection System Architecture

```mermaid
flowchart TB
    subgraph Sensors["Sensor Layer"]
        BLE[BLE Scanner]
        WiFi[WiFi Scanner]
        Cell[Cellular Monitor]
        GNSS[GNSS Receiver]
        Audio[Audio Analyzer]
        RF[RF Analyzer]
    end

    subgraph Processing["Processing Layer"]
        Handlers[Detection Handlers]
        Registry[Detection Registry]
        Scoring[Threat Scoring Engine]
        LLM[On-Device LLM Analysis]
    end

    subgraph Output["Output Layer"]
        Alert[User Alert]
    end

    BLE --> Handlers
    WiFi --> Handlers
    Cell --> Handlers
    GNSS --> Handlers
    Audio --> Handlers
    RF --> Handlers

    Handlers --> Registry
    Registry --> Scoring
    Scoring --> LLM
    LLM --> Alert

    style Sensors fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style Processing fill:#16213e,stroke:#e94560,color:#fff
    style Output fill:#0f3460,stroke:#00ff88,color:#fff
```

### Protocol Coverage Mind Map

```mermaid
mindmap
    root((Flock-You<br/>Detection))
        BLUETOOTH_LE
            Trackers
                AirTag
                Tile
                SmartTag
            Surveillance
                Body Cameras
                Police Radios
            Hacking Tools
                Flipper Zero
                BLE Spam
        WIFI
            ALPR Cameras
                Flock Safety
                License Readers
            Forensics
                Cellebrite
                GrayKey
            Rogue APs
                Evil Twin
                Karma Attack
        CELLULAR
            IMSI Catchers
                StingRay
                Hailstorm
            Cell Anomalies
                Encryption Downgrade
                Rapid Switching
        GNSS
            Spoofing
            Jamming
            Signal Manipulation
        AUDIO
            Ultrasonic Beacons
                SilverPush
                Alphonso
            Retail Tracking
        RF
            Hidden Bugs
            Drones/UAV
            RF Jammers
        SATELLITE
            NTN Anomalies
            Forced Handoffs
```

### Threat Level Pyramid

```mermaid
%%{init: {'theme': 'dark'}}%%
block-beta
    columns 1
    block:critical["CRITICAL (90-100)"]
        c["Immediate Action Required"]
    end
    block:high["HIGH (70-89)"]
        h["Investigate Immediately"]
    end
    block:medium["MEDIUM (50-69)"]
        m["Monitor Closely"]
    end
    block:low["LOW (30-49)"]
        l["Be Aware"]
    end
    block:info["INFO (0-29)"]
        i["Notable Only"]
    end

    style critical fill:#dc2626,color:#fff
    style high fill:#ea580c,color:#fff
    style medium fill:#ca8a04,color:#fff
    style low fill:#2563eb,color:#fff
    style info fill:#6b7280,color:#fff
```

### Quick Response Flowchart

```mermaid
flowchart TD
    A[Alert Received] --> B{Check Severity}

    B -->|CRITICAL| C[Immediate Action]
    B -->|HIGH| D[Review Details]
    B -->|MEDIUM| E[Monitor Situation]
    B -->|LOW/INFO| F[Note Detection]

    C --> C1[Leave area if safe]
    C --> C2[Enable airplane mode]
    C --> C3[Contact legal support]
    C --> C4[See specific guide]

    D --> D1[Verify detection]
    D1 --> D2{Confirmed?}
    D2 -->|Yes| D3[Take protective action]
    D2 -->|No| D4[Log as potential FP]

    E --> E1[Document detection]
    E1 --> E2[Watch for patterns]
    E2 --> E3{Recurring?}
    E3 -->|Yes| D
    E3 -->|No| F

    F --> F1[Continue normal activity]
    F1 --> F2[Review later if needed]

    style A fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style B fill:#16213e,stroke:#e94560,color:#fff
    style C fill:#dc2626,stroke:#fff,color:#fff
    style D fill:#ea580c,stroke:#fff,color:#fff
    style E fill:#ca8a04,stroke:#fff,color:#000
    style F fill:#2563eb,stroke:#fff,color:#fff
```

### Privacy Architecture

```mermaid
flowchart LR
    subgraph Device["YOUR DEVICE"]
        direction TB
        Scanner[Sensor Scanners]
        Process[Detection Processing]
        LLM[Local LLM]
        DB[(Encrypted<br/>SQLCipher DB)]
        UI[User Interface]

        Scanner --> Process
        Process --> LLM
        LLM --> DB
        DB --> UI
    end

    Cloud[Cloud Services]

    Device x--x|NO CONNECTION| Cloud

    style Device fill:#0f3460,stroke:#00ff88,color:#fff
    style Cloud fill:#dc2626,stroke:#fff,color:#fff
    style Scanner fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style Process fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style LLM fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style DB fill:#16213e,stroke:#e94560,color:#fff
    style UI fill:#1a1a2e,stroke:#00d4ff,color:#fff
```

**Privacy Guarantees:**
- All processing happens ON-DEVICE
- NO cloud transmission of any data
- Local LLM only (no OpenAI/Google/etc)
- Data NEVER leaves your phone
- Detection database encrypted with SQLCipher; its passphrase is wrapped by an AES-256-GCM key in the Android Keystore

### Device Type Categories

```mermaid
flowchart TD
    subgraph Types["Device Categories Detected"]
        direction TB

        subgraph Surveillance["Surveillance Systems"]
            ALPR[ALPR Cameras]
            CCTV[CCTV/PTZ Cameras]
            Hidden[Hidden Cameras]
        end

        subgraph LawEnforcement["Law Enforcement"]
            IMSI[IMSI Catchers]
            Forensics[Forensic Tools]
            Body[Body Cameras]
        end

        subgraph Trackers["Consumer Trackers"]
            AirTag[Apple AirTag]
            Tile[Tile Tracker]
            SmartTag[Samsung SmartTag]
        end

        subgraph Network["Network Attacks"]
            Pineapple[WiFi Pineapple]
            RogueAP[Rogue APs]
            EvilTwin[Evil Twin]
        end

        subgraph Hacking["Hacking Tools"]
            Flipper[Flipper Zero]
            HackRF[HackRF/SDR]
            Proxmark[Proxmark]
        end

        subgraph SmartHome["Smart Home"]
            Ring[Ring Doorbell]
            Nest[Nest Camera]
            Wyze[Wyze Camera]
        end

        subgraph RFDevices["RF Devices"]
            Jammer[RF Jammers]
            Drone[Drones/UAV]
            Bug[Hidden Bugs]
        end
    end

    style Types fill:#0f3460,stroke:#00d4ff,color:#fff
    style Surveillance fill:#1a1a2e,stroke:#e94560,color:#fff
    style LawEnforcement fill:#1a1a2e,stroke:#e94560,color:#fff
    style Trackers fill:#1a1a2e,stroke:#ca8a04,color:#fff
    style Network fill:#1a1a2e,stroke:#dc2626,color:#fff
    style Hacking fill:#1a1a2e,stroke:#dc2626,color:#fff
    style SmartHome fill:#1a1a2e,stroke:#6b7280,color:#fff
    style RFDevices fill:#1a1a2e,stroke:#ea580c,color:#fff
```

### Documentation Map

```mermaid
flowchart TB
    README["README.md<br/>(This File)"]

    README --> BLE["BLE_TRACKER_DETECTION.md<br/>BLUETOOTH_LE Protocol"]
    README --> WiFi["WIFI_SURVEILLANCE_DETECTION.md<br/>WIFI Protocol"]
    README --> Cell["CELLULAR_IMSI_DETECTION.md<br/>CELLULAR Protocol"]
    README --> GNSS["GNSS_SPOOFING_DETECTION.md<br/>GNSS Protocol"]
    README --> Ultra["ULTRASONIC_TRACKING_DETECTION.md<br/>AUDIO Protocol"]
    README --> Sat["SATELLITE_NTN_DETECTION.md<br/>SATELLITE Protocol"]
    README --> RF["RF_SURVEILLANCE_DETECTION.md<br/>RF Protocol"]
    README --> Flipper["FLIPPER_HACKING_TOOL_DETECTION.md<br/>BLUETOOTH_LE + WIFI"]
    README --> Threat["THREAT_SCORING_FRAMEWORK.md<br/>Scoring System"]
    README --> SatMon["../SATELLITE_MONITORING.md<br/>Satellite Module"]

    BLE --> |Trackers| Track[AirTag, Tile, SmartTag]
    WiFi --> |Cameras| Cam[Flock Safety, Hidden Cams]
    Cell --> |IMSI| IMSI2[StingRay, Hailstorm]

    style README fill:#00ff88,stroke:#fff,color:#000
    style BLE fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style WiFi fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style Cell fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style GNSS fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style Ultra fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style Sat fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style RF fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style Flipper fill:#1a1a2e,stroke:#e94560,color:#fff
    style Threat fill:#16213e,stroke:#ca8a04,color:#fff
    style SatMon fill:#16213e,stroke:#ca8a04,color:#fff
```

### Support Resource Flowchart

```mermaid
flowchart TD
    Start[What type of help<br/>do you need?] --> Q1{Immediate<br/>Danger?}

    Q1 -->|Yes| Emergency["CALL 911<br/>Emergency Services"]
    Q1 -->|No| Q2{Stalking or<br/>Domestic Violence?}

    Q2 -->|Yes| DV["National DV Hotline<br/>1-800-799-7233<br/>thehotline.org"]
    Q2 -->|No| Q3{Privacy Rights<br/>Violation?}

    Q3 -->|Yes| Legal["EFF: eff.org<br/>ACLU: aclu.org<br/>Access Now: accessnow.org"]
    Q3 -->|No| Q4{Technical Help<br/>with App?}

    Q4 -->|Yes| Tech["GitHub Issues<br/>github.com/flockyou/issues"]
    Q4 -->|No| Q5{Want to Learn<br/>More?}

    Q5 -->|Yes| Learn["EFF Surveillance Self-Defense<br/>ssd.eff.org"]
    Q5 -->|No| End[Review Documentation]

    style Start fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style Emergency fill:#dc2626,stroke:#fff,color:#fff
    style DV fill:#ea580c,stroke:#fff,color:#fff
    style Legal fill:#2563eb,stroke:#fff,color:#fff
    style Tech fill:#16213e,stroke:#00ff88,color:#fff
    style Learn fill:#16213e,stroke:#ca8a04,color:#fff
    style End fill:#0f3460,stroke:#6b7280,color:#fff
```

---

## 1. Flock-You Detection System Overview

### Mission Statement

Flock-You is an open-source surveillance detection application that empowers individuals to identify and understand surveillance devices in their environment. By detecting police surveillance technology, hidden trackers, IMSI catchers, and other monitoring devices, Flock-You helps people make informed decisions about their privacy and safety.

**"Watch the Watchers"** - Know when surveillance equipment is nearby so you can protect your privacy, document police presence, or simply understand the surveillance landscape around you.

### What the App Detects

Flock-You provides comprehensive detection across seven protocols, grouped here into eight categories:

- **Cellular Surveillance**: IMSI catchers (StingRay/Hailstorm), cell site simulators, encryption downgrades
- **GNSS/GPS Attacks**: GPS spoofing, jamming, signal manipulation
- **Bluetooth Trackers**: AirTags, Tile, SmartTags, unknown trackers following you
- **WiFi Surveillance**: Flock Safety ALPR cameras, rogue access points, hidden cameras, evil twin attacks
- **Ultrasonic Tracking**: Cross-device tracking beacons (SilverPush, Alphonso)
- **Satellite Anomalies**: Suspicious NTN connections, forced satellite handoffs
- **RF Surveillance**: Jammers, drones, hidden transmitters
- **Hacking Tools**: Flipper Zero, WiFi Pineapple, Hak5 devices

### Privacy-First Design Principles

1. **No Cloud Processing**: All detection algorithms run entirely on-device
2. **No Data Exfiltration**: Detection data never leaves your device
3. **Local Storage Only**: All data stored in encrypted local database (SQLCipher; passphrase protected by an Android Keystore AES-256-GCM key)
4. **No Telemetry**: Zero analytics, crash reporting, or usage tracking
5. **Open Source**: Full code transparency for audit and verification

### On-Device Processing Commitment

Every detection, analysis, and threat assessment happens locally:

- **Pattern Matching**: On-device regex and signature matching
- **Threat Scoring**: Local calculation; each detector sets score and level (see [Scoring System](#scoring-system))
- **LLM Analysis**: Optional local LLM integration (no cloud AI)
- **Data Retention**: User-controlled, locally encrypted

---

## 2. Detection Categories

Quick reference table for all detection categories:

| Category | Threats Detected | Protocol | Documentation |
|----------|------------------|----------|---------------|
| **Cellular** | IMSI catchers, cell anomalies, encryption downgrades | CELLULAR | [CELLULAR_IMSI_DETECTION.md](CELLULAR_IMSI_DETECTION.md) |
| **GNSS** | GPS spoofing, jamming, signal manipulation | GNSS | [GNSS_SPOOFING_DETECTION.md](GNSS_SPOOFING_DETECTION.md) |
| **BLE** | AirTags, Tile, SmartTags, unknown trackers | BLUETOOTH_LE | [BLE_TRACKER_DETECTION.md](BLE_TRACKER_DETECTION.md) |
| **WiFi** | ALPR cameras, rogue APs, hidden cameras, evil twins | WIFI | [WIFI_SURVEILLANCE_DETECTION.md](WIFI_SURVEILLANCE_DETECTION.md) |
| **Ultrasonic** | Cross-device tracking beacons | AUDIO | [ULTRASONIC_TRACKING_DETECTION.md](ULTRASONIC_TRACKING_DETECTION.md) |
| **Satellite** | NTN anomalies, forced handoffs | SATELLITE | [SATELLITE_NTN_DETECTION.md](SATELLITE_NTN_DETECTION.md) |
| **RF** | Jammers, drones, hidden transmitters | RF | [RF_SURVEILLANCE_DETECTION.md](RF_SURVEILLANCE_DETECTION.md) |
| **Hacking Tools** | Flipper Zero, WiFi Pineapple, Hak5 devices | BLUETOOTH_LE/WIFI | [FLIPPER_HACKING_TOOL_DETECTION.md](FLIPPER_HACKING_TOOL_DETECTION.md) |

---

## 3. Threat Level Reference

Flock-You uses a five-tier threat severity system based on enterprise-grade threat scoring:

### CRITICAL (Score 90-100)

**What it means:** Confirmed active threat requiring immediate attention.

**Example threats:**
- Active IMSI catcher with encryption downgrade detected
- Confirmed GPS spoofing attack in progress
- Forensic device (Cellebrite/GrayKey) nearby attempting extraction
- Unknown tracker following you for extended period

**Recommended action:** Take immediate protective measures. Consider leaving the area, disabling radios, or contacting legal support.

### HIGH (Score 70-89)

**What it means:** High probability threat that should be investigated immediately.

**Example threats:**
- Encryption downgrade to 2G detected (strong IMSI catcher indicator)
- Tracker detected at multiple locations you visited
- Evil twin WiFi attack detected
- Flipper Zero BLE spam attack in progress

**Recommended action:** Investigate the source. Document the detection. Consider countermeasures.

### MEDIUM (Score 50-69)

**What it means:** Moderate concern that warrants monitoring.

**Example threats:**
- Suspicious cell parameters but not conclusive
- New unknown tracker nearby
- Flock Safety ALPR camera detected
- Drone detected in vicinity

**Recommended action:** Monitor the situation. Log detections. Be aware of your surroundings.

### LOW (Score 30-49)

**What it means:** Possible concern worth logging and watching.

**Example threats:**
- Single cell tower change while stationary
- Brief ultrasonic detection
- Unknown cell tower (could be new legitimate tower)
- Weak signal from potential surveillance device

**Recommended action:** Note the detection. No immediate action required but maintain awareness.

### INFO (Score 0-29)

**What it means:** Notable but not threatening. Informational only.

**Example threats:**
- Known consumer smart home device (Ring doorbell, Nest camera)
- Normal network handoff
- Retail Bluetooth beacon
- Traffic infrastructure (speed camera, toll reader)

**Recommended action:** No action required. Information logged for completeness.

---

## 4. Detection Protocols

Flock-You monitors seven distinct detection protocols:

### BLUETOOTH_LE
- **Display Name:** Bluetooth LE
- **Icon:** Signal bars
- **Detects:** Trackers (AirTag, Tile, SmartTag), Flipper Zero, body cameras, police radios, Raven gunshot detectors
- **Detection Methods:** BLE name patterns, service UUIDs, manufacturer data

### WIFI
- **Display Name:** WiFi
- **Icon:** Antenna
- **Detects:** Flock Safety ALPR, hidden cameras, rogue APs, surveillance vans, drones
- **Detection Methods:** SSID patterns, MAC OUI prefixes, signal analysis

### CELLULAR
- **Display Name:** Cellular
- **Icon:** Phone
- **Detects:** IMSI catchers (StingRay/Hailstorm), cell site simulators, encryption downgrades
- **Detection Methods:** Network parameter analysis, cell tower tracking, encryption monitoring

### GNSS
- **Display Name:** GNSS/GPS
- **Icon:** Satellite
- **Detects:** GPS spoofing, jamming, signal manipulation, constellation anomalies
- **Detection Methods:** Signal strength analysis, geometry validation, timing verification

### AUDIO
- **Display Name:** Audio/Ultrasonic
- **Icon:** Speaker
- **Detects:** Cross-device tracking beacons (SilverPush, Alphonso), retail beacons
- **Detection Methods:** Frequency spectrum analysis (17.5-22 kHz), pattern matching

### RF
- **Display Name:** RF Analysis
- **Icon:** Radio
- **Detects:** RF jammers, drones, hidden transmitters, spectrum anomalies
- **Detection Methods:** Signal analysis, pattern recognition, interference detection

### SATELLITE
- **Display Name:** Satellite
- **Icon:** Satellite dish
- **Detects:** Suspicious NTN connections, forced satellite handoffs, timing anomalies
- **Detection Methods:** Connection monitoring, timing analysis, network parameter validation

---

## 5. Quick Start Guide

### Understanding Notifications

When Flock-You detects a surveillance device, you receive a notification containing:

1. **Device Type**: What was detected (e.g., "Flock Safety ALPR", "Cell Site Simulator")
2. **Threat Level**: Color-coded severity (Red=Critical, Orange=High, Yellow=Medium, etc.)
3. **Threat Score**: Numeric score (0-100) indicating confidence and severity
4. **Signal Strength**: Estimated proximity based on signal (RSSI)
5. **Detection Method**: How the device was identified

### What to Do When You Get an Alert

**CRITICAL/HIGH Alerts:**
1. Stay calm but alert
2. Note your location and time
3. Consider your options:
   - Leave the area if safe to do so
   - Enable airplane mode if concerned about tracking
   - Document the detection (screenshots)
4. Contact support resources if needed (see Section 10)

**MEDIUM Alerts:**
1. Note the detection
2. Monitor for pattern (same device appearing multiple times)
3. Check if it matches your expected environment
4. No immediate action required

**LOW/INFO Alerts:**
1. Review when convenient
2. These are often expected devices (neighbor's Ring doorbell, etc.)
3. Useful for understanding your surveillance environment

### When to Take Action vs. Ignore

**Take Action When:**
- Same tracker appears at multiple unrelated locations
- Encryption downgrade occurs (2G forced)
- Multiple high-severity alerts in quick succession
- You are in a sensitive situation (protest, meeting, border crossing)
- GPS spoofing detected while navigating

**Safe to Ignore When:**
- Single INFO-level detection of known consumer device
- Expected infrastructure (traffic cameras at intersections)
- Brief, non-repeating LOW-level detections
- Detections near known locations (police station, courthouse)

---

## 6. Architecture Overview

### Detection Handler Pattern

Flock-You uses a modular handler architecture where each detection protocol has a dedicated handler class in `detection/handler/`. The BLE, WiFi, cellular and satellite classes are called by the scanning service and do detection work. The GNSS, ultrasonic and RF handler classes are not on the live path (nothing in production calls their analysis): those detections are produced by the monitors `monitoring/GnssSatelliteMonitor.kt`, `service/UltrasonicDetector.kt` and `service/RfSignalAnalyzer.kt`.

```
BleDetectionHandler        (BLUETOOTH_LE)
WifiDetectionHandler       (WIFI)
CellularDetectionHandler   (CELLULAR)
GnssDetectionHandler       (GNSS)       - not on the live path
UltrasonicDetectionHandler (AUDIO)      - not on the live path
RfDetectionHandler         (RF)         - not on the live path
SatelliteDetectionHandler  (SATELLITE)
```

For lookup by protocol or device type, each protocol also has a registry adapter that implements the common `DetectionHandler<T : DetectionContext>` interface (`RegistryHandlerAdapters.kt`):

```
DetectionHandler<T : DetectionContext>
    |
    +-- BaseDetectionHandler<T>
            |
            +-- BleRegistryHandler (BLUETOOTH_LE)
            +-- WifiRegistryHandler (WIFI)
            +-- CellularRegistryHandler (CELLULAR)
            +-- GnssRegistryHandler (GNSS)
            +-- UltrasonicRegistryHandler (AUDIO)
            +-- RfRegistryHandler (RF)
            +-- SatelliteRegistryHandler (SATELLITE)
```

The `DetectionHandler<T>` interface declares:
- `analyze(context: T)`: Process detection context and return results
- `getDeviceProfile(deviceType)`: Retrieve device metadata
- `generatePrompt(detection)`: Create prompts for LLM analysis
- `matchesPattern(scanResult)`: Pattern matching for initial detection
- `getThresholds()`: Current detection thresholds

### Handler Architecture Diagram

```mermaid
classDiagram
    class DetectionHandler~T~ {
        <<interface>>
        +analyze(context: T) DetectionResult?
        +getDeviceProfile(deviceType) DeviceTypeProfile?
        +generatePrompt(detection) String
        +matchesPattern(scanResult) PatternMatch?
        +getThresholds() DetectionThresholds
    }

    class BaseDetectionHandler~T~ {
        <<abstract>>
    }

    class BleRegistryHandler {
        +protocol: BLUETOOTH_LE
    }

    class WifiRegistryHandler {
        +protocol: WIFI
    }

    class CellularRegistryHandler {
        +protocol: CELLULAR
    }

    class GnssRegistryHandler {
        +protocol: GNSS
    }

    class UltrasonicRegistryHandler {
        +protocol: AUDIO
    }

    class RfRegistryHandler {
        +protocol: RF
    }

    class SatelliteRegistryHandler {
        +protocol: SATELLITE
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

### Registry Coordination

The `DetectionRegistry` is a lookup service over the registry adapters (scan results do not flow through it):

- **Protocol-based lookup**: `getHandler(DetectionProtocol.BLUETOOTH_LE)`
- **Device type lookup**: `getHandlerForDeviceType(DeviceType.AIRTAG)`, `getProfile(DeviceType.AIRTAG)` (used by the AI analysis code for device profiles)
- **Threat statistics**: `getThreatStatistics()` counts detections per level. The registry's `calculateAggregateThreat()` was removed (nothing called it); `ThreatScoring.calculateAggregateThreat()` remains and has no production caller

### LLM Integration

Optional local LLM integration for enhanced analysis:

- **Prompt Generation**: Handlers generate structured prompts with detection context
- **Local Processing**: LLM runs on-device (no cloud)
- **Confidence Enhancement**: AI analysis can boost or reduce threat confidence
- **False Positive Scoring**: Analysis assigns a false-positive score (`fpScore`, 0.0-1.0) to a detection
- **Human-Readable Explanations**: LLM provides natural language threat descriptions

### Scoring System

The scoring framework (`detection/ThreatScoring.kt`) defines this formula:

```
threat_score = base_likelihood * impact_factor * confidence
```

Where:
- **base_likelihood** (0-100): Probability this is a real threat
- **impact_factor** (0.5-2.0): Potential harm if threat is real
- **confidence** (0.1-1.0): Detection quality adjustments, starting from 0.5

**This formula is not how stored scores are computed.** `ThreatScoring.calculateThreat`, which implements it, has no production caller. Each protocol sets its own score and level (a per-pattern constant for BLE / WiFi signature matches, the IMSI-catcher score for cellular, the confidence mapped to 95 / 75 / 50 / 25 for GNSS, the anomaly type's base score with the monitor's confidence as level for WiFi, RF and ultrasonic anomalies, a severity base plus context bonuses for satellite). A detection's threat level is authoritative: its stored score is kept inside the score band of its level (`ThreatScoring.reconcile`). Impact factors are used by the alert policy (loud or quiet alert) and the score breakdown in the UI. See [THREAT_SCORING_FRAMEWORK.md](THREAT_SCORING_FRAMEWORK.md) for which parts of the framework the live pipeline uses.

Confidence adjustments include:
- `+0.3` for cross-protocol correlation
- `+0.2` for multiple confirming indicators
- `+0.2` for persistent detection over time
- `-0.3` for single weak indicator
- `-0.5` for known false positive pattern
- `-0.2` for common consumer device

### Scoring Flow Diagram

The diagram shows the formula of `ThreatScoring.calculateThreat` (no production caller), not the path of a stored score.

```mermaid
flowchart LR
    subgraph Input["Input Factors"]
        BL[Base Likelihood<br/>0-100]
        IF[Impact Factor<br/>0.5-2.0]
        BC[Base Confidence<br/>0.5]
    end

    subgraph Adjustments["Confidence Adjustments"]
        Plus["+0.3 Cross-protocol<br/>+0.2 Multiple indicators<br/>+0.2 Persistent detection"]
        Minus["-0.3 Single weak indicator<br/>-0.5 Known false positive<br/>-0.2 Consumer device"]
    end

    subgraph Calculation["Score Calculation"]
        Formula["threat_score =<br/>likelihood * impact * confidence"]
    end

    subgraph Output["Final Score"]
        Score["0-100<br/>Threat Score"]
    end

    BL --> Formula
    IF --> Formula
    BC --> Plus
    BC --> Minus
    Plus --> Formula
    Minus --> Formula
    Formula --> Score

    style Input fill:#1a1a2e,stroke:#00d4ff,color:#fff
    style Adjustments fill:#16213e,stroke:#ca8a04,color:#fff
    style Calculation fill:#0f3460,stroke:#e94560,color:#fff
    style Output fill:#00ff88,stroke:#fff,color:#000
```

---

## 7. Device Types Detected

Device types by category. The complete list is the `DeviceType` enum in `data/model/Detection.kt`.

### Surveillance Cameras and ALPR

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `FLOCK_SAFETY_CAMERA` | Flock Safety ALPR | License plate reader camera with vehicle fingerprinting |
| `LICENSE_PLATE_READER` | License Plate Reader | Generic ALPR system |
| `HIDDEN_CAMERA` | Hidden Camera | Covert WiFi-enabled camera |
| `SMART_GLASSES` | Camera Smart Glasses | Wearable camera glasses |
| `CCTV_CAMERA` | CCTV Camera | Standard surveillance camera |
| `PTZ_CAMERA` | PTZ Camera | Pan-tilt-zoom surveillance camera |
| `THERMAL_CAMERA` | Thermal Camera | Infrared/thermal imaging camera |
| `NIGHT_VISION` | Night Vision Device | Night vision surveillance equipment |

### Law Enforcement Technology

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `STINGRAY_IMSI` | Cell Site Simulator | IMSI catcher for phone interception |
| `CELLEBRITE_FORENSICS` | Cellebrite Forensics | Mobile phone data extraction device |
| `GRAYKEY_DEVICE` | GrayKey Forensics | iPhone/Android password bypass tool |
| `BODY_CAMERA` | Body Camera | Police body-worn camera |
| `POLICE_VEHICLE` | Police/Emergency Vehicle | Law enforcement vehicle |
| `POLICE_RADIO` | Police Radio System | Public safety radio equipment |

### Trackers and Tracking Devices

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `AIRTAG` | Apple AirTag | Apple's Bluetooth tracker |
| `TILE_TRACKER` | Tile Tracker | Tile brand Bluetooth tracker |
| `SAMSUNG_SMARTTAG` | Samsung SmartTag | Samsung Galaxy SmartTag tracker |
| `GENERIC_BLE_TRACKER` | BLE Tracker | Unknown Bluetooth tracker |
| `TRACKING_DEVICE` | Tracking Device | Generic GPS/cellular tracker |
| `SURVEILLANCE_VAN` | Surveillance Van | Mobile hotspot matching surveillance patterns |
| `VEHICLE_TPMS` | Vehicle Tyre Sensor (TPMS) | Tyre pressure sensor of a nearby vehicle (Flipper Zero sub-GHz) |

### Audio Surveillance

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `RAVEN_GUNSHOT_DETECTOR` | Raven Gunshot Detector | Audio surveillance for gunshots |
| `SHOTSPOTTER` | ShotSpotter Sensor | Acoustic gunshot detection system |
| `ULTRASONIC_BEACON` | Ultrasonic Beacon | Cross-device audio tracking beacon |

### Network Attack Devices

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `WIFI_PINEAPPLE` | WiFi Pineapple | Hak5 wireless penetration testing device |
| `ROGUE_AP` | Rogue Access Point | Malicious WiFi access point |
| `MAN_IN_MIDDLE` | MITM Device | Man-in-the-middle attack device |
| `PACKET_SNIFFER` | Packet Sniffer | Network traffic capture device |

### Hacking Tools

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `FLIPPER_ZERO` | Flipper Zero | Multi-tool hacking device |
| `FLIPPER_ZERO_SPAM` | Flipper Zero (BLE Spam) | Flipper Zero in BLE spam attack mode |
| `HACKRF_SDR` | HackRF/SDR Device | Software-defined radio device |
| `PROXMARK` | Proxmark RFID Tool | RFID cloning and analysis tool |
| `USB_RUBBER_DUCKY` | USB Rubber Ducky | Keystroke injection device |
| `LAN_TURTLE` | LAN Turtle | Covert network access device |
| `BASH_BUNNY` | Bash Bunny | Multi-function attack platform |
| `KEYCROC` | Key Croc | Keylogger with WiFi |
| `SHARK_JACK` | Shark Jack | Portable network attack tool |
| `SCREEN_CRAB` | Screen Crab | HDMI man-in-the-middle device |
| `GENERIC_HACKING_TOOL` | Hacking Tool | Other security testing/hacking tool |

### RF and Signal Devices

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `RF_JAMMER` | RF Jammer | Radio frequency jamming device |
| `DRONE` | Drone/UAV | Unmanned aerial vehicle |
| `GNSS_SPOOFER` | GNSS Spoofer | GPS spoofing transmitter |
| `GNSS_JAMMER` | GNSS Jammer | GPS signal jammer |
| `HIDDEN_TRANSMITTER` | Hidden Transmitter | Covert RF bug |

### Smart Home and IoT

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `RING_DOORBELL` | Ring Doorbell | Amazon Ring smart doorbell |
| `NEST_CAMERA` | Nest/Google Camera | Google Nest security camera |
| `AMAZON_SIDEWALK` | Amazon Sidewalk Device | Amazon mesh network device |
| `WYZE_CAMERA` | Wyze Camera | Wyze smart camera |
| `ARLO_CAMERA` | Arlo Camera | Arlo security camera |
| `EUFY_CAMERA` | Eufy Camera | Eufy security camera |
| `BLINK_CAMERA` | Blink Camera | Amazon Blink camera |
| `SIMPLISAFE_DEVICE` | SimpliSafe Device | SimpliSafe security system |
| `ADT_DEVICE` | ADT Security Device | ADT security system |
| `VIVINT_DEVICE` | Vivint Smart Home | Vivint security system |

### Traffic and Infrastructure

| Device Type | Display Name | Description |
|-------------|--------------|-------------|
| `SPEED_CAMERA` | Speed Camera | Traffic speed enforcement camera |
| `RED_LIGHT_CAMERA` | Red Light Camera | Intersection enforcement camera |
| `TOLL_READER` | Toll/E-ZPass Reader | Electronic toll collection |
| `TRAFFIC_SENSOR` | Traffic Sensor | Road traffic monitoring sensor |

---

## 8. Detection Methods

Main detection methods by protocol. The complete list is the `DetectionMethod` enum in `data/model/Detection.kt`.

### WiFi Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `SSID_PATTERN` | SSID Match | Device identified by WiFi network name pattern |
| `MAC_PREFIX` | MAC Address | Device identified by manufacturer OUI prefix |
| `WIFI_EVIL_TWIN` | Evil Twin AP | Same SSID broadcast from multiple different MAC addresses |
| `WIFI_DEAUTH_ATTACK` | Deauth Attack | Rapid WiFi disconnections indicating deauth flood |
| `WIFI_HIDDEN_CAMERA` | Hidden Camera | WiFi network matching hidden camera patterns |
| `WIFI_ROGUE_AP` | Rogue AP | Suspicious or unauthorized access point |
| `WIFI_KARMA_ATTACK` | Karma Attack | AP responding to all probe requests |
| `WIFI_SIGNAL_ANOMALY` | WiFi Signal Anomaly | Unusual WiFi signal behavior |
| `WIFI_FOLLOWING` | Following Network | Network appearing at multiple locations you visit |
| `WIFI_SURVEILLANCE_VAN` | Surveillance Van | Mobile hotspot matching surveillance patterns |
| `WIFI_CHANNEL_RESERVATION_FLOOD` | Long Channel Reservations | Many RTS/CTS frames each reserving a WiFi channel for close to the maximum time (raw frames) |
| `WIFI_PROBE_REQUEST_MATCH` | Device Looking for Surveillance Network | A nearby client asked by name for a network that matches a surveillance signature (raw frames) |
| `WIFI_NETWORK_MITM` | Network Interception | Several independent changes on the joined network that match traffic interception |
| `WIFI_GATEWAY_CHANGE` | Gateway Change | Default gateway address or hardware address changed on the joined network |
| `WIFI_DNS_TAMPERING` | DNS Change | DNS servers or encrypted-DNS state changed on the joined network |
| `WIFI_SECURITY_DOWNGRADE` | WiFi Security Downgrade | Joined network name reappeared with weaker or no encryption |
| `WIFI_LINK_STATE_ANOMALY` | Connectivity State Anomaly | Captive portal, validation loss or proxy appeared on an established connection |

### BLE Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `BLE_DEVICE_NAME` | BLE Name | Device identified by Bluetooth advertised name |
| `BLE_SERVICE_UUID` | BLE Service | Device identified by Bluetooth service UUIDs |
| `RAVEN_SERVICE_UUID` | Raven Services | Raven gunshot detector identified by specific BLE services |
| `AIRTAG_DETECTED` | AirTag Detected | Apple AirTag tracker detected via BLE |
| `TILE_DETECTED` | Tile Detected | Tile tracker detected via BLE |
| `SMARTTAG_DETECTED` | SmartTag Detected | Samsung SmartTag tracker detected via BLE |
| `UNKNOWN_TRACKER` | Unknown Tracker | Unknown BLE tracker following pattern |
| `TRACKER_FOLLOWING` | Tracker Following | Tracker device detected at multiple locations |

### Cellular Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `CELL_ENCRYPTION_DOWNGRADE` | Encryption Downgrade | Network forced from 4G/5G to 2G with weak encryption |
| `CELL_SUSPICIOUS_NETWORK` | Suspicious Network | Connected to test/invalid MCC-MNC identifier |
| `CELL_TOWER_CHANGE` | Unexpected Cell Change | Cell tower changed without user movement |
| `CELL_RAPID_SWITCHING` | Rapid Cell Switching | Phone switching towers abnormally fast |
| `CELL_SIGNAL_ANOMALY` | Signal Anomaly | Sudden unexplained signal strength change |
| `CELL_LAC_TAC_ANOMALY` | Location Area Anomaly | LAC/TAC changed unexpectedly |

The enum also has modem-reported methods (`CELL_MODEM_NULL_CIPHER`, `CELL_IDENTIFIER_DISCLOSURE`, `CELL_REGISTRATION_REJECT`, `CELL_BARRING_ANOMALY`, `CELL_NETWORK_SCAN_FINDING`, `CELL_FAKE_EMERGENCY_ALERT`) and Shannon modem methods (`SDM_*`); see [CELLULAR_IMSI_DETECTION.md](CELLULAR_IMSI_DETECTION.md).

### GNSS Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `GNSS_SPOOFING` | GNSS Spoofing | Fake satellite signals detected |
| `GNSS_JAMMING` | GNSS Jamming | Satellite signals being blocked or degraded |
| `GNSS_SIGNAL_ANOMALY` | GNSS Signal Anomaly | Unusual satellite signal characteristics |
| `GNSS_GEOMETRY_ANOMALY` | GNSS Geometry Anomaly | Impossible satellite positions detected |
| `GNSS_CLOCK_ANOMALY` | GNSS Clock Anomaly | Satellite timing discontinuity detected |
| `GNSS_SIGNAL_LOSS` | GNSS Signal Loss | Sudden loss of satellite signals |
| `GNSS_MULTIPATH` | GNSS Multipath | Severe signal reflection interference |
| `GNSS_CONSTELLATION_ANOMALY` | Constellation Anomaly | Unexpected satellite constellation behavior |

### Ultrasonic Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `ULTRASONIC_TRACKING_BEACON` | Tracking Beacon | Ultrasonic beacon for cross-device tracking |
| `ULTRASONIC_AD_BEACON` | Ad Beacon | Advertising/TV tracking ultrasonic signal |
| `ULTRASONIC_RETAIL_BEACON` | Retail Beacon | Retail location tracking ultrasonic |
| `ULTRASONIC_CROSS_DEVICE` | Cross-Device Tracking | Signal linking multiple devices |
| `ULTRASONIC_CONTINUOUS` | Continuous Ultrasonic | Persistent ultrasonic transmission |
| `ULTRASONIC_UNKNOWN` | Unknown Ultrasonic | Unidentified ultrasonic source |

### Satellite Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `SAT_UNEXPECTED_CONNECTION` | Unexpected Satellite | Satellite connection when terrestrial available |
| `SAT_FORCED_HANDOFF` | Forced Satellite Handoff | Rapid or suspicious handoff to satellite |
| `SAT_SUSPICIOUS_NTN` | Suspicious NTN | Unusual NTN parameters suggesting spoofing |
| `SAT_TIMING_ANOMALY` | Satellite Timing Anomaly | NTN timing doesn't match claimed orbit |
| `SAT_DOWNGRADE` | Downgrade to Satellite | Forced from better tech to satellite |

### RF and Drone Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `RF_JAMMER` | RF Jammer | Sudden drop in all wireless signals indicating jamming |
| `RF_DRONE` | Drone Detected | Drone WiFi signal detected nearby |
| `DRONE_REMOTE_ID` | Drone Remote ID | Drone identified by its ASTM F3411 Remote ID broadcast (Bluetooth / WiFi) |
| `DRONE_INTERCEPT` | Drone Approaching | Remote ID drone on a closing course towards your position |
| `DRONE_CIRCLING` | Drone Circling | Remote ID drone orbiting your position |
| `DRONE_FOLLOWING` | Drone Following | Remote ID drone keeping station on you while you move |
| `RF_HIDDEN_TRANSMITTER` | Hidden Transmitter | Possible covert RF transmission detected |
| `RF_SPECTRUM_ANOMALY` | Spectrum Anomaly | Unusual RF spectrum activity |
| `RF_TPMS_FOLLOWING` | Vehicle Following (TPMS) | Same tyre pressure sensor ID seen at several places along your route |
| `RF_TPMS_SIGHTING` | Tyre Sensor Sighting | Tyre pressure sensor of a nearby vehicle received |

### Hacking Tool Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `FLIPPER_ZERO_DETECTED` | Flipper Zero | Flipper Zero multi-tool detected via BLE |
| `FLIPPER_BLE_SPAM` | Flipper BLE Spam | Flipper Zero BLE spam attack detected |
| `FLIPPER_FAST_PAIR_SPAM` | Fast Pair Spam | Android Fast Pair spam attack detected |
| `FLIPPER_APPLE_SPAM` | Apple BLE Spam | Apple device impersonation spam attack detected |
| `HACKING_TOOL_DETECTED` | Hacking Tool | Security testing/hacking tool detected |

---

## 9. Privacy Commitment

### No Cloud Processing

- All detection algorithms execute locally on your device
- Pattern matching databases stored locally
- Threat scoring calculations performed on-device
- No network calls to cloud services for analysis

### No Data Collection

- Zero telemetry or analytics
- No crash reporting to external services
- No usage statistics collected
- No advertising or tracking SDKs

### Local LLM Only

- Optional AI analysis uses on-device models only
- No data sent to OpenAI, Google, or other cloud AI
- LLM prompts and responses stay on device
- User controls whether LLM is enabled

### What Data Stays on Device

All the following data is stored locally and never transmitted:

| Data Type | Storage | Encryption |
|-----------|---------|------------|
| Detection history (including detection locations) | Room database | SQLCipher |
| Cell tower history (seen and trusted cells, cellular events) | Room database | SQLCipher |
| User preferences | Jetpack DataStore (preferences), app-private storage | Most sensitive fields only (duress PIN hash and salt, danger-zone coordinates): Android Keystore AES-GCM key |

**Database Encryption:** SQLCipher with a random 32-byte passphrase. The passphrase is stored encrypted with an AES-256-GCM key held in the Android Keystore.

---

## 10. Resources

### Support Contacts

If you are concerned about being tracked or surveilled, these organizations can help:

| Organization | Contact | Services |
|--------------|---------|----------|
| **National Domestic Violence Hotline** | 1-800-799-7233 | Confidential support for domestic violence survivors |
| **Electronic Frontier Foundation (EFF)** | eff.org | Digital privacy rights and resources |
| **American Civil Liberties Union (ACLU)** | aclu.org | Civil liberties legal support |
| **National Network to End Domestic Violence** | nnedv.org | Safety planning and technology resources |
| **NNEDV Safety Net** | techsafety.org | Technology safety resources |

### External Tools and Databases

| Tool | URL | Description |
|------|-----|-------------|
| **DeFlock** | [deflock.me](https://deflock.me) | Crowdsourced ALPR camera location database |
| **CellMapper** | [cellmapper.net](https://cellmapper.net) | Cell tower mapping and coverage data |
| **OpenCellID** | [opencellid.org](https://opencellid.org) | Open database of cell tower locations |
| **WiGLE** | [wigle.net](https://wigle.net) | Wireless network mapping database |
| **Shodan** | [shodan.io](https://shodan.io) | Internet-connected device search engine |

### Further Reading

#### Academic Papers and Research

- "Detecting and Localizing Cell-Spoofing Attacks in LTE Networks" - IEEE Security & Privacy
- "Who Tracks the Trackers? Analyzing Third-Party Tracking in Mobile Apps" - USENIX Security
- "GPS Spoofing Detection: A Survey" - Computers & Security Journal
- "Ultrasonic Cross-Device Tracking" - ACM CCS

#### News Coverage and Investigations

- The Verge: "How police use StingRay cell phone trackers"
- WIRED: "Inside the Secretive World of IMSI Catchers"
- EFF: "Surveillance Self-Defense Guide"
- Ars Technica: "Flock Safety's ALPR cameras and the surveillance state"

#### Advocacy Organizations

- EFF Surveillance Self-Defense: [ssd.eff.org](https://ssd.eff.org)
- ACLU Privacy & Technology: [aclu.org/issues/privacy-technology](https://aclu.org/issues/privacy-technology)
- Access Now: [accessnow.org](https://accessnow.org)
- Fight for the Future: [fightforthefuture.org](https://fightforthefuture.org)

---

## 11. Documentation Index

### Detection Category Documentation

| Document | Description |
|----------|-------------|
| [CELLULAR_IMSI_DETECTION.md](CELLULAR_IMSI_DETECTION.md) | IMSI catcher and cellular anomaly detection |
| [GNSS_SPOOFING_DETECTION.md](GNSS_SPOOFING_DETECTION.md) | GPS spoofing and jamming detection |
| [BLE_TRACKER_DETECTION.md](BLE_TRACKER_DETECTION.md) | AirTag, Tile, and BLE tracker detection |
| [WIFI_SURVEILLANCE_DETECTION.md](WIFI_SURVEILLANCE_DETECTION.md) | WiFi surveillance and rogue AP detection |
| [ULTRASONIC_TRACKING_DETECTION.md](ULTRASONIC_TRACKING_DETECTION.md) | Ultrasonic cross-device tracking detection |
| [SATELLITE_NTN_DETECTION.md](SATELLITE_NTN_DETECTION.md) | Satellite/NTN anomaly detection |
| [RF_SURVEILLANCE_DETECTION.md](RF_SURVEILLANCE_DETECTION.md) | RF surveillance and drone detection |
| [FLIPPER_HACKING_TOOL_DETECTION.md](FLIPPER_HACKING_TOOL_DETECTION.md) | Flipper Zero and hacking tool detection |

### Framework Documentation

| Document | Description |
|----------|-------------|
| [THREAT_SCORING_FRAMEWORK.md](THREAT_SCORING_FRAMEWORK.md) | Enterprise threat scoring system |
| [../SATELLITE_MONITORING.md](../SATELLITE_MONITORING.md) | Satellite connectivity monitoring module |

### Source Code Reference

| File | Location | Description |
|------|----------|-------------|
| Detection.kt | `data/model/` | Core detection data model and enums |
| DetectionRegistry.kt | `detection/` | Central handler lookup |
| DetectionHandler.kt | `detection/handler/` | Handler interface and base class |
| RegistryHandlerAdapters.kt | `detection/handler/` | `DetectionHandler<T>` adapters used by the registry |
| ThreatScoring.kt | `detection/` | Threat scoring implementation |
| ImpactFactors.kt | `detection/` | Impact factor per device type |
| DetectionConstants.kt, ThresholdMapping.kt | `detection/config/` | Threshold constants; mapping of settings sliders to detector thresholds |
| DetectionDeduplicator.kt | `detection/` | Detection deduplication |
| BleDetectionHandler.kt | `detection/handler/` | Bluetooth LE detection |
| WifiDetectionHandler.kt | `detection/handler/` | WiFi detection |
| CellularDetectionHandler.kt | `detection/handler/` | Cellular/IMSI detection |
| GnssDetectionHandler.kt | `detection/handler/` | GNSS/GPS handler (not on the live path; live detection is `monitoring/GnssSatelliteMonitor.kt`) |
| UltrasonicDetectionHandler.kt | `detection/handler/` | Ultrasonic handler (not on the live path; live detection is `service/UltrasonicDetector.kt`) |
| RfDetectionHandler.kt | `detection/handler/` | RF handler (not on the live path; live detection is `service/RfSignalAnalyzer.kt`) |
| SatelliteDetectionHandler.kt | `detection/handler/` | Satellite detection |

Paths are relative to `app/src/main/java/com/flockyou/`. Several handlers are split across more files in the same directory (for example `BleDetectionModels.kt`, `BleSpamDetection.kt`, `BleSpamAttribution.kt`, `BleTrackerAnalysis.kt`, `BleSignatureChecks.kt` for BLE).

---

## 12. Contributing

### How to Report Issues

1. **Security Vulnerabilities**: Email security@flockyou.app (do not open public issues)
2. **Bugs**: Open an issue on GitHub with:
   - Device model and Android version
   - Steps to reproduce
   - Expected vs. actual behavior
   - Relevant logs (Settings > Advanced > Error Log)
3. **False Positives**: Open an issue with:
   - Detection details (device type, method, signal strength)
   - Why you believe it's a false positive
   - Location type (urban, rural, home, etc.)

### How to Suggest Improvements

1. **New Device Signatures**: Open an issue or PR with:
   - Device name and manufacturer
   - Detection patterns (SSID, MAC OUI, BLE UUID)
   - Source documentation or research
   - Recommended threat level
2. **Feature Requests**: Open a GitHub discussion with:
   - Use case description
   - Proposed implementation (if any)
   - Privacy implications

### Code Contribution Guidelines

1. **Fork and Branch**: Fork the repo, create a feature branch
2. **Code Style**: Follow existing Kotlin conventions
3. **Tests**: Add tests for new detection patterns
4. **Documentation**: Update relevant docs (including this index)
5. **Privacy Review**: Ensure no data leaves the device
6. **Pull Request**: Open PR with clear description

### Commit Message Format

```
feat(scan): add support for new device type
fix(ble): correct AirTag detection false positives
docs(detection): update threat scoring documentation
```

---

## 13. Changelog

### Version 1.0.0 (January 2026)

**Initial Release**

- 7 detection protocols (BLE, WiFi, Cellular, GNSS, Audio, RF, Satellite)
- 75+ detection patterns for surveillance devices
- Enterprise-grade threat scoring system
- Local LLM integration support
- Encrypted local database (SQLCipher)
- Material 3 dark tactical theme

### Detection Updates

| Version | Date | Changes |
|---------|------|---------|
| 1.0.0 | Jan 2026 | Initial 75+ pattern database |
| 0.9.0 | Dec 2025 | Added Flipper Zero BLE spam detection |
| 0.8.0 | Nov 2025 | Added satellite/NTN monitoring |
| 0.7.0 | Oct 2025 | Added ultrasonic beacon detection |
| 0.6.0 | Sep 2025 | Added GNSS spoofing detection |
| 0.5.0 | Aug 2025 | Added cellular IMSI catcher detection |
| 0.4.0 | Jul 2025 | Added rogue WiFi detection |
| 0.3.0 | Jun 2025 | Added Raven gunshot detector patterns |
| 0.2.0 | May 2025 | Added tracker (AirTag/Tile) detection |
| 0.1.0 | Apr 2025 | Initial WiFi/BLE surveillance detection |

---

## Quick Navigation

- [Visual Overview](#visual-overview)
- [Overview](#1-flock-you-detection-system-overview)
- [Detection Categories](#2-detection-categories)
- [Threat Levels](#3-threat-level-reference)
- [Protocols](#4-detection-protocols)
- [Quick Start](#5-quick-start-guide)
- [Architecture](#6-architecture-overview)
- [Device Types](#7-device-types-detected)
- [Detection Methods](#8-detection-methods)
- [Privacy](#9-privacy-commitment)
- [Resources](#10-resources)
- [Documentation Index](#11-documentation-index)
- [Contributing](#12-contributing)
- [Changelog](#13-changelog)

---

<p align="center">
  <b>Flock-You: Watch the Watchers</b>
  <br/>
  <i>Privacy-first surveillance detection for Android</i>
</p>
