# Flock-You on iOS: Feasibility Discovery

What a surveillance-detection app can do on iPhone and iPad, protocol by protocol: first with the phone alone, then with an ESP32 companion and a USB SDR. Written December 2026 against iOS/iPadOS 26. Claims that need checking on hardware are marked **(verify)**.

---

## TL;DR

- **The iPhone alone gives about two and a half of the seven protocols:** BLE (with no MAC addresses and weak background scanning), ultrasonic audio (foreground or with the mic indicator on), and a thin slice of cellular (current radio access technology only). WiFi scanning, cell IDs, GNSS satellite data and NTN state are not exposed to third-party apps. No entitlement opens them to an ordinary developer.
- **An ESP32 companion closes most of the gap.** Over BLE GATT it can stream WiFi frames (beacons, probe requests, deauth), BLE adverts with real MAC addresses, sub-GHz data (CC1101) and optionally GNSS (u-blox) and cell data (an LTE module). A connected BLE peripheral is also the most reliable way to keep an iOS app working in the background.
- **A USB SDR cannot plug straight into an iPhone.** USBDriverKit exists only on M-series iPads. An open-source RTL-SDR dext runs there, but shipping it needs DriverKit entitlements from Apple. On iPhone the SDR has to live on another host (Pi Zero 2 W / Pi 5), which talks to the phone over USB-Ethernet, WiFi or BLE.
- **Recommended architecture:** an iOS app as UI, alert and analysis layer, with the sensors moved off-phone into an ESP32 "sensor puck" (plus an optional Pi + SDR). The detection core (patterns, scoring, dedup, descriptions) is mostly plain Kotlin and could be shared through Kotlin Multiplatform.

---

## 1. The iOS sandbox, compared with Android

| Capability | Android sideload (today) | iOS third-party app |
|---|---|---|
| BLE scan | Yes, with MAC (randomized for privacy devices) | Yes, **no MAC**: per-phone `CBPeripheral.identifier` UUID |
| BLE background scan | Duty-cycled but works | Must filter by service UUID; duplicates coalesced; no scan response |
| WiFi scan list | Yes (throttled to 4 per 2 min) | **No.** Only the connected network's SSID/BSSID |
| Cell ID / LAC / ARFCN / signal | Yes (`TelephonyManager`) | **No** |
| Radio access technology | Yes | Yes (`serviceCurrentRadioAccessTechnology`) |
| Carrier name / MCC-MNC | Yes | No (`CTCarrier` deprecated, returns placeholders since iOS 16.4) |
| GNSS raw / C/N0 / satellites | Yes (`GnssStatus`, raw measurements) | **No.** Fused `CLLocation` only |
| Microphone, 18–22 kHz | Yes | Yes (48 kHz sample rate) |
| USB host for arbitrary devices | Yes (USB Serial lib) | iPhone: no. M-series iPad: USBDriverKit with entitlement |
| Long-running background service | Foreground service | None. Background modes only (BLE central, audio, location) |
| On-device LLM | Gemini Nano / MediaPipe | Apple Foundation Models framework (Apple Intelligence devices), Core ML, MLX, llama.cpp |
| Privileged/OEM tier | System + OEM flavors | **None.** No equivalent of priv-app or platform signing |

The last row matters most. On Android the project escapes limits by moving up privilege tiers (system, OEM, the ChaOS GrapheneOS fork). iOS has no such ladder. The only way to escape is external hardware.

---

## 2. Protocol by protocol: iPhone alone

### 2.1 BLE: partly feasible

**What works**
- `CBCentralManager.scanForPeripherals(withServices: nil, options: [AllowDuplicates: true])` in the foreground returns local name, service UUIDs, service data, manufacturer data, TX power, connectable flag and RSSI for every advert.
- Name regex (`BleNamePatterns.kt`), service UUID lookup (Raven 0x3100–0x3500, Tile 0xFEED/0xFEEC, Find My-related UUIDs) and manufacturer ID matching all port directly.
- Foreground advert-rate measurement works, so **Flipper/BLE spam detection** and the Axon Signal rate-spike heuristic are feasible while the app is open.
- AirTag / Find My separated-mode adverts are visible to third-party apps (AirGuard ships on iOS). Apple's own unwanted-tracking alerts already cover AirTags and, through the Apple/Google DULT spec, many third-party trackers. Flock-You would add Tile (no auto-alert), cheap clones and the non-tracker categories.

