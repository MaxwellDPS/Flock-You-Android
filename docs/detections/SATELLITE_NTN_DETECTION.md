# Satellite/NTN (Non-Terrestrial Network) Detection System

**Document Version:** 1.1
**Last Updated:** January 2026
**Implementation Reference:** `monitoring/SatelliteMonitor.kt` (+ `SatelliteTracker.kt`, `SatelliteDetermination.kt`, `SatelliteExpectation.kt`, `SatelliteTransportWatcher.kt`, `ForcedSatelliteCorrelation.kt`, `SatelliteMonitorConnection.kt`, `SatelliteMonitorManager.kt`, `SatelliteManagerBridge.kt`, `SatelliteAnomalyKeys.kt`), `monitoring/SatelliteNameMatcher.kt`, `service/SatelliteForcedEvidence.kt`, `detection/handler/SatelliteDetectionHandler.kt`

---

## Table of Contents

1. [Overview](#1-overview)
2. [Supported Satellite Services](#2-supported-satellite-services)
3. [Legitimate Satellite Providers](#3-legitimate-satellite-providers)
4. [Detection Methods](#4-detection-methods)
5. [Threat Scoring System](#5-threat-scoring-system)
6. [Environmental Context](#6-environmental-context)
7. [Real-World Sources](#7-real-world-sources)
8. [Runbook: Responding to Detections](#8-runbook-responding-to-detections)
9. [Physical Constraints Reference](#9-physical-constraints-reference)
10. [Known Limitations](#10-known-limitations)
11. [Future Considerations](#11-future-considerations)

---

## 1. Overview

### What is NTN (Non-Terrestrial Network)?

Non-Terrestrial Networks (NTN) refer to cellular networks that use satellites, aircraft, or other airborne platforms as base stations instead of traditional ground-based cell towers. Standardized under 3GPP Release 17, NTN enables smartphones to communicate directly with satellites using existing LTE and 5G NR protocols.

The key technological components include:

- **3GPP Release 17**: Initial NTN specifications for NB-IoT and LTE over satellite
- **3GPP Release 18**: Enhanced NTN support including 5G NR over satellite
- **NB-IoT NTN**: Narrowband IoT optimized for satellite communication (used by Skylo/Google)
- **LTE NTN**: Standard LTE adapted for satellite propagation delays (used by T-Mobile Starlink)

### Direct-to-Cell Satellite Services

Direct-to-cell (D2C) or Direct-to-Device (D2D) satellite services represent a paradigm shift in satellite communications. Unlike traditional satellite phones that require specialized hardware, D2C services work with standard smartphones by:

1. Using existing cellular spectrum allocated for satellite use
2. Implementing 3GPP NTN protocols in modern smartphone modems
3. Deploying large satellite antennas to compensate for phone antenna limitations
4. Utilizing LEO (Low Earth Orbit) constellations for lower latency

Current active D2C services include:
- **T-Mobile + Starlink** (USA, launched July 2025)
- **One NZ + Starlink** (New Zealand, launched January 2025)
- **Google Pixel + Skylo** (Multiple countries)
- **Apple iPhone + Globalstar** (Emergency SOS only)

### Satellite Service Comparison

The following diagram provides a visual comparison of major satellite service providers:

```mermaid
%%{init: {'theme': 'base', 'themeVariables': { 'primaryColor': '#1a365d', 'primaryTextColor': '#fff', 'primaryBorderColor': '#2c5282', 'lineColor': '#4a5568', 'secondaryColor': '#2d3748', 'tertiaryColor': '#1a202c'}}}%%
flowchart TB
    subgraph legend["Satellite Service Comparison"]
        direction TB

        subgraph tmobile["T-Mobile Starlink"]
            tm_orbit["Orbit: LEO (540 km)"]
            tm_latency["Latency: 30-100ms"]
            tm_services["Services: SMS, MMS, Limited Data"]
            tm_status["Status: Active (July 2025)"]
        end

        subgraph skylo["Google/Skylo"]
            sk_orbit["Orbit: LEO"]
            sk_latency["Latency: Low"]
            sk_services["Services: Emergency SOS Only"]
            sk_status["Status: Active"]
        end

        subgraph apple["Apple Globalstar"]
            ap_orbit["Orbit: LEO (1,400 km)"]
            ap_latency["Latency: 50-120ms"]
            ap_services["Services: Emergency SOS, Find My"]
            ap_status["Status: Active"]
        end

        subgraph iridium["Iridium"]
            ir_orbit["Orbit: LEO (780 km)"]
            ir_latency["Latency: 35-80ms"]
            ir_services["Services: Global Voice/Data"]
            ir_status["Status: Active"]
        end

        subgraph inmarsat["Inmarsat"]
            in_orbit["Orbit: GEO (35,786 km)"]
            in_latency["Latency: 280-600ms"]
            in_services["Services: Maritime/Aviation"]
            in_status["Status: Active"]
        end
    end
```

### Why Monitoring Satellite Connections Matters

Satellite connectivity introduces new security considerations:

1. **Harder to Audit**: Satellite infrastructure is controlled by a small number of operators, making independent security auditing difficult compared to terrestrial networks.

2. **Forced Downgrade Risk**: An attacker could jam terrestrial signals to force a device onto satellite, where interception may be easier or regulatory oversight differs.

3. **Cross-Border Implications**: Satellite communications traverse different jurisdictions with varying legal protections for communications privacy.

4. **Less Encryption Scrutiny**: NTN protocols are newer and may have implementation weaknesses that have not been as thoroughly audited as mature terrestrial protocols.

5. **Location Tracking**: Satellite connections require precise location data for beam pointing, which could be exploited for tracking if the system is compromised.

### Legitimate vs Suspicious Usage

**Legitimate Satellite Usage:**
- Remote wilderness areas (hiking, camping)
- Maritime environments (ships at sea)
- Aviation (commercial and private aircraft)
- Emergency SOS situations
- Rural areas without cellular coverage
- Natural disaster zones with damaged infrastructure

**Suspicious Satellite Usage:**
- Urban areas with excellent cellular coverage
- Indoor locations (physically impossible for satellite signals)
- Sudden switch to satellite when terrestrial signal was strong
- Unknown or unrecognized satellite network identifiers
- Timing characteristics inconsistent with space-based transmission (not observable by an Android app; see section 10)

---

## 2. Supported Satellite Services

### T-Mobile Starlink Direct to Cell

T-Mobile's partnership with SpaceX represents the first large-scale commercial D2C service in the United States.

#### Service Details

| Specification | Value |
|--------------|-------|
| **Launch Date** | July 23, 2025 |
| **Satellite Count** | 650 active satellites |
| **Orbital Altitude** | 540 km (LEO) |
| **Coverage Area** | 500,000 square miles (US) |
| **Orbital Speed** | 17,000 mph |

#### Network Identification

The service displays the following network names on connected devices:
- `T-Mobile SpaceX` (Primary identifier)
- `T-Sat+Starlink` (Alternative identifier)
- `T-Satellite` (Service brand name)
- `Starlink` (Fallback display)

**MCC/MNC Codes:**
- MCC: `310` (United States)
- MNC List: `260`, `200`, `210`, `220`, `230`, `240`, `250`, `270`, `310`, `490`, `660`, `800`

#### Capabilities

| Feature | Status |
|---------|--------|
| SMS | Supported |
| MMS | Supported (added late 2025) |
| Voice | Not yet (coming 2026) |
| Limited Data | Select apps only |
| Emergency 911 | Supported |
| Location Sharing | Supported |

**Supported Apps for Data:**
- WhatsApp
- Google Maps
- AllTrails
- AccuWeather
- X (Twitter)
- T-Life

#### Technical Specifications

| Parameter | Value |
|-----------|-------|
| Standard | 3GPP Release 17 |
| Access Technology | LTE (T-Mobile spectrum) |
| Spectrum Type | Mid-band |
| Typical Latency | 30 ms |
| Maximum Latency | 100 ms (under load) |
| Message Send Time (Typical) | 10 seconds |
| Message Send Time (Max) | 60 seconds |
| Beamforming | Yes |
| TDMA | Yes |
| HARQ Processes | 32 (increased for NTN) |
| Channel Bandwidth Options | 5, 10, 15, 20, 30 MHz |

#### Pricing

| Customer Type | Price |
|--------------|-------|
| T-Mobile (Experience Beyond) | Free |
| AT&T/Verizon Customers | $10/month |

#### Compatible Devices

**Apple:**
- iPhone 14, 14 Plus, 14 Pro, 14 Pro Max
- iPhone 15, 15 Plus, 15 Pro, 15 Pro Max
- iPhone 16, 16 Plus, 16 Pro, 16 Pro Max

**Google:**
- Pixel 9, 9 Pro, 9 Pro XL, 9 Pro Fold
- Pixel 10, 10 Pro, 10 Pro XL

**Samsung:**
- Galaxy S23, S23+, S23 Ultra
- Galaxy S24, S24+, S24 Ultra
- Galaxy S25, S25+, S25 Ultra
- Galaxy Z Fold5, Z Fold6
- Galaxy Z Flip5, Z Flip6

**Motorola:**
- moto g play 2026, moto edge 2025, moto g 5G 2025
- moto g 2024, moto g power 5G 2025
- moto razr 2024, moto razr+ 2024
- moto razr 2025, moto razr+ 2025, moto razr ultra 2025
- moto edge 2024, moto edge 2022
- moto g stylus 2024

---

### Google/Skylo (Pixel Satellite SOS)

#### Network Identification

- `Skylo`
- `Skylo NTN`
- `Satellite SOS`
- `Emergency Satellite`

#### Supported Regions

As of January 2026:
- United States (including Hawaii, Alaska, Puerto Rico)
- Canada
- France
- Germany
- Spain
- Switzerland
- United Kingdom
- Australia

#### Supported Devices

**Pixel 9 Series:**
- Pixel 9
- Pixel 9 Pro
- Pixel 9 Pro XL
- Pixel 9 Pro Fold

**Pixel 10 Series:**
- Pixel 10
- Pixel 10 Pro
- Pixel 10 Pro XL

**Pixel Watch:**
- Pixel Watch 4 (First smartwatch with NB-NTN capability)

#### Technical Specifications

| Parameter | Value |
|-----------|-------|
| Standard | 3GPP Release 17 NB-IoT NTN |
| Modem (Pixel 9) | Exynos 5400 |
| Modem (Pixel 10) | MediaTek T900 |
| Supports SOS | Yes |
| Supports Location Sharing | Yes (new in Android 16) |
| Supports SMS | Carrier dependent |
| Emergency Partner | Garmin Response |
| Free Service Period | 2 years |

#### Android API Indicators

| Component | Value |
|-----------|-------|
| System Service | `SATELLITE_SERVICE` |
| Feature Flag | `android.hardware.telephony.satellite` |
| Manager Class | `android.telephony.satellite.SatelliteManager` |
| Permission | `android.permission.SATELLITE_COMMUNICATION` |

---

### Apple Emergency SOS via Satellite

Apple pioneered consumer satellite connectivity with the iPhone 14, partnering with Globalstar for emergency communications.

#### Network Identification

- `Emergency SOS`
- `Satellite SOS`
- `Globalstar Emergency`

#### Satellite Partner

Globalstar operates the satellite constellation supporting Apple's Emergency SOS service.

#### Supported Countries

As of January 2026:
- United States
- Canada
- United Kingdom
- France
- Germany
- Ireland
- Austria
- Belgium
- Italy
- Luxembourg
- Netherlands
- Portugal
- Spain
- Switzerland
- Australia
- New Zealand
- Japan

#### Supported Devices

**iPhone 14 Series:**
- iPhone 14, 14 Plus, 14 Pro, 14 Pro Max

**iPhone 15 Series:**
- iPhone 15, 15 Plus, 15 Pro, 15 Pro Max

**iPhone 16 Series:**
- iPhone 16, 16 Plus, 16 Pro, 16 Pro Max

#### Technical Specifications

| Parameter | Value |
|-----------|-------|
| Protocol | Proprietary (Globalstar MSS) |
| Constellation Size | 24 satellites |
| Orbital Altitude | 1,400 km (LEO) |
| Supports Emergency SOS | Yes |
| Supports Find My | Yes (iPhone 14+) |
| Supports SMS | No (emergency messaging only) |
| Supports Voice | No |
| Free Service Period | 2 years with iPhone purchase |
| Message Send Time (Typical) | 15 seconds |
| Message Send Time (Max) | 60 seconds |

#### Frequency Bands

| Band | Range |
|------|-------|
| L-band (user to satellite) | 1610-1618 MHz |
| S-band (satellite to user) | 2483-2500 MHz |

---

## 3. Legitimate Satellite Providers

### Orbit Type and Latency Overview

The following diagram illustrates the relationship between orbital altitude and signal latency:

```mermaid
%%{init: {'theme': 'base', 'themeVariables': { 'primaryColor': '#1a365d'}}}%%
flowchart TB
    subgraph space["ORBITAL ALTITUDES AND LATENCIES"]
        direction TB

        subgraph geo["GEO - Geostationary Earth Orbit"]
            geo_alt["Altitude: 35,786 km"]
            geo_lat["Latency: 200-600ms"]
            geo_providers["Providers: Inmarsat, Thuraya"]
        end

        subgraph meo["MEO - Medium Earth Orbit"]
            meo_alt["Altitude: 2,000-35,000 km"]
            meo_lat["Latency: 80-200ms"]
            meo_providers["Providers: O3b (SES)"]
        end

        subgraph leo["LEO - Low Earth Orbit"]
            leo_alt["Altitude: 500-2,000 km"]
            leo_lat["Latency: 20-80ms"]
            leo_providers["Providers: Starlink, Iridium, Globalstar"]
        end

        subgraph ground["GROUND-BASED SPOOFING"]
            ground_alt["Altitude: 0 km (Earth surface)"]
            ground_lat["Latency: <10ms"]
            ground_warning["IMPOSSIBLE FROM SPACE - INDICATES SPOOFING"]
        end
    end

    geo --> meo --> leo --> ground

    style ground_warning fill:#c53030,color:#fff
    style ground fill:#742a2a
```

### Globalstar (Apple Partner)

| Specification | Value |
|--------------|-------|
| Display Name | Globalstar |
| Constellation Type | LEO |
| Orbital Altitude | 1,400 km |
| Satellite Count | 24 |
| Coverage | Global (excluding extreme polar regions) |
| Typical Latency | 50 ms |
| Maximum Latency | 120 ms |

**Frequency Bands:**
- L-band Uplink: 1610-1618 MHz
- S-band Downlink: 2483-2500 MHz

**Primary Use Cases:**
- Apple iPhone Emergency SOS
- SPOT satellite messengers
- Asset tracking
- Maritime communications

**Legitimate Usage Context:**
- Emergency situations
- SOS messaging
- SPOT device users
- iPhone satellite features

---

### Iridium (Global Coverage)

Iridium is unique as the only satellite network providing true global coverage, including polar regions.

| Specification | Value |
|--------------|-------|
| Display Name | Iridium |
| Constellation Type | LEO |
| Orbital Altitude | 780 km |
| Satellite Count | 66 (plus spares) |
| Coverage | Global (including polar regions) |
| Typical Latency | 35 ms |
| Maximum Latency | 80 ms |

**Frequency Band:**
- L-band: 1616-1626 MHz

**Primary Use Cases:**
- Satellite phones
- Garmin InReach devices
- Maritime safety
- Aviation communications
- Military and government
- Remote IoT

**Legitimate Usage Context:**
- InReach device users
- Garmin satellite communicators
- Satellite phone users
- Maritime and aviation professionals

---

### Inmarsat (Maritime/Aviation)

| Specification | Value |
|--------------|-------|
| Display Name | Inmarsat |
| Constellation Type | GEO |
| Orbital Altitude | 35,786 km |
| Satellite Count | 14 (I-4, I-5, I-6 series) |
| Coverage | Global (between 76N and 76S latitude) |
| Typical Latency | 280 ms |
| Maximum Latency | 600 ms |

**Frequency Band:**
- L-band: 1525-1559 MHz

**Primary Use Cases:**
- Maritime communications (GMDSS)
- Aviation communications (SwiftBroadband)
- Government and military
- BGAN terminals
- IsatPhone handsets

**Legitimate Usage Context:**
- Maritime environments (ships)
- Aircraft communications
- BGAN terminal users
- IsatPhone users

---

### Thuraya (Regional Coverage)

| Specification | Value |
|--------------|-------|
| Display Name | Thuraya |
| Constellation Type | GEO |
| Orbital Altitude | 35,786 km |
| Satellite Count | 2 (Thuraya 2 and 3) |
| Coverage | Europe, Africa, Middle East, Central Asia, South Asia, Australia |
| Typical Latency | 250 ms |
| Maximum Latency | 500 ms |

**Frequency Band:**
- L-band: 1525-1559 MHz

**Primary Use Cases:**
- Satellite phones (Thuraya X5-Touch, XT-PRO)
- Journalists in remote areas
- NGO and humanitarian organizations
- Oil and gas operations
- Expeditions

**Non-Covered Regions:**
- North America
- South America
- Central America

---

### Expected Latencies by Provider

| Provider | Orbit Type | Min RTT | Typical RTT | Max RTT |
|----------|-----------|---------|-------------|---------|
| Starlink/T-Mobile | LEO (540 km) | 20 ms | 30 ms | 100 ms |
| Iridium | LEO (780 km) | 20 ms | 35 ms | 80 ms |
| Globalstar | LEO (1,400 km) | 25 ms | 50 ms | 120 ms |
| Thuraya | GEO (35,786 km) | 200 ms | 250 ms | 500 ms |
| Inmarsat | GEO (35,786 km) | 200 ms | 280 ms | 600 ms |

---

## 4. Detection Methods

### Implementation Status: What Runs on the Device

`SatelliteMonitor` runs one evaluation loop (`startEvaluationLoop` / `evaluate()`) over every active subscription; the evaluation itself is `monitoring/SatelliteTracker.kt` (pure, no Android types). Every satellite-attached subscription is evaluated on its own: two SIMs on satellite at once are two connections, each with its own anomalies. Device-level signals (modem link, satellite transport, satellite radio on) say nothing about which subscription they belong to and go with the primary subscription, whose state is the one published. The interval is the satellite scan interval setting (`satelliteScanIntervalSeconds`, default 5 s, clamped to 5-60 s). Telephony callbacks (API 31+), SatelliteManager modem / enabled-state changes and satellite-transport changes only wake the loop early, at most once per second; evaluations are serialized by a mutex. While a subscription is not on satellite, every evaluation adds its terrestrial signal to that subscription's baseline (`TerrestrialBaseline`).

How a satellite connection is recognised (`SatelliteClassification` in `SatelliteAnomalyKeys.kt`, state machine `SatelliteDetermination` in `SatelliteDetermination.kt`):

- Known Starlink / Skylo names count whenever a serving network is reported (an operator name, a PLMN or the NTN flag). Generic tokens (`SAT`, `SATELLITE`, `NTN`, `D2D`) count unless the platform explicitly reports the registration as terrestrial. An explicit NTN registration flag counts even with an ordinary operator name. Names are matched token by token (`SatelliteNameMatcher`), not by substring, so "INDOSAT" or "COMCAST" do not match `SAT` / `AST`.
- Platform signals are authoritative while live: a SatelliteManager modem link (system / OEM builds), the satellite radio switched on (public enabled-state listener, Android 16+, used only where no modem-state callback exists), and a network with `TRANSPORT_SATELLITE` (`SatelliteTransportWatcher`, Android 15+, `ACCESS_NETWORK_STATE` only; it sees a link only while a data network exists on it, so Satellite SOS datagram sessions are invisible to it).
- The evidence set is `REGISTRATION_FLAG`, `MODEM_STATE`, `NETWORK_TRANSPORT`, `SESSION_ENABLED` and `NETWORK_NAME`. The connection is **platform-confirmed** when any evidence other than the name is present. Only the subscription's own NTN registration flag (or no name being relied on) confirms the *network* (`networkConfirmed`): device-level evidence says a satellite link exists somewhere on the phone, not that this named network is it, so it does not suppress `UNKNOWN_SATELLITE_NETWORK` or the band check.
- NR-ARFCN is never used to decide that a connection is satellite, because every NTN band overlaps a terrestrial band.

The state machine reports `UNCHANGED`, `CONNECTED`, `UPDATED` or `DISCONNECTED`. A connection ends when the subscription is back on a terrestrial network, when the platform ends the link, when the radio is switched off, or after at least 3 checks over 10 s without service. Link drops inside one open satellite session are one connection. Connection anomalies fire only on `CONNECTED`; the band check runs once per NR-ARFCN per connection, and the forced-to-satellite check repeats for a short while after the attach.

The anomalies that `SatelliteMonitor` raises:

| Anomaly (`SatelliteAnomalyType`) | Monitor severity | Trigger |
|---|---|---|
| `SATELLITE_SWITCHOVER` | INFO | Every new satellite connection. Informational only; `SatelliteDetectionHandler` does not store it. |
| `UNEXPECTED_SATELLITE_CONNECTION` | MEDIUM (LOW on an expected service) | The subscription's last terrestrial sample better than -100 dBm is younger than 5,000 ms plus one evaluation interval, or a good signal was lost abruptly within the 3 minutes before the attach. |
| `SATELLITE_IN_COVERED_AREA` | MEDIUM | As above, and coverage was steadily strong: at least 4 samples in the 2 minutes up to the last usable one, all at least 10 dB above the usable level (-90 dBm by default). |
| `UNKNOWN_SATELLITE_NETWORK` | HIGH, or MEDIUM on the SIM's own carrier | Provider cannot be identified, the network name is not blank, and the network is not confirmed by its own registration flag. |
| `RAPID_SATELLITE_SWITCHING` | MEDIUM | 3 or more satellite connections (this one included) in the last 60 seconds. |
| `NRARFCN_NTN_BAND_INVALID` | MEDIUM | A name-only link, not a direct-to-cell provider, whose registered NR cell's NR-ARFCN is outside the NTN ranges. |
| `FORCED_TO_SATELLITE` | LOW, MEDIUM, HIGH or CRITICAL | Other detectors' evidence that terrestrial service was disrupted at the attach (see Forced Downgrade Attack Detection). |

The -100 dBm, 5,000 ms, 3 and 60 s values are the defaults of the threshold sliders (`SatelliteThresholds`), applied in the monitor by `SatelliteMonitor.applyThresholds` via `ThresholdMapping.satellite`. The handler has no second threshold filter.

**Expected service.** Detection settings > Satellite has a "my carrier or phone has satellite service" choice (`DetectionSettings.satelliteServiceExpected`; null until the user chooses, then the phone's `android.hardware.telephony.satellite` feature decides). A link is the user's expected service (`SatelliteExpectation.linkExpected`) only when that is true, the phone is not on 2G or an unknown radio type, and the network itself is confirmed by Android (its registration flag, or a session known only from device-level signals with no network name relied on) or is the SIM's own carrier. On an expected link, `UNEXPECTED_SATELLITE_CONNECTION` is raised at LOW instead of MEDIUM and the MEDIUM "your carrier's name, not confirmed by Android" form of `UNKNOWN_SATELLITE_NETWORK` is not raised. Nothing else changes.

**Pattern toggles** (`SatellitePattern`): `UNEXPECTED_SATELLITE`, `UNKNOWN_SATELLITE_NETWORK`, `SATELLITE_IN_COVERAGE`, `RAPID_SATELLITE_SWITCHING`, `NTN_BAND_MISMATCH`, `FORCED_TO_SATELLITE`. The ESSENTIAL protection preset enables all of them except `RAPID_SATELLITE_SWITCHING` (`data/ProtectionPreset.kt`). A stored, unmodified ESSENTIAL selection from an older version (the removed `FORCED_HANDOFF` and `DOWNGRADE_TO_SATELLITE`) is updated once (`migrateEssentialSatellitePatterns` in `data/DetectionSettings.kt`).

**There is no RTT, timing, Doppler or orbit measurement.** Android exposes none of these for NTN links to an app, and the earlier network RTT probe was removed (it sent traffic off-device and did not measure the radio link). Nothing in the monitor touches the network.

### Detection Decision Flowchart

The following flowchart shows the checks run when a new satellite connection is seen:

```mermaid
%%{init: {'theme': 'base', 'themeVariables': { 'primaryColor': '#1a365d'}}}%%
flowchart TD
    A[New Satellite Connection] --> S[SATELLITE_SWITCHOVER: INFO, not stored]
    A --> B{Usable terrestrial sample within window, or abrupt loss?}
    B --> |Yes| C{Expected service?}
    C --> |Yes| C1[UNEXPECTED_SATELLITE_CONNECTION: LOW]
    C --> |No| C2[UNEXPECTED_SATELLITE_CONNECTION: MEDIUM]
    B --> |Yes| D{Steady strong coverage for 2 min?}
    D --> |Yes| D1[SATELLITE_IN_COVERED_AREA: MEDIUM]

    A --> E{Provider known or network confirmed?}
    E --> |No, SIM's own carrier, radio type known and not 2G| E1{Expected service?}
    E1 --> |No| E2[UNKNOWN_SATELLITE_NETWORK: MEDIUM]
    E --> |No, other network| E3[UNKNOWN_SATELLITE_NETWORK: HIGH]

    A --> F{Connections in rapid-switching window >= 3?}
    F --> |Yes| F1[RAPID_SATELLITE_SWITCHING: MEDIUM]

    A --> G{Interference-type cellular finding / jamming / abrupt loss / recent trusted cells?}
    G --> |1 sign| G1[FORCED_TO_SATELLITE: LOW, MEDIUM if jamming]
    G --> |2 signs| G2[FORCED_TO_SATELLITE: HIGH]
    G --> |3-4 signs| G3[FORCED_TO_SATELLITE: CRITICAL]

    style E3 fill:#c53030,color:#fff
    style G2 fill:#c53030,color:#fff
    style G3 fill:#742a2a,color:#fff
    style S fill:#276749,color:#fff
```

### Unexpected Satellite Switch Detection

**Anomaly:** `UNEXPECTED_SATELLITE_CONNECTION` (pattern `UNEXPECTED_SATELLITE`)
**Severity:** MEDIUM; LOW when the link is the user's expected service

This detection identifies when a device switches to satellite connectivity shortly after a usable terrestrial signal.

**Live Logic (`SatelliteAnomalyRules.onConnection`, `TerrestrialBaseline.assess`):**

```kotlin
val lastGood = samples.lastOrNull { it.dbm > minGoodDbm }   // -100 dBm by default
val within = age < windowMs   // unexpectedWindowMs (5,000 ms) + evaluation interval
```

**Indicators Evaluated:**
- Last terrestrial sample of the subscription that went to satellite better than -100 dBm (for a modem-only session, the most recent such sample of any subscription)
- That sample is younger than the window at the switch, or a good signal (8 dB above the usable level) was lost abruptly in the 3 minutes before it (`TerrestrialBaseline.ABRUPT_LOSS_WINDOW_MS`; sign (c) below)
- Whether the link is the user's expected service (lowers the level to LOW; the detection is still stored)

There is no user-initiated or urban-area input.

---

### Forced Downgrade Attack Detection

**Anomalies:** `SATELLITE_IN_COVERED_AREA` (pattern `SATELLITE_IN_COVERAGE`), `FORCED_TO_SATELLITE` (pattern `FORCED_TO_SATELLITE`)
**Severity:** MEDIUM; LOW to CRITICAL

Describes jammer-based attacks that force devices from terrestrial networks (5G/LTE) to satellite connections. Android shows an app nothing of the satellite link itself, so both checks look at the moment of the attach: was terrestrial service disrupted rather than simply absent?

#### Forced Downgrade Attack Sequence

```mermaid
%%{init: {'theme': 'base', 'themeVariables': { 'primaryColor': '#1a365d'}}}%%
sequenceDiagram
    participant A as Attacker
    participant T as Terrestrial Tower
    participant P as Phone
    participant S as Satellite
    participant M as Monitoring System

    Note over P,T: Normal Operation
    P->>T: Connected via LTE/5G
    T->>P: Strong signal (-70 dBm)
    M->>M: Record terrestrial baseline

    Note over A: Attack Begins
    A->>T: Deploy RF Jammer
    A->>P: Jam terrestrial frequencies

    Note over P,T: Signal Degradation
    T--xP: Signal blocked/degraded
    P->>P: Terrestrial signal lost

    Note over P,S: Fallback to Satellite
    P->>S: Initiate satellite connection
    S->>P: Satellite link established

    Note over A,S: Potential Interception
    A->>S: Monitor satellite uplink
    A->>A: Intercept communications

    Note over M: Detection Triggered
    M->>M: Compare attach with terrestrial baseline
    M->>M: Read stored cellular / jamming detections and trusted cells
    M->>M: Raise SATELLITE_IN_COVERED_AREA / FORCED_TO_SATELLITE

    rect rgb(127, 29, 29)
        Note over A,S: HIGH RISK: Communications may be compromised
    end
```

**Attack Pattern:**
1. Attacker deploys radio jammer targeting terrestrial frequencies
2. Device loses terrestrial connectivity despite good coverage
3. Device falls back to satellite connection
4. Attacker may intercept satellite communications or force specific routing

**`SATELLITE_IN_COVERED_AREA`:** the switch came out of steady, strong terrestrial coverage: every sample in the 2 minutes before the newest one is at least 10 dB above the usable level, there are at least 4, and the newest is the last usable sample and inside the unexpected-connection window, or was followed by an abrupt loss. A phone walking out of coverage shows falling samples and does not qualify.

**`FORCED_TO_SATELLITE` (`ForcedSatelliteCorrelation`, inputs from `service/SatelliteForcedEvidence.kt`):** four signs, three from other detectors' stored data on this device and one from this monitor's own terrestrial record:

| Sign | Counts when |
|------|-------------|
| (a) Interference-type cellular finding | A `CELLULAR` detection whose kind means terrestrial service was interfered with (2G downgrade, SDM forced 2G, neighbour collapse, suspicious network ID, registration reject, cell barring) above INFO, or any cellular finding at HIGH or above; first seen within 5 minutes before the attach and no later than the last poll that still saw this subscription off satellite. Rows the user marked false positive do not count. Plain cell changes or signal steps (what a drive out of coverage produces) do not count |
| (b) Jamming | A `GNSS_JAMMING` / `RF_JAMMER` detection (or `GNSS_JAMMER` / `RF_JAMMER` device type) from 5 minutes before to 2 minutes after the attach. GNSS signal loss and multipath count only at HIGH or above |
| (c) Abrupt terrestrial loss | The subscription's last usable signal was at a good level (8 dB above the usable level) and the very next reading had no usable signal or was 15 dB or more weaker; a gradual fade does not count. Losses during the user's own satellite session (radio on or modem not off), and up to 30 s after it, are not recorded |
| (d) Terrestrial service working here recently | Trusted terrestrial cells of the cellular detector within 500 m of the current position that it saw within 5 minutes before the attach; having been here before is not enough. Cells with a satellite name and cells seen at or after the attach do not count |

Test-mode detections are left out.

**Severity Levels:**
- **CRITICAL**: 3 or 4 signs
- **HIGH**: 2 signs
- **MEDIUM**: 1 sign, and it is jamming
- **LOW**: any other single sign (an abrupt loss alone stays LOW: a tunnel, a lift or a tower going down look the same)

An ordinary drive out of coverage fades gradually and produces no interference-type cellular finding and no jamming, so at most (d) holds: LOW.

The check runs at the attach and on later evaluations until the 2-minute jamming grace period plus one interval has passed, and is raised again only when the number of signs grows. When the pattern (or satellite detection) is off, no evidence is read.

---

### Unknown Provider Detection

**Anomaly:** `UNKNOWN_SATELLITE_NETWORK` (pattern `UNKNOWN_SATELLITE_NETWORK`)
**Severity:** HIGH; MEDIUM when the name is on the SIM's own carrier

Validates satellite network identifiers against known providers.

Provider identification is token-based (`SatelliteNameMatcher.detectProvider`): Starlink (`STARLINK`, `SPACEX`, `T-SAT`, `TSAT`, `T-SATELLITE`, `TMO SAT`), Skylo (`SKYLO`, `SATELLITE SOS`), Globalstar, AST SpaceMobile (`AST`, `SPACEMOBILE`, or PLMN 310410), Lynk, Iridium, Inmarsat. A link with only a generic satellite name or the NTN flag on a T-Mobile US PLMN (`T_MOBILE_PLMNS`) is taken as Starlink. The anomaly is raised only when the provider is unknown, the network name is not blank, and the network is not confirmed by its own registration flag (device-level evidence does not vouch for a named network). Apart from those PLMNs, MCC/MNC, frequency and coverage are not validated at this step.

#### Provider Validation Flowchart

```mermaid
%%{init: {'theme': 'base', 'themeVariables': { 'primaryColor': '#1a365d'}}}%%
flowchart TD
    A[Satellite Connection Detected] --> B[Extract Network Name]
    B --> C{Known Provider?}

    C --> |Yes| K[No unknown-network anomaly]
    C --> |No| D{Name blank or network confirmed?}

    D --> |Yes| K
    D --> |No| E{Registered on 2G or unknown radio type?}

    E --> |Yes| H[HIGH: Unknown Satellite Network]
    E --> |No| F{SIM's own carrier?}

    F --> |No| H
    F --> |Yes| G{Expected service?}

    G --> |Yes| K
    G --> |No| M[MEDIUM: Carrier name not confirmed by Android]

    style H fill:#c53030,color:#fff
    style K fill:#276749,color:#fff
```

"SIM's own carrier" means the registered PLMN is the SIM's home PLMN, or the network name carries the SIM operator's brand ("Rogers Satellite" on a Rogers SIM). On 4G/5G that name cannot be set by a rogue cell; on 2G it can, so 2G, or an unknown radio type, always gets the HIGH verdict.

**Known Satellite Networks** (names matched by the app):
- T-Mobile Starlink: `T-Mobile SpaceX`, `T-Sat+Starlink`, `Starlink`, `T-Satellite`, `T-SAT`, `TSAT`, `TMO SAT`, `SpaceX`
- Skylo NTN: `Skylo`, `Skylo NTN`, `Satellite SOS`
- Other providers: `Globalstar`, `AST SpaceMobile`, `Lynk`, `Iridium`, `Inmarsat`

**Alert Trigger:**
A name-only satellite connection whose provider cannot be identified raises a HIGH anomaly. The detection is classified as `SATELLITE_NTN`; it is classified as `STINGRAY_IMSI` (and raised one level) only when it is not on the SIM's own carrier and its NR cell is also on a terrestrial frequency.

---

### Frequency Band Validation

**Anomaly:** `NRARFCN_NTN_BAND_INVALID` (pattern `NTN_BAND_MISMATCH`)
**Severity:** MEDIUM

Verifies that claimed satellite connections use appropriate NTN frequency bands.

While a satellite connection is active, the monitor reads the NR-ARFCN of the registered NR cell and compares it with these downlink ranges (`SatelliteMonitor.NTNBands`):

| NR-ARFCN range | Band |
|---|---|
| 303600-311800 | L-band (n253/n255) |
| 434000-440000 | S-band (n256) |
| 496700-500000 | S-band (n254) |

An ARFCN outside all three is reported (once per ARFCN per connection) only for a link whose network is not confirmed by its own registration flag, not T-Mobile Starlink, and not a direct-to-cell provider (Starlink, AST SpaceMobile, Lynk), whose satellites use the carrier's terrestrial spectrum (`SatelliteClassification.shouldReportTerrestrialBand`). Connections with no NR cell (for example NB-IoT NTN) are not checked.

**3GPP NTN Frequency Bands (TS 38.101-5, TS 36.102):**

| Band | Uplink (MHz) | Downlink (MHz) | Description | Release |
|------|-------------|----------------|-------------|---------|
| n253 | - | 1518-1525 | MSS L-band | Rel-17 |
| n254 | - | 2483.5-2500 | MSS (S-band downlink) | Rel-17 |
| n255 | 1626-1660 | 1525-1559 | MSS L-band | Rel-17 |
| n256 | 1980-2010 | 2170-2200 | MSS S-band | Rel-17 |
| n510 | 27500-29500 | 17700-20200 | Ka-band | Rel-18 |
| n511 | 27500-30000 | 17700-21200 | Ka-band | Rel-18 |
| n512 | 42500-43500 | (TDD) | Ka-band TDD | Rel-18 |

The app checks only the n253-n256 downlink ranges; it uses no uplink range.

---

### Rapid Switching Detection

**Anomaly:** `RAPID_SATELLITE_SWITCHING` (pattern `RAPID_SATELLITE_SWITCHING`)
**Severity:** MEDIUM

Detects abnormally frequent satellite connections that may indicate interference or manipulation.

The anomaly fires on a new connection when the connection events inside the rapid-switching window, this one included, reach the count (`rapidSwitchingCount`, default 3; `rapidSwitchingWindowMs`, default 60,000 ms). Each switch above 3 adds to the threat score (section 5).

---

## 5. Threat Scoring System

### Satellite Anomaly Scoring

`SatelliteDetectionHandler.calculateThreatScore()` starts from the anomaly severity and adds context points. The result is clamped to 0-100.

**Base score by monitor severity:**

| Severity | Base score |
|----------|-----------|
| CRITICAL | 90 |
| HIGH | 75 |
| MEDIUM | 55 |
| LOW | 35 |
| INFO | 15 |

**Context additions:**

| Indicator | Points |
|-----------|--------|
| Last terrestrial signal before the switch better than -90 dBm | +10 |
| Provider unknown, and the network is not flagged non-terrestrial by Android. Not added for a link known only from the phone's own satellite session, except on `UNKNOWN_SATELLITE_NETWORK` | +10 |
| NR cell outside the NTN bands on a name-only, non-direct-to-cell link (not added to `NRARFCN_NTN_BAND_INVALID` itself) | +15 |
| More than 3 satellite connections in the rapid-switching window | +5 per connection above 3, at most +20 |

### Threat Level and Device Type

The threat level is the higher of the severity-derived level (CRITICAL/HIGH/MEDIUM/LOW/INFO map one to one) and the level of the score above. INFO anomalies (`SATELLITE_SWITCHOVER`) are not stored; LOW ones are. Each stored row is keyed by anomaly type and connection episode in `macAddress` (`satellite:<TYPE>:<episode>`, a "Source key", not an address): two anomaly types of one connection are two rows, the same type re-raised in one connection (a forced finding gaining signs, a second NR-ARFCN) updates its row, and a new connection is a new row. The network name is kept in the raw data, not in `ssid` (which the store matches by name with no time window and shares with WiFi).

A detection is classified as `DeviceType.SATELLITE_NTN` (impact factor 1.0) unless it is an `UNKNOWN_SATELLITE_NETWORK` that is not on the SIM's own carrier and whose NR cell is on a terrestrial frequency (a terrestrial transmitter calling itself a satellite). That one is classified as `DeviceType.STINGRAY_IMSI` (impact factor 2.0) and the severity-derived level is raised one step. `NRARFCN_NTN_BAND_INVALID` on its own stays `SATELLITE_NTN`.

Stored detection method per anomaly:

| Anomaly | Detection method |
|---|---|
| `UNEXPECTED_SATELLITE_CONNECTION` | `SAT_UNEXPECTED_CONNECTION` |
| `SATELLITE_IN_COVERED_AREA` | `SAT_DOWNGRADE` |
| `UNKNOWN_SATELLITE_NETWORK`, `NRARFCN_NTN_BAND_INVALID` | `SAT_SUSPICIOUS_NTN` |
| `RAPID_SATELLITE_SWITCHING` | `SAT_FORCED_HANDOFF` |
| `FORCED_TO_SATELLITE` | `SAT_FORCED_FALLBACK` |

`SAT_TIMING_ANOMALY` remains in the enum for old records only; nothing produces it.

The handler also builds `EnrichedDetectorData.Satellite` (provider, how the link was identified, whether it is an expected service, forced-to-satellite signs, last terrestrial signal, NR-ARFCN and band) for the LLM prompt, which is built in `ai/PromptTemplates.kt`.

There are no environmental context multipliers in the scoring.

---

## 6. Environmental Context

The app has no environment input: it does not classify the place (urban, indoor, at sea, on an aircraft) and no environmental context changes a detection's level. The only place-related input is the trusted terrestrial cells within 500 m used by `FORCED_TO_SATELLITE` (section 4). The lists below are guidance for judging a detection by hand.

### Expected Satellite Locations

The following environments have legitimate reasons for satellite connectivity:

#### Aircraft

- **Description:** On commercial or private aircraft
- **Examples:** In-flight, aviation, above 10,000ft
- **Rationale:** Satellite is normal for aircraft environments

#### Maritime

- **Description:** On ships or boats at sea
- **Examples:** Cruise ship, cargo vessel, yacht, ferry in open water
- **Rationale:** Terrestrial coverage unavailable at sea

#### Remote Wilderness

- **Description:** Remote wilderness areas
- **Examples:** National parks, mountain trails, desert, Arctic/Antarctic
- **Rationale:** No terrestrial infrastructure exists

#### Rural Areas Without Coverage

- **Description:** Rural areas with no cellular coverage
- **Examples:** Farmland, remote ranches, isolated communities
- **Rationale:** Terrestrial coverage gaps are common in rural areas

#### Emergency Situations

- **Description:** Emergency situations with damaged infrastructure
- **Examples:** Natural disaster zone, post-hurricane, earthquake affected area
- **Rationale:** Emergency SOS via satellite is a legitimate safety feature

---

### Suspicious Satellite Locations

The following environments should NOT have satellite connectivity:

#### Downtown Urban

- **Description:** Downtown urban areas
- **Why Suspicious:** Excellent cellular coverage expected; satellite suggests forced downgrade

#### Shopping Mall

- **Description:** Inside shopping malls or large buildings
- **Why Suspicious:** No sky visibility for satellite; impossible to receive signal

#### Basement/Underground

- **Description:** Basements or underground locations
- **Why Suspicious:** Physically impossible for satellite signal to reach

#### Office Building

- **Description:** Inside office buildings
- **Why Suspicious:** Good indoor coverage expected; no satellite signal possible

#### Urban Residential

- **Description:** Urban residential areas
- **Why Suspicious:** Good coverage expected; satellite connection is unusual

#### Subway/Metro

- **Description:** Subway or metro stations
- **Why Suspicious:** Underground = no satellite possible; cellular DAS expected

---

## 7. Real-World Sources

### T-Mobile Starlink

- **Official Announcement:** [T-Mobile Direct to Cell](https://www.t-mobile.com/news/network/t-mobile-direct-to-cell)
- **SpaceX Starlink NTN:** [starlink.com](https://www.starlink.com/phones)
- **Coverage Map:** T-Mobile network coverage tools

### 3GPP NTN Specifications

- **TS 38.101-5:** NR User Equipment (UE) radio transmission and reception; Part 5: NTN bands
- **TS 36.102:** NTN frequency bands and channel arrangements
- **3GPP Release 17:** Initial NTN support specifications
- **3GPP Release 18:** Enhanced NTN including 5G NR over satellite

### Satellite Communication Security Research

- **GPS Spoofing Research:** [University of Texas GPS Research](https://radionavlab.ae.utexas.edu/)
- **C4ADS Report:** "Above Us Only Stars" - Analysis of GPS spoofing in conflict zones
- **BlackHat/DEF CON:** Various presentations on satellite security vulnerabilities

### Apple/Google Documentation

- **Apple Emergency SOS via Satellite:** [Apple Support](https://support.apple.com/guide/iphone/use-emergency-sos-via-satellite-iph1e0a71f9d/ios)
- **Google Pixel Satellite SOS:** [Google Support](https://support.google.com/pixelphone/answer/13603492)
- **Android SatelliteManager API:** [Android Developers](https://developer.android.com/reference/android/telephony/satellite/SatelliteManager)

### Global D2C Carrier Partnerships

| Carrier | Country | Partner | Status | Launch Date |
|---------|---------|---------|--------|-------------|
| T-Mobile | USA | Starlink/SpaceX | Active | July 23, 2025 |
| One NZ | New Zealand | Starlink/SpaceX | Active | January 2025 |
| Telstra | Australia | Starlink/SpaceX | Testing | TBD |
| Optus | Australia | Starlink/SpaceX | Testing | TBD |
| Rogers | Canada | Starlink/SpaceX | Testing | TBD |
| KDDI | Japan | Starlink/SpaceX | Testing | TBD |
| Salt | Switzerland | Starlink/SpaceX | Testing | TBD |
| Entel | Chile/Peru | Starlink/SpaceX | Testing | TBD |
| Kyivstar | Ukraine | Starlink/SpaceX | Testing | TBD |
| VMO2 | UK | Starlink/SpaceX | Announced | TBD |
| AT&T | USA | AST SpaceMobile | Testing | TBD |
| Verizon | USA | Skylo | Active | 2025 |
| Orange | France | Skylo | Active | December 11, 2025 |

---

## 8. Runbook: Responding to Detections

### Verification Steps

#### Step 1: Check Phone Status Icon

**Instruction:** Check if your phone shows a satellite icon in the status bar

**Expected Normal:** Satellite icon should only appear when you have no cellular signal

**Suspicious If:** Satellite icon appears while you have strong cellular bars

#### Step 2: Verify Sky Visibility

**Instruction:** Look around - do you have a clear view of the sky?

**Expected Normal:** Satellite connections require direct sky visibility

**Suspicious If:** You're indoors, in a basement, or surrounded by tall buildings

#### Step 3: Check Cellular Settings

**Instruction:** Go to Settings > Network/Cellular > Check your connection type

**Expected Normal:** Should show LTE, 5G, or similar when in normal coverage

**Suspicious If:** Shows satellite/NTN when you're in an urban area with good coverage

### Environmental Verification

#### Check Location Type

**Consider:** Is satellite expected for your current location?

**Satellite Expected:**
- Wilderness, rural areas, at sea, on aircraft

**Satellite Suspicious:**
- Downtown, shopping mall, office building, home with WiFi

#### Ask Others Nearby

**Action:** Ask others nearby if they have cellular signal

**Expected:** If others have good signal, you should too

**Suspicious:** Only your device is forced to satellite while others have normal service

#### Check Coverage Maps

**Action:** Check cellmapper.net or your carrier's coverage map

**Expected:** If map shows good coverage, you should have terrestrial connection

**Suspicious:** Excellent coverage shown but device uses satellite

### Technical Verification

#### Move to Known Coverage Area

**Action:** Move to a location with known good cellular coverage

**Expected:** Device should switch back to terrestrial network quickly

**Suspicious:** Device stays on satellite even in areas with excellent coverage

#### Toggle Airplane Mode

**Action:** Turn airplane mode on for 10 seconds, then off

**Expected:** Device should reconnect to best available network (usually terrestrial)

**Suspicious:** Device immediately reconnects to satellite despite better options

#### Run Latency Test

**Action:** Run a speed test or ping test

**Expected Latencies:**
- LEO satellite: 20-80 ms
- GEO satellite: 250-600 ms

**Suspicious:** Claimed satellite connection with <20 ms latency (physically impossible from space)

### When to Report

**Report Immediately If:**
- Unknown satellite network identifier
- Satellite connection in underground/indoor location
- Latency inconsistent with claimed orbit type
- Multiple devices affected simultaneously
- Occurs repeatedly in same location with good coverage

**Monitor and Document If:**
- Single occurrence in semi-rural area
- Brief satellite connection during network maintenance
- Transition period after exiting indoor location

---

## 9. Physical Constraints Reference

### Physical Constraints Diagram

Reference physics. The app measures none of these quantities (section 10); they help when judging a detection by hand. The following diagram illustrates why certain satellite behaviors are physically impossible:

```mermaid
%%{init: {'theme': 'base', 'themeVariables': { 'primaryColor': '#1a365d'}}}%%
flowchart TB
    subgraph physics["PHYSICAL CONSTRAINTS OF SATELLITE COMMUNICATIONS"]
        direction TB

        subgraph light["Speed of Light Constraint"]
            c["Speed of Light: 299,792 km/s"]
            c --> calc["Signal travel time = Distance / Speed of Light"]
        end

        subgraph times["Minimum Signal Travel Times"]
            leo_time["LEO (540 km): 1.8ms one-way, 3.6ms RTT minimum"]
            meo_time["MEO (20,200 km): 67ms one-way, 134ms RTT minimum"]
            geo_time["GEO (35,786 km): 119ms one-way, 238ms RTT minimum"]
        end

        subgraph practical["Practical Minimums (with processing)"]
            leo_prac["LEO: 15-20ms RTT practical minimum"]
            meo_prac["MEO: 100-130ms RTT practical minimum"]
            geo_prac["GEO: 200-280ms RTT practical minimum"]
        end

        subgraph impossible["IMPOSSIBLE SCENARIOS"]
            ground["Any satellite with RTT < 10ms = GROUND-BASED SPOOFING"]
            indoor["Indoor satellite signal = IMPOSSIBLE (20-40 dB attenuation)"]
            basement["Underground satellite = IMPOSSIBLE (complete blockage)"]
        end

        light --> times --> practical --> impossible
    end

    subgraph attenuation["Signal Attenuation by Material"]
        concrete["Concrete Wall: 20-30 dB loss"]
        metal["Metal Roof: 30-40 dB loss"]
        floor["Each Floor: 10-20 dB cumulative loss"]
        earth["Underground: Complete blockage"]
    end

    style ground fill:#c53030,color:#fff
    style indoor fill:#c53030,color:#fff
    style basement fill:#c53030,color:#fff
```

### Speed of Light Calculations

The speed of light in vacuum is approximately 299,792 km/s (or ~3.33 microseconds per kilometer).

**One-Way Signal Travel Time:**
- LEO (540 km): ~1.8 ms
- MEO (20,200 km - GPS orbit): ~67 ms
- GEO (35,786 km): ~119 ms

**Round-Trip Time (minimum, physics only):**
- LEO (540 km): ~3.6 ms
- MEO (20,200 km): ~134 ms
- GEO (35,786 km): ~238 ms

**Practical Minimum RTT (including processing):**
- LEO: ~15-20 ms
- MEO: ~100-130 ms
- GEO: ~200-280 ms

### Minimum Possible Latencies by Orbit

| Orbit | Altitude | Physics Min RTT | Practical Min RTT | Typical RTT | Max RTT |
|-------|----------|-----------------|-------------------|-------------|---------|
| LEO | 200-2,000 km | 1.3-13.3 ms | 15-20 ms | 20-50 ms | 80-100 ms |
| MEO | 2,000-35,786 km | 13.3-238 ms | 80-100 ms | 100-150 ms | 200 ms |
| GEO | 35,786 km | 238 ms | 200-240 ms | 280-400 ms | 600 ms |

**Physical Threshold:**
- Any claimed satellite connection with RTT < 10 ms is **physically impossible** from space. The app does not measure RTT (section 10), so this is reference only.

### Why Indoor Satellite is Impossible

Satellite signals cannot penetrate:
- Concrete walls (20-30 dB attenuation)
- Metal roofing (30-40 dB attenuation)
- Underground structures (complete blockage)
- Multi-story buildings (cumulative floor attenuation)

**Signal Budget:**
- Satellite transmit power: ~50W
- Free space path loss at LEO: ~175-185 dB
- Received power: ~-155 to -165 dBW (extremely weak)
- Required clear line of sight to function

**Conclusion:** A claimed satellite connection while indoors, in a basement, parking garage, or subway is **physically impossible** and represents either a detection error or deliberate spoofing.

### Frequency Band Allocations

**ITU-R Mobile Satellite Service (MSS) Bands:**

| Band | Frequency Range | Primary Use |
|------|-----------------|-------------|
| L-band | 1.5-1.7 GHz | Mobile satellite voice/data |
| S-band | 2.0-2.4 GHz | Mobile satellite data |
| C-band | 4-8 GHz | Fixed satellite (backhaul) |
| Ku-band | 12-18 GHz | VSAT, direct broadcast |
| Ka-band | 26.5-40 GHz | High-throughput satellite |

**3GPP NTN Allocated Bands:**
- n253: L-band (1518-1525 MHz DL)
- n254: 2483.5-2500 MHz DL (S-band)
- n255: L-band (1525-1559 MHz DL, 1626-1660 MHz UL)
- n256: S-band (2170-2200 MHz DL, 1980-2010 MHz UL)
- n510/n511/n512: Ka-band (future VSAT/ESIM)

---

## 10. Known Limitations

### Limited Android API Access

1. **SatelliteManager Restrictions:** The `android.telephony.satellite.SatelliteManager` API requires system-level permissions (`android.permission.SATELLITE_COMMUNICATION`) not available to third-party apps. The app declares the permission and reaches `SatelliteManager` by reflection (`SatelliteMonitorManager.kt`, `SatelliteManagerBridge.kt`); only OEM/platform builds are granted it, so sideload builds rely on operator names, the `NetworkRegistrationInfo` non-terrestrial flag, the `TRANSPORT_SATELLITE` network callback (Android 15+, `ACCESS_NETWORK_STATE` only) and the public enabled-state listener (Android 16+).

2. **State Change Listeners:** Only basic state change callbacks are available publicly:
   - `registerStateChangeListener`
   - `unregisterStateChangeListener`

3. **System-Only Methods:** Critical methods require system app privileges:
   - `requestIsSupported`
   - `requestIsEnabled`
   - `requestCapabilities`
   - `requestNtnSignalStrength`

4. **No RTT Measurement:** There is no public API to measure round-trip time, timing advance, Doppler or orbit data for a satellite link, and the app makes no network probe. It has no timing-based or orbit-based check.

5. **Satellite SOS Sessions:** A device emergency-messaging session exchanges datagrams through the modem without a data network, so the satellite transport callback does not see it; on sideload installs such a session is visible only through the enabled-state listener (Android 16+) or the operator name.

### Carrier-Specific Implementations

1. **Proprietary Protocols:** Apple's Globalstar implementation uses proprietary protocols not visible to Android.

2. **Network Name Variations:** Carriers may display different network names than documented.

3. **Beta/Test Networks:** Testing networks may use non-standard identifiers.

4. **Regional Differences:** Same carrier may have different implementations across regions.

### New Technology Challenges

1. **Rapidly Evolving Specifications:** 3GPP NTN specs continue to evolve through Release 18 and beyond.

2. **New Providers Emerging:** Additional D2C providers (AST SpaceMobile, Lynk) will require database updates.

3. **Firmware Dependencies:** Satellite modem behavior depends on device-specific firmware.

4. **Limited Historical Data:** NTN is too new to have established baseline behavioral patterns.

5. **False Positive Risk:** Distinguishing legitimate new services from malicious actors is challenging.

---

## 11. Future Considerations

### Expanding Satellite Services

**Near-Term (2026-2027):**
- T-Mobile Starlink voice calling rollout
- AST SpaceMobile commercial service launch
- Additional carrier partnerships worldwide
- Expanded coverage areas for existing services

**Medium-Term (2027-2029):**
- 5G NR over satellite (3GPP Release 18)
- Increased data throughput capabilities
- More device manufacturers supporting NTN
- Potential consumer satellite modems in laptops/tablets

**Long-Term (2029+):**
- Full broadband-quality D2C service
- Integration with 6G planning
- Potential for satellite-only devices

### New Detection Challenges

1. **Increased Legitimacy:** As satellite becomes more common, distinguishing legitimate from suspicious will be harder.

2. **Multi-Orbit Constellations:** Mixed LEO/MEO/GEO operations complicate timing analysis.

3. **Advanced Spoofing:** Attackers may develop more sophisticated timing and frequency spoofing.

4. **Carrier Aggregation:** Simultaneous terrestrial + satellite connections will require new analysis.

5. **Private Networks:** Enterprise satellite deployments may have non-standard configurations.

### 3GPP Roadmap

**Release 17 (Current):**
- NB-IoT over satellite
- LTE over satellite
- Basic NTN architecture

**Release 18 (Ongoing):**
- 5G NR over satellite
- Enhanced mobility
- Coverage enhancement
- Reduced signaling overhead

**Release 19 (Planned):**
- Advanced NTN features
- Improved spectral efficiency
- Enhanced security mechanisms
- Regenerative satellite payloads

### Recommended Updates

1. **Quarterly Database Updates:** Review and update known provider list every 3 months.

2. **New Service Monitoring:** Track announcements from SpaceX, AST, Lynk, and new entrants.

3. **Regulatory Monitoring:** Watch FCC, ITU, and 3GPP for new frequency allocations.

4. **User Feedback Loop:** Incorporate false positive reports to improve detection accuracy.

5. **Academic Collaboration:** Partner with research institutions studying NTN security.

---

## Appendix A: Android SatelliteManager API Reference

### System Service

```kotlin
const val SERVICE_NAME = "satellite"
const val FEATURE = "android.hardware.telephony.satellite"
```

### NT Radio Technology Constants

Android platform values, for reference. The app does not read them; its own `SatelliteMonitor.NTRadioTechnology` takes the radio technology from the data network type (`UNKNOWN` 0, `NR_NTN` 2, `LTE` 5).

| Constant | Value | Description |
|----------|-------|-------------|
| UNKNOWN | 0 | Unknown technology |
| NB_IOT_NTN | 1 | NB-IoT over NTN |
| NR_NTN | 2 | 5G NR over NTN |
| EMTC_NTN | 3 | eMTC over NTN |
| PROPRIETARY | 4 | Proprietary (Apple/Globalstar) |

### Modem State Constants

| State | Value | Description |
|-------|-------|-------------|
| IDLE | 0 | Modem idle |
| LISTENING | 1 | Listening for satellite |
| DATAGRAM_TRANSFERRING | 2 | Actively transferring |
| DATAGRAM_RETRYING | 3 | Retrying transmission |
| OFF | 4 | Modem off |
| UNAVAILABLE | 5 | Service unavailable |
| NOT_CONNECTED | 6 | Not connected |
| CONNECTED | 7 | Connected to satellite |
| ENABLING_SATELLITE | 8 | Enabling mode |
| DISABLING_SATELLITE | 9 | Disabling mode |
| UNKNOWN | -1 | Unknown state |

### Datagram Type Constants

| Type | Value | Description |
|------|-------|-------------|
| UNKNOWN | 0 | Unknown type |
| SOS_MESSAGE | 1 | Emergency SOS |
| LOCATION_SHARING | 2 | Location sharing |
| KEEP_ALIVE | 3 | Keep-alive ping |
| LAST_SOS_STILL_NEED_HELP | 4 | SOS follow-up (need help) |
| LAST_SOS_NO_HELP_NEEDED | 5 | SOS follow-up (resolved) |
| SMS | 6 | SMS message |
| CHECK_PENDING_SMS | 7 | Check for pending SMS |

### Required Permissions

```xml
<uses-permission android:name="android.permission.READ_PHONE_STATE" />
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.SATELLITE_COMMUNICATION" />
```

Note: `SATELLITE_COMMUNICATION` is a system-level permission not available to third-party applications.

---

## Appendix B: Detection Rule Reference

The anomalies `SatelliteMonitor` raises (`SatelliteAnomalyRules` in `SatelliteDetermination.kt`, `ForcedSatelliteCorrelation.kt`) and how `SatelliteDetectionHandler` stores them. See section 4 for the triggers.

| Anomaly | Severity | Pattern toggle | Detection method |
|---------|----------|----------------|------------------|
| `SATELLITE_SWITCHOVER` | INFO | - | not stored |
| `UNEXPECTED_SATELLITE_CONNECTION` | MEDIUM (LOW on an expected service) | `UNEXPECTED_SATELLITE` | `SAT_UNEXPECTED_CONNECTION` |
| `SATELLITE_IN_COVERED_AREA` | MEDIUM | `SATELLITE_IN_COVERAGE` | `SAT_DOWNGRADE` |
| `UNKNOWN_SATELLITE_NETWORK` | HIGH, or MEDIUM on the SIM's own carrier | `UNKNOWN_SATELLITE_NETWORK` | `SAT_SUSPICIOUS_NTN` |
| `NRARFCN_NTN_BAND_INVALID` | MEDIUM | `NTN_BAND_MISMATCH` | `SAT_SUSPICIOUS_NTN` |
| `RAPID_SATELLITE_SWITCHING` | MEDIUM | `RAPID_SATELLITE_SWITCHING` | `SAT_FORCED_HANDOFF` |
| `FORCED_TO_SATELLITE` | LOW, MEDIUM, HIGH or CRITICAL | `FORCED_TO_SATELLITE` | `SAT_FORCED_FALLBACK` |

---

*This documentation is based on `SatelliteMonitor.kt`, `SatelliteDetermination.kt`, `ForcedSatelliteCorrelation.kt` and `SatelliteDetectionHandler.kt` (live detection) and reflects the state of NTN technology as of January 2026. Updates should be made as new services launch and specifications evolve.*
