# Active probes inventory

As of 2026-12-15. Baseline: `main` at `26241eb1`. The `chaos-oem` checkout (`9285b63a`) is 490 commits
behind `main` and lacks the WiFi presence check, the confirmation dialog, `ProbeDone` replies and most
firmware fixes. Read the code on `main`, not on `chaos-oem`.

## Summary

The catalog defines 32 probes: 18 passive, 10 Flipper active, 3 physical, and 1 phone-side active probe
(the WiFi presence check). The app can send **6** probes, all through Flock Bridge on a Flipper Zero. Of
those 6, **2** (Zigbee Knocker, BlueForce Handshake) are always or usually refused by the firmware,
because no shipped external radio supports them. **5** more have firmware handlers or frames but no app
UI to supply their input data. **2** (Optical Bridge, Wire Tap) exist only in the catalog. **None** of the
18 passive probes has its own implementation: the rows exist only in the catalog, and the UI does not let
you run them.

The safety chain is complete for what can be sent. It has four steps: authorization in the app, a confirm
dialog, arming on the Flipper for 5 minutes, and airtime caps in the firmware.

## Layers

```
ActiveProbesScreen ──tap──> ActiveProbesViewModel
  │  isProbeAllowed(): master toggle, global note + 24 h expiry, geofence (fails closed),
  │  per-probe consent list, category toggle
  │  → confirm dialog (consentWarning) → isProbeAllowed() again
  ▼
FlipperClient.send*() ── FlipperProtocol frame 0x0E–0x18 ──> USB CDC / BT serial
  ▼
Flock Bridge msg_handler.c → handlers/probes/<kind>/*.c
  │  flock_probe_check_armed(): armed from the Flipper UI only, auto-disarms after 5 min
  │  parameter and airtime limits (FLOCK_PROBE_MAX_AIRTIME_MS = 5000)
  ├─ Flipper hardware (125 kHz RFID, IR, GPIO, CC1101)
  └─ external radio (ESP32 / nRF24) over external_radio_protocol
  ▼
reply: ProbeDone (0x42, names the probe type) or Error (0xFF) → app waits up to 5000 + 4000 ms

WiFi presence check (separate path, no Flipper):
WiFi detection → ActiveConfirm UI → ActiveConfirmControlRepository (request)
  → ScanningService: ActiveConfirmController → ActiveConfirmGate.evaluate()
  → ActiveConfirmEngine → OEM monitor daemon ACTION (one public action frame) → result on the detection
```

## What works today

### Transmitting probes the app can send (Flipper)

| Probe | Msg | App sends | Firmware handler | Needs | State |
| --- | --- | --- | --- | --- | --- |
| Tire Kicker | `0x0E` LF | `sendTpmsWakeupSignal(maxLfDurationMs)` | `lf/probe.c`: 125 kHz carrier, 10–5000 ms | Flipper only | Works |
| Opticom Verifier | `0x0F` IR | `sendTrafficInfraTest(14 Hz, maxIrStrobeDurationMs)` | `ir/strobe.c`: async IR TX, refuses if IR busy | Flipper only | Works |
| Ghost Car | `0x13` GPIO | `sendInductiveLoopPulse(40 kHz, 500 ms)` | `gpio/pulse.c`: bit-banged GPIO | Flipper + external coil | Works; frequency and duration are hard-coded |
| Honey-Potter | `0x10` WiFi | `sendWifiHoneyPot("NETMOTION")` | `wifi/probe.c` → ESP32 `CMD_WIFI_PROBE` | ESP32 with Flock firmware | Works; SSID is hard-coded |
| BlueForce Handshake | `0x11` BLE | `sendBleActiveScan(true)` | `ble/scan.c` → ESP32 `CMD_BLE_SCAN_START` | ESP32 with BLE | Refused (`NOT_IMPLEMENTED`) without an external BLE radio; the internal radio cannot scan actively |
| Zigbee Knocker | `0x12` | `sendZigbeeBeacon(0)` | `zigbee/beacon.c` → `ExtRadioCmdZigbeeBeacon` | 802.15.4 radio | **Always refused**: no shipped ESP32 firmware sets `EXT_RADIO_CAP_ZIGBEE` |

### Phone-side probe

