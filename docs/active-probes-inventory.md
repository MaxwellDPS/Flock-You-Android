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
