# Flock Bridge

**Multi-Spectrum Wireless Security Scanner & Active Probe Platform for Flipper Zero**

![Version](https://img.shields.io/badge/version-1.2-blue)
![Platform](https://img.shields.io/badge/platform-Flipper%20Zero-orange)
![License](https://img.shields.io/badge/license-GPL--3.0--or--later-green)

Flock Bridge is a sophisticated Flipper Zero FAP (Flipper Application Package) that bridges the gap between the device's internal radio capabilities and external hardware modules. It provides comprehensive multi-spectrum wireless threat detection, analysis, and active probing capabilities, serving as the Flipper Zero component of the "Flock You" security research ecosystem.

## Table of Contents

- [Features](#features)
- [Requirements](#requirements)
- [Installation](#installation)
- [Quick Start](#quick-start)
- [Architecture](#architecture)
- [Passive Scanners](#passive-scanners)
- [Active Probes](#active-probes)
- [WIPS Engine](#wips-engine)
- [External Hardware](#external-hardware)
- [Protocol Reference](#protocol-reference)
- [Configuration](#configuration)
- [Building](#building)
- [Testing](#testing)
- [Project Structure](#project-structure)
- [Contributing](#contributing)
- [Legal Disclaimer](#legal-disclaimer)

---

## Features

### Passive Detection
- **Sub-GHz Scanner** (10 hop frequencies, 300-925 MHz) - RF signal detection with protocol identification, jamming and noise-floor reports
- **BLE Scanner** (2.4 GHz) - Bluetooth Low Energy device tracking and tracker detection via external ESP32
- **WiFi Scanner** (2.4/5 GHz) - Network discovery via external ESP32
- **IR Scanner** - Infrared signal capture and replay detection
- **NFC Scanner** (13.56 MHz) - Card and tag detection with type identification

### Active Probing
- RF signal replay and transmission
- TPMS wake-up probes
- WiFi probe requests
- Traffic light preemption testing
- Wireless keyboard/mouse injection
- Physical access control testing (Wiegand, MagSpoof; iButton emulation is not implemented)
- All transmitting probes are off until armed on the Flipper (Settings > Active Probes, 5 minutes)
- Correlated v2 envelopes/results (outer VERSION remains 1), bounded worker cancellation, and appended capability/arm status
- Routine external WiFi scans are passive unless **Background WiFi active TX** is ON **and** probes are armed
- See [PR1 protocol/behavior](../../docs/ACTIVE_PROBES_PROTOCOL.md), [PR1 guide](../../docs/ACTIVE_PROBES_PR1.md), and [hardware notes](../../docs/ACTIVE_PROBES_HARDWARE.md). PR1 is compile/unit-tested, not on-target verified

### Security Analysis
- **WIPS Engine** - Real-time WiFi Intrusion Prevention System
- Evil Twin detection
- Deauthentication flood monitoring
- Weak encryption alerts

### Connectivity
- USB CDC serial communication (primary)
- Bluetooth Serial support (optional)
- External radio module integration

---

## Requirements

### Hardware
- Flipper Zero (firmware 1.x or compatible)
- **Optional:** ESP32-WROOM/WROVER module for WiFi scanning
- **Optional:** External CC1101/nRF24L01+ for extended radio capabilities

### Software
- [ufbt](https://github.com/flipperdevices/flipperzero-ufbt) - Flipper Zero build tool
- Python 3.8+ (for tests)

---

## Installation

### From Release
1. Download the latest `.fap` file from Releases
2. Copy to your Flipper Zero: `/ext/apps/Tools/flock_bridge.fap`
3. Launch from Apps → Tools → Flock Bridge

### From Source
```bash
# Clone the repository
git clone https://github.com/MaxwellDPS/Flock-You-Android.git
cd Flock-You-Android/flipper_app/flock_bridge

# Build with ufbt
make build

# Install and launch on connected Flipper
make install
```

---

## Quick Start

1. **Launch the app** on your Flipper Zero
2. **Connect via USB** to your computer or Android device running the Flock You app
3. **Navigate** using the Flipper's controls:
   - Main menu shows scanner status
   - Press OK to toggle scanners on/off
   - Navigate to specific scanner views for detailed results

### Connection Modes

| Mode | Interface | Best For |
|------|-----------|----------|
| USB CDC | USB-C cable | Desktop/laptop connection, fastest data rates |
| Bluetooth | BT Serial | Mobile connection. Started at launch; the internal radio cannot scan for BLE devices, so BLE scanning needs an external board |

---

## Architecture

```
┌─────────────────────────────────────────────────────────────┐
│                     Flock Bridge App                         │
├─────────────────────────────────────────────────────────────┤
│  Scene Manager          │  View Dispatcher                  │
│  (UI Navigation)        │  (Display Rendering)              │
├─────────────────────────────────────────────────────────────┤
│                    Detection Scheduler                       │
│         (Time-multiplexed scanner coordination)              │
├──────────┬──────────┬──────────┬──────────┬────────────────┤
│ Sub-GHz  │   BLE    │   WiFi   │    IR    │      NFC       │
│ Scanner  │ Scanner  │ Scanner  │ Scanner  │    Scanner     │
│ (CC1101) │ (ESP32)  │ (ESP32)  │(Internal)│   (Internal)   │
├──────────┴──────────┴──────────┴──────────┴────────────────┤
│                    WIPS Engine                               │
│            (WiFi threat detection & analysis)                │
├─────────────────────────────────────────────────────────────┤
│  USB CDC  │  BT Serial  │  External Radio Manager           │
│  Handler  │   Handler   │  (ESP32/CC1101/nRF24 UART)        │
└─────────────────────────────────────────────────────────────┘
```

### Directory Structure

```
flock_bridge/
├── flock_bridge.c           # Main application entry point
├── flock_bridge_app.h       # Core data structures
├── handlers/                # Message & event handlers
│   ├── msg_handler.c        # Protocol message routing
│   ├── detection_callbacks.c# Scanner result callbacks
│   ├── settings.c           # Configuration persistence
│   ├── hw_arbiter.c         # Keeps probes and listeners off the same hardware
│   ├── passive/             # Passive listeners (0x20-0x22, 0x26, 0x27)
│   └── probes/              # Active probe implementations
│       ├── runtime/         # Probe worker and v2 envelope
│       ├── subghz/          # Sub-GHz replay
│       ├── ble/             # BLE active scan
│       ├── wifi/            # WiFi probe TX
│       ├── ir/              # IR strobe
│       ├── lf/              # 125kHz TPMS
│       ├── zigbee/          # Zigbee beacon
│       ├── nrf24/           # MouseJacker
│       ├── gpio/            # Inductive loop spoof
│       └── access/          # Wiegand, MagSpoof, iButton
├── scanners/                # Passive scanner modules
│   ├── scheduler/           # Detection scheduler
│   ├── subghz/              # Sub-GHz (CC1101)
│   ├── ble/                 # Bluetooth Low Energy
│   ├── wifi/                # WiFi (external ESP32)
│   ├── ir/                  # Infrared
│   └── nfc/                 # NFC
├── helpers/                 # Support modules
│   ├── usb_cdc.c            # USB serial communication
│   ├── bt_serial.c          # Bluetooth serial
│   ├── wips_engine.c        # WiFi IPS
│   └── external_radio.c     # External module manager
├── protocol/                # Binary protocol implementation
│   ├── flock_protocol.h     # Protocol definitions
│   ├── proto_serialize.c    # Message encoding
│   └── proto_parse.c        # Message decoding
├── scenes/                  # UI scene handlers
└── tests/                   # Python test suite
```

---

## Passive Scanners

### Sub-GHz Scanner

Monitors Sub-GHz radio frequencies for RF signals.

**Frequencies Monitored:**
| Frequency | Common Uses |
|-----------|-------------|
| 300 MHz | Low-end devices |
| 315 MHz | US garage doors, car remotes |
| 390 MHz | Automotive |
| 418 MHz | Industrial |
| 426 MHz | TPMS sensors |
| 433.92 MHz | EU remotes, sensors |
| 445 MHz | Various |
| 868.35 MHz | EU devices |
| 915 MHz | US ISM band |
| 925 MHz | High-end devices |

**Detected Signal Types:**
- Remote controls (car, garage)
- Replay attacks (the same frame again; not reported while a listener profile runs, and
  never for sensors and pagers, which repeat by design)
- RF jamming: a carrier above -50 dBm held for more than 1000 ms with no frame decoded
  (`scanners/subghz/subghz_decoder.c`; not while an activity profile runs). The app groups
  these reports into episodes and rates one carrier on one frequency MEDIUM (a handheld radio
  or headset does the same); HIGH once it holds on 3+ frequencies or recurs for a minute
  (`app/src/main/java/com/flockyou/scanner/flipper/SubGhzHeldCarrier.kt`)
- Noise floor: the lowest RSSI of each hop visit is sent to the phone (floor tail of
  `0x40`). The Flipper draws no conclusion from it; the Android app reports noise-floor
  jamming when the floor is raised on three or more frequencies at once
  (`app/src/main/java/com/flockyou/scanner/flipper/SubGhzFloorJamming.kt`)
- With a listener profile (below): weather sensors, tyre sensors, alarm sensors, utility
  meters, pager messages

**Decoders:**
- The 53 protocols of the Flipper firmware's own Sub-GHz registry (Princeton, KeeLoq, CAME,
  Nice FLO, Security+ 1.0 / 2.0, Holtek, Magellan, Honeywell (doorbell), ...). That registry
  has no weather, tyre-pressure, pager or meter decoder.
- Flock Bridge's own receive-only decoders in `scanners/subghz/protocols/`: POCSAG,
  ERT-SCM, Acurite-592TXR, Acurite-606TX, LaCrosse-TX141THBv2, Honeywell-5800, TPMS-Ford,
  TPMS-Toyota. Each is tested on the host against recordings or published frames; none has
  been tried on air. Most need a listener profile to be heard (their own radio settings).

**Transmitter identity** (`scanners/subghz/subghz_identity.c`): for a decoded frame the
Flipper computes FNV-1a 64 over the decoder name and the part of the frame that does not
change: a serial / ID field, else the fixed part of a rolling code, else the whole key of a
static-code protocol of at least 24 bits. Counters, hop codes, buttons and sensor values are
never part of it, and only the hash leaves the Flipper. Flags: `0x01` present, `0x02` serial,
`0x04` fix, `0x08` key, `0x10` weak (value below 0x10000, judged from the value and not its
printed width; shared by many transmitters), `0x20` rolling code. A rolling-code frame with no
stable part to hash (a dynamic decoder that prints no serial or Fix field) is sent with the
`0x20` flag alone (no `0x01`, hash 0), so the phone can still rate a repeated code of it as a
replay. The phone uses the identity to recognise the same remote or sensor at different
places; it ignores the identity of tyre sensors. Host-tested in
`tests/unit/test_subghz_identity.c` / `.py`.

### Sub-GHz Listener Profiles (`0x20`)

A Sub-GHz Config message selects a profile by probe type; type `0xFF` stops it and the
scanner goes back to its default hopping. One profile runs at a time. Payload:
`[probe_type u8][frequency u32, 0 = the profile's list][modulation u8, ignored]`. A frequency
outside 300-348 / 387-464 / 779-928 MHz is refused with status 2.

Decode profiles feed chosen decoders and send Sub-GHz Decoded Frame (`0x41`):

| Type | Profile | Frequencies | Radio settings | Decoders fed |
|------|---------|-------------|----------------|--------------|
| 0 | TPMS | 315.0, 433.92 MHz | own 2-FSK table, 38 kHz deviation (experimental) | TPMS-Ford, TPMS-Toyota only |
| 3 | Pager | 439.9875 MHz | own 2-FSK table, 9.5 kHz deviation | POCSAG only |
| 4 | PowerGrid | 912.6 MHz | own OOK table, raised data rate (experimental) | ERT-SCM only |
| 7 | Thermal | 433.92 MHz | stock OOK 650 kHz | the three weather decoders |
| 9 | BlindSpotter | 345.0, 319.5, 433.92, 315.0 MHz | stock OOK 650 kHz | all; text is sent for remote-control protocols too |

Activity profiles decode nothing. They measure signal strength and send one Sub-GHz
Activity (`0x47`) per window and frequency: duty cycle, burst count, mean burst length,
burst period, average and peak RSSI.

| Type | Profile | Frequencies |
|------|---------|-------------|
| 1 | P25 | 851-869 MHz in 30 slices of 600 kHz; a frequency is the centre of a slice |
| 5 | Crane | 433.42, 433.92, 434.42, 868.35, 915.0 MHz |
| 6 | ESL | 433.92, 868.35 MHz |
| 8 | LoRaWAN | US915 sub-band 2 (903.9-905.3 MHz), EU868 (867.1-868.5 MHz) |
| 10 | MicCheck | 902-928 MHz in 44 slices of 600 kHz |

Type 2 (LoJack, 173.075 MHz) is outside every band the radio tunes and is always refused.
Sources for every frequency and register value are in `scanners/subghz/subghz_profiles.c`
and `scanners/subghz/protocols/flock_subghz_presets.h`. Nothing here was tried on air.

**Configuration:**
- RSSI threshold: -90 dBm default
- Replay detection: enabled
- Jamming detection: enabled
- Hop interval: 1000 ms per frequency (`flock_bridge.c` overrides the scheduler default of 2500 ms), a hop deferred at most 3000 ms while a frame or carrier is received; the scanner hops continuously and the phone sends no scan requests

### BLE Scanner

Detects Bluetooth Low Energy devices and trackers.

**Detection Capabilities:**
| Tracker Type | Detection Method (`scanners/ble/ble_tracker_detect.c`) |
|--------------|------------------|
| Apple AirTag | Apple manufacturer data (company ID 0x004C), AirTag / Find My type, 25 bytes or more |
| Apple Find My | Same, shorter payload |
| Tile | 16-bit service UUID 0xFEED or 0xFEEC |
| Samsung SmartTag | Service data UUID 0xFD5A (SmartThings Find). Samsung manufacturer data alone is not used |
| Chipolo | 16-bit service UUID 0xFE50 |

**BLE Spam Detection:**
- Fake AirPods popups
- Android FastPair spam
- Windows Swift Pair spam

**Features:**
- Following detection (repeated sightings within a time window; the Flipper has no position, so a device that stays nearby counts too)
- RSSI-based proximity estimation
- Device name resolution
- Service UUID logging

**Limitations:**
There is no internal BLE scan: the Flipper SDK offers none to apps, and the radio's RF test mode cannot receive advertisements (`scanners/ble/ble_scanner.c`). Advertisements come from an external ESP32 board.

### WiFi Scanner (External ESP32)

Requires external ESP32 module connected via UART.

**Scan Modes:**
- **Passive** - Listen only (stealthy)
- **Active** - Send probe requests (faster discovery)
- **Monitor** - Full raw frame capture

**Detected Information:**
- SSID, BSSID, channel
- Signal strength (RSSI)
- Security type (Open, WEP, WPA, WPA2, WPA3, Enterprise)
- Hidden network detection

**Advanced Features:**
- Deauthentication frame detection
- Channel hopping
- Configurable dwell time

The Status screen shows `Ext:OLD FW` when the board's firmware is older than Flock Bridge
expects (`EXT_RADIO_PROTOCOL_VERSION_EXPECTED`): flash the current ESP32 firmware.

### IR Scanner

Passive infrared signal detection.

**Supported Protocols:**
NEC, NEC Extended, Samsung32, RC5, RC5X, RC6, SIRC, SIRC15, SIRC20, Kaseikyo, RCA

**Detection Types:**
- Normal button presses
- Repeated signals (button held)
- Brute force attacks (rapid different codes)
- Replay attacks (suspicious repetition)

**Opticom strobe listener (`0x21`):** when enabled, the IR scanner also looks for flash
trains at the two traffic-preemption priority rates, about 10 Hz (low priority) and about
14 Hz (high priority), and reports them as an IR result with protocol name `OPTICOM`,
command = rate in Hz x 10, address = flashes counted. Windows are 9.5-10.5 Hz and
13.5-14.5 Hz; a train needs 8 flashes (12 if flashes were missed). Rates and tolerances are
from the GTT Opticom 792 emitter data sheet and the TOMAR 1790-1014 / SSLC-1014 data sheets
(cited in `scanners/ir/ir_strobe_detect.h`). The Flipper's IR receiver is a 38 kHz band-pass
remote-control module, while an emitter flashes without a carrier: expect short range and
dropped flashes. Not tested against an emitter.

### NFC Scanner

Passive NFC card and tag detection.

**Supported Types:**
- **Type A (ISO14443A):** MIFARE Classic, Ultralight, DESFire, Plus, NTAG
- **Type B (ISO14443B):** Various cards
- **Type F (FeliCa):** Sony FeliCa cards
- **Type V (ISO15693):** Vicinity cards

**Card Identification:**
- MIFARE Classic 1K/4K
- MIFARE Ultralight
- MIFARE DESFire
- MIFARE Plus
- NTAG 213/215/216
- Payment cards
- Transit cards
- Access control cards
- Phone NFC

**ISO 15693 UID reporting (`0x27`):** when enabled, a Type V tag's UID is read with one
INVENTORY request and reported (8 bytes, most significant byte first), and tags are
deduplicated by UID like other cards. Range is the Flipper antenna's few centimetres.

### Inductive Loop Listener (`0x26`)

Measures the oscillation frequency (20-150 kHz) of a vehicle-detector loop and reports one
Loop Measurement (`0x45`) per window (100-2000 ms, default 500 ms) with the frequency, the
edge count and a `stable` flag (all sub-windows agree within 0.5 %).

The Flipper cannot sense a loop's field by itself. **External circuit required:**

```
pickup coil --||-- amplifier / comparator --[1 k]--> pin 16 (PC0)
                                     GND ----------> pin 18 (GND)
                                     3V3 <---------- pin 9  (3.3 V)
```

- Pickup coil: a few dozen turns (air coil or ferrite rod), AC-coupled.
- Comparator with hysteresis, powered from the Flipper's 3.3 V, giving a clean 0 / 3.3 V
  square wave. Open-collector types (LM393) work: the pin's internal pull-up is on.
- 1 k series resistor at the pin (PC0 is also the Wiegand probe's D0 output).
- Never more than 3.3 V on the pin; never connect a coil or loop to it directly.

The pin is an input for as long as the listener runs. Edges are counted in hardware by
LPTIM2 (no interrupts), which is why the pin is PC0: it is the only header pin with a free
counter input. Resolution is +/-1 edge per window: +/-2 Hz at 500 ms, +/-10 Hz at 100 ms.
The Wiegand probe drives the same pin, so the two exclude each other: a Wiegand probe sent
while the listener runs is refused with an error ("PC0 in use by the loop listener"), and
the listener answers "busy" while a Wiegand replay is in progress. Details in `handlers/passive/passive_gpio.c`. Not tested on hardware.

### nRF24 Promiscuous Sniffer (`0x22`, external board)

Starts the receive-only promiscuous sniffer of the external board's nRF24L01+ and forwards
each device it finds as NRF24 Device (`0x48`): address (on-air byte order, the reverse of
the order the nRF24 address registers and the injection probe take), channel, frame
count, and vendor / unencrypted-keystroke flags only when a payload matched a published
signature (otherwise 0). Needs FlockMulti firmware 2.4.0 or later (capability
`nRF24 Promiscuous`); with older firmware or no nRF24 module the reply is "hardware missing".
Method (Travis Goodspeed's 2-byte-address trick, Enhanced ShockBurst CRC check) and sources
are in `esp32_firmware/flock_nrf24_promisc.h` and `flock_nrf24_esb.h`. While sniffing, the
board refuses nRF24 transmit commands. Not tested on air.

---

## Active Probes

Active probes transmit signals for security testing. **Use responsibly and only on systems you own or have authorization to test.**

Every transmitting probe (`0x0E` to `0x18`) is refused unless active probes are armed on the
Flipper itself: **Settings > Active Probes**. Arming lasts 5 minutes and cannot be done over
USB or Bluetooth. A probe sent while not armed gets an Error (`0xFF`) with code `0x04` and the
text `Active probes not armed (Flipper: Settings > Active Probes)`. A single probe command is
limited to 5000 ms of output, and after a probe that ran longer than 250 ms the next one is
refused (code `0x04`) until as much time again has passed. Losing the arm, or the link to the
phone, stops a running probe. The one exception to the arm is BLE Active Scan with mode 0
(back to passive), which only ends transmissions.

The commands below are the direct form. The phone can also send them in the correlated
envelope (`0x23`-`0x25`, answered with `0x43` / `0x44`), see
[ACTIVE_PROBES_PROTOCOL.md](../../docs/ACTIVE_PROBES_PROTOCOL.md).

A direct probe that was carried out is answered with Probe Done (`0x42`, payload: the probe's
message type); a refused or failed one with an Error (`0xFF`): one error-code byte followed by up to 64
bytes of text. Error codes: `0x01` invalid message, `0x02` not implemented, `0x03` hardware failure, `0x04` busy, `0x05`
timeout, `0x06` invalid parameter.

Multi-byte integers in the payloads are little-endian. Layouts are those read by
`protocol/proto_parse.c` and `protocol/proto_parse_probes.c`; ranges are what the parser and
the handler together accept.

### LF Probe / Tire Kicker (`0x0E`)
125kHz carrier for TPMS sensor wake-up testing.

```
Payload: [duration_ms u16]
- Duration: 100-5000 ms (anything else is rejected)
```

In the envelope, schema 2 adds listening for tyre sensors before and after the carrier
(8-byte body, `FlockLfProbeV2Payload`).

### IR Strobe / Opticom (`0x0F`)
Traffic light preemption signal testing.

```
Payload: [frequency_hz u16][duty_cycle u8][duration_ms u16]
- Frequency: 1-100 Hz (10 Hz low priority, 14 Hz high priority)
- Duty cycle: 1-100 % (anything else is rejected)
- Duration: 100-5000 ms (longer is rejected)
```

### WiFi Probe TX (`0x10`)
Send WiFi probe requests via external ESP32.

```
Payload: [ssid_len u8][ssid...]
- SSID: up to 32 bytes (a longer length is rejected)
- Requires a connected external ESP32
```

### BLE Active Scan (`0x11`)
Force BLE devices to send scan responses.

```
Payload: [mode u8]
- Mode: 0 = passive, 1 = active
- With an external radio that reports BLE scan capability, the command is passed to it.
- Without one, the internal radio cannot scan actively: mode 1 is answered with an Error
  (not implemented, "Active BLE scan needs an external radio with BLE"); mode 0 is answered
  with Probe Done and changes nothing.
```

### Zigbee Beacon (`0x12`)
Transmit Zigbee beacons for mesh mapping.

```
Payload: [channel u8]
- Channel: 11-26 (Zigbee), 0 = hop; any other value is rejected
- With an external radio that reports Zigbee capability, the command is passed to it.
- Without one, the probe is refused with an Error (not implemented). The firmware in
  esp32_firmware/ does not report that capability.
```

### GPIO Pulse / Ghost Car (`0x13`)
Inductive loop sensor spoofing.

```
Payload: [frequency_hz u32][duration_ms u16][pulse_count u16]
- Frequency: 1-500000 Hz (20-150 kHz typical)
- Duration: 10-5000 ms, otherwise rejected
- Pulse count: 1-20, or 0 to pulse for the whole duration; more than 20 is rejected
- A duration shorter than one period is rejected
```

### Sub-GHz Replay (`0x14`)
Replay captured RF signals for testing replay attack defenses.

```
Payload: [frequency u32][data_len u16][repeat_count u8][data...]
- Frequency in Hz: 300-348, 387-464 or 779-928 MHz, otherwise rejected
- data_len: 1-256 bytes (more than 256 is rejected)
- Repeat count: 1-10
- Data: pairs of bytes, each pair one pulse duration in microseconds, high byte first
  (unlike the rest of the protocol); durations of 0 or of 50000 and more are skipped
- Total airtime over 5000 ms is rejected
```

### Wiegand Replay (`0x15`)
Access control card replay.

```
Payload: [facility_code u32][card_number u32][bit_length u8]
- Bit length 26 (8-bit facility, 16-bit card) or 34 (16-bit facility, 16-bit card);
  any other length, or a value too large for its field, is rejected
```

### MagSpoof (`0x16`)
Magnetic stripe card emulation.

```
Payload: [track1_len u8][track1...][track2_len u8][track2...]
- Track 1: max 79 chars
- Track 2: max 40 chars
- A longer track, a character outside the track's alphabet, or two empty tracks is rejected
```

### iButton Emulate (`0x17`)
Dallas 1-Wire key emulation. **Not implemented:** the handler checks the payload and then
always answers Error `0x02` ("iButton emulation not implemented"). Nothing is emulated.

```
Payload: [key_id 8 bytes]
```

### NRF24 MouseJacker (`0x18`)
Wireless keyboard/mouse keystroke injection.

```
Payload: [address 5 bytes][keycode_count u8][keycodes...]
- 1-64 keycodes per injection
- Requires a connected external radio that reports nRF24 inject capability
```

### What the Android app sends

`FlipperProtocol.kt` in the app is stricter than the firmware in three places: it only builds
26-bit Wiegand requests, it limits the GPIO pulse frequency to 1000-200000 Hz, and it limits
its own values before sending (for example LF duration 100-5000 ms, Sub-GHz repeats 1-10,
GPIO duration 50-5000 ms, IR strobe duty 1-100 % and 100-5000 ms). The firmware does not
adjust a value that is out of range: its parsers pass values through and the handlers reject.

---

## WIPS Engine

The Wireless Intrusion Prevention System provides real-time WiFi threat detection.

### Detected Threats

Alerts the engine raises (`helpers/wips_detectors.c`):

| Threat | Severity | Description |
|--------|----------|-------------|
| Evil Twin | HIGH or LOW | Same SSID on another BSSID with different security (HIGH) or another vendor's address (LOW) |
| Deauth Flood | CRITICAL, or HIGH below the flood threshold | Deauthentication frames observed |
| Karma Attack | HIGH | One BSSID answering for 3 or more different SSIDs |
| Hidden + Strong | MEDIUM | Suspicious hidden network |
| Weak Encryption | LOW | WEP |
| Suspicious Open | MEDIUM | Potential honeypot |

The protocol also defines alert types for Rogue AP, MAC Spoofing, Signal Anomaly, Beacon
Flood and Channel Interference (`WipsAlertType` in `protocol/flock_protocol.h`). No detector
raises them in this version.

### Configuration

```c
// Defaults set in helpers/wips_engine.c
config.detect_evil_twin = true;
config.detect_deauth = true;
config.detect_karma = true;
config.detect_rogue_ap = true;             // no detector uses it yet
config.detect_hidden_strong = true;
config.detect_weak_encryption = true;
config.detect_suspicious_open = true;
config.hidden_strong_rssi_threshold = -55; // dBm
config.deauth_detection_window_ms = 5000;  // ms
config.deauth_threshold_count = 5;         // frames observed
```

---

## External Hardware

### GINTBN Multi-Board (Recommended)

The **GINTBN Flipper Zero Modification Module** is the recommended expansion board, providing:

- **ESP32** - WiFi scanning and monitor mode
- **CC1101** - High-gain extended Sub-GHz (wider range than internal)
- **nRF24L01+** - 2.4GHz sniffer and MouseJacker support

**Features:**
- Plug-and-play via GPIO header
- Pre-flashed with ESP32 Marauder firmware (replaceable with Flock firmware)
- SD card slot for data storage
- All three radios accessible simultaneously

**Flashing Flock Firmware:**
```bash
# Navigate to firmware directory
cd flipper_app/esp32_firmware

# Flash using Arduino IDE or PlatformIO
# Select board: ESP32 Dev Module
# Upload: flock_multiboard.ino
```

### Supported Modules

| Module | Interface | Capabilities |
|--------|-----------|--------------|
| **GINTBN Multi-Board** | UART | WiFi + Sub-GHz + nRF24 (all-in-one) |
| ESP32-WROOM/WROVER | UART | WiFi scanning, BLE extended |
| ESP32-C5 | UART | WiFi scanning on 2.4 and 5 GHz, BLE extended |
| ESP8266 | UART | Radio type known to the protocol; no firmware for it in this repository |
| CC1101 | SPI (via ESP32) | Extended Sub-GHz |
| nRF24L01+ | SPI (via ESP32) | 2.4 GHz sniffer/injection |

`helpers/external_radio.h` also names CC2500 and SX1276/78 board types, but no command or
firmware uses them: they are not supported. LoRa is not received by any module here.

### Connection (GINTBN / ESP32)

```
Flipper GPIO Header:
┌─────────────────────────────────────┐
│  3.3V  GND  [13]TX  [14]RX         │
│                                     │
│  Pin 13 (TX) ──> ESP32 RX (GPIO 16)│
│  Pin 14 (RX) <── ESP32 TX (GPIO 17)│
│  GND ────────── GND                 │
│  3.3V ───────── 3.3V (or USB power) │
└─────────────────────────────────────┘
```

**Alternative LPUART (Pins 15/16):**
- Pin 15 (TX) → ESP32 RX
- Pin 16 (RX) ← ESP32 TX

**Baud Rate:** 115,200

### ESP32-C5 (dual-band)

The ESP32-C5 scans 2.4 GHz and 5 GHz. Its GPIO numbering differs from the
classic ESP32 (GPIO 16-22 do not exist), so both sketches switch pin maps
when built for the C5:

| Signal | Classic ESP32 | ESP32-C5 |
|--------|---------------|----------|
| UART RX (from Flipper pin 13 TX) | GPIO 16 | GPIO 4 |
| UART TX (to Flipper pin 14 RX) | GPIO 17 | GPIO 5 |
| SPI MOSI / MISO / SCK | 23 / 19 / 18 | 8 / 9 / 10 |
| CC1101 CS / GDO0 / GDO2 | 5 / 4 / 2 | 6 / 0 / 1 |
| nRF24 CSN / CE / IRQ | 15 / 22 / 21 | 23 / 24 / not connected |

Build and flash with arduino-esp32 core 3.3.7. The sketch folder must have
the sketch's name and hold the three headers. The C5 build links the NimBLE
host for BLE scanning and does not fit the default 1.2 MB app slot, so it
needs a larger app partition:

```bash
mkdir -p /tmp/flock_multiboard
cp flipper_app/esp32_firmware/flock_multiboard.ino flipper_app/esp32_firmware/*.h /tmp/flock_multiboard/
FQBN=esp32:esp32:esp32c5:CDCOnBoot=cdc,PartitionScheme=min_spiffs
arduino-cli compile --fqbn $FQBN /tmp/flock_multiboard
arduino-cli upload  --fqbn $FQBN -p /dev/cu.usbmodemXXXX /tmp/flock_multiboard
```

`CDCOnBoot=cdc` puts the log output and the USB test link on the C5's native
USB port.

What differs from the classic ESP32:

- Network scans cover both bands and take about 12 s. Scans run in the
  background, so pings and commands are answered while one is in progress.
- The deauth monitor (it can also report probe requests, which Flock Bridge does not ask for) hops 2.4 GHz channels 1-13 and the 5 GHz channels
  36, 40, 44, 48, 149, 153, 157, 161 and 165. It can be parked on any one 5 GHz
  channel (36-64 and 100-144 in steps of 4, 149-177) with a fixed monitor
  channel. While the monitor is on, the C5 pauses at least 8 s between network
  scans (a scan takes about 12 s), so the monitor gets about 40 % of the time.
- A probe request (active probe) that arrives during a network scan stops the
  scan, is sent, and the next scan follows after the usual pause; at most one
  scan is stopped per completed scan.
- The C5 only receives 20 MHz channels: frames sent at 40/80 MHz width (most
  5 GHz data traffic) are not seen. Beacons, probes and deauthentication frames
  are sent at 20 MHz and are.
- BLE scanning goes through the NimBLE host instead of raw HCI. Commands,
  limits and records are the same.

Tested on an ESP32-C5 dev board over the USB test link (WiFi scan on both
bands, monitor, BLE passive and active scan). Not tested: the UART pins
against a Flipper, and the C5 pin map with a CC1101 or nRF24 attached.

The USB sniffer firmware (`esp32_sniffer/`) uses a different C5 pin map:

| Signal | This firmware (C5) | `esp32_sniffer` (C5) |
|--------|--------------------|----------------------|
| SPI SCK / MISO / MOSI | 10 / 9 / 8 | 6 / 9 / 8 |
| CC1101 CS | 6 | 10 |
| nRF24 CSN / CE | 23 / 24 | 4 / 5 |
| Flipper UART RX / TX | 4 / 5 | not used |

A C5 wired for one firmware needs rewiring, or the sniffer's pins overridden
(`esp32_sniffer/main/board_pins.h`), for the other.

A network scan that fails to start, fails or times out is reported with a
status byte in `WIFI_SCAN_DONE` (0 completed, 1 did not start, 2 failed,
3 timed out); older firmware sends `WIFI_SCAN_DONE` with no payload and only
on success.

### Bench Test Without a Flipper

Both sketches accept the UART protocol on their USB serial port too.
`esp32_firmware/tools/esp32_radio_test.py` drives it from a computer and
checks framing, every command's reply, scan results, the monitor, BLE scan
bursts and reset:

```bash
python3 flipper_app/esp32_firmware/tools/esp32_radio_test.py /dev/cu.usbmodemXXXX --show-networks
```

Without `--active` the board transmits only what a normal WiFi scan
transmits. `--active` adds one wildcard WiFi probe request and one active
BLE scan burst.

After the first valid frame arrives over USB, the firmware mirrors responses
to USB and stops printing log text there until the next reset. The Flipper
UART is unaffected.

### Multi-Board Internal Connections

For GINTBN-style boards, the ESP32 connects to CC1101 and nRF24 via SPI:

```
ESP32 Pin Mapping:
┌──────────────────────────────────────────┐
│ SPI Bus (Shared):                        │
│   GPIO 23 (MOSI) ─┬─> CC1101 MOSI        │
│                   └─> nRF24 MOSI         │
│   GPIO 19 (MISO) <┬── CC1101 MISO        │
│                   └── nRF24 MISO         │
│   GPIO 18 (SCK)  ─┬─> CC1101 SCK         │
│                   └─> nRF24 SCK          │
├──────────────────────────────────────────┤
│ CC1101:                                  │
│   GPIO 5  (CS)   ──> CC1101 CS           │
│   GPIO 4  (GDO0) <── CC1101 GDO0         │
│   GPIO 2  (GDO2) <── CC1101 GDO2         │
├──────────────────────────────────────────┤
│ nRF24L01+:                               │
│   GPIO 15 (CS)   ──> nRF24 CSN           │
│   GPIO 22 (CE)   ──> nRF24 CE            │
│   GPIO 21 (IRQ)  <── nRF24 IRQ           │
└──────────────────────────────────────────┘
```

### Firmware Files

| File | Description |
|------|-------------|
| `esp32_firmware/flock_multiboard.ino` | Full multi-radio firmware (recommended) |
| `esp32_firmware/flock_wifi_scanner.ino` | WiFi-only firmware (basic) |
| `esp32_firmware/flock_nrf24_promisc.h` | nRF24 promiscuous sniffer (part of the multi-radio firmware) |
| `esp32_firmware/flock_nrf24_esb.h` | Enhanced ShockBurst frame recovery, host-testable |

### Capability Detection

The firmware reports capabilities based on detected hardware:

| Capability | Flag | Description |
|------------|------|-------------|
| WiFi Scan | `0x001` | Basic WiFi scanning |
| WiFi Monitor | `0x002` | Promiscuous mode |
| WiFi Deauth | `0x004` | Deauth detection |
| WiFi Inject | `0x008` | Frame injection |
| Sub-GHz RX | `0x010` | CC1101 receive |
| Sub-GHz TX | `0x020` | CC1101 transmit |
| BLE Scan | `0x040` | BLE advertisement scan |
| BLE Advertise | `0x080` | BLE advertising |
| nRF24 Sniff | `0x100` | 2.4GHz packet sniffing |
| nRF24 Inject | `0x200` | 2.4GHz packet injection |
| nRF24 MouseJack | `0x400` | Wireless keyboard attack |
| Zigbee | `0x800` | Zigbee scan / beacon |
| WiFi 5 GHz | `0x1000` | 5 GHz scanning (ESP32 chips that support it) |
| nRF24 Promiscuous | `0x2000` | Promiscuous device sweep (firmware 2.4.0+) |

The firmware in `esp32_firmware/` never reports WiFi Deauth, WiFi Inject, Sub-GHz TX, BLE
Advertise, nRF24 MouseJack or Zigbee.

### Protocol

Binary protocol between the Flipper and the external board (`helpers/external_radio.h`).
This is a different protocol from the one between the Flipper and the Android app described
under [Protocol Reference](#protocol-reference):
```
[0xAA][LEN_H][LEN_L][CMD][PAYLOAD...][CRC8]
```
The payload length is 16-bit big-endian, at most 512 bytes. The check byte is the XOR of all
bytes except the start byte.

**Command Ranges:**
- `0x01-0x0F` - System commands (ping, info, reset)
- `0x10-0x1F` - WiFi commands
- `0x20-0x2F` - Sub-GHz / CC1101 commands
- `0x30-0x3F` - BLE commands
- `0x40-0x4F` - nRF24 specific commands
- `0x50-0x5F` - Zigbee commands

The external radio manager auto-detects connected hardware via heartbeat.

---

## Protocol Reference

### Message Format

```
┌─────────┬─────────┬────────────────┬─────────────────┐
│ Version │  Type   │ Payload Length │     Payload     │
│  1 byte │ 1 byte  │    2 bytes     │   0-500 bytes   │
└─────────┴─────────┴────────────────┴─────────────────┘
```

- **Version:** Protocol version (currently 1)
- **Type:** Message type ID
- **Payload Length:** Little-endian, max 500 bytes
- **Payload:** Type-specific data. Multi-byte integers are little-endian

There is no checksum and no start marker. When the version is not 1 or the type is unknown, the
Flipper drops one byte and looks for the next valid header, and answers a declared payload length over 500 with an Error.
The same framing is implemented in the app (`scanner/flipper/FlipperProtocol.kt`) and in
`tests/flock_protocol.py`.

### Message Types

| Type | Name | Direction |
|------|------|-----------|
| 0x00 | Heartbeat | Bidirectional |
| 0x01 | WiFi Scan Request | App → Flipper |
| 0x02 | WiFi Scan Result | Flipper → App |
| 0x03 | Sub-GHz Scan Request | App → Flipper |
| 0x04 | Sub-GHz Scan Result | Flipper → App |
| 0x05 | Status Request | App → Flipper |
| 0x06 | Status Response | Flipper → App |
| 0x07 | WIPS Alert | Flipper → App |
| 0x08 | BLE Scan Request | App → Flipper |
| 0x09 | BLE Scan Result | Flipper → App |
| 0x0A | IR Scan Request | App → Flipper |
| 0x0B | IR Scan Result | Flipper → App |
| 0x0C | NFC Scan Request | App → Flipper |
| 0x0D | NFC Scan Result | Flipper → App |
| 0x0E-0x18 | Active Probes (transmit; see [Active Probes](#active-probes)) | App → Flipper |
| 0x20 | Sub-GHz Config (listener profile) | App → Flipper |
| 0x21 | IR Config (Opticom strobe listener on/off) | App → Flipper |
| 0x22 | NRF24 Config (promiscuous sniffer on/off) | App → Flipper |
| 0x23 | Probe Request | App → Flipper |
| 0x24 | Probe Chunk | App → Flipper |
| 0x25 | Probe Cancel | App → Flipper |
| 0x26 | GPIO Loop Measure (on/off, window) | App → Flipper |
| 0x27 | NFC-V Config (ISO 15693 UID reporting on/off) | App → Flipper |
| 0x40 | Sub-GHz Scan Status | Flipper → App |
| 0x41 | Sub-GHz Decoded Frame | Flipper → App |
| 0x42 | Probe Done | Flipper → App |
| 0x43 | Probe Result | Flipper → App |
| 0x44 | Probe Observation | Flipper → App |
| 0x45 | Loop Measurement | Flipper → App |
| 0x46 | Passive Status | Flipper → App |
| 0x47 | Sub-GHz Activity | Flipper → App |
| 0x48 | NRF24 Device | Flipper → App |
| 0xFF | Error Response | Flipper → App |

`0x23`-`0x25` and `0x43`-`0x44` are not passive listener messages: they are the correlated
active-probe envelope ([ACTIVE_PROBES_PROTOCOL.md](../../docs/ACTIVE_PROBES_PROTOCOL.md)).

The five passive configuration messages (`0x20`-`0x22`, `0x26`, `0x27`) start or stop a
listener. Each is answered with exactly one Passive Status (`0x46`):
`[config message type u8][probe type u8, 0 unless 0x20][status u8]`, status 0 listening,
1 stopped, 2 frequency not supported, 3 hardware missing, 4 busy, 5 not implemented,
6 invalid request. All listeners are stopped when the phone disconnects (both USB and
Bluetooth gone) and when the app exits.

Two Flipper → App Sub-GHz messages carry optional tails after their original payload
(`protocol/flock_protocol.h`, written in `protocol/proto_serialize.c`). No message type was
added for them. A reader that predates a tail ignores it; a reader that knows it treats a
missing, short or other-version tail as "unknown".

- **Sub-GHz Scan Result (`0x04`)**: `[timestamp u32][freq_start u32][freq_end u32][count u8]`
  and `count` 29-byte records, then a signal-type tail of one byte per record, with no version
  byte: 0 unknown, 1 remote, 2 sensor, 3 pager, 4 replay, 5 jamming. The firmware sends one
  record per message; when that record has a transmitter identity, an identity tail follows:
  `[version u8 = 1][flags u8][hash u64]` (10 bytes; flags and hash under
  [Sub-GHz Scanner](#sub-ghz-scanner)). With no identity flag at all the frame is unchanged.
- **Sub-GHz Scan Status (`0x40`)**: the 28-byte status, then a floor tail of 9 bytes:
  `[version u8 = 1][frequency u32][floor_dbm i8][samples u8][decodes u8][preset u8]`, the
  noise floor (lowest RSSI) of the visit to the hop frequency just left, how many RSSI
  samples and decoded frames it had, and the receiver preset.

The app's protocol numbers, signal types, identity flags, tail constants and hop timing
(dwell, maximum hop deferral, frequency and preset counts) are checked against the firmware
sources by `app/src/test/java/com/flockyou/scanner/flipper/SubGhzFirmwareParityTest.kt`.
Golden frames test both sides against the same bytes:
`tests/unit/test_golden_frames.c` (run by `test_golden_frames.py` with the host compiler)
serialises fixed field values with `protocol/proto_serialize.c` and compares them byte for byte
with `app/src/test/resources/flipper/subghz_golden_frames.txt`, which the app's parser reads in
`SubGhzGoldenFramesTest`. After a deliberate wire change, rewrite the file with
`test_golden_frames --write <file>`.

### Status Response (0x06)

```c
struct {
    uint8_t protocol_version;
    uint8_t wifi_board_connected;
    uint8_t subghz_ready;
    uint8_t ble_ready;
    uint8_t ir_ready;
    uint8_t nfc_ready;
    uint8_t battery_percent;
    uint32_t uptime_seconds;
    uint16_t wifi_scan_count;
    uint16_t subghz_detection_count;
    uint16_t ble_scan_count;
    uint16_t ir_detection_count;
    uint16_t nfc_detection_count;
    uint16_t wips_alert_count;
}
```

A 19-byte tail follows these 23 bytes (`FlockProbeStatusTail`): probe schema version, implemented
probes, protocol version and capabilities of the external board, and whether probes are armed and
for how long.

---

## Configuration

### Persistent Settings

Settings are stored in the app's data folder as `settings.bin` (`APP_DATA_PATH("settings.bin")`, which on the SD card is `/ext/apps_data/flock_bridge/settings.bin`).

```c
struct FlockRadioSettings {
    FlockRadioSourceMode subghz_source;  // Auto/Internal/External/Both
    FlockRadioSourceMode ble_source;
    FlockRadioSourceMode wifi_source;    // External only
    bool enable_subghz;
    bool enable_ble;
    bool enable_wifi;
    bool enable_ir;
    bool enable_nfc;
    bool background_wifi_active_policy;  // Background WiFi active TX, off by default
};
```

### Scanner Defaults

Defaults before any saved settings are loaded (`flock_bridge.c`):

| Scanner | Default State | Default source | RSSI Threshold |
|---------|---------------|----------------|----------------|
| Sub-GHz | Enabled | Internal | -90 dBm |
| BLE | Disabled | External (there is no internal BLE scan) | -85 dBm |
| WiFi | Disabled | External | -90 dBm |
| IR | Disabled | - | N/A |
| NFC | Disabled | - | N/A |

### Timing Configuration

| Parameter | Value |
|-----------|-------|
| Sub-GHz hop interval | 1000 ms (scheduler default 2500 ms, overridden in `flock_bridge.c`) |
| BLE scan interval | 10000 ms (scheduler default 5000 ms, overridden in `flock_bridge.c`) |
| WiFi scan interval | 10000 ms |
| IR scan | Continuous while enabled |
| Scheduler tick | 100 ms |
| Memory cleanup | 60000 ms |

---

## Building

### Prerequisites

```bash
# Install ufbt
pip install ufbt

# Update SDK
ufbt update
```

### Build Commands

```bash
# Standard build
make build

# Build and install to connected Flipper
make install

# Build and deploy (no launch)
make deploy

# Debug build
make debug

# Copy the built FAP to dist/
make dist

# Lint / format with ufbt
make lint
make format

# Clean build artifacts
make clean

# Generate compile_commands.json for IDE
make compiledb
```

### Build System

The FAP uses both `ufbt` and a traditional Makefile:

- **`ufbt`** - Recommended, handles SDK automatically
- **`Makefile`** - Convenience wrapper with additional targets
- **`application.fam`** - FAP manifest with sources and dependencies

---

## Testing

### Setup

```bash
# Install test dependencies
make test-deps
```

### Running Tests

```bash
# Unit tests (no Flipper required); `make test` is the same
make test-unit

# E2E tests (requires connected Flipper with FAP running)
make test-e2e

# All tests
make test-all

# Protocol tests only
make test-protocol

# USB CDC communication test
make test-cdc

# Sub-GHz and BLE scanner E2E tests (Flipper required)
make test-subghz-ble
make test-subghz
make test-ble

# Coverage report
make test-coverage
```

### Test Structure

```
tests/
├── unit/                    # Unit tests
│   ├── test_protocol.py     # Protocol encoding/decoding
│   ├── test_probe_*_c.py    # Host tests of the active-probe envelope, worker and results
│   ├── test_subghz_*, test_tpms_decoders.* # Host tests of profiles, activity and decoders
│   ├── test_passive_logic.c # Host test: strobe detector, loop arithmetic, ESB frames
│   ├── test_passive_logic.py # Builds and runs it with the host C compiler
│   ├── test_subghz_identity.c/.py # Host test of the transmitter identity
│   └── test_golden_frames.c/.py # Sub-GHz frames byte for byte against the app's golden file
├── e2e/                     # End-to-end tests
│   ├── test_fap_communication.py # Real device communication
│   └── test_subghz_ble.py   # Sub-GHz and BLE scanners
├── fixtures/                # Sample data, recorded Sub-GHz pulses
├── flock_protocol.py        # Python implementation of the protocol
├── flipper_connection.py    # USB CDC connection handler
├── run_tests.py             # Test runner
├── test_dual_cdc.py         # Standalone USB CDC check
├── conftest.py              # Pytest configuration
├── pytest.ini               # Pytest settings
└── requirements.txt         # Python dependencies
```

See [tests/README.md](tests/README.md). CI (`.github/workflows/flipper-fap-ci.yml`) builds the
FAP with ufbt and runs the unit tests.

---

## Project Structure

```
flock_bridge/
├── flock_bridge.c              # Entry point, lifecycle
├── flock_bridge_app.h          # Core structures
├── application.fam             # FAP manifest
├── Makefile                    # Build automation
│
├── handlers/
│   ├── handlers.h              # Handler declarations
│   ├── msg_handler.c           # Protocol message routing
│   ├── detection_callbacks.c   # Scanner result handling
│   ├── settings.c              # Configuration persistence
│   ├── hw_arbiter.c/.h         # Hardware shared by probes and listeners
│   ├── passive/                # Passive listeners, one file per radio
│   └── probes/                 # Active probes by type
│       ├── probes.h            # Probe declarations
│       ├── runtime/            # Probe worker, v2 envelope
│       ├── subghz/replay.c
│       ├── subghz/subghz_tx.c
│       ├── ble/scan.c
│       ├── wifi/probe.c
│       ├── ir/strobe.c
│       ├── lf/probe.c
│       ├── lf/tire_schedule.c/.h
│       ├── zigbee/beacon.c
│       ├── nrf24/inject.c
│       ├── gpio/pulse.c
│       └── access/
│           ├── wiegand.c
│           ├── magspoof.c
│           └── ibutton.c
│
├── scanners/
│   ├── scanners.h              # Scanner master header
│   ├── scheduler/              # Detection scheduler
│   │   ├── detection_scheduler.c
│   │   ├── detection_scheduler.h
│   │   ├── sched_callbacks.c
│   │   ├── sched_internal.h
│   │   └── sched_thread.c
│   ├── subghz/                 # Sub-GHz scanner
│   │   ├── subghz_scanner.c
│   │   ├── subghz_scanner.h
│   │   ├── subghz_decoder.c
│   │   ├── subghz_identity.c/.h  # Transmitter identity hash
│   │   ├── subghz_profiles.c/.h  # Listener profiles
│   │   ├── subghz_activity.c/.h  # Activity windows
│   │   ├── subghz_activity_stats.c/.h
│   │   ├── protocols/            # Own decoders and radio presets
│   │   └── subghz_internal.h
│   ├── ble/                    # BLE scanner
│   │   ├── ble_scanner.c
│   │   ├── ble_scanner.h
│   │   ├── ble_scanner_internal.h
│   │   └── ble_tracker_detect.c
│   ├── wifi/                   # WiFi scanner (ESP32)
│   │   ├── wifi_scanner.c
│   │   ├── wifi_scanner.h
│   │   ├── wifi_scanner_internal.h
│   │   └── wifi_deauth_detect.c
│   ├── ir/                     # IR scanner
│   │   ├── ir_scanner.c
│   │   ├── ir_scanner.h
│   │   └── ir_strobe_detect.c/.h # Opticom strobe rates
│   └── nfc/                    # NFC scanner
│       ├── nfc_scanner.c
│       └── nfc_scanner.h
│
├── helpers/
│   ├── usb_cdc.c/.h            # USB serial communication
│   ├── bt_serial.c/.h          # Bluetooth serial
│   ├── wips_engine.c/.h        # WiFi IPS
│   ├── wips_detectors.c        # WIPS threat detectors
│   ├── wips_engine_internal.h
│   ├── external_radio.c/.h     # External module manager
│   ├── external_radio_protocol.c
│   ├── probe_wifi_policy.h     # When background WiFi scans may transmit
│   └── external_radio_internal.h
│
├── protocol/
│   ├── flock_protocol.h        # Protocol definitions
│   ├── proto_serialize.c       # Message encoding
│   ├── proto_parse.c           # Message decoding
│   ├── proto_parse_probes.c    # Probe payload parsing
│   └── proto_probe_envelope.c  # v2 probe envelope
│
├── scenes/
│   ├── scenes.h                # Scene declarations
│   └── scene_*.c               # Individual scene handlers
│
├── icons/
│   └── flock_bridge_10px.png   # App icon
│
└── tests/
    ├── unit/
    ├── e2e/
    ├── fixtures/
    ├── flock_protocol.py
    ├── flipper_connection.py
    ├── run_tests.py
    ├── conftest.py
    └── requirements.txt
```

---

## Contributing

1. Fork the repository
2. Create a feature branch: `git checkout -b feature/my-feature`
3. Make your changes
4. Run tests: `make test`
5. Commit: `git commit -m "Add my feature"`
6. Push: `git push origin feature/my-feature`
7. Open a Pull Request

### Code Style

- Use 4-space indentation
- Follow Flipper Zero SDK conventions
- Add comments for non-obvious logic
- Keep files under 400 lines for maintainability

---

## Legal Disclaimer

**This software is intended for authorized security research, penetration testing, and educational purposes only.**

- Only use on systems you own or have explicit written permission to test
- Respect all applicable laws and regulations
- Radio transmission may be regulated in your jurisdiction
- The authors are not responsible for misuse of this software

**Capabilities like RF replay, WiFi probing, and access control testing may be illegal without authorization. Use responsibly.**

---

## License

GNU General Public License, version 3 or later. See [LICENSE](../../LICENSE) and [NOTICE.md](../../NOTICE.md) at the repository root.

---

## Acknowledgments

- [Flipper Zero](https://flipperzero.one/) - The amazing hardware platform
- [ufbt](https://github.com/flipperdevices/flipperzero-ufbt) - Build toolchain
- The Flipper Zero community for SDK documentation and examples

---

**Flock Bridge** - Part of the Flock You Security Research Ecosystem
