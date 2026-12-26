# Active probes: hardware notes and safety limits (PR1)

These notes cover existing routes exposed by PR1 capability reporting. They do not certify an attached radio, antenna, coil, target, or installation. The implemented bit says the Flock Bridge worker routes the command; external capabilities are separately reported by the attached radio firmware. Missing status is unknown, not an absent radio.

## Common operating limits

- Arm on the Flipper itself for five minutes before transmission. App authorization and its bounding box do not extend that hardware lease. A link drop/disarm cancels subsequent bounded bursts through the ordinary cleanup path.
- Firmware caps individual output/airtime to 5000 ms. Whole v2 execution has a 9000 ms deadline. Existing external ACK waits are at most 1000 ms. These are software caps, not a guarantee against a hardware fault.
- Use only authorized systems. Receiver/transmitter law, restricted channels, site rules and consent for physical/actuated targets remain the operator's responsibility.
- `COMPLETED` means the handler's positive path ended. It does not establish an on-air response, a woken sensor, an opened door, a traffic preemption, or a triggered loop. Record those observations explicitly in later slices.
- PR1 baseline is compile/unit-test only. Hardware remains bench-pending unless a separate test record identifies firmware, app, hardware, and results.

## Flipper-only outputs

### Tire Kicker (`0x0E`, LF)

Uses the Flipper's 125 kHz RFID read timer and coil as a carrier, 100–5000 ms. It is a near-field LF test, not evidence of compatibility with every TPMS sensor. Bounded receive windows came with [PR2](ACTIVE_PROBES_PR2.md); sensor-specific wake profiles are later work. Cancellation stops the timer and resets pins.

### Opticom Verifier (`0x0F`, IR)

Uses the Flipper IR transmitter with 38 kHz modulation. Existing app sends select the 14 Hz high-priority rate; duration is 100–5000 ms. The firmware accepts the documented lower rates too. High-intensity Opticom optical preemption is not guaranteed by a small remote-control LED. Do not confuse IR TX completion with traffic-preempt confirmation. Flipper receiver optics are not raw IEC optical-meter heads.

### Ghost Car (`0x13`, GPIO)

Drives **PC3** as a 3.3 V logic output, then returns it to high impedance. A proper external loop driver/coil is required; PC3 is not a high-current loop and should not be connected directly to an arbitrary vehicle circuit without an appropriate interface. The old default remains 40 kHz and 500 ms in the current sendable app path. External wiring and pulse timing still need bench validation. Cancellation returns the pin to high impedance.

Do not share PC3 concurrently with MagSpoof unless the external circuit is designed for it. Internal scheduler/resource arbitration does not by itself prove two external circuits are compatible.

## External WiFi/BLE/802.15.4 radio

The wired ESP32 must actually report the command/capability. Old or missing Info data is reflected, not optimistically replaced.

- **Honey-Potter (`0x10`)**: requires a connected external radio path and arm. It sends directed probe requests through the existing external command. Routine external scans are passive unless the visible Background WiFi active TX policy is ON **and** the arm lease is live. See [ACTIVE_PROBES_PR1.md](ACTIVE_PROBES_PR1.md). No extra deauth transmitter is implied.
- **BlueForce Handshake (`0x11`)**: requires `EXT_RADIO_CAP_BLE_SCAN` for active scanning; the Flipper's internal BT Serial radio does not replace the ESP32 advertisement scanner. This PR does not turn a normal advertisement into a proven SCAN_RSP observation. Passive restore remains independent of arm.
- **Zigbee Knocker (`0x12`)**: requires `EXT_RADIO_CAP_ZIGBEE`. Earlier shipped ESP32 sketches did not advertise 802.15.4, so a clear capability/missing-radio refusal is expected. The direct-USB C5/C6 active Zigbee path is later work, not a new PR1 implementation. No TX completion is a mesh map.

Board power, grounds, UART wiring and antenna constraints are board-specific. Do not assume the Flipper supplies enough current for every module or that a “connected” heartbeat indicates a working external antenna.

## Access-control and digital outputs already present in firmware

PR1 capability bits expose routing, but these remain unavailable from the catalog until their app inputs arrive, except where noted:

### Replay Injector (`0x15`, Wiegand)

Drives **PC0 (D0)** and **PC1 (D1)**, push-pull at 3.3 V in the current implementation. Many readers use 5 V open-collector lines; use a documented level/interface circuit, common ground, and verify that PC0/PC1 will not be damaged by a pulled-up input. Firmware currently validates 26/34-bit formats. App card/facility inputs still arrive later; this PR does not enable 37-bit support. Replay completion is not door-open confirmation.

### MagSpoof (`0x16`)

Uses **PC3** coil-driving logic in the current single-pin path. A real reversible-polarity MagSpoof generally needs an H-bridge/current driver; do not feed reader voltage directly into the GPIO. Track data input/redaction and reader-result confirmation remain later work.

### Master Key (`0x17`, iButton)

The current handler still returns `NOT_IMPLEMENTED`, so the implemented bit is deliberately clear. A real slave must answer reader reset with presence and serve the ROM with Read/Search ROM behavior and correct 1-Wire timing; a CRC-valid eight-byte ID alone is not sufficient. Its pull-up/interface circuit and app input are later work.

### MouseJacker (`0x18`, nRF24)

Requires external `EXT_RADIO_CAP_NRF24_INJECT`. Current implementation uses a simple unencrypted Logitech Unifying key-frame path and existing external-radio commands. Target address, channel/target discovery and keystroke input are later slices. The `NRF24_MOUSEJACK` bit is not substituted for the required inject bit. TX-done per frame does not prove the host received the keystroke. Encryption, modifiers, channel choice and target compatibility must not be generalized from this simple path.

### Sleep Denial (`0x14`, CC1101)

Uses the Flipper's Sub-GHz async path with existing OOK 650 kHz preset and duration/airtime limits. A saved-capture picker and richer protocol coverage are later work. Legacy frame size is not the same as the larger envelope parameter bound; the existing handler's 256-byte raw payload limit still applies. Region-allowed TX and transmit completion are separate from causing an alarm receiver to accept the replay.

## What PR1 did not newly implement

Optical Bridge and Wire Tap remain catalog-only. No universal plugin framework, raw optical-meter UART, Wiegand listener, new iButton slave, new Zigbee-direct-USB UI or nRF24 sniff-forwarding consumer is claimed here. Raw IR/GPIO reference front ends, MagSpoof H-bridges, 1-Wire pull-ups and Wiegand level shifting must be checked against the diagrams used during their later implementation; this document is not a replacement for board-specific schematics.

No changes in PR1 send telemetry. Private-map previews keep the app's existing user-gated tile-network behavior; protocol/status frames stay on the selected local Flipper transport.
