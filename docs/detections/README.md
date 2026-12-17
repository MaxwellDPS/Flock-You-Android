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
        Handlers[Detection Handlers and Monitors]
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

    Handlers --> Scoring
    Scoring --> Alert
    Scoring -.-> |optional| LLM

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
                2G Downgrade
                Rapid Switching
        GNSS
            Spoofing
            Jamming
            Signal Manipulation
        AUDIO
            Ultrasonic Beacons
                Coded Signals
                Repeating Beacons
            Microphone Jammers
        RF
            Sub-GHz Transmitters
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
            Bug[Sub-GHz Transmitters]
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

- **Cellular Surveillance**: IMSI catchers (StingRay/Hailstorm), cell site simulators, downgrades to 2G
- **GNSS/GPS Attacks**: GPS spoofing, jamming, signal manipulation
- **Bluetooth Trackers**: AirTags, Tile, SmartTags, unknown trackers following you
- **WiFi Surveillance**: Flock Safety ALPR cameras, rogue access points, hidden cameras, evil twin attacks
- **Ultrasonic Tracking**: Inaudible beacon carriers (17.5-22 kHz) described by measured traits, microphone jammers
- **Satellite Anomalies**: Suspicious NTN connections, forced satellite handoffs
- **RF Surveillance**: Jammers, drones, sub-GHz transmitters (Flipper Zero), vehicle tyre sensors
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
| **Cellular** | IMSI catchers, cell anomalies, downgrades to 2G | CELLULAR | [CELLULAR_IMSI_DETECTION.md](CELLULAR_IMSI_DETECTION.md) |
| **GNSS** | GPS spoofing, jamming, signal manipulation | GNSS | [GNSS_SPOOFING_DETECTION.md](GNSS_SPOOFING_DETECTION.md) |
| **BLE** | AirTags, Tile, SmartTags, unknown trackers | BLUETOOTH_LE | [BLE_TRACKER_DETECTION.md](BLE_TRACKER_DETECTION.md) |
| **WiFi** | ALPR cameras, rogue APs, hidden cameras, evil twins | WIFI | [WIFI_SURVEILLANCE_DETECTION.md](WIFI_SURVEILLANCE_DETECTION.md) |
| **Ultrasonic** | Inaudible beacon carriers, microphone jammers | AUDIO | [ULTRASONIC_TRACKING_DETECTION.md](ULTRASONIC_TRACKING_DETECTION.md) |
| **Satellite** | NTN anomalies, forced handoffs | SATELLITE | [SATELLITE_NTN_DETECTION.md](SATELLITE_NTN_DETECTION.md) |
| **RF** | Jammers, drones, sub-GHz transmitters | RF | [RF_SURVEILLANCE_DETECTION.md](RF_SURVEILLANCE_DETECTION.md) |
| **Hacking Tools** | Flipper Zero, WiFi Pineapple, Hak5 devices | BLUETOOTH_LE/WIFI | [FLIPPER_HACKING_TOOL_DETECTION.md](FLIPPER_HACKING_TOOL_DETECTION.md) |

---

## 3. Threat Level Reference

Flock-You uses a five-tier threat severity system based on enterprise-grade threat scoring:

### CRITICAL (Score 90-100)

**What it means:** Confirmed active threat requiring immediate attention.

**Example threats:**
- Likely IMSI catcher: downgrade to 2G backed by a further indicator (very strong signal, test-equipment cell identity, impossible movement)
- Confirmed GPS spoofing attack in progress
- Forensic device (Cellebrite/GrayKey) nearby attempting extraction
- Unknown tracker following you for extended period

**Recommended action:** Take immediate protective measures. Consider leaving the area, disabling radios, or contacting legal support.

### HIGH (Score 70-89)

**What it means:** High probability threat that should be investigated immediately.

**Example threats:**
- Downgrade to 2G onto an unknown cell while standing still (cipher unknown; an IMSI catcher indicator)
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
- **Detects:** IMSI catchers (StingRay/Hailstorm), cell site simulators, downgrades to 2G
- **Detection Methods:** Network parameter analysis, cell tower tracking, network type changes (the cipher is only known on modem-level builds)

