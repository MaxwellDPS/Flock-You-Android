# Active probe PR1 protocol and behavior contract

Status: normative for PR1. The outer Flipper frame remains **VERSION=1**; “v2” below means the correlated probe feature set, whose `schema` value is **1**. All integers are unsigned and little-endian unless marked `i8`. `u16`/`u32`/`u64` do not acquire C-struct padding on the wire. Reserved bits and bytes are sent as zero and ignored on receive.

PR1 adds framing, correlation, a cancellable worker, capabilities, policy completion, and passive-safe routine WiFi scans. It does not add Room, the final run coordinator, new catalog probe implementations, a plugin system, TLVs, or a second transport protocol.

## 1. Common frame and universal bounds

The existing frame is unchanged:

```
offset  size  field
0       1     version = 1
1       1     type
2       2     payload_length
4       n     payload
```

- `FLOCK_MAX_PAYLOAD_SIZE` and Kotlin `MAX_PAYLOAD_SIZE` remain **500**; a whole frame is at most **504** bytes. Correct the Python test mirror’s stale 2048 constant to 500; do not enlarge the C buffers.
- New request types: `0x23 PROBE_REQUEST`, `0x24 PROBE_CHUNK`, `0x25 PROBE_CANCEL`.
- New response types: `0x43 PROBE_RESULT`, `0x44 PROBE_OBSERVATION`.
- Keep `0x0E..0x18`, `0x42 ProbeDone`, and `0xFF Error` indefinitely. Add all five new IDs to C `is_valid_message_type()` and Kotlin `isKnownMessageType()` resynchronization lists.
- A parser reads only the current outer payload. Except for the explicitly extensible status tail, new messages require exact lengths, not merely minimum lengths. Length arithmetic is checked before allocation or copy; truncated, overlong, duplicate, and trailing data are rejected rather than clamped.
- RX partial frames retain the existing 1000 ms stale-window limit and 512-byte buffers. App collection queues remain bounded; new operation maps have one v2 entry and one legacy entry per transport generation.

## 2. Request envelope and bounded reassembly

### 2.1 `PROBE_REQUEST` (`0x23`)

```
offset  size       field
0       4          op_id                  nonzero random u32
4       1          schema                 1 in PR1
5       1          inner_type             one legacy probe type, 0x0E..0x18
6       2          total_param_len        0..2048
8       2          chunk_count            1..16, including this request
10      0..490     param[0..]              first fragment
```

The parameter bytes are exactly the legacy command’s **payload**, without its four-byte header. The firmware synthesizes `[1][inner_type][total_param_len LE][params]` and passes it to the existing `flock_protocol_parse_*` functions and `handle_*` functions. Thus legacy validation and arm-before-parse behavior are reused, not duplicated. PR1 handlers do not accept inner types outside `0x0E..0x18`; WiFi Presence Check remains phone-side and is not in this mask.

Golden LF request: op ID `0x78563412`, duration 2500 ms, one chunk:

```
01 23 0c 00  12 34 56 78  01 0e 02 00 01 00  c4 09
```

### 2.2 `PROBE_CHUNK` (`0x24`)

```
offset  size       field
0       4          op_id
2 bytes later:
4       2          chunk_index             1..chunk_count-1; request is index 0
6       0..494     param fragment
```

For one chunk, `chunk_index` is not sent and the request’s fragment length must equal `total_param_len`. For multiple chunks, every fragment, including the last, is nonempty. Chunks arrive strictly in index order; the next expected offset is the sum of prior fragment lengths. The final chunk must bring the sum to exactly `total_param_len`; earlier chunks must leave at least one byte. A zero-total request has one empty fragment.

- One assembly exists at a time. Allocate `FLOCK_HEADER_SIZE + total_param_len` once after validating the request; never allocate per chunk. `total_param_len <= 2048`, at most 16 chunks, at most 500 payload bytes per frame.
- Inter-chunk silence limit: **2000 ms**. Whole assembly limit from request receipt: **5000 ms**. Malformed input, wrong source, wrong op, wrong index, wrong length, overflow, or timeout refuses only that assembly and frees it. Late chunks for an unknown/old op are ignored after their correlated refusal, preventing stale-frame cross-run attribution.
- A new request while another assembly is open is `REFUSED/BUSY`; it does not silently replace the old assembly. `PROBE_CANCEL` also cancels an assembly.
- Once complete, ownership of the allocation moves to the worker. App writes and firmware reads are bounded by these same fragment limits.

