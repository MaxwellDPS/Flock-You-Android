# WiFi Surveillance Detection System

## Table of Contents

1. [Overview](#1-overview)
2. [ALPR/Surveillance Camera Detection](#2-alprsurveillance-camera-detection)
3. [Police Technology Detection](#3-police-technology-detection)
4. [Forensics Device Detection](#4-forensics-device-detection)
5. [Rogue AP / Attack Detection](#5-rogue-ap--attack-detection)
6. [Hidden Camera Detection](#6-hidden-camera-detection)
7. [Surveillance Van Detection](#7-surveillance-van-detection)
8. [Threat Scoring System](#8-threat-scoring-system)
9. [Real-World Sources](#9-real-world-sources)
10. [Runbook: Responding to Detections](#10-runbook-responding-to-detections)
11. [Known Limitations](#11-known-limitations)
12. [Mitigation Advice](#12-mitigation-advice)

---

## 1. Overview

### WiFi-Based Surveillance Landscape

The WiFi Surveillance Detection system monitors for wireless networks associated with surveillance infrastructure, law enforcement equipment, forensics devices, and malicious access points. Modern surveillance devices frequently emit WiFi signals for configuration, data upload, or management purposes - creating a detectable signature.

### Device Category Hierarchy

```mermaid
graph TD
    subgraph SURVEILLANCE["Surveillance Devices"]
        ALPR["ALPR Cameras"]
        ALPR --> FLOCK["Flock Safety"]
        ALPR --> VIGILANT["Vigilant/Motorola"]
        ALPR --> ELSAG["ELSAG/Leonardo"]
        ALPR --> GENETEC["Genetec AutoVu"]

        POLICE["Police Technology"]
        POLICE --> AXON["Axon Body Cams"]
        POLICE --> MOTO["Motorola APX/V500"]
        POLICE --> L3["L3Harris Equipment"]
    end

    subgraph FORENSICS["Forensics Devices"]
        MOBILE["Mobile Extraction"]
        MOBILE --> CELLEBRITE["Cellebrite UFED"]
        MOBILE --> GRAYKEY["GrayKey/Grayshift"]
        MOBILE --> MAGNET["Magnet Forensics"]
        MOBILE --> MSAB["MSAB XRY"]
        MOBILE --> OXYGEN["Oxygen Forensics"]
    end

    subgraph ATTACKS["WiFi Attacks"]
        ROGUE["Rogue Access Points"]
        ROGUE --> EVIL["Evil Twin"]
        ROGUE --> KARMA["Karma Attack"]
        ROGUE --> DEAUTH["Deauth Flood (raw frames)"]
        ROGUE --> FORCED["Forced Disconnect / Reconnect"]
        ROGUE --> PINEAPPLE["WiFi Pineapple"]
    end

    subgraph COVERT["Covert Surveillance"]
        CAMERAS["Hidden Cameras"]
        CAMERAS --> HIKVISION["Hikvision"]
        CAMERAS --> DAHUA["Dahua"]
        CAMERAS --> SPYCAM["Spy/Pinhole Cams"]

        VANS["Surveillance Vans"]
        VANS --> MOBILE_HOTSPOT["Mobile Hotspots"]
        VANS --> FOLLOWING["Following Networks"]
    end

    style SURVEILLANCE fill:#ff6b6b,color:#000
    style FORENSICS fill:#cc5de8,color:#000
    style ATTACKS fill:#ffa94d,color:#000
    style COVERT fill:#69db7c,color:#000
```

### Types of Threats Detected

The system detects the following categories of WiFi-based threats:

| Category | Description | Threat Level |
|----------|-------------|--------------|
| **ALPR Cameras** | Automated License Plate Readers (Flock Safety, Vigilant, etc.) | Low-Critical (Critical only when the address agrees with the name) |
| **Police Technology** | Body cameras, radios, in-car systems (Axon, Motorola) | Medium-High |
| **Forensics Devices** | Phone extraction tools (Cellebrite UFED, GrayKey) | Critical |
| **Rogue Access Points** | Evil twin, Karma attacks, WiFi Pineapple | Low-High (a Pineapple's factory name: Critical) |
| **Forced Disconnects** | The phone's own link dropped repeatedly, or dropped and rejoined a copy of its network | Low-Critical |
| **Hidden Cameras** | Covert surveillance cameras in private spaces | Low-High |
| **Surveillance Vans** | Mobile surveillance units with hotspots | Low-High |
| **Following Networks** | Devices that track your movement across locations | Medium-Critical |

### Why This Matters

- **Privacy**: ALPR systems capture license plates of all passing vehicles 24/7
- **Location Tracking**: Your movements can be reconstructed from ALPR databases
- **Data Extraction**: Forensics devices can extract deleted data from phones
- **Network Security**: Rogue APs can intercept credentials and inject malware
- **Personal Safety**: Hidden cameras violate reasonable privacy expectations

### Implementation Files

All paths are relative to `app/src/main/java/com/flockyou/`.

- `detection/handler/WifiDetectionHandler.kt` - SSID pattern and MAC prefix matching, emergency-vehicle router names (`VehicleWifiRules`) and the user's watch list; produces `EnrichedDetectorData.WifiSsidMatch` for a match. Behaviour over time is not decided here: the scanning service feeds the same scan to `RogueWifiMonitor`
- `detection/handler/WifiNameOnlyRules.kt` - Names that are also ordinary words, and Flock names: which score they get with and without the maker's address
- `detection/handler/WifiApMobilityTracker.kt` - Where fleet-router BSSIDs were heard recently, to tell a moving router from a fixed one
- `service/RogueWifiMonitor.kt` - Anomaly types, state, constants and tables, `anomalyToDetection`, `applyThresholds`
- `service/RogueWifiEvilTwinDetection.kt`, `service/RogueWifiBssidSiblings.kt` - Evil twin evaluation, same-radio BSSID grouping, mesh exclusion
- `service/RogueWifiDisconnects.kt` - Repeated drops of the phone's own link and forced reconnection (`WifiDisconnectRules`, `WifiReconnectRules`)
- `service/RogueWifiAnomalyPipeline.kt` - What happens to an anomaly: matching stored row, insert / raise / re-sighting, alert decision (`WifiAnomalyStorePolicy`)
- `service/RogueWifiResighting.kt` - Refreshing a stored anomaly row when the same finding is reported again
- `service/RogueWifiNetworkAnalysis.kt`, `service/WifiFollowingScorer.kt` - Per-network checks, following-network analysis and reporting rule
- `service/WifiPlaceMemory.kt`, `service/WifiPlacePersistence.kt`, `data/repository/WifiPlaceSighting.kt` - Places each access point was heard at, kept across days and restarts
- `service/WifiInformationElements.kt` - Information elements of scan results (Android 11+): camera self-description and hardware comparison
- `service/RogueWifiHiddenCamera.kt` - Rating of a hidden-camera access point found in the platform scan (`HiddenCameraWifiRules`)
- `service/RogueWifiVehicleRules.kt` - Fleet / surveillance vehicle SSID and OUI rules (`VehicleWifiRules`)
- `service/RogueWifiSignal.kt` - Handling of missing signal readings (`WifiRssi`)
- `service/WifiRawFrameDetections.kt`, `service/WifiRawFrameReports.kt`, `scanner/monitor/` - Detectors that work on raw 802.11 frames (see [Raw-Frame Detections](#raw-frame-detections))
- `service/JoinedNetwork*.kt` - Checks on the network the phone is connected to
- `data/model/SsidPatterns.kt` - SSID patterns
- `data/model/DetectionPatterns.kt` and its `DetectionPatterns*.kt` table files - MAC OUI database and lookup
- `detection/config/DetectionConstants.kt`, `detection/config/ThresholdMapping.kt` - Thresholds and the mapping of the WiFi sliders

---

## 2. ALPR/Surveillance Camera Detection

Automated License Plate Recognition (ALPR) cameras continuously scan and record vehicle information. Many ALPR systems use WiFi for configuration and data upload.

### Flock Safety ALPR Data Flow

```mermaid
sequenceDiagram
    participant V as Vehicle
    participant C as Flock Camera
    participant CL as Flock Cloud
    participant DB as ALPR Database
    participant LE as Law Enforcement
    participant ICE as ICE/Federal

    V->>C: Vehicle passes camera
    Note over C: License plate captured<br/>Make/Model/Color identified<br/>Vehicle fingerprint recorded
    C->>CL: Data uploaded via LTE/WiFi
    CL->>DB: Stored with timestamp & GPS

    Note over DB: Default retention: 30 days<br/>Some agencies: 2+ years

    LE->>DB: Query plate number
    DB->>LE: Match history returned
    Note over LE: No warrant required

    ICE->>DB: Immigration query
    DB->>ICE: Travel patterns shared

    Note over DB: 2,000+ agencies<br/>20B+ monthly scans<br/>5,000+ communities
```

### Flock Safety

**The most common ALPR system in the United States with 5,000+ communities and 20+ billion monthly plate scans.**

#### SSID Patterns Detected

```kotlin
// From SsidPatterns.kt
"(?i)^flock-[0-9a-f]{6}$" // Setup network of a Flock camera (FLOCK_HEX_SSID)
"(?i)^flock[_-]?.*"      // Any other name starting with "Flock"
"(?i)^fs[_-](?=.*\\d).+" // FS prefix variant (must contain a digit)
"(?i)^falcon[_-]?.*"     // Falcon camera model
"(?i)^sparrow[_-]?.*"    // Sparrow compact model
"(?i)^condor[_-]?.*"     // Condor multi-lane model
```

The name alone is not enough for a high score, because most of these are ordinary words (`WifiNameOnlyRules`):

| Match | Score |
|---|---:|
| `Flock-` and six hex digits that are the end of the network's own address | 95 |
| Any of these names on a Flock address block (`B4:1E:52`, `50:29:4D`) | 90 |
| `Flock-` and six hex digits that do not match the address | 75 |
| `fs_...` name on another address | 50 |
| Other `flock...`, `falcon`, `sparrow` or `condor` name | 40 (35 on a randomized address) |
| Exactly "Flock" on an Espressif address (decoy of the ESP32 Marauder tool) | 20 |

#### What Flock Cameras Collect

| Data Type | Details |
|-----------|---------|
| License Plate | 100% capture rate at speeds up to 100 mph |
| Vehicle Make/Model | Identified automatically |
| Color | Vehicle color classification |
| Direction | Travel direction and timestamp |
| Vehicle Fingerprint | Bumper stickers, damage, modifications |
| GPS Coordinates | Precise camera location |

#### Law Enforcement Access

- **2,000+ police agencies** have direct database access
- No warrant required for law enforcement queries
- Data shared across Flock's nationwide network
- Some jurisdictions allow ICE access for immigration enforcement

#### ALPR Coverage Statistics

```mermaid
pie showData
    title Flock Safety Network Scale
    "Law Enforcement Agencies (2,000+)" : 2000
    "Communities Covered (5,000+)" : 5000
    "Monthly Scans (Billions)" : 20
```

#### Data Retention Policies

| Entity | Default Retention | Maximum |
|--------|-------------------|---------|
| Flock Default | 30 days | Configurable |
| HOA Customers | 30 days | 90+ days |
| Law Enforcement | Varies | 2+ years in some jurisdictions |

#### Resource: deflock.me

The community-maintained [deflock.me](https://deflock.me) project maps known Flock camera locations. Use this resource to:
- Check camera locations in your area
- Plan routes to avoid surveillance clusters
- Contribute sightings of new cameras

### Vigilant (Motorola Solutions)

Motorola's ALPR platform competes with Flock Safety.

#### Detection Patterns

```kotlin
"(?i)^vigilant[_-]?.*"   // Vigilant ALPR systems
```

#### Capabilities

- Similar license plate capture as Flock
- Integration with Motorola police technology ecosystem
- CommandCentral evidence management platform
- Nationwide law enforcement data sharing

### Other ALPR Systems

#### ELSAG

Leonardo (formerly Finmeccanica) ALPR systems used primarily by law enforcement.

```kotlin
"(?i)^elsag([ _-].*)?$"  // ELSAG as a whole token
"(?i)^rekor([ _-].*)?$"  // Rekor ALPR
```

#### Genetec AutoVu

```kotlin
"(?i)^(genetec[ _-]?)?(autovu|sharpv)([ _-].*)?$"  // AutoVu / SharpV (license plate reader)
"(?i)^genetec[_-]?.*"    // Genetec Security Center (generic surveillance)
"(?i)^autovu[_-]?.*"     // AutoVu (generic surveillance)
```

The first matching pattern in the list wins, so an AutoVu / SharpV name is reported as a license plate reader.

Enterprise video management with ALPR capabilities.

#### Generic ALPR Patterns

```kotlin
"(?i)^alpr[_-]?.*"       // Generic ALPR
"(?i)^lpr[_-]?cam.*"     // License Plate Reader
```

---

## 3. Police Technology Detection

### Motorola Equipment

Motorola Solutions is the dominant provider of public safety communications equipment.

#### APX Radios

```kotlin
"(?i)^apx[_-]?.*"        // APX Radio System
"(?i)^astro([_ -]?(25|p25|apx|radio|site|trunk).*|[_-][0-9a-f]{4,})"  // ASTRO Radio System (needs a radio keyword or hex suffix)
```

**Models**: APX 6000, APX 7000, APX 8000, APX NEXT

**WiFi Usage**:
- Firmware updates
- Configuration changes
- Key loading for encryption

**Capabilities**:
- Encrypted P25 voice communications
- GPS tracking
- Emergency alerts

#### Motorola Body Cameras

```kotlin
"(?i)^moto[_-]?(body|cam|radio|apx).*"   // Motorola police equipment
"(?i)^v[_-]?[35]00[_-]?.*"               // V300/V500 Body Cameras
"(?i)^watchguard[_-]?.*"                  // WatchGuard brand
```

**WiFi Usage**:
- Evidence upload to CommandCentral
- Firmware updates
- Configuration sync

### Axon Equipment

Axon Enterprise (formerly TASER International) dominates the body camera market.

#### Body Cameras

```kotlin
"(?i)^axon[_-]?.*"                         // General Axon equipment
"(?i)^(axon[_-]?(body|flex)|(body|flex)[_-]?[234](?![0-9])).*" // Axon Body/Flex, Body 2/3/4, Flex 2
"(?i)^taser[_-]?.*"                         // TASER devices
```

**Models**: Body 2, Body 3, Body 4, Flex 2

**WiFi Usage**:
- Evidence upload to Evidence.com cloud
- Live streaming (Axon Respond)
- Firmware updates

#### Axon Fleet (In-Car Cameras)

```kotlin
"(?i)^evidence[_-]?.*"   // Evidence.com sync
```

**Features**:
- Dash cameras with automatic incident recording
- Syncs with body cameras when officer exits vehicle
- WiFi bulk upload at station

#### Axon Signal Triggers

**Automatic Camera Activation**:
- Firearm drawn from holster
- TASER armed or deployed
- Vehicle siren/lights activated
- Vehicle crash detected
- Vehicle door opens

**Real-World Confirmation**:
- Strong signal suggests officer/vehicle within 30-50 feet
- Axon Signal devices activate ALL nearby body cameras
- Presence indicates active police engagement

### L3Harris

L3Harris Technologies manufactures advanced surveillance and communications equipment.

```kotlin
"(?i)^l3harris[_-]?.*"            // L3Harris equipment
"(?i)^stingray[_-]?.*"            // StingRay IMSI catcher
"(?i)^(hail|king|queen)storm[_-]?.*" // Hailstorm/Kingfish
"(?i)^(harris|xg)[_-]?[0-9]+.*"   // XG Radio series
```

#### Why Detection is Rare

**StingRay/IMSI Catchers are almost never detected via WiFi because**:
- Operational security is paramount
- Cell site simulators don't typically broadcast WiFi
- Equipment is classified/export-controlled
- Real StingRay use involves strict concealment

**If you see a "StingRay" SSID**:
- It's likely a joke/honeypot (common WiFi name prank)
- Could be training exercise or equipment testing
- Document time/location if concerned
- Real IMSI catchers affect your cellular service, not WiFi

---

## 4. Forensics Device Detection

Mobile forensics devices can extract data from locked phones, including deleted content. Detection near you may indicate device seizure risk.

### Forensics Device Proximity Response

```mermaid
flowchart TD
    DETECT["Cellebrite/GrayKey<br/>WiFi Detected"]

    DETECT --> CONTEXT{"Assess Context"}

    CONTEXT -->|"Police Station<br/>Court Building"| EXPECTED["Expected Location"]
    EXPECTED --> NORMAL["Normal - Proceed<br/>with Caution"]

    CONTEXT -->|"Border Crossing<br/>Airport CBP"| BORDER["Border Context"]
    BORDER --> RIGHTS["Know Your Rights"]
    RIGHTS --> BORDER_INFO["- No warrant required at border<br/>- Can refuse but may be detained<br/>- Consider travel device policy<br/>- Document interaction"]

    CONTEXT -->|"Random Public<br/>Location"| RANDOM["Unusual Location"]
    RANDOM --> ALERT["HIGH ALERT"]
    ALERT --> ACTIONS["- Do NOT unlock device<br/>- Power off phone (BFU mode)<br/>- Document detection<br/>- Leave area if possible<br/>- Consult attorney"]

    CONTEXT -->|"Your Workplace<br/>or Home"| CRITICAL["CRITICAL"]
    CRITICAL --> INVESTIGATE["Immediate Investigation<br/>Needed"]

    style DETECT fill:#cc5de8,color:#000
    style ALERT fill:#ff6b6b,color:#000
    style CRITICAL fill:#ff0000,color:#fff
    style BORDER fill:#ffa94d,color:#000
```

### Cellebrite UFED

**Universal Forensic Extraction Device - the industry standard for mobile forensics.**

#### SSID Patterns

```kotlin
"(?i)^cellebrite[_-]?.*"                    // Cellebrite
"(?i)^ufed[_-]?(touch|4pc|ultimate|premium)?.*" // UFED variants
"(?i)^(physical|logical)[_-]?analyzer.*"    // Analysis tools
```

#### Capabilities

| Extraction Type | What It Gets |
|----------------|--------------|
| Physical | Raw device image, deleted data recovery |
| Logical | Active files, databases, app data |
| Cloud | iCloud, Google, social media accounts |

**Extracted Data Includes**:
- All photos, videos, documents
- Text messages (including deleted)
- Call logs and voicemails
- App data (Signal, WhatsApp, Telegram)
- Passwords and authentication tokens
- Location history and GPS logs
- Browser history and bookmarks

#### Cost and Deployment

- **Price**: $15,000-$30,000+ per unit
- **Users**: Police, FBI, border agents, military, corporate security
- **Deployment**: Typically at stations/labs, but mobile deployment possible

#### Border Crossing Context

- Border agents can search devices without warrant
- "Consent" may be coerced at border crossings
- UFED is standard equipment at major ports of entry
- Consider travel mode / secondary device

### GrayKey (Grayshift)

**Specifically designed to crack iPhones.**

```kotlin
"(?i)^graykey[_-]?.*"    // GrayKey device
"(?i)^grayshift[_-]?.*"  // Grayshift company
```

#### iPhone Cracking Capabilities

- Can bypass screen locks on many iPhone models
- Brute-force passcode attacks
- Full filesystem extraction
- Founded by ex-Apple engineers

#### Detection Implications

- **Exclusively sold to law enforcement**
- **Price**: $15,000-$30,000 per unit
- Detection near you is **highly unusual**
- Strong signal suggests active forensic operation

### Other Forensics Tools

#### Magnet Forensics

```kotlin
"(?i)^magnet[_-]?(forensic|axiom|acquire).*"
```

- Magnet AXIOM: Cloud and device forensics
- Can recover data from cloud services

#### MSAB XRY

```kotlin
"(?i)^(msab|xry)[_-]?.*"
```

- Swedish mobile forensics company
- Used by law enforcement worldwide

#### Oxygen Forensics

```kotlin
"(?i)^oxygen[_-]?forensic.*"
```

- Oxygen Forensic Detective
- Mobile data extraction and analysis

---

## 5. Rogue AP / Attack Detection

The `RogueWifiMonitor` class implements sophisticated detection of WiFi-based attacks.

### Rogue AP Detection State Diagram

```mermaid
stateDiagram-v2
    [*] --> SCANNING: App Launched

    SCANNING --> AP_DETECTED: New AP Found
    AP_DETECTED --> ANALYZING: Check Patterns

    ANALYZING --> LEGITIMATE: Passes All Checks
    ANALYZING --> SUSPICIOUS: Some Indicators
    ANALYZING --> CONFIRMED_THREAT: Multiple Indicators

    LEGITIMATE --> SCANNING: Continue Monitoring

    SUSPICIOUS --> MONITORING: Track Behavior
    MONITORING --> ANALYZING: Re-evaluate
    MONITORING --> CONFIRMED_THREAT: Evidence Accumulates

    CONFIRMED_THREAT --> ALERT_USER: Immediate Notification
    ALERT_USER --> TRACKING: Log & Monitor
    TRACKING --> SCANNING: Threat Departs

    note right of ANALYZING
        Checks performed:
        - SSID pattern matching
        - OUI verification
        - Signal analysis
        - Security type
        - Evil twin detection
    end note

    note right of CONFIRMED_THREAT
        Threat types:
        - Evil Twin
        - Karma Attack
        - Deauth Flood (raw frames only)
        - Forced Disconnect / Reconnect
        - Known Malicious Device
    end note
```

### Evil Twin Attack Flow

```mermaid
sequenceDiagram
    participant A as Attacker
    participant E as Evil Twin AP
    participant V as Victim Phone
    participant L as Legitimate AP
    participant S as Sensitive Service

    Note over A,L: Attack Setup Phase
    A->>E: Configure fake AP<br/>Same SSID as target
    A->>E: Set stronger signal<br/>or position closer

    Note over A,L: Deauth Attack (Optional)
    A->>L: Send deauth frames
    L--xV: Connection disrupted

    Note over E,V: Connection Hijack
    V->>V: Searches for known networks
    V->>E: Auto-connects to<br/>"strongest" signal
    E->>A: Victim connected!

    Note over E,S: Traffic Interception
    V->>E: HTTPS request to bank
    E->>A: Log credentials
    E->>S: Forward request
    S->>E: Response
    E->>V: Modified response

    Note over V: Victim believes<br/>connection is secure

    Note over A: Attacker captures:<br/>- Usernames/Passwords<br/>- Session tokens<br/>- Personal data
```

### Evil Twin Detection

**Same SSID from different MAC addresses with suspicious signal patterns.**

#### How It Works

```kotlin
// From RogueWifiMonitor.kt
internal const val EVIL_TWIN_SIGNAL_DIFF_THRESHOLD = 15 // dBm
internal const val EVIL_TWIN_NEW_AP_AGE_MS = 15 * 60_000L
internal const val EVIL_TWIN_LATE_AP_WATCH_MS = 2 * 60 * 60_000L
```

The detector (`evaluateEvilTwin` in `RogueWifiEvilTwinDetection.kt`) looks at all access points of one SSID in the current scan, in this order:
1. Merges the virtual BSSIDs of one radio (skipped for names shared by design). A near-copy address that does not behave like the same radio is reported here: HIGH (85) with a security downgrade, MEDIUM (65) for a channel mismatch together with a late appearance
2. **Security downgrade** (`reportSecurityDowngradeTwin`): the name has a protected access point and an open or WEP one in the same scan. This runs for every name, before any exemption: a public or default name, a mesh, or a shared vendor prefix does not explain two security levels under one name. HIGH (85) when the weak access point arrived more than 15 minutes after the oldest protected one, or is received stronger than every protected one, and the name is not shared by design; otherwise MEDIUM (65)
3. Names shared by design stop here: public and carrier hotspot names matched as whole names ("xfinitywifi", "attwifi") or a venue brand followed by words without digits ("Marriott Bonvoy"), and bare router or camera product names ("eero", "orbi", "ring"). Never a substring: a per-household default such as "Verizon_7XKQ9P", "ATT3xK9" or "UniFi-Smith" is a private network and goes through the checks below
4. Groups BSSIDs by device (dual-band/tri-band routers); one device stops here
5. Finds late arrivals: access points first heard here more than 15 minutes after the name's oldest one ("first heard here" is the earlier of this run's history and the place memory, so a twin already running when the user walked in is still a newcomer next to access points heard here on an earlier day), and within the last 2 hours (`lateArrivals`). Only when there is none are sets of one vendor prefix and sets with many vendors (more than 70% distinct OUIs and at least 3 vendors) skipped
6. Skips likely mesh networks (an open/WEP access point next to a protected one, or a late one with a vendor prefix the established ones do not use, is never excused as a mesh node), and sets of 3 or more access points each seen at most twice
7. Compares the strongest and weakest measured signal: the difference must exceed the base threshold plus 5 (20 dB), or plus 15 (30 dB) when there are 3 or more device groups. A late newcomer is reported without that gap when its vendor is new to the name (no established access point uses its prefix, the phone has not joined the name through that vendor before, and its information elements do not match an established one) or when it is received at least 15 dB stronger than every established access point. A late same-prefix node that strong also counts as an outsider in the mesh check of step 6

With a late arrival, the suspect is a late access point of a new vendor prefix, else the newest late one. HIGH (85) when it has a vendor prefix the established access points do not use, or its WPS manufacturer differs (see [Information elements](#information-elements)), and it is received stronger than the established ones, either at or above the "strong signal" slider (default -50 dBm) or on the same channel as an established access point; otherwise MEDIUM (65), also for a same-prefix node that is much stronger. Without any arrival order (all first seen together) it is reported only while an access point has been seen fewer than 5 times: MEDIUM (60) when two addresses are near copies, otherwise LOW (35), because a router with another vendor's extender looks the same. While the phone has been in the current place for less than 2 minutes, a late arrival below HIGH and a copied address without a security downgrade are LOW (35): when passing through, the order of first sightings says little.

The rating is then limited by whether the network matters to this phone and whether the suspect could lure it (`twinRating`). "Received stronger" in the rules above means by at least 6 dB (`TWIN_STRONGER_MARGIN_DB`):
- **A network the phone was never seen joining**: never HIGH. A security downgrade or copied address is at most MEDIUM and a late arrival LOW; access points first seen together, names shared by design and a suspect weaker than -75 dBm (`TWIN_MIN_LURE_RSSI`) are not reported
- **A network the phone has joined**: every finding is kept, but HIGH becomes MEDIUM when the suspect is weaker than -75 dBm
- When joined networks are not being remembered, nothing is lowered

#### Detection Criteria

| Indicator | What It Means |
|-----------|---------------|
| Same SSID, one AP protected and one open/WEP | Credential-capture twin offering the name without a passphrase |
| Same SSID, different BSSID | Multiple APs with same name |
| Signal strength difference > 20 dB (30 dB with 3+ device groups) | Different physical locations |
| AP first seen 15+ minutes after the network's other APs | Newcomer impersonating an established network |
| Different hardware profile (Android 11+) | The newcomer copied the name or prefix, not the hardware |
| Same BSSID with weaker security | Copied address offering an open or downgraded copy |

#### False Positive Reduction

The system accounts for:
- Dual-band routers (2.4GHz + 5GHz + 6GHz)
- Mesh networks (Eero, Google WiFi, etc.)
- Enterprise deployments with multiple APs
- OUI similarity analysis for related devices

#### Information Elements

On Android 11+ the app reads the information elements Android hands out with each scan result (`WifiInformationElements.kt`; no extra scan, nothing transmitted): HT (id 45), VHT (191) and HE (255, extension 35) capabilities, and vendor elements (221), from which it takes the chipset vendor OUIs and the WPS manufacturer, model, device name and device category. Two access points of one name on the same band are compared on these (`WifiIeTwinRules`); a value one of them does not carry is "not known", never a difference. The comparison is used by the late-arrival evil twin rule and by forced reconnection, and the same elements feed hidden-camera detection (section 6).

### Karma Attack Detection

**AP responding to all probe requests, impersonating any network your device asks for.**

#### Detection Method

```kotlin
WifiAnomalyType.KARMA_ATTACK  // Detection type
```

The platform WiFi scan cannot see probe responses, so karma detection needs a raw-frame source (see [Raw-Frame Detections](#raw-frame-detections)) or a connected Flipper Zero reporting it. From raw frames (`KarmaResponderDetector`), a karma responder is reported when:
- One BSSID sends probe responses for 3 or more different network names within 60 seconds (`KARMA_MIN_SSIDS`, `KARMA_WINDOW_MS`): MEDIUM confidence
- The same with 8 or more names (`KARMA_HIGH_SSIDS`): HIGH confidence

The app does not compare the names against the user's saved networks.

#### WiFi Pineapple Detection

```kotlin
"(?i)^(pineapple|hak5|wifi[_-]?pineapple).*"
```

Common tool for Karma attacks - detected via SSID pattern. Only the factory form (`Pineapple_` and four hex digits) keeps the pattern's score of 90; any other matching name is MEDIUM (50), because "Pineapple Cafe" matches too.

### Deauth Attack Detection

**The phone alone never reports a deauth attack.** A phone that is not in monitor mode cannot see deauthentication frames. `DEAUTH_ATTACK` (`WIFI_DEAUTH_ATTACK`) is reported only from real frames: counted by a raw-frame source (monitor mode or an ESP32 USB sniffer, `reportDeauthFlood` in `service/WifiMonitorSubsystem.kt`), or a deauth alert from the Flipper Zero WiFi board's WIPS. Without frames the app reports what it measured on its own link, `FORCED_DISCONNECTS` and `FORCED_RECONNECT` (both stored as `WIFI_FORCED_DISCONNECT`), and says that no deauthentication frame was observed. All of them share the toggle `WifiPattern.DEAUTH_DISCONNECT`.

#### Repeated Disconnects

```kotlin
// From RogueWifiDisconnects.kt (WifiDisconnectRules)
const val WINDOW_MS = 60_000L
const val MIN_DISCONNECTS = 3
const val STORM_DISCONNECTS = 5
const val GOOD_SIGNAL_DBM = -75
```

Every CONNECTED to DISCONNECTED edge of the phone's link is recorded with the link's last signal (switching WiFi off does not count). With 3 or more drops within 60 seconds:

| Evidence | Level | Score |
|---|---|---:|
| 3+ drops | LOW | 35 |
| 3+ drops at -75 dBm or better, or 5+ drops | MEDIUM | 55 |
| 3+ drops at good signal and an evil twin of the same name, itself rated MEDIUM or higher, in the last 10 minutes, or deauthentication frames counted for this network by a raw-frame receiver | HIGH | 75 |

#### Forced Reconnection

A drop followed within 2 minutes by rejoining the same SSID is checked by `WifiReconnectRules`. It is considered only when the access point after the drop is a different device (not another radio of the same router) or the security is weaker. Points:

| Evidence | Points |
|---|---:|
| Same name is now open or WEP | 50 |
| Same name with weaker (still encrypted) security | 20 |
| New access point not heard before the last 15 minutes while the old one has been known longer, and never joined before | 25 |
| New access point's vendor prefix differs | 10 |
| New access point's hardware profile differs (information elements, same band) | 10 |
| Link dropped at -75 dBm or better | 15 |
| Evil twin of this name reported at MEDIUM or higher in the last 10 minutes | 25 |
| Deauthentication frames for this network counted by a raw-frame receiver | 30 |
| 3 or more drops in the last minute | 10 |

20+ points is LOW (35), 40+ MEDIUM (58), 65+ HIGH (78), 90+ CRITICAL (92). CRITICAL also needs evidence that does not come from the phone's own link (an evil twin report or captured frames). Below 20 points it is roaming and not reported. "Never joined before" comes from the joined-network store (see [Joined-Network Checks](#joined-network-checks)).

#### Counting Real Deauthentication Frames

With a raw-frame source (see [Raw-Frame Detections](#raw-frame-detections)) the frames themselves are counted (`DeauthFloodDetector` in `scanner/monitor/MonitorObservations.kt`):

```kotlin
const val WINDOW_MS = 10_000L
const val MIN_FRAMES = 10   // reported
const val HIGH_FRAMES = 64  // high confidence
```

10 or more deauthentication or disassociation frames for one BSSID are reported as a deauth flood (MEDIUM confidence), 64 or more as HIGH confidence. Frames arrive in 10-second batches and two consecutive batches are added up, so the count covers up to 20 seconds. Retransmissions are not counted. The report lists how many frames were addressed to every device, how many devices were targeted individually, and the reason codes.

#### Attack Pattern

1. Attacker sends deauthentication frames
2. Your device disconnects from legitimate AP
3. Your device auto-reconnects to strongest signal
4. Attacker's evil twin has stronger signal
5. You connect to malicious network

---

## 6. Hidden Camera Detection

The system detects WiFi networks from surveillance cameras that may be hidden in private spaces.

### Hidden Camera Search Flowchart

```mermaid
flowchart TD
    START["Enter Private Space<br/>(Hotel, Airbnb, etc.)"]

    START --> WIFI["Scan WiFi Networks"]
    WIFI --> SSID{"Suspicious SSID?"}

    SSID -->|"cam, ipc, p2p,<br/>spy, hidden"| CHECK_OUI["Check MAC OUI"]
    SSID -->|"Normal SSID"| CHECK_OUI

    CHECK_OUI --> OUI{"Known Camera<br/>Manufacturer?"}

    OUI -->|"Hikvision, Dahua,<br/>Wyze, Reolink"| HIGH_ALERT["Camera Possibly Nearby"]
    OUI -->|"Unknown OUI"| LOW_ALERT["Monitor Signal<br/>Strength"]

    HIGH_ALERT --> LOCATE["Walk Room to<br/>Find Strongest Signal"]
    LOW_ALERT --> LOCATE

    LOCATE --> PHYSICAL["Physical Search"]

    PHYSICAL --> COMMON["Check Common Locations"]
    COMMON --> SMOKE["Smoke Detectors"]
    COMMON --> CLOCK["Clocks & Frames"]
    COMMON --> OUTLET["Outlets & Chargers"]
    COMMON --> MIRROR["Behind Mirrors"]
    COMMON --> HOLES["Tiny Holes in Walls"]

    SMOKE & CLOCK & OUTLET & MIRROR & HOLES --> IR["IR Detection"]

    IR --> PHONE["Use Phone Camera<br/>to Detect IR LEDs"]
    PHONE --> RF["RF Detection Sweep"]

    RF --> FOUND{"Camera Found?"}

    FOUND -->|"Yes"| DOCUMENT["Document with Photos"]
    DOCUMENT --> REPORT["Report to Management<br/>& Police"]
    REPORT --> LEAVE["Leave & Demand Refund"]

    FOUND -->|"No"| CONTINUE["Continue Monitoring<br/>During Stay"]

    style HIGH_ALERT fill:#ff6b6b,color:#000
    style DOCUMENT fill:#ffa94d,color:#000
    style REPORT fill:#cc5de8,color:#000
```

### Common OUIs (MAC Address Prefixes)

```kotlin
// From RogueWifiMonitor.kt - HIDDEN_CAMERA_OUIS set

// Hikvision (world's largest surveillance camera maker)
"B4:A3:82", "44:19:B6", "54:C4:15", "28:57:BE",
"C0:56:E3", "4C:BD:8F", "18:68:CB", "C4:2F:90"

// Dahua (second largest, Chinese state-linked)
"E0:50:8B", "3C:EF:8C", "4C:11:BF", "A0:BD:1D",
"90:02:A9"

// Other camera and camera-module makers (registrant as in the IEEE registry)
"00:18:AE"  // TVT CO.,LTD (DVRs and cameras)
"7C:DD:90"  // Shenzhen Ogemray Technology (IP camera WiFi modules)
"E8:AB:FA"  // Shenzhen Reecam Tech
"48:02:2A"  // B-Link Electronic (WiFi modules used in mini cameras)
"EC:71:DB"  // Reolink Innovation
"9C:8E:CD"  // Amcrest Technologies

// Consumer brands often found in unauthorized placement
"2C:AA:8E", "D0:3F:27"  // Wyze Labs
"78:8B:2A"              // Zhen Shi Information Technology (listed as YI cameras)
```

This is the full set, `HIDDEN_CAMERA_OUIS` in `RogueWifiMonitor.kt`. Every entry was checked against the bundled IEEE registry (`assets/oui.csv`), and only makers of cameras or camera modules are kept, because an OUI match alone marks the access point as a possible camera. Removed after that check: prefixes not in the registry (`AC:B7:4D`, `00:62:6E`), and general-purpose vendors whose products are mostly not cameras: Espressif (`5C:CF:7F`, `60:01:94`, `A4:7B:9D`, `24:0A:C4`, `84:F3:EB`, `B0:A7:32`), MediaTek (`00:0C:43`), Quantenna (`00:26:86`), Xiaomi (`64:09:80`, `F8:A4:5F`), Nexxt Solutions (`C0:25:67`), Cisco-Linksys (`00:12:17`), NETGEAR (`B0:B9:8A`), Samsung (`00:E0:64`), Apple (`00:1C:B3`) and, earlier, Intel (`D4:D2:52`, laptop WiFi cards).

### SSID Patterns

```kotlin
// From RogueWifiMonitor.kt - HIDDEN_CAMERA_SSID_PATTERNS

// Generic camera naming
"(?i)^(hd|ip|wifi)?[-_]?cam(era)?[-_]?[0-9a-f]*$"
"(?i)^(spy|nanny|hidden|covert|mini|pinhole)[-_]?cam$NOT_ANOTHER_WORD.*"  // not "MiniCampus"

// Brand-specific defaults
"(?i)^(yi|wyze|blink|ring|arlo|nest|eufy)([-_ ].*)?$"   // brand as a whole token
"(?i)^((ezviz|hikvision).*|hik([-_ ].*|[0-9].*)?)$"
"(?i)^(dahua.*|ipc([-_ ].*|[0-9].*)?)$"
"(?i)^dh[-_ ]?((ipc|nvr|xvr|dvr|hac|sd).*|(?=([a-z]*[0-9]){4})[0-9a-z]{4,})$"  // product word or serial number

// Common default SSID formats
"(?i)^ipc[-_]?[0-9a-f]{6,}$"       // IPCamera defaults
"(?i)^p2p[-_]?[0-9a-f]+$"          // P2P camera protocol
"(?i)^wificam[-_]?[0-9a-f]*$"      // WiFi camera defaults

// Disguised camera SSIDs
"(?i)^(clock|smoke|outlet|charger)[-_]?cam.*"
```

This is an excerpt of `HIDDEN_CAMERA_SSID_PATTERNS`. A match on these tables or on `HIDDEN_CAMERA_OUIS` puts the network on the monitor's suspicious-networks list and is also stored as a detection (device type `HIDDEN_CAMERA`, method `WIFI_HIDDEN_CAMERA`). The rating is `HiddenCameraWifiRules` in `service/RogueWifiHiddenCamera.kt`:

| Match | Level | Score |
|---|---|---:|
| Camera-maker OUI only | LOW | 35 |
| Generic setup-mode or smart-home name only (`GENERIC_SSID_PATTERNS`: `setup-...`, `config-...`, `direct-...`, `device-setup` / `iot-setup`, `smartlife-...`, `tuya...`, `usb-...` / `adapter-...` / `hub-...`, `p2p-...`, `ring` / `nest`) | LOW | 35 |
| Consumer home-camera brand name (`arlo`, `blink`, `wyze`, `eufy`, `yi`), recorded as a home camera | LOW | 35 |
| Descriptive name without any digit ("Security Cam"), or a camera-like name the same maker's hardware sends on two bands | LOW | 35 |
| Any other camera name | MEDIUM | 55 |
| Any name in these tables on a camera-maker OUI | MEDIUM | 65 |

Not reported: a `setup-...` name on the address of an ISP gateway or a Google home device (`GATEWAY_SETUP_OUIS`), and names of appliances or businesses that share a brand word ("eufy RoboVac", "Blink Fitness") unless on a camera-maker OUI.

It is never HIGH, so it does not notify (the service notifies for HIGH and CRITICAL WiFi anomalies only); it is stored and shown in the history. A device (the bands of one router or the nodes of one mesh count as one) is reported at most once per 30 minutes, sooner only with a higher rating. A network that the signature database already matches (SSID pattern or MAC prefix in `DetectionPatterns`) is not reported a second time by the monitor: `WifiDetectionHandler` stores it from the SSID patterns in `SsidPatterns.kt` (device type `HIDDEN_CAMERA`, method `SSID_PATTERN`):

```kotlin
"(?i)^(ipc|ipcam|ip[_-]?cam(era)?)[_-]?[0-9a-f]*$"       // score 70
"(?i)^(wifi[_-]?cam|wificam)[_-]?[0-9a-f]*$"             // score 70
"(?i)^p2p[_-]?[0-9a-f]+$"                                // score 65
"(?i)^(spy|nanny|hidden|covert|pinhole)[_-]?cam.*"       // score 85
"(?i)^(clock|smoke|outlet|charger|usb)[_-]?cam.*"        // score 80
```

#### Camera Self-Description (Android 11+)

An access point can say what it is in its WPS element (see [Information Elements](#information-elements)). `WifiIeCameraRules` in `service/WifiInformationElements.kt` reports this as `HIDDEN_CAMERA` (method `WIFI_HIDDEN_CAMERA`, toggle `WifiPattern.HIDDEN_CAMERA_WIFI`), whatever the network is called:

| Evidence | Level | Score |
|---|---|---:|
| Declares itself a camera: WPS device category Camera, or a WPS string containing the word camera (`IP Camera`, `IPC`, `WebCam`, `CCTV`) | MEDIUM | 60 |
| Digital still camera category, a camera maker named in a WPS string, or a vendor element registered to a camera maker | LOW | 35 |

It is not reported when the network name already made it a MEDIUM camera finding, and it is reported at most once per 30 minutes per device, sooner only with a higher rating. Like the other hidden-camera ratings it is never HIGH. These are the device's own claims; a device can send any description.

### Airbnb/Hotel Context

**Where to Check**:
- Hotel rooms, Airbnbs, rental properties
- Changing rooms, bathrooms
- Behind mirrors, in smoke detectors
- Clocks, picture frames, electrical outlets

**Legal Context**:
- Recording in private spaces without consent is **illegal**
- Hotels/landlords are liable for hidden cameras
- Report to police if found

---

## 7. Surveillance Van Detection

### Following Network Patterns

The system tracks networks that appear at multiple of YOUR locations.

#### Detection Algorithm

```kotlin
// From ThresholdMapping.kt (built-in values, moved by the WiFi sliders)
const val WIFI_BUILTIN_TRACKING_DURATION_MS = 300_000L  // 5 minutes
const val WIFI_BUILTIN_MIN_SIGHTINGS = 3

// From RogueWifiMonitor.kt: minimum distance before reporting (configurable)
var minTrackingDistanceMeters: Double = 1609.0  // 1 mile default

// From WifiFollowingScorer.kt
const val REPORT_MIN_CONFIDENCE = 60f
const val REAPPEARANCE_MIN_SEPARATION_M = 500.0
const val EPISODE_GAP_MS = 5 * 60_000L
```

The evidence for one access point is its sightings of the last hour plus its remembered places from before (see [Place Memory](#place-memory)). A network is analysed once it has the minimum number of sightings (3 by default). It is reported (`WifiFollowingScorer.shouldReport`) only when all of these hold:
- the user travelled at least `minTrackingDistanceMeters` while it was seen
- following confidence is at least 60
- it was seen at 3 or more distinct locations (100 m apart), or at 2 when it reappeared elsewhere: lost for more than 5 minutes and next heard at least 500 m away, at a place where it had not been heard before (a gap under 6 hours that the user drove through does not count)
- two of its sightings are at least 500 m apart after subtracting both position errors (a fixed access point is not heard that far)
- false-positive likelihood is not above 70 while confidence is below 80
- when it was heard at vehicle speed, it outlasts a shared road (`outlastsSharedRoad`): 30 minutes together, there again after a stop, or 3 turns taken with the user

A position counts as a place only when it can carry the evidence (`trustedPlaces`): two or more sightings there, one fix accurate to 25 m, or another sighting within 150 m.

A network with a factory car-hotspot name (`MBUX`, `myGMC`, `Kia_...`, `Hotspot...` and similar, `CAR_HOTSPOT_SSID_PATTERNS`) is held back until it has stayed with the user for 30 minutes (heard through at least half of that time) or disappeared and come back: a car in the same traffic shares the user's path by construction. Access points the phone has joined are skipped (the user's own travel router, car or tethering peer); what a joined network does is covered by the joined-network checks. A reported network is re-reported at most every 10 minutes, or at once at a higher rating, which refreshes the stored row.

The reported confidence level follows the following-confidence score: 85+ CRITICAL, 70+ HIGH, otherwise MEDIUM (nothing below 60 is reported). CRITICAL is held at HIGH while all the evidence comes from one unbroken ride or from a fast road. A car's own hotspot (a factory car-hotspot name, or a `DIRECT-xy-Car` group) is held at MEDIUM while both are true (`carInTrafficCapApplies`): it is rated higher once it stays an hour, through a stop or through 3 turns. A strong, steady signal is never held at MEDIUM.

#### Place Memory

`WifiPlaceMemory` keeps, per BSSID, the places where the phone heard it (the user's position, not the access point's), one entry per place at least 150 m from the others, at most 40 places per BSSID and 6,000 BSSIDs in memory. It is stored in the encrypted database (table `wifi_place_sightings`, schema 16), so a network heard at home one day and at work the next is recognised, also after a restart. The table holds at most 30,000 rows and keeps them for the user's retention period or 30 days, whichever is shorter. Nothing is written in ephemeral mode or with "store location with detections" off; the rows are deleted with the detection history and are not part of any export.

The WiFi threshold sliders (`WifiThresholds` in `data/DetectionSettings.kt`) default to: minimum signal for alert -70 dBm, strong signal -50 dBm, tracking duration 5 minutes, minimum sightings 3, minimum tracking distance 1609 m. `ThresholdMapping.wifi` moves the built-in values by the same amount (signal) or proportion (duration, sightings) as the slider is moved from its default, so default sliders reproduce the built-in constants.

#### Following Network Analysis

The `FollowingNetworkAnalysis` data class computes:

| Metric | Description |
|--------|-------------|
| `sightingCount` | Number of times network detected |
| `distinctLocations` | Different locations where seen |
| `pathCorrelation` | Share of the travelled distance during which the network stayed in range (0-1) |
| `totalDistanceTraveledMeters` | Distance user traveled while followed |
| `signalTrend` | STABLE, APPROACHING, DEPARTING, ERRATIC |
| `vehicleMounted` | Movement suggests vehicle |
| `possibleFootSurveillance` | Slower, closer movements |
| `followingConfidence` | Overall confidence score (0-100%) |

### SSID Characteristics

```kotlin
// From RogueWifiVehicleRules.kt (VehicleWifiRules)

// Fleet-router vendor default SSIDs: MEDIUM on their own, HIGH with a vendor MAC or movement
"(?i)^mp70[-_]?[0-9a-f]+$"              // Sierra Wireless MP70
"(?i)^ibr[-_]?[0-9]+.*"                  // Cradlepoint IBR series
"(?i)^aer[0-9]{4}[a-z]?-[0-9a-f]{3}(-5g)?$"  // Cradlepoint AER series
"(?i)^airlink[-_]?[0-9a-f]+$"           // Sierra Wireless AirLink
"(?i)^cradlepoint[-_]?[0-9a-f]+$"       // Cradlepoint default SSID
"(?i)^rv50[-_]?[0-9a-f]+$"              // Sierra Wireless RV50
"(?i)^es450[-_]?[0-9a-f]+$"             // Cradlepoint ES450

// Bland numbered vehicle / unit names: weak on their own
"(?i)^(van|unit|car|truck)[-_]?[0-9]{2,4}$"
"(?i)^(vehicle|veh)[-_]?[0-9]{2,4}$"
"(?i)^fleet[-_]?[0-9]{1,4}$"
"(?i)^mobile[-_]?(command|unit)[-_]?[0-9]+$"
"(?i)^field[-_]?unit[-_]?[0-9]+$"
"(?i)^(service|utility|maint)[-_]?[0-9]{3,5}$"
"(?i)^tech[-_]?[0-9]{3,5}$"
```

**Important**: Real surveillance operations use **bland, generic names** - NOT "FBI_Van"! Joke names ("FBI Van", "Surveillance Van" and similar, `JOKE_SURVEILLANCE_SSID_PATTERNS`) are skipped.

A name alone never gives HIGH (`VanVerdict.supportedBeyondName`, `RogueWifiVehicleRules.kt`). HIGH, which is also the level that notifies, needs something besides the network name:
- a fleet-router vendor MAC;
- the access point seen at points at least 1000 m (`MOBILE_MIN_SPREAD_M`) and 5 minutes apart, from the recent sightings or the stored place memory, and for longer than a shared road explains (30 minutes, a stop, or 3 turns), meaning it travels with the user;
- recurring places: heard at 2 or more places at least 1000 m apart on occasions at least 6 hours apart (`recurringPlaces`, from the place memory, so this holds across days);
- arrived and stayed, together with a fleet-router default name: the phone had been in one place for at least 10 minutes before the access point appeared, it has stayed at least 10 minutes, and it was seen 3 or more times at -75 dBm or better (`arrivalEvidence`).

A bland numbered name whose only support is that it arrived and stayed is MEDIUM (score 55): a neighbour's car hotspot does the same every evening. A vendor default SSID on its own is MEDIUM and stored without a notification, because the same routers sit in shops, buses and kiosks. A bland numbered name on its own, or a fleet-router vendor OUI on its own, is recorded at LOW: score 35 for a name only (30 on a randomized MAC or on the address of a car-infotainment maker), 40 for a fleet-router OUI only. The factory names of fixed-site router models (Cradlepoint IBR200 / IBR600 and AER) are LOW (40) even on the maker's MAC, unless movement, recurring places or arrival supports them. A network the phone has joined is not reported as a van. Police / fire / EMS agency names, and a vehicle-grade router default name on its maker's MAC, are reported by `WifiDetectionHandler` as emergency vehicles (`emergencyVehicleVerdict`); the latter is not also reported as a van. An agency name is HIGH (75) with a fleet-router MAC or 1000 m of movement, MEDIUM (50) on the name alone and LOW (35) on a randomized MAC; department acronyms ("SDFD", "OPD 3484") count only on a fleet-router MAC. The vehicle-grade router default name is MEDIUM (55), since buses and commercial fleets carry the same models, and HIGH (75) when it travels with the user. It is LOW (40) when the phone also heard it at least 20 hours earlier within 1000 m of the same spot and never further away (`isFixedSite`): probably roadside equipment. This needs stored positions, and reaches back only as far as the retention period (3 days by default, at most 30). (In v0.0.16 only, a vendor default SSID alone was HIGH and notified; v0.0.17 corrected that.)

### Signal Mapping

To locate the source of a suspicious network:

1. Walk around the area with the app
2. Note where signal is strongest
3. Look for vehicles with:
   - Running engines (for equipment power)
   - Tinted windows
   - Unusual antennas
   - No company markings
   - Occupants waiting

---

## 8. Threat Scoring System

### Detection Decision Flowchart

```mermaid
flowchart TD
    SCAN["WiFi Network in Scan"]

    SCAN --> RSSI{"Measured signal below<br/>RSSI threshold?"}
    RSSI -->|"Yes"| DROP["Ignored"]
    RSSI -->|"No / signal unknown"| RATE{"Same BSSID reported<br/>within rate limit?"}
    RATE -->|"Yes"| DROP
    RATE -->|"No"| SSID_CHECK{"SSID matches<br/>a pattern?"}

    SSID_CHECK -->|"Yes"| SSID_SCORE["Score = pattern threatScore,<br/>lower for a name-only match<br/>Method SSID_PATTERN"]
    SSID_CHECK -->|"No"| OUI_CHECK{"MAC OUI in<br/>database?"}

    OUI_CHECK -->|"Yes"| OUI_SCORE["Score = OUI threatScore<br/>(fleet-router OUI alone: 40)<br/>Method MAC_PREFIX"]
    OUI_CHECK -->|"No"| NONE["No pattern detection"]

    SSID_SCORE --> LEVEL
    OUI_SCORE --> LEVEL

    SCAN --> ROGUE["RogueWifiMonitor<br/>(evil twin, following,<br/>surveillance van)"]
    ROGUE --> ANOM["Anomaly: level from<br/>anomaly confidence"]

    LEVEL{"Score to<br/>Threat Level"}

    LEVEL -->|"90-100"| CRITICAL["CRITICAL"]
    LEVEL -->|"70-89"| HIGH["HIGH"]
    LEVEL -->|"50-69"| MEDIUM["MEDIUM"]
    LEVEL -->|"30-49"| LOW["LOW"]
    LEVEL -->|"0-29"| INFO["INFO"]

    style CRITICAL fill:#ff0000,color:#fff
    style HIGH fill:#ff6b6b,color:#000
    style MEDIUM fill:#ffa94d,color:#000
    style LOW fill:#69db7c,color:#000
    style INFO fill:#74c0fc,color:#000
```

The first matching SSID pattern decides the score, with these exceptions: an agency name or vehicle-grade router backed by its address or by movement is used before the table, `WifiNameOnlyRules` sets the score of names that are also ordinary words, and such a name-only match gives way to a higher-scoring MAC prefix match. SSID and OUI scores are not added together, and signal strength does not change the score. Whether and how a stored detection alerts is decided afterwards by the alert policy (see [Threat Scoring Framework](THREAT_SCORING_FRAMEWORK.md)).

### How WiFi Threats Are Scored

Each detection pattern has a base threat score (0-100). A pattern match takes that score, except for the names judged by `WifiNameOnlyRules` (Flock names, see section 2, and `apx`, `v300` / `v500`, `vigilant`, `watchguard`, `axon`, `evidence`, `stingray`, `hailstorm` / `kingstorm` / `queenstorm`, `harris` / `xg` with digits, `penguin`, `pineapple` / `hak5`): on another maker's address the name alone gives at most 50 (MEDIUM), and 35 on a randomized address for `apx` and `v300` / `v500`. The threat level is derived from the score by `scoreToThreatLevel` (`data/model/Detection.kt`).

```kotlin
// Example from SsidPatterns.kt
DetectionPattern(
    pattern = FLOCK_HEX_SSID,  // "(?i)^flock-[0-9a-f]{6}$"
    deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
    threatScore = 75,  // HIGH; 95 when the digits are the end of the address
    ...
)
```

### Threat Score Ranges

| Score Range | Threat Level | Examples |
|-------------|--------------|----------|
| 90-100 | CRITICAL | Cellebrite / GrayKey (95), Flock setup network matching its address (95), StingRay name on a Harris address (100), WiFi Pineapple factory name (90) |
| 70-89 | HIGH | Axon name on an Axon address (85), Vigilant with a plate-reader word (85), Flock hex name not matching its address (75), generic ALPR (80), body cameras (80), generic IP camera names (70), spy / disguised camera names (80-85) |
| 50-69 | MEDIUM | P2P camera names (65), names that are also ordinary words (50), retail analytics (50) |
| 30-49 | LOW | Smart home cameras (35-40), other names starting with "Flock" (35-40), uncorroborated vehicle names or fleet-router OUIs (30-40), access point of a camera maker or with a generic setup-mode name (35) |
| 0-29 | INFO | Devices probing for a surveillance network name (20) |

Anomalies from `RogueWifiMonitor` (evil twin, forced disconnects and reconnection, deauth flood, karma, following network, surveillance van, hidden camera, strong open network) take their level from the anomaly's confidence (LOW / MEDIUM / HIGH / CRITICAL map to the same threat levels), not from a pattern score. Their score is the one the rule sets, else the anomaly type's base score.

### How Anomalies Are Stored and Alerted

`handleWifiAnomaly` (`service/RogueWifiAnomalyPipeline.kt`) handles every anomaly:
1. Drops it when its toggle is off (`WifiPattern.EVIL_TWIN`, `DEAUTH_DISCONNECT`, `KARMA_ATTACK`, `FOLLOWING_NETWORK`, `HIDDEN_CAMERA_WIFI`, `SURVEILLANCE_VAN`, `GENERIC_SUSPECT`, `JOINED_NETWORK_MITM`)
2. Sends the automation broadcast
3. Looks for the stored row of the same finding (`WifiAnomalyStorePolicy.matchingRow`): same anomaly type (told by the row name, since two types can share a stored method, e.g. forced disconnects and a forced reconnection) on the same BSSID, or on the same SSID among the rows without a BSSID, or among the rows with neither. A hidden-camera finding about an access point that already has a camera row from the signature match adds its evidence to that row (one camera row per access point). Rows from a replayed capture and live rows never merge. A joined-network finding only matches a row last seen less than 1 hour ago
4. No row: inserts one after the quick false-positive check. Row at a lower level: raises it to the new level. Row at this level or higher: refreshes its last seen time and count
5. Registers new and raised rows for cross-domain correlation (not replays)
6. Notifies only for HIGH and CRITICAL, never for replayed captures or a device marked as the user's own

The "Strong Open Network" finding (`WifiPattern.GENERIC_SUSPECT`, on by default): an open network the monitor has seen at most twice, received stronger than the strong-signal threshold (default -40 dBm), and not a common public name. Stored LOW (35) as `WIFI_ROGUE_AP`, once per access point in 6 hours, without a notification.

### Pattern Matching Confidence

The base confidence is 0.85 for an SSID pattern match and 0.70 for a MAC prefix match. It is adjusted by:

```kotlin
// From WifiDetectionHandler.kt
private fun calculateConfidence(context: WifiDetectionContext, baseConfidence: Float): Float {
    var confidence = baseConfidence

    // Signal strength adjustments (only a real measurement; unknown adds nothing)
    val rssi = WifiRssi.measuredOrNull(context.rssi)
    when {
        rssi == null -> Unit
        rssi > IMMEDIATE_PROXIMITY_RSSI -> confidence += 0.05f              // Very close (> -40 dBm)
        rssi > effectiveThresholds.strongSignalRssi -> confidence += 0.02f  // Close (slider, default -50 dBm)
        rssi < -80 -> confidence -= 0.05f                                    // Far
    }

    // Hidden SSID = less certainty
    if (context.isHidden) confidence -= 0.1f

    // WPA3/WPA2 security = less suspicious
    if (context.capabilities.contains("WPA3") ||
        context.capabilities.contains("WPA2")) {
        confidence -= 0.02f
    }

    return confidence.coerceIn(0f, 1f)
}
```

### Multiple Indicator Correlation

Indicators are combined in these places:
- Fleet-router OUI together with a vehicle-style SSID, or either one with observed movement, recurring places or arrival (see Surveillance Van Detection)
- A network seen at 3 or more distinct locations while the user travels, or reappearing elsewhere (following network)
- Repeated disconnects or a forced reconnection together with an evil twin of the same name or with counted deauthentication frames; forced reconnection sums points (section 5)
- A late-arriving evil twin together with a different hardware profile or vendor prefix and a stronger signal
- Joined-network checks, where the score is the sum of the indicator types active at the same time

An SSID pattern match and a MAC prefix match on the same access point are not added together: the SSID match is used, unless it is a name-only match and the MAC prefix scores higher.

### Raw-Frame Detections

The platform WiFi scan only lists access points. When raw 802.11 frames are available, from the monitor-mode capture daemon (see `docs/WIFI_MONITOR_DAEMON.md`) or an ESP32 USB sniffer board (see `docs/ESP32_SNIFFER_PROTOCOL.md`), these detectors in `scanner/monitor/` also run. They are receive-only. Thresholds are in `DetectionConstants.Wifi`.

| Detection | Rule | Result |
|-----------|------|--------|
| Karma responder | One BSSID answers probe requests for 3+ names in 60 s (8+ high) | `WIFI_KARMA_ATTACK`, MEDIUM / HIGH |
| Inconsistent access point | One BSSID advertised both open and encrypted, under two names or on two 2.4 GHz channels, each heard more than once at overlapping times within 120 s | `WIFI_EVIL_TWIN`; HIGH for the security conflict, MEDIUM for two names or two channels |
| Deauth flood | 10+ deauthentication frames for one BSSID in two consecutive 10 s batches (64+ high) | `WIFI_DEAUTH_ATTACK`, MEDIUM / HIGH |
| Long RTS/CTS reservations | 20+ RTS/CTS frames on one channel in 10 s that each reserve 30 ms or more (100+ high) | `WIFI_CHANNEL_RESERVATION_FLOOD`, MEDIUM (score 60) "Long channel reservations" / HIGH (score 80) "WiFi channel jamming" |
| Probe-request match | A nearby device asks by name for a network matching a surveillance SSID pattern | `WIFI_PROBE_REQUEST_MATCH`, one row per kind of equipment; LOW (35) when the pattern score is 85+, otherwise INFO (20) |
| Flock camera as a WiFi client | A client with a Flock Safety address prefix (`FlockStationDetector`) | `PROBE_REQUEST`, one row per strength and area of about 1 km: registered Flock prefix HIGH (85); listed prefix with the camera's own probe request MEDIUM (65); firmware default prefix MEDIUM (55); community-listed prefix LOW (35). Probing without pause adds a few points, never a level |
| Hidden-name reveal | The name of a hidden network is filled in from captured frames | The ordinary SSID rules then apply to it |
| Drone Remote ID | Remote ID in beacons and NAN frames | Handled as drone Remote ID detections |

The device's address is not stored for probe-request matches and Flock clients. At most 4 new kinds are reported within 10 minutes and an existing row is refreshed at most once per 60 s. The RTS/CTS and probe-request detections have their own toggles (`WifiPattern.CHANNEL_RESERVATION_FLOOD`, `WifiPattern.PROBE_REQUEST_MATCH`).

### Joined-Network Checks

`JoinedNetworkAnalyzer` watches the network the phone is connected to (toggle `WifiPattern.JOINED_NETWORK_MITM`) and reports `WIFI_NETWORK_MITM`, `WIFI_GATEWAY_CHANGE`, `WIFI_DNS_TAMPERING`, `WIFI_SECURITY_DOWNGRADE` and `WIFI_LINK_STATE_ANOMALY`. A move to access point hardware of a vendor not seen before on the network (`ROAM_TO_NEW_VENDOR`) with unchanged security is reported as `ACCESS_POINT_CHANGE`, stored as `WIFI_ROGUE_AP`. Joining a known name on another vendor's hardware (`KNOWN_NAME_NEW_VENDOR`) is too weak to be reported alone and only adds to other indicators. Two or more kinds of evidence together are reported as `WIFI_NETWORK_MITM`. The first sight of a network is never an alert; a later difference from the remembered network is. A single category of evidence cannot reach CRITICAL.

The remembered networks are in an app-private JSON file (`JoinedNetworkStore`), keyed by SHA-256 hashes, not readable names. A joined access point is keyed by an HMAC-SHA256 of its address under a random per-install key kept in a second file (`.key`, deleted with the store), because a plain hash of a MAC address can be reversed for a known vendor prefix; unkeyed entries of older versions are dropped. Besides the per-network fingerprint it keeps entries per network name and per access point the phone has joined. The joined access points exempt the user's own networks from following detection across restarts, and give forced reconnection its "never joined before". Nothing is written to disk in ephemeral mode.

### Your Own Networks

A WiFi detection marked as your own device is matched by BSSID, or by exact SSID only when the detection has no usable address. Another access point using the same name is therefore not treated as yours. Behavioural detections (evil twin, deauth, forced disconnect, karma, rogue AP, surveillance van, channel reservation flood and the joined-network findings) are never suppressed by the own-device mark (`OwnDeviceMatcher` in `data/repository/OwnDevice.kt`). A following report is suppressed only for the exact BSSID that was marked, or for a hotspot name the user marked as theirs from a following report on a randomized BSSID.

---

## 9. Real-World Sources

### EFF on Flock Safety

- [How Flock Safety Cameras Can Be Used to Track Your Car](https://www.eff.org/deeplinks/2024/03/how-flock-safety-cameras-can-be-used-track-your-car)
- Detailed analysis of Flock's nationwide surveillance network
- Privacy implications and data sharing practices

### ACLU ALPR Resources

- [You Are Being Tracked: ALPR Technology](https://www.aclu.org/issues/privacy-technology/location-tracking/you-are-being-tracked)
- State-by-state ALPR regulations
- Legal challenges to mass surveillance

### Cellebrite Capabilities

- [EFF: Cellebrite](https://www.eff.org/pages/cellebrite)
- [Cellebrite UFED Product Page](https://cellebrite.com/en/ufed/)
- Technical capabilities and law enforcement usage

### StingRay / IMSI Catchers

- [EFF: Cell Site Simulators](https://www.eff.org/pages/cell-site-simulatorsimsi-catchers)
- [ACLU: Stingray Tracking Devices](https://www.aclu.org/issues/privacy-technology/surveillance-technologies/stingray-tracking-devices)
- Legal and technical overview

### Evil Twin Attack Research

- IEEE papers on WiFi security attacks
- WiFi Pineapple documentation (Hak5)
- OWASP wireless testing guides

### Hidden Camera Detection

- Airbnb hidden camera discovery guides
- RF detection methodology
- IR LED detection techniques

---

## 10. Runbook: Responding to Detections

### ALPR Camera Sighting Response

**When Flock/ALPR detected nearby:**

1. **Document the Detection**
   - Screenshot with timestamp and location
   - Note signal strength and SSID

2. **Visual Confirmation**
   - Look for small rectangular box on pole/post
   - IR illuminators may show red glow at night
   - Often paired: one camera per traffic direction

3. **Contribute to Community**
   - Report location to deflock.me
   - Note if new installation or existing

4. **Consider Route Planning**
   - Use deflock.me to plan alternative routes
   - Understand cameras are at fixed locations

### Forensics Device Proximity Response

**When Cellebrite/GrayKey detected nearby:**

1. **Assess Context**
   - Are you at a police station or border crossing?
   - Is there a legitimate forensics operation nearby?
   - Is this a public area or controlled environment?

2. **Protect Your Device**
   - Do NOT unlock your phone for anyone without warrant
   - Know your rights regarding device searches
   - Consider powering off device (enables BFU protection)

3. **Document Location**
   - Strong signal suggests very close proximity
   - Note exact location and time
   - This is unusual to detect in public

4. **Legal Awareness**
   - You generally have no obligation to provide passcode
   - Border crossing rules differ from normal stops
   - Consult attorney if concerned

### Rogue AP Response

**When Evil Twin / Karma Attack detected:**

1. **Disconnect Immediately**
   - Turn off WiFi on your device
   - Use cellular data for sensitive activities

2. **Identify the Threat**
   - Compare detected BSSID to your known router's MAC
   - Note if network is open (should be secured)
   - Check if "free WiFi" appeared unexpectedly

3. **Verify Sensitive Sessions**
   - Check SSL certificates on banking/email sites
   - Look for HTTPS downgrade to HTTP
   - Be wary of unexpected login prompts

4. **Remediation**
   - Forget the suspicious network
   - Change passwords from a secure connection
   - Enable 2FA on important accounts
   - Use VPN for future WiFi connections

### Hidden Camera Search Procedure

**When hidden camera network detected:**

1. **Initial Scan**
   - Note signal strength to estimate proximity
   - Walk room to find where signal is strongest

2. **Physical Search**
   - Check smoke detectors, clocks, outlets
   - Examine decorative items and picture frames
   - Look behind mirrors
   - Check for tiny holes in walls/ceiling

3. **Technical Detection**
   - Use phone camera to detect IR LEDs (appear purple/white)
   - Sweep with RF detector for transmitters
   - Check for unusual WiFi networks

4. **If Found**
   - Document with photos before touching
   - Report to property management
   - Consider police report (illegal in private spaces)
   - Leave if rental - demand refund

---

## 11. Known Limitations

### Encrypted SSIDs

- Some surveillance devices use non-descript SSIDs
- Enterprise-grade equipment may not broadcast
- Hidden SSIDs reduce but don't eliminate detection

### MAC Randomization on APs

- Some APs randomize their BSSID
- OUI detection less reliable with randomization
- Behavior-based detection still works

### Detection Range Limits

| Signal Strength | Approximate Range |
|-----------------|-------------------|
| > -40 dBm | Within 10-15 feet |
| -40 to -50 dBm | 15-30 feet |
| -50 to -70 dBm | 30-100 feet |
| < -70 dBm | 100+ feet |

### Scan Frequency

- Android limits WiFi scans (4 scans per 2 minutes on Android 9+ for sideload installs; system/OEM builds can bypass the throttle)
- Battery optimization may delay scans
- Moving quickly may miss some networks

### False Positives

Common false positive sources:
- Dual-band/mesh routers appearing as "evil twins"
- Consumer IoT devices with camera-like OUIs
- Neighbor's smart home devices
- Commuter devices with same route
- Repeated disconnects at the edge of coverage or when a router restarts or steers the phone to another band

---

## 12. Mitigation Advice

### Mitigation Flowchart

```mermaid
flowchart TD
    START["Protect Against<br/>WiFi Surveillance"]

    START --> AUTO["1. Disable Auto-Join"]
    AUTO --> AUTO_STEPS["- Settings > WiFi > Auto-Join OFF<br/>- Remove saved public networks<br/>- Manually select networks"]

    AUTO_STEPS --> VPN["2. Use VPN"]
    VPN --> VPN_STEPS["- Encrypt all traffic<br/>- Hide browsing from rogue APs<br/>- Prevent credential theft"]

    VPN_STEPS --> MAC["3. Enable MAC Randomization"]
    MAC --> MAC_STEPS["- iOS: On by default (14+)<br/>- Android: WiFi > Privacy settings<br/>- Prevents cross-network tracking"]

    MAC_STEPS --> AUDIT["4. Audit Saved Networks"]
    AUDIT --> AUDIT_STEPS["- Delete unused networks<br/>- Remove open/public WiFi<br/>- Keep only trusted networks"]

    AUDIT_STEPS --> VERIFY["5. Verify Before Connecting"]
    VERIFY --> VERIFY_STEPS["- Confirm network authenticity<br/>- Check for WPA2/WPA3<br/>- Avoid unexpected 'free WiFi'"]

    VERIFY_STEPS --> MONITOR["6. Monitor Connections"]
    MONITOR --> MONITOR_STEPS["- Watch for cert warnings<br/>- Note unexpected login prompts<br/>- Use cellular for banking"]

    MONITOR_STEPS --> TRAVEL["7. Travel Security"]
    TRAVEL --> TRAVEL_STEPS["- Secondary device for borders<br/>- Full-disk encryption<br/>- VPN to home country"]

    style START fill:#74c0fc,color:#000
    style AUTO fill:#69db7c,color:#000
    style VPN fill:#69db7c,color:#000
    style MAC fill:#69db7c,color:#000
    style AUDIT fill:#69db7c,color:#000
    style VERIFY fill:#ffa94d,color:#000
    style MONITOR fill:#ffa94d,color:#000
    style TRAVEL fill:#cc5de8,color:#000
```

### VPN Usage

**Always use VPN on public WiFi:**
- Encrypts traffic even on compromised networks
- Prevents credential interception
- Hides browsing activity from rogue APs

### Auto-Join Settings

**Disable auto-join for public networks:**
- Prevents automatic connection to evil twins
- Remove saved networks you no longer use
- Prefer manual network selection in sensitive areas

### MAC Randomization

**Enable MAC randomization on your device:**
- iOS: On by default (iOS 14+)
- Android: Settings > WiFi > Advanced > Privacy > Use randomized MAC

**Benefits:**
- Prevents tracking across networks
- Reduces WiFi probe request fingerprinting
- Makes following detection harder for adversaries

### Network Hygiene

1. **Audit Saved Networks**
   - Remove networks you no longer use
   - Delete open/public networks
   - Keep only trusted home/work networks

2. **Verify Networks Before Connecting**
   - Check BSSID matches expected (advanced)
   - Confirm WPA2/WPA3 security
   - Be suspicious of unexpected "free WiFi"

3. **Monitor for Anomalies**
   - Watch for certificate warnings
   - Note unexpected login prompts
   - Be aware of degraded connection quality

4. **Physical Security**
   - Be aware of surroundings when handling sensitive data
   - Don't access banking on public WiFi
   - Consider cellular for sensitive transactions

### Travel Recommendations

- Use secondary device for border crossings
- Enable full-disk encryption
- Consider travel mode settings
- Know local laws regarding device searches
- VPN to home country for sensitive access

---

## Appendix: Detection Methods Summary

| Detection Method | Enum Value | Description |
|------------------|------------|-------------|
| SSID Pattern | `SSID_PATTERN` | Regex matching against known patterns |
| MAC Prefix | `MAC_PREFIX` | OUI matching against manufacturer database |
| Evil Twin | `WIFI_EVIL_TWIN` | Same SSID from different MACs |
| Deauth Attack | `WIFI_DEAUTH_ATTACK` | Deauthentication frames counted from raw frames, or a Flipper WiFi board WIPS deauth alert |
| Forced Disconnect | `WIFI_FORCED_DISCONNECT` | The phone's own link dropped repeatedly, or dropped and rejoined the same name on another access point or with weaker security; no frames seen |
| Hidden Camera | `WIFI_HIDDEN_CAMERA` | Camera SSID/OUI patterns, or camera self-description in information elements |
| Rogue AP | `WIFI_ROGUE_AP` | Strong new open network; joined network moved to unfamiliar hardware; Flipper WIPS rogue AP alert |
| Signal Anomaly | `WIFI_SIGNAL_ANOMALY` | Other Flipper WIPS alerts |
| Following | `WIFI_FOLLOWING` | Network at multiple user locations |
| Surveillance Van | `WIFI_SURVEILLANCE_VAN` | Mobile surveillance patterns |
| Karma Attack | `WIFI_KARMA_ATTACK` | AP responding to all probes |
| Channel Reservation Flood | `WIFI_CHANNEL_RESERVATION_FLOOD` | Long RTS/CTS reservations (raw frames) |
| Probe Request Match | `WIFI_PROBE_REQUEST_MATCH` | Device asking for a surveillance network name (raw frames) |
| Joined-Network Interception | `WIFI_NETWORK_MITM` | Interception indicators on the connected network |
| Gateway Change | `WIFI_GATEWAY_CHANGE` | Gateway identity change on the connected network |
| DNS Change | `WIFI_DNS_TAMPERING` | DNS change on the connected network |
| Security Downgrade | `WIFI_SECURITY_DOWNGRADE` | Connected network's security weakened |
| Link State Anomaly | `WIFI_LINK_STATE_ANOMALY` | Connectivity state anomaly on the connected network |

From the platform scan, `WIFI_ROGUE_AP` is stored for the monitor's `SUSPICIOUS_OPEN_NETWORK` (strong open network) and `ACCESS_POINT_CHANGE` anomalies; `WIFI_SIGNAL_ANOMALY` is not produced from the platform scan at all. `WIFI_HIDDEN_CAMERA` is stored for a hidden-camera access point that the monitor finds by name or address and the signature database does not match, and for an access point that describes itself as a camera (section 6); a network the signature database matches is stored as an `SSID_PATTERN` or `MAC_PREFIX` match.

---

*Documentation generated from Flock You Android codebase - WifiDetectionHandler.kt, RogueWifiMonitor.kt and its split files, SsidPatterns.kt, DetectionPatterns.kt*