### GNSS
- **Display Name:** GNSS/GPS
- **Icon:** Satellite
- **Detects:** GPS spoofing, jamming, signal manipulation, constellation anomalies
- **Detection Methods:** Signal strength (C/N0) analysis, geometry validation, raw measurement consistency, passive cross-check against the network-derived position

### AUDIO
- **Display Name:** Audio/Ultrasonic
- **Icon:** Speaker
- **Detects:** Inaudible beacon carriers (coded, repeating, continuous, following), microphone jammers; no vendor identification
- **Detection Methods:** Frequency spectrum analysis (17.5-22 kHz, 48 kHz capture with 44.1 kHz fallback), measured signal traits

### RF
- **Display Name:** RF Analysis
- **Icon:** Radio
- **Detects:** RF jammers, drones, sub-GHz transmitters and their following, vehicle tyre sensors
- **Detection Methods:** Inference from WiFi scans (no spectrum view), decoded Flipper Zero sub-GHz receptions, sub-GHz noise-floor jamming

### SATELLITE
- **Display Name:** Satellite
- **Icon:** Satellite dish
- **Detects:** Suspicious NTN connections, forced satellite handoffs, satellite use despite strong terrestrial coverage
- **Detection Methods:** Connection monitoring across all SIMs, network parameter validation (no link timing is measured)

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
- Phone is downgraded to 2G without moving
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

Four protocols have a dedicated handler class in `detection/handler/`, called by the scanning service and its monitors. The other three protocols have no handler class: their detections are produced by monitors (GNSS: `monitoring/GnssSatelliteMonitor.kt` with the pure rule objects in `detection/gnss/`; ultrasonic: `service/UltrasonicDetector.kt`; RF: `service/RfSignalAnalyzer.kt` for inference from WiFi scans, and Flipper Zero sub-GHz / IR receptions through `service/FlipperIngest.kt`).

```
BleDetectionHandler        (BLUETOOTH_LE)
WifiDetectionHandler       (WIFI)
CellularDetectionHandler   (CELLULAR)
SatelliteDetectionHandler  (SATELLITE)
```

For lookup by protocol or device type, each protocol also has a registry adapter that implements the common `DetectionHandler<T : DetectionContext>` interface (`RegistryHandlerAdapters.kt`). The adapters declare supported device types and methods; only `WifiRegistryHandler.analyze()` does any work (it forwards to `WifiDetectionHandler`), the others return null. The GNSS, ultrasonic and RF adapters wrap no handler:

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
- `generatePrompt(detection)`: A generic default in `BaseDetectionHandler`; no handler overrides it and nothing in production calls it (LLM prompts come from the templates in `ai/`)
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

- **Prompt Generation**: Prompt templates in `ai/` (`PromptTemplates.kt`, `EnrichedPromptTemplates.kt`, `CompactPromptTemplates.kt`, `BatchPromptTemplates.kt`) build structured prompts from the detection and the detector's enriched data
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

**This formula is not how stored scores are computed.** `ThreatScoring.calculateThreat`, which implements it, has no production caller. Each protocol sets its own score and level (a per-pattern constant for BLE / WiFi signature matches, the IMSI-catcher score for cellular (with the downgrade and corroboration floors of `service/CellularScoring.kt`), the confidence mapped to 95 / 75 / 50 / 25 for GNSS, the anomaly type's base score with the monitor's confidence as level for WiFi, RF and ultrasonic anomalies, a severity base plus context bonuses for satellite). A detection's threat level is authoritative: its stored score is kept inside the score band of its level (`ThreatScoring.reconcile`). Impact factors are used by the alert policy (loud or quiet alert) and the score breakdown in the UI. See [THREAT_SCORING_FRAMEWORK.md](THREAT_SCORING_FRAMEWORK.md) for which parts of the framework the live pipeline uses.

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
| `APPLE_FIND_MY_DEVICE` | Apple Find My Network Device | Find My device that is not an AirTag: AirPods, third-party Find My tag, offline iPhone / iPad / Mac / Watch |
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
| `ULTRASONIC_BEACON` | Ultrasonic Beacon | Inaudible beacon carrier (17.5-22 kHz); the source is not identified |
| `ULTRASONIC_JAMMER` | Ultrasonic Microphone Jammer | Ultrasonic recording blocker |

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
| `RF_INTERFERENCE` | RF Interference | Sustained shift of the WiFi signal environment |
| `RF_ANOMALY` | RF Anomaly | Unusual share of hidden WiFi networks |
| `SURVEILLANCE_INFRASTRUCTURE` | Surveillance Infrastructure | Cluster of surveillance-camera WiFi networks |

