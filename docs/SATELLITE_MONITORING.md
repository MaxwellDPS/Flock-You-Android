# Flock-You-Android: Satellite Connectivity Monitoring Module

## Overview

This module adds comprehensive satellite connectivity detection and monitoring capabilities to the Flock-You surveillance detection app. It monitors for potentially malicious network manipulation involving satellite connections, particularly relevant for modern phones supporting Direct-to-Cell (D2D) satellite services.

## Supported Satellite Technologies

### 1. T-Mobile Starlink (T-Satellite)

**Launch Date:** July 23, 2025  
**Satellite Count:** 650+ LEO satellites (as of January 2026)  
**Coverage:** Continental US, Hawaii, Alaska, Puerto Rico (500,000+ sq miles)  
**Standard:** 3GPP Release 17

#### Network Identifiers
When connected to T-Mobile Starlink, devices display:
- `T-Mobile SpaceX`
- `T-Sat+Starlink`
- `T-Satellite`

#### Technical Specifications
| Parameter | Value |
|-----------|-------|
| Orbital Altitude | 540 km (LEO) |
| Orbital Speed | ~17,000 mph |
| Typical Latency | 30ms |
| Max Channel BW | 30 MHz |
| HARQ Processes | 32 (increased for NTN) |
| Access Technology | LTE (T-Mobile mid-band spectrum) |

#### Supported Features
- ✅ SMS Text Messaging
- ✅ MMS Picture Messages (late 2025)
- ✅ Emergency 911 Text
- ✅ Location Sharing
- ✅ Limited Data (WhatsApp, Google Maps, AllTrails, AccuWeather, X)
- ⏳ Voice Calls (coming 2026)

#### Compatible Devices (60+ devices)
- **Apple:** iPhone 14/15/16 series
- **Google:** Pixel 9/10 series
- **Samsung:** Galaxy S23/S24/S25, Z Fold/Flip 5/6
- **Motorola:** moto g, edge, razr (2024-2026 models)

### 2. Skylo NTN (Pixel Satellite SOS)

**Provider:** Skylo Technologies  
**Standard:** 3GPP Release 17 NB-IoT NTN  
**Emergency Partner:** Garmin Response

#### Supported Devices
- Pixel 9, Pixel 9 Pro, Pixel 9 Pro XL, Pixel 9 Pro Fold
- Pixel 10, Pixel 10 Pro, Pixel 10 Pro XL
- Pixel Watch 4 (first smartwatch with NB-NTN)

#### Features
- ✅ Satellite SOS (emergency messaging)
- ✅ Location Sharing via Satellite (Android 16 - Pixel 10)
- ✅ Carrier-dependent SMS

#### Regional Availability
- United States (including Hawaii, Alaska, Puerto Rico)
- Canada
- France, Germany, Spain, Switzerland, UK
- Australia

### 3. 3GPP NTN Frequency Bands

From TS 38.101-5 and TS 36.102:

| Band | Uplink (MHz) | Downlink (MHz) | Description | Release |
|------|--------------|----------------|-------------|---------|
| n253 | - | 1518-1525 | MSS L-band | Rel-17 |
| n254 | - | 2483.5-2500 | MSS (S-band downlink) | Rel-17 |
| n255 | 1626-1660 | 1525-1559 | MSS L-band | Rel-17 |
| n256 | 1980-2010 | 2170-2200 | MSS S-band | Rel-17 |
| n510 | 27500-29500 | 17700-20200 | Ka-band | Rel-18 |
| n511 | 27500-30000 | 17700-21200 | Ka-band | Rel-18 |
| n512 | 42500-43500 | TDD | Ka-band | Rel-18 |

Downlink ranges of n253-n256 are the ones the app checks (`SatelliteMonitor.NTNBands`, as NR-ARFCN); the app uses no uplink range.

## Surveillance Detection Heuristics

