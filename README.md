# Flock-You

**Open-source counter-surveillance for Android: watch the watchers.**

[![License](https://img.shields.io/badge/license-GPL--3.0--or--later-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-green.svg)](https://developer.android.com)
[![Platform](https://img.shields.io/badge/platform-Flipper%20Zero-orange.svg)](https://flipperzero.one)

Flock-You detects surveillance equipment, trackers and IMSI catchers around you: Flock Safety ALPR cameras, police body cameras and radios, AirTags following you, fake cell towers, GPS jammers and more. All detection and analysis runs on the phone; nothing it observes leaves it unless you export it or look up an aircraft online.

> [!IMPORTANT]
> **A phone alone cannot hear everything.** No raw WiFi frames, nothing below 1 GHz, no Zigbee, no infrared, and a sideloaded install is scan-limited by Android.
> **[What each setup cannot do, and what fills the gap →](docs/CAPABILITY_GAPS.md)** covers every install type and phone, and what an ESP32 board or Flipper Zero adds.

<p align="center">
  <img src="docs/screenshots/ui-rework/01_home.png" width="200" alt="Home: latest detections and sensor status">
  <img src="docs/screenshots/ui-rework/02_detections.png" width="200" alt="Detections list with severity filters">
  <img src="docs/screenshots/ui-rework/03_detection_detail.png" width="200" alt="Detection detail: why it was flagged and evidence">
  <img src="docs/screenshots/ui-rework/21_alert.png" width="200" alt="Full-screen critical alert">
</p>
<p align="center">
  <img src="docs/screenshots/ui-rework/08_sensor_wifi.png" width="200" alt="Wi-Fi sensor page with flagged networks">
  <img src="docs/screenshots/ui-rework/14_protection.png" width="200" alt="Protection level presets and per-sensor sensitivity">
  <img src="docs/screenshots/ui-rework/17b_detection_detail_advanced_technical.png" width="200" alt="Analysis, tips and detection timeline">
</p>
<p align="center"><sub>Pixel 9 Pro XL, test-mode data. More in <a href="docs/screenshots/ui-rework/">docs/screenshots</a>.</sub></p>

---

## What it detects

About 80 device types across seven sensors, matched by 130+ WiFi and Bluetooth name patterns, MAC OUI, service-UUID and company-ID tables, plus behavioural checks.

| Sensor | Detects | How |
|--------|---------|-----|
| **Bluetooth LE** | AirTag, Tile, SmartTag and other trackers; body cameras, police radios, Raven gunshot detectors, Flipper Zero, Hak5 and SDR tools | Names, service UUIDs, company IDs; Find My and unwanted-tracking (0xFCB2 / 0xFEAA) adverts, iBeacon / Eddystone; following across 3+ places (survives restarts), possession signal, BLE spam |
| **WiFi** | Flock Safety ALPR, plate readers, forensics kits (Cellebrite, GrayKey), hidden cameras, WiFi Pineapple, drones | SSID patterns, OUIs, information elements; evil twin (incl. open copy of a protected network), forced disconnects and reconnects, following network across days, deauth flood (raw frames from an add-on only) |
| **Cellular** | IMSI catchers / cell-site simulators | 2G downgrade (cipher unknown without modem access), unknown or test-network cells (001-01 is always CRITICAL), cell change while stationary, rapid switching, LAC/TAC and signal anomalies, cells and timing advance that do not fit the place; per SIM |
| **GNSS** | GPS spoofing and jamming | C/N0 flatness against elevation, per-band AGC, position jumps, clock, geometry, passive network-position, raw-measurement, dual-band and barometer cross-checks; off by default (urban false positives) |
| **Ultrasonic** | Near-ultrasonic beacons and carriers, including ones that follow you; microphone jammers | Frame-by-frame analysis of the 17.5–22 kHz band, described by measured traits (no vendor names); needs the microphone and your consent |
| **Satellite / NTN** | Unexpected satellite links (T-Mobile Starlink, Skylo) | Satellite while terrestrial is available, unknown network name, rapid switching, NR-ARFCN outside NTN bands, forced onto satellite (interference-type cellular finding, jamming, abrupt terrestrial loss, recent trusted cells: 1 sign LOW ... 3-4 CRITICAL) |
| **RF** (Flipper Zero; WiFi-scan inferences on the phone) | Jammers, drones, sub-GHz devices that follow you | Flipper sub-GHz scans (300–925 MHz): held carriers, raised noise floor, replayed codes, decoded-device identity (follow their own toggles); on the phone, inferences from WiFi scans (no spectrum; off by default) |

Each detection gets a threat level and a 0–100 score: **CRITICAL** 90–100, **HIGH** 70–89, **MEDIUM** 50–69, **LOW** 30–49, **INFO** 0–29. See [Threat Scoring](docs/detections/THREAT_SCORING_FRAMEWORK.md).

Per-protocol details: [docs/detections](docs/detections/README.md).

## Other features

- **Alerts**: per-level notifications, full-screen alert for critical finds (needs the "display over other apps" permission); mark a detection "It's fine" or "Concerning" (a place where you marked several as fine alerts less)
- **Protection presets**: Essential, Balanced (default) or Paranoid, with per-sensor sensitivity sliders
- **Quiet trackers**: optionally silence ordinary nearby AirTags/Tiles/SmartTags; ones that follow you or rate HIGH still alert
- **Tracker locate**: signal gauge, play-sound on supported tags
- **Drone Remote ID**: decodes ASTM F3411 broadcasts, live drone map, flight replay, approach/circling/following alerts
- **On-device AI analysis** (optional): Gemini Nano, or a downloaded Gemma model run by MediaPipe (`.task`) or LiteRT-LM (`.litertlm`, the AI Edge Gallery format); rule-based analysis when neither is available
- **Place baselines**: learns what is normal at a place and silences it (never for critical, cellular or behavioural detections)
- **Device integrity**: stalkerware audit, mic/camera in-use monitor, USB findings, 2G exposure
- **Bug sweep**: magnetometer sweep and camera IR-LED spotter
- **Known cameras**: import a camera dataset (GeoJSON / Overpass / CSV) as a map layer
- **Exports**: route sweep report, GPX / GeoJSON / WiGLE CSV, encrypted evidence bundle
- **Scan capture & replay**, signed **signature packs**, home-screen widget, Quick Settings tiles, Android Auto screen

## Privacy and security

- **On-device only**: no cloud, no telemetry, no analytics. Detection works offline. The only network requests are ones you start or switch on: IEEE OUI list updates (automatic updates are off by default; a list is bundled), OpenStreetMap tiles once you have allowed them (the tile server sees your IP address and the area you view), the AI model, a Tor check when you test the Tor connection, a picture of an aircraft when you tap "Load picture" (planespotters.net and hexdb.io see that aircraft's address), and app updates in sideload and OEM builds (when you press "Check for updates", or daily if you turn on automatic updates, which are off by default). For an update, GitHub sees your IP address, the time and which files you fetch; an OEM build asks the ChaOS server, which also sees the phone model. These requests can go through Tor (Orbot), except the Gemini Nano model, which Google's system services download.
- **Encrypted storage**: SQLCipher (AES-256) database; its key is wrapped by an AES-256-GCM key in the Android Keystore.
- **Retention**: 4 hours, 1, 3 (default), 7 or 30 days.
- **Ephemeral mode**: detections, cell/network history and other observations stay in RAM and are never written to storage.
- **App lock**: PIN or biometrics.
- **Nuke (emergency wipe)**: multi-pass secure wipe, triggered by any you enable: duress PIN, failed unlock attempts, dead man's switch, USB data/ADB connection, SIM removal, network isolation, rapid reboots, entering a danger zone. All off by default.

> **The surveillance paradox:** to detect surveillance, the app records your surroundings. If the phone is seized, detection history reveals where you have been. Use short retention or ephemeral mode, and a duress PIN, in high-risk situations.

## Hardware add-ons (optional)

| Add-on | Adds |
|--------|------|
| **Flipper Zero** + [Flock Bridge](flipper_app/flock_bridge/README.md) FAP | Sub-GHz, IR, NFC and (with an ESP32) WiFi scanning; WIPS engine; TPMS vehicle-tail detection. Extra radios: ESP32, CC1101, nRF24L01+, GINTBN multi-board. Release APKs bundle the FAP; the app saves it to a file for you to copy to the Flipper |
| **ESP32 USB sniffer** ([firmware](esp32_sniffer/README.md)) | Plugs into the phone's USB port: raw WiFi frames, BLE, 802.15.4, RF levels. Receive-only. Enables karma, beacon-inconsistency, RTS/CTS-flood and deauth detectors. Release APKs carry the firmware and write it to a board over USB |
| **WiFi monitor mode** (OEM images) | Raw 802.11 capture from an OS-side [sniffer daemon](docs/WIFI_MONITOR_DAEMON.md) |
| **Shannon modem diagnostics** (OEM images) | NAS/RRC signalling from Samsung Shannon modems as IMSI-catcher evidence ([guide](oem/SHANNON_INTEGRATION.md)) |

Flock Bridge also has active probes (Sub-GHz replay, TPMS wake-up, keyboard injection, and more). They transmit: use them only where you are authorized.

Which gap each add-on fills, per install type and phone: [What each setup cannot do](docs/CAPABILITY_GAPS.md).

Several of these are newer than the core app; each release's notes list what has and has not been verified on real hardware.

## Install

Requires Android 8.0+. Location permission is needed for BLE/WiFi scanning; microphone only for ultrasonic detection.

**From a release:** download `FlockYou-sideload-v<version>.apk` from [Releases](https://github.com/MaxwellDPS/Flock-You-Android/releases) and install it. The `system` and `oem` APKs are for ROM builders. If a release was signed with a one-off key (the release notes say so), uninstall the previous version first; this erases the app's data.

**Updates:** the sideload build can update itself from these releases under Settings > App updates. It offers only releases signed with the permanent release key, and only if your copy has the same key; a copy from a one-off release must be replaced by hand once. See [Self-update](docs/SELF_UPDATE.md).

Verify a download:

```bash
apksigner verify --print-certs FlockYou-sideload-v<version>.apk   # compare with the release notes
gh attestation verify FlockYou-sideload-v<version>.apk --owner MaxwellDPS
```

The attestation exists for releases made with the Actions release workflow. A release made by pushing a tag has none, and its APK is named `FlockYou-v<version>.apk`.

**From source** (JDK 21, Android SDK 34):

```bash
git clone https://github.com/MaxwellDPS/Flock-You-Android.git
cd Flock-You-Android
./gradlew installSideloadDebug
```

## Build variants

| Capability | Sideload | System (priv-app) | OEM (platform-signed) |
|------------|----------|-------------------|-----------------------|
| WiFi scan throttle (4 scans / 2 min) | Applies | Applies | Bypassed |
| BLE scanning | Duty-cycled | Continuous | Continuous |
| Real MAC addresses (permission; no scanning code uses it) | No | No | Yes |
| IMEI/IMSI access (permission; the app does not read them) | No | No | Yes |
| Monitor mode, Shannon diagnostics | No | No | If the image supports it |

```bash
./gradlew assembleSideloadRelease   # normal install
./gradlew assembleSystemRelease     # /system/priv-app
./gradlew assembleOemRelease        # platform-signed; OEM_FEATURE_* flags in gradle.properties
```

What each variant still misses: [capability gaps](docs/CAPABILITY_GAPS.md).

> [!WARNING]
> **The OEM build is not for a daily phone.** It runs on [ChaOS](https://github.com/MaxwellDPS/ChaOS), a GrapheneOS fork that bundles the app platform-signed, and it trades OS hardening and battery life for visibility. Keep it on a dedicated survey device; use the sideload build on your everyday phone. [How ChaOS applies the OEM install, and why not daily →](docs/CAPABILITY_GAPS.md#4-the-oem-image-chaos)

ROM integration (GrapheneOS, CalyxOS, LineageOS): `./system/integrate-grapheneos.sh ~/grapheneos [platform|presigned]`. See [OEM_INTEGRATION.md](OEM_INTEGRATION.md).

## Development

```bash
./gradlew testSideloadDebugUnitTest   # unit tests (./gradlew test runs all flavors)
./gradlew connectedAndroidTest        # instrumented tests, needs a device
./gradlew lint
```

Architecture and conventions: [CLAUDE.md](CLAUDE.md). Contributing: [CONTRIBUTING.md](CONTRIBUTING.md).

### Documentation

| | |
|-|-|
| [Detection system](docs/detections/README.md) | [BLE trackers](docs/detections/BLE_TRACKER_DETECTION.md) · [IMSI catchers](docs/detections/CELLULAR_IMSI_DETECTION.md) · [GNSS](docs/detections/GNSS_SPOOFING_DETECTION.md) · [Satellite](docs/SATELLITE_MONITORING.md) |
| Hardware | [Capability gaps](docs/CAPABILITY_GAPS.md) · [Flock Bridge](flipper_app/flock_bridge/README.md) · [ESP32 sniffer protocol](docs/ESP32_SNIFFER_PROTOCOL.md) · [WiFi monitor daemon](docs/WIFI_MONITOR_DAEMON.md) · [Shannon](oem/SHANNON_INTEGRATION.md) |
| Formats | [Signature packs](docs/SIGNATURE_PACKS.md) · [Evidence bundle](docs/EVIDENCE_BUNDLE_FORMAT.md) · [Scan capture](docs/SCAN_CAPTURE_FORMAT.md) |

## Resources

- **Help:** National DV Hotline 1-800-799-7233 · [NNEDV Tech Safety](https://techsafety.org) · [EFF](https://eff.org) · [ACLU](https://aclu.org)
- **Maps and databases:** [DeFlock](https://deflock.me) (ALPR locations) · [CellMapper](https://cellmapper.net) · [OpenCellID](https://opencellid.org) · [WiGLE](https://wigle.net)

## Legal

For personal privacy protection, authorized security research and education. Detection is passive; active probes and the WiFi presence check transmit and need authorization, and radio transmission may be regulated where you are. The authors are not responsible for misuse.

## License

GPL-3.0-or-later. See [LICENSE](LICENSE) and [NOTICE.md](NOTICE.md), which also carries the notice of the MIT-licensed upstream project, [colonelpanichacks/flock-you](https://github.com/colonelpanichacks/flock-you).
