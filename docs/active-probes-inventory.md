# Probe inventory

As of 2026-12-16, branch `feat/active-probes-pr2`, rebasing commit `66a483bd` onto `main` at `431f7b1d`.
The baseline is current `main`: the active-probe envelope from PR #154 plus the implemented passive
listeners. PR1 adds the completed authorization/hash/consent/geofence UI and policy behavior. PR2 adds
run persistence, history/export/privacy lifecycle, typed Tire Kicker inputs, and correlated TPMS evidence.
This file covers both the transmitting probes and the 18 passive (listen-only) probes; statements about
an earlier inventory are labelled as baseline history rather than current behavior. PR2 has since been
merged; "this branch" below is that branch.

App paths are relative to `app/src/main/java/com/flockyou/`, firmware paths to `flipper_app/flock_bridge/`.

**Nothing in this branch has been tried on hardware or on air.** "Host vectors" below means the decoder or
logic is compiled on the host and fed recorded or constructed pulse trains. "Compiled only" means the
target build (`ufbt`, `arduino-cli`) passes and nothing more is known.

## Summary

The catalog (`scanner/probes/ProbeConfig.kt`) has 32 probes: 18 passive, 10 Flipper active, 3 physical and
1 phone-side active probe (the WiFi presence check).

| Group | Count | State |
| --- | ---: | --- |
| Transmitting probes the app can send | 6 | 4 work in principle; BlueForce Handshake needs an ESP32 BLE build; Zigbee Knocker is shown as unavailable (no 802.15.4 radio) |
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
  │     typed inputs → executeProbeThroughCoordinator() → ProbeRunCoordinator / FlipperProbeExecutor
  │       PR2 creates the durable or session PENDING run before the first write; required audit
  │       failure → nothing is sent. Tracker registration failure → nothing is sent.
  │       Envelope when the status tail offers it, else legacy frame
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
replies: ProbeDone 0x42 / Error 0xFF (legacy), ProbeResult 0x43 / ProbeObservation 0x44 (envelope),
         PassiveStatus 0x46, results 0x01–0x0D, SubGhzDecoded 0x41, LoopMeasurement 0x45,
         SubGhzActivity 0x47, Nrf24Device 0x48