`HIDDEN_TRANSMITTER` is in the enum but no detector assigns it.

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
| `WIFI_DEAUTH_ATTACK` | Deauth Attack | Deauthentication frames counted in raw frames (monitor mode, ESP32 sniffer board or Flipper Zero WIPS) |
| `WIFI_FORCED_DISCONNECT` | Forced WiFi Disconnect | The phone was dropped from its WiFi network several times within a minute, or dropped and then rejoined the same name on another access point or with weaker security (no frames seen) |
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
| `UNKNOWN_TRACKER` | Other Tracker | Location tracker other than an AirTag, Tile or SmartTag: Find My accessory or AirPods, Find My Device network device, or an unwanted-tracking standard advertisement |
| `TRACKER_FOLLOWING` | Tracker Following | Tracker device detected at multiple locations |
| `RETAIL_BEACON_DETECTED` | Proximity Beacon | iBeacon or Eddystone proximity beacon frame |

### Cellular Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `CELL_ENCRYPTION_DOWNGRADE` | Downgrade to 2G | Phone dropped from 3G/4G/5G to 2G (cipher unknown) |
| `CELL_SUSPICIOUS_NETWORK` | Suspicious Network | Connected to test/invalid MCC-MNC identifier |
| `CELL_TOWER_CHANGE` | Unexpected Cell Change | Cell tower changed without user movement |
| `CELL_RAPID_SWITCHING` | Rapid Cell Switching | Phone switching towers abnormally fast |
| `CELL_SIGNAL_ANOMALY` | Signal Anomaly | Sudden unexplained signal strength change |
| `CELL_LAC_TAC_ANOMALY` | Location Area Anomaly | LAC/TAC changed unexpectedly |
| `CELL_NEIGHBOUR_COLLAPSE` | Neighbour Cells Disappeared | Phone stopped seeing neighbour cells while its serving cell is strong |
| `CELL_TIMING_ADVANCE_NEAR_ZERO` | Cell Unusually Close | Strong serving cell not yet trusted reports a distance near zero |
| `CELL_NEIGHBOURHOOD_ANOMALY` | Cell Does Not Fit This Place | Serving cell does not match the cells this phone recorded at this place |
| `CELL_TIMING_ADVANCE_MISMATCH` | Cell Distance Changed | Serving cell's timing advance is far from its earlier readings at this spot |

The enum also has modem-reported methods (`CELL_MODEM_NULL_CIPHER`, `CELL_IDENTIFIER_DISCLOSURE`, `CELL_REGISTRATION_REJECT`, `CELL_BARRING_ANOMALY`, `CELL_NETWORK_SCAN_FINDING`, `CELL_FAKE_EMERGENCY_ALERT`) and Shannon modem methods (`SDM_*`); see [CELLULAR_IMSI_DETECTION.md](CELLULAR_IMSI_DETECTION.md).

