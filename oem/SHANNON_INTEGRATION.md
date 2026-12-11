# Shannon Modem Diagnostic Integration Guide

## Overview

Flock-You can read NAS (layer-3) signalling from Samsung Shannon modems via the
SDM (Samsung Diagnostic Monitor) interface at `/dev/umts_dm0`. The app starts a
diagnostic session limited to NAS signalling items and decodes the messages
itself, so findings come from the signalling exchange rather than from heuristic
inference. RRC is not requested and not decoded.

Code: `app/src/main/java/com/flockyou/shannon/` (`ShannonDiagMonitor.kt`,
`ShannonCapabilityDetector.kt`, `ShannonReconnectPolicy.kt`, `sdm/`).

**Status: experimental.** The wire format follows SCAT and the parsers are unit
tested, but on the device tested so far (Pixel 9 Pro XL) the app has received zero
bytes while the vendor DM daemon (`dmd`) is running; that is unresolved. See
"Known limits".

## Compatible Devices

| Device | SoC | Shannon Modem | Chipname matched by the app |
|--------|-----|---------------|-----------------------------|
| Pixel 6/6 Pro | Tensor G1 | Shannon 5123 | s5123ap |
| Pixel 7/7 Pro | Tensor G2 | Shannon 5300 | s5300ap |
| Pixel 8/8 Pro | Tensor G3 | Shannon 5400 | s5400 |
| Pixel 9/9 Pro | Tensor G4 | Shannon 6000 | s6000 |
| Samsung Galaxy (Exynos) | Exynos variants | Various | exynos* |

The app decides from system properties (`ShannonCapabilityDetector`): `ro.hardware.chipname`
is one of `s5123ap`, `s5300ap`, `s5400`, `s6000`; or `ro.board.platform` starts with
`exynos`; or `ro.soc.model` contains `Tensor`. The modem names in the table are not
checked by the app.

Qualcomm-based devices (most US Samsung Galaxy models) use Qualcomm modems and
are **not compatible** with this feature. The app detects this and does not start
Shannon diagnostics.

## Requirements

1. **OEM build**: Shannon diagnostics requires `FEATURE_SHANNON_DIAG_ENABLED=true`,
   which only the OEM flavor can set (from `OEM_FEATURE_SHANNON_DIAG_ENABLED`, default
   `true`); the sideload and system flavors fix it to `false`
2. **Read and write access to `/dev/umts_dm0`** for the app's UID and SELinux domain.
   The modem sends nothing until a client writes the SDM session start commands, so
   read access alone is not enough (see "Read-only access" below). Both layers count:
   the node's owner / mode (DAC) and the SELinux policy
3. **Platform signing and system/priv-app installation**: the app code does not check
   either for this feature; they matter because the example policy below grants the
   `platform_app` domain, which is where a platform-signed app runs
4. **Cellular monitoring enabled in the app**: the node is opened only while scanning
   runs with cellular monitoring switched on

## SELinux Setup

### 1. Add the policy file

Copy `oem/sepolicy/flockyou_shannon.te` to your device tree:

```
device/<vendor>/<device>/sepolicy/flockyou_shannon.te
```

The file as shipped grants `platform_app` **read-only** access
(`chr_file { open read getattr }`). That is not sufficient to capture: the app also
has to `write` the session start commands. Add `write` to the rule (or to your own
app-domain rule) if you want the app to start the session itself. The app uses
`open`, `read`, `write` and `poll()` on the node; it issues no ioctl.

### 2. Add file_contexts entry

Add to `device/<vendor>/<device>/sepolicy/file_contexts`:

```
/dev/umts_dm0    u:object_r:umts_dm0_device:s0
```

If the device tree already labels the node, reuse that label instead of defining
`umts_dm0_device` again.

### 3. Make the node accessible to the app's UID

SELinux is not the only gate. The node is normally owned by the radio stack with a
mode that excludes app UIDs, and an app has no supplementary group for it. On the
Pixel 9 Pro XL image used for testing, the node had to be made world-readable and
world-writable (mode `0666`) and given its own SELinux type, so that the SELinux rule
is what limits access. How the mode is set (ueventd rule, init) is up to the image.