```

## Message ids

| Id | Message | Direction |
| --- | --- | --- |
| `0x0E`–`0x18` | Transmitting probe commands (legacy frames, also the envelope's inner types) | App → Flipper |
| `0x20` / `0x21` / `0x22` | SubGhzConfig / IrConfig / Nrf24Config (passive listeners) | App → Flipper |
| `0x23` / `0x24` / `0x25` | PROBE_REQUEST / PROBE_CHUNK / PROBE_CANCEL (envelope, PR #154) | App → Flipper |
| `0x26` / `0x27` | GpioLoopMeasure / NfcVConfig (passive listeners) | App → Flipper |
| `0x40` / `0x41` | SubGhzScanStatus / SubGhzDecoded (existing scanner messages; `0x41` also supplies weak legacy/schema-1 Tire evidence) | Flipper → App |
| `0x42` / `0xFF` | ProbeDone / Error (legacy) | Flipper → App |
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
**experimental** = the decoder or radio preset was built from a public reference and has never
received a real signal on a Flipper.

| Probe | Backend | What it does | State | Verified by |
| --- | --- | --- | --- | --- |
| TPMS Listener | Sub-GHz, 315 / 433.92 MHz | Ford and Toyota (PMV-C210) sensors only; marks readings above 40 PSI | Decode, experimental. The 2-FSK preset is computed, never used on air; whether the CC1101 passes 52 µs chips is unknown | Host vectors (pulse timings from rtl_433 recordings, plus constructed frames), analyzer unit tests |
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
| Honey-Potter | `0x10` | `wifi/probe.c` → ESP32 | ESP32 | Works with an ESP32. SSID `NETMOTION` hard-coded; the reply is not captured, and the catalog text says so |
| BlueForce Handshake | `0x11` | `ble/scan.c` → ESP32 | ESP32 with BLE | Refused without the BLE capability |
| Zigbee Knocker | `0x12` | `zigbee/beacon.c` | 802.15.4 radio | **Unavailable** in the app unless a board reports capability bit 11; no shipped radio does, and the firmware refuses it |

### Not runnable

| Probe | Why |
| --- | --- |
| Sleep Denial, Replay Injector, MagSpoof, MouseJacker | Firmware handlers exist; the app has no input UI. MouseJacker targets could now come from Promiscuous Scan (the address is shown in register order too), but nothing connects the two |
| Master Key | Firmware refuses with `NOT_IMPLEMENTED`; no input UI. The app shows it as unavailable with that reason |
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

App: master and category toggles, authorization note with 24 h expiry and verified SHA-256 integrity hash,
per-probe consent controls, authorized-area editor with map/coordinate fallback, confirm dialog, then the
same check again. PR2 creates the durable or session run before transmission. Firmware: arm switch
(Flipper UI only, 5 minutes, dropped on link loss), parameter and airtime caps (5000 ms), duty cooldown,
9 s deadline, one running plus one queued operation. The arm on the Flipper is the only gate the phone
cannot pass by itself.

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

Remaining gaps after PR1 and PR2:

- **Observation production is still limited outside Tire Kicker.** PR2 schema-2 LF runs emit
  `RF_OUTPUT_EVENT`, `TPMS_LISTEN_WINDOW`, and decoder observations (`0x44`); old/schema-1 peers use
  weaker app-bounded `0x41` time-window evidence. Honey-Potter's reply, BlueForce scan-response marking,
  and the other probes' target effects still have no complete correlated producer path. Completion and
  operation tagging do not prove physical causality.
- The eleven convenience `FlipperClient.send*` methods remain separate from PR2's typed/raw-frame
  executor path. Input-starved probes still need real app inputs as detailed below.
- PR2 adds `probe_runtime.c`, writer/coordinator, schedule, repository, and export tests, but target
  hardware and physical effects remain unverified. The Android migration/DAO/navigation instrumented
  suites were compiled, not executed; see `docs/ACTIVE_PROBES_PR2.md` for the exact readiness ledger.
- The non-Tire runnable defaults remain SSID `NETMOTION`, 14 Hz, 40 kHz / 500 ms, and Zigbee channel 0.
  MagSpoof bit timing with the worker mutex is not measured.
- `arm_remaining_ms` is captured in PR2's environment record, but the last-reported lease is not a live
  countdown and can be stale. A missing status/tail remains unknown, not proof of a missing capability.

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
| `tests/unit/test_probe_envelope_c.py`, `test_probe_runtime_c.py`, `test_tire_schedule_c.py`, `test_probe_terminal_c.py`, `test_wifi_policy_c.py` | Envelope, worker, Tire schedule, terminal result, WiFi policy |
| `tests/unit/test_protocol.py` | Python mirror of old, passive, envelope, and PR2 observation messages (needs `hypothesis`) |
| `app/src/test/.../scanner/probes/passive/**` | Engine, registry (one spec per passive catalog id), phone mapping, every analyzer, firmware text formats |
| `app/src/test/.../scanner/flipper/FlipperPassiveProtocolTest.kt`, `FlipperProbeProtocolTest.kt`, `FlipperProbeOperationTrackerTest.kt`, `FlipperProtocolBoundsTest.kt` | Passive/probe wire formats, schema 1/2, bounds, and correlation |
| `app/src/test/.../ui/screens/ActiveProbe*Test.kt`, `TireKickerInputUiTest.kt`, `FlipperUiLogicTest.kt` | Availability, row model, send plan, results, history, passive sheet, typed Tire inputs, policy UI |
| `app/src/test/.../scanner/probes/ActiveProbeAuthorizationTest.kt`, `ActiveConfirmGateTest.kt` | Hash/consent/geofence policy and presence-check refusal reasons |
| `app/src/test/.../scanner/probes/execution/**` | Coordinator/executor boundaries, cancellation, typed inputs, TPMS parsing and correlation |
| `app/src/test/.../data/repository/ProbeRun*Test.kt`, `SessionProbeRunStoreTest.kt` | Repository races, terminal/dedupe rules, and process-local session behavior |
| `app/src/test/.../export/ProbeRun*Test.kt` | Evidence export, redaction, encryption, and member hashes |
| `app/src/test/.../service/ActiveConfirmEngineTest.kt`, `.../ui/screens/ActiveConfirmUiStateTest.kt` | Presence-check engine and UI state |
| `app/src/androidTest/.../data/repository/ProbeRun{Dao,Migration}Test.kt`, `.../ui/screens/ActiveProbeRunNavigationTest.kt` | Real Room migration/DAO and run navigation; compiled, not executed in the PR2 gate |
| `app/src/androidTest/.../FlipperSettingsScreenTest.kt` | Active Probes card and navigation |
| `flipper_app/flock_bridge/tests/e2e/test_fap_communication.py` | Hardware tests, including LF, IR, WiFi and Sub-GHz replay; no PR2 hardware run recorded |

## What is missing after PR1 and PR2

### Transmitting probes with firmware but no app path

`FlipperClient` and `FlipperProtocol` already build these frames and the firmware routes them. PR2 keeps
their "app input required" availability: it does not invent defaults for data that needs a capture or
operator input.

| Probe | Client method (exists) | Firmware | Missing |
| --- | --- | --- | --- |
| Sleep Denial | `sendSubGhzReplay(freq, raw, repeats)` | `subghz/replay.c`: allowed bands, max airtime, ≤ 10 repeats | Picker for a captured Sub-GHz signal (`.sub` or capture store) |
| Replay Injector | `sendWiegandReplay(fc, cn, 26)` | `access/wiegand.c`: 26/34-bit, PC0/PC1 | Facility code / card number input; 37-bit app/firmware support |
| MagSpoof | `sendMagSpoof(t1, t2)` | `access/magspoof.c`: PC3 coil | Track 1/2 input and validation UI |
| MouseJacker | `sendNrf24Inject(addr, keys)` | `nrf24/inject.c` → ESP32 nRF24 (`CAP_NRF24_INJECT`) | Target address from a promiscuous scan, keystroke payload input |
| Master Key | `sendIButtonEmulate(key)` | `access/ibutton.c`: **refuses with `NOT_IMPLEMENTED`** | Firmware: a real 1-Wire slave (reset → presence → ROM). Then an app input UI |

### Catalog-only transmitting probes

These have no client method, protocol message or firmware handler. Availability reports "Catalog only;
app execution not yet implemented".

| Probe | Type | Catalog mechanism |
| --- | --- | --- |
| Optical Bridge | Active, IR | Read the IEC 62056 optical port on utility meters |
| Wire Tap | Physical, GPIO | Log Wiegand D0/D1 from a reader's wires (the receive side of Replay Injector) |

### Existing defaults and fixed parameters

PR2 adds typed input models for all six runnable Flipper probes, but only Tire Kicker gains a new input
card; the other five retain their established values.

- Honey-Potter probes `NETMOTION`. `MDT_PROFILER` also lists `UNIT_WIFI`, but you cannot choose an SSID.
- Ghost Car uses 40 kHz / 500 ms with `pulseCount = 0`, meaning pulses for the **whole duration**:
  about 20,000 pulses at 40 kHz, not an exact three-pulse burst. The current main Inductive Loop
  listener can measure a frequency, but no automatic listener-to-Ghost-Car parameter link is claimed.
- Opticom Verifier uses 14 Hz (high priority); the 10 Hz mode is not exposed.
- Zigbee Knocker sends channel 0 (hop).

### Radio support gaps

- No 802.15.4 radio in either ESP32 sketch (`flock_esp32_common.h`: "(1 << 11) … not used by this
  firmware"). Zigbee Knocker cannot succeed until one exists (for example an ESP32-C6/H2 build); the
  probe row says it is unavailable.
- BlueForce Handshake requires an ESP32 BLE build. A connected radio with a current status tail is checked
  for `EXT_RADIO_CAP_BLE_SCAN`; missing status remains "unknown", not an unsupported-radio assertion.

### Passive probes: original baseline versus current main

The original PR #154 inventory called all 18 passive probes **catalog-only**: rows were not clickable,
the configure methods had no callers, and Flock Bridge only logged `0x20–0x22`. That is baseline history,
not the current state. Current main opens `PassiveProbeSheet`, calls the passive engine, handles all
passive config/status/result IDs, and routes hits to analyzers as described in the current-state table
above. The table below records the related building blocks identified by that original audit; it does not
mean those probes are still catalog-only.

| Probe | Hardware | Related code in the original baseline |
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

### Settings and plumbing: baseline versus PR1/PR2

- `logActiveProbeUsage` (default `true`) controls durable run audit in PR2; when false, runs keep only a
  session-memory record. Ephemeral mode likewise keeps runs in memory. PR2 adds `ProbeRun` and
  `ProbeObservation` in the encrypted Room DB, with retention, purge and redacted evidence export.
  A presence check also writes a result line onto the detection's matched patterns.
- PR1 validates `authorizationTokenHash` as the SHA-256 integrity checksum of note + timestamp, backfills
  legacy blank hashes once, and fails malformed values closed. It is not an externally issued token.
- PR1 wires `grantProbeConsent` / `revokeProbeConsent` into per-probe consent controls. Legacy
  `probeConsentConfigured = false` plus an empty list preserves global-note authorization; configured plus
  empty authorizes no probes, and a configured list enforces membership in `isProbeAllowed()` and
  `ActiveConfirmGate` (`NO_PROBE_CONSENT`).
- `ProbeCatalog.PASSIVE_PROBES` and `BY_HARDWARE` are unused; `PROBES_REQUIRING_CONSENT` is read only by a test.
- PR1 adds an authorized-area editor with private-map and coordinate-only fallback. It creates one
  normalized bounding box, supports antimeridian crossing and fails closed on partial/invalid/freshness
  checks. Re-authorization preserves the current box; `setAuthorizationGeofence()` edits or clears it.

### Test and readiness gaps

- PR1 adds authorization tests for hash, consent, category/master, geofence, and clock behavior; the old
  claim that these paths had no coverage is baseline history. Real hardware remains a separate gate.
- Runtime and Tire schedule host tests do not exercise every probe handler or radio. The e2e suite needs
  hardware and covers only LF, IR strobe, WiFi and Sub-GHz replay (the last two only check that nothing
  crashes); no PR2 bench/on-target run is recorded.
- Android Room migration/DAO and run-navigation tests are real instrumented test sources and compiled in
  the PR2 gate, but were not executed on the attached OEM-only shared Pixel.
- No test asserts that every `ACTIVE` catalog entry has a `probeMessageType` or a deliberate "needs
  input" path, so a new catalog row could still fall through to "not implemented".

## Per-probe gap audit

Each row lists only what is missing. The layers are: app UI and input, `FlipperClient`/`FlipperProtocol`,
Flock Bridge handler, external radio (ESP32), feedback to the app, and hardware feasibility. `ProbeDone`
or `COMPLETED` alone is never proof of a target effect. PR2 Tire Kicker adds output/window diagnostics and
TPMS evidence, but still does not claim that the LF carrier caused a reading.

Radio facts used below: the Flipper's CC1101 tunes roughly 300–348, 387–464 and 779–928 MHz, and decodes
OOK/FSK packets, not LoRa or analog audio. The Flipper IR receiver only sees 38 kHz-modulated IR. Its NFC
reads at centimetre range.

### Flipper probes the app sends today

| Probe | Missing |
| --- | --- |
| Tire Kicker | 1. `lf/probe.c` emits an unmodulated 125 kHz carrier (`furi_hal_rfid_tim_read_start`), not a sensor-specific LF wake pattern; physical wake compatibility is unverified. 2. PR2 schema 2 now bounds pre/output/post windows and emits operation-tagged output/window/decoder evidence; legacy/schema-1 fallback has weaker app-side `0x41` timing evidence. The app adds its own Ford and Toyota TPMS decoders to the registry, but the listen windows use the stock 2-FSK presets, not the TPMS preset those decoders were written for, so a sensor may go unheard; correlation is not causality. 3. The Flipper's LF coil reaches only a few centimetres. |
| Opticom Verifier | 1. `ir/strobe.c` sends 38 kHz-modulated IR LED bursts at 14 Hz. Opticom detectors look for high-intensity optical strobes, so this mechanism probably cannot trigger one (unverified). 2. The 10 Hz low-priority mode is never sent (`emergencyPriority = true` is hard-coded). 3. There is no coded-ID emitter mode. |
| Ghost Car | 1. Frequency, duration and pulse count retain their defaults (40 kHz, 500 ms, `pulseCount = 0` = whole duration, not three pulses). 2. The output is a 3.3 V logic square wave on PC3: an external driver and coil are required. 3. Current main implements the Inductive Loop frequency listener, but its measurement is not automatically fed into Ghost Car. |
| Honey-Potter | 1. The SSID is fixed at `NETMOTION`; the catalog's other fleet SSID `UNIT_WIFI` and user SSIDs cannot be chosen. 2. The ESP32 monitor only captures probe requests and deauth/disassoc frames (subtypes 0x04, 0x0A, 0x0C), **not probe responses (0x05)**. The decloaked reply that this probe exists to get is never captured or reported. |
| BlueForce Handshake | 1. It needs ESP32 firmware with `CAP_BLE_SCAN`; current-status capability gating disables a known unsupported radio, while unknown status is not treated as an absence. 2. Scan responses still come back as ordinary `RESP_BLE_DEVICE` records with no flag, so the app cannot distinguish SCAN_RSP data from adverts or attach the revealed model/unit ID to the body-cam detection. |
| Zigbee Knocker | 1. No ESP32 sketch has an 802.15.4 radio or sets `EXT_RADIO_CAP_ZIGBEE`, so it is **always refused**. 2. Nothing collects beacon responses or builds the mesh map the catalog describes. 3. The app sends only channel 0 (hop). |

### Probes with firmware but no app path

| Probe | Missing |
| --- | --- |
| Sleep Denial | 1. App: no capture source or picker; availability remains "app input required". 2. Frame limit: at most 256 bytes, which is 128 big-endian µs durations, so most real captures do not fit. 3. Firmware transmits only with the OOK 650 kHz preset, so FSK alarm sensors cannot be replayed. |
| Replay Injector | 1. App: no facility code / card number input. 2. Firmware supports 26/34-bit; 37-bit still needs app/firmware support. 3. It drives PC0/PC1 push-pull at 3.3 V, while Wiegand lines are usually 5 V open-collector: level shifting and wiring are undocumented. 4. Its capture source, Wire Tap, does not exist. |
| MagSpoof | 1. App: no Track 1/2 input. 2. Firmware toggles a single pin (PC3), so the coil gets one polarity. Real MagSpoof designs reverse the current through an H-bridge, so an external driver is required. Unverified on a reader. |
| MouseJacker | 1. App: no target address or keystroke input. 2. Current main's Promiscuous Scan forwards and displays nRF24 targets, but nothing links a selected target to MouseJacker. 3. The channel is fixed at 5 instead of the target's channel. 4. Only unencrypted Logitech Unifying key frames are supported, with no modifiers. The ESP32 no longer claims `CAP_NRF24_MOUSEJACK`; the probe uses raw `NRF24_TX`. |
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

### Passive probes: current residual limitations

All 18 now have a catalog-to-engine link. Seventeen open a listener sheet and can be started; The Chirper
explains its unsupported-frequency refusal. The configure methods have real callers and Flock Bridge
handles `0x20–0x22`, `0x26`, and `0x27` rather than only logging them. Do not repeat the original audit's
"missing POCSAG/weather/ERT decoder", "dropped nRF24 packets", or "Inductive Loop not built" findings as
if they were current: current main implements those paths.

The precise residual limits are in the current-state passive table above: several decoders are still
experimental, activity profiles measure energy rather than protocols, phone-backed rows depend on the
corresponding phone scanner/capture feed, and external front ends remain necessary where listed. Hits
remain in memory (200 per probe), with no passive-hit export. No passive decoder or preset has received a
real on-air/bench verification in this branch.

## Where the code lives

| Area | File | Role |
| --- | --- | --- |
| Catalog | `scanner/probes/ProbeConfig.kt` | 32 entries |
| Authorization | `scanner/probes/ActiveProbeAuthorization.kt`, `ActiveProbeSettings.kt`, `ActiveConfirmGate.kt` | One decision for both gates |
| PR2 execution/run model | `scanner/probes/execution/ProbeRun*.kt`, `ProbeRunCoordinator.kt`, `FlipperProbeExecutor.kt`, `FlipperProbeWriteActor.kt` | Typed inputs, lifecycle, evidence, bounded writes and correlation |
| PR2 persistence | `data/repository/ProbeRun*.kt`, `ProbeObservationDao.kt`, `SessionProbeRunStore.kt` | SQLCipher Room tables added in schema 14, plus process-local session runs |
| PR2 export | `export/evidence/ProbeRunEvidence*.kt`, `export/ProbeRunExportRedaction.kt` | Authenticated `.fyeb` export and redaction |
| Passive framework | `scanner/probes/passive/PassiveProbeEngine.kt`, `PassiveProbeModels.kt`, `PassiveProbeRegistry.kt`, `PassiveProbeLink.kt` | Start/stop, states, hits |
| Passive specs | `scanner/probes/passive/SubGhzPassiveProbes.kt`, `OtherPassiveProbes.kt` | Backend and limitation text per probe |
| Analyzers | `scanner/probes/passive/analyzers/*.kt` | One per probe, pure |
| Phone-backed probes | `scanner/probes/passive/PhoneDetectionHitSource.kt`, `PhoneDetectionMapping.kt` | Detections → hits |
| Wire | `scanner/flipper/FlipperProtocol.kt`, `FlipperPassiveModels.kt`, `FlipperProbeProtocol.kt`, `FlipperProbeOperationTracker.kt` | Frames, parsers, correlation |
| UI | `ui/screens/ActiveProbesScreen.kt`, `ActiveProbesViewModel*.kt`, `ActiveProbeAvailability.kt`, `ActiveProbeInputCards.kt`, `ActiveProbeHistory*.kt`, `ActiveProbeRun*.kt`, `ActiveProbePolicyCards.kt`, `PassiveProbeSheet.kt`, `PassiveProbesViewModel.kt` | Rows, execution, typed inputs, history/detail/export, consent/fence, listener sheet |
| Firmware dispatch | `handlers/msg_handler.c`, `handlers/hw_arbiter.{c,h}` | Routing, probe/listener exclusion |
| Firmware probes | `handlers/probes/**`, `handlers/probes/runtime/probe_runtime.c`, `probe_terminal.h`, `handlers/probes/lf/tire_schedule.c` | Handlers, worker, terminal result, bounded Tire schedule and observations |
| Firmware listeners | `handlers/passive/passive.c`, `passive_{subghz,ir,nrf24,gpio,nfc}.c`, `loop_measure.c` | Config handling, one PassiveStatus each |
| Sub-GHz profiles | `scanners/subghz/subghz_profiles.c`, `subghz_activity.c` | Frequency lists, presets, activity detector |
| Sub-GHz decoders | `scanners/subghz/protocols/*` | POCSAG, ERT SCM, Acurite, LaCrosse, Honeywell 5800, TPMS Ford / Toyota |
| ESP32 | `flipper_app/esp32_firmware/flock_nrf24_promisc.h`, `flock_nrf24_esb.h`, `flock_multiboard.ino` | Promiscuous nRF24 scan |
| Docs | `docs/ACTIVE_PROBES_PROTOCOL.md`, `ACTIVE_PROBES_RUN_MODEL.md`, `ACTIVE_PROBES_PR1.md`, `ACTIVE_PROBES_PR2.md`, `ACTIVE_PROBES_HARDWARE.md`, `flipper_app/flock_bridge/README.md` | Envelope, runs, implementation/readiness, hardware, passive messages |
