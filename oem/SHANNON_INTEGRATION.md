# Shannon Modem Diagnostic Integration Guide

## Overview

Flock-You can read NAS (layer-3) and RRC signalling from Samsung Shannon modems via the
SDM (Samsung Diagnostic Monitor) interface at `/dev/umts_dm0`. The app starts a
diagnostic session limited to NAS and RRC signalling items and decodes the messages
itself, so findings come from the signalling exchange rather than from heuristic
inference. RRC is decoded in part: the LTE messages behind the detections below, and for 5G
only the security mode command.

Code: `app/src/main/java/com/flockyou/shannon/` (`ShannonDiagMonitor.kt`,
`ShannonCapabilityDetector.kt`, `ShannonModemIdentity.kt`, `ShannonReconnectPolicy.kt`,
`ShannonStatusReport.kt`, `ShannonAnomalyRules.kt`, `sdm/`).

**Status: experimental.** The wire format follows SCAT and the parsers are unit
tested, and on the one device tested so far (Pixel 9 Pro XL, app v0.1.1-oem) NAS messages
are decoded when the vendor DM daemon (`dmd`) is stopped. With `dmd` running the two
readers split the stream and the app misses frames. No SDM anomaly rule has fired on
a device yet. Reading the stream costs about 3–5% of one CPU core. See "Known limits".

## Compatible Devices

| Device | SoC | Modem | Baseband version starts with |
|--------|-----|-------|------------------------------|
| Pixel 6 family | Tensor G1 | Exynos Modem 5123 | not checked |
| Pixel 7 family | Tensor G2 | Exynos Modem 5300 | not checked |
| Pixel 8 / 8 Pro (shiba, husky) | Tensor G3 | Exynos Modem 5300 | `g5300` (from public builds, not checked on a device) |
| Pixel 9 family (tokay, caiman, komodo, comet) | Tensor G4 | Exynos Modem 5400 | `g5400` (checked on a Pixel 9 Pro XL) |
| Samsung Galaxy (Exynos) | Exynos variants | Various | not checked |

The app names the modem from the baseband version string (`Build.getRadioVersion()`, the
public API for `gsm.version.baseband`): `g5300...` is an Exynos Modem 5300, `g5400...` a
5400. The device table is only a fallback for when the radio has not reported a version
yet. The kernel driver directory is called `s5300` for both chips; it is a legacy name and
says nothing about the modem in the phone.

If neither source names a modem, `ShannonCapabilityDetector` still accepts a device whose
`ro.hardware.chipname` is `s5123ap` or `s5300ap`, whose `ro.board.platform` starts with
`exynos`, or whose `ro.soc.model` contains `Tensor`. Those fallbacks have not been checked
on a device.

The only device the feature has been tried on is a Pixel 9 Pro XL (see the status note
above). The other rows are untested.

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
   the node's mode (DAC) and the SELinux policy, and both are changed in the device's
   vendor tree (see "Access to the node")
3. **Platform signing and system/priv-app installation**: the app code does not check
   either for this feature; they matter because the example policy grants the platform
   app domains (`platform_app`, and `platform_app_36` on newer Android), which is where a
   platform-signed app runs
4. **Cellular monitoring enabled in the app**: the node is opened only while scanning
   runs with cellular monitoring switched on
5. **The user's "Modem diagnostics (Shannon)" switch** (Settings > Protection > Cellular,
   on by default; shown only on a build with the flag and a phone with a Shannon modem and
   its node): switching it off ends the SDM session and closes the node at once, without
   restarting the service, and switching it on starts it again

## Access to the node

The app opens `/dev/umts_dm0` read-write, writes the SDM session start commands and then
reads frames. The modem sends nothing until a client has written those commands, so
read-only access is not enough: the node opens and stays silent.

`oem/sepolicy/flockyou_shannon.te` is an **example** of the policy. It cannot be copied
into a tree unchanged; three of the five steps have to be produced for the device.

### 1. Give the node its own type