`SatelliteMonitor` runs one evaluation loop over every active subscription, every 5 seconds by default (the satellite scan interval setting, clamped to 5-60 s); telephony callbacks, SatelliteManager modem / enabled-state changes and satellite-transport changes only wake it early. A connection state machine (`SatelliteDetermination.kt`) decides whether the phone is on satellite from these sources: the operator / SIM operator name, the `NetworkRegistrationInfo` non-terrestrial flag, the SatelliteManager modem state (system / OEM builds), a network with `TRANSPORT_SATELLITE` (Android 15+), and the satellite enabled-state listener (Android 16+). Any source other than the name counts as platform confirmation; only the subscription's own NTN registration flag confirms which network it is (device-level signals do not vouch for a named network). Every satellite-attached subscription is evaluated on its own (`SatelliteTracker.kt`); device-level signals go with the primary one. Connection anomalies are raised only on the disconnected -> connected transition. Stored rows are keyed by anomaly type and connection episode (`satellite:<TYPE>:<episode>` in `macAddress`, no `ssid`).

The anomalies `SatelliteMonitor` raises, the level each is raised at, and the pattern toggle that governs it:

| Anomaly | Level | Pattern toggle |
|---|---|---|
| `SATELLITE_SWITCHOVER` | INFO (informational, never stored) | - |
| `UNEXPECTED_SATELLITE_CONNECTION` | MEDIUM (LOW on an expected service) | `UNEXPECTED_SATELLITE` |
| `SATELLITE_IN_COVERED_AREA` | MEDIUM | `SATELLITE_IN_COVERAGE` |
| `UNKNOWN_SATELLITE_NETWORK` | HIGH, or MEDIUM on the SIM's own carrier | `UNKNOWN_SATELLITE_NETWORK` |
| `RAPID_SATELLITE_SWITCHING` | MEDIUM | `RAPID_SATELLITE_SWITCHING` |
| `NRARFCN_NTN_BAND_INVALID` | MEDIUM | `NTN_BAND_MISMATCH` |
| `FORCED_TO_SATELLITE` | LOW to CRITICAL | `FORCED_TO_SATELLITE` |