### 4. Include in build

Add to `device/<vendor>/<device>/BoardConfig.mk`:

```makefile
BOARD_SEPOLICY_DIRS += device/<vendor>/<device>/sepolicy
```

### Read-only access

If the node can be opened for reading but not for writing, the app opens it
read-only, cannot start a session, and reports "Diagnostic session cannot be started:
no write access to /dev/umts_dm0" (status `NO_WRITE_ACCESS`). It keeps the node open
and uses any data another client's session delivers, and re-checks every 30 minutes.

## Build Configuration

### Enable (default)

```properties
OEM_FEATURE_SHANNON_DIAG_ENABLED=true
```

### Disable

```bash
./gradlew assembleOemRelease -POEM_FEATURE_SHANNON_DIAG_ENABLED=false
```

## Verification

### 1. Check device compatibility

```bash
adb shell getprop ro.hardware.chipname  # s5123ap, s5300ap, s5400 or s6000 (or see the other properties above)
adb shell ls -la /dev/umts_dm0          # Should exist
```

### 2. Check access

```bash
adb shell ls -laZ /dev/umts_dm0
# Shows owner, mode and label, e.g. u:object_r:umts_dm0_device:s0
```

A plain `cat /dev/umts_dm0` proves nothing: the modem sends nothing until a client has
written the session start commands, and a `read()` on the node returns 0 bytes when no
frame is queued.

### 3. Check app status

The reliable source is logcat, tag `ShannonDiagMonitor`. These lines are written at
warning level, so release builds keep them (info and debug lines are stripped from
release builds):

```
SDM session started (NAS signalling items only)
SDM session open 60s: access=READ_WRITE sessionStarted=true bytes=0 frames=0 corrupt=0 emptyReads=0
First modem data on this session: <n> bytes, head=<first 16 bytes as hex>
SDM stats: bytes=... frames=... rejected=... lteNas=... nrNas=... gsmUmts=... events=... anomalies=...
SDM session ended: <cause> (access=..., sessionStarted=..., bytes=...)
```

- The `SDM session open` line is written every minute for the first ten lines after
  the monitor starts, then every 15 minutes. `bytes=0` means nothing has arrived;
  `emptyReads` counts reads that found the node readable but empty (another reader
  took the frame).
- `First modem data` appears once per session, with the frame header bytes
  (a frame starts with `7f`).
- `SDM stats` appears with the first decoded frame and then at most every 15 minutes,
  and only once at least one frame was decoded or rejected.

States of the monitor. The reason for a non-capturing state is logged once under the
same tag and reported once as an error of the detector named "Shannon Diagnostics":

| State | Meaning |
|-------|---------|
| `ACTIVE` | Node open read-write; session start commands written |
| `READ_ONLY` / `NO_WRITE_ACCESS` | Node open read-only; see "Read-only access" |
| `NO_DATA` | Session requested, nothing received for 30 s: "Diagnostic session started but the modem sent no data on /dev/umts_dm0. Another client of the node (for example the vendor DM daemon) may be consuming the stream." |
| `RECONNECTING` | The node failed or disappeared; retrying with backoff |
| `UNAVAILABLE` | No Shannon modem, node missing, or no read access ("No access to /dev/umts_dm0 (permission denied)") |

Before starting, `ShannonCapabilityDetector` returns one of: "Feature disabled",
"No Shannon modem", "Device node missing", "Access denied (SELinux)" (the node exists
but is not readable), "Available".

## What It Detects

| Detection | Confidence | Severity | Description |
|-----------|-----------|----------|-------------|
| Null Cipher | 100% | CRITICAL | Security Mode Command selecting a null cipher (e.g. EEA0) |
| IMSI Paging | 85% | CRITICAL | Identity Request asking for the IMSI instead of TMSI/GUTI |
| Silent SMS | 85% | HIGH | Type 0 SMS (TP-PID 0x40) in LTE Downlink NAS Transport |
| Auth Anomaly | 60% | MEDIUM | Authentication Request with malformed RAND/AUTN |

Forced 2G redirect is **not** detected on this path: it is an RRC procedure, and RRC is
neither requested from the modem nor decoded. The `SDM_FORCED_2G` pattern and anomaly
type exist but nothing produces them. Downgrades to 2G are still detected by the
normal cellular monitor from the serving-cell technology.

