# Active probes: red-team field-ops implementation

Status: plan, partly built, see [PR1](ACTIVE_PROBES_PR1.md) and [PR2](ACTIVE_PROBES_PR2.md); the [inventory](active-probes-inventory.md) lists what is still missing. The text below is the original plan.

## Context

The catalog has 32 probes, but only six Flipper probes can currently be sent and one phone-side presence check can run. Several sends are hard-coded or always refused, five firmware handlers have no app input path, two transmitting rows are catalog-only, and success generally means only `ProbeDone`, not an observed effect. This epic will make all **14 non-passive probes** (10 Flipper active, 3 physical, 1 phone-side) usable, honest, configurable, and auditable for authorized red-team field operations.

Approved scope allows documented reference add-ons, including the existing ESP32-C5/C6 802.15.4 sniffer path and raw-IR/GPIO analog front ends. Passive probes remain out of scope except where their capture paths supply an active probe's input or result.

## Workspace and delivery workflow

- Add an isolated git worktree from latest `origin/main` (`0e82c0d0` at final planning; local `main` was `8c0ca403` during exploration), not stale `chaos-oem` (`9285b63a`), on branch `feat/active-probes-field-ops`. Use `EnterWorktree` for the session. Do not reset the user's existing uncommitted ESP32-C5/firmware work; port relevant changes deliberately if the new radio target needs them.
- Relevant probe source is unchanged between inventory baseline `26241eb1` and latest `origin/main`; the inventory remains accurate for this epic.
- Run the clean-tree app/probe-protocol/sniffer test baseline before edits and record pre-existing failures separately.
- Keep app, Flock Bridge, ESP32, hardware notes, tests, and user docs for each vertical slice together.
- Deliver small, ordered PRs from the same worktree; fetch and rebase on `origin/main` before each phase. Run build/test gates and an adversarial review before merging each slice.
- Define protocol/result and shared hardware pin/front-end contracts first so app and firmware work can proceed in parallel; document GPIO ownership/conflicts before adding MagSpoof, Wiegand, raw-IR, 1-Wire, and loop drivers.
- Never claim field readiness from compilation alone: distinguish unit-tested, bench-tested, and on-target verified states in UI and docs.

Per-slice execution loop:
1. A planner assigns disjoint app/firmware/test/doc files; shared contracts land before parallel edits.
2. Units implement in parallel in the same worktree, without each running Gradle/git concurrently.
3. One build agent compiles/tests and fixes integration errors until green.
4. Independent reviewers cover protocol bounds/interoperability, authorization/concurrency, privacy/audit, and hardware truthfulness; a separate verifier refutes weak findings before fixes.
5. Re-run gates, review diff/docs, checkpoint with a conventional commit, open the ordered PR, and watch CI. Do not start dependents on an unverified shared API.

## Definition of done for every probe

1. Capability and hardware prerequisites are visible before arming/sending; impossible configurations cannot silently report success.
2. Inputs are operator-configurable and validated, with safe defaults and catalog warnings.
3. Existing authorization chain remains mandatory: master/category/per-probe policy, 24 h note, optional fail-closed geofence, confirmation dialog, 5 min Flipper arm (or an explicitly documented 5 min firmware arm lease on direct-USB active hardware), firmware parameter and airtime limits.
4. Execution has a unique operation ID, timeout/cancel behavior, explicit sent/refused/timeout/observed outcome states, and structured results rather than `ProbeDone` alone.
5. Results are correlated to what the probe caused where physically observable; distinguish operation-tagged evidence from weaker time-window correlation and operator observations. Uncertainty is labeled, not inferred as success.
6. A pending audit run is written before transmission, then stores operator inputs (with sensitive-data controls), time, authorization/arm state, target/location as permitted, firmware/radio identity and capabilities, raw outcome, and error/timeout. Use the encrypted Room DB unless ephemeral mode deliberately keeps the run only in session memory; make `logActiveProbeUsage` control durable audit and require its write to succeed for audit-required ops.
7. Unit, protocol-boundary, firmware, integration, and hardware e2e tests cover success, refusal, malformed input, timeout, disarm, and capability absence.
8. Field guide documents authorization, RF/legal exposure, wiring/pinout, power/level shifting, range limits, expected observation, troubleshooting, and evidence export.