**What does not**
- **No MAC addresses.** The OUI prefix table (`DetectionPatterns.kt` MacPrefix) cannot be used, and neither can the locally-administered-bit check (`BleAddressTracker.kt`). Body cams and police gear matched only by OUI are missed.
- The `identifier` changes whenever the device's resolvable private address rotates, so "same device seen at 3 locations" must rely on **payload fingerprinting**, which `TrackerSignature.kt` already does.
- iBeacon frames are removed from CoreBluetooth results (CoreLocation handles them, and only for UUIDs you name in advance).
- **Background:** scans must name service UUIDs, duplicates are coalesced, scan responses are not read, and the rate is throttled. Per Apple DTS, iOS 26 lets a **Live Activity** keep scanning without those limits, but not on a locked screen with the display off. Tracker following detection in the background is therefore weak. The phone in your pocket is exactly where it matters.
- Classic Bluetooth discovery is not available at all.

**Verdict:** foreground BLE ~70% of Android sideload. Background ~20%.

### 2.2 WiFi: not feasible on the phone

- There is no scan API. `NEHotspotNetwork.fetchCurrent()` returns only the connected network (needs location permission plus the Access WiFi Information entitlement).
- `NEHotspotHelper` would see nearby networks, but Apple grants it only to hotspot operators. Do not plan on it.
- **Wi-Fi Aware** (new in iOS 26, iPhone 12+) talks to *paired* Wi-Fi Aware devices through AccessorySetupKit. It is a transport (useful for the ESP32, §3.3), not a scanner.
- Usable signals: evil-twin hints on the *connected* network (BSSID changes for the same SSID, changes in the captive portal), and nothing more.

**Verdict:** Flock ALPR SSIDs, Cellebrite/GrayKey hotspots, Pineapple, deauth and following-network detection all need external hardware.

### 2.3 Cellular: a sliver

- `CTTelephonyNetworkInfo.serviceCurrentRadioAccessTechnology` plus its change notification reports the current RAT (GPRS/EDGE/WCDMA/LTE/NR NSA/NR). That is enough for **encryption-downgrade-to-2G alerting** (`CTRadioAccessTechnologyGSM`/`Edge`) while the app is running.
- Cell ID, LAC/TAC, PCI, ARFCN, neighbor list, RSRP/RSRQ and MCC-MNC are not available. IMSI-catcher scoring (`CellularMonitorScoring.kt`) cannot run.
- Mitigation to recommend in-app: **Lockdown Mode disables 2G** (iOS 17+), which beats detecting it.
- External option: an LTE module on the ESP32 (§3.5).

### 2.4 GNSS: heuristics only

- CoreLocation returns a fused position: `horizontalAccuracy`, `speed`, `course`, `timestamp`. It has no satellite list, C/N0, AGC or constellation data.
- `CLLocation.sourceInformation` (iOS 15+) flags `isSimulatedBySoftware` and `isProducedByAccessory`. That catches developer-tool and accessory spoofing, not RF spoofing.
- Possible heuristics: impossible jumps checked against CoreMotion (accelerometer/pedometer say stationary, yet the position moved km), GPS time against the network-synced system clock, and accuracy collapse in the open as a jamming hint. All are weaker than the C/N0 uniformity test in `GnssDetectionHandler`.
- External option: a u-blox M10/F9 on the ESP32 provides C/N0 per satellite, AGC/jamming indicators and **built-in spoofing detection** (`UBX-NAV-STATUS spoofDetState`, `UBX-SEC-SIG`) (§3.4).

### 2.5 Ultrasonic: feasible