| Probe | Path | State |
| --- | --- | --- |
| WiFi Presence Check (`wifi_presence_check`) | Runs from a WiFi detection, never from the probe list. `ActiveConfirmGate` → `ActiveConfirmEngine` → monitor daemon `ACTION` | Implemented and unit tested. OEM images with the monitor daemon only (`OEM_FEATURE` WiFi monitor). On-air check that the chip sends the randomized station address is **not done yet** (`docs/WIFI_MONITOR_DAEMON.md`) |

### Safety and authorization

- App settings: a multi-process DataStore `active_probe_settings`. Everything is off by default. There is
  a master toggle plus 5 category toggles. The authorization note expires after 24 h; a timestamp more
  than 5 min in the future counts as expired. There is an optional geofence bounding box, which fails
  closed without a fix newer than 2 min.
- Safety limits in the UI: LF ≤ 5000 ms, IR strobe ≤ 5000 ms, replay count ≤ 10. All three match the
  firmware limits.
- A confirmation dialog with the probe's `consentWarning` appears before every transmitting probe.
  Authorization is checked again on "Send".
- Firmware arm gate: `probes_armed` is set only from the Flipper's settings scene and auto-disarms after
  5 min. Every transmitting handler checks it before parsing. `subghz/subghz_tx.c` is a helper and is
  covered by its callers.
- Replies: success requires a `ProbeDone` frame for that probe type. A missing reply is reported as "no
  confirmation", not as success. Arm-gate errors get a specific "arm it on the Flipper" message.

### Tests

| Test | Covers |
| --- | --- |
| `app/src/test/.../ui/screens/ActiveProbeResultTest.kt` | `probeReplyFor`, `probeOutcome`, `probeMessageType` |
| `app/src/test/.../ui/screens/FlipperUiLogicTest.kt` | Re-authorization after expiry, arm-gate error text |
| `app/src/test/.../scanner/flipper/FlipperProtocolBoundsTest.kt` | Probe frame bounds (SSID cut to 32 bytes, Wiegand 26-bit, not-armed detection) |
| `app/src/test/.../scanner/probes/ActiveConfirmGateTest.kt` | Every presence-check refusal reason |
| `app/src/test/.../service/ActiveConfirmEngineTest.kt`, `.../ui/screens/ActiveConfirmUiStateTest.kt` | Presence-check engine and UI state |
| `app/src/androidTest/.../FlipperSettingsScreenTest.kt` | Active Probes card and navigation |
| `flipper_app/flock_bridge/tests/e2e/test_fap_communication.py` | `test_lf_probe_implemented`, `test_wifi_probe_request` (on hardware) |

## What is missing

### Transmitting probes with firmware but no app path

The app's `sendProbe()` shows a toast and returns `false` for each of these. `FlipperClient` and
`FlipperProtocol` already build the frames. The missing piece is an input UI, or a source of captured
data, that feeds them.

| Probe | Client method (exists) | Firmware | Missing |
| --- | --- | --- | --- |
| Sleep Denial | `sendSubGhzReplay(freq, raw, repeats)` | `subghz/replay.c`: allowed bands, max airtime, ≤ 10 repeats | Picker for a captured Sub-GHz signal (`.sub` or capture store) |
| Replay Injector | `sendWiegandReplay(fc, cn, 26)` | `access/wiegand.c`: 26-bit only, PC0/PC1 | Facility code / card number input; 34/37-bit support in the firmware |
| MagSpoof | `sendMagSpoof(t1, t2)` | `access/magspoof.c`: PC3 coil | Track 1/2 input and validation UI |
| MouseJacker | `sendNrf24Inject(addr, keys)` | `nrf24/inject.c` → ESP32 nRF24 (`CAP_NRF24_INJECT`) | Target address from a promiscuous scan, keystroke payload input |
| Master Key | `sendIButtonEmulate(key)` | `access/ibutton.c`: **refuses with `NOT_IMPLEMENTED`** | Firmware: a real 1-Wire slave (reset → presence → ROM). Then an app input UI |

### Catalog-only transmitting probes

These have no client method, protocol message or firmware handler. A tap falls through to "Probe not implemented".

| Probe | Type | Catalog mechanism |
| --- | --- | --- |
| Optical Bridge | Active, IR | Read the IEC 62056 optical port on utility meters |
| Wire Tap | Physical, GPIO | Log Wiegand D0/D1 from a reader's wires (the receive side of Replay Injector) |