A saved `NO_RESPONSE`, refusal, or operator-confirmed rejection can be a complete red-team result. “Done” never requires pretending the target responded.

## Implementation phases

### 0. Contracts, policy, capabilities, and evidence

- Add one typed probe-run model shared by UI, client, persistence, and tests: local run ID, wire operation ID, probe ID, validated parameters, lifecycle (`PENDING`, `SENT`, `LISTENING`, refusal/timeout/cancel/interrupted/complete), observations, errors, and evidence references. Keep independent milestone timestamps for **write accepted**, **transmitted**, **completion ACK**, **effect observed**, and **operator-confirmed**; only the executor can mark transmission. Index runs by ID and serialize per executor/radio, not one global `Executing` state.
- Extend Flock Bridge with a fixed probe envelope, leaving outer frame `VERSION=1`: `0x23 PROBE_REQUEST` (`op_id`, schema, inner legacy type, params), `0x24 PROBE_CHUNK`, `0x25 PROBE_CANCEL`, `0x43 PROBE_RESULT`, `0x44 PROBE_OBSERVATION`. Use nonzero random `u32` operation IDs scoped to a transport connection generation, plus a separate UUID local run ID. Preserve old parameter layouts where practical; define explicit schemas for extensions. Do not add a generic TLV/protobuf/plugin ecosystem.
- Append probe schema/implemented-probe mask, external capability mask/protocol version, and arm state/expiry to status without moving old offsets; default missing tail fields conservatively. Emit new events only for negotiated v2 runs, retain legacy `0x0E–0x18`/`ProbeDone` for old peers, and register new IDs in C/Kotlin resync validators. New correlated result errors settle runs; arbitrary global `Error` frames settle only one outstanding legacy operation. Never reinterpret bare `ProbeDone` as an observed effect. Bound every payload, stream and operation/listen window.
- Add a Flock Bridge probe worker for long operations: synchronous handlers currently cannot receive cancel until they return. Serialize operations, reuse existing TX mutex/arm/scanner-parking helpers, and support cooperative cancellation.
- Surface connected firmware/radio capabilities in the probe UI. Grey out unavailable rows with reasons instead of hiding them; fail before confirmation where possible. Preserve support for older firmware with a visible reduced-capability state.
- Complete unused policy plumbing: real per-probe consent UI (`probeConsentConfigured=false + empty` keeps legacy global behavior; `true + empty` means none), one-zone bounding-box geofence editor with private-map and `MAP_ENABLED=false` coordinate fallback, and fail-closed tests. Verify the existing note/timestamp hash when present and backfill legacy records once; document it as an integrity checksum, not an independently issued security token. Normalize coordinates and support antimeridian-crossing boxes (`lonMin > lonMax` means `lon >= min || lon <= max`). Apply identical semantics in `isProbeAllowed()` and `ActiveConfirmGate`; keep all three privilege modes working.
- Add `ProbeRun` + `ProbeObservation` to the SQLCipher Room DB (additive 13→14), DAO/repository, schema migration, and integration with `DataRetentionWorker`, ephemeral purge/session store, quick wipe/nuke, and `ExportManager`/`ExportRedaction`/authenticated evidence bundles. Keep detection links weak so independent deletion works. Store note hashes/redacted inputs by default. Land minimal working run history/detail/export in the first vertical slice, not only final hardening. No network telemetry. Treat evidence-container GCM as integrity for the passphrase holder, not a digital signature.
- Add a catalog contract test so every ACTIVE/PHYSICAL row declares an executor, required capabilities, input validator, timeout, result mapper, and safety limits. Introduce typed Flipper, direct-ESP, and phone executors behind one coordinator instead of growing `sendProbe()` conditionals.
- Arbitrate radio ownership: one active run per radio, bounded operation/listen windows, pause/resume passive scans around active use, no cross-run observations, auto-disarm on timeout, and cooperative cancellation where hardware permits. Bound the radio's whole asynchronous TX window, not only handler wall time; make BlueForce stop active scanning by the declared cap before completion.
- Close background WiFi TX gaps: routine external-radio scans become passive unless the visible background-active-scan policy is enabled and the authorization/arm gate permits TX; retain current active-scan detection behavior in that enabled/armed state. Show the mode and correct claims that only armed active probes emit WiFi. Cover every transmitting command, not only catalog handlers.