### 2.3 `PROBE_CANCEL` (`0x25`)

Payload is exactly `op_id:u32`. Cancel targets the same transport source and transport generation. It can cancel an assembly, a queued operation, or the executing operation. Unknown/already-terminal IDs get `CANCELLED` with detail `not running`; this is idempotent acknowledgment, not proof that TX began. Zero is legal in results only when required to identify an already-known legacy operation internally; it is not a valid v2 request ID.

### 2.4 Operation ID generation

The Android manager generates a cryptographically random nonzero `u32` for each v2 request, retries collisions with its current outstanding ID, and discards all correlation state on a transport generation change (new active connection, transport switch, or disconnect). IDs are never persisted and need only be unique within that generation; zero is reserved internally for legacy dispatch. No local UUID is put on the wire in PR1. The Room/run UUID arrives in PR2.

## 3. Results and observations

### 3.1 `PROBE_RESULT` (`0x43`)

```
offset  size       field
0       4          op_id
4       1          schema                 same as request (1)
5       1          inner_type             same as request
6       1          result                 FlockProbeResult
7       1          error_code             existing FLOCK_ERR_* value
8       4          firmware_uptime_ms      snapshot, modulo 2^32; not wall time
12      1          detail_len              0..64
13      0..64      detail                  UTF-8 bytes, no NUL required
```

The fixed part is 13 bytes and the maximum payload is 77 bytes. `PROBE_RESULT_ACCEPTED=0` is nonterminal and means completely reassembled and accepted by the worker, **not** observed or necessarily transmitted. The other values are terminal:

| ID | Enum | Error code / meaning |
|---:|---|---|
| 1 | `PROBE_RESULT_COMPLETED` | `NONE`; the existing handler’s positive `flock_probe_send_ok()` path finished. No physical effect is implied. |
| 2 | `PROBE_RESULT_REFUSED` | Existing nonzero `FLOCK_ERR_*`; command refusal or execution failure. Output may already have occurred. |
| 3 | `PROBE_RESULT_CANCELLED` | Normally `NONE`; cooperative cancel completed, queued entry removed, or unknown-ID cancel acknowledged. |
| 4 | `PROBE_RESULT_TIMEOUT` | `TIMEOUT`; assembly, handler, external-radio wait, or whole execution deadline expired. |
| 5 | `PROBE_RESULT_INTERRUPTED` | `NONE` unless a specific existing error applies; teardown/transport/radio interruption. Never automatically retransmit. |

Existing errors remain `NONE=0`, `INVALID_MSG=1`, `NOT_IMPLEMENTED=2`, `HARDWARE_FAIL=3`, `BUSY=4`, `TIMEOUT=5`, `INVALID_PARAM=6`; PR1 adds no parallel error namespace. The arm refusal remains `BUSY` with the existing text for legacy compatibility. Unknown result values or mismatched `(generation, op_id, schema, inner_type)` do not settle an app operation; its bounded deadline remains the fallback. Only positive firmware `Error` frames are remote frames; Kotlin’s negative local parse errors never settle a remote operation.

### 3.2 `PROBE_OBSERVATION` (`0x44`)

```
offset  size       field
0       4          op_id
4       1          schema
5       1          inner_type
6       1          observation_type        FlockProbeObservationType
7       1          flags                   bit 0 operation-tagged; bit 1 time-window
8       4          observed_uptime_ms
12      2          data_len                0..256
14      0..256     data
```

An operation has at most **32 emitted observations and 4096 aggregate data bytes**; each side applies those limits so a faulty peer cannot grow an app list or firmware/TX queue forever. Excess observations are dropped and the terminal detail says `observations dropped`. Observations precede the terminal result; later ones are stale. Operation-tagged means captured as part of this operation, not necessarily caused by it. Time-window correlation is weaker and must remain labeled. `COMPLETED` never upgrades either into proof of effect.

PR1 types and bodies (PR1 must parse them; producers may remain minimal until later slices):