Stock Pixel policy labels the node `radio_device`. That label cannot be opened up to the
app: AOSP's `coredomain.te` has a neverallow that forbids every core domain
(`platform_app` is one) from opening `radio_device`, so such a rule does not compile.
Declare a type for the node instead:

```
type flockyou_shannon_diag_device, dev_type, mlstrustedobject;
```

`mlstrustedobject` is required for the write: the app runs at `s0` plus per-user
categories, the node is `s0`, and MLS only allows writing to a lower-level object when it
is a trusted object.

### 2. Relabel the node (per device)

In the device's vendor `file_contexts`, **replace** the existing `/dev/umts_dm0` entry:

```
/dev/umts_dm0    u:object_r:flockyou_shannon_diag_device:s0
```

### 3. Give the modem services the same access on the new type (per device)

Every vendor service that used the node through its `radio_device` rule loses it with the
relabel, and the modem stops working. For each domain the device's policy allows on
`radio_device:chr_file`, add the identical permissions on the new type. Generate the list
from that device's own compiled policy (its vendor CIL, or
`sesearch -A -t radio_device -c chr_file <policy>`); it differs per device and release. One
Pixel 9 Pro XL image needed 10 such rules. The example file contains none of them on
purpose.

### 4. Allow the app (one rule per platform-app domain)

```
allow platform_app flockyou_shannon_diag_device:chr_file { open read write getattr };
```

No `ioctl`, and nothing extra for `poll()`. Look at the tree's `seapp_contexts`: every
domain that platform-signed apps can be put in needs the rule. On Android 17 an app that
targets an SDK below 37 runs as `platform_app_36`, so that image needs a second rule for
`platform_app_36`. `platform_app` is shared by all platform-signed apps on the image; all
of them get this access.

### 5. Change the node's mode (per device)

Stock `ueventd` creates the node `0660`. An app runs under its own uid, so only the "other"
bits apply and the open fails with `EACCES` whatever SELinux says. In the device's vendor
`ueventd.rc`:

```
/dev/umts_dm0    0666    system    system
```

With `0666` the mode restricts nothing; the SELinux rules are what limit the node to the
modem services and platform-signed apps. No group and no privapp permission is involved.

How one image (ChaOS, a GrapheneOS fork for Pixel 8/9) does it: the type and rules live in
`vendor/google_devices/<device>/sepolicy/vendor/`, the mode in
`vendor/google_devices/<device>/proprietary/vendor/etc/ueventd.rc`, and the modem-service
rules are generated from the device's `sepolicy_ext.cil` at image build time.

### Read-only access