- `AVAudioEngine` input at 48 kHz has Nyquist at 24 kHz, so the 18–22 kHz band is covered. Use `AVAudioSession` mode `.measurement` to turn off AGC, noise suppression and voice processing. The Hann-window logic in `UltrasonicSpectrum.kt` and the FFT (vDSP/Accelerate) port directly.
- iPhone microphone response rolls off above ~20 kHz and differs by model and by mic (bottom vs top/back). Calibrate per device family. **(verify)**
- Background: the `audio` background mode with recording active works, with an orange mic indicator. App Review may challenge continuous background recording. Fine for sideload, TestFlight or EU alternative distribution.
- External: class-compliant USB Audio (UAC) microphones work on USB-C iPhones with no driver. A 96–192 kHz ultrasonic measurement mic extends coverage. **(verify the specific mic)**

### 2.6 RF / sub-GHz: none without hardware

Flipper Zero already has an official iOS app over BLE, and Flock-You's Flipper link is BLE GATT (`FlipperBluetoothClient.kt`: NUS `6e400001-…` and the Flipper serial service `8fe5b3d5-…`). **The Flipper/FAP integration can be ported to iOS almost unchanged.** See §4 for SDR.

### 2.7 Satellite / NTN: none

iOS has satellite features (Emergency SOS, Messages, Find My via satellite) and exposes no API about them. The GNSS-side Android logic does not port either.

### 2.8 Platform services that do port

| Android piece | iOS equivalent | Notes |
|---|---|---|
| Room + SQLCipher | SQLCipher (GRDB/SQLite) or Core Data + Data Protection `completeUnlessOpen` | SQLCipher has official iOS builds |
| Gemini Nano / MediaPipe | **Foundation Models framework** (iOS 26, ~3B on-device model, guided generation), Core ML, MLX | Apple Intelligence devices only (iPhone 15 Pro and later). Rule-based fallback stays |
| Notifications + broadcast intents | `UNUserNotificationCenter`; **App Intents / Shortcuts** in place of Tasker broadcasts | Critical Alerts need an Apple entitlement |
| OSMDroid | MapKit (Apple tiles) or MapLibre + offline tiles | Use MapLibre offline to respect the "no off-device" rule |
| App lock, biometrics | LocalAuthentication | Duress PIN: app-level only |
| Nuke | Delete the app's own container and keychain items | Device wipe, SIM-removal and USB-state triggers are not possible |
| Android Auto | CarPlay | Needs a CarPlay entitlement category. "Driving task" is unlikely to fit, so probably out |
| Boot auto-start | None | The app runs only after the user opens it once; BLE state restoration can relaunch it |
| Tor | Tor.framework / Arti | Not needed if the app stays offline |

---

## 3. ESP32 companion ("sensor puck")

### 3.1 Why this is the core of an iOS version

1. It does what iOS will not: WiFi monitor mode, real BLE MACs, sub-GHz, raw GNSS and cell data.
2. **Background survival.** An app with the `bluetooth-central` background mode that holds a *connected* peripheral is woken for every GATT notification, even when suspended, and state restoration relaunches it after the system kills it. The ESP32 does the scanning and pushes compact detection events, and the phone wakes only to score and alert. That reverses the iOS background problem.
3. It reuses existing work. `flipper_app/esp32_firmware/` already speaks a framed binary protocol (`[0xAA][LEN_H][LEN_L][CMD][PAYLOAD][CRC8]`) with WiFi scan/monitor commands, CC1101 sub-GHz and capability bits. That protocol can travel over a BLE NUS characteristic instead of UART.

### 3.2 What the ESP32 can sense