| ID | Enum | Exact `data` body |
|---:|---|---|
| 0 | `RUN_LOG_TEXT` | 0..255 UTF-8 bytes; diagnostic text, not an observed effect. |
| 1 | `WIFI_MANAGEMENT` | `frame_control:u16`, `rssi:i8`, `channel:u8`, `source:6`, `destination:6`, `bssid:6`, `ssid_len:u8`, `ssid:ssid_len`; fixed part 23, SSID 0..32. Raw 802.11 frame control identifies probe response (`0x0050`) versus other subtypes. |
| 2 | `BLE_SCAN_RESPONSE` | `address:6`, `address_type:u8`, `rssi:i8`, `name_len:u8`, `name:name_len`, `manufacturer_id:u16`, `manufacturer_data_len:u8`, `manufacturer_data:...`; each variable field 0..32. This event is SCAN_RSP, not an unmarked advertisement. |
| 3 | `SUBGHZ_DECODER_TEXT` | `frequency:u32`, `rssi:i8`, `protocol_id:u8`, `text_len:u8`, `protocol_name:16`, `text:text_len`; text 0..160, fixed part 23. Reuses the current decoder semantics without its duplicate timestamp. |

Unknown observation types are retained as bounded raw data, not mistaken for terminal success. Later PRs allocate new type IDs in this document; they do not introduce generic TLVs.

## 4. Status response: append-only capability and arm tail

The old `FlockStatusResponse` wire prefix is **23 bytes** and its old offsets remain unchanged. New firmware sends exactly 42 bytes; old firmware sends 23. App parsers accept 23 or at least 42 (future bytes after 42 are ignored); lengths 24..41 are malformed. Missing tail values deserialize as zero/false, with a separate `hasProbeStatusTail` boolean so absence never gets confused with a present zero capability mask.

```
offset  size  field
0..22   23    legacy FlockStatusResponse, unchanged
23      1     probe_schema_version          highest supported; 1 for PR1
24      8     implemented_probes            bit mask below
32      1     external_protocol_version     external_radio_get_protocol_version()
33      4     external_capabilities         EXT_RADIO_CAP_* bits only
37      1     probes_armed                  0 or 1
38      4     arm_remaining_ms              saturated u32; 0 when disarmed
```

`implemented_probes` describes handlers actually routed by the new worker, not catalog rows and not guaranteed radio hardware. Bit `n = inner_type - 0x0E`:

| Bit | Inner | Probe | PR1 bit |
|---:|---:|---|---|
| 0 | `0x0E` | Tire Kicker LF | 1 |
| 1 | `0x0F` | Opticom IR strobe | 1 |
| 2 | `0x10` | Honey-Potter WiFi | 1 |
| 3 | `0x11` | BlueForce BLE active scan | 1 |
| 4 | `0x12` | Zigbee Beacon Request | 1; radio capability separately required |
| 5 | `0x13` | Ghost Car GPIO | 1 |
| 6 | `0x14` | Sleep Denial Sub-GHz replay | 1 |
| 7 | `0x15` | Replay Injector Wiegand | 1 |
| 8 | `0x16` | MagSpoof | 1 |
| 9 | `0x17` | Master Key iButton | 0 until its current `NOT_IMPLEMENTED` handler is real |
| 10 | `0x18` | MouseJacker nRF24 | 1 |
| 11..63 | — | reserved | 0 |

External capability bits are copied exactly from bundled `helpers/external_radio.h`: WiFi scan 0, monitor 1, deauth 2, inject 3, Sub-GHz RX 4, TX 5, BLE scan 6, BLE advertising 7, nRF24 sniff 8, inject 9, MouseJack 10, Zigbee 11, WiFi 5 GHz 12, nRF24 promiscuous sniffer 13 (receive only; used by the passive `promiscuous_scan` listener, not by any probe). Do not renumber them or write equivalents from memory. `external_protocol_version=0` and capabilities zero mean old/unknown/no-Info firmware; when a connected radio has answered Info with a present tail, zero capability bits are definitive absences. Missing status or a missing tail is **unknown**, never proof that a radio or probe is unsupported.

`arm_remaining_ms` is the remaining Flipper lease at response serialization time, computed wrap-safely from `furi_get_tick()` and `probes_armed_until`; it is not Unix time and not the app’s 24 h authorization. Calling `flock_bridge_probes_armed()` first preserves automatic expiry. Stale UI snapshots display “last reported” state and never extend the firmware lease.

