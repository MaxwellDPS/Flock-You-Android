# BLE Tracker and Surveillance Device Detection System

## Table of Contents

1. [Overview](#1-overview)
2. [Consumer Tracker Detection](#2-consumer-tracker-detection)
3. [Surveillance Equipment Detection](#3-surveillance-equipment-detection)
4. [Stalking Detection Heuristics](#4-stalking-detection-heuristics)
5. [Threat Scoring System](#5-threat-scoring-system)
6. [Real-World Sources](#6-real-world-sources)
7. [Runbook: Responding to Detections](#7-runbook-responding-to-detections)
8. [Smart Home Device Context](#8-smart-home-device-context)
9. [MAC Randomization](#9-mac-randomization)
10. [Known Limitations](#10-known-limitations)

---

## 1. Overview

### Surveillance Equipment Detection Hierarchy

```mermaid
graph TD
    subgraph "Law Enforcement Equipment"
        LE[Law Enforcement]
        LE --> BC[Body Cameras]
        BC --> AXON[Axon Body 2/3/4]
        BC --> MOTO[Motorola Si500]
        BC --> DA[Digital Ally FirstVU]

        LE --> ACOUSTIC[Acoustic Surveillance]
        ACOUSTIC --> RAVEN[Raven Gunshot Detector]
        ACOUSTIC --> SHOT[ShotSpotter]

        LE --> VEHICLE[Vehicle Systems]
        VEHICLE --> FLEET[Fleet Cameras]
        VEHICLE --> SIGNAL[Axon Signal Vehicle]
    end

    subgraph "Consumer Trackers"
        CT[Consumer Trackers]
        CT --> APPLE[Apple]
        APPLE --> AIRTAG[AirTag]
        APPLE --> CHIPOLO[Chipolo ONE Spot]
        APPLE --> EUFY[Eufy SmartTrack Link]

        CT --> TILE_CO[Tile]
        TILE_CO --> TILE_PRO[Tile Pro]
        TILE_CO --> TILE_MATE[Tile Mate]
        TILE_CO --> TILE_SLIM[Tile Slim]
        TILE_CO --> TILE_STICKER[Tile Sticker]

        CT --> SAMSUNG[Samsung]
        SAMSUNG --> ST1[SmartTag]
        SAMSUNG --> ST2[SmartTag+]
        SAMSUNG --> ST3[SmartTag2]
    end

    style LE fill:#ff6b6b,stroke:#c92a2a,color:#fff
    style CT fill:#4dabf7,stroke:#1971c2,color:#fff
    style RAVEN fill:#ff8787,stroke:#c92a2a
    style AXON fill:#ff8787,stroke:#c92a2a
```

### The BLE Tracker Stalking Epidemic

Bluetooth Low Energy (BLE) trackers have revolutionized personal item tracking, but they have also become a tool for stalking, harassment, and unauthorized surveillance. The proliferation of cheap, long-lasting, and highly accurate tracking devices has created a significant public safety concern.

According to research and news reports, BLE trackers are increasingly used to:
- Track domestic violence victims
- Stalk former partners
- Monitor individuals without their consent
- Track vehicles for theft or surveillance
- Enable corporate espionage

### Types of Threats Detected

This system detects two primary categories of BLE-based threats:

#### Consumer Trackers (Stalking Risk)
- **Apple AirTag** - Uses the Find My network with 1 billion+ devices
- **Tile** (Pro, Mate, Slim, Sticker) - Independent tracking network with weaker anti-stalking features
- **Samsung SmartTag/SmartTag+** - SmartThings Find network, Galaxy-only alerts
- **Generic/AliExpress Trackers** - Often have NO anti-stalking features
- **Trackers of any make that announce themselves** - through the cross-vendor unwanted-tracking advertisement or Google's Find My Device network frame

#### Surveillance Equipment (Privacy Risk)
- **Axon Signal Sidearm** - Body camera activation triggers
- **Raven Gunshot Detector** - Audio surveillance with "human distress" detection
- **Flock Safety camera hardware** - accessory service and Penguin battery pack signatures
- **Police Body Cameras** - BLE-enabled recording devices
- **Cellebrite/GrayKey** - Mobile forensics devices

iBeacon and Eddystone proximity beacons are also reported, at INFO level, once they recur (see [Proximity Beacons](#proximity-beacons)).

The Bluetooth LE page in Settings > Protection has a switch per group (`BlePattern` in `data/DetectionSettings.kt`, applied in `service/DetectionSettingsGate.kt`), among them "Trackers (AirTag, Tile, SmartTag)", "Bluetooth Spam Attacks", "Hacking Tools", "Police Vehicles and Body Cameras", "Smart Home Cameras" and "Beacons and Retail Trackers". All are on by default. With the trackers switch off, no tracker sightings are kept or stored.

### Why Detection Matters

- **Anti-stalking protection**: Early detection can save lives
- **Privacy awareness**: Know when you are being recorded or tracked
- **Evidence preservation**: Proper documentation for legal proceedings
- **Personal safety**: Make informed decisions about your security

---

## 2. Consumer Tracker Detection

### Apple AirTag

**Manufacturer ID**: `0x004C` (Apple Inc.)

**Service UUID**: `7DFC9000-7D1C-4951-86AA-8D9728F8D66C` (Apple Find My)

**Detection Signatures** (what the app matches):
- Apple manufacturer data (`0x004C`) that starts with the Find My "offline finding" type `0x12` followed by length `0x19` (separated from owner) or `0x02` (near owner). Type `0x07` (AirPods-style proximity pairing) is not treated as a tracker.
- Service UUID matching Apple Find My network
- Device name patterns: `(?i)^(airtag|find[_-]?my).*`

**Find My frame decoding** (`FindMyFrame` in `detection/handler/BleTrackerFrames.kt`): the frame length gives the owner state (separated or near owner). Bits 4-5 of the status octet give the device class (0 Apple device such as an iPhone, iPad, Mac or Watch, 1 AirTag, 2 Find My accessory, 3 AirPods) and bits 6-7 the battery level (not read for class 0). The class comes from published research (AirGuard), not from an Apple document; a second-generation AirTag can show as class 2, so class 2 is called "Find My accessory". For class 0 the frame length does not speak of an owner: the short frame is what the device sends while it has a network connection, the long one while it has none, and the row says so.

An AirTag, or a frame too short to carry the class, is stored as `AIRTAG` / `AIRTAG_DETECTED` with base score 60. AirPods, Find My accessories and Apple devices (class 0) are stored as `APPLE_FIND_MY_DEVICE` ("Apple Find My Network Device") / `UNKNOWN_TRACKER` with base score 55, so no card, notification or prompt calls them an AirTag. The Find My accessory service UUID alone (no frame, so no class) is also `APPLE_FIND_MY_DEVICE`, score 60. Both types are one family everywhere it matters: the trackers toggle, the quiet-AirTags switch, the locate screen, correlation and the following analysis (`BleDetectionHandler.CONSUMER_TRACKER_TYPES`). The Flipper Zero BLE path classifies Find My adverts the same way. A frame that says the tracker is separated from its owner adds 5 to the base score and 10 to the suspicion score (see [Stalking Detection Heuristics](#4-stalking-detection-heuristics)). A tag whose frame says its owner is near is held at LOW until it follows you (see [Score Adjustment](#score-adjustment-based-on-stalking-analysis)).

**Physical Characteristics**:
- Shape: Circular disc, white/silver
- Dimensions: 31.9mm x 8mm
- Weight: 11g
- Visual Identifiers: Apple logo, silver back, quarter-sized
- NFC Capable: Yes

**Range & Sound**:
- BLE Range: 30ft + UWB Precision Finding
- Sound Level: 60dB
- Battery: CR2032, ~1 year life

**MAC Address Rotation**:
- Rotates approximately every 15 minutes
- Detection relies on manufacturer data patterns, not MAC address

**Anti-Stalking Features** (Apple's behaviour, background only; the app does not depend on it):
| Feature | Status |
|---------|--------|
| Auto-alerts victim | Yes (iOS native, Android via Tracker Detect app) |
| Plays sound automatically | Yes, 8-24 hours after separation from owner |
| Can be scanned by other apps | Yes |
| Owner info accessible | Yes, via NFC tap (partial phone number + serial) |

**NFC Owner Info Access**:
1. Hold AirTag near NFC reader on your phone
2. Tap the notification that appears
3. View partial phone number of owner
4. View serial number (useful for police reports)
5. Option to disable AirTag

**Threat Score**: 60 (base; 55 for other Find My device classes; +5 when separated), adjusted based on stalking heuristics

**Stalking Risk Level** (reference rating in the app's tracker table, `DetectionPatterns.trackerSpecifications`; it does not enter any score): HIGH
- Frequently used for stalking due to massive Find My network
- Long battery life enables extended tracking
- Small size makes concealment easy

---

### Tile (All Models)

**Manufacturer ID**: `0x067C` (Tile, Inc., Bluetooth SIG company identifier; the value `0x00C7` used by earlier versions is assigned to Quuppa Oy, not Tile)

**Service UUIDs**: `0xFEED`, `0xFEEC` and `0xFD84` (`0000FEED-0000-1000-8000-00805F9B34FB` etc.), the three Bluetooth SIG member UUIDs assigned to Tile, Inc. `0xFD83`, listed by earlier versions, is assigned to iNFORM Technology GmbH and is no longer matched.

**Models** (from the app's reference table; the app does not tell models apart):

| Model | Range | Sound | Battery | Dimensions |
|-------|-------|-------|---------|------------|
| Tile Pro | 400ft | Loudest | CR2032, ~1 year | 42x42x6.5mm |
| Tile Mate | 250ft | Medium | CR1632, ~3 years | 38x38x7.2mm |
| Tile Slim | 250ft | Medium | Non-replaceable, ~3 years | 86x54x2.5mm (credit card) |
| Tile Sticker | 150ft | Quietest | Non-replaceable, ~3 years | 27mm x 7.3mm |

**Detection Signatures**:
- Manufacturer ID `0x067C` in advertising data
- Service UUID `0xFEED`, `0xFEEC` or `0xFD84`, or service data under one of them
- Device name patterns: `(?i)^tile[_-]?(mate|pro|slim|sticker)?.*`

**CRITICAL: WEAKER Anti-Stalking Features** (Tile's behaviour as recorded in the app's reference table, background only):
| Feature | Status |
|---------|--------|
| Auto-alerts victim | **NO** (opt-in "Scan and Secure" only) |
| Plays sound automatically | **NO** (must manually trigger) |
| Can be scanned by other apps | Yes |
| Owner info accessible | **NO** (must contact Tile/police with warrant) |

**Why Tile is Higher Risk**:
- Victims are NOT automatically notified of unknown trackers
- No automatic sound playback for separation
- Must actively opt-in to "Scan and Secure" feature
- No NFC for owner identification
- Requires law enforcement involvement to identify owner

**Confirmation Methods**:
1. Use Tile "Scan and Secure" feature (requires opt-in)
2. Press Tile button 3x to make it ring
3. Physical search - Tile Slim is credit-card sized, check wallets
4. Cannot tap to identify owner (no NFC)

**Threat Score**: 55 (base)

**Stalking Risk Level** (reference rating, not used in scoring): CRITICAL
- Rated CRITICAL because of weak/non-existent victim alerting
- Higher risk than AirTag despite smaller network

---

### Samsung SmartTag

**Manufacturer ID**: `0x0075` (Samsung)

**Service UUID**: `0000FD5A-0000-1000-8000-00805F9B34FB`

**Models** (from the app's reference table; the app does not tell models apart):

| Model | Range | Sound | UWB | Battery Life |
|-------|-------|-------|-----|--------------|
| SmartTag | 390ft | 89dB | No | ~300 days |
| SmartTag+ | 390ft + UWB | 89dB | Yes | ~165 days |
| SmartTag2 | 390ft + UWB | Medium | Yes | ~500 days |

**Detection Signatures**:
- Service UUID `0000FD5A-...`, or service data under it; that frame also gives the owner state (separated, near owner, or away for a short time only) and the battery level
- Manufacturer ID `0x0075` in advertising data, only together with the `FD5A` service or a name containing "smarttag" / "smart tag" (every Galaxy phone, watch, earbud and TV carries `0x0075`, so the company ID alone is not a match)
- Device name patterns: `(?i)^(smart[_-]?tag|galaxy[_-]?tag).*`

**LIMITATION: Galaxy-Only Alerts** (Samsung's behaviour, background only):
| Feature | Status |
|---------|--------|
| Auto-alerts victim | **Galaxy phones only** |
| Plays sound automatically | Yes, 8-24 hours (Galaxy only) |
| Can be scanned by other apps | Yes |
| Owner info accessible | No (Samsung provides to law enforcement with warrant) |

**The Galaxy-Only Problem**:
- "Unknown Tag Detected" alerts only work on Samsung Galaxy phones
- iPhone users, Pixel users, and other Android users do NOT get automatic alerts
- Must download "SmartThings Find" app to scan manually

**UWB Capabilities (SmartTag+)**:
- Ultra-Wideband for precision finding
- AR-based directional finding on compatible Galaxy phones
- More accurate than BLE-only tracking

**Confirmation Methods**:
1. Galaxy phones: "Unknown Tag Detected" auto-alerts
2. Use SmartThings app to scan
3. Non-Galaxy: Download "SmartThings Find" app
4. Press button to ring
5. SmartTag+ AR finder on compatible Galaxy devices

**Threat Score**: 55 (base; +5 when separated)

**Stalking Risk Level** (reference rating, not used in scoring): MEDIUM
- Better than Tile due to automatic alerts (on Galaxy)
- Limited by Galaxy-only ecosystem

---

### Tracker Comparison Diagram

The comparison describes the vendors' own anti-stalking features. It is background for reading a detection; none of it changes what the app detects or how it scores.

```mermaid
graph LR
    subgraph "Anti-Stalking Feature Comparison"
        direction TB

        subgraph AIRTAG_FEATURES["AirTag"]
            A1[Auto-alerts: YES]
            A2[Sound delay: 8-24h]
            A3[Network: Find My 1B+ devices]
            A4[Detection: iOS native + Android app]
            A5[Owner ID: NFC tap]
        end

        subgraph TILE_FEATURES["Tile"]
            T1[Auto-alerts: NO opt-in only]
            T2[Sound delay: Manual only]
            T3[Network: Tile Network smaller]
            T4[Detection: Scan and Secure opt-in]
            T5[Owner ID: Requires warrant]
        end

        subgraph SMARTTAG_FEATURES["SmartTag"]
            S1[Auto-alerts: Galaxy only]
            S2[Sound delay: 8-24h Galaxy]
            S3[Network: SmartThings Find]
            S4[Detection: Galaxy auto others manual]
            S5[Owner ID: Requires warrant]
        end
    end

    style AIRTAG_FEATURES fill:#a8e6cf,stroke:#2d6a4f
    style TILE_FEATURES fill:#ff8787,stroke:#c92a2a
    style SMARTTAG_FEATURES fill:#ffd93d,stroke:#f59f00
```

| Feature | AirTag | Tile | SmartTag |
|---------|--------|------|----------|
| **Auto-alerts victim** | Yes (iOS + Android) | NO (opt-in only) | Galaxy phones only |
| **Sound delay** | 8-24 hours auto | Manual trigger only | 8-24 hours (Galaxy) |
| **Network size** | 1B+ Find My devices | Smaller Tile network | SmartThings network |
| **Detection method** | iOS native, Android app | Scan and Secure (opt-in) | Galaxy auto, others manual |
| **Owner identification** | NFC tap (partial info) | Requires warrant | Requires warrant |
| **Stalking Risk** | HIGH | CRITICAL | MEDIUM |

### Other Trackers

#### Chipolo ONE Spot
- Range: 200ft + Apple Find My network
- Sound: 120dB (loudest of all trackers)
- Battery: CR2032, ~2 years
- Find My compatible: Gets Apple's anti-stalking features

#### Eufy SmartTrack Link
- Range: 262ft + Apple Find My network
- Sound: Moderate
- Battery: CR2032, ~1 year
- Find My compatible: Gets Apple's anti-stalking features

#### Pebblebee Clip/Card
- Range: 500ft
- Sound: Moderate
- Battery: USB rechargeable, ~6 months
- Independent network

#### Generic/AliExpress Trackers
- Range: 100-200ft typically
- Sound: Usually quiet or none
- Battery: CR2032, 6-12 months
- **WARNING: Often have NO anti-stalking features**
- Harder to detect and identify
- No owner accountability

**Detection Pattern**: `(?i)^(chipolo|nut[_-]?find|pebblebee|cube[_-]?tracker).*`

**Threat Score**: 50 (generic trackers)

A tracker found by its name (any brand above) goes through the same sighting record and following analysis as one found by UUID or manufacturer data. It keeps the method `BLE_DEVICE_NAME` until it is following, and its score is never lowered below the pattern's score.

A Chipolo is also matched by its own service data (`0xFE33`), which can state the owner state: `GENERIC_BLE_TRACKER` / `UNKNOWN_TRACKER`, score 55, +5 when separated. A Samsung phone in its lost state (service data `0xFD69`) is stored with score 40 (LOW).

#### Trackers Known by a Standard Frame

Two advertisement formats identify a location tracker whatever its maker (`checkStandardTrackerFrames` in `detection/handler/BleFrameChecks.kt`, layouts and sources in `BleTrackerFrames.kt`):

- **Unwanted-tracking advertisement** (IETF DULT draft): service data under `0xFCB2`. Octet 0 is the finding network (1 Apple Find My, 2 Google Find My Device); bit 0 of octet 1 says near owner (1) or separated (0).
- **Google Find My Device network frame**: service data under `0xFEAA` with frame type `0x40`, or `0x41` when unwanted-tracking protection mode is on (read as separated). Earbuds and phones taking part in that network send it too.

Both are stored as `GENERIC_BLE_TRACKER` / `UNKNOWN_TRACKER` ("Other Tracker") with base score 55, +5 when the frame says separated, and go through the same following analysis. A Find My Device frame with protection mode off scores 40 (LOW), because every phone and pair of earbuds in that network sends it while its owner is around; a tag that accepts no connections scores 50 with the mode off and gets another +5 with it on. They run after the name and maker-UUID checks, and the maker's own manufacturer data in the same advert (Apple Find My, SmartTag, Tile) is read first: an AirTag sends its Find My frame and the unwanted-tracking frame together and stays an AirTag. What the standard frame says (owner state, network) is added to that row; when the frames disagree, separated wins.

#### Proximity Beacons

iBeacon frames (Apple manufacturer data `0x02 0x15`) and Eddystone UID, URL and EID frames (service data `0xFEAA`; TLM telemetry frames are ignored) are stored as `BLUETOOTH_BEACON` / `RETAIL_BEACON_DETECTED`, score 15 (INFO). A beacon gets a row only once it recurs (heard for 2 minutes, or again after at least 60 s of silence), and one row per beacon and place (`BeaconSightingGate` in `detection/handler/BleBeaconSightings.kt`). A beacon marks a place for apps; it does not follow anyone. This check runs last, so anything more specific about the same advertisement wins.

#### Extended Advertisements

The phone's own BLE scan asks for extended (Bluetooth 5) advertisements as well as legacy ones when the adapter supports extended advertising or the coded PHY (`service/BleExtendedScan.kt`: `setLegacy(false)`, `PHY_LE_ALL_SUPPORTED`). This is how the 256-bit Find My Device frame, which only fits in an extended advertisement, and long-range advertisers are received. Without either feature the scan stays legacy.

---

## 3. Surveillance Equipment Detection

### Axon Signal Sidearm

**What It Is**:
Axon Signal is a body camera activation system used by law enforcement. Signal devices are installed in police vehicles, holsters, and other equipment.

**Detection Method**: Advertising Rate Spike Detection

**Normal vs. Activated Behavior**:

| State | Advertising Rate | Meaning |
|-------|------------------|---------|
| Standby | ~1 packet/second | Officer on patrol, no active engagement |
| Activated | 20-50+ packets/second | Active police engagement |

**What Triggers Activation**:
- Police siren activated (Signal Vehicle)
- Weapon drawn from holster (Signal Sidearm)
- Vehicle crash or rapid deceleration (Signal Vehicle)
- Manual activation button pressed
- Door open while in pursuit mode

**Detection Thresholds** (from code):
```kotlin
const val ADVERTISING_RATE_SPIKE_THRESHOLD = 20f  // packets per second
const val NORMAL_ADVERTISING_RATE = 1f            // packets per second
```

These constants live in `detection/config/DetectionConstants.kt` (`DetectionConstants.Ble`). The rate is the number of packets of the address in the last 5 seconds divided by 5 (`trackPacket` in `service/ScanningServiceState.kt`).

**How well the device is identified** (`AxonSpikeEvidence` in `BleSignatureChecks.kt`). A burst alone identifies nothing, so each burst is rated:

| Evidence | Condition | Result |
|----------|-----------|--------|
| CONFIRMED | The name matches an Axon entry of the BLE name table (`axon...`, `body/flex 2-4`, `ab2-4`, `signal...`, `fleet...`), the address is in Axon's IEEE block, or a word of the name starts with "axon" (not "Saxon", "Taxonomy") | Method `AXON_SIGNAL_ACTIVATION`, device type `AXON_POLICE_TECH`, score 95 (adjusted, see below) |
| UNCONFIRMED | Nordic company ID `0x0059`, unless the name looks like a consumer device; or Apple company ID `0x004C` with a weak Axon-like name ("signal", "fleet", "body", `ab2`/`ab3`/`ab4`/"flex" prefix, or a hex-only name of 8+ characters) | Same method and type, score 55 (MEDIUM), named "Possible Axon Signal activation (unconfirmed)" |
| NONE | Anything else, including any device whose name looks like a consumer device ("sensor", "temp", "humidity", "co2", "beacon", "tile", "fitbit", "garmin", "watch", "band", "buds", "pixel", "airpods", "rinnai", "tuya", "smart", "bulb", "plug", "switch", or a "seba" prefix) | Not reported as an activation |

A CONFIRMED burst is checked before every device signature; only Bluetooth spam and the replay tool below come earlier. An UNCONFIRMED burst is reported only when no other check identified the device, so it never hides what the device is.

An unconfirmed burst of a device that rotates its address stays on one row per burst episode (`UnconfirmedBurstEpisodes` in `BleSignatureChecks.kt`): a new address with the same advert shape (company IDs, manufacturer data length, service UUIDs, name) is stored under the episode's first address when exactly one episode of that shape had a burst in the last 5 minutes and its current address has been silent for at least 60 s. The current address is added to the patterns. Every burst is still reported; a confirmed burst always keeps its own address.

**Without a burst**, three kinds of advert data identify Axon equipment or a tool that imitates it (`BleAxonSignatures.kt`): service data holding "BWCDEVICE" (`BODY_CAMERA`, score 90); service data under `0xFE6B`, or company ID `0x034D` with a serial-shaped payload (`AXON_POLICE_TECH`, 75); and `0xFE6C` service data with the fixed serial that the AxonCadabra app replays (`GENERIC_HACKING_TOOL`, 50, checked before the burst rule).

**Privacy Implications**:
When Signal activates, it triggers ALL nearby Axon body cameras to start recording automatically. This means:
- Multiple body cameras are likely recording
- Dash cameras in the vicinity are likely recording
- Your presence, appearance, and actions may be captured
- Footage is stored on Axon's Evidence.com cloud platform
- Retention period varies by department (typically 60-180 days)

**Threat Score**: CONFIRMED 95 base, adjusted to 80-100 (see below); UNCONFIRMED 55. The threat level follows the score (95 and 100 CRITICAL, 80 and 85 HIGH, 55 MEDIUM).

### Axon Signal Activation Sequence

```mermaid
sequenceDiagram
    participant O as Officer
    participant S as Axon Signal Device
    participant BC as Body Cameras
    participant C as Cloud Evidence.com

    Note over S: Normal State: 1 pps advertising

    rect rgb(255, 200, 200)
        Note over O,S: TRIGGER EVENT
        alt Weapon Drawn
            O->>S: Holster sensor detects draw
        else Vehicle Crash
            O->>S: Accelerometer detects impact
        else Siren Activated
            O->>S: Vehicle Signal detects siren
        else Manual Button
            O->>S: Officer presses activation
        end
    end

    rect rgb(255, 150, 150)
        Note over S: ACTIVATED STATE: 20-50 pps
        S->>BC: BLE activation signal broadcast
        BC->>BC: All nearby body cameras activate
        BC->>C: Begin recording + streaming
    end

    Note over BC,C: Recording in progress...
    Note over S: Detection Alert Triggered

    rect rgb(200, 255, 200)
        Note over S: Return to Normal: 1 pps
    end
```

**Adjusted Scoring Based on Patterns** (CONFIRMED only; activations of the same address in the last 24 hours, where recordings under 60 s apart are one activation):
- Recurring location (an activation of the same address within 50 m at least 5 minutes earlier) + 2+ previous activations in 24h: Score reduced to 85 (likely patrol route)
- 5+ previous activations in 24h: Score reduced to 80 (likely equipment testing)
- Late night (00:00-06:00) + rate above 30 packets/second: Score 100 (critical)
- Otherwise: 95

---

### Raven Gunshot Detector

**Manufacturer**: Flock Safety / SoundThinking

**What It Is**:
Raven devices are solar-powered acoustic surveillance systems that continuously monitor audio using AI to detect:
1. **Gunfire Detection** (Primary purpose)
2. **"Human Distress" Detection** (Announced October 2025) - listens for screaming, shouting, calls for help

**Detection Method**: Service UUID Matching

**Service UUIDs** (based on GainSec research):

| UUID | Name | Data Exposed | Firmware |
|------|------|--------------|----------|
| `0000180a-...` | Device Information | Serial, model, firmware, manufacturer | All |
| `00003100-...` | GPS Location | Lat, lon, altitude, GPS fix status | 1.2.x+ |
| `00003200-...` | Power Management | Battery level, charging, solar input | 1.2.x+ |
| `00003300-...` | Network Status | LTE signal, carrier, data usage, WiFi | 1.2.x+ |
| `00003400-...` | Upload Statistics | Bytes uploaded, detection count, last upload | 1.3.x |
| `00003500-...` | Error/Diagnostics | Error codes, system health | 1.3.x |
| `00001809-...` | Health Thermometer (Legacy) | Device temperature | 1.1.x |
| `00001819-...` | Location/Navigation (Legacy) | Basic location | 1.1.x |

**BLE Vulnerability (GainSec Research)**:
Raven devices expose sensitive data via Bluetooth without authentication:
- Exact GPS coordinates of the sensor
- Battery and solar power status
- Cellular network information
- Upload statistics and detection counts
- System diagnostics and errors

This vulnerability allows mapping of the surveillance network.

**Matching rule** (`DetectionPatterns.isRavenDevice`): at least two of the UUIDs above must be advertised. Device Information (`0x180A`), Health Thermometer (`0x1809`) and Location/Navigation (`0x1819`) are standard Bluetooth SIG services that ordinary thermometers and bike computers also advertise, so they count only alongside at least one Raven custom service (`0x3100`-`0x3500`), or when all three appear together (the legacy 1.1.x profile).

**Firmware Version Detection**:
```kotlin
fun estimateRavenFirmwareVersion(serviceUuids: List<UUID>): String {
    return when {
        hasUpload || hasError -> "1.3.x (Latest - Full diagnostics)"
        hasGps && hasPower -> "1.2.x (GPS + Power monitoring)"
        hasLegacyHealth || hasLegacyLocation -> "1.1.x (Legacy firmware)"
        else -> "Unknown version"
    }
}
```

**Audio Surveillance Capabilities**:
- Captures sound omnidirectionally
- Can hear through walls and obstacles
- Records in 5-second clips
- AI determines what constitutes "distress"
- Audio clips transmitted to Flock's cloud
- Law enforcement receives alerts without warrant

**Civil Liberties Concerns**:
- First Amendment: Chilling effect on public speech
- Fourth Amendment: Warrantless audio surveillance
- No consent from recorded individuals
- Disproportionate deployment in minority communities
- "Human distress" is subjective and prone to bias
- False positives can trigger armed police response

**Threat Score**: 100 (CRITICAL)

---

### Flock Safety Camera Hardware

Signatures from a firmware-derived set (`FlockBleSignatures` in `detection/handler/BleFlockSignatures.kt`), mostly of the Penguin battery pack that sits next to the camera. Forms scoring 80 or more are checked right after Raven, the weaker ones only after the name, vendor and address checks. Stored as `FLOCK_SAFETY_CAMERA`:

| Signature | Score |
|-----------|-------|
| Flock accessory GATT service `e8ccbb38-9532-46a8-9fe5-1814df172e6f` | 95 |
| Name `Penguin-` plus ten digits, or "FS Ext Battery" | 90 |
| Company ID `0x09C8` (XUNTONG) with a ten-digit name | 90 |
| Company ID `0x09C8` with a "TN" serial number in its data | 85 |
| Company ID `0x09C8` alone (other products may carry it; worded "Possible") | 60 |
| Name of exactly ten digits alone (other products use it; not with Apple company data) | 18 (INFO) |

---

### Police Body Cameras

**BLE-Enabled Models Detected**:

The scores are those of the name table. A name that is also an ordinary word (`body`/`flex`/`ab` 2-4 and `da_` below) scores 50 with no maker named, unless the maker's address block, company ID or service agrees (`detection/handler/BleNameOnlyRules.kt`).

#### Axon Body Cameras
- Detection patterns: `(?i)^axon[_-]?.*`, `(?i)^(body|flex)[_ -]?[234](?![0-9]).*`, `(?i)^ab[234][_-]?.*`
- Manufacturer: Axon Enterprise
- Threat Score: 80

#### Motorola Body Cameras
- Detection patterns: `(?i)^(moto|si)[_-]?[v][_-]?[0-9]+.*`, `(?i)^watchguard[_-]?.*`
- Manufacturer: Motorola Solutions / WatchGuard
- Threat Score: 80

#### Digital Ally Body Cameras
- Detection patterns: `(?i)^(da[_-]|digital[_ -]?ally|firstvu).*`
- Manufacturer: Digital Ally
- Threat Score: 75

**Capabilities**:
- Video and audio recording
- GPS location logging
- Automatic activation triggers (via Signal)
- Real-time streaming capability
- Night vision/low-light recording

**Privacy Concerns**:
- Records bystanders without consent
- Footage retention varies (30 days to years)
- Can be used for facial recognition
- Officers can review before writing reports
- Release policies often favor police

---

## 4. Stalking Detection Heuristics

The system uses multiple behavioral heuristics to determine if a tracker is being used for stalking.

### Tracker Stalking Detection Flow

```mermaid
flowchart TD
    START([Tracker Detected]) --> TRACK[Record sighting<br/>in tracker ledger]
    TRACK --> LOC{Distinct<br/>locations?}

    LOC -->|3 or more| LOC3["Add +40 (+20 on two faint sightings)<br/>marked as FOLLOWING"]
    LOC -->|2| LOC2[Add +20]
    LOC -->|0-1| DUR

    LOC3 --> DUR
    LOC2 --> DUR

    DUR{Continuous<br/>presence?}

    DUR -->|"30+ min (+10 only if phone did not move)"| MED_SCORE[Add +25]
    DUR -->|15-29 min| LOW_SCORE[Add +10]
    DUR -->|Under 15 min| OWNER
    LOW_SCORE --> OWNER
    MED_SCORE --> OWNER

    OWNER{Frame says<br/>separated from owner?}
    OWNER -->|Yes| SEP[Add +10]
    OWNER -->|No / not stated| RSSI_CHECK
    SEP --> RSSI_CHECK

    RSSI_CHECK{Average RSSI<br/>last 30 min}

    RSSI_CHECK -->|"3+ readings above -55 dBm with variance below 36, or strong across phone movement"| POSS[+"30 Possession Signal"<br/>Tracker may be ON YOUR PERSON]
    RSSI_CHECK -->|"Below -75 dBm or variance above 64, at one place, present under 15 min"| PASS[Score x 0.3<br/>Likely passing by]
    RSSI_CHECK -->|"Above -60 dBm otherwise"| INVEST[+"15 Close proximity"]

    POSS --> CALC[Calculate Final<br/>Suspicion Score]
    PASS --> CALC
    INVEST --> CALC

    CALC --> ALERT{Score Level?}

    ALERT -->|80-100| CRIT[/CRITICAL ALERT/]
    ALERT -->|60-79| HIGH[/HIGH ALERT/]
    ALERT -->|40-59| MED[/MEDIUM - Investigate/]
    ALERT -->|20-39| LOW_A[/LOW - Monitor/]
    ALERT -->|0-19| MIN[/MINIMAL - Passing/]

    style CRIT fill:#ff6b6b,stroke:#c92a2a,color:#fff
    style HIGH fill:#ff922b,stroke:#e8590c,color:#fff
    style MED fill:#ffd43b,stroke:#f59f00
    style LOW_A fill:#74c0fc,stroke:#1971c2
    style MIN fill:#69db7c,stroke:#2f9e44
    style POSS fill:#ff8787,stroke:#c92a2a
```

### Heuristic 1: Multiple Locations (CRITICAL)

**Condition**: Same tracker detected at 3+ distinct locations

**Thresholds** (from code):
```kotlin
val MIN_LOCATIONS_FOR_FOLLOWING = 3                      // BleDetectionHandler; follows the "sightings" slider
const val DEFAULT_RADIUS_METERS = 50.0                   // DistinctPlaces
const val DEFAULT_MIN_INTERVAL_MS = 5 * 60 * 1000L       // DistinctPlaces
const val MAX_ACCURACY_ALLOWANCE_METERS = 100.0          // DistinctPlaces
const val STATIONARY_OVERRIDE_METERS = 500.0             // DistinctPlaces
const val MAX_TRACKER_FIX_AGE_MS = 2 * 60_000L           // BleDetectionHandler
```

A sighting counts as a new location when it is more than 50 m from every location already counted and at least 5 minutes after the last counted one (`DistinctPlaces` in `detection/framework/TrackerFollowingLedger.kt`). The reported accuracy of both position fixes (each capped at 100 m) is added to the 50 m, so position drift of a phone lying indoors does not create places. A coarse fix (accuracy worse than 100 m, such as a cell-tower position) counts as a new place only when it is further from every counted place than its full error. When the significant-motion sensor has not fired since the last counted place, a new place needs more than 500 m. A position fix older than 2 minutes, on a phone that has moved since it was taken, is not used as the place of a sighting (the sighting still counts for presence and signal). The ledger keeps sightings for 24 hours.

**Interpretation**: Tracker is FOLLOWING you - not a coincidence

**Suspicion Score Contribution**: +40 points (+20 points at 2 distinct locations, and +20 while following rests on at most two sightings, all weaker than -85 dBm). At 3+ locations the detection method becomes `TRACKER_FOLLOWING`. If the slider (or the Paranoid preset) lowers the number to 2, the two places must also lie at least 15 minutes apart (`TrackerFollowingRule` in `BleTrackerAnalysis.kt`): a car next to you on a road otherwise produced two places in five minutes. Following is not claimed while one fixed device passed twice explains the sightings (`PassedTwice`): all of them within 400 m of each other, with a silence of 5 minutes or more in between.

**What It Means**:
- The tracker is moving WITH you
- Not staying at a fixed location
- Strong indicator of deliberate tracking

---

### Heuristic 2: Extended Duration (HIGH)

**Condition**: Same tracker continuously present for 30+ minutes. A gap of 20 minutes without sightings restarts the presence clock.

**Phone motion** (`TrackerMotionEvidence` in `detection/handler/BleTrackerMotion.kt`): every sighting notes when the significant-motion sensor last fired. If the sensor was watched for the whole presence and never fired (the phone lay still), 30+ minutes of presence adds only +10: it shows the tracker is near where the phone lies, which a neighbour's tracker also is. With the first movement the full +25 applies. Without the sensor the term is +25. After a restart the motion times stored with the sightings are used; gaps of up to 3 minutes in total during which the sensor was not watched still count as still, longer ones give +25. Unless one of the holds under [Score Adjustment](#score-adjustment-based-on-stalking-analysis) applies, the tracker is still reported at its full base score either way.

**Threshold** (from code):
```kotlin
val SUSPICIOUS_DURATION_MINUTES = 30       // default; follows the "tracking duration" slider
```

**Interpretation**: Tracker is moving with you, likely hidden in your belongings

**Suspicion Score Contribution**:
- 30+ minutes: +25 points (+10 while the phone has not moved)
- 15-30 minutes: +10 points

---

### Heuristic 3: RSSI Analysis - Possession Signal (CRITICAL)

#### RSSI Analysis State Diagram

```mermaid
stateDiagram-v2
    [*] --> Analyzing: Signal Detected

    state "Signal Analysis" as Analyzing {
        [*] --> CheckStrength

        state CheckStrength <<choice>>
        CheckStrength --> StrongConsistent: 3+ readings above -55 dBm<br/>Variance below 36
        CheckStrength --> WeakVariable: Average RSSI below -75 dBm<br/>or variance above 64
        CheckStrength --> StrongVariable: Average RSSI above -60 dBm<br/>not consistent

        state "STRONG_CONSISTENT" as StrongConsistent
        state "WEAK_VARIABLE" as WeakVariable
        state "STRONG_VARIABLE" as StrongVariable
    }

    StrongConsistent --> PossessionSignal: Tracker moving WITH you
    WeakVariable --> PassingBy: Tracker stationary or distant
    StrongVariable --> Following: Someone carrying tracker nearby

    state "HIGH THREAT" as PossessionSignal
    state "LOW THREAT" as PassingBy
    state "INVESTIGATE" as Following

    PossessionSignal --> [*]: +30 score<br/>Search immediately
    PassingBy --> [*]: Score x 0.3<br/>Continue monitoring
    Following --> [*]: +15 score<br/>Note surroundings

    note right of PossessionSignal
        Tracker is ON YOUR PERSON
        Check pockets, bags, shoes
        Immediate physical search required
    end note

    note right of PassingBy
        Likely someone else's tracker
        Not targeting you specifically
        Low concern level
    end note

    note right of Following
        Could be someone following you
        Or tracker in nearby vehicle
        Document and monitor
    end note
```

**Condition**: At least 3 readings in the last 30 minutes, averaging above -55 dBm with a variance below 36 dB² (6 dB standard deviation). Or, regardless of variance, the signal stays that strong across movement of the phone: at least 3 readings taken after significant-motion events at least 3 minutes apart, averaging above -55 dBm overall and after the first and the last of those events (`staysCloseAcrossMotion`). A tag left behind does not stay that strong next to a walking person for minutes.

**Thresholds** (from code, `BleTrackerSignal` in `BleTrackerAnalysis.kt` and `TrackerMotionEvidence`):
```kotlin
val TRACKER_POSSESSION_RSSI = -55          // default; follows the "proximity RSSI" slider
const val POSSESSION_MAX_VARIANCE = 36.0
const val MIN_READINGS_FOR_POSSESSION = 3
const val MIN_MOTION_SPAN_MS = 3 * 60_000L
```

The variance limits allow for the normal spread of a BLE link (three advertising channels fading independently, a body moving between tag and phone); a tag in the same bag as the phone commonly spreads by 4 to 6 dB. The values come from that reasoning, not from a measurement series.

**RSSI Reference**:
| RSSI Value | Meaning |
|------------|---------|
| -40 dBm | Very close (< 1 meter) |
| -50 dBm | Immediate proximity |
| -55 dBm | On your person / in your bag |
| -70 dBm | Nearby (few meters) |
| -80 dBm | Moderate distance |
| -90 dBm | Far / weak signal |

**Low Variance Interpretation**:
- Low variance = signal strength is consistent = tracker moving with you
- High variance = signal fluctuating = tracker stationary or passing

**Interpretation**: Tracker may be ON YOUR PERSON - check pockets, bags, shoes

**Suspicion Score Contribution**: +30 points (otherwise +15 for an average above -60 dBm)

---

### Heuristic 4: Weak Fluctuating Signal (MINIMAL)

**Condition**: Average RSSI below -75 dBm, or RSSI variance above 64 dB², while the tracker has been seen at fewer than 2 distinct locations and has been present for under 15 minutes. Never for a tracker whose signal stays strong across phone movement.

**Interpretation**: Passing tracker, not targeting you

**Score Adjustment**: Multiply score by 0.3 (70% reduction)

---

### Owner State from the Tracker's Own Frame

Find My, unwanted-tracking (`0xFCB2`) and Find My Device (`0xFEAA`, frame `0x41`) frames can say that the tracker is away from its owner. That is the state a planted tracker is in, so it adds +10 to the suspicion score (and +5 to the base score). A frame that says a tag's owner is near does not lower the suspicion score, because the owner may be the person following; the stored score is held at LOW until the tag follows you (see [Score Adjustment](#score-adjustment-based-on-stalking-analysis)). SmartTag and Chipolo service data state the owner state too.

---

> Heuristics 5 and 6 are guidance only. The app does not compute them and they do not change the suspicion score; they describe patterns to watch for yourself. (The `DetectionPatterns.stalkingHeuristics` table that listed them was never read by any check and has been removed; the rule the code computes is documented on `analyzeTracker` in `detection/handler/BleTrackerAnalysis.kt`. Nothing else, such as time of day, home or work location, or who is nearby, enters it.)

### Heuristic 5: Home Departure Pattern (CRITICAL)

**Condition**: Tracker appears when leaving home

**Interpretation**: Planted at home or on vehicle

**Action Required**:
- Check vehicle thoroughly
- Consider home security review
- Note who has had access to your home

---

### Heuristic 6: Person Correlation (CRITICAL)

**Condition**: Tracker disappears when a specific person leaves

**Interpretation**: That person owns or planted the tracker

**Action Required**:
- Document the pattern
- May indicate domestic violence situation
- Contact support resources

---

### Suspicion Score Calculation

The system calculates a suspicion score (0-100) using the following formula (`analyzeTracker` in `detection/handler/BleTrackerAnalysis.kt`):

```kotlin
var suspicionScore = 0

// Location-based scoring (TrackerFollowingRule: 3+ places, or the lowered number spanning 15 min)
if (following) suspicionScore += if (weakFollowing) 20 else 40
else if (distinctLocations >= 2) suspicionScore += 20

// Duration-based scoring (capped at +10 while the phone has not moved)
if (durationMinutes >= 30) suspicionScore += if (phoneStill) 10 else 25
else if (durationMinutes >= 15) suspicionScore += 10

// Owner state from the tracker's frame
if (ownerState == TrackerOwnerState.SEPARATED) suspicionScore += 10

// Proximity-based scoring
if (isPossessionSignal) suspicionScore += 30
else if (avgRssi > -60) suspicionScore += 15

// Reduce for passing traffic
if (isPassingBy) {
    suspicionScore = (suspicionScore * 0.3).toInt()
}
```

Where, over the readings of the last 30 minutes, `isPossessionSignal` is `closeAcrossMotion` or (3+ readings, `avgRssi > -55`, `rssiVariance < 36.0`), and `isPassingBy` is not `closeAcrossMotion` and (fewer than 2 places, presence under 15 minutes, and `avgRssi < -75 || rssiVariance > 64.0`).

### User-Adjustable Thresholds

The four sliders on the Bluetooth LE page in Settings > Protection change these thresholds through `detection/config/ThresholdMapping.kt` (applied by `BleDetectionHandler.applyThresholds`). With the sliders at their defaults the built-in values above apply unchanged.

| Slider (`BleThresholds`) | Slider default | Detector threshold | Built-in value |
|--------------------------|----------------|--------------------|----------------|
| `minRssiForAlert` | -80 dBm | Minimum RSSI considered at all | -90 dBm |
| `proximityAlertRssi` | -50 dBm | Possession RSSI | -55 dBm |
| `trackingDurationMs` | 5 min | Suspicious duration | 30 min |
| `minSeenCountForTracking` | 3 | Distinct locations for "following" | 3 |

RSSI sliders shift the threshold by the same number of dB as the slider is moved from its default; duration and count sliders scale it proportionally. The -60 dBm "close proximity" level and the passing-by and variance limits are fixed.

---

## 5. Threat Scoring System

### How Tracker Threat Scores Are Calculated

**Base Threat Scores by Device Type**:

The risk level column is the reference stalking rating of the app's tracker table; it does not enter the score.

| Device Type | Base Score | Risk Level |
|-------------|------------|------------|
| Apple AirTag | 60 | HIGH |
| Apple Find My network device (AirPods, accessory, Apple device) | 55 (60 by the service UUID alone) | - |
| Tile Tracker | 55 | CRITICAL (weak anti-stalking) |
| Samsung SmartTag | 55 | MEDIUM |
| Tracker by standard frame (`0xFCB2` / `0xFEAA`) | 55 (`0xFEAA` with protection mode off: 40, or 50 for a tag that accepts no connections) | - |
| Chipolo by its own service data (`0xFE33`) | 55 | - |
| Generic BLE Tracker (by name) | 50 | HIGH (no anti-stalking) |
| iBeacon / Eddystone beacon | 15 | - |
| Axon Signal (activated, confirmed) | 95 | CRITICAL |
| Axon Signal (unconfirmed burst) | 55 | - |
| Raven Gunshot Detector | 100 | CRITICAL |
| Cellebrite Forensics | 95 | CRITICAL |

Trackers whose frame says they are separated from their owner get +5 on the base score.

### Score Adjustment Based on Stalking Analysis

```kotlin
val assessedScore = when {
    nearOwnerHeld -> minOf(threatScore, if (analysis.isPassingBy) 30 else 40)  // Owner nearby, not following
    analysis.suspicionScore >= 80 -> maxOf(threatScore, 90)  // Critical - likely stalking
    analysis.suspicionScore >= 60 -> maxOf(threatScore, 75)  // High - suspicious
    analysis.suspicionScore >= 40 -> maxOf(threatScore, 60)  // Medium - investigate
    analysis.isPassingBy && lowerWhenPassingBy -> minOf(threatScore, 30) // Reduce for passing traffic
    unassessed || onlineAppleHeld -> minOf(threatScore, 40)  // Nothing known yet
    else -> threatScore
}
val adjustedThreatScore = if (rideHeld) 69 else assessedScore
```

The holds (`TrackerRows` in `BleTrackerRows.kt`, `SharedRide` in `BleTrackerSharedRide.kt`) change only the stored score; every sighting still counts in the following analysis:

- `nearOwnerHeld`: the tag's own frame says its owner is near and it is not following you. Not for Apple devices (class 0).
- `unassessed`: under 15 minutes at one place, suspicion score 0, not separated.
- `onlineAppleHeld`: an Apple device with a network connection, 15 minutes or longer at one known place, while the phone has not moved and hears it weaker than the possession RSSI.
- `rideHeld`: an Apple device or a tag near its owner is following, but one shared ride explains it so far. It stays MEDIUM until it is still with you after a stop or on another trip.

`lowerWhenPassingBy` is false for a tracker found by its name, and the first three holds need it too, so a name match is never stored below its pattern score. The threat level is derived from the adjusted score with the standard bands (CRITICAL 90+, HIGH 70+, MEDIUM 50+, LOW 30+, INFO below 30).

### Suspicion Levels and Actions

The suspicion score is not stored; the detection shows the reasons that made it up. The table is guidance on what to do at each level.

| Score Range | Level | Color | Action |
|-------------|-------|-------|--------|
| 80-100 | CRITICAL | RED | Call 911 if danger. Document. Contact hotline. |
| 60-79 | HIGH | ORANGE | Search belongings/vehicle. Document. Consider police. |
| 40-59 | MEDIUM | YELLOW | Monitor across locations. Casual search. |
| 20-39 | LOW | BLUE | Keep scanning. Monitor for reappearance. |
| 0-19 | MINIMAL | GREEN | Likely passing tracker. Continue monitoring. |

---

### How Tracker Detections Are Listed and Alerted

**Address rotation.** Sightings are kept per device in `TrackerFollowingLedger`. A new address is linked to a known tracker only on evidence of a hand-over: same device type and advert format, the old address last heard at most 2 minutes before the new one appeared and silent for at least 90 seconds since, and a first RSSI within 12 dB of the old address's last RSSI. If more than one device fits, or the old address is heard again, the addresses stay separate devices. The "distinct locations" count on a tracker row and on the Following Pattern card come from this ledger. The advert format includes the fixed fields of the tracker frames (Find My device class, unwanted-tracking network and owner state, Find My Device key size and mode), so addresses are never linked across those.

**One row per device.** While the link holds, a tracker that rotates its address stays on one row (`TrackerDeviceKey`: the ledger's first address of the device). A tracker heard only once, weaker than -85 dBm, gets its row at the second sighting 30 seconds or more later, unless it is MEDIUM or above or a separated tag; a new address that may be a hand-over waits up to 90 seconds, unless it is HIGH or above (`BleTrackerRows.kt`). The ledger records these sightings meanwhile.

**History across restarts.** Every sighting written to the ledger is also stored in the encrypted database (table `tracker_sightings`, added in schema version 15; `data/repository/TrackerSighting.kt`, `service/BleTrackerPersistence.kt`): address, device type, advert format, time, RSSI, position, position accuracy and last motion time. When scanning starts the trackers toggle is read first (nothing is recorded, stored or restored until it is known); then the rows of the last 24 hours, or of the retention period when shorter, are replayed into the ledger, so place counts and presence survive a restart of the scanning process, an update or a reboot. Rows are kept for at most 24 hours and 60,000 rows. Nothing is written in ephemeral mode, during a capture replay or while the storage setting could not be read; with "store location with detections" off the rows carry no position (so places do not survive a restart). The rows are deleted with the detection history (clear, retention period, switching ephemeral mode on, quick wipe, screen-lock purge, nuke) and when the trackers switch is turned off; while it is off nothing is recorded, in memory or on disk. A retention period shorter than a day also prunes the in-memory ledger. A wipe announces itself to both processes (`detection/framework/TrackerHistoryWipeSignal.kt`, a package-local broadcast): the scanning service drops its ledger and pending writes, and the Flipper Zero link in the main process drops its address tracker and unwanted-tracking history. The Flipper path follows the same trackers toggle (nothing kept until it is read or while it is off; adverts are still classified) and keeps at most 4 hours of history.

**Quiet trackers.** The Bluetooth LE row in Settings > Protection has one switch per brand (AirTag, Tile, SmartTag) and one for other trackers, all off by default (`quietAirTags`, `quietTiles`, `quietSmartTags`, `quietOtherTrackers`; rule in `data/QuietTrackerPolicy.kt`). With a brand's switch on, an ordinary tracker of that brand raises no notification, vibration, popup or watch alert and is hidden from the history list until you choose to show hidden ones. It is still detected, stored, re-sighted, fed to the following ledger and correlation, and exported. A switch never applies when any of these holds:

- the detection is behavioural (for example `TRACKER_FOLLOWING`)
- its threat level is HIGH or CRITICAL
- it is part of a cross-domain correlation that carries evidence about the tracker itself, today a Following Pattern ("Tracker Network", "Spatial Clustering", timing and coordinated-surveillance correlations only say it was near other things, and never count)
- you confirmed it as a threat

The AirTag switch covers the whole Find My family (`AIRTAG` and `APPLE_FIND_MY_DEVICE`), including third-party Find My tags; its label says so. The "Other trackers" switch covers `GENERIC_BLE_TRACKER`, which includes the standard-frame trackers. `TRACKING_DEVICE` cannot be quieted. "Tracker Network" and "Spatial Clustering" pattern cards whose members are all quieted ordinary trackers are hidden with them. A quieted tracker that later escalates alerts as it would with the switch off.

**Your own devices.** A tracker you marked as yours ("This is mine") is still recorded and shown, but its tracker and following alerts are not raised. This applies to the exact address you marked (`OwnDeviceMatcher` in `data/repository/OwnDevice.kt`) and, for a Bluetooth tracker that rotates its address (AirTag, SmartTag), to the new addresses the ledger links to it (`TrackerDeviceKey.isOwnByKey`). The mark ends when that link does; a name never carries it.

**Place baselines.** A device that is regularly seen at one of your saved places can have its notification lowered there (`baseline/PlaceBaselinePolicy.kt`). This never changes what is detected, stored or scored, and it never applies to a CRITICAL or confirmed detection, to a behavioural detection, or to a tracker that was also seen away from the place.

---

## 6. Real-World Sources

### Apple AirTag Stalking Reports

- **EFF Investigation**: [How Flock Safety Cameras Can Be Used to Track Your Car](https://www.eff.org/deeplinks/2024/03/how-flock-safety-cameras-can-be-used-track-your-car)
- **Apple Safety Documentation**: [What to do if you get an alert that an AirTag is with you](https://support.apple.com/en-us/HT212227)
- **Vice News**: Coverage of AirTag stalking cases and police reports

### Tile Anti-Stalking Criticism

- **Tile "Scan and Secure"**: Opt-in only feature, not automatic
- **Consumer Reports**: Analysis of tracker anti-stalking features
- **Life360 Acquisition**: Privacy concerns following Tile acquisition

### Academic Research on Tracker Abuse

- **University Studies**: Domestic violence advocates report increasing tracker-facilitated stalking
- **NNEDV (National Network to End Domestic Violence)**: Tech safety resources at techsafety.org

### Raven/ShotSpotter Research

- **GainSec Research**: BLE vulnerability analysis exposing GPS, battery, and network data
- **October 2025 Announcement**: Flock Safety's "human distress" detection expansion
- **ACLU Reports**: Civil liberties concerns about acoustic surveillance

### News Coverage of Stalking Cases

- **Multiple news outlets**: Documented cases of AirTag stalking
- **Police department reports**: Increasing reports of tracker-based stalking
- **Court cases**: Legal precedents for tracker-based stalking charges

### Manufacturer Safety Documentation

- **Apple**: [AirTag and Find My Safety](https://www.apple.com/newsroom/2022/02/an-update-on-airtag-and-unwanted-tracking/)
- **Samsung**: SmartThings Find privacy documentation
- **Tile**: Scan and Secure feature documentation

### Cell Site Simulator Information

- **EFF**: [Cell Site Simulators/IMSI Catchers](https://www.eff.org/pages/cell-site-simulatorsimsi-catchers)
- **ACLU**: [Stingray Tracking Devices](https://www.aclu.org/issues/privacy-technology/surveillance-technologies/stingray-tracking-devices)

### Mobile Forensics

- **EFF**: [Cellebrite Information](https://www.eff.org/pages/cellebrite)
- **Vice**: [GrayKey iPhone Unlocker](https://www.vice.com/en/article/graykey-iphone-unlocker-goes-on-sale-to-cops/)

---

## 7. Runbook: Responding to Detections

### If Tracker Detected

#### Step 1: Document Everything
- Take screenshots with timestamps and locations
- Note the MAC address, device type, and signal strength
- Record the time and your location
- Do NOT destroy the tracker - it is evidence

#### Step 2: Physical Search Locations

### Physical Search Locations Diagram

```mermaid
graph TB
    subgraph VEHICLE["Vehicle Search Locations"]
        direction TB
        V1[Wheel Wells<br/>magnetic cases]
        V2[Front/Rear Bumpers<br/>inside cavities]
        V3[OBD-II Port Area<br/>under dashboard]
        V4[Trunk/Cargo Area<br/>under liner]
        V5[Under Seats<br/>in seat tracks]
        V6[Glove Compartment<br/>hidden areas]
        V7[Sun Visor<br/>behind mirror]
        V8[Fuel Door Area]
    end

    subgraph PERSONAL["Personal Items Search"]
        direction TB
        P1[Bag Pockets<br/>all compartments]
        P2[Jacket Lining<br/>seams and hems]
        P3[Shoes<br/>heel area, insoles]
        P4[Wallet<br/>Tile Slim sized]
        P5[Coat Pockets<br/>inner and outer]
        P6[Hat/Cap<br/>inner band]
    end

    subgraph ITEMS["Commonly Tracked Items"]
        direction TB
        I1[Phone Case<br/>between case and phone]
        I2[Laptop Bag<br/>all pockets]
        I3[Luggage<br/>exterior pockets]
        I4[Keychain<br/>attached trackers]
        I5[Pet Items<br/>collar, leash]
        I6[Backpack<br/>hidden pockets]
    end

    SEARCH([Start Physical Search]) --> VEHICLE
    SEARCH --> PERSONAL
    SEARCH --> ITEMS

    style VEHICLE fill:#ffec99,stroke:#f59f00
    style PERSONAL fill:#b2f2bb,stroke:#2f9e44
    style ITEMS fill:#a5d8ff,stroke:#1971c2
    style V1 fill:#ff8787,stroke:#c92a2a
    style V2 fill:#ff8787,stroke:#c92a2a
    style V3 fill:#ff8787,stroke:#c92a2a
```

**Common hiding spots** (from the app's reference table, `DetectionPatterns.trackerSpecifications`):

**For AirTags**:
- Car wheel wells (magnetic cases available)
- Bag pockets and lining
- Jacket pockets
- Phone cases
- Keychains
- Shoes (heel area)
- OBD-II port area
- Under car seats
- Luggage

**For Tiles**:
- Wallets (Tile Slim)
- Key rings
- Bag pockets
- Stuck to objects (Sticker)
- Car interior
- Coat linings

**For SmartTags**:
- Keychains
- Bags/pockets
- Car interior
- Pet collars
- Luggage

#### Step 3: Confirmation Methods by Tracker Type

**AirTag Confirmation**:
1. Use Apple "Tracker Detect" app (free on Android)
2. NFC tap AirTag to see owner info and serial
3. Wait for automatic sound (8-24 hours)
4. iPhone: Look for "AirTag Found Moving With You" notification
5. iPhone 11+: Use Precision Finding

**Tile Confirmation**:
1. Use Tile "Scan and Secure" feature (opt-in required)
2. Press Tile button 3x to make it ring
3. Tile Slim is credit-card sized - check wallets
4. Cannot tap to identify (no NFC)

**SmartTag Confirmation**:
1. Galaxy: "Unknown Tag Detected" auto-alerts
2. Use SmartThings app to scan
3. Non-Galaxy: Download "SmartThings Find" app
4. Press button to ring
5. SmartTag+ AR finder on Galaxy

#### Step 4: Evidence Preservation
- Photograph the tracker BEFORE removing the battery
- Note the serial number if visible
- Use a Faraday bag or metal container to stop transmission
- Do NOT destroy or throw away the tracker

---

### If Stalking Suspected

### Stalking Response Flowchart

```mermaid
flowchart TD
    START([Tracker Following You?]) --> CONFIRM{Confirmed<br/>following pattern?}

    CONFIRM -->|No| MONITOR[Continue Monitoring<br/>Track across locations]
    MONITOR --> START

    CONFIRM -->|Yes| DOC[Document Everything<br/>Screenshots, timestamps, locations]

    DOC --> SEARCH[Physical Search<br/>Check vehicle, bags, clothes]

    SEARCH --> FOUND{Tracker<br/>Found?}

    FOUND -->|Yes| PRESERVE[DO NOT DESTROY<br/>Remove battery only<br/>Faraday bag for storage]
    PRESERVE --> EVIDENCE[Photograph tracker<br/>Note serial number<br/>Document location found]
    EVIDENCE --> POLICE[Contact Police<br/>File report with evidence<br/>Request incident number]

    FOUND -->|No| CONT_MON[Continue Monitoring<br/>Use detection app]
    CONT_MON --> PATTERN{Pattern<br/>continues?}

    PATTERN -->|Yes| PROF[Consider Professional Help<br/>Private investigator<br/>Vehicle inspection service]
    PATTERN -->|No| RESOLVED([Keep App Active<br/>Stay Vigilant])

    PROF --> POLICE

    POLICE --> PROTECT{Need<br/>Protection?}

    PROTECT -->|Yes| ORDER[Protective Order<br/>Document all incidents<br/>Consult DV advocate]
    PROTECT -->|No| CASE([Case Filed<br/>Follow up as needed])

    ORDER --> CASE

    DANGER{Immediate<br/>Danger?}
    DANGER -->|Yes| CALL911[CALL 911<br/>Go to safe location]
    CALL911 --> DOC

    style CALL911 fill:#ff6b6b,stroke:#c92a2a,color:#fff
    style DANGER fill:#ff8787,stroke:#c92a2a
    style PRESERVE fill:#ffd43b,stroke:#f59f00
    style POLICE fill:#74c0fc,stroke:#1971c2
    style RESOLVED fill:#69db7c,stroke:#2f9e44
```

#### Immediate Actions:

1. **DOCUMENT** - Screenshots with timestamps/locations
2. **DO NOT DESTROY** - It's evidence. Removing battery is OK.
3. **If in danger, call 911**
4. **Faraday bag/metal container** stops transmission
5. **Note who had access** to your belongings/vehicle/home

#### What NOT To Do:

- **DO NOT confront stalker directly** - can escalate to violence
- **DO NOT destroy tracker before documenting** - evidence is critical
- **DO NOT ignore repeated detections** - pattern indicates targeting
- **DO NOT post on social media** - alerts stalker you are aware

#### Support Resources:

### Support Resources Flowchart

```mermaid
flowchart TD
    START([Need Help?]) --> DANGER{Immediate<br/>Danger?}

    DANGER -->|YES| CALL911[CALL 911 NOW<br/>Go to safe location immediately]
    CALL911 --> SAFE[Once Safe<br/>Contact support resources]

    DANGER -->|NO| ASSESS{What type<br/>of help needed?}

    ASSESS -->|Stalking/DV| DV[National DV Hotline<br/>1-800-799-7233<br/>24/7 confidential]

    ASSESS -->|Tech Safety| TECH[NNEDV Tech Safety<br/>techsafety.org<br/>Privacy planning]

    ASSESS -->|Legal Help| LEGAL[Document Everything<br/>Photos, timestamps, locations]
    LEGAL --> POLICE_REP[File Police Report<br/>Get incident number]
    POLICE_REP --> ORDER[Consider Protective Order<br/>Consult DV advocate or attorney]

    ASSESS -->|Stalking Prevention| SPARC[SPARC<br/>stalkingawareness.org<br/>Education and resources]

    ASSESS -->|Online Harassment| CCRI[Cyber Civil Rights Initiative<br/>cybercivilrights.org<br/>Image abuse, online threats]

    DV --> SAFE_PLAN([Create Safety Plan])
    TECH --> SAFE_PLAN
    SPARC --> SAFE_PLAN
    CCRI --> SAFE_PLAN
    ORDER --> SAFE_PLAN

    style CALL911 fill:#ff6b6b,stroke:#c92a2a,color:#fff
    style DANGER fill:#ff8787,stroke:#c92a2a
    style DV fill:#b197fc,stroke:#7950f2
    style SAFE_PLAN fill:#69db7c,stroke:#2f9e44
```

| Resource | Contact |
|----------|---------|
| **National Domestic Violence Hotline** | **1-800-799-7233** (24/7) |
| SPARC (Stalking Prevention) | stalkingawareness.org |
| Cyber Civil Rights Initiative | cybercivilrights.org |
| Tech Safety (NNEDV) | techsafety.org |

#### Law Enforcement Contact

1. **Non-emergency line** for documentation
2. Bring screenshots and documentation
3. Request incident number for records
4. Ask about protective orders if appropriate

#### Protective Orders

- Document all incidents with dates, times, locations
- Consult with domestic violence advocate
- Consider consulting an attorney
- Keep records of all communications

---

## 8. Smart Home Device Context

### Ring (Amazon) Privacy Concerns

| Attribute | Value |
|-----------|-------|
| Manufacturer | Ring (Amazon) |
| Law Enforcement Sharing | **YES** |
| Details | 2,500+ police partnerships. Can request footage without user consent. |
| Retention | 60 days |

**Recommendations**:
- Disable Neighbors app
- Minimize cloud storage
- Review sharing settings

**Threat Score**: 40

---

### Nest (Google) Data Practices

| Attribute | Value |
|-----------|-------|
| Manufacturer | Google/Nest |
| Law Enforcement Sharing | **YES** |
| Details | Can share via legal process. Always-on microphones. |
| Retention | 30 days (paid) |

**Recommendations**:
- Review Google Activity settings
- Disable "Familiar face" detection

**Threat Score**: 35

---

### Eufy (Anker) Concerns

| Attribute | Value |
|-----------|-------|
| Manufacturer | Eufy/Anker |
| Law Enforcement Sharing | Claimed NO |
| Details | **Claims "local only" but caught sending thumbnails to cloud (2022).** |
| Storage | Local |

**Recommendations**:
- Be skeptical of "local only" claims
- Monitor network traffic

**Threat Score**: 35

---

### Blink (Amazon) Concerns

| Attribute | Value |
|-----------|-------|
| Manufacturer | Blink (Amazon) |
| Law Enforcement Sharing | **YES** |
| Details | Same as Ring - Amazon ownership. |
| Retention | 60 days |

**Recommendations**:
- Use local Sync Module
- Same concerns as Ring

**Threat Score**: 40

---

### Which Devices Share with Law Enforcement

| Device | Shares with LE | Method |
|--------|----------------|--------|
| Ring | Yes | Neighbors app, direct requests |
| Blink | Yes | Amazon ownership |
| Nest/Google | Yes | Legal process |
| ADT | Yes | Professional monitoring |
| Vivint | Yes | Professional monitoring |
| Wyze | Unknown | Cloud-dependent |
| Eufy | Claimed No | But caught sending to cloud |
| Arlo | Unknown | Cloud storage |

---

## 9. MAC Randomization

### How Trackers Rotate Addresses

Modern BLE trackers rotate their MAC addresses to prevent simple tracking:

| Tracker | Rotation Interval |
|---------|-------------------|
| Apple AirTag | ~15 minutes |
| Tile | ~10-15 minutes |
| Samsung SmartTag | ~15 minutes |
| Generic | Varies |

### How Detection Still Works

Despite MAC randomization, detection remains effective through:

1. **Manufacturer Data Patterns**
   - Apple devices include manufacturer ID `0x004C`
   - Tile includes manufacturer ID `0x067C`
   - Samsung includes manufacturer ID `0x0075`

2. **Service UUIDs**
   - Find My: `7DFC9000-7D1C-4951-86AA-8D9728F8D66C`
   - Tile: `0xFEED`, `0xFEEC`, `0xFD84` (`0000FEED-0000-1000-8000-00805F9B34FB` etc.)
   - SmartTag: `0000FD5A-0000-1000-8000-00805F9B34FB`

3. **Payload Patterns**
   - Find My frame type and length, and the device class in its status octet
   - Unwanted-tracking (`0xFCB2`) and Find My Device (`0xFEAA`) service data frames

4. **Address Hand-Over**
   - A new address is linked to a known tracker only when an old address of the same device type and advert format went silent just before it appeared, with a similar RSSI (see [How Tracker Detections Are Listed and Alerted](#how-tracker-detections-are-listed-and-alerted))
   - Ambiguous cases stay separate devices

### Signature-Based Tracking

The system identifies trackers by their "signature" rather than MAC address (`FindMyFrame.parse` in `detection/handler/BleTrackerFrames.kt`):

```kotlin
// Find My "offline finding": type 0x12 + length 0x19 (separated) or 0x02 (near owner).
// Type 0x07 is AirPods-style proximity pairing, not a tracker, and is not matched.
if (bytes.size < 2 || (bytes[0].toInt() and 0xFF) != PAYLOAD_TYPE) return null
val ownerState = when (bytes[1].toInt() and 0xFF) {
    LENGTH_SEPARATED -> TrackerOwnerState.SEPARATED
    LENGTH_NEAR_OWNER -> TrackerOwnerState.NEAR_OWNER
    else -> return null
}
// status octet: bits 4-5 device class, bits 6-7 battery
```

---

## 10. Known Limitations

### Trackers That Cannot Be Detected

1. **GPS-Only Trackers**
   - Devices that use only cellular/GPS (no Bluetooth)
   - LTE-connected trackers without BLE advertising
   - Satellite-based trackers

2. **Passive RFID Tags**
   - Tags that only respond when interrogated
   - Do not actively broadcast

3. **Extremely Short-Range Devices**
   - NFC-only tags
   - Devices with minimal broadcast range

4. **Custom/Modified Trackers**
   - Devices with removed/disabled BLE
   - Trackers programmed to not advertise

### Time Delays in Detection

1. **Rate Limiting**
   - Same device (address): 30-second cooldown between detections
   - Prevents alert fatigue but may delay detection

2. **Stalking Pattern Detection**
   - Requires multiple sightings at different locations
   - Minimum 5 minutes between location visits to count as "new"
   - 24-hour analysis window (kept across restarts, see [History across restarts](#how-tracker-detections-are-listed-and-alerted))
   - A position fix older than 2 minutes on a phone that has moved since is not counted as a place
   - With "store location with detections" off, places are not stored and start again after a restart

3. **AirTag Sound Delay** (Apple's behaviour, not this app's)
   - Apple's sound alert: 8-24 hours after separation
   - Not immediate notification

### Platform Limitations

1. **Android BLE Scanning Restrictions**
   - Background scanning limited by Android power management
   - Location permission required for BLE scanning
   - Some devices throttle BLE scans

2. **Cross-Platform Alert Gaps**
   - Samsung SmartTag alerts: Galaxy only
   - Apple AirTag alerts: Best on iOS
   - Tile alerts: Opt-in only

3. **Manufacturer Data Availability**
   - Some devices may not expose manufacturer data
   - BLE scan records vary by Android version

4. **Extended Advertisements**
   - Received only on adapters that support extended advertising or the coded PHY; elsewhere the 256-bit Find My Device frame and extended-only advertisers are not seen

### Frame Decoding Limits

- The Find My device class is read from observed behaviour (AirGuard), not from an Apple specification; a second-generation AirTag can show as "Find My accessory".
- Find My Device network frames are also sent by earbuds and phones that take part in Google's network, so an "Other Tracker" of that kind is not necessarily a tag.
- The unwanted-tracking advertisement is only sent by trackers of networks that implement it.
- The battery and mode in a Find My Device frame are encrypted for the owner and are not read.

### False Positive Scenarios

- Neighbor with same commute pattern
- Legitimate AirTag on someone's keys near you
- Public transit WiFi that matches patterns
- Office building with security equipment
- Retail tracking beacons

---

## Appendix: Detection Constants Reference

```kotlin
// RSSI Threshold
const val DEFAULT_RSSI_THRESHOLD = -90

// Advertising Rate Detection
const val ADVERTISING_RATE_SPIKE_THRESHOLD = 20f  // packets/second
const val NORMAL_ADVERTISING_RATE = 1f            // packets/second

// Rate Limiting
const val DETECTION_RATE_LIMIT_MS = 30000L        // 30 seconds, per address

// Manufacturer IDs
const val MANUFACTURER_ID_APPLE = 0x004C
const val MANUFACTURER_ID_NORDIC = 0x0059
const val MANUFACTURER_ID_SAMSUNG = 0x0075
const val MANUFACTURER_ID_TILE = 0x067C
const val MANUFACTURER_ID_GOOGLE = 0x00E0
const val MANUFACTURER_ID_XUNTONG = 0x09C8        // Flock Penguin battery pack

// BLE Spam Detection (Flipper Zero)
const val BLE_SPAM_DETECTION_WINDOW_MS = 20_000L
const val APPLE_SPAM_THRESHOLD = 30
const val FAST_PAIR_SPAM_THRESHOLD = 25
const val DEVICE_NAME_CHANGE_THRESHOLD = 12
const val SPAM_THREAT_SCORE_THRESHOLD = 70

// Stalking Detection (BleDetectionHandler properties)
val MIN_LOCATIONS_FOR_FOLLOWING = 3
val SAME_LOCATION_RADIUS_METERS = 50.0
val TRACKER_ANALYSIS_WINDOW_HOURS = 24
val TRACKER_POSSESSION_RSSI = -55
val SUSPICIOUS_DURATION_MINUTES = 30
const val MAX_TRACKER_FIX_AGE_MS = 2 * 60_000L

// Signal rules (BleTrackerSignal) and motion (TrackerMotionEvidence)
const val POSSESSION_MAX_VARIANCE = 36.0          // dB^2
const val PASSING_BY_MIN_VARIANCE = 64.0          // dB^2
const val PASSING_BY_MAX_AVERAGE_RSSI = -75
const val MIN_READINGS_FOR_POSSESSION = 3
const val PASSING_BY_MAX_MINUTES = 15L
const val MIN_MOTION_SPAN_MS = 3 * 60_000L

// Places (DistinctPlaces) and following (TrackerFollowingRule)
const val DEFAULT_MIN_INTERVAL_MS = 5 * 60 * 1000L
const val MAX_ACCURACY_ALLOWANCE_METERS = 100.0
const val STATIONARY_OVERRIDE_METERS = 500.0
const val BELOW_BUILTIN_MIN_SPAN_MS = 15 * 60_000L

// Ledger (TrackerFollowingLedger)
const val DEFAULT_PRESENCE_GAP_MS = 20 * 60 * 1000L
const val DEFAULT_HANDOVER_MAX_GAP_MS = 2 * 60 * 1000L
const val DEFAULT_CONFIRM_SILENCE_MS = 90 * 1000L
const val DEFAULT_HANDOVER_MAX_RSSI_DELTA_DB = 12
const val DEFAULT_MAX_AGE_MS = 24 * 60 * 60 * 1000L
```

The first groups are defined in `detection/config/DetectionConstants.kt` (`Common` and `Ble`) and re-exported by `BleDetectionHandler` (except XUNTONG). The stalking detection values are properties of `BleDetectionHandler`; `MIN_LOCATIONS_FOR_FOLLOWING`, `TRACKER_POSSESSION_RSSI` and `SUSPICIOUS_DURATION_MINUTES` follow the user's sliders and show their built-in defaults here. The signal, motion and following-rule constants are in `detection/handler/BleTrackerAnalysis.kt` and `BleTrackerMotion.kt`, the place and ledger constants in `detection/framework/TrackerFollowingLedger.kt`. The `-50` / `-40` proximity constants of `DetectionConstants.Common` are not used by the BLE handler.

---

**Document Version**: 1.0
**Based on Code Version**: `detection/handler/BleDetectionHandler.kt` and its split files (`BleDetectionModels.kt`, `BleTrackerAnalysis.kt`, `BleTrackerFrames.kt`, `BleTrackerRows.kt`, `BleTrackerSharedRide.kt`, `BleFrameChecks.kt`, `BleBeaconSightings.kt`, `BleTrackerMotion.kt`, `BleSignatureChecks.kt`, `BleAxonSignatures.kt`, `BleNameOnlyRules.kt`, `BleFlockSignatures.kt`, `BleVendorSignatureChecks.kt`, `BleSpamDetection.kt`, `BleSpamAttribution.kt`), `service/BleExtendedScan.kt`, `service/BleTrackerPersistence.kt`, `data/repository/TrackerSighting.kt`, `detection/framework/TrackerFollowingLedger.kt`, `data/model/DetectionPatterns.kt`, `DetectionPatternsIdentityTables.kt`, `BleNamePatterns.kt`
**Last Updated**: See git history