### 1. Fix the six currently sendable probes as vertical slices

- **Tire Kicker:** validate/configurable LF duration and sensor-specific wake profiles; select bounded 315/433 MHz pre/post listen windows and ensure actual supported TPMS decoders feed the existing parser/monitor (stock registry coverage is not assumed). Report sensor IDs/timestamps as observations, not proof of wake without a baseline; test named sensor models before claiming broader support.
- **Opticom Verifier:** expose 14 Hz high-priority and 10 Hz low-priority modes; validate duration; document high-intensity optical vs Flipper IR limitations and operator confirmation. Add coded-ID mode only when a real emitted profile is defined and tested.
- **Ghost Car:** expose frequency, duration, and pulse count with app+firmware bounds; document PC3 logic-level driver/coil; allow a manually entered resonance until Inductive Loop exists. Report transmission separately from loop-trigger confirmation.
- **Honey-Potter:** SSID presets/custom UTF-8 input (32-byte on-air limit), explicit channel/listen window, operation-scoped locally administered station address, ESP32 probe-response (0x05) capture, and correlation by destination address + BSSID/SSID + bounded window. Forward typed management observations (not as probe requests) and link results to WiFi detections.
- **BlueForce Handshake:** gate on BLE active-scan capability; expose a bounded active burst and optional target; preserve the existing randomized active address and 30 s firmware failsafe (5 s is not a universal RX/listen timeout); stop active scanning before completion, then restore passive mode; retain HCI/NimBLE SCAN_RSP event type through ESP32 queue → external record → Flipper → app; correlate response model/unit data by advertiser + time to the originating body-cam detection without conflating ADV and SCAN_RSP.
- **Zigbee Knocker:** make direct-USB C5/C6 `esp32_sniffer` the primary active path. Add a distinct active firmware profile/protocol version and `zigbee_tx` capability (`tx=0` remains the passive guarantee); let only the explicitly active executor accept TX-capable firmware. The `:scanning` service owns the existing USB session: pause role reassignment/hopping, pin channel 11–26, send an actual IEEE 802.15.4 MAC **Beacon Request**, return immediately to bounded promiscuous receive, collect matching beacon responses, then restore capture; channel 0 means a defined 11–26 sweep with dwell and total window caps. Use the existing golden request vector, host-loss watchdog, and auto-disarm. Bridge UI requests/results with the `ActiveConfirmControlRepository` multi-process pattern. Parse PAN/source/channel/RSSI/LQI beacon evidence beyond today's count-only census and render mesh observations. Keep the legacy Flipper handler capability-gated; do not invent a second direct-USB UI or open a competing session.

### 2. Access-control probes and shared capture paths

- **Wire Tap:** GPIO D0/D1 edge capture with timing bounds, raw bits plus named-format 26/34/37 decode (raw/unknown fallback), start/stop listen UI, result forwarding, encrypted saved credentials, and “use in Replay Injector.” Document 5 V open-collector-safe input circuitry.
- **Replay Injector:** validated named-format/facility/card inputs and Wire Tap picks; expose existing firmware 26/34-bit support through the app first, then add HID H10302 (37-bit/no facility) and H10304 (37-bit, 16-bit facility + 19-bit card) with golden parity/field-range vectors; safe wiring/level shifting; report replay separately from door-open observation.
- **MagSpoof:** Track 1/2 parser/validator and saved-card redaction; H-bridge/two-polarity reference driver and firmware; bounded playback; reader-result confirmation remains explicit.
- **Master Key:** spike the target SDK `one_wire_slave`/master APIs under `ufbt` before bit-banging; implement real reset/presence and Read ROM/Search ROM slave behavior, key read/capture, validated eight-byte ROM/family/CRC input, pull-up/wiring docs, and replay outcome reporting.

### 3. Sub-GHz and nRF24 injection