## 5. Worker, dispatch, cancel, and legacy interoperability

### 5.1 Real firmware lifecycle

Use `FlockBridgeApp` in `flock_bridge_app.h` and its allocation/free order in `flock_bridge.c`; do not invent another app singleton. Add a `ProbeRuntime*` allocated in `flock_bridge_app_alloc()`. It owns one assembly, one executing operation, and at most one queued operation (fixed storage or bounded allocations only).

Current `flock_bridge_process_rx()` already holds `dispatch_mutex`, copies a complete frame to `dispatch_frame`, and releases `app->mutex` around probe handlers. Move actual `0x0E..0x18` and completed-envelope execution onto the runtime worker so RX returns promptly and can receive `PROBE_CANCEL` while a handler runs. Keep `dispatch_mutex` as the RX serializer; add a runtime mutex for queue/cancel state. Never have the worker wait for `dispatch_mutex` while RX waits indefinitely for worker reply. `flock_probe_send_*` continues taking `app->mutex` around shared `tx_buffer`, and the existing bounded TX queue performs writes.

Every legacy command is internally an operation with `op_id=0`; every v2 command carries its parsed identity and source. One worker serializes both classes. A second operation uses the one slot; further work is `BUSY` rather than an unbounded queue. Duty cooldown and existing arm checks remain mandatory. The runtime records source transport and routes correlated replies to that source, rather than accidentally using a later peer’s global `connection_mode`.

The worker is cancelled and joined after USB/BT RX threads stop, but before scheduler/external-radio objects are stopped and freed. Every handler parks/releases scanners through existing helpers in `probes.h` and stops its radio output on every exit. No callback references freed operation storage.

### 5.2 Reply translation and terminal guarantees

- Legacy (`op_id=0`): `flock_probe_send_ok()` serializes the original one-byte `ProbeDone(inner_type)`; `flock_probe_send_error()` serializes the original arbitrary `Error(code,text)`. There are no result/observation events for legacy runs.
- Envelope: the same helpers become correlated `COMPLETED` and `REFUSED`; `ACCEPTED` is sent when the complete request enters the worker. v2 runs do not also emit `ProbeDone`, and unrelated global parse errors are not treated as correlated results.
- A paired result is emitted at most once. First terminal state wins. Every complete accepted run reaches exactly one of `COMPLETED`, `REFUSED`, `CANCELLED`, `TIMEOUT`, or `INTERRUPTED` unless its transport/FAP disappears before the reply can be written.
- The whole execution limit is **9000 ms** from worker acceptance through output/radio cleanup. Existing 5000 ms airtime and 1000 ms external ACK bounds remain stricter inner limits. The Android v2 deadline is **16000 ms from beginning the first request write** (assembly, execution, and transport margin). Existing legacy app timeout remains `5000 + 4000 ms` unless deliberately extended with tests.

### 5.3 Cooperative cancellation and cleanup

Cancellation is not thread destruction. The dispatch path sets a flag; handlers check it at least every 100 ms in long loops and before each external command/burst, then take their ordinary cleanup path. LF uses bounded delay slices and always stops the timer/pins; IR’s async data callback ends on cancel/deadline and always clears callback/releases IR; Sub-GHz’s 5 ms poll stops async TX; GPIO/MagSpoof/nRF24 loops check between iterations/commands. External ACK calls keep their timeout. Disarm behaves like cancel for subsequent chunks/bursts and leaves output off. Timed-out work remains owner of the radio until cleanup finishes; no next run starts early.

The app sends one cancel frame and enters `CANCELLING`, waiting for the matching terminal result or its deadline. Disconnect marks local operations interrupted immediately and increments generation. Late results from the old generation are ignored. Bare `ProbeDone` remains completion only, never observation.

### 5.4 Peer matrix and arbitrary errors