### Hard-coded parameters on the probes that work

- Honey-Potter always probes `NETMOTION`. `MDT_PROFILER` also lists `UNIT_WIFI`, but you cannot choose an SSID.
- Ghost Car is fixed at 40 kHz / 500 ms / 3 pulses. The catalog describes "resonant frequency" of the
  loop, which would come from Inductive Loop (passive, not built).
- Opticom Verifier always uses 14 Hz (high priority); the 10 Hz mode is not exposed.
- Zigbee Knocker always sends channel 0 (hop).

### Radio support gaps

- No 802.15.4 radio in either ESP32 sketch (`flock_esp32_common.h`: "(1 << 11) … not used by this
  firmware"). Zigbee Knocker cannot succeed until one exists (for example an ESP32-C6/H2 build), or the
  probe should be hidden.
- BlueForce Handshake requires an ESP32 BLE build. Nothing in the app tells you, before you send, that
  the connected radio lacks the capability.

### Passive probes: catalog only

The UI renders these 18 rows as not clickable (`isActive = probe.type != PASSIVE`), and `sendProbe()` has
no case for them. `FlipperClient.configureSubGhzScanner / configureIrScanner / configureNrf24Scanner`
exist but have **no callers**, and the firmware only logs `0x20–0x22`. Some related detection exists
elsewhere but is not linked to these catalog rows.

| Probe | Hardware | Related code elsewhere |
| --- | --- | --- |
| Blue Canary | BLE | Body-cam BLE name/OUI patterns in `BleNamePatterns.kt` (no "recording flag" parsing) |
| The Chirper (LoJack 173.075 MHz) | Sub-GHz | None |
| MDT Profiler | WiFi | `scanner/monitor/ProbeRequestMatcher.kt` matches probe requests (monitor mode/ESP32) |
| Opticom Listener | IR | None |
| P25 Roar | Sub-GHz | None (P25 only as SSID patterns) |
| TPMS Listener | Sub-GHz | `TpmsSensorsCard.kt` / Flipper sensor tab show TPMS |
| Power Grid Map (SCM/IDM) | Sub-GHz | None |
| Drone ID (ASTM F3411) | WiFi | Drone Remote ID profiles in `DetectionPatterns*.kt` |
| Inductive Loop | GPIO | None |
| LoRaWAN Map | Sub-GHz | None |
| Crane Operator | Sub-GHz | None |
| Pager Snoops (POCSAG) | Sub-GHz | None |
| ESL Audit | Sub-GHz | None |
| Thermal Map (Acurite/LaCrosse) | Sub-GHz | None |
| Vicinity Tracker (ISO 15693) | NFC | None |
| Blind Spotter | Sub-GHz | None |
| Promiscuous Scan | NRF24 | ESP32 `CMD_NRF24_SNIFF_*` exists; no app consumer |
| Mic Check | Sub-GHz | None |

### Settings and plumbing that do nothing

- `logActiveProbeUsage` (default `true`) only gates one `Log.w` line in logcat, in `ActiveProbesViewModel`
  and `ActiveConfirmController.logUse()`. **There is no persistent audit log of probe use.** A presence
  check also writes a result line onto the detection's matched patterns.
- `authorizationTokenHash` is written but never verified.
- `grantProbeConsent` / `revokeProbeConsent` have no callers, so `consentedProbes` stays empty. The
  per-probe checks in `isProbeAllowed()` and `ActiveConfirmGate` (`NO_PROBE_CONSENT`) only apply when
  the list is non-empty, so today the global note alone authorizes every probe in an enabled category.
- `ProbeCatalog.PASSIVE_PROBES`, `PHYSICAL_PROBES`, `PROBES_REQUIRING_CONSENT` and `BY_HARDWARE` are unused.
- No UI exists to set the geofence: `setAuthorizationContext(geofence = …)` keeps an existing geofence,
  but nothing creates one.
- The KDoc claims "all 35 probes from the specification"; the catalog has 32.

### Test gaps

- No unit test for `ActiveProbeSettingsRepository.isProbeAllowed()` covering geofence fail-closed,
  category off, master off, or clock slack.
- No firmware unit tests for the probe handlers. The e2e suite needs hardware and covers only LF and WiFi
  probe.
- No test asserts that every `ACTIVE` catalog entry has a `probeMessageType` or a deliberate "needs
  input" path, so a new catalog row would fall through to "not implemented".

## Per-probe gap audit

Each row lists only what is missing. The layers are: app UI and input, `FlipperClient`/`FlipperProtocol`,
Flock Bridge handler, external radio (ESP32), feedback to the app, and hardware feasibility. "Done" means
only `ProbeDone`: no probe returns what it caused (a reply, a decloaked SSID, a woken sensor) to the app.

Radio facts used below: the Flipper's CC1101 tunes roughly 300–348, 387–464 and 779–928 MHz, and decodes
OOK/FSK packets, not LoRa or analog audio. The Flipper IR receiver only sees 38 kHz-modulated IR. Its NFC
reads at centimetre range.

### Flipper probes the app sends today

| Probe | Missing |
| --- | --- |
| Tire Kicker | 1. `lf/probe.c` emits an unmodulated 125 kHz carrier (`furi_hal_rfid_tim_read_start`), not a sensor-specific LF wake pattern. Whether it wakes any sensor is unverified on hardware. 2. Nothing links the wake to the TPMS packets heard afterwards: no listen window, no correlation, and the result is only "done". 3. The Flipper's LF coil reaches only a few centimetres. |
| Opticom Verifier | 1. `ir/strobe.c` sends 38 kHz-modulated IR LED bursts at 14 Hz. Opticom detectors look for high-intensity optical strobes, so this mechanism probably cannot trigger one (unverified). 2. The 10 Hz low-priority mode is never sent (`emergencyPriority = true` is hard-coded). 3. There is no coded-ID emitter mode. |
| Ghost Car | 1. Frequency, duration and pulse count are fixed (40 kHz, 500 ms, whole duration). 2. The output is a 3.3 V logic square wave on PC3: an external driver and coil are required, and neither the app nor the docs describe them. 3. No resonant frequency is available to feed it, because Inductive Loop is not built. |
| Honey-Potter | 1. The SSID is fixed at `NETMOTION`; the catalog's other fleet SSID `UNIT_WIFI` and user SSIDs cannot be chosen. 2. The ESP32 monitor only captures probe requests and deauth/disassoc frames (subtypes 0x04, 0x0A, 0x0C), **not probe responses (0x05)**. The decloaked reply that this probe exists to get is never captured or reported. |
| BlueForce Handshake | 1. It needs ESP32 firmware with `CAP_BLE_SCAN`. The app does not check this before sending, so the firmware answers `NOT_IMPLEMENTED`. 2. Scan responses come back as ordinary `RESP_BLE_DEVICE` records with no flag ("the Flipper's record has no field to mark it"). The app cannot tell SCAN_RSP data from adverts, or attach the revealed model/unit ID to the body-cam detection. |
| Zigbee Knocker | 1. No ESP32 sketch has an 802.15.4 radio or sets `EXT_RADIO_CAP_ZIGBEE`, so it is **always refused**. 2. Nothing collects beacon responses or builds the mesh map the catalog describes. 3. The app sends only channel 0 (hop). |

### Probes with firmware but no app path

| Probe | Missing |
| --- | --- |
| Sleep Denial | 1. App: no capture source or picker; `sendProbe()` shows a toast and stops. 2. Frame limit: at most 256 bytes, which is 128 big-endian µs durations, so most real captures do not fit. 3. Firmware transmits only with the OOK 650 kHz preset, so FSK alarm sensors cannot be replayed. |
| Replay Injector | 1. App: no facility code / card number input. 2. Firmware supports 26-bit only (`require(bitLength == 26)`), not 34/37-bit. 3. It drives PC0/PC1 push-pull at 3.3 V, while Wiegand lines are usually 5 V open-collector: level shifting and wiring are undocumented. 4. Its capture source, Wire Tap, does not exist. |
| MagSpoof | 1. App: no Track 1/2 input. 2. Firmware toggles a single pin (PC3), so the coil gets one polarity. Real MagSpoof designs reverse the current through an H-bridge, so an external driver is required. Unverified on a reader. |
| MouseJacker | 1. App: no target address or keystroke input. 2. Target discovery is broken: nRF24 sniff packets reach the Flipper and are dropped (`sched_callbacks.c`: "no consumer … Logged, not forwarded"). 3. The channel is fixed at 5 instead of the target's channel. 4. Only unencrypted Logitech Unifying key frames are supported, with no modifiers. The ESP32 no longer claims `CAP_NRF24_MOUSEJACK`; the probe uses raw `NRF24_TX`. |
| Master Key | 1. Firmware: `ibutton.c` refuses with `NOT_IMPLEMENTED`. It needs a real 1-Wire slave (reset → presence → ROM on Read/Search ROM). 2. App: no key input. 3. No iButton read path in Flock Bridge to capture a key. |

### Probes that exist only in the catalog

| Probe | Missing |
| --- | --- |
| Optical Bridge | All layers: protocol message, client method, handler. IEC 62056-21 also needs raw (unmodulated) IR at 300 baud through an optical head, which the Flipper's 38 kHz IR path does not provide. |
| Wire Tap | All layers: GPIO input capture of D0/D1, a result message to the phone, an app view and storage. |

### Phone-side probe

| Probe | Missing |
| --- | --- |
| WiFi Presence Check | 1. On-air check that the frame carries the randomized station address (`WIFI_MONITOR_DAEMON.md`). 2. Works only on OEM images that ship the monitor daemon. |

### Passive probes

Missing from all 18: a link between the catalog row and a detector, and a way to enable it from the probe
screen (the rows cannot be clicked). Also: `configureSubGhzScanner`, `configureIrScanner` and
`configureNrf24Scanner` have no callers, and Flock Bridge only logs `0x20–0x22`.

| Probe | Exists elsewhere | Missing beyond the above |
| --- | --- | --- |
| Drone ID | Yes: phone BLE/WiFi Remote ID (`service/RemoteIdScanHooks.kt`, `ui/screens/drones/`) | Only the catalog link |
| TPMS Listener | Yes: Flipper TPMS decode → `TpmsSensorsCard.kt` (pressure in kPa) | The catalog's ">40 PSI = interceptor/armored" classification |
| MDT Profiler | Partly: `scanner/monitor/ProbeRequestMatcher.kt` (monitor mode / ESP32) | Fleet SSID signatures: `NETMOTION` / `UNIT_WIFI` appear only in the probe code, in no pattern table |
| Blue Canary | Partly: body-cam BLE name/OUI patterns, Axon Signal rate spike | Parsing of a "recording" flag in manufacturer data |
| Promiscuous Scan | Partly: ESP32 `CMD_NRF24_SNIFF_*` | A wire message Flipper → phone (packets are dropped), analysis, and a view |
| Blind Spotter | Partly: Sub-GHz decode of alarm sensors via the stock protocol registry | The walk-test workflow: a dead-zone map from where triggers were or were not heard |
| Pager Snoops | No | A POCSAG decoder (Flock Bridge or app) and a view |
| Power Grid Map | No | An ERT SCM/IDM decoder (900 MHz is in range) |
| Thermal Map | No | Acurite/LaCrosse decoders: the scanner loads `subghz_protocol_registry`, not the weather-station protocols |
| Crane Operator | No | Decoders for proprietary industrial-remote protocols; feasibility is unknown |
| ESL Audit | No | A decoder; many ESL systems use IR or 2.4 GHz, so feasibility is unknown |
| P25 Roar | No | 700 MHz is outside the CC1101 range. On 800 MHz, the CC1101 cannot decode P25 C4FM, so only energy detection is possible |
| The Chirper | No | **Not feasible on the Flipper**: 173.075 MHz is outside the CC1101 range |
| LoRaWAN Map | No | **Not feasible on the Flipper**: the CC1101 cannot demodulate LoRa (needs an SX127x/SX126x radio) |
| Mic Check | No | **Not feasible on the Flipper**: no wideband FM audio demodulation |
| Opticom Listener | No | **Not feasible as described**: the IR receiver needs 38 kHz modulation. Needs a photodiode front end |
| Vicinity Tracker | No | **Not feasible as described**: Flipper NFC reads ISO 15693 at centimetres, not >1 m |
| Inductive Loop | No | External coil and analog front end, and firmware to measure resonance |

## Where the code lives

Paths are on `main`. App paths are relative to `app/src/main/java/com/flockyou/`.

| Area | File | Role |
| --- | --- | --- |
| Catalog | `scanner/probes/ProbeConfig.kt` | `ProbeCategory`, `ProbeType`, `ProbeHardware`, `ProbeDefinition`, `ProbeCatalog` (32 entries) |
| Settings / gate | `scanner/probes/ActiveProbeSettings.kt` | DataStore, `isProbeAllowed()`, authorization, safety limits |
| UI | `ui/screens/ActiveProbesScreen.kt` (918) | Master toggle, category sections, probe rows, safety limits, auth + confirm dialogs |
| VM | `ui/screens/ActiveProbesViewModel.kt` (416) | Gate → confirm → `sendProbe()` → `ProbeDone`/Error wait |
| Nav | `ui/navigation/` route `active_probes`; entry card in the Flipper tab and Flipper settings | |
| Client | `scanner/flipper/FlipperClient.kt` | `sendTpmsWakeupSignal` … `sendNrf24Inject`, `configure*Scanner` |
| Protocol | `scanner/flipper/FlipperProtocol.kt` | `MSG_*` 0x0E–0x18, 0x20–0x22, `MSG_PROBE_DONE` 0x42, `MAX_PROBE_AIRTIME_MS` |
| Presence check | `scanner/probes/ActiveConfirmGate.kt`, `ActiveConfirmControl.kt`; `service/ActiveConfirmController.kt`, `ActiveConfirmEngine.kt`; `ui/components/ActiveConfirm.kt`; `ui/screens/ActiveConfirmViewModel.kt` | Gate, request store, service execution, UI |
| Probe-request matching | `scanner/monitor/ProbeRequestMatcher.kt` | Passive MDT-style matching (monitor mode) |
| Firmware dispatch | `flipper_app/flock_bridge/handlers/msg_handler.c` | Routes 0x0E–0x18 to handlers without `app->mutex` |
| Firmware arm gate | `flipper_app/flock_bridge/flock_bridge.c`, `flock_bridge_app.h`, `scenes/scene_settings.c`, `handlers/settings.c` | `probes_armed`, 5 min auto-disarm, arm UI |
| Firmware probes | `flipper_app/flock_bridge/handlers/probes/{lf,ir,wifi,ble,zigbee,gpio,subghz,access,nrf24}/*.c`, `probes.h` | One handler per probe type, `send_ok` / `send_error`, external-radio helper |
| Firmware parse | `flipper_app/flock_bridge/protocol/proto_parse_probes.c`, `flock_protocol.h` | Payload parsing and limits |
| ESP32 | `flipper_app/esp32_firmware/flock_multiboard.ino`, `flock_wifi_scanner.ino`, `flock_wifi_monitor.h`, `flock_ble_scan.h`, `flock_esp32_common.h` | `CMD_WIFI_PROBE`, BLE active window, nRF24 TX/mousejack; no Zigbee |
| Docs | `docs/CAPABILITY_GAPS.md`, `docs/WIFI_MONITOR_DAEMON.md` | User-facing capability table, presence-check daemon contract |

## Suggested next steps

1. Hide or grey out Zigbee Knocker, and BlueForce Handshake when the radio lacks the capability. Use the
   capability bits the Flipper already reports in its status.
2. Turn `logActiveProbeUsage` into a persistent local audit log (probe, time, location, result) in the
   encrypted DB, instead of a logcat line.
3. Add input sheets for Replay Injector and MagSpoof (small, typed inputs), then Sleep Denial (needs a
   capture source).
4. Make the Honey-Potter SSID and the Ghost Car frequency configurable.
5. Decide whether the passive catalog rows stay. Either link each one to its real detector, or remove the
   rows that have no plan.
6. Add `isProbeAllowed()` unit tests and a catalog-completeness test.
7. Close the feedback gaps so the probes that work return what they caused: capture probe responses
   (subtype 0x05) on the ESP32 for Honey-Potter, mark scan-response records for BlueForce Handshake, and
   forward nRF24 sniff packets (Promiscuous Scan, and MouseJacker targets).
8. Remove or relabel the 5 passive probes that the Flipper's radios cannot do (The Chirper, LoRaWAN
   Map, Mic Check, Opticom Listener, Vicinity Tracker).