Each finding becomes a cellular detection (detection methods `SDM_NULL_CIPHER_DETECTED`,
`SDM_IMSI_PAGING_DETECTED`, `SDM_SILENT_SMS_DETECTED`, `SDM_AUTHENTICATION_ANOMALY`),
subject to the matching `SDM_*` toggles in the cellular detection settings, and, when
automation broadcasts are enabled, a `com.flockyou.SHANNON_SDM_ANOMALY` broadcast.

For security-protected NAS messages the inner message is decoded only if the modem logs
it deciphered; whether it does has not been confirmed on a device.

## Graceful Degradation

The Shannon diagnostic feature is designed to degrade gracefully:

- **Sideload/System builds**: Feature flag is `false`, code is present but never executes
- **OEM build on Qualcomm device**: `ShannonCapabilityDetector` returns `NO_SHANNON_MODEM`
- **OEM build without read access**: Returns `ACCESS_DENIED`
- **OEM build with read-only access**: `NO_WRITE_ACCESS`, reported once, re-checked every 30 minutes
- **Device node disappears or a read fails at runtime**: the monitor reconnects with
  exponential backoff (5 s, 10 s, 20 s ... up to 15 minutes) for as long as it is
  started; it never gives up. Airplane mode off, a SIM state change or a radio service
  state change asks for an earlier attempt (at most one per minute while reconnecting,
  one per 5 minutes in the access and no-data states)
- **Session open but silent**: reported once after 30 seconds; a session that never
  delivered a byte is closed and started again after 10 minutes. Silence after data has
  arrived is treated as an idle radio and left alone
- **Standard cellular detection continues independently** -- Shannon is additive, never replaces

## Known limits

- **One receive queue per node.** A `read()` on `/dev/umts_dm0` does not block: the
  driver returns 0 when no frame is queued, and the node has one receive queue shared by
  every process that has it open. Each frame goes to whichever reader takes it first.
  The app therefore waits with `poll()`, treats an empty read as "no data yet", and
  counts readable-but-empty reads (`emptyReads`).
- **Vendor DM daemon.** On a Pixel 9 Pro XL, with the node world-readable/writable under
  its own SELinux type, the app has so far received zero bytes while the vendor DM
  daemon (`dmd`) is running. Unresolved; no frame has been decoded on that device.

## SDM Wire Format Reference

Based on [SCAT](https://github.com/fgsect/scat) by FGSect (TU Berlin); implemented in
`shannon/sdm/SdmFrameParser.kt`, `SdmCommands.kt` and `SdmSignaling.kt`.

Frame, all integers little-endian:

```
0x7F | length1:2 | zero:1 | length2:2 | stamp:2 | direction:1 | group:1 | command:1 | timestamp:4 | payload | 0x7E
```

- Start marker `0x7F`, end marker `0x7E`. There is **no byte stuffing**: both values occur
  freely inside the payload, so frames are delimited by the length fields and the markers
  only confirm them
- `length2` = payload length + 11, `length1` = `length2` + 3; the end marker sits
  `length1 + 1` octets after the start marker
- `direction` is the IPC command type: `0xA0` (DM) or `0xA1` (CT)
- `group`: low five bits are the command group, top three bits the radio (SIM) index
- `timestamp`: microseconds since modem boot, wraps at 2^32

Records the app selects and decodes (group / command):

| Group | Command | Content |
|-------|---------|---------|
| `0x02` (LTE) | `0x5A` | LTE NAS EMM message |
| `0x01` (common) | `0x09` | 5G NR NAS signalling |
| `0x01` (common) | `0x03` | 2G/3G layer-3 signalling (MM, GSM RR) |
| `0x01` (common) | `0x06` | The same, split into chunks |

Session start (`SdmCommands.startSequence()`, group `0x00` control): control start with
the magic `0x41414141`, update period, deselect all items in the common / LTE / EDGE /
HSPA / CDMA groups, select the four items above, stop traces and ILM, switch the TCP/IP
dump off. No user-plane traffic is requested. On stop the app sends control stop and
closes the node.