- **Sleep Denial:** extend `CaptureStore`/`ScanCaptureViewModel` for local `.sub` import and a saved-capture picker; add raw Sub-GHz timing capture events because decoded scanner records do not retain them. Parse only supported raw formats with even byte counts; chunk transport beyond the current 256-byte/128-duration limit with total allocation/duration bounds; expose allowed frequency/preset/repeats (the unused "Max Replay Count" setting was removed; add a limit together with this probe), support verified OOK and FSK presets, enforce <=10 repeats and 5 s aggregate airtime in firmware, and show saved execution results.
- **MouseJacker:** implement actual nRF24 sniff start/stop/config, then forward ESP32 sniff packets through Flipper to the phone (today both lifecycle and consumer are missing); target discovery/selection (five-byte address and captured channel), keystroke editor including supported modifiers, capability/error reporting, and injection log. Bound capture backpressure and label fixed 2 Mb/s/address-channel limitations, synthetic RSSI, unencrypted Logitech Unifying support, encryption limits, and TX-done vs host-observed keystrokes honestly.

### 4. Optical and phone-side completion

- **Optical Bridge:** new protocol/client/handler path, validated meter address/session options, and bidirectional raw, unmodulated optical-head reference front end (not the stock 38 kHz receiver). Implement bounded IEC 62056-21 Mode C sign-on starting at 300 baud/7E1, identification, ACK/baud negotiation and readout; save raw exchanges and parsed OBIS values, with raw fallback and explicit partial-read status for unknown/quiet meters. Keep write/programming commands separate from the initial read-only workflow; document optical-head UART wiring and meter authorization.
- **WiFi Presence Check:** retain the existing detection-triggered gate/engine path and let the catalog row select an eligible recent WiFi detection; add on-air validation that the public action frame uses the randomized station address, save structured audit outcomes, and test on a supported OEM monitor-daemon image. Keep non-OEM availability explicit.

### 5. Field hardening and release

- Add per-probe quick-run presets, last-used validated parameters, run history/detail/evidence export, and an operator note/observed-effect control where radios cannot confirm physical effects.
- Add cancellation/disarm handling, lifecycle recovery after USB/BLE disconnect or app process death, airtime/rate-limit feedback, and no-stale-result checks. Mark unfinished runs interrupted/unknown; never automatically retransmit after restart.
- Produce `docs/ACTIVE_PROBES_FIELD_OPS.md`, `ACTIVE_PROBES_HARDWARE.md`, and `ACTIVE_PROBES_READINESS.md`; update `CAPABILITY_GAPS.md`, catalog text/counts, Flock Bridge/ESP32 docs (including stale Heartbeat-reply and Zigbee-fallback text), `WIFI_MONITOR_DAEMON.md`, and inventory status. No claim exceeds tested hardware.

## Critical code and reuse points

App paths below are relative to `app/src/main/java/com/flockyou/`; other paths are repo-relative.