### GNSS Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `GNSS_SPOOFING` | GNSS Spoofing | Fake satellite signals detected - position may be manipulated |
| `GNSS_JAMMING` | GNSS Jamming | Satellite signals being blocked or degraded |
| `GNSS_SIGNAL_ANOMALY` | GNSS Signal Anomaly | Unusual satellite signal characteristics |
| `GNSS_GEOMETRY_ANOMALY` | GNSS Geometry Anomaly | Impossible satellite positions detected |
| `GNSS_CLOCK_ANOMALY` | GNSS Clock Anomaly | Satellite timing discontinuity detected |
| `GNSS_SIGNAL_LOSS` | GNSS Signal Loss | Sudden loss of satellite signals |
| `GNSS_MULTIPATH` | GNSS Multipath | Severe signal reflection interference |
| `GNSS_CONSTELLATION_ANOMALY` | Constellation Anomaly | Unexpected satellite constellation behavior |
| `GNSS_POSITION_JUMP` | GNSS Position Jump | GNSS position or speed changed faster than physically possible |
| `GNSS_POSITION_MISMATCH` | GNSS Position Mismatch | Satellite position keeps disagreeing with the position derived from cell towers and Wi-Fi |
| `GNSS_MEASUREMENT_INCONSISTENCY` | GNSS Measurement Inconsistency | Raw satellite measurements disagree with each other (Doppler common to all satellites, or code against carrier) |
| `GNSS_DUAL_BAND_MISMATCH` | GNSS Frequency Bands Disagree | Satellites strong on L1 are missing or out of step on their second frequency |
| `GNSS_ALTITUDE_MISMATCH` | GNSS Altitude Mismatch | Satellite altitude changed without the pressure sensor seeing it |

### Ultrasonic Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `ULTRASONIC_TRACKING_BEACON` | Coded Ultrasonic Signal | Several inaudible tones that alternate, sweep or sound together |
| `ULTRASONIC_AD_BEACON` | Short Ultrasonic Burst | Inaudible burst of a few seconds that started and stopped by itself |
| `ULTRASONIC_RETAIL_BEACON` | Repeating Ultrasonic Beacon | Inaudible carrier that pulses or keeps returning |
| `ULTRASONIC_CROSS_DEVICE` | Ultrasonic Source Following | Same inaudible carrier heard at several separate places |
| `ULTRASONIC_CONTINUOUS` | Continuous Ultrasonic | Steady inaudible tone present for five minutes or more |
| `ULTRASONIC_UNKNOWN` | Near-Ultrasonic Carrier | Inaudible tone above the noise floor, source not identified |
| `ULTRASONIC_MIC_JAMMER` | Possible Microphone Jammer | Strong energy filling the top of the microphone's range in several scans, the pattern of an ultrasonic recording blocker |

The method names describe measured traits of the signal; the app does not identify the vendor or product behind a carrier.

### Satellite Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `SAT_UNEXPECTED_CONNECTION` | Unexpected Satellite | Switched to satellite shortly after a usable terrestrial signal |
| `SAT_FORCED_HANDOFF` | Rapid Satellite Switching | Repeated switches to satellite in a short time |
| `SAT_SUSPICIOUS_NTN` | Suspicious Satellite Network | Satellite network that is unidentified or on a terrestrial frequency |
| `SAT_DOWNGRADE` | Satellite Despite Strong Coverage | Switched to satellite out of steady, strong terrestrial coverage |
| `SAT_FORCED_FALLBACK` | Forced to Satellite | Switched to satellite together with other detectors' evidence that terrestrial service was disrupted |

`SAT_TIMING_ANOMALY` is no longer produced (Android exposes no NTN link timing); it stays in the enum for rows stored by older versions.