| Sensor | Chip | Feeds Android handler logic | Notes |
|---|---|---|---|
| WiFi beacons and probe responses, with real BSSID, channel, RSSI | any ESP32 | `WifiDetectionHandler`, `SsidPatterns.kt`, OUI table | Promiscuous mode; channel hopping |
| 5 GHz WiFi | **ESP32-C5** only | same | Already targeted in both firmwares |
| Deauth/disassoc frames | any | deauth-rate detection | Promiscuous mgmt filter |
| Probe requests | any | following-device, Pineapple/Karma detection | |
| BLE adverts **with MAC** | ESP32, S3, C3, C5, C6 | **OUI matching, LAA bit, address-rotation tracking**: everything iOS hides | Firmware gap: today the multiboard firmware NACKs `CMD_BLE_SCAN_START` because the ESP32's own BLE is unused. Add NimBLE observer scanning |
| Sub-GHz 300–928 MHz | CC1101 over SPI | `RfDetectionHandler` | Already in `flock_multiboard.ino` |
| 2.4 GHz raw (non-WiFi/BLE) | nRF24L01+ | drone/jammer energy | Already present |
| GNSS raw | u-blox M10 over UART | `GnssDetectionHandler` C/N0 uniformity, jamming, plus u-blox spoof flags | ~$15 module; keep its antenna clear |
| Cellular | Quectel EG25/BG95, SIMCom SIM7600 | `CellularMonitor*` scoring | `AT+QENG="servingcell"` / `"neighbourcell"` give cell ID, TAC, EARFCN, PCI, RSRP. It reports what the *module* camps on, not the phone. A fake cell shows up only if the module would also attach. Needs a SIM (or emergency-only camping, **verify**) |
| Ultrasonic | I2S MEMS mic (e.g. ICS-43434 @ 48 kHz+) | `UltrasonicDetector` | Optional; the phone mic is usually enough |

Coexistence: BLE scanning, a BLE link to the phone and WiFi promiscuous mode share one radio on most ESP32s. Time-slicing works, at the cost of throughput and some missed adverts. The C5/C6 handle this better. Budget about 50% duty for each. **(verify on hardware)**

### 3.3 Link options, ESP32 ↔ iPhone

| Link | Throughput | Background | Setup | Verdict |
|---|---|---|---|---|
| **BLE GATT (NUS-style)** | ~20–100 KB/s with 2M PHY and large MTU | **Best**: notifications wake the app | AccessorySetupKit for a clean pairing UI (iOS 18+) | **Default** |
| Wi-Fi Aware (NAN) | Mbps | Unclear **(verify)** | ESP32-C5, ESP-IDF ≥ 6.1 `espressif/wifi_aware` (pairing and datapath security marked experimental), iOS 26+, iPhone 12+. Forum reports of ASK errors on 26.x | Use later for bulk (pcap, spectrum) |
| ESP32 as SoftAP + TCP | Mbps | Poor | Phone loses its real WiFi | Bench only |
| USB-C, CDC-ACM serial | n/a | n/a | iOS cannot open USB serial devices (FTDI/CP210x/CDC-ACM) without MFi | **No** |
| USB-C, **CDC-NCM/ECM Ethernet gadget** (ESP32-S2/S3 TinyUSB) | Mbps | Moderate | iOS has a built-in USB Ethernet driver; app talks TCP/UDP to the gadget's IP | Promising, **(verify iOS accepts TinyUSB NCM)**. Also powers the ESP32 from the phone |
| MFi / External Accessory (iAP2) | Mbps | Good | MFi program + auth coprocessor | Not hobby-friendly |

### 3.4 Suggested hardware tiers

1. **Puck Lite**: ESP32-C5 devkit + LiPo. WiFi 2.4/5 GHz, BLE with MACs. ~$20.
2. **Puck**: + CC1101 + u-blox M10. Adds sub-GHz and GNSS spoof/jam detection.
3. **Puck Pro**: + LTE module (Quectel). Adds IMSI-catcher heuristics.
4. **Flipper path**: existing Flipper + ESP32 multiboard. The Flipper is the BLE bridge to the iPhone, and the protocol already exists.

---

## 4. USB SDR

### 4.1 Directly on an iPhone: no

USBDriverKit is iPad-only. Apple DTS has said repeatedly that it is not on iPhone, including USB-C models, and nothing found for iOS 26 changes that. iPhones support only class-compliant USB devices (storage, audio, Ethernet, HID, cameras), and an RTL-SDR is none of these.

### 4.2 Directly on an M-series iPad: yes, with caveats