**Expected service:** Detection settings > Satellite has a "my carrier or phone has satellite service" choice (`satelliteServiceExpected`; until the user chooses, it follows the phone's `android.hardware.telephony.satellite` feature). A link counts as the user's expected service only when that choice is on, the phone is not on 2G or an unknown radio type, and the network itself is confirmed or is the SIM's own carrier (`SatelliteExpectation.kt`). See `docs/detections/SATELLITE_NTN_DETECTION.md` section 4.

### Unexpected Satellite Connection
**Severity:** MEDIUM (LOW when the link is the user's expected service)

Detects when device switches to satellite shortly after a usable terrestrial signal.

**Indicators:**
- Last terrestrial signal of that subscription better than -100 dBm
- That sample is younger than 5 seconds plus one evaluation interval at the switch, or a good signal was lost abruptly within the 3 minutes before it

The -100 dBm and 5 second values are threshold sliders (`SatelliteThresholds`).

**Potential Threat:** Jamming or blocking of terrestrial service forcing satellite fallback.

### Unknown Satellite Network
**Severity:** HIGH (MEDIUM when the name is on the SIM's own carrier; not raised then if the link is the user's expected service)

Connection to unrecognized satellite network. Raised only for a named network that its own non-terrestrial registration flag does not confirm; device-level signals (modem link, satellite transport, satellite radio switched on) do not suppress it. On 2G or an unknown radio type the HIGH form is always used, because network names are not authenticated there.

**Known Networks:** T-Mobile SpaceX, T-Sat+Starlink, T-Satellite, Starlink, Skylo, Globalstar, AST SpaceMobile, Lynk, Iridium, Inmarsat. Names are matched as whole tokens (`SatelliteNameMatcher.kt`), so operators such as "INDOSAT" or "COMCAST" do not match `SAT` / `AST`.

**Potential Threat:** Spoofed satellite network for interception.

Satellite link timing is not measured: Android exposes no RTT, timing advance or Doppler for NTN links to an app, and the app makes no network probe.

### Rapid Switching
**Severity:** MEDIUM

Abnormally frequent satellite connections: 3 or more satellite connection events within 60 seconds (both numbers are threshold sliders).

### Satellite in Covered Area / Forced to Satellite
**Severity:** MEDIUM (`SATELLITE_IN_COVERED_AREA`); LOW to CRITICAL (`FORCED_TO_SATELLITE`)

`SATELLITE_IN_COVERED_AREA`: on satellite out of steady, strong terrestrial coverage. Every sample of the 2 minutes before the switch is at least 10 dB above the usable level (-90 dBm by default), there are at least 4 of them, and the newest is inside the unexpected-connection window or was followed by an abrupt loss.

`FORCED_TO_SATELLITE` (`ForcedSatelliteCorrelation.kt`, inputs from `service/SatelliteForcedEvidence.kt`): compares the attach with what the other detectors stored. Four signs: (a) an interference-type cellular finding (downgrade, neighbour collapse, suspicious network ID, reject / barring, or any cellular finding at HIGH+; not user-marked false positive) first seen within 5 minutes before the attach while the SIM was still terrestrial; (b) a GNSS or RF jamming detection from 5 minutes before to 2 minutes after the attach; (c) the monitor's own record of a good terrestrial signal lost abruptly (not a gradual fade); (d) trusted terrestrial cells within 500 m seen within 5 minutes before the attach (satellite-named cells and cells seen at or after the attach do not count). One sign is LOW (MEDIUM if it is jamming; an abrupt loss alone stays LOW), two HIGH, three or four CRITICAL. The check repeats until the 2-minute grace period plus one interval has passed and reports again only when the number of signs grows. No evidence is read while the pattern is off.

### Frequency Mismatch
**Severity:** MEDIUM (`NRARFCN_NTN_BAND_INVALID`)

A link that is satellite by name only (not confirmed by its own registration flag, not a direct-to-cell provider such as Starlink, AST SpaceMobile or Lynk) whose registered NR cell is on a terrestrial frequency. The check compares the cell's NR-ARFCN with the NTN downlink ranges 303600-311800 (n253/n255), 434000-440000 (n256) and 496700-500000 (n254), once per NR-ARFCN per connection. When an unknown satellite network (not on the SIM's own carrier) also has its cell outside these ranges, the detection is stored as `STINGRAY_IMSI` and raised one level.

## Android API Integration

### SatelliteManager API

The app reaches `SatelliteManager` by reflection (`SatelliteMonitorManager.kt`, `SatelliteManagerBridge.kt`); the snippet at the end of the next section is illustrative. The modem-state, NTN signal and provision-state listeners need `SATELLITE_COMMUNICATION`, which only system and OEM builds are granted; the public enabled-state listener (`registerStateChangeListener`, Android 16+) needs no special permission.

### Satellite Network Transport (Android 15+)

`SatelliteTransportWatcher.kt` registers a passive `ConnectivityManager` network callback for networks with `NetworkCapabilities.TRANSPORT_SATELLITE`. It needs only `ACCESS_NETWORK_STATE`, so it works on sideload installs. It sees a satellite link only while Android has a data network on it; a Satellite SOS datagram session has no such network and is not visible to it.

```kotlin
// Check satellite support
val hasSatellite = context.packageManager.hasSystemFeature(
    "android.hardware.telephony.satellite"
)

// Get SatelliteManager
val satelliteManager = context.getSystemService(Context.SATELLITE_SERVICE) 
    as? SatelliteManager

// Register for state changes
satelliteManager?.registerStateChangeListener(executor, listener)
```

### NT Radio Technology Constants

The app's own values (`SatelliteMonitor.NTRadioTechnology`), taken from the subscription's data network type. Android does not say which NTN flavour (NB-IoT / eMTC) a link uses.
```kotlin
object NTRadioTechnology {
    const val UNKNOWN = 0
    const val NR_NTN = 2        // data network type NR
    const val LTE = 5           // data network type LTE
}
```

### Satellite Modem States
```kotlin
object ModemState {
    const val IDLE = 0
    const val LISTENING = 1
    const val DATAGRAM_TRANSFERRING = 2
    const val DATAGRAM_RETRYING = 3
    const val OFF = 4
    const val UNAVAILABLE = 5
    const val NOT_CONNECTED = 6
    const val CONNECTED = 7
    const val ENABLING_SATELLITE = 8
    const val DISABLING_SATELLITE = 9
}
```

## Global D2D Satellite Carriers

### Active Partnerships
| Carrier | Country | Provider | Status |
|---------|---------|----------|--------|
| T-Mobile | USA | Starlink/SpaceX | Active |
| One NZ | New Zealand | Starlink/SpaceX | Active |
| Verizon | USA | Skylo | Active |
| Orange | France | Skylo | Active |

### Testing/Launching
- Telstra, Optus (Australia)
- Rogers (Canada)
- KDDI (Japan)
- Salt (Switzerland)
- Entel (Chile/Peru)
- Kyivstar (Ukraine)
- VMO2 (UK)

## Implementation Files

```
app/src/main/java/com/flockyou/
├── monitoring/
│   ├── SatelliteMonitor.kt                 # Core monitor: platform reads, evaluation loop, publishing
│   ├── SatelliteTracker.kt                 # Per-subscription evaluation: state, baselines, anomalies, forced re-checks (pure)
│   ├── SatelliteDetermination.kt           # Terrestrial baseline, connection state machine, anomaly rules
│   ├── SatelliteExpectation.kt             # "User has satellite service" logic
│   ├── ForcedSatelliteCorrelation.kt       # Forced-to-satellite correlation (pure)
│   ├── SatelliteTransportWatcher.kt        # TRANSPORT_SATELLITE network callback (Android 15+)
│   ├── SatelliteMonitorConnection.kt       # Per-subscription snapshots, NR cell info
│   ├── SatelliteMonitorManager.kt          # SatelliteManager probing (reflection)
│   ├── SatelliteManagerBridge.kt           # SatelliteManager listener bridge
│   ├── SatelliteNameMatcher.kt             # Token-based operator name matching
│   └── SatelliteAnomalyKeys.kt             # Detail keys, SatelliteClassification
├── service/
│   └── SatelliteForcedEvidence.kt          # Forced-to-satellite inputs from stored detections / trusted cells
├── detection/handler/
│   └── SatelliteDetectionHandler.kt        # Anomaly -> Detection, pattern toggles, scoring, enriched data
└── ui/screens/
    ├── SatelliteOverviewTab.kt             # Satellite link grid, unexpected handoffs (24 h)
    └── SatelliteDetection*.kt              # Satellite detection screen, tabs and cards
```

## Permissions Required

```xml
<uses-permission android:name="android.permission.READ_PHONE_STATE" />
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
<!-- satellite network transport callback -->
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<!-- signature|privileged: granted to OEM/platform builds only -->
<uses-permission android:name="android.permission.SATELLITE_COMMUNICATION" />
```

The manifest declares no `uses-feature` for satellite; the `android.hardware.telephony.satellite` system feature is queried at runtime with `hasSystemFeature()`.

## References

- [3GPP NTN Overview](https://www.3gpp.org/technologies/ntn-overview)
- [T-Mobile T-Satellite Support](https://www.t-mobile.com/support/coverage/satellite-support)
- [Starlink Direct to Cell](https://starlink.com/business/direct-to-cell)
- [Android SatelliteManager](https://developer.android.com/reference/android/telephony/satellite/SatelliteManager)
- [Skylo Technologies](https://www.skylo.tech)
- [3GPP TS 38.101-5](https://www.3gpp.org/DynaReport/38101-5.htm) - NR NTN requirements
- [3GPP TS 36.102](https://www.3gpp.org/DynaReport/36102.htm) - E-UTRA NTN requirements

## Privacy Implications

Satellite connectivity introduces new privacy considerations:

1. **Location Exposure:** Satellite connections inherently reveal your approximate location to the satellite network and ground stations.

2. **Metadata Collection:** Even encrypted messages reveal timing, destination, and frequency patterns.

3. **No VPN Support:** Current D2D satellite services don't support VPN connections.

4. **Government Access:** Satellite providers may be subject to lawful intercept requirements.

5. **Coverage Gaps as Features:** Being in a "dead zone" previously provided some privacy; satellite connectivity removes this.

## Changelog

### v1.0.0 (January 2026)
- Initial satellite monitoring implementation
- T-Mobile Starlink detection (650+ satellites)
- Skylo NTN detection (Pixel 9/10)
- Satellite anomaly checks (see Surveillance Detection Heuristics)
- Real-time anomaly alerting
- Comprehensive UI with connection details