- Catalog/policy/UI: `scanner/probes/ProbeConfig.kt`, `ActiveProbeSettings.kt`, `ActiveProbesScreen.kt`, `ActiveProbesViewModel.kt`. Add focused `scanner/probes/execution/{ProbeRun,ProbeInputs,ProbeExecutor,ProbeRunCoordinator}.kt`, `data/repository/ProbeRunRepository.kt`, `service/DirectEspProbeController.kt`. Reuse shared `ConfirmDialog`, settings/slider rows, `DangerZonePicker.kt` validation/map patterns, and add run history to `AppNavHost.kt`. Split new input/capability/run-detail/history files; keep every file below ~1,500 lines (target <800).
- Capture/observations: `capture/CaptureStore.kt`, `capture/ScanCaptureRecorder.kt`, `ui/screens/ScanCaptureViewModel.kt`, `detection/tpms/TpmsMonitor.kt`, `scanner/monitor/KarmaResponderDetector.kt`, `FlipperDetectionAdapter.kt`. Extend existing capture/detection links instead of building parallel result stores.
- Flipper transport: `scanner/flipper/FlipperClient.kt`, `FlipperProtocol.kt`; reuse frame builders, bounded parsers, message flows, status/capability data, and existing confirmation/`ProbeDone` logic while adding operation correlation.
- Direct ESP: `scanner/esp/EspSnifferSession.kt`, `EspProtocol.kt`, `EspBoardRoles.kt`, `EspSnifferManager.kt`, `service/EspSnifferSubsystem.kt`, `data/EspSnifferSettings.kt`, and existing Zigbee/Thread record consumers. Reuse USB role selection, same-session ownership, 15 s watchdog, flashing/capability reporting, and golden-vector protocol tests; reuse `ActiveConfirmControl.kt` as the UI→`:scanning` request/result pattern.
- Persistence/privacy: `data/repository/Database.kt` and its migration coverage tests; `worker/DataRetentionWorker.kt`, `data/EphemeralStoredDataPurge.kt`, `data/QuickWipe.kt`, `export/ExportManager.kt`, `export/ExportRedaction.kt`, `export/evidence/**`. Add migration 13→14 if the schema is still 13 when implementation starts.
- Phone presence: `scanner/probes/ActiveConfirmGate.kt`, `ActiveConfirmControl.kt`, `service/ActiveConfirmController.kt`, `ActiveConfirmEngine.kt`, and existing ActiveConfirm UI/tests.
- Flock Bridge: `handlers/msg_handler.c`, `protocol/proto_parse_probes.c`, `flock_protocol.h`, `handlers/probes/**`, arm/settings scenes, and external-radio helpers. Add `protocol/proto_probe_envelope.c` and `handlers/probes/runtime/probe_runtime.c`; register sources in `Makefile`/`application.fam` and synchronize bundled FAP/ESP assets.
- Legacy ESP32 radio: `flipper_app/esp32_firmware/flock_multiboard.ino`, `flock_wifi_monitor.h`, `flock_ble_scan.h`, `flock_esp32_common.h` and nRF24 modules.
- Active Zigbee firmware: `esp32_sniffer/main/cap_154.c`, `control.c`, `components/proto/**`, `platformio.ini`, `docs/ESP32_SNIFFER_PROTOCOL.md`, `esp32_sniffer/test/**`. Keep TX sources under `main/active/` so passive source scans exclude them while linked-symbol checks still prove passive images omit `esp_ieee802154_transmit`.
- Hardware tests: `flipper_app/flock_bridge/tests/unit/**`, `tests/e2e/**`, `tests/flock_protocol.py`, and `flipper_app/esp32_firmware/tools/esp32_radio_test.py`.

## Verification

### Automated gate for every slice

- App: compile sideload and OEM Kotlin, run `testSideloadDebugUnitTest`, then full unit tests/lint before merge. Add protocol golden/bounds tests, validator tests, `isProbeAllowed()` matrix (master/category/consent/geofence/clock), executor state/timeout/stale-result tests, Room migration/retention/redaction tests, and Compose input/capability/run-history tests.
- Flock Bridge: extend host protocol unit tests and hardware e2e tests for every handler, not only LF/WiFi; mock external radio where possible. Build the FAP with `ufbt`.
- ESP32 sniffer: regenerate shared golden vectors when framing changes; run `make -C esp32_sniffer/test CC=clang SAN=1 test` and GCC tests, PlatformIO builds for affected chips, and the receive-only source check on receive-only variants. Build/check the active variant separately so its intentional TX symbols do not weaken the default guarantee.
- Preserve legacy message parsing and old-FAP interoperability tests. Prove malformed/truncated payloads cannot over-read, overspend airtime, or leave radios armed/transmitting.

### Bench and on-target matrix

1. Flipper-only: LF, IR, GPIO, Sub-GHz, Wiegand, MagSpoof, and 1-Wire handlers with the documented front ends; measure timings where possible.
2. Flipper + legacy ESP32: WiFi probe responses, BLE active SCAN_RSP marking, nRF24 target capture/injection, refusal without each capability, disconnect/reconnect and 5 min auto-disarm.
3. Direct ESP32-C5/C6: Zigbee beacon TX/RX on channels 11–26, default receive-only firmware, active-firmware identification, hop/listen bounds, and app evidence rendering.
4. Raw-IR optical head: IEC 62056-21 exchange against a test meter or optical-head loopback; do not claim meter compatibility from loopback alone.
5. Supported OEM phone: monitor-daemon action frame captured on a second adapter, confirming randomized source MAC and correlating the target ACK/reply to the initiating detection/run. Extend the direct sniffer's test capture to include 802.11 ACK subtype if used as that second adapter; it currently does not forward ACK.
6. Field dry run: freshly authorized operator follows only the field guide, confirms every warning, captures evidence, revokes consent/lets arm expire, exports/redacts a run, and verifies no network traffic or sensitive payload leaks.

Record hardware/firmware/app versions and actual tested probes in a readiness matrix. Hardware unavailable during implementation remains **implemented, bench-pending**, never “verified.”