### RF and Drone Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `RF_JAMMER` | RF Jammer | Radio jamming indicator: a held sub-GHz carrier (Flipper Zero), jamming reported by a sniffer board, or nearby WiFi networks weakening together |
| `RF_DRONE` | Drone WiFi | WiFi network of a drone maker (name or maker address) seen nearby |
| `DRONE_REMOTE_ID` | Drone Remote ID | Drone identified by its ASTM F3411 Remote ID broadcast (Bluetooth / WiFi) |
| `DRONE_INTERCEPT` | Drone Approaching | Remote ID drone on a closing course towards your position |
| `DRONE_CIRCLING` | Drone Circling | Remote ID drone orbiting your position |
| `DRONE_FOLLOWING` | Drone Following | Remote ID drone keeping station on you while you move |
| `RF_SURVEILLANCE_AREA` | Camera WiFi Cluster | Several WiFi networks with surveillance-camera maker addresses in one scan |
| `RF_UNUSUAL_ACTIVITY` | Many Hidden WiFi Networks | Unusual share of hidden WiFi networks in the scans |
| `RF_INTERFERENCE` | WiFi Environment Change | Sustained shift of the average WiFi signal strength |
| `RF_SUBGHZ_SIGNAL` | Sub-GHz Signal | Sub-GHz transmission received by the Flipper Zero |
| `RF_SUBGHZ_REPLAY` | Sub-GHz Code Repeated | The same decoded sub-GHz code arrived in several separate transmissions within a minute |
| `RF_SUBGHZ_FOLLOWING` | Sub-GHz Transmitter Following | The same decoded sub-GHz transmitter (remote, sensor) was received at three or more of your places |
| `IR_SIGNAL` | Infrared Signal | Infrared remote-control signal decoded by the Flipper Zero |
| `RF_TPMS_FOLLOWING` | Vehicle Following (TPMS) | Same tyre pressure sensor ID seen at several places along your route |
| `RF_TPMS_SIGHTING` | Tyre Sensor Sighting | Tyre pressure sensor of a nearby vehicle received |

The app has no spectrum view. `RF_DRONE`, `RF_SURVEILLANCE_AREA`, `RF_UNUSUAL_ACTIVITY`, `RF_INTERFERENCE` and the WiFi form of `RF_JAMMER` are inferred from the phone's WiFi scans (`service/RfSignalAnalyzer.kt`); the sub-GHz and IR methods come from decoded Flipper Zero receptions, which enter through the scanning service (`service/FlipperIngest.kt`). `RF_SPECTRUM_ANOMALY` and `RF_HIDDEN_TRANSMITTER` are no longer produced; they stay in the enum for stored rows.

### Hacking Tool Detection Methods

| Method | Display Name | Description |
|--------|--------------|-------------|
| `FLIPPER_BLE_SPAM` | Flipper BLE Spam | Flipper Zero BLE spam attack detected |
| `FLIPPER_FAST_PAIR_SPAM` | Fast Pair Spam | Android Fast Pair spam attack detected |
| `FLIPPER_APPLE_SPAM` | Apple BLE Spam | Apple device impersonation spam attack detected |

A Flipper Zero or other hacking tool found by its signature is stored with the method that matched (`BLE_DEVICE_NAME`, `MAC_PREFIX`, `SSID_PATTERN`); `FLIPPER_ZERO_DETECTED` and `HACKING_TOOL_DETECTED` are assigned by no detector.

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
| Tracker sightings (address, time, signal, your position; for following detection) | Room database (`tracker_sightings`) | SQLCipher |
| WiFi access point places (one row per access point and place you were; for following detection) | Room database (`wifi_place_sightings`) | SQLCipher |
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
| SatelliteDetectionHandler.kt | `detection/handler/` | Satellite detection |
| GnssSatelliteMonitor.kt | `monitoring/` | GNSS spoofing/jamming detection (rule objects in `detection/gnss/`) |
| SatelliteMonitor.kt, SatelliteDetermination.kt | `monitoring/` | Satellite/NTN connection monitoring, one evaluation over all SIMs |
| CellularMonitor.kt, CellularScoring.kt | `service/` | Cell monitoring; pure IMSI-catcher scoring |
| UltrasonicDetector.kt | `service/` | Ultrasonic capture and beacon / microphone-jammer detection |
| RfSignalAnalyzer.kt | `service/` | RF inference from WiFi scans |
| FlipperIngest.kt | `service/` | Flipper Zero detections into the scanning service |
| CrossDomainAnalyzer.kt, BroadbandJammingRule.kt | `ai/correlation/` | Cross-protocol correlations |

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