| Peer combination | Required behavior |
|---|---|
| Old app, new FAP | Legacy commands/replies work unchanged. Old 23-byte-prefix parser ignores appended bytes. No new events on legacy runs. |
| New app, old FAP | Missing tail means `probe_schema_version=0`, capabilities/arm unknown, no envelope/cancel advertised. Currently sendable probes use the legacy path, preserving timeout and reduced-capability messaging. |
| New app, new FAP | If fresh status says schema >=1 and implemented bit set, use the envelope; legacy remains supported. Capability absence fails before confirmation where knowable, while arm is still checked by firmware at send time. |
| Old external radio | New FAP copies whatever Info actually reports. Protocol/capability zero is not replaced by optimistic assumptions. |

An arbitrary firmware `Error` settles a legacy app operation only when **exactly one outstanding operation of either class exists and it is legacy**. With zero, multiple, or only-v2 operations it is not arbitrarily assigned. `ProbeDone` additionally must match that legacy operation’s inner type. Correlated results never settle legacy operations merely by type.

## 6. App policy: one authorization decision

Keep `Context.activeProbeDataStore` on `multiProcessPreferencesDataStore(name = "active_probe_settings")`. Add persisted `probeConsentConfigured: Boolean = false`. For every non-passive probe in both `isProbeAllowed()` and `ActiveConfirmGate.evaluate()`:

- Master switch, exact category switch, nonblank note, positive timestamp, 24 h configured expiry, five-minute future-clock slack, geofence, and per-probe consent all remain mandatory before device-specific checks.
- `probeConsentConfigured=false` preserves legacy behavior: an empty `consentedProbes` set allows every probe in its enabled category, while a nonempty set additionally requires the probe's ID to be a member.
- `probeConsentConfigured=true` allows exactly IDs in `consentedProbes`; true plus empty denies all.
- `grantProbeConsent()` and `revokeProbeConsent()` set configured=true (including revoke-to-empty). A UI Select All / Select None writes the set and configured=true atomically. `clearAuthorization()` empties the set and resets configured=false, matching its legacy reset behavior.
- The WiFi Presence Check (`wifi_presence_check`) uses these exact semantics, including configured+empty. Passive catalog rows are not made clickable merely by this change.

Centralize pure authorization/hash/geofence helpers and call them from both gates; do not duplicate slightly different consent rules.

### 6.1 Note/timestamp integrity

The existing integrity checksum is exactly lowercase hex SHA-256 of UTF-8 bytes of `"$authorizationNote:$authorizationTimestamp"`.

- If `authorizationTokenHash` is nonblank, compare its exact 64-character lowercase encoding using constant-time equality. A mismatch denies authorization with a distinct integrity reason; expiry does not silently replace the hash.
- If blank with a legacy note/timestamp, accept it as legacy and backfill that hash once, atomically, using a persisted backfill-done preference. A malformed stored hash is not “repaired” by overwriting it. New authorization and clear operation set the marker deliberately so backfill is not a write on every read.
- This detects accidental/local edit inconsistency. It is not an independently issued token, signature, proof of client authorization, or external identity. No network is used.

### 6.2 One normalized fail-closed bounding box

All four nulls means no geofence. Any partially populated box, nonfinite/out-of-range coordinate, reversed-or-normalized-invalid box, or hash-invalid authorization fails closed; partial data is not “no geofence.” On save, sort latitude to `[-90,90]` min/max and normalize each longitude to `[-180,180)`. Keep the user-directed longitude order: `lonMin <= lonMax` uses `lonMin <= lon <= lonMax`; `lonMin > lonMax` crosses the antimeridian and uses `lon >= lonMin || lon <= lonMax`. Equal longitudes describe one meridian, not the whole world. Bounds are inclusive.

A required geofence with null, nonfinite, out-of-range, or stale (>2 min old) current location denies. “No map” is not “no location permission”: `OemFeatureFlags.MAP_ENABLED=false` always provides four coordinate fields. With maps enabled, reuse `PrivateMapGate`, `createPrivateMapView`, the existing tile source/privacy notice/Tor behavior, and the same coordinate fallback. Store only one box, no telemetry. Re-evaluate the same policy on initial tap and again on confirmation, immediately before sending.

## 7. Availability/UI truthfulness

Do not hide rows. Disable and grey the run affordance with a specific reason for disconnected Flipper, old firmware/reduced envelope support, implemented bit clear, missing required external capability, firmware-only/app-input-missing behavior, catalog-only probe, OEM-only WiFi Presence Check, or known disarmed state. Keep external hardware capability separate from app-input availability: PR1 does not suddenly make the five “requires input” handlers runnable.