`ShannonCapabilityDetector` requires read **and** write access before the monitor is
started: a node that is readable but not writable is reported as "Access denied" and is
not opened. (Its check is an `access(2)` call, which is a hint, not proof.) If that check
passes and the read-write open is refused all the same, the monitor opens the node
read-only, cannot start a session, and reports "Diagnostic session cannot be started: no
write access to /dev/umts_dm0" (status `NO_WRITE_ACCESS`). It uses any data another
client's session delivers; when nothing has arrived after 10 minutes it closes the node and
tries again 30 minutes later.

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
adb shell getprop gsm.version.baseband  # g5300... (Pixel 8) or g5400... (Pixel 9 family)
adb shell ls -la /dev/umts_dm0          # Should exist
```

### 2. Check access

```bash
adb shell ls -laZ /dev/umts_dm0
# With the policy and mode from "Access to the node":
#   crw-rw-rw- system system u:object_r:flockyou_shannon_diag_device:s0 ... /dev/umts_dm0
# A stock image shows mode 0660 and u:object_r:radio_device:s0; the app then reports "Access denied".
```

A plain `cat /dev/umts_dm0` proves nothing: the modem sends nothing until a client has
written the session start commands, and a `read()` on the node returns 0 bytes when no
frame is queued. It also takes frames away from the app (one receive queue, see "Known
limits").

### 3. Check app status

The Service Health screen has a "Modem diagnostics (Shannon)" row with the other
subsystems. It shows the state in words (table below) and, for a problem state, the
monitor's reason underneath.

For detail, use logcat, tag `ShannonDiagMonitor`. These lines are written at
warning level, so release builds keep them (info and debug lines are stripped from
release builds):

```
SDM session started (NAS and LTE RRC signalling items only)
SDM session open 60s: access=READ_WRITE sessionStarted=true bytes=0 frames=0 corrupt=0 emptyReads=0 refreshes=0
First modem data on this session: <n> bytes, head=<first 16 bytes as hex>
SDM stats: bytes=... frames=... rejected=... lteNas=... nrNas=... gsmUmts=... lteRrc=... (RRC counters) events=... anomalies=... lastNasAgeS=... types=...
SDM session ended: <cause> (access=..., sessionStarted=..., bytes=...)
```

- The `SDM session open` line is written every minute for the first ten lines after
  the monitor starts, then every 15 minutes. `bytes=0` means nothing has arrived;
  `emptyReads` counts reads that found the node readable but empty (another reader
  took the frame).
- `First modem data` appears once per session, with the frame header bytes
  (a frame starts with `7f`).
- `SDM stats` appears with the first decoded frame and then with every `SDM session open`
  line, once at least one frame was decoded or rejected.

States, as shown in the Service Health row. The reason for a non-capturing state is also
logged once under the same tag and reported once as an error of the detector named
"Shannon Diagnostics". The exception is a failed check in `ShannonCapabilityDetector`: the
monitor is then not started, and the only warning-level line is the detector's, under the
tag `ShannonCapability`: `No read+write access to /dev/umts_dm0 (read=... write=...)`.

| Row text | Meaning |
|----------|---------|
| Active | Node open read-write, session start commands written, and the modem has sent data. With a detail line when the vendor log daemon could not be stopped and may be sharing the data |
| Starting | Opening the node, or waiting for the first byte of a new session |
| No data from modem | Session requested, nothing received for 30 s: "Diagnostic session started but the modem sent no data on /dev/umts_dm0. Another client of the node (for example the vendor DM daemon) may be consuming the stream." |
| Access denied | No read and write access to the node: the detector's check failed, or the monitor's own open was refused ("No access to /dev/umts_dm0 (permission denied)"; re-checked every 30 minutes) |
| No write access / Listening read-only | Node open read-only; see "Read-only access". Also shown when the node opened read-write but the start commands could not be written (detail: "The SDM start commands could not be written; listening only.") |
| Reconnecting | The node failed or disappeared; retrying with backoff |
| Modem diagnostic node missing | `/dev/umts_dm0` does not exist |
| No Shannon modem | Not a Shannon/Exynos modem device |
| Off (cellular monitoring disabled) | The user switched cellular monitoring off; the node is not opened |
| Off (turned off in settings) | The user switched "Modem diagnostics (Shannon)" off; the node is not opened. The Cell info page shows "Off" with the detail "Turned off in settings" |
| Not available on this build | Feature flag off: every sideload and system build, or an OEM build without it. Shown in a neutral colour, not as an error |
| Idle | Scanning is not running |

Before starting, `ShannonCapabilityDetector` returns one of: "Feature disabled",
"No Shannon modem", "Device node missing", "Access denied (read and write access to the
node needed)", "Available".

## What It Detects

| Detection | Confidence | Severity | Description |
|-----------|-----------|----------|-------------|
| Null Cipher | 100% | CRITICAL | NAS or RRC Security Mode Command, or an LTE handover, selecting a null cipher (e.g. EEA0) |
| Null Integrity | 90% | HIGH | The same messages selecting null integrity protection |
| IMSI Paging | 85–95% | CRITICAL | Identity Request asking for the IMSI instead of TMSI/GUTI. LOW when the network proves right after a plain LTE request that it holds the SIM key. A second finding, HIGH, when the network refuses or ends the connection within 30 s (LOW on LTE when the tower is not of the SIM's home network) |
| Device Identity Request | 90% | LOW | Identity Request asking for the IMEI / IMEISV before encryption (LTE, 5G) |
| Silent SMS | 85% | HIGH | Type 0 SMS (TP-PID 0x40) in LTE Downlink NAS Transport |
| Forced 2G | 85% | HIGH | LTE connection released with a redirect to 2G, or handed over to it; MEDIUM for a voice-call fallback |
| Legacy Priority | 80–85% | HIGH (2G) / MEDIUM (3G) | LTE cell broadcasting a 2G or 3G reselection priority at or above its own |
| No Reselection Info | 70% | LOW | LTE cell that schedules no reselection information (SIB3) |
| Auth Anomaly | 60% | MEDIUM | Authentication Request with malformed RAND/AUTN |

The exact rules and ratings are in `ShannonAnomalyRules.kt`. The forced-2G, legacy-priority and
no-reselection rows read LTE RRC and share the `SDM_FORCED_2G` toggle. Downgrades to 2G are also
detected by the normal cellular monitor from the serving-cell technology.

Each finding becomes a cellular detection (detection methods `SDM_NULL_CIPHER_DETECTED`,
`SDM_IMSI_PAGING_DETECTED`, `SDM_SILENT_SMS_DETECTED`, `SDM_FORCED_2G_DETECTED`, `SDM_AUTHENTICATION_ANOMALY`),
subject to the matching `SDM_*` toggles in the cellular detection settings, and, when
automation broadcasts are enabled, a `com.flockyou.SHANNON_SDM_ANOMALY` broadcast.

For security-protected NAS messages the inner message is decoded only if the modem logs
it deciphered; whether it does has not been confirmed on a device.

## Graceful Degradation

The Shannon diagnostic feature is designed to degrade gracefully:

- **Sideload/System builds**: Feature flag is `false`, code is present but never executes;
  Service Health says "Not available on this build"
- **OEM build on Qualcomm device**: `ShannonCapabilityDetector` returns `NO_SHANNON_MODEM`
- **OEM build without read and write access**: `ACCESS_DENIED` from the detector; the
  monitor is not started. If the detector's check passes and the open is still refused,
  the monitor reports access denied (or `NO_WRITE_ACCESS` for a read-only open) once and
  re-checks every 30 minutes
- **Device node disappears or a read fails at runtime**: the monitor reconnects with
  exponential backoff (5 s, 10 s, 20 s ... up to 15 minutes) for as long as it is
  started; it never gives up. Airplane mode off, a SIM state change or a radio service
  state change asks for an earlier attempt (at most one per minute while reconnecting,
  one per 5 minutes in the access and no-data states)
- **Stream kept alive by repeating the item selections**: an Exynos Modem 5400 sends
  what it has logged only in answer to an item selection, then nothing more. Measured on
  a Pixel 9 Pro XL (ChaOS 2026121520, app 0.1.16, December 2026): a session left alone
  delivered under 1 MB in the first seconds and then no byte for minutes, across an
  airplane-mode cycle and a forced loss of service, so NAS events after start-up were
  never seen. With the five selections written again every 10 to 20 s, each write was
  answered within about 0.1 s and the NAS messages of the airplane cycle arrived (about
  35 KB/s on average at 20 s). The app therefore writes the selections again whenever a
  session it started has been silent for 10 s (`refreshes=` in the progress line). Six
  refreshes in a row without a single byte end the session ("the modem stopped answering
  item selections") and it is started again with the usual backoff, so a dead session
  no longer shows as Active. A session that never delivered a byte is restarted after 5 s
  instead, as "No data from modem". The modem keeps records while it is not asked: with a 120 s
  gap and an airplane-mode cycle inside it, the attach messages arrived with the next
  selection, about 100 s late (how much it keeps beyond that was not measured). So a
  message is seen at most one refresh interval late in normal running, but the first
  burst after a restart or a stalled refresh can carry older history, and rules that
  time by arrival see it as new. Verified with this change on the same phone: five
  minutes, six refreshes a minute, no restart, NAS of an airplane cycle decoded, the
  scanning process at about 13% of one core. Not known: whether a dedicated flush
  command exists, and why the continuous stream measured with app v0.1.1 (below, trace
  records included) no longer occurs.
- **Session open but silent**: reported once after 30 seconds. A session this app started
  that never delivered a byte ends with its sixth unanswered refresh (about 70 s) and is
  started again; a node that is only listened to is closed after 10 minutes. Silence after data has
  arrived is treated as an idle radio and left alone
- **Standard cellular detection continues independently** -- Shannon is additive, never replaces

## Known limits

- **One receive queue per node.** A `read()` on `/dev/umts_dm0` does not block: the
  driver returns 0 when no frame is queued, and the node has one receive queue shared by
  every process that has it open. Each frame goes to whichever reader takes it first.
  The app therefore waits with `poll()`, treats an empty read as "no data yet", and
  counts readable-but-empty reads (`emptyReads`).
- **Vendor DM daemon.** `dmd` must not run while the app monitors, or the two readers split the
  stream and the app misses frames. Measured on a Pixel 9 Pro XL (Exynos 5400, ChaOS
  userdebug build, app v0.1.1-oem; node `crw-rw-rw- system:system`, SELinux type
  `chaos_shannon_diag_device`):
  - `dmd` stopped: 14.1 MB / 16,858 frames in the first 60 s, about 315 KB/s afterwards;
    in 15 minutes 431,215 frames, none rejected, 8 LTE NAS and 8 NR NAS messages and
    4 events decoded, no anomaly; the stream continued across an airplane-mode cycle.
    CPU of the scanning process, measured over 60 s (app v0.1.1-oem): 23–25% of one
    core with Shannon reading, about 20% with it off, so the stream costs about 3–5%
    of a core. The 20% baseline is the rest of scanning, not Shannon.
  - `dmd` running: 6.5 MB / 5,083 frames at 60 s, 15.1 MB / 13,512 frames at 181 s
    (about 83 KB/s), no corrupt frame, `emptyReads=4`. The app sees roughly a third to
    a half of the frames and can miss NAS messages. NAS decoding was not measured in
    this state.
  - The zero bytes seen with app v0.0.16 came from its start sequence, not from `dmd`.

  What the app does (`ShannonModemLogDaemon.kt`): when the monitor starts it sets
  `persist.chaos.dmd` to `0`, after storing the earlier value, and puts that value back
  when the user switches modem diagnostics or cellular monitoring off (`1` when the
  property was never set). Stopping the scan alone does not bring `dmd` back. Where the
  property cannot be set, monitoring goes on and the status says the data may be shared.
  On an image built with `DMD=0` and the property unset, switching the feature off
  therefore starts `dmd`.

  How ChaOS stops it: `vendor/chaos/init/chaos_dmd.rc` (on `/product`) has init triggers
  on the property `persist.chaos.dmd`: `0` stops the DM daemon now and after every boot,
  `1` starts it. Images built with `DMD=0` (`remote/dmd.sh`) also mark the vendor service
  `disabled`, so it never starts unless `persist.chaos.dmd=1`. ChaOS policy lets
  `adb shell` and platform-signed apps set the property, on user builds too. The
  triggers have to live on `/product`: vendor init rejects triggers on a system property
  that is not exported to it. Stock Pixel firmware has no such switch.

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
| `0x02` (LTE) | `0x52` | LTE RRC message (`LteRrcParser.kt`, `LteRrcSysInfo.kt`) |
| `0x01` (common) | `0x09` | 5G NR NAS signalling |
| `0x01` (common) | `0x08` | 5G NR RRC (`NrRrcParser.kt`; not in SCAT) |
| `0x01` (common) | `0x03` | 2G/3G layer-3 signalling (MM, GSM RR) |
| `0x01` (common) | `0x06` | The same, split into chunks |

Session start (`SdmCommands.startSequence()`, group `0x00` control): control stop, control
start with the bytes `00 6F 6F 47` (the vendor daemon's value; SCAT uses `0x41414141`),
update period, one item selection each for the common / LTE / HSPA / EDGE / CDMA groups
with only the items above switched on, stop traces and ILM, switch the TCP/IP dump off. No user-plane traffic is requested. On stop the app sends control stop and
closes the node.
