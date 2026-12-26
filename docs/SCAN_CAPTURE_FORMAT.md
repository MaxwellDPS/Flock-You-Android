# Scan capture and replay

A scan capture is a recording of what the scanners delivered to the detection code during a
session: BLE advertisements, WiFi scans, serving-cell snapshots and location fixes. A capture
can be replayed through the real detection handlers, on a device or in a JVM unit test.

Use it to:

- reproduce a user report ("the app flagged my neighbour's doorbell") from a file instead of
  a description,
- check a threshold or pattern change against recorded sessions before shipping it,
- keep regression fixtures in the repository so CI catches a change in what is detected.

Everything stays on the device. A capture leaves it only when the user shares or saves it.

## Workflow

### Record (on a device)

1. Settings > System > Developer > **Test mode**, section **Scan capture & replay** (or search
   Settings for "Test mode").
2. Choose the options:
   - **Redact identifiers** (on by default), see [Redaction](#redaction).
   - **Location**: not recorded (default), coarse (rounded to 0.01 degrees, about 1 km, and
     without the accuracy value) or exact.
   - **Stop after** (2, 10, 30 or 60 minutes; default 10) and **Size limit** (2, 8 or 32 MB,
     uncompressed; default 8).
3. **Start recording**. Scanning must be running; if it is not, the request waits (at most
   five minutes) and the screen says so.
4. While recording, the screen shows a red "Recording" card and the scanning service posts an
   ongoing notification. Recording stops when you press **Stop recording**, when a limit is
   reached, or when the scanning service stops. It never restarts by itself.
   Recording is refused in ephemeral mode and ends when that mode is switched on.

Captures are written to `files/captures/` in app-private storage, at most 20 (the oldest are
dropped). They are deleted by Quick Wipe and by the nuke (with the database, and again when
all of `files/` is cleared). A recording in progress stops when its file is wiped.

### Share

Each capture has **Share** (system share sheet) and **Save** (system file picker). Nothing is
exported without one of those. Share a redacted capture in a bug report; an unredacted one
identifies every device and network around you, including your own.

### Replay (on a device)

1. Get the capture onto the device: it is already there if you recorded it, otherwise
   **Import capture** (system file picker; gzip or plain JSONL, up to 64 MB).
2. Pick a speed (1x, 5x, 20x, Max) and press **Replay** on the capture. A recording must
   not be running. A gap between two events is replayed as at most 30 s, at any speed.

What a replay does:

- BLE events go to `BleDetectionHandler.handleDetection`, WiFi scans to
  `WifiDetectionHandler.processData` (pattern matching and the handler's rogue-AP monitor),
  cell snapshots to a private `CellularMonitor` and `CellularDetectionHandler.evaluateAnomaly`.
- Each result then takes the normal path: pattern toggles, privacy settings, quick
  false-positive check, deduplicating upsert, storage, UI refresh.
- Results are marked: the first element of `matchedPatterns` is `[TEST_MODE,REPLAY]`. That
  makes them test data like test-mode scenarios: never merged with a real detection, no
  notification or vibration, no automation broadcast, not fed to cross-domain correlation.
  **Remove test / replay detections** (or switching test mode off) deletes them.
- Live Bluetooth and WiFi results are ignored while a replay runs, and the BLE / WiFi
  handlers' in-memory history (rate limits, spam windows, tracker sightings) is cleared
  before and after, so the result depends on the capture and not on what was nearby.
  Live cellular, GNSS and ultrasonic monitoring keep running.
- The current detection settings and thresholds apply. That is the point: change a setting,
  replay, compare.

Limits of a replay:

- **Speed.** The handlers' rate limits and behavioural windows (30 s per-device rate limit,
  20 s BLE spam window) run on the wall clock, so a faster-than-real-time replay compresses
  them. Pattern detections (name, SSID, OUI, service UUID) are not affected, and the BLE
  advertising rate and all cellular timing are computed from capture time at any speed.
  Use 1x to reproduce time-dependent behaviour.
- **Cellular.** Operator name and roaming state are not in the capture; the replay uses the
  phone's current ones. The private monitor starts with no trusted-cell history, and never
  writes to the cellular database (replayed towers cannot become trusted).
- **WiFi below Android 13.** If the platform will not construct `ScanResult` objects, WiFi is
  replayed through SSID / OUI matching only and the replay summary says so.
- **GNSS and ultrasonic** records are diagnostic. They are not replayed.
- Detections that need distance travelled (following) need location in the capture.

### Regression test (JVM, CI)

`app/src/test/java/com/flockyou/capture/CaptureRegressionHarness.kt` runs a capture through
`BleDetectionHandler.handleDetection` and `WifiDetectionHandler.handlePatternMatching` with
no device, and returns the detections:

```kotlin
@Test
fun `street corner capture detects the Flock camera and the Flipper and nothing else`() {
    val result = CaptureRegressionHarness.runFixture("capture-fixtures/street-corner.fycap.jsonl")
    assertEquals(setOf(DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.FLIPPER_ZERO), result.deviceTypes)
}
```

To add a fixture: record with redaction on, save the file, put it in
`app/src/test/resources/capture-fixtures/` (gzip or plain), and assert the set of device types in a
test next to `CaptureRegressionTest`. Hand-written fixtures are fine too: the format is
small. The harness uses the handlers' default thresholds and does not run the rogue-AP
monitor, cellular analysis, settings gates or storage; the in-app replay covers those.

Run: `./gradlew :app:testSideloadDebugUnitTest --tests 'com.flockyou.capture.*'`

## File format

`flockyou-scan-capture`, version 1. A text file, UTF-8, one JSON object per line (JSONL),
normally gzip-compressed (`*.fycap.jsonl.gz`); readers detect gzip from the magic bytes and
accept plain `*.fycap.jsonl` as well.

Line 1 is the header. Every other line is an event with `t` (milliseconds since the start of
the recording, non-decreasing) and `type`. The last line of a cleanly finished recording is
an `end` record; a capture without one was cut short and is still usable.

### Header

```json
{"type":"header","format":"flockyou-scan-capture","version":1,
 "createdAtMs":1765324800000,"appVersion":"1.4.0","appVersionCode":140,
 "deviceModel":"Google Pixel 8","sdkInt":34,"privilegeMode":"Sideload",
 "options":{"redacted":true,"location":"none","maxBytes":8388608,"maxDurationMs":600000},
 "sources":["ble","wifi","cell","gnss","ultra"]}
```

| Field | Meaning |
|-------|---------|
| `format` | Always `flockyou-scan-capture`. Anything else is rejected. |
| `version` | Format version. A reader rejects a version newer than it knows. |
| `createdAtMs` | Wall-clock start of the recording. |
| `appVersion`, `appVersionCode` | App build that recorded it. |
| `deviceModel`, `sdkInt` | Manufacturer + model and Android API level. |
| `privilegeMode` | `Sideload`, `System` or `OEM` (decides MAC randomisation and scan cadence). |
| `options.redacted` | Whether identifiers were hashed. |
| `options.location` | `none`, `coarse` or `full`. |
| `options.maxBytes`, `options.maxDurationMs` | The caps the recording ran under. |
| `sources` | Event types the recording could contain. |

The redaction salt is never written.

### Events

Optional fields are omitted when absent.

**`ble`** one BLE advertisement

```json
{"t":1500,"type":"ble","addr":"C2:11:22:33:44:02","rssi":-58,"name":"Flipper Zero",
 "uuids":["0000fd5a-0000-1000-8000-00805f9b34fb"],"mfr":{"004C":"12190011AABB"},
 "fp":"A1B2C3","raw":"0201061AFF4C00","conn":true,"tx":-8}
```

| Field | Meaning |
|-------|---------|
| `addr` | Device address. |
| `rssi` | dBm. |
| `name` | Advertised / cached device name. |
| `uuids` | Advertised service UUIDs (full 128-bit form). |
| `mfr` | Manufacturer data: company id (4 hex digits) to payload hex (without the id). |
| `fp` | Google Fast Pair (0xFE2C) service data, hex. |
| `raw` | Complete advertising payload, hex. Never present in a redacted capture. |
| `conn` | Connectable. |
| `tx` | Advertised TX power, dBm. |

**`wifi`** one WiFi scan (all access points of one scan result delivery)

```json
{"t":900,"type":"wifi","aps":[
 {"ssid":"Flock-ABC123","bssid":"02:AA:BB:CC:DD:01","freq":2437,"level":-62,
  "caps":"[WPA2-PSK-CCMP][ESS]","hidden":false}]}
```

**`cell`** the serving cell (what `CellularMonitor` extracts from the registered `CellInfo`)

```json
{"t":0,"type":"cell","cid":21504012,"tac":4321,"mcc":"310","mnc":"260","dbm":-97,"net":13}
```

`cid` cell id (CI / NCI / CID), `lac` (2G/3G) or `tac` (4G/5G), `mcc`, `mnc`, `dbm` signal,
`net` `TelephonyManager.NETWORK_TYPE_*`. The recorder writes the current serving cell when
recording starts, then one record per cell-info change.

**`loc`** a location fix (absent when location is `none`)

```json
{"t":0,"type":"loc","lat":47.61,"lon":-122.33,"acc":12.5}
```

**`gnss`** summary of a GNSS status callback, at most one every 5 s (diagnostic, not replayed)

```json
{"t":2100,"type":"gnss","sats":18,"used":11,"cn0Mean":31.4,"cn0Min":18.0,"cn0Max":44.5,
 "cn0Var":52.1,"const":{"GPS":9,"GALILEO":6,"GLONASS":3}}
```

**`ultra`** strongest peaks of an ultrasonic spectrum frame, at most one a second, up to 8
peaks (diagnostic, not replayed; no audio is ever recorded)

```json
{"t":2600,"type":"ultra","medianDb":-71.2,"peaks":[{"hz":18500,"db":-58.4}]}
```

**`end`**

```json
{"type":"end","t":5200,"events":10,"reason":"user"}
```

`reason`: `user`, `size_cap`, `duration_cap`, `service_stopped`, or `error` (writing an event
failed). A recording whose file was wiped gets no `end` record.

Not captured: Flipper Zero RF events and satellite (NTN) state. Neither has a single point
where the raw input passes as plain data; adding them means a new event type, which older
readers skip.

### Reading rules

A reader must:

- reject a file whose first non-blank line is not a header with this `format` and a
  `version` it supports,
- skip (and count) a line that is not valid JSON, has a field of the wrong type, lacks a
  required field, or is longer than 512 kB,
- skip (and count) an event `type` it does not know,
- ignore fields it does not know,
- treat event times as non-decreasing (a smaller `t` is raised to the previous one),
- accept a file that ends without an `end` record or with a truncated gzip stream.

`CaptureCodec.read` also stops after 500,000 events and reports the capture as truncated,
rejects a header `version` below 1, and counts a second header line as malformed.

Adding an optional field or a new event type does not change `version`. Changing the meaning
of an existing field does.

The codec is `com.flockyou.capture.CaptureCodec` (pure Kotlin, Gson tree model).

## Redaction

With **Redact identifiers** on, each identifier is replaced by a value derived from
HMAC-SHA256 with a random 32-byte key generated for that recording and discarded afterwards.
Within one capture the same input always gives the same output, so one device stays one
device; two captures cannot be linked through the pseudonyms.

| Data | In a redacted capture |
|------|-----------------------|
| MAC address, globally administered | OUI (first 3 octets) kept, last 3 octets hashed. |
| MAC address, locally administered (randomised) | All hashed; the address-type bits and the locally-administered / unicast bits kept. |
| SSID | Kept if it matches a built-in SSID detection pattern, otherwise `net-xxxxxxxx`. A hidden network stays empty. |
| BLE device name | Kept if it matches a built-in BLE name pattern, otherwise `dev-xxxxxxxx`. |
| BLE service UUIDs, company ids, RSSI, TX power | Kept. |
| Manufacturer payload | First 4 bytes (frame type, length, flags) kept; the rest replaced by hash bytes of the same length. |
| Fast Pair service data | A 3-byte model id is kept; longer data keeps its first byte only. |
| Raw advertising bytes | Dropped. |
| Cell id, LAC, TAC | Hashed to a value in the valid range. MCC, MNC, network type and signal kept. |
| Location | According to the location option; `none` by default. |

Consequences for replay: name / SSID / OUI / service-UUID / company-id detections and
anything that counts or compares devices replay the same. Detections that parse deep into a
manufacturer payload, or that look for specific LAC/TAC values, may not; record unredacted
(and keep the file private) to investigate those. Detections that need service data (standard
tracker frames 0xFCB2 / 0xFEAA, Eddystone) read it from the raw advertising bytes, so they do
not replay from a redacted capture.

A redacted capture still shows which vendors' devices and which known surveillance products
were around, the operator, and when. Treat it as shareable with a developer, not as public.

## Code map

| File | Role |
|------|------|
| `capture/CaptureModels.kt` | Header, event and option types |
| `capture/CaptureCodec.kt` | JSONL encode / decode, whole-file reader |
| `capture/CaptureRedactor.kt` | Keyed-hash redaction |
| `capture/ScanCaptureRecorder.kt` | Bounded writer; `CaptureTaps` (process-wide tap / replay flags) |
| `capture/CaptureReplay.kt` | `CaptureReplayer` (timing), `CaptureRateTracker`, `ReplayMarker`, handler-context conversion |
| `capture/CaptureSummaries.kt` | GNSS / ultrasonic summary records |
| `capture/CaptureStore.kt` | Files in `files/captures/`, export, import, wipe |
| `capture/CaptureControlRepository.kt` | Multi-process DataStore `scan_capture`: requests (UI) and status (service) |
| `capture/ServiceCaptureController.kt` | Runs recording and replay in the `:scanning` process |
| `service/ServiceCaptureHooks.kt` | Conversion of scanner objects to capture events at the tap points |
| `ui/screens/ScanCaptureSection.kt`, `ScanCaptureViewModel.kt` | Test-mode screen section |

Tap points (each is one volatile read when not recording): `processBleScanResult` and
`processWifiScanResults` (`service/ScanningServiceScanResults.kt`), `onLocationUpdated`
(`service/ScanningServicePlatform.kt`), `CellularMonitor.processCellInfoChange`,
`GnssSatelliteMonitor.processGnssStatus`, the spectrum loop of `UltrasonicDetector`.