- An open-source USBDriverKit port of librtlsdr (DK5AV) runs RTL-SDRs on M1+ iPads without a jailbreak. It has been demonstrated with SatDump, welle.io, CoronaSDR and rtl_tcp.
- Shipping it needs `com.apple.developer.driverkit` plus `driverkit.transport.usb` with the RTL2832U vendor/product IDs, which Apple must approve. Development-signed builds work on your own iPad.
- On an iPad, Flock-You could run in-process DSP: wideband energy and jammer detection, ADS-B for low-flying surveillance aircraft, 433/915 MHz ISM decoding (rtl_433-style), and drone control-link energy. An RTL-SDR does **not** cover 2.4/5.8 GHz drone links, which need a HackRF. A HackRF dext would be a separate port.

### 4.3 iPhone + SDR: offload host

```
[RTL-SDR/HackRF] —USB— [Pi Zero 2 W / Pi 5] —(USB-Ethernet gadget | WiFi | BLE)— [iPhone]
```

- The Pi runs `rtl_tcp` (raw IQ, ~2–5 MB/s) or, better, **does the DSP itself** and sends detection events (rtl_433 JSON, dump1090 messages, energy alerts). Events fit over BLE; raw IQ needs USB-Ethernet or WiFi.
- A Pi Zero 2 W set up as a USB gadget (`g_ether`/NCM) plugs into a USB-C iPhone, appears as Ethernet, and takes power from the phone. It is a one-cable "SDR dongle" for iPhone. **(verify power budget: RTL-SDR ~300 mA + Pi ~200–400 mA. iPhone USB-C supplies ~4.5 W.)**
- App Store apps already work this way (rtl_tcp SDR, CoronaSDR), so App Review accepts the model.
- Existing workspace overlap: `pi-sky` (NixOS multi-SDR feeder) and `skyspy` (ADS-B dashboard) already cover Pi-side SDR.

---

## 5. Coverage matrix

Columns: iPhone alone / + ESP32 Puck / + Pi SDR. Percentages are rough parity with Android sideload.

| Protocol | iPhone only | + ESP32 | + SDR host |
|---|---|---|---|
| BLE | ~60% foreground, ~20% background (no OUI, weak background) | ~100%, background via puck | — |
| WiFi | ~5% (connected network only) | ~100% (more with C5 5 GHz) | — |
| Cellular | ~15% (2G downgrade via RAT) | ~70% with LTE module (module's view, not the phone's) | — |
| GNSS | ~20% (motion/jump heuristics) | ~110% with u-blox spoof flags | — |
| Ultrasonic | ~90% foreground | same | — |
| RF | 0 | CC1101/nRF24 ≈ Flipper parity | wideband, ADS-B, ISM decode |
| Satellite/NTN | 0 | 0 | 0 |

---

## 6. Software architecture

### 6.1 Code sharing

Checked import counts: `ThreatScoring.kt`, `DetectionPatterns.kt`, `SsidPatterns.kt`, `BleNamePatterns.kt`, `TrackerSignature.kt` and `DescriptionGenerator.kt` have **no Android imports**. `Detection.kt` (Room annotations), `DetectionDeduplicator.kt` and the handlers do.

Plan: move the pure detection core into a **Kotlin Multiplatform** `shared` module (patterns, scoring, dedup, tracker fingerprinting, descriptions, the ESP32 frame codec). Android keeps Room, Hilt and Compose. iOS uses SwiftUI + CoreBluetooth and calls the shared framework. `java.util.regex` → `kotlin.text.Regex` (check that the `(?i)` patterns behave the same on Kotlin/Native), and `java.util.UUID` → a common type.

Alternative: a separate Swift app, with the pattern DB exported as JSON at build time. Less shared logic, simpler toolchain.

### 6.2 iOS app shape

- **Foreground "sweep" mode**: full-rate BLE + microphone + RAT watch, with Live Activity showing status. This is the honest standalone iPhone use case: "check this room / this car".
- **Background "guard" mode**: requires a puck. Connected-peripheral notifications → score → local notification. BLE state restoration keyed on the puck.
- **Shortcuts/App Intents** stand in for broadcast intents ("When Flock-You detects HIGH, run …").
- Privacy invariant holds: CoreBluetooth, AVAudioEngine, CoreLocation and Foundation Models all run on-device. Avoid MapKit's online tiles, or label them as such.

### 6.3 Distribution

