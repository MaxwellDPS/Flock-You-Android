# Probe inventory

As of 2026-12-15, branch `feat/passive-probes` after merging `main` (active-probe envelope, PR #154).
This file replaces the inventory that shipped with PR #154, which still described `main` before that PR.
It covers both the transmitting probes and the 18 passive (listen-only) probes.

App paths are relative to `app/src/main/java/com/flockyou/`, firmware paths to `flipper_app/flock_bridge/`.

**Nothing in this branch has been tried on hardware or on air.** "Host vectors" below means the decoder or
logic is compiled on the host and fed recorded or constructed pulse trains. "Compiled only" means the
target build (`ufbt`, `arduino-cli`) passes and nothing more is known.

## Summary

The catalog (`scanner/probes/ProbeConfig.kt`) has 32 probes: 18 passive, 10 Flipper active, 3 physical and
1 phone-side active probe (the WiFi presence check). Its KDoc still says 35.

| Group | Count | State |
| --- | ---: | --- |
| Transmitting probes the app can send | 6 | 4 work in principle; BlueForce Handshake needs an ESP32 BLE build; Zigbee Knocker is always refused (no 802.15.4 radio) |
| Transmitting probes with firmware but no input UI | 5 | Not runnable from the app. Master Key is also refused by the firmware |
| Catalog-only transmitting probes | 2 | Optical Bridge, Wire Tap |
| Phone-side probe | 1 | WiFi Presence Check, OEM images with the monitor daemon only |
| Passive probes | 18 | 17 can be started from the probe screen, 1 (The Chirper) is unavailable and says why. See the table below for what each one can really hear |

## Layers

```
ActiveProbesScreen
  ├─ transmitting row ──> ActiveProbesViewModel.requestProbeExecution()
  │     row enabled = category toggle && probeRowAvailability()      (ActiveProbeAvailability.kt)
  │     ActiveProbeAuthorization.evaluate(): master, category, note + timestamp, hash, expiry,
  │       consent list, geofence → confirm dialog → the same check again
  │     executeProbe(): planProbeSend() registers the run with FlipperProbeOperationTracker.
  │       Not registered → nothing is sent. Envelope when the status tail offers it, else legacy frame
  └─ passive row ──> PassiveProbeSheet / PassiveProbesViewModel ──> PassiveProbeEngine
        no authorization (nothing transmits); respects the category toggle
        sends a config (0x20–0x22, 0x26, 0x27), waits for PassiveStatus (0x46),
        routes Flipper messages to the probe's analyzer, keeps 200 hits per probe in memory
  ▼
USB CDC / BT serial ──> msg_handler.c (RX thread, dispatch_mutex)
  ├─ 0x0E–0x18, 0x23–0x25 → probe_runtime_receive() → ProbeWorker thread → handlers/probes/<kind>/*.c
  │     arm gate (Flipper UI only, 5 min), parameter and airtime caps, cancel / 9 s deadline
  └─ 0x20–0x22, 0x26, 0x27 → handlers/passive/passive.c → one PassiveStatus per config
  hardware arbiter (handlers/hw_arbiter.c): a probe and the listener on the same resource never run together
  ▼
replies: ProbeDone 0x42 / Error 0xFF (legacy), ProbeResult 0x43 (envelope), PassiveStatus 0x46,
         results 0x01–0x0D, LoopMeasurement 0x45, SubGhzActivity 0x47, Nrf24Device 0x48
```

## Message ids

| Id | Message | Direction |
| --- | --- | --- |
| `0x0E`–`0x18` | Transmitting probe commands (legacy frames, also the envelope's inner types) | App → Flipper |
| `0x20` / `0x21` / `0x22` | SubGhzConfig / IrConfig / Nrf24Config (passive listeners) | App → Flipper |
| `0x23` / `0x24` / `0x25` | PROBE_REQUEST / PROBE_CHUNK / PROBE_CANCEL (envelope, PR #154) | App → Flipper |
| `0x26` / `0x27` | GpioLoopMeasure / NfcVConfig (passive listeners) | App → Flipper |
| `0x42` | ProbeDone | Flipper → App |
| `0x43` / `0x44` | PROBE_RESULT / PROBE_OBSERVATION (envelope, PR #154) | Flipper → App |
| `0x45` / `0x46` | LoopMeasurement / PassiveStatus | Flipper → App |
| `0x47` / `0x48` | SubGhzActivity / Nrf24Device | Flipper → App |

`0x23`–`0x25` and `0x43`–`0x44` belong to the probe envelope. The passive messages that first used
`0x23`, `0x24`, `0x43` and `0x44` on this branch were renumbered to `0x26`, `0x27`, `0x47` and `0x48`
before the merge. The ESP32 UART link has its own id space and was not changed. Byte layouts:
`docs/ACTIVE_PROBES_PROTOCOL.md` (envelope, status tail) and `flipper_app/flock_bridge/README.md` (passive).

PassiveStatus codes: 0 listening, 1 stopped, 2 frequency not supported, 3 hardware missing, 4 busy,
5 not implemented, 6 invalid request. External-radio capability bit 13 is `NRF24_PROMISC`.

## Passive probes

Started and stopped from the probe's sheet. The sheet shows the state the firmware confirmed, the
limitation text from the probe's spec, and the hits. A missing PassiveStatus is shown as "no
confirmation". Only one Sub-GHz profile runs at a time. The three phone-backed probes start nothing: they
list detections the phone's scanner already made and show "Scanner off" when that scanner is off.

State: **decode** = frames are decoded in principle; **activity** = signal energy only, nothing is decoded;
**experimental** = the decoder or radio preset was built from a public reference and has never met a real
signal.

| Probe | Backend | What it does | State | Verified by |
| --- | --- | --- | --- | --- |
| TPMS Listener | Sub-GHz, 315 / 433.92 MHz | Ford and Toyota (PMV-C210) sensors only; marks readings above 40 PSI | Decode, experimental. The 2-FSK preset is computed, never used on air; whether the CC1101 passes 52 µs chips is unknown | Host vectors (frames built from the rtl_433 layouts, not recordings), analyzer unit tests |
| Thermal Map | Sub-GHz, 433.92 MHz | Acurite 592TXR, Acurite 606TX, LaCrosse TX141TH-Bv2 | Decode, experimental | Host vectors, unit tests |
| Pager Snoops | Sub-GHz, 439.9875 MHz unless set | POCSAG 512 / 1200 / 2400. 929–932 MHz and VHF are out of range | Decode, experimental | Host vectors, unit tests |
| Power Grid Map | Sub-GHz, 912.6 MHz | ERT SCM on one channel; meters hop, so most frames are missed. No IDM | Decode, experimental | Host vectors, unit tests |
| Blind Spotter | Sub-GHz, 315 / 319.5 / 345 / 433.92 MHz | Counts transmissions per sensor: Honeywell 5800 (own decoder) and the SDK's fixed-code protocols | Decode. SDK protocols work in principle; Honeywell 5800 experimental | Host vectors (Honeywell), unit tests |
| P25 Roar | Sub-GHz, 851–869 MHz | Carrier that stays up. No P25 decode; 764–776 MHz out of range | Activity only | Activity detector host test, unit tests |
| LoRaWAN Map | Sub-GHz, US915 / EU868 uplink channels | Burst energy. No LoRa demodulation, no SNR, no gateway identity | Activity only | Same |
| Crane Operator | Sub-GHz, 433 / 868 / 915 MHz | Regularly repeating bursts | Activity only | Same |
| ESL Audit | Sub-GHz, 433 / 868 MHz | Burst times. Most shelf labels use 2.4 GHz or IR | Activity only | Same |
| Mic Check | Sub-GHz, 902–928 MHz | Carrier that stays up. No audio; 470–698 MHz out of range | Activity only | Same |
| The Chirper | none | 173.075 MHz is outside every CC1101 band | **Unavailable**; the firmware refuses the config (status 2) | Unit tests |
| Opticom Listener | Flipper IR | Strobe rate within 1 Hz of 10 or 14 Hz. The receiver is tuned to 38 kHz, so sensitivity is reduced | Works in principle, experimental | Host test of the rate logic, unit tests |
| Vicinity Tracker | Flipper NFC | ISO 15693 UIDs at centimetres, not metres. The NFC field is on while it polls | Works in principle | Unit tests; firmware compiled only |
| Inductive Loop | Flipper GPIO (PC0) + external coil and comparator | Frequency on the pin, 20–150 kHz. Input only | Works in principle; needs hardware nobody has built | Host test of the measurement logic, unit tests |
| Promiscuous Scan | ESP32 + nRF24 | Devices heard, channels, type where the board reports it | Experimental; needs an ESP32 build with capability bit 13 | Host test of the ESB frame logic, unit tests; ESP32 compiled only |
| Blue Canary | Phone detections | Body-camera BLE detections. No "recording" flag: no verified layout exists | Works where the phone scanner detects them | Unit tests |
| MDT Profiler | Phone detections | Probe-request matches. Needs monitor-mode capture or an ESP32 sniffer | Works only with that capture | Unit tests |
| Drone ID | Phone detections | Remote ID broadcasts the phone received | Works where the phone scanner detects them | Unit tests |

Own Sub-GHz decoders live in `scanners/subghz/protocols/` and are loaded next to the SDK registry
(the SDK has no TPMS, weather, pager or meter decoder). Their sources are cited in each file.

## Transmitting probes

### The app can send

| Probe | Inner type | Firmware handler | Needs | State |
| --- | --- | --- | --- | --- |
| Tire Kicker | `0x0E` | `handlers/probes/lf/probe.c`: 125 kHz carrier, 100–5000 ms | Flipper | Works. Unmodulated carrier; whether it wakes any sensor is unverified |
| Opticom Verifier | `0x0F` | `ir/strobe.c`: 38 kHz-modulated bursts at 14 Hz | Flipper | Works as built; probably cannot trigger a real detector (unverified) |
| Ghost Car | `0x13` | `gpio/pulse.c`: square wave on PC3 | Flipper + coil driver | Works. 40 kHz / 500 ms hard-coded |
| Honey-Potter | `0x10` | `wifi/probe.c` → ESP32 | ESP32 | Works with an ESP32. SSID `NETMOTION` hard-coded; the reply is not captured |
| BlueForce Handshake | `0x11` | `ble/scan.c` → ESP32 | ESP32 with BLE | Refused without the BLE capability |
| Zigbee Knocker | `0x12` | `zigbee/beacon.c` | 802.15.4 radio | **Always refused**: no shipped radio sets capability bit 11 |

### Not runnable

| Probe | Why |
| --- | --- |
| Sleep Denial, Replay Injector, MagSpoof, MouseJacker | Firmware handlers exist; the app has no input UI. MouseJacker targets could now come from Promiscuous Scan (the address is shown in register order too), but nothing connects the two |
| Master Key | Firmware refuses with `NOT_IMPLEMENTED`; no input UI |
| Optical Bridge, Wire Tap | Catalog only |
| WiFi Presence Check | Runs from a WiFi detection, never from the list. On-air check of the randomized address is still open |

## Probes and listeners on the same hardware

Probes run on the `ProbeWorker` thread, listener configs on the transport RX thread. Four resources are
shared, and `handlers/hw_arbiter.c` (pure C, host-tested) keeps the two sides apart:

| Resource | Listener | Probe |
| --- | --- | --- |
| PC0 | Inductive Loop | Replay Injector (Wiegand) |
| nRF24 | Promiscuous Scan | MouseJacker |
| IR | Opticom Listener | Opticom Verifier |
| Sub-GHz | any listener profile | Sleep Denial (replay TX) |

- A probe is refused with `BUSY` ("… stop it first") while its listener is on or changing.
- A listener config is answered `busy` (4) while a probe that owns the resource runs.
- Stopping all listeners (link loss, app exit) waits for a running probe: the link-loss handler retries
  after 50 ms; teardown joins the probe worker first, then stops the listeners, then frees the scanners.
- Lock order is in `handlers/hw_arbiter.h`.
- Not covered: the external ESP32 board is shared between the nRF24 sniff and the WiFi / BLE / Zigbee
  probes. That is left to the board.

## Safety chain for transmitting probes

App: master and category toggles, authorization note with 24 h expiry, hash, per-probe consent, geofence,
confirm dialog, then the same check again. Firmware: arm switch (Flipper UI only, 5 minutes, dropped on
link loss), parameter and airtime caps (5000 ms), duty cooldown, 9 s deadline, one running plus one queued
operation. The arm on the Flipper is the only gate the phone cannot pass by itself.

Passive listeners need none of this: they do not key a transmitter. The exception is Vicinity Tracker,
whose NFC field is on while it polls (as the stock NFC scanner already does).

## Fixed on this branch (found in PR #154)

| Finding | Fix |
| --- | --- |
| A positive reply on a disarmed Flipper became "cancelled", also for a command allowed without the arm (BLE back to passive, `0x11` with `active_mode = 0`); on the legacy path an Error with code 0 | The arm cancels only an operation whose handler passed the arm gate. Decision in `handlers/probes/runtime/probe_terminal.h`, host test `tests/unit/test_probe_terminal_c.py`. A legacy Error for a cancelled run now carries `BUSY` and a text |
| When the operation tracker refused to register a run, the frame was sent anyway and the UI said "no confirmation" | `planProbeSend()`: not registered → nothing is written, the user is told nothing was transmitted. `ActiveProbeSendPlanTest` |
| With no ESP32 attached the three radio probes looked runnable | `probeAvailability()` uses the Flipper's `wifiBoardConnected` flag alone. `ActiveProbeAvailabilityTest` |
| Passive rows were greyed with an error-colored line | Rows open the listener sheet; state comes from the passive engine |
| Message id collision between the two branches | Renumbered, see "Message ids" |

## Open

From PR #154, not changed here:

- **Observations (`0x44`) are never produced.** The firmware has the serializer and no caller; the app
  always shows 0 observations. Honey-Potter's reply, scan-response marking and Sub-GHz decoder text are
  not returned.
- **Authorization hash and consent fail open.** A blank hash passes. An empty consent list allows every
  probe in an enabled category until the list is configured once. No fence is the default.
- **Dead code.** The eleven `FlipperClient.send*` probe methods have no callers; `probeReplyFor()` is
  called only by its test.
- **No tests for `probe_runtime.c`** (reassembly, queue, cancel, deadlines, source routing) beyond the
  terminal-result decision, and none for the ViewModel's writer, cancel and wait paths.
- No durable audit log: `logActiveProbeUsage` still gates one logcat line.
- Hard-coded parameters (SSID, 14 Hz, 40 kHz / 500 ms, channel 0). MagSpoof bit timing with the new mutex
  is not measured. Geofence editor: −180 / 180 collapses to one meridian.
- `arm_remaining_ms` is parsed and shown nowhere; the "disarmed" note can lag by up to 30 s.

From the passive probes:

- Nothing has been heard on air. Every "experimental" row above needs a real signal before it can be
  called working, most of all the TPMS preset and the ERT SCM timing.
- Ford TPMS: the temperature line is tested with constructed frames only; the checksum is 8 bits, so
  noise can pass.
- Outside a listener profile, more SDK protocol names now count as remotes, so their decoded text is not
  forwarded.
- Hits are kept in memory only (200 per probe) and are gone when the app closes. By design for pager
  messages; no export for the rest.
- Memory on the Flipper is not measured. The probe worker (6144-byte stack) always exists; the loop
  listener adds a 2048-byte thread while it is on; a Sub-GHz profile adds its decoder instances. Needs a
  heap reading on hardware with a profile and a probe active.

## Tests

| Test | Covers |
| --- | --- |
| `tests/unit/test_subghz_decoders.{c,py}`, `test_tpms_decoders.{c,py}` | Own decoders against pulse fixtures in `tests/fixtures/subghz/` |
| `tests/unit/test_subghz_profiles.py`, `test_subghz_activity.py` | Profile table and band limits; activity detector |
| `tests/unit/test_passive_logic.{c,py}` | IR strobe rate, loop measurement, nRF24 ESB frames, hardware arbiter |
| `tests/unit/test_probe_envelope_c.py`, `test_probe_terminal_c.py`, `test_wifi_policy_c.py` | Envelope and status tail, terminal result, WiFi policy |
| `tests/unit/test_protocol.py` | Python mirror of every message (needs `hypothesis`) |
| `app/src/test/.../scanner/probes/passive/**` | Engine, registry (one spec per passive catalog id), phone mapping, every analyzer, firmware text formats |
| `app/src/test/.../scanner/flipper/FlipperPassiveProtocolTest.kt`, `FlipperProbeProtocolTest.kt`, `FlipperProbeOperationTrackerTest.kt` | Wire formats and correlation |
| `app/src/test/.../ui/screens/ActiveProbe*Test.kt` | Availability, row model, send plan, results, passive sheet |
| `tests/e2e/` | Needs hardware; not run |

## Where the code lives

| Area | File | Role |
| --- | --- | --- |
| Catalog | `scanner/probes/ProbeConfig.kt` | 32 entries |
| Authorization | `scanner/probes/ActiveProbeAuthorization.kt`, `ActiveProbeSettings.kt`, `ActiveConfirmGate.kt` | One decision for both gates |
| Passive framework | `scanner/probes/passive/PassiveProbeEngine.kt`, `PassiveProbeModels.kt`, `PassiveProbeRegistry.kt`, `PassiveProbeLink.kt` | Start/stop, states, hits |
| Passive specs | `scanner/probes/passive/SubGhzPassiveProbes.kt`, `OtherPassiveProbes.kt` | Backend and limitation text per probe |
| Analyzers | `scanner/probes/passive/analyzers/*.kt` | One per probe, pure |
| Phone-backed probes | `scanner/probes/passive/PhoneDetectionHitSource.kt`, `PhoneDetectionMapping.kt` | Detections → hits |
| Wire | `scanner/flipper/FlipperProtocol.kt`, `FlipperPassiveModels.kt`, `FlipperProbeProtocol.kt`, `FlipperProbeOperationTracker.kt` | Frames, parsers, correlation |
| UI | `ui/screens/ActiveProbesScreen.kt`, `ActiveProbesViewModel.kt`, `ActiveProbeAvailability.kt`, `ActiveProbePolicyCards.kt`, `PassiveProbeSheet.kt`, `PassiveProbesViewModel.kt` | Rows, execution, consent and fence, listener sheet |
| Firmware dispatch | `handlers/msg_handler.c`, `handlers/hw_arbiter.{c,h}` | Routing, probe/listener exclusion |
| Firmware probes | `handlers/probes/**`, `handlers/probes/runtime/probe_runtime.c`, `probe_terminal.h` | Handlers, worker, terminal result |
| Firmware listeners | `handlers/passive/passive.c`, `passive_{subghz,ir,nrf24,gpio,nfc}.c`, `loop_measure.c` | Config handling, one PassiveStatus each |
| Sub-GHz profiles | `scanners/subghz/subghz_profiles.c`, `subghz_activity.c` | Frequency lists, presets, activity detector |
| Sub-GHz decoders | `scanners/subghz/protocols/*` | POCSAG, ERT SCM, Acurite, LaCrosse, Honeywell 5800, TPMS Ford / Toyota |
| ESP32 | `flipper_app/esp32_firmware/flock_nrf24_promisc.h`, `flock_nrf24_esb.h`, `flock_multiboard.ino` | Promiscuous nRF24 scan |
| Docs | `docs/ACTIVE_PROBES_PROTOCOL.md`, `ACTIVE_PROBES_HARDWARE.md`, `ACTIVE_PROBES_PR1.md`, `flipper_app/flock_bridge/README.md` | Envelope, hardware, passive messages |
