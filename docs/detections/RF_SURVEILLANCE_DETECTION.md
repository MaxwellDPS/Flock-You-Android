# RF Surveillance and Tracking Device Detection System

## Table of Contents
1. [Overview](#1-overview)
2. [GPS Tracker Detection](#2-gps-tracker-detection)
3. [Drone Detection](#3-drone-detection)
4. [Jammer Detection](#4-jammer-detection)
5. [Professional Surveillance Equipment](#5-professional-surveillance-equipment)
6. [Law Enforcement Equipment](#6-law-enforcement-equipment)
7. [Smart Home / IoT Context](#7-smart-home--iot-context)
8. [Detection Methods](#8-detection-methods)
9. [Real-World Sources](#9-real-world-sources)
10. [Runbook: Responding to Detections](#10-runbook-responding-to-detections)
11. [Physical Search Guide](#11-physical-search-guide)
12. [Known Limitations](#12-known-limitations)
13. [Legal Reference](#13-legal-reference)

---

## 1. Overview

### RF Surveillance Landscape

The modern surveillance landscape encompasses a wide array of RF (Radio Frequency) transmitting devices that can be used to track individuals, intercept communications, or monitor activities. This detection system is designed to identify these devices through multiple protocols:

- **WiFi (2.4 GHz / 5 GHz)**: Hidden cameras, IoT surveillance devices, rogue access points
- **Bluetooth Low Energy (BLE)**: Trackers (AirTag, Tile, SmartTag), body cameras, hacking tools
- **Cellular (various bands)**: IMSI catchers, GSM bugs, GPS trackers with cellular backhaul
- **Sub-GHz (300-925 MHz, only with a Flipper Zero or a USB sniffer board)**: remote controls, sensors, tyre-pressure sensors, held carriers. The phone itself has no sub-GHz receiver, and LoRa is not demodulated
- **GNSS (1.2-1.6 GHz)**: GPS spoofers and jammers

### RF Surveillance Device Hierarchy

```mermaid
mindmap
  root((RF Surveillance<br/>Devices))
    Tracking
      GPS Trackers
        OBD-II Trackers
        Magnetic Trackers
        Hardwired Trackers
      BLE Trackers
        AirTag
        Tile
        SmartTag
    Aerial
      Drones
        DJI
        Autel
        Skydio
        Parrot
    Jamming
      GPS Jammers
      Cellular Jammers
      WiFi Jammers
    Audio
      UHF/VHF Bugs
      GSM Bugs
      Recording Devices
    Law Enforcement
      Body Cameras
      ALPR Systems
      In-Car Video
      Cell Site Simulators
```

### Types of Devices Detected

The system identifies the following categories of surveillance devices:

| Category | Examples | Threat Level |
|----------|----------|--------------|
| **License Plate Readers** | Flock Safety, Vigilant, ELSAG | High |
| **Acoustic Sensors** | Raven, ShotSpotter | Critical |
| **Body Cameras** | Axon Body 3/4, Motorola Si500, WatchGuard | Medium-High |
| **Personal Trackers** | AirTag, Tile, SmartTag | Medium |
| **Drones/UAVs** | DJI Mavic, Autel EVO, Skydio | Medium-High |
| **Jamming indicators** | Sub-GHz (Flipper Zero / sniffer board), WiFi, GNSS | Medium-High |
| **Hidden Cameras** | WiFi cameras, P2P cameras | High |
| **Cell Site Simulators** | StingRay, Hailstorm | Critical |
| **Mobile Forensics** | Cellebrite UFED, GrayKey | Critical |
| **Hacking Tools** | Flipper Zero, WiFi Pineapple, Proxmark | Medium-High |

### Detection Methods Used

1. **SSID Pattern Matching**: Regex patterns for WiFi network names (e.g., `(?i)^flock[_-]?.*`)
2. **MAC Address Prefix (OUI) Lookup**: Identifies manufacturer from first 3 octets
3. **BLE Device Name Matching**: Patterns for Bluetooth advertised names
4. **BLE Service UUID Analysis**: Identifies devices by their exposed BLE services
5. **Behavioral Analysis**: Advertising rate, signal strength patterns, location correlation
6. **Cross-Protocol Correlation**: Same device detected on multiple protocols increases confidence

---

## 2. GPS Tracker Detection

The app has no GPS-tracker detection: a cellular GPS tracker sends nothing the phone can attribute to it. This section is a guide for a physical search. What the app does offer for vehicles is BLE tracker following and, with a Flipper Zero, tyre-sensor (TPMS) following (section 8).

### GPS Tracker Detection Flow

```mermaid
flowchart TD
    A[Vehicle Anomaly Detected] --> B{Check OBD-II Port}
    B -->|Device Found| C[Document & Photograph]
    B -->|Clear| D{Check Wheel Wells}
    D -->|Device Found| C
    D -->|Clear| E{Check Undercarriage}
    E -->|Device Found| C
    E -->|Clear| F{Check Bumpers & Interior}
    F -->|Device Found| C
    F -->|Clear| G[No Device Found]

    C --> H{Is it Magnetic?}
    H -->|Yes| I[Likely Battery-Powered<br/>LandAirSea/SpyTec]
    H -->|No| J{Hardwired?}
    J -->|Yes| K[Professional Installation<br/>May Require TSCM]
    J -->|No| L[OBD-II Plug-in<br/>Bouncie/Vyncs Type]

    I --> M[Generate Detection Report]
    K --> M
    L --> M
    G --> N[Consider Professional TSCM Sweep]

    style A fill:#ff6b6b,color:#fff
    style C fill:#ffd93d,color:#000
    style M fill:#6bcb77,color:#fff
```

### OBD-II Port Trackers

These trackers plug directly into a vehicle's diagnostic port, drawing power continuously from the vehicle.

#### Bouncie GPS Tracker
- **Manufacturer**: Bouncie
- **Power Source**: OBD-II vehicle power (always on)
- **Backhaul**: 4G LTE cellular
- **Typical Use Cases**: Consumer vehicle tracking, teen driver monitoring, fleet management
- **Physical Description**: Small OBD-II plug-in device, usually blue or black, approximately 2x3 inches
- **Data Collected**:
  - Real-time GPS location
  - Vehicle speed
  - Trip history
  - Rapid acceleration/braking events
  - Vehicle diagnostics (DTCs)
  - Geofence alerts

**Detection Methods**:
1. Check OBD-II port under dashboard (driver's side)
2. Look for small device plugged into diagnostic port
3. Use OBD-II scanner to detect unknown device
4. Check for cellular signal near OBD port area

#### Vyncs GPS Tracker
- **Manufacturer**: Vyncs (Agnik)
- **Power Source**: OBD-II vehicle power
- **Backhaul**: 4G LTE cellular
- **Typical Use Cases**: Consumer tracking, insurance telematics, parental monitoring
- **Physical Description**: OBD-II dongle, black plastic, approximately 2x2 inches
- **Data Collected**: GPS location, driving behavior analytics, vehicle health data, fuel economy, trip summaries

#### MOTOsafety GPS Tracker
- **Manufacturer**: MOTOsafety
- **Power Source**: OBD-II vehicle power
- **Backhaul**: 4G LTE cellular
- **Typical Use Cases**: Teen driver monitoring, business fleet tracking
- **Physical Description**: OBD-II plug device with branded logo
- **Data Collected**: Real-time GPS, speed alerts, curfew violations, rapid acceleration/braking

### Magnetic/Battery-Powered Trackers

These trackers use strong magnets to attach to vehicles and rely on internal batteries.

#### LandAirSea Overdrive
- **Manufacturer**: LandAirSea
- **Power Source**: Internal battery
- **Battery Life**: Up to 2 weeks active / 6 months standby
- **Backhaul**: 4G LTE cellular
- **Physical Description**: Small black box, approximately 3x2x1 inches, strong magnet on bottom, waterproof
- **Typical Use Cases**: Private investigation, law enforcement (with warrant), asset tracking, **stalking (illegal)**

**Common Hiding Locations**:
- Under vehicle frame
- Inside wheel wells (all four)
- Behind bumpers (front/rear)
- Under trunk/cargo area
- Attached to metal frame components

**Detection Methods**:
1. Physical search of vehicle undercarriage
2. Check wheel wells (all four)
3. Inspect behind bumpers
4. Look in trunk spare tire area
5. Use flashlight to check frame rails
6. Feel for magnetic attachment points

#### SpyTec GL300
- **Manufacturer**: SpyTec
- **Power Source**: Internal battery
- **Battery Life**: Up to 2.5 weeks
- **Backhaul**: 4G LTE cellular
- **Physical Description**: Small rectangular device, approximately 3x1.5x1 inches, waterproof case available
- **Typical Use Cases**: Personal asset tracking, vehicle tracking, private investigation, rental car monitoring

#### Optimus 2.0 GPS Tracker
- **Manufacturer**: Optimus
- **Power Source**: Internal battery
- **Battery Life**: Up to 2 weeks
- **Backhaul**: 4G LTE cellular
- **Physical Description**: Compact black device with magnetic case option
- **Data Collected**: GPS coordinates, speed, trip history, SOS alerts

### Hardwired Trackers

Professional installations that tap into vehicle wiring for continuous power.

#### Hardwired Fleet Tracker
- **Power Source**: Hardwired to vehicle (always on)
- **Backhaul**: 4G LTE cellular
- **Typical Use Cases**: Commercial fleet management, professional installation, long-term vehicle tracking, **law enforcement (with warrant)**
- **Physical Description**: Small black box connected to vehicle wiring, often hidden in dashboard or under seats

**Common Hiding Locations**:
- Behind dashboard panels
- Under driver/passenger seats
- In center console
- Near OBD-II port (tapped into)
- Inside door panels

**Detection Methods**:
1. Professional TSCM sweep
2. Check for non-factory wiring
3. Inspect under dashboard
4. Look behind panels
5. Trace unusual wires to hidden devices
6. Use RF detector near wiring harness

**Legal Status**: Professional installation requires consent or warrant

---

## 3. Drone Detection

### FAA Remote ID Requirement

As of **September 16, 2023**, the FAA requires most drones operating in the United States to broadcast Remote ID information. This includes:
- Serial number
- Drone GPS coordinates
- Altitude and speed
- Heading/direction
- Operator/controller location
- Timestamp
- Emergency status

### Drone Remote ID Detection Flow

```mermaid
sequenceDiagram
    participant Drone
    participant Air as Airspace
    participant Phone as Detection App
    participant User as User Display

    Note over Drone: FAA Remote ID<br/>Broadcast Active

    Drone->>Air: Broadcast WiFi Beacon<br/>(Remote ID Packet)
    Air->>Phone: WiFi Signal Received

    Phone->>Phone: Parse Remote ID Data
    Note over Phone: Extract:<br/>- Serial Number<br/>- Drone Location (GPS)<br/>- Altitude & Speed<br/>- Heading/Direction<br/>- Operator Location

    Phone->>User: Display Drone Info

    alt No Remote ID Detected
        Phone->>User: ALERT: Illegal Operation<br/>(No Remote ID since 9/2023)
    end

    alt Suspicious Behavior
        Phone->>User: WARNING: Drone Following<br/>or Hovering Over Property
    end

    User->>User: Document & Report if Needed
```

### How the App Detects Drones

Two independent paths, both using the phone's own radios:

1. **Remote ID reception** (`detection/remoteid/`, `service/RemoteIdScanHooks.kt`): the app parses ASTM F3411 / OpenDroneID messages from Bluetooth advertisements (service data of 16-bit UUID 0xFFFA, legacy and extended), from the vendor element of WiFi beacons (Android 11+ only, where scan results expose beacon elements) and, opt-in, from WiFi Aware. Transports are merged into one detection per drone with method `DRONE_REMOTE_ID`. The flight track is then judged relative to the phone: approaching (`DRONE_INTERCEPT`, score 80), circling (`DRONE_CIRCLING`, 85) and following (`DRONE_FOLLOWING`, 88). Remote ID data is unauthenticated and can be wrong or forged.
2. **WiFi drone signatures** (`RfSignalAnalyzer.checkForDrones`, part of RF analysis, off by default): a drone OUI match is reported at once (announced and broadcast as HIGH); an SSID-only match needs 2 sightings (MEDIUM). The stored `RF_DRONE` row is a WiFi row at MEDIUM in both cases (`rfDroneToDetection` in `service/RfAnomalyDetections.kt`). At most one drone report per 3 minutes; a drone not seen for 5 minutes leaves the live list.

**Live banner and Drones map.** While a drone's Remote ID is being received, a banner is shown above every screen ("Drone nearby", with its ID, distance and height, or its flight pattern); it opens the Drones map and can be hidden until the next drone appears. The Drones map (also under Home > More) shows the drones in the air now, the recorded flights and the phone's own position (the last known fix, read while the screen is open and not stored). Each drone has a card with what it broadcasts and what follows from it: distance and direction from the phone, height or altitude, speed, heading, climb rate, operator / take-off position, signal, declared aircraft type, status, ID type, operator ID and how it is received (`detection/remoteid/DroneInfo.kt`). A flight is recorded while scanning runs and a drone sends its position: one point a second, a gap of 5 minutes starts a new flight (a drone with a broadcast ID that was lost in the air and is received again within 45 minutes continues its flight), a flight needs at least 2 positions, at most 2,000 points per flight (a longer flight is thinned, not cut) and 500 flights. A recorded flight can be replayed on the map (play / pause, 10 seconds back and forward, position slider, 1× to 60×), with the fastest speed and the greatest distance from the operator of the whole flight; height is as broadcast (for a drone that sends no height, its altitude is shown and labelled as altitude), speed and course are computed from the positions. Flights hold the drone's own broadcast positions and the operator / take-off position only, never the phone's. Positions received before a wipe or while ephemeral mode was on are not recorded afterwards. Flights are stored in the encrypted database, deleted with the detection history (clear, retention period, wipe) or one at a time, and not recorded in ephemeral mode (`detection/remoteid/DroneFlightRecorder.kt`, `DroneFlightReplay.kt`, `data/repository/DroneFlight.kt`).

A drone that does not broadcast Remote ID and has no recognisable WiFi signature is **not** detected. The app does not raise a "no Remote ID" alert: it cannot see a drone that transmits nothing it can parse. The "No Remote ID Detected" branch of the diagram above describes what an observer can conclude, not an app alert.

### DJI Drones

DJI is the dominant consumer drone manufacturer. Their drones broadcast Remote ID via WiFi beacon.

#### DJI Mavic Series
- **Control Frequencies**: 2.4 GHz and 5.8 GHz
- **Control Protocol**: OcuSync 2.0/3.0 (proprietary)
- **Remote ID Broadcast**: WiFi Beacon
- **WiFi SSID Patterns**: `(?i)^mavic[-_]?(pro|air|mini|[0-9]).*`, `(?i)^dji[-_].+`
- **BLE Name Patterns**: drone names such as DJI, Mavic, Phantom, Parrot, Autel, Evo and Skydio are matched at MEDIUM (`data/model/BleNamePatterns.kt`, switch `BlePattern.DRONE_NAME`)
- **MAC OUI Prefixes**: 60:60:1F, 34:D2:62, 48:1C:B9 and seven more DJI prefixes (`DRONE_OUI_MAKERS` in `service/RfSignalAnalyzer.kt`; 60:C7:98 was removed from the profile and from the WiFi drone check in `RfSignalAnalyzer`: the IEEE registry assigns it to Verifone)
- **Typical Range**: Up to 10km (OcuSync 3.0)

**Suspicious Indicators**:
- Hovering over private property
- Following specific person/vehicle
- Operating at night without lights
- No Remote ID broadcast (illegal)
- Operating near airports/restricted areas

#### DJI Phantom Series
- **Control Frequencies**: 2.4 GHz and 5.8 GHz
- **Control Protocol**: Lightbridge/OcuSync
- **Remote ID Broadcast**: WiFi Beacon
- **WiFi SSID Patterns**: `(?i)^phantom[-_]?[0-9].*`
- **MAC OUI Prefixes**: 60:60:1F
- **Typical Range**: Up to 7km

### Other Manufacturers

#### Autel EVO Series
- **Manufacturer**: Autel Robotics
- **Control Frequencies**: 2.4 GHz and 5.8 GHz
- **Control Protocol**: Autel SkyLink
- **Remote ID Broadcast**: WiFi Beacon
- **WiFi SSID Patterns**: `(?i)^autel[-_]?(evo|robotics).*`, `(?i)^evo[-_]?(ii|2|lite)[-_].*`
- **Typical Range**: Up to 9km
- **Notes**: US-made alternative to DJI

#### Skydio Drones
- **Manufacturer**: Skydio (USA)
- **Control Frequencies**: 2.4 GHz and 5.8 GHz
- **Control Protocol**: Skydio Autonomy
- **Remote ID Broadcast**: WiFi + Bluetooth (both)
- **WiFi SSID Patterns**: `(?i)^skydio[-_]?[0-9].*`
- **MAC OUI Prefixes**: 38:1D:14
- **Typical Range**: Up to 6km
- **Notes**: US-made autonomous drone, used by law enforcement/military, autonomous following capability

#### Parrot Anafi
- **Manufacturer**: Parrot (France)
- **Control Frequencies**: 2.4 GHz and 5.8 GHz
- **Control Protocol**: WiFi Direct
- **Remote ID Broadcast**: WiFi Beacon
- **WiFi SSID Patterns**: `(?i)^parrot[-_]?(anafi|bebop|disco|mambo).*`, `(?i)^anafi[-_]?.*`, `(?i)^bebop[-_]?[0-9].*`
- **MAC OUI Prefixes**: A0:14:3D, 90:03:B7, 00:12:1C, 00:26:7E, 90:3A:E6
- **Typical Range**: Up to 4km
- **Notes**: French-made, thermal imaging variants exist

### Remote ID Detection Apps

The following apps can detect drone Remote ID broadcasts:
- **DroneScout** - Official FAA-recommended app
- **OpenDroneID** - Open source reference implementation
- **AirMap** - Commercial drone airspace management

### Suspicious Drone Activity Indicators

| Indicator | Concern Level | Action |
|-----------|---------------|--------|
| No Remote ID broadcast | Critical | Illegal since 9/2023 - document and report |
| Hovering over private property | High | Document, report if persistent |
| Following specific person/vehicle | Critical | Document and contact authorities |
| Night operations without lights | High | FAA violation - report |
| Operating near airports | Critical | Report to FAA immediately |
| Extended surveillance hovering | High | Document time/location |

---

## 4. Jammer Detection

**IMPORTANT**: Operating any RF jammer is **ILLEGAL in the United States** under FCC regulations. Violations can result in fines up to $100,000+ and criminal charges.

### Jammer Detection State Diagram

```mermaid
stateDiagram-v2
    [*] --> NORMAL_SIGNAL: System Start

    NORMAL_SIGNAL --> SIGNAL_DEGRADATION: Signal quality drops
    SIGNAL_DEGRADATION --> NORMAL_SIGNAL: Signal restored

    SIGNAL_DEGRADATION --> INVESTIGATING: Multiple signals affected

    INVESTIGATING --> GPS_JAMMER_DETECTED: 1575 MHz blocked<br/>Navigation fails
    INVESTIGATING --> CELL_JAMMER_DETECTED: All cellular bands blocked<br/>Multiple carriers fail
    INVESTIGATING --> WIFI_JAMMER_DETECTED: 2.4/5 GHz blocked<br/>Deauth flood detected
    INVESTIGATING --> NORMAL_SIGNAL: False alarm<br/>Signal restored

    GPS_JAMMER_DETECTED --> ALERT_STATE: Confirm jamming
    CELL_JAMMER_DETECTED --> ALERT_STATE: Confirm jamming
    WIFI_JAMMER_DETECTED --> ALERT_STATE: Confirm jamming

    ALERT_STATE --> LOGGING: Document incident
    LOGGING --> REPORT_FCC: Persistent jamming

    ALERT_STATE --> NORMAL_SIGNAL: Jammer removed/disabled

    note right of GPS_JAMMER_DETECTED
        Targeted: 1575.42 MHz (L1)
        Effects: No GPS fix,
        position jumps
    end note

    note right of CELL_JAMMER_DETECTED
        Targeted: 700-2600 MHz
        DANGER: No 911 calls
        All carriers affected
    end note

    note right of WIFI_JAMMER_DETECTED
        Targeted: 2.4/5 GHz
        Effects: All WiFi down,
        Bluetooth disconnects
    end note
```

### How the App Detects Jamming

- **WiFi environment** (`RfSignalAnalyzer.checkForJammer`): after a baseline of at least 10 scans with 5+ networks, a scan looks jammed when the network count falls to one third of the baseline or less **and** either no networks remain, or strong stable networks vanished abruptly (at least 2 networks at -70 dBm or better seen in 3 consecutive scans, and at least a third of such networks; `RfJammerEvidence.kt`), or the average signal fell by the jammer threshold (25 dB, `JAMMER_SIGNAL_DROP_THRESHOLD`, when the "Jammer Detection Threshold" slider is at its default value of 30; each dB on the slider moves the drop by one dB, so the slider value is not the drop itself). The baseline networks must belong to at least 3 access points and the vanished strong ones to at least 2, and the vanished-networks evidence is ignored at 5 m/s or faster. Three consecutive such scans are reported as `RF_JAMMER` at MEDIUM, five at HIGH; one level lower (LOW, then MEDIUM) when the phone has moved since the baseline. The baseline follows normal readings, and 20 low readings in a row are adopted as the new normal so a rural road does not alert forever. The comparison starts afresh after a 10 minute pause or when the receiver changes (phone scans or monitor mode; `RfScanContinuity`). One report per anomaly type per 3 minutes, except that a confirmation follows at once.
- **USB sniffer board energy readings** (`scanner/esp/EspRfEnergyDetector.kt`): with an ESP32 sniffer board that has a CC1101 or nRF24 module, a sub-GHz frequency (315, 433.92, 868.35, 915 MHz) held for 10 s at -65 dBm or more and 20 dB above its learned level (without a learned level, the absolute level alone), or 80% of the 2.4 GHz channels showing a strong carrier for 10 s, is reported. One held sub-GHz frequency is MEDIUM (score 60); several at once or the whole 2.4 GHz band is HIGH (score 85).
- **Flipper Zero held carrier** (firmware `scanners/subghz/subghz_decoder.c`, app `scanner/flipper/FlipperSubGhzClassifier.kt`): the firmware reports jamming when the RSSI on the current hop frequency stays above -50 dBm for more than 1000 ms with no frame decoded (not while an activity listener profile runs). The app groups these reports into episodes (`scanner/flipper/SubGhzHeldCarrier.kt`; reports less than 10 minutes apart are one episode) and stores one `RF_JAMMER` row per episode (`subghz_jam_ep_<start>`). The first report is MEDIUM: one carrier on one frequency for a second is also what a handheld PMR / LPD433 radio, 868 MHz headphones or a baby monitor produce. It becomes HIGH when the carrier is held on 3 or more hop frequencies (a broadband jammer, within one rotation) or reported 3 or more times over at least 60 s (a narrowband jammer); both rules count the reports of the last 104 s, and a HIGH once reached stays for the episode. Only a HIGH held carrier counts as a jammed band in the cross-radio jamming correlation. Older firmware without the signal-type byte is recognised by the protocol name `JAMMING`.
- **Flipper Zero noise floor** (`scanner/flipper/SubGhzFloorJamming.kt`): the Flipper sends the lowest RSSI of each hop visit. A frequency counts as raised when its floor is at least 10 dB above the median of its last 12 readings (a frequency and preset with fewer than 3 readings does not count as raised; readings are dropped after 30 minutes without a new one), from at least 5 samples, with no frame decoded. When 3 or more frequencies are raised at once (readings at most 90 s old: two worst-case rotations plus a margin), the condition is reported as `RF_JAMMER` at MEDIUM after 20 s and HIGH after 60 s; a 15 s gap is tolerated. A link that starts with the floor already at or above -70 dBm on 6 or more frequencies with no baseline yet is reported LOW after 60 s (a jammed area and a noisy spot look alike before anything is learnt). After 30 minutes the raised level is taken into the baseline. One row per episode (`subghz_floor_jam_<start>`; runs less than 10 minutes apart are one episode). The time windows come from the firmware's hop timing (`SubGhzHopTiming`: 1 s per visit, at most 4 s with deferrals, 10 frequencies, 4 presets), which `SubGhzFirmwareParityTest` checks against the firmware sources. A single strong transmitter never raises three frequencies; a broadband noise source next to the Flipper does, and cannot be told apart. The thresholds have not been checked against a real jammer.
- **Cross-receiver correlation** (`ai/correlation/BroadbandJammingRule.kt`): one `BROADBAND_JAMMING` finding when jamming evidence from different receivers falls within 5 minutes. Bands: sub-GHz (Flipper or sniffer-board `RF_JAMMER`), WiFi (any other `RF_JAMMER`, or a HIGH WiFi channel-reservation flood) and GNSS (`GNSS_JAMMING`). Supporting evidence: GNSS signal loss, a push down to 2G (encryption downgrade, SDM forced 2G) or neighbour cells disappearing, and channel reservations below flood rate. It needs two bands, or one band plus support; it is HIGH with two or more bands, with GNSS plus support, or with two kinds of support, otherwise MEDIUM, and never raises the level above HIGH by itself.
- **GNSS jamming** is detected by the GNSS monitor, not here (see GNSS_SPOOFING_DETECTION.md). The app has no cellular-jammer detector; the cellular and GPS frequency tables below are background.

### GPS Jammers

GPS jammers disrupt satellite navigation signals, commonly used by criminals to defeat vehicle tracking.

**Targeted Frequencies**:
| Band | Frequency | Affected Services |
|------|-----------|-------------------|
| GPS L1 | 1575.42 MHz | GPS navigation, fleet tracking, timing systems |
| GPS L2 | 1227.60 MHz | Precision GPS, survey equipment |
| GLONASS L1 | 1602 MHz | Russian navigation system |

**Detection Signs**:
1. Sudden GPS signal loss while stationary
2. GPS position "jumps" or erratic movement
3. GNSS receiver reports no satellites
4. Multiple devices lose GPS simultaneously
5. GPS accuracy degrades dramatically

**Typical Users**:
- Truckers avoiding fleet tracking (illegal)
- Criminals avoiding location tracking
- Car thieves defeating GPS trackers

**Legal Status**: ILLEGAL in US - up to $100,000 fine + criminal charges (47 U.S.C. Section 333)

**Countermeasures**:
1. Note time and location of jamming
2. Report to FCC if persistent
3. Use cellular-based tracking as backup
4. Professional TSCM equipment can locate jammer

### Cellular Jammers

Cell jammers block all cellular communications in an area.

**Targeted Frequencies**:
| Band | Frequency Range | Affected Services |
|------|-----------------|-------------------|
| 2G/GSM | 850/900/1800/1900 MHz | 2G voice calls, SMS |
| 3G/UMTS | 850/1900/2100 MHz | 3G calls/data |
| 4G/LTE | 700-2600 MHz | LTE data/calls |

**Detection Signs**:
1. All phones lose signal simultaneously
2. Phones show "No Service" or "Emergency Only"
3. Calls drop immediately when entering area
4. Data connections fail completely
5. Multiple carriers affected simultaneously

**DANGER**: Cannot make 911 calls in jammed area

**Legal Status**: ILLEGAL in US except for federal government with waiver

### WiFi Jammers

WiFi jammers disrupt wireless networking and Bluetooth.

**Targeted Frequencies**:
| Band | Frequency Range | Affected Services |
|------|-----------------|-------------------|
| 2.4 GHz | 2400-2483 MHz | WiFi, Bluetooth, IoT devices |
| 5 GHz | 5150-5850 MHz | WiFi 5/6, FPV drones |

**Detection Signs**:
1. Massive deauth packets on all channels
2. All WiFi networks become unreachable
3. Bluetooth devices disconnect
4. Smart home devices go offline
5. Persistent interference across all channels

**Typical Users**:
- Criminals defeating security cameras
- Burglars disabling WiFi alarms
- Corporate espionage

**Countermeasures**:
- Use wired security cameras as backup
- Local recording (SD card) for cameras
- Cellular backup for alarm systems
- Report persistent jamming to FCC

---

## 5. Professional Surveillance Equipment

### Audio Bug Detection Flowchart

```mermaid
flowchart TD
    A[Suspect Audio Surveillance?] --> B[Do NOT discuss sensitive topics]
    B --> C[Visual Inspection]

    C --> D{Check common locations}
    D --> E[Electrical outlets]
    D --> F[Smoke detectors]
    D --> G[USB chargers]
    D --> H[Clocks & lamps]
    D --> I[Plants & decor]

    E & F & G & H & I --> J[RF Sweep]

    J --> K{Signal Found?}
    K -->|Yes| L[Locate Source]
    L --> M{Identify Device Type}

    M --> N[UHF/VHF Bug<br/>300-500 MHz]
    M --> O[GSM Bug<br/>Cellular bands]
    M --> P[WiFi Bug<br/>2.4/5 GHz]

    N & O & P --> Q[Document Evidence]
    Q --> R[Consider Professional TSCM]

    K -->|No| S{Check for Passive Devices}
    S --> T[Use NLJD if available]
    S --> U[Thermal imaging]
    S --> V[Physical inspection]

    T & U & V --> W{Device Found?}
    W -->|Yes| Q
    W -->|No| X[Consider Professional TSCM]

    R --> Y[Legal Consultation]
    X --> Y

    style A fill:#ff6b6b,color:#fff
    style B fill:#ffd93d,color:#000
    style Q fill:#6bcb77,color:#fff
    style Y fill:#4ecdc4,color:#fff
```

### Audio Bugs (UHF/VHF)

#### UHF Audio Transmitter
- **Frequency Bands**: 300-500 MHz (UHF)
- **Modulation**: FM/AM narrowband
- **Transmit Power**: 10-100 mW typically
- **Detection Difficulty**: Medium - RF sweep can detect active transmission
- **Typical Users**: Law enforcement (with warrant), corporate espionage (illegal), private investigators, stalkers (illegal)

**Detection Methods**:
1. Sweep with RF detector in 300-500 MHz range
2. Non-linear junction detector (NLJD)
3. Physical search for hidden devices
4. Check power outlets, lamps, smoke detectors
5. Thermal imaging for active electronics

#### VHF Audio Transmitter
- **Frequency Bands**: 100-300 MHz (VHF)
- **Modulation**: FM typically
- **Detection Difficulty**: Medium-Low (older technology, easier to detect)

### GSM/Cellular Bugs

GSM bugs use cellular networks for unlimited range transmission.

- **Frequency Bands**: Cellular bands (850/900/1800/1900 MHz)
- **Detection Difficulty**: High - only transmits when activated
- **Capabilities**:
  - Remote audio monitoring via phone call
  - Some models include GPS
  - Can be activated remotely

**Detection Methods**:
1. Call the room and listen for ringtone
2. RF detector checking for cellular activity
3. Cell network analyzer looking for unknown devices
4. Physical search of room
5. Check for SIM cards in unusual objects

**Legal Framework**: Wiretapping laws apply; illegal without consent/warrant

### Law Enforcement Trackers

Law enforcement vehicle trackers are professional-grade devices requiring court-approved warrants since **US v. Jones (2012)**.

**Characteristics**:
- Power: 4G LTE cellular backhaul
- Typical deployment: Vehicle-mounted
- Data collected: Real-time GPS, historical movement patterns, speed/direction, stop locations

**Detection Methods**:
1. Professional TSCM vehicle sweep
2. RF detector sweep of vehicle
3. Physical inspection by trained professional
4. Check for unusual cellular activity from vehicle
5. Look for magnetic devices under vehicle

**Legal Framework**: Requires court-approved warrant (US v. Jones 2012)

### TSCM Equipment

The app has no TSCM-equipment detection; this is background. If TSCM (Technical Surveillance Countermeasures) equipment is seen in use, it indicates a professional security sweep is in progress nearby.

**Typical Equipment**:
- Wideband receivers (0-6 GHz coverage)
- Non-linear junction detectors (NLJD)
- Spectrum analyzers
- REI, JJN Digital, and similar manufacturers

**What It Indicates**: If you see TSCM equipment in use nearby:
- Corporate security sweep in progress
- Government counter-intelligence operation
- Law enforcement investigation nearby

---

## 6. Law Enforcement Equipment

### Law Enforcement Equipment Timeline

```mermaid
sequenceDiagram
    participant Officer
    participant BodyCam as Body Camera
    participant InCar as In-Car Video
    participant ALPR
    participant Cloud as Evidence.com

    Note over Officer,Cloud: Traffic Stop Scenario

    Officer->>Officer: Approach vehicle
    BodyCam->>BodyCam: Auto-activate<br/>(Axon Signal triggered)

    Officer->>InCar: Activate lights/siren
    InCar->>InCar: Auto-record<br/>(Front + rear cameras)

    Note over BodyCam: Recording: HD Video + Audio<br/>GPS Location Logged

    Officer->>Officer: Conduct traffic stop

    par ALPR Capture
        ALPR->>ALPR: Vehicle passes camera
        ALPR->>Cloud: Plate captured<br/>Make/Model/Color logged
        Note over ALPR: Cross-reference:<br/>- NCIC database<br/>- Hotlist alerts<br/>- Historical data
    end

    Officer->>Officer: Complete stop

    BodyCam->>Cloud: Upload footage<br/>(WiFi/LTE)
    InCar->>Cloud: Upload footage<br/>(Vehicle WiFi)

    Note over Cloud: Data Retention:<br/>Body cam: Per policy<br/>ALPR: 30 days typical
```

### Body Cameras

#### Axon Body 3/4
- **Manufacturer**: Axon Enterprise
- **WiFi SSID Patterns**: `(?i)^(axon[_-]?(body|flex)|(body|flex)[_-]?[234](?![0-9])).*`, `(?i)^axon[_-]?.*`
- **BLE Name Patterns**: `(?i)^axon[_-]?.*`, `(?i)^(body|flex)[_ -]?[234](?![0-9]).*`, `(?i)^ab[234][_-]?.*`
- **Threat Score**: 80-85; without an Axon address or identifier, the plain `axon` SSID and the `body` / `flex` / `ab` Bluetooth names are MEDIUM (50) (`WifiNameOnlyRules.kt`, `BleNameOnlyRules.kt`)

**Capabilities**:
- HD video recording
- GPS location logging
- Automatic activation via Axon Signal
- Real-time streaming (Axon Respond)
- WiFi and LTE upload
- 10+ hour battery life

**Data Uploaded To**: Evidence.com cloud storage

**Axon Signal System**: Automatically triggers body cameras when:
- Weapon is unholstered
- TASER is armed
- Siren is activated
- Vehicle crash detected
- Manual button pressed

Normal advertising rate: ~1 packet per second
Activated rate: 20-50 packets per second

#### Motorola Si500/V300/V500
- **Manufacturer**: Motorola Solutions
- **WiFi SSID Patterns**: `(?i)^moto[_-]?(body|cam|radio|apx).*`, `(?i)^v[_-]?[35]00[_-]?.*`
- **BLE Name Patterns**: `(?i)^(moto|si)[_-]?[v][_-]?[0-9]+.*`
- **Data Uploaded To**: CommandCentral Vault

#### WatchGuard 4RE (In-Car Video)
- **Manufacturer**: Motorola Solutions (WatchGuard)
- **WiFi SSID Patterns**: `(?i)^watchguard[_-]?.*` (there is no `4re` pattern)
- **Capabilities**: Multiple camera angles, body camera integration, automatic trigger on lights/siren

### In-Car Video Systems

Modern police vehicles are equipped with multiple camera systems:
- **Front-facing dash camera**
- **Rear-facing prisoner camera**
- **Body camera integration hub**
- **Automatic license plate readers**

Detection indicators include WiFi access points in patrol vehicles for data upload and body camera docking.

### ALPR Systems

#### Flock Safety
- **WiFi SSID Patterns**: `(?i)^flock.*`, `(?i)^falcon.*`, `(?i)^sparrow.*`, `(?i)^condor.*`
- **BLE Name Patterns**: Flock, Falcon and Penguin names (`data/model/BleNamePatterns.kt`)
- **MAC OUI Prefixes**: 50:29:4D (field-observed on Flock cameras; IEEE registrant is Nanjing IoT Sensor Technology), B4:1E:52 (Flock Safety's own IEEE assignment). 86:25:19 is no longer matched: it is a locally administered address whose universal form belongs to Samsung, and it was flagging phone hotspots
- **Threat Score**: `Flock-` plus six hex digits 75 (95 when they are the end of the network's own address, 90 on Flock Safety's address block); other names from the patterns above 40 or less on the name alone; address prefix alone 90 (B4:1E:52) or 70 (50:29:4D)

**Capabilities**:
- License plate capture (up to 100 mph)
- Vehicle make/model/color identification
- Vehicle "fingerprinting" (dents, stickers, etc.)
- Real-time hotlist alerts
- Integration with NCIC database
- Cross-jurisdiction data sharing across 1,500+ agencies

**Data Retention**: 30 days standard (may vary by jurisdiction)

#### Vigilant (Motorola Solutions)
- **WiFi SSID Patterns**: `(?i)^vigilant[_-]?.*` (MEDIUM on the name alone unless a product word such as ALPR or LPR follows)
- **Data Uploaded To**: Vigilant LEARN database
- **Capabilities**: Mobile and fixed ALPR, real-time plate lookups

#### ELSAG (Leonardo DRS)
- **WiFi SSID Patterns**: `(?i)^elsag([ _-].*)?$`
- **Capabilities**: Mobile ALPR on patrol vehicles, fixed position cameras

### Police Vehicle Detection

Emergency vehicles can be detected via their lighting system's Bluetooth connections.

**Whelen Engineering Equipment**:
- **BLE Patterns**: `(?i)^cencom[_-]?.*`, `(?i)^wecan[_-]?.*`, `(?i)^whelen[_-]?.*`
- **Threat Score**: 85-90 (other Whelen product names 75-80)
- **Indicates**: Police/emergency vehicle nearby

**Federal Signal Equipment**:
- **BLE Patterns**: `(?i)^federal[_-]?signal.*`, `(?i)^(valor|integrity|allegiant)[_-]?.*`
- **Threat Score**: 85; the plain words valor / integrity / allegiant alone are MEDIUM (50)

**Code 3 / SoundOff Signal**:
- **BLE Patterns**: `(?i)^code[_-]?3.*`, `(?i)^soundoff[_-]?.*`
- **Threat Score**: 80 (SoundOff); a Code 3 name alone is MEDIUM (50)

---

## 7. Smart Home / IoT Context

### Smart Home Privacy Flow

```mermaid
flowchart TD
    subgraph Ring["Ring Doorbell Ecosystem"]
        A[Ring Doorbell] --> B[Captures Video/Audio]
        B --> C[Amazon Cloud Storage]
        C --> D{Police Request?}
        D -->|Emergency| E[May Share Without Warrant<br/>Some Jurisdictions]
        D -->|Standard Request| F[Requires Warrant<br/>Since 2022 Policy Change]
        D -->|Neighbors App| G[User Can Voluntarily Share]
    end

    subgraph Sidewalk["Amazon Sidewalk Network"]
        H[Amazon Sidewalk] --> I[Creates Mesh Network]
        I --> J[Uses Echo Devices]
        I --> K[Uses Ring Devices]
        J & K --> L[Neighbors Devices<br/>Participate Automatically]
        L --> M[900 MHz LoRa + BLE]
        M --> N[Can Track Tile Devices<br/>Across Network]
    end

    subgraph Privacy["Privacy Concerns"]
        O[2,500+ Police Partnerships]
        P[Always-On Microphone]
        Q[60-Day Data Retention]
        R[Facial Recognition Capable]
        S[Enabled by Default]
    end

    C --> O
    A --> P
    C --> Q
    G --> R
    H --> S

    style E fill:#ff6b6b,color:#fff
    style F fill:#6bcb77,color:#fff
    style S fill:#ffd93d,color:#000
```

### Ring Doorbell

Ring doorbells present significant privacy considerations due to Amazon's law enforcement partnerships.

**WiFi SSID Patterns**: `(?i)^ring[_-]?(doorbell|cam|setup|stick).*`
**MAC OUI Prefixes**: the IEEE prefixes of Ring LLC, for example 00:B4:63, 18:7F:88, 24:2B:D6 (`data/model/DetectionPatternsVendorOuis.kt`; score 35)
**Cloud Dependency**: Mandatory
**Threat Score**: 40

**Law Enforcement Access**:
- Partners with **2,500+ police departments** via Neighbors app
- Police can request footage through Neighbors Public Safety Service
- Ring changed policy in 2022 to require warrant unless emergency

**Privacy Concerns**:
1. Footage shared with 2,500+ law enforcement agencies
2. Neighbors app creates surveillance network
3. Audio recording range: 15-25 feet
4. Video recording: 180-degree view
5. Cloud storage on Amazon servers
6. Facial recognition capability (via Neighbors app)
7. Always-on microphone

**Data Retention**: 60 days (Ring Protect subscription)

### Amazon Sidewalk

Amazon Sidewalk creates a shared mesh network using Echo and Ring devices.

**WiFi SSID Patterns**: `(?i)^(amazon[_-]?sidewalk|sidewalk[_-]?bridge).*`
**Cloud Dependency**: Mandatory
**Threat Score**: 45

**How It Works**:
- Uses 900 MHz (LoRa) and Bluetooth for mesh networking
- "Borrows" bandwidth from Ring/Echo devices
- Creates neighborhood-wide low-bandwidth network

**Privacy Concerns**:
1. Can track Tile trackers via network
2. Shared with neighbors' devices without explicit consent
3. Creates neighborhood-wide tracking capability
4. Low-bandwidth but persistent connectivity
5. Enabled by default on Ring/Echo devices

### Matter/Thread Devices

Matter/Thread represents a newer smart home standard with better privacy potential.

**BLE Service UUIDs**: FFF6 (Matter commissioning)
**Default Ports**: 5540 (Matter port)
**Cloud Dependency**: Optional (local control possible)

**Privacy Comparison**:
| Feature | Ring/Alexa | Matter/Thread |
|---------|------------|---------------|
| Cloud Required | Yes | No (optional) |
| Local Control | Limited | Full |
| LE Partnerships | Yes | No |
| Cross-ecosystem | Amazon only | Any certified |

**Privacy Advantages**:
- Local control possible (more private than cloud-dependent)
- Interoperability across ecosystems
- Privacy depends on manufacturer implementation
- Uses Thread mesh on 2.4 GHz (IEEE 802.15.4)

### Smart Home Privacy Profiles

| Device | Manufacturer | LE Sharing | Data Retention | Recommendation |
|--------|--------------|------------|----------------|----------------|
| Ring Doorbell | Amazon | Yes (2,500+ agencies) | 60 days | Disable Neighbors app |
| Nest Camera | Google | Yes (legal process) | 30 days (paid) | Review Google Activity |
| Eufy Camera | Anker | No* | Local | Be skeptical (2022 incident) |
| Blink Camera | Amazon | Yes | 60 days | Same as Ring |

*Eufy claimed "local only" but was caught sending thumbnails to cloud in 2022

---

## 8. Detection Methods

### BLE Signature Matching

The system identifies devices through multiple BLE characteristics:

1. **Device Name Patterns**: Regex matching against advertised BLE names
   - Example: `(?i)^axon[_-]?.*` matches Axon police equipment

2. **Service UUIDs**: Specific BLE services advertised by devices
   - Raven gunshot detectors expose specific services (0x180A, 0x3100, 0x3200, etc.)
   - Apple Find My network service (7DFC9000); on its own it is reported as an Apple Find My device, not as an AirTag
   - Samsung SmartTag uses FD5A

3. **Manufacturer Data**: BLE advertisement manufacturer-specific data
   - Apple (0x004C)
   - Samsung (0x0075)
   - Tile (0x067C; also the Tile member service UUIDs 0xFEED/0xFEEC/0xFD84)
   - Nordic Semiconductor (0x0059)

### WiFi Pattern Matching

WiFi detection uses multiple methods:

1. **SSID Pattern Matching**: Regex against network names
   - Example: `(?i)^flock[_-]?.*` for Flock Safety cameras

2. **MAC Address Prefix (OUI) Lookup**: First 3 octets identify manufacturer
   - 50:29:4D (IEEE: Nanjing IoT Sensor Technology) - field-observed on Flock cameras
   - Sierra Wireless (00:14:3E, 00:A0:D5) - used in police vehicles
   - Cradlepoint (00:30:44) - used in mobile surveillance
   - A fleet-router prefix alone is scored LOW

3. **Hidden AP Detection**: Networks not broadcasting SSID but responding to probes

### RF Environment Analysis

RF analysis is **disabled by default** (`enableRfDetection = false` in `data/DetectionSettings.kt`; the PARANOID preset enables it). `service/RfSignalAnalyzer.kt` (with `RfHiddenNetworkAnalysis.kt`, `RfJammerEvidence.kt`, `RfSignalAnalyzerDebug.kt`) works on the phone's WiFi scan results only (BLE scans are not used; the empty `analyzeBleEnvironment` stub was removed); it does not need extra hardware. It reports:

| Anomaly | Method / device type | Trigger | Base score |
|---------|----------------------|---------|-----------|
| Possible jammer | `RF_JAMMER` / `RF_JAMMER` | See section 4 | 85 |
| Drone | `RF_DRONE` / `DRONE` | Drone OUI or SSID pattern (section 3) | 70 |
| Surveillance area | `RF_SURVEILLANCE_AREA` / `SURVEILLANCE_INFRASTRUCTURE` | 8+ surveillance-camera WiFi networks in one scan (HIGH at 15+) | 65 |
| Signal interference | `RF_INTERFERENCE` / `RF_INTERFERENCE` | Networks heard in both older and recent scans (at least 5) weakened by more than 20 dB on average for 3 scans in a row while the phone stayed put (LOW; pattern off by default) | 55 |
| Unusual activity (hidden networks) | `RF_UNUSUAL_ACTIVITY` / `RF_ANOMALY` | Only with the Hidden WiFi Networks pattern on (off by default): more than 40 networks, over 40% hidden, and at least 15 hidden with the default slider, 3 scans in a row and below 5 m/s (LOW; MEDIUM at most when some have a camera maker's address) | 50 |

No spectrum is measured: every row is an inference from WiFi scan results. Apart from the drone row (a real WiFi network, stored under WIFI with its RSSI), the rows are stored under protocol RF with no RSSI (`service/RfAnomalyDetections.kt`). The threat level comes from the confidence assigned by each check; the same anomaly type is reported at most once per 3 minutes (a jamming confirmation excepted), and the camera-cluster, interference and hidden-network findings keep one row per place. The jammer and hidden-network sliders map to these thresholds through `detection/config/ThresholdMapping.kt`; default sliders reproduce the built-in values.

RF pattern toggles (`RfPattern` in `data/DetectionSettings.kt`): on by default are Jamming Indicators, Drone WiFi, Camera WiFi Cluster, Infrared Signals (Flipper), Vehicle Following (TPMS), Sub-GHz Signals (Flipper), Sub-GHz Transmitter Following (Flipper), Hidden Transmitters (Flipper, `STEADY_CARRIER`) and Repeated Sub-GHz Codes (Flipper, `SUBGHZ_REPLAY`); Hidden WiFi Networks and WiFi Environment Change are off. The ADS-B aircraft toggles are in the same list: all on except Aircraft Emergency Codes. ESSENTIAL keeps only Jamming Indicators, Drone WiFi, Repeated Sub-GHz Codes, Hidden Transmitters, Aircraft on Your Watch List and Law-Enforcement Aircraft; PARANOID turns all on.

The RF master switch (`enableRfDetection`) governs only the WiFi-derived analysis above. Flipper findings (sub-GHz signals, replays, jamming, TPMS, infrared) are opted into by attaching the Flipper and follow their own pattern toggles (`DetectionSettingsGate.allows`); TPMS following no longer needs the master switch. A WiFi-inferred jamming episode ("suspected", then "confirmed") is one row (`rf_jammer_episode_<id>`), raised by the confirmation (`service/RfAnomalyRows.kt`). The removed settings `subGhzFrequencies`, `enableHiddenNetworkRfAnomaly`, `RfProtocolConfig` and the Flipper sub-GHz scan interval did nothing (the firmware has its own hop list and hops continuously); stored or imported values are ignored.

Additional inputs:

- **Flipper Zero** (`scanner/flipper/`): the Flipper hops 10 frequencies (315, 433.92, 868.35, 915, 300, 390, 418, 426, 445, 925 MHz, 1 s each, up to 4 s while a frame or carrier is being received) continuously; the phone does not request scans. The link runs in the main process (`FlipperLinkService.kt` keeps it alive without the UI); each detection is sent to the scanning service (`FlipperDetectionIngest.kt` → `service/FlipperIngest.kt`), which applies the pattern toggles, location, storage, recurrence and the RF broadcast. Delivery is idempotent (`service/FlipperIngestExchange.kt`): each request carries an id and a deadline, the service answers "accepted" at once and never processes an id twice, and refuses a request past its deadline; with no answer by the deadline plus 2 s the main process gates and stores the detection itself. Stores run off the Flipper message reader, in order, through a bounded queue that never drops (`scanner/flipper/FlipperStoreQueue.kt`, 1,000 entries). Sub-GHz records become (`FlipperSubGhzClassifier.kt`): `RF_SUBGHZ_SIGNAL` (decoded frame LOW; external-board undecoded carrier LOW; no decoder matched LOW), `RF_SUBGHZ_REPLAY` (same code in 3+ transmissions within a minute; MEDIUM for rolling codes, else LOW; a code is rolling when the firmware flags it, which covers unnumbered dynamic decoders such as StarLine or Somfy, or by the app's table of numbered protocols; own toggle `SUBGHZ_REPLAY`) and the jamming rows of section 4. Infrared frames are stored as `IR_SIGNAL` (LOW). These rows are gated by the RF pattern toggles only, not by the RF master switch. Decoded tyre-pressure sensor frames feed TPMS following detection.
- **Hidden transmitters** (`scanner/flipper/SubGhzSteadyCarrier.kt`): a frequency whose floor stays at least 20 dB above the median of the other hop frequencies for 5 minutes (7 or more readings, no decoded frame, at most two such frequencies at once) is reported as `RF_STEADY_CARRIER`, LOW, or MEDIUM when most readings are -60 dBm or stronger. Never higher: baby monitors, wireless headphones and microphones and noisy chargers look the same. Only the ten hop frequencies are heard; devices on other frequencies, burst or voice-activated ones and those using the cellular network, Wi-Fi or Bluetooth are missed. The thresholds were not checked against a real device.
- **Sub-GHz transmitter recurrence** (`service/SubGhzIdentityRecurrence.kt`): the firmware sends a 64-bit FNV-1a hash of the decoder name plus a stable field (serial / ID, else the fixed part of a rolling code, else the whole key of a static code of 24 bits or more), never the code; tyre sensors get none. The service counts places and encounters per hash in memory only (at most 500 identities, cleared with the history). Seen at 3 or more places, and not from a weak field (a value below 0x10000, judged from the value rather than its printed width, so a zero-padded 8-bit sensor ID is weak), it is reported as `RF_SUBGHZ_FOLLOWING`, at most MEDIUM: a transmitter you carry yourself gives the same pattern. Seen at one place only, on 3 or more separate encounters or on 2 or more days, its LOW `RF_SUBGHZ_SIGNAL` row is lowered to INFO.
- **TPMS vehicle following** (`detection/tpms/`): a tyre sensor ID seen at 3 places at least 500 m and 5 minutes apart, or re-encountered after 30 minutes of silence somewhere else, is reported as `RF_TPMS_FOLLOWING` (device type `VEHICLE_TPMS`). Evidence is kept for 14 days; sensors of the user's own vehicle are learned and excluded. Plain sightings are stored as INFO.
- **ESP32 USB sniffer board** (`scanner/esp/`, `service/EspSnifferSubsystem.kt`): an optional board on the USB port that adds WiFi, BLE and 802.15.4 capture and, with CC1101 / nRF24 modules, the energy readings used for jammer detection (section 4).

### Behavioral Analysis

The system analyzes device behavior to assess threat level:

1. **Advertising Rate Analysis**:
   - Very Low (<0.5 pps): Beacon or power-saving device
   - Normal (0.5-2 pps): Typical BLE device
   - Elevated (2-10 pps): Active device or tracking
   - High (10-20 pps): Aggressive advertising, potential tracker
   - Spike (>20 pps): Activation event or attack

2. **Signal Strength (RSSI) Analysis**:
   - >-40 dBm: Immediate proximity (on person)
   - >-55 dBm: Near (same room)
   - >-70 dBm: Medium distance
   - >-85 dBm: Far
   - <-85 dBm: Edge of detection range

3. **Persistence Analysis**:
   - `seenCount`: Number of times detected
   - Multiple locations: Strong indicator of following

### Cross-Protocol Correlation

Higher confidence when device detected on multiple protocols:

- Same MAC address on WiFi and BLE
- Correlated timing of detections
- Geographic correlation across protocols
- Jamming evidence from independent receivers (sub-GHz, WiFi, GNSS) combined into one `BROADBAND_JAMMING` finding (section 4)

**Confidence Adjustments**:
- Multiple indicators: +20% confidence
- Cross-protocol correlation: +30% confidence
- Single indicator only: -30% confidence penalty
- Known consumer device: -20% penalty

### Threat Scoring Formula

```
threat_score = base_likelihood * impact_factor * confidence
```

This formula is a design note only: it is **not** how stored scores are computed, and no code implements it. A stored RF detection takes the base score of its anomaly type (table in "RF Environment Analysis" above) with the level from the check's confidence, and `ThreatScoring.reconcile` keeps the score inside the band of that level. The impact factors below are used by the alert policy (loud or quiet alert) and the score breakdown in the UI. The confidence adjustments listed above belong to the same unused calculator.

**Impact Factors by Device Type**:
| Device Type | Impact Factor |
|-------------|---------------|
| IMSI Catcher | 2.0 |
| Cellebrite/GrayKey | 2.0 |
| GNSS Spoofer/Jammer | 1.8 |
| WiFi Pineapple | 1.8 |
| RF Jammer | 1.8 |
| Flipper Zero (spam mode) | 1.9 |
| Flipper Zero | 1.5 |
| Trackers (AirTag, Tile) | 1.5 |
| Vehicle tyre sensor (TPMS) | 1.5 |
| Drone | 1.4 |
| Hidden Camera | 1.3 |
| Hidden Transmitter | 1.3 |
| Flock Safety Camera | 1.2 |
| Ring Doorbell | 0.8 |
| Toll Reader | 0.6 |
| Traffic Sensor, RF Interference, RF Anomaly | 0.5 |

Values are from `detection/ImpactFactors.kt`.

---

## 9. Real-World Sources

### FAA Remote ID Requirements

- **FAA Remote ID Rule**: https://www.faa.gov/uas/getting_started/remote_id
- **Effective Date**: September 16, 2023
- **Requirements**: Drones must broadcast serial number, location, altitude, speed, operator location

### FCC Jammer Regulations

- **FCC Jammer Warning**: https://www.fcc.gov/general/jammer-enforcement
- **Relevant Law**: 47 U.S.C. Section 333 - willful or malicious interference
- **Penalties**: Up to $100,000+ in fines, equipment seizure, criminal charges
- **Report Jamming**: FCC Enforcement Bureau

### TSCM Industry Resources

- **TSCM Overview**: Technical Surveillance Countermeasures
- **Equipment Manufacturers**: REI, JJN Digital, Research Electronics International
- **Professional Organizations**: Espionage Research Institute International (ERII)

### Privacy Research on IoT Devices

- **Ring-Police Partnerships**: EFF - https://www.eff.org/deeplinks/2022/07/ring-reveals-they-give-videos-police-without-user-consent-or-warrant
- **Eufy Cloud Upload Incident (2022)**: Security researchers discovered "local-only" cameras sending data to cloud
- **Amazon Sidewalk Concerns**: https://www.eff.org/deeplinks/2021/05/amazon-sidewalk-opt-out-now

### Law Enforcement Equipment Documentation

- **Axon Products**: https://www.axon.com/products
- **Flock Safety**: https://www.flocksafety.com (EFF analysis: https://www.eff.org/deeplinks/2024/03/how-flock-safety-cameras-can-be-used-track-your-car)
- **StingRay/IMSI Catchers**: https://www.eff.org/pages/cell-site-simulatorsimsi-catchers
- **Cellebrite**: https://www.eff.org/pages/cellebrite

### Court Cases

- **US v. Jones (2012)**: GPS tracking requires warrant
- **Carpenter v. United States (2018)**: Cell site location info requires warrant
- **ACLU ALPR Resources**: https://www.aclu.org/issues/privacy-technology/location-tracking/automatic-license-plate-readers-alprs

---

## 10. Runbook: Responding to Detections

### GPS Tracker Found

**Immediate Actions**:
1. **DOCUMENT**: Take photos with timestamps and location
2. **DO NOT REMOVE** immediately - it may be evidence
3. Note exact location on vehicle
4. Check for additional devices

**Vehicle Inspection Guide**:
1. OBD-II port (under driver's dashboard)
2. All four wheel wells (feel inside plastic liners)
3. Under vehicle frame (use flashlight and mirror)
4. Behind front and rear bumpers
5. Trunk spare tire area
6. Under seats and in center console

**Evidence Handling**:
- If you remove device, place in Faraday bag or metal container
- Preserve any identifying marks, serial numbers
- Do not attempt to access data

**When to Contact Authorities**:
- If you suspect stalking: File police report
- If suspected law enforcement tracker: Consult attorney first
- Document everything for potential legal action

**Legal Considerations**:
- **US v. Jones (2012)**: Police need warrant for GPS tracking
- Unauthorized tracking by individuals is illegal in all states
- Do not destroy device - may be considered tampering with evidence

### Legal Decision Tree for GPS Trackers

```mermaid
flowchart TD
    A[GPS Tracker Found<br/>on Your Vehicle] --> B{Is it YOUR vehicle?}

    B -->|Yes| C{Who placed it?}
    B -->|No - Rental/Company| D[Contact vehicle owner<br/>Check rental agreement]

    C -->|Spouse/Partner| E{Check local laws}
    C -->|Employer| F{Company vehicle?}
    C -->|Unknown| G[Document everything]

    E --> H[One-party consent state?<br/>Community property rules?]
    H --> I[Consult family law attorney]

    F -->|Yes| J[Generally legal<br/>Check employment contract]
    F -->|No - Personal vehicle| K[Likely illegal<br/>Document & consult attorney]

    G --> L[File police report]
    L --> M[Evidence preservation]
    M --> N[Place in Faraday bag<br/>Do NOT destroy]
    N --> O[Consult attorney]
    O --> P{Stalking suspected?}

    P -->|Yes| Q[Contact:<br/>1-800-799-7233<br/>National DV Hotline]
    P -->|Unknown| R[Police investigation]

    D --> S{Authorized tracker?}
    S -->|Yes| T[Normal fleet management]
    S -->|No| U[Report to vehicle owner]

    style A fill:#ff6b6b,color:#fff
    style G fill:#ffd93d,color:#000
    style Q fill:#ff6b6b,color:#fff
    style N fill:#6bcb77,color:#fff
```

### Drone Overhead

**Immediate Actions**:
1. Look up and visually locate the drone
2. Listen for motor sound (distinctive buzzing)
3. Open Remote ID app (DroneScout recommended)

**Documentation**:
- Note time and date
- Record video if possible
- Screenshot Remote ID info (serial number, operator location)
- Note drone behavior (hovering, following, filming)

**When to Report**:
| Situation | Action |
|-----------|--------|
| No Remote ID broadcast | Report to FAA (illegal since 9/2023) |
| Near airport | Report to FAA immediately |
| Persistent surveillance | Report to local police |
| Over private property | Document, report if persistent |
| Following you | Document and contact authorities |

**DO NOT**:
- Attempt to shoot down or interfere with drone
- Throw objects at drone
- Jam drone signals (illegal)

### Hidden Bug Suspected

**Initial Response**:
1. **Do not discuss sensitive topics** while searching
2. Assume you are being heard until area is cleared
3. Consider relocating sensitive conversations

**DIY Detection Steps**:
1. Visual inspection with bright flashlight
2. Check electrical outlets, power strips
3. Examine smoke detectors, clocks, USB chargers
4. Use RF detector (300-500 MHz for traditional bugs)
5. Call your phone and listen for interference

**When to Call Professional TSCM**:
- High-value corporate information at risk
- Domestic violence/stalking situation
- Legal proceedings where evidence matters
- Persistent suspicion despite DIY search
- Need court-admissible documentation

**Professional TSCM Recommendation**:
- Cost: $500-$5,000+ depending on scope
- Equipment: Spectrum analyzers, NLJD, thermal imaging
- Provides documentation for legal proceedings

**DIY Detection Limits**:
- Cannot detect passive devices (no transmission)
- GSM bugs only transmit when called
- Professional bugs may use burst transmission
- Hardware-embedded bugs require NLJD

### Bluetooth Tracker (AirTag/Tile) Following You

**Verification Steps**:
1. Check if tracker appears at multiple distinct locations
2. Use platform-specific detection:
   - **iPhone**: Automatic "AirTag Found Moving With You" alert
   - **Android**: Use AirGuard app or Apple's Tracker Detect
3. Note time correlation with movements

**If Confirmed Following**:
1. **DOCUMENT** - Screenshots with timestamps and locations
2. **DO NOT DESTROY** - It's evidence
3. Remove battery to stop transmission (AirTag: twist and remove back)
4. Place in Faraday bag or metal container

**For AirTags Specifically**:
- NFC tap will show partial phone number and serial
- Wait for automatic sound (8-24 hours)
- iPhone 11+: Use Precision Finding to locate

**Physical Search Locations**:
- Bags, backpacks, purse pockets and linings
- Car wheel wells, under seats
- Jacket and coat pockets
- Phone cases
- Shoes
- Keychains
- Luggage

**If Stalking Suspected**:
- Contact police - unauthorized tracking is illegal
- National Domestic Violence Hotline: 1-800-799-7233
- Document pattern for authorities
- Consider changing routines temporarily

---

## 11. Physical Search Guide

### Vehicle Search Diagram

```
+------------------------------------------------------------------+
|                        VEHICLE SEARCH GUIDE                       |
+------------------------------------------------------------------+

                    FRONT OF VEHICLE
    +--------------------------------------------------+
    |  +--------+                        +--------+    |
    |  | WHEEL  |   +----------------+   | WHEEL  |    |
    |  | WELL   |   |   ENGINE BAY   |   | WELL   |    |
    |  | Check  |   |   Check wiring |   | Check  |    |
    |  | liner  |   |   harnesses    |   | liner  |    |
    |  +--------+   +----------------+   +--------+    |
    |              +------------------+                 |
    |              |  FRONT BUMPER   |                 |
    |              |  Check behind   |                 |
    |              |  and inside     |                 |
    |              +------------------+                 |
    +--------------------------------------------------+

                    MIDDLE OF VEHICLE
    +--------------------------------------------------+
    |                                                   |
    |   DRIVER SIDE              PASSENGER SIDE        |
    |   +-----------+            +-----------+         |
    |   |  OBD-II   |            |   GLOVE   |         |
    |   |  PORT     |            |   BOX     |         |
    |   | (Primary  |            |  Check    |         |
    |   |  check!)  |            |  behind   |         |
    |   +-----------+            +-----------+         |
    |                                                   |
    |   +-------------------------------------------+  |
    |   |              UNDER SEATS                  |  |
    |   |    Check seat rails, under carpets       |  |
    |   +-------------------------------------------+  |
    |                                                   |
    |   +-----------+            +-----------+         |
    |   |   DOOR    |            |   DOOR    |         |
    |   |  PANELS   |            |  PANELS   |         |
    |   |  Remove   |            |  Remove   |         |
    |   |  & check  |            |  & check  |         |
    |   +-----------+            +-----------+         |
    |                                                   |
    |            +------------------+                   |
    |            | CENTER CONSOLE   |                  |
    |            |  Check inside    |                  |
    |            |  and underneath  |                  |
    |            +------------------+                   |
    +--------------------------------------------------+

                     REAR OF VEHICLE
    +--------------------------------------------------+
    |              +------------------+                 |
    |              |   REAR BUMPER   |                 |
    |              |  Check behind   |                 |
    |              |  and inside     |                 |
    |              +------------------+                 |
    |  +--------+                        +--------+    |
    |  | WHEEL  |   +----------------+   | WHEEL  |    |
    |  | WELL   |   |     TRUNK      |   | WELL   |    |
    |  | Check  |   |  Spare tire    |   | Check  |    |
    |  | liner  |   |  compartment   |   | liner  |    |
    |  +--------+   |  Under liner   |   +--------+    |
    |               +----------------+                  |
    +--------------------------------------------------+

                    UNDERCARRIAGE
    +--------------------------------------------------+
    |                                                   |
    |   ============================================   |
    |   |         FRAME RAILS (both sides)        |   |
    |   ============================================   |
    |                                                   |
    |   Use flashlight and mirror to inspect:          |
    |   - Cross members                                |
    |   - Exhaust heat shields                         |
    |   - Any flat metal surfaces                      |
    |   - Magnetic attachment points                   |
    |                                                   |
    +--------------------------------------------------+

TOOLS NEEDED:
  [ ] Bright flashlight
  [ ] Inspection mirror on stick
  [ ] Magnetic wand or strong magnet
  [ ] Mechanic's creeper (for underneath)
```

### Vehicle Search Locations

**Priority Areas** (most common hiding spots):

1. **OBD-II Port** (under driver's dashboard)
   - Look for plugged-in devices that aren't your own
   - Common OBD trackers: Bouncie, Vyncs, MOTOsafety

2. **Wheel Wells** (all four)
   - Feel inside plastic liner
   - Check metal surfaces
   - Magnetic trackers attach here

3. **Undercarriage**
   - Frame rails
   - Cross members
   - Exhaust heat shields
   - Use flashlight and mirror

4. **Bumpers**
   - Behind front bumper (accessible from below)
   - Behind rear bumper
   - Inside bumper cavity

5. **Trunk Area**
   - Spare tire compartment
   - Under trunk liner
   - Trunk hinges area

6. **Interior**
   - Under front seats
   - Under rear seats
   - Center console
   - Behind dashboard panels
   - Door panels

**Tools Needed**:
- Bright flashlight
- Inspection mirror on stick
- Magnetic wand or strong magnet
- Mechanic's creeper (for underneath)

### Room Sweep Basics

**Visual Inspection**:
1. Check all electrical outlets and power strips
2. Examine smoke detectors and carbon monoxide detectors
3. Inspect clocks (alarm clocks, wall clocks)
4. Check USB chargers and adapters
5. Look at picture frames and mirrors
6. Examine plants and decorative items
7. Check air fresheners and dispensers

**IR LED Detection** (for night vision cameras):
1. Darken the room completely
2. Use phone front camera (less IR filtering)
3. Scan slowly for purple/white glowing points
4. Night vision cameras emit IR that phones can see

**Lens Reflection Test**:
1. Turn off room lights
2. Use bright flashlight
3. Scan slowly - camera lenses reflect distinctively
4. Focus on objects facing beds, bathrooms, changing areas

**RF Detection**:
1. Use RF detector in sweep mode
2. Focus on 2.4 GHz band (most WiFi cameras)
3. Check 300-500 MHz (traditional audio bugs)
4. Note any unusual signals

### What to Look For

**Physical Indicators**:
- Small holes in objects (camera lens)
- Unusual placement of everyday objects
- Objects that seem out of place
- New items you don't recognize
- Devices with unexpected LEDs

**Electronic Indicators**:
- Unknown WiFi networks
- Strong signals from specific locations
- Interference on phone calls
- Unusual battery drain on your devices

**Behavioral Indicators**:
- Information leak (someone knows things they shouldn't)
- Unusual sounds (clicking, buzzing)
- Electronics behaving strangely

---

## 12. Known Limitations

### Passive Devices

The system **cannot detect**:
- Recording devices with no wireless transmission
- SD card-only cameras (no WiFi/BLE)
- Audio recorders without transmission
- Hardwired devices with no RF emission

**Mitigation**: Physical inspection and professional TSCM with NLJD (Non-Linear Junction Detector)

### Encrypted Transmissions

The system **cannot read content** of:
- Encrypted communications
- Proprietary protocols
- Frequency-hopping spread spectrum signals

**What We Can Detect**: Presence of device, approximate location, manufacturer (via OUI)

### Professional Equipment

Limitations with professional-grade surveillance:
- Low-probability-of-intercept (LPI) transmissions
- Burst transmission devices
- Store-and-forward devices (no real-time transmission)
- Satellite uplink devices
- Hardwired taps on communications lines

### Detection Range

BLE/WiFi detection range limitations:
| Signal Strength | Estimated Distance | Reliability |
|-----------------|-------------------|-------------|
| > -40 dBm | < 1m | Very High |
| -40 to -55 dBm | 1-5m | High |
| -55 to -70 dBm | 5-20m | Medium |
| -70 to -85 dBm | 20-50m | Low |
| < -85 dBm | > 50m | Very Low |

### RF Coverage

- The phone measures no RF spectrum. Without a Flipper Zero or a sniffer board, RF analysis is an inference from WiFi scan results (which Android throttles on sideload builds).
- The Flipper listens on 10 fixed frequencies in turn, about 1 s each; a short transmission on another frequency, or on one while the Flipper is elsewhere, is missed. The CC1101 cannot receive LoRa: the LoRaWAN listener profile measures energy only, and there are no LoRa tracker signatures.
- A noise-floor jamming report cannot tell a jammer from a broadband noise source next to the Flipper, and its thresholds have not been checked on air. A narrow jammer on one frequency is only caught by the held-carrier check.
- Sub-GHz recurrence is kept in memory only: a restart of the scanning service starts it afresh. It cannot tell a transmitter that follows you from one you carry.

### MAC Randomization

Modern devices use MAC address randomization:
- iOS randomizes MAC for scanning
- Android randomizes MAC for scanning
- Trackers rotate MACs approximately every 15 minutes

**System Approach**: Identification via:
- Manufacturer data in advertisements
- Service UUIDs
- Device name patterns
- Behavioral correlation

### False Positives

Common sources of false positives:
- Neighbor's smart home devices
- Coworkers with same commute
- Public transit WiFi
- Common consumer electronics
- Security conference attendees (hacking tools)

**Mitigation**:
- Location correlation (3+ distinct locations = strong indicator)
- Behavioral analysis
- Time-based pattern detection
- Cross-protocol correlation

---

## 13. Legal Reference

### GPS Tracker Laws

#### US v. Jones (2012)
- **Holding**: Attaching GPS tracker to vehicle constitutes a search under 4th Amendment
- **Requirement**: Law enforcement must obtain warrant
- **Impact**: Warrantless GPS tracking by police is unconstitutional

#### State Laws
Most states have laws against:
- Tracking someone without consent
- Stalking via electronic means
- Installing tracking device on another's vehicle

**Penalties**: Vary by state, can include felony charges

### Drone Regulations

#### FAA Remote ID Rule (Effective 9/16/2023)
- Most drones must broadcast Remote ID
- Information broadcast: Serial number, location, altitude, speed, operator location
- Exceptions: Very small drones (<250g), certain flying sites

#### Part 107 (Commercial)
- Registration required
- Remote pilot certificate required
- Cannot fly over people without waiver
- Visual line of sight required

#### Recreational Rules
- Registration required for drones >250g
- Cannot fly near airports
- Cannot fly over people
- Must maintain visual line of sight

### Bug/Wiretap Laws

#### Federal Wiretap Act (18 U.S.C. 2511)
- Illegal to intercept wire, oral, or electronic communications
- Exceptions: Consent of one party (federal) or all parties (some states)

#### State Laws
- **One-Party Consent States**: Recording legal if one party consents
- **Two-Party Consent States** (CA, FL, IL, MD, MA, MT, NH, PA, WA): All parties must consent

#### Video Voyeurism Prevention Act
- Federal law prohibiting recording in private spaces
- Applies to hidden cameras in bathrooms, changing rooms, etc.

### IMSI Catcher/Cell Site Simulator

#### Legal Framework
- DOJ policy requires warrant (except exigent circumstances)
- **Carpenter v. United States (2018)**: CSLI requires warrant
- State laws vary on cell-site simulator use

#### Non-Disclosure Agreements
- FBI requires local police to sign NDAs
- Cases have been dropped rather than reveal use
- Creates accountability challenges

### Jammer Laws

#### 47 U.S.C. Section 333
- Illegal to willfully or maliciously interfere with radio communications
- Applies to GPS, cellular, WiFi jammers
- Only federal government can authorize use

#### Penalties
- Fines up to $100,000+ per violation
- Criminal charges possible
- Equipment seizure

### Privacy Laws for Smart Home Devices

#### No Federal Comprehensive Privacy Law
- US lacks federal IoT privacy law
- State laws vary (California CCPA strongest)

#### Ring/Doorbell Considerations
- Recording public areas generally legal
- Audio recording laws vary by state
- Law enforcement access varies by policy

---

## Appendix A: Quick Reference Card

### Threat Level Indicators

| Level | Score | Description | Action |
|-------|-------|-------------|--------|
| CRITICAL | 90-100 | Confirmed active threat | Immediate action |
| HIGH | 70-89 | High probability threat | Investigate immediately |
| MEDIUM | 50-69 | Moderate concern | Monitor closely |
| LOW | 30-49 | Possible concern | Log and watch |
| INFO | 0-29 | Notable but not threatening | Awareness only |

### Emergency Contacts

| Situation | Contact |
|-----------|---------|
| Immediate danger | 911 |
| Domestic violence | 1-800-799-7233 |
| Stalking prevention | stalkingawareness.org |
| FCC jamming report | FCC Enforcement Bureau |
| FAA drone violation | https://www.faa.gov/uas/report |

### Quick Detection Checklist

- [ ] Check OBD-II port
- [ ] Inspect wheel wells
- [ ] Search vehicle undercarriage
- [ ] Scan for unknown BLE devices
- [ ] Scan for unknown WiFi networks
- [ ] Use Remote ID app for drones
- [ ] With a Flipper Zero connected, check the sub-GHz and jamming rows
- [ ] Document findings with photos/timestamps

---

*Document Version: 1.1*
*Based on the pattern tables (`data/model/DetectionPatterns*.kt`, `SsidPatterns.kt`, `BleNamePatterns.kt`), `data/model/Detection.kt`, `service/RfSignalAnalyzer.kt`, `service/SubGhzIdentityRecurrence.kt`, `scanner/flipper/`, `ai/correlation/BroadbandJammingRule.kt`, `detection/remoteid/`, `detection/tpms/` and `scanner/esp/`.*
*Last Updated: January 2026*