- **App Store**: possible for the phone-only feature set plus the BLE puck. Risks: continuous background mic, and a "detects police equipment" framing under guideline 1.4/5.x. Present it as personal-safety / anti-stalking. The DriverKit SDR build needs entitlement approval.
- **TestFlight** (90-day builds, 10k testers), **EU alternative marketplaces / web distribution** (DMA), and personal dev signing (7-day free / 1-year paid) cover everyone else.

---

## 7. Open questions to settle on hardware

1. Does iOS 26 accept an ESP32-S3 TinyUSB CDC-NCM gadget as USB Ethernet? (This decides between the wired puck and the Pi gadget.)
2. Wi-Fi Aware ESP32-C5 ↔ iPhone pairing on the current iOS release: stable, and does it survive app backgrounding?
3. BLE scan + BLE link + WiFi promiscuous coexistence loss on the C5 vs the original ESP32.
4. iPhone microphone response at 18–22 kHz per model (15/16/17, bottom vs back mic).
5. Power draw of a Pi Zero 2 W + RTL-SDR on iPhone USB-C.
6. Can an LTE module report serving and neighbor cells with no SIM (limited service)?
7. Apple's appetite for granting `driverkit.transport.usb` for the RTL2832U to a non-vendor developer.

## 8. Recommended next steps

1. Spike: a minimal SwiftUI app, CoreBluetooth foreground scan, `BleNamePatterns` exported as JSON, and the AirTag/Tile/Flipper-spam checks. Measure what's lost without MACs.
2. Firmware: add NimBLE observer scanning to the ESP32 firmwares (fill the `CMD_BLE_SCAN_START` gap) and a BLE NUS transport for the existing frame protocol.
3. Test background guard mode: puck notifications waking a suspended app over hours, and state restoration after the app is killed.
4. Decide KMP vs a separate Swift app after the spike.
5. SDR: Pi Zero 2 W USB-gadget prototype running rtl_433 + an energy detector, sending JSON events.

---

## Sources

- Apple DTS on DriverKit iPad-only / USB-C iPhones: [thread 737447](https://developer.apple.com/forums/thread/737447), [thread 763677](https://developer.apple.com/forums/thread/763677), [FTDI on USB-C iPhones](https://developer.apple.com/forums/thread/775578), [iOS alternatives to DriverKit](https://developer.apple.com/forums/thread/801333), [custom USB network device on iPhone](https://developer.apple.com/forums/thread/802640), [USBDriverKit docs](https://developer.apple.com/documentation/usbdriverkit)
- RTL-SDR on M-series iPad via DriverKit: [rtl-sdr.com](https://www.rtl-sdr.com/rtl-sdr-now-runs-on-ipad-m-series-devices-directly-via-usb-without-jailbreak/); network clients: [rtl_tcp SDR](https://apps.apple.com/us/app/rtl-tcp-sdr/id1351164646), [CoronaSDR](https://apps.apple.com/app/id6759222137)
- Wi-Fi Aware: [Apple WiFiAware docs](https://developer.apple.com/documentation/wifiaware), [WWDC25 session 228](https://developer.apple.com/videos/play/wwdc2025/228), [AccessorySetupKit](https://developer.apple.com/documentation/accessorysetupkit), [ASK + Wi-Fi Aware forum](https://developer.apple.com/forums/thread/837110), [Espressif: Wi-Fi Aware ESP to iPhone](https://developer.espressif.com/blog/2026/08/wifi-aware-esp-to-iphone/), [ESP-IDF NAN (C5)](https://docs.espressif.com/projects/esp-idf/en/latest/esp32c5/api-reference/network/esp_nan.html)
- BLE background limits: [Apple forum 764031](https://developer.apple.com/forums/thread/764031), [Live Activity background scanning iOS 26](https://developer.apple.com/forums/thread/815189), [814681](https://developer.apple.com/forums/thread/814681); AirGuard: [iOS repo](https://github.com/seemoo-lab/AirGuard-iOS), [paper](https://ar5iv.labs.arxiv.org/html/2202.11813), [EFF tracker guide](https://ssd.eff.org/module/how-to-detect-bluetooth-trackers)