When status/tail is absent, say “capability/arm status not yet reported” or “older firmware; capabilities unknown,” not “radio unsupported.” A known disarmed state may be shown before confirmation, but missing state never skips the firmware arm check. Cancellation is offered only for v2 runs. Completion text distinguishes accepted/completed from observed effect; no automatic success from empty observation lists.

## 8. Routine external WiFi scan-arm rule

The routine Flock Bridge external WiFi scanner currently uses `WifiScanModeActive`; PR1 changes its effective mode to:

```
active allowed = visible background_wifi_active_policy
effective active = active allowed && flock_bridge_probes_armed(app)
scan_mode = effective active ? WifiScanModeActive : WifiScanModePassive
```

- Add a visible Flock Bridge setting named **Background WiFi active TX**, default **OFF**, persisted with existing radio settings migration/default handling. Show the effective Active/Passive plus arm state in the WiFi/settings scene. Refresh/reconfigure the scan whenever policy or arm state changes and within one scheduler source-check tick of arm expiry; a running scanner must revert to passive, not merely use the new value on next process start.
- Preserve all detections and existing passive restoration. Passive BLE restore (`active_mode=0` without arm) and phone-native Android/WiFi/BLE scan scheduling are unrelated and must not be silently disabled.
- The existing outer `0x01 WIFI_SCAN_REQUEST` with zero payload retains its meaning: active mode is **allowed**, not forced. Firmware still chooses Active only when policy AND arm are true, otherwise Passive. This applies to initial and retry/rearm start commands and the eight-byte ESP scan-start payload.
- Every transmitting WiFi path uses the same gate: routine active scan, Honey-Potter, and any current/future deauth/inject helper. Passive scan/monitor paths receive only. Do not claim that ordinary phone-native WiFi scans happen only when the Flipper is armed.

## 9. PR1 verification contract

Positive and negative tests are required, not hardware claims:

1. **Golden/bounds parity in C, Kotlin, Python:** the LF golden frame above, every new ID resync case, exact request/chunk/result/observation sizes, little-endian status offsets, 23-byte legacy status, 42-byte status, future status suffix, truncated/overlong/zero/duplicate/out-of-order/too-many chunks, wrong op/source/schema/type, 2048 and 2049 parameter lengths, and allocation-free cleanup after every refusal.
2. **Worker:** legacy golden replies remain byte-identical; v2 has correlated accepted/terminal results and no `ProbeDone`; cancel assembly/queued/running/idempotent/unknown; two transports; busy queue; stale post-terminal frames; no arbitrary Error assignment with two outstanding operations; deadline/disarm/FAP teardown and every scanner/radio cleanup path.
3. **App manager:** random op nonzero, generation invalidation, send-before-listen race closed, exact correlation, duplicate/stale/mismatched results, unknown observation bounds, cancel timeout, disconnect interruption, old-FAP fallback, and legacy Error only with one overall legacy operation.
4. **Policy matrix:** master/category/note/expiry/future clock/hash valid/mismatch/backfill-once, consent false+empty legacy allow, true+empty deny, true membership, revoke-to-empty, both gates’ identical answer, absent/partial/invalid fences, null/stale/outside/inclusive-edge fixes, antimeridian inside/outside, and no-map coordinate persistence. Existing presence-check daemon/rate-limit behavior stays green.
5. **UI:** greys and reason strings for each known state and unknown firmware/status, no unsupported-radio inference, app-input-missing rows, arm expiry/stale status, legacy noncancellable versus v2 cancellable runs, completion not observation, consent and coordinate editors in map/no-map flavors.
6. **WiFi scheduling truth table:** policy off/armed passive; policy on/disarmed passive; both active; arm expiry/running reconfiguration returns passive; retries inherit current mode; explicit Honey-Potter still needs arm; passive BLE restoration and unrelated Android scans unchanged.
7. **Docs/readiness:** document unit/compile-only, bench-pending, and on-target verified separately. The supplied baseline is compile/unit only; clean GCC passed **9803 checks**, while ASan stopped during macOS initialization after **>9 minutes**. Neither is hardware verification, and PR1 does not claim field/bench verification without a recorded run.
