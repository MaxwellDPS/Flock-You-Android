# WiFi monitor-mode daemon contract (v1)

Flock-You can read raw 802.11 frames when the OS image ships a small sniffer daemon. The app
side lives in `app/src/main/java/com/flockyou/scanner/monitor/`; this file is the contract
the OS side has to meet. Nothing here is available on sideload or stock system installs.

Capture only receives. The daemon also has one transmit command (`ACTION`, below). The app
uses it for one thing, the WiFi presence check, and only behind the active-probe
authorization gate described there.

The daemon is `vendor/chaos/wifimon` in the ChaOS tree. First target is the Pixel 9 family
(BCM4390, monitor mode through the stock firmware). Pixel 8 firmware appears to have no
monitor mode and is expected to answer `ERR unsupported`.

## Why a daemon

An app process cannot open a packet socket (no `CAP_NET_RAW`) and cannot switch the WiFi
chip to monitor mode. A platform signature does not change that. The daemon owns both and
hands the app a byte stream over a local socket.

## Socket

| Item | Value |
|------|-------|
| Path | `/dev/socket/chaos_wifi_monitor` (app opens it as `LocalSocketAddress("chaos_wifi_monitor", RESERVED)`) |
| Type | `SOCK_STREAM`, created by init for the daemon's service |
| DAC | `0666`; apps run under their own uid, so SELinux decides (same approach as `/dev/umts_dm0`) |
| SELinux | own socket type; `connectto` / `write` only for the platform app domains from `seapp_contexts` (`platform_app`, `platform_app_36`, ...) |
| Clients | one at a time; a second client gets `ERR busy` |

No network socket, no Binder service, no Android permission. If the socket file is missing
the app reports "not available on this image" and keeps normal WiFi scanning.

## Handshake

ASCII lines, `\n` terminated, at most 512 bytes each. The client speaks first.

```
C: HELLO 1
S: OK 1 iface=<name> bands=2g,5g inject=0 action=1
```

`bands` lists what the chip can tune in monitor mode (6 GHz is not offered at present; a
6 GHz frequency in `START` / `HOP` gets `ERR badarg channels`). `inject` is `0` in v1.
`action=1` means the `ACTION` command exists. Unknown
`key=value` pairs must be ignored by both sides. Any failure is one line and then close:

```
S: ERR <code> <free text>
```

Codes: `busy`, `unsupported` (chip or firmware has no monitor mode: a structural failure
only; a channel with nothing on the air is not `unsupported`, the session stays up), `version`, `badarg`,
`internal` (for example the WiFi framework could not be switched off). The app treats
`unsupported` and `version` as permanent, `busy` as "ask again in a minute" and the rest as
faults to retry with backoff.
The ChaOS daemon answers `internal` when monitor mode fails to start for the first time (it may
be a passing fault) and `unsupported` from the second failure in a row until the next boot.

## Start

```
C: START channels=2412,2437,2462,5180 dwell_ms=500 snaplen=2048
S: OK
S: <pcap stream, until the connection closes>
```

- `channels`: centre frequencies in MHz, 20 MHz width. Empty (`channels=`) means the
  daemon's default hop list: 2.4 GHz channels 1-13 and every 20 MHz 5 GHz channel 36-165.
  The app never sends the empty list. It sends its own hop plan (`MonitorHopPlan`: four
  rounds over the busy channels, then one over every channel; a channel listed more than
  once is visited more often, at most 64 entries), or one frequency (2437 or 5180) when the
  user picked a single channel.
- `dwell_ms`: time per channel, 50..5000. The app sends 500 by default; the user can choose
  250, 500, 1000 or 2000. A changed dwell or channel setting closes the session and starts
  a new one.
- `snaplen`: bytes kept per frame including the radiotap header, 128..4096.
  The app sends 2048 so beacons and probe responses arrive whole: with 256, long beacons
  lost their RSN element and trailing vendor elements. A beacon that is still cut off and
  has the privacy bit set is reported as encrypted with an unknown scheme (`[RSN?]`), not WEP.
- On `START` the daemon takes the chip from the WiFi framework and enters monitor mode: it
  saves the WiFi and scan-always state, switches both off, and restores them later. The app
  never toggles WiFi itself. WiFi connectivity stops; scanning has priority over WiFi data.

## Stream

A standard pcap stream: 24-byte global header, then records with 16-byte headers.

- Magic `0xa1b2c3d4` (microseconds) or `0xa1b23c4d` (nanoseconds), either byte order.
- Link type `127` (`LINKTYPE_IEEE802_11_RADIOTAP`). Anything else is rejected by the app.
- Radiotap fields the app needs: Flags, Channel, dBm Antenna Signal. Others are skipped.
- Frames with a bad FCS: drop them, or set the radiotap `BAD_FCS` flag (the app drops them).
- The daemon should not deliver data-frame bodies. Only the 802.11 header of data frames is
  used; management and control frames are needed whole (up to `snaplen`).
- If the client is slow the daemon drops frames. It must never block the driver.

So the simplest daemon is "set monitor mode, hop channels, `tcpdump -i <iface> -U -w -` into
the socket", and any laptop capture with radiotap headers is a valid test input for the app.

## Commands while streaming

Fire and forget, no reply (the stream is binary). The radiotap Channel field shows the app
what the daemon actually did.

```
C: HOP channels=<list> dwell_ms=<n>     replace the hop list
C: LOCK freq=<MHz>                      stay on one channel
C: STOP                                 same as closing the connection
C: STOP wifi=on                         leave monitor mode and switch station WiFi on
```

`STOP wifi=on` is for the user asking for WiFi back: the daemon tears monitor mode down and
enables WiFi itself, whatever the state before `START` was (on ChaOS: interface up and WiFi
enabled about 4 s later). A daemon that does not know the argument matches the `STOP`
prefix and restores the earlier state, so the app sends it to every daemon.

Of `HOP`, `LOCK` and `STOP` the app sends only `STOP wifi=on` (it also sends `HELLO`,
`START` and, for the presence check, `ACTION`). Every other stop is a closed socket:
`WifiMonitorModeScanner.stop()` closes it without a `STOP` line. A daemon must therefore
treat a closed connection as `STOP`.

## When the app captures

The user's switch ("Raw Wi-Fi frame capture (monitor mode)", on by default and in no
preset) only allows capture. With it on, and scanning and
WiFi scanning on in the app (`WifiMonitorAutoPolicy`, `service/WifiMonitorAutoMode.kt`):

- **Enter**: WiFi has not been connected (off, or on without a network) for 30 s without a
  break. Then the app connects and sends `START`. A connected WiFi is never interrupted.
- **Stay**: the WiFi framework going off after `START`, and coming back for a moment when a
  session ends, is the daemon's doing and is ignored (WiFi-switch events within 45 s of a
  session end are not taken as the user's; the daemon may toggle WiFi again at 15 s and
  once more after that when the interface does not come up).
- **Leave**: the user switches WiFi on (`WIFI_STATE_CHANGED` to enabling / enabled while
  streaming), or presses "Use WiFi" on the notification. The app sends `STOP wifi=on`, also
  while `START` is still being answered, and keeps the connection open until the daemon
  closes it (at most 40 s). A daemon must still read what is left in the socket before it
  treats a hang-up as a plain stop. The app never toggles WiFi itself.
- **After leaving** capture is not entered again while WiFi stays on. It is armed again
  when WiFi connects and later disconnects, or when the user switches WiFi off (30 s wait
  again). Turning the switch off closes the socket (plain stop).
- While the chip is in monitor mode an ongoing, silent notification says so and carries
  the "Use WiFi" button; it goes away when capture ends.

App-side timing (`WifiMonitorModeScanner`, `MonitorReconnectTracker`): the handshake must
be answered within 30 s. A daemon that exits closes the socket, which the app sees at
once. After a failure it reconnects, with a backoff from 2 s doubling to 5 minutes that
resets once frames arrive.

Silence while streaming: platform WiFi scans are off while the daemon holds the chip, so a
capture that delivers nothing leaves the phone blind to WiFi. After 60 s without a single
frame the app closes the session (a plain stop) and reconnects once after 2 s. If that
session is silent too, the app stays disconnected for 5 minutes, so the chip is back with
WiFi and platform scans run, and then tries monitor mode again; while sessions keep ending
in silence that pause doubles up to 30 minutes. The count of silent sessions is cleared
only when frames are still arriving more than 60 s into a session, not by the first frames
(a capture can deliver a few frames and then go dead). Truly empty air takes the same path:
a session with the tap open and nothing on the air is valid for the daemon, and the app
answers it with the same fallback. The pause only helps when platform scans can run:
45 s into it (the daemon has restored WiFi by then) the app checks that WiFi or "WiFi
scanning" is on, and if neither is, it tries monitor mode again at once instead of waiting
(logged once). A missing
daemon, a permission denial, `ERR unsupported` and a protocol version mismatch are reported
once and re-checked every 30 minutes; `ERR busy` every 60 s.

## Stop and fail-safe

When the client sends `STOP`, closes the socket or dies, and when the daemon itself is
restarted, the daemon must leave monitor mode and give the chip back to the WiFi framework
in the state it was in before `START` (WiFi on stays on). A crashed app must never leave the
phone without WiFi.

## Switching it on for a test

The switch is in Settings > Protection > Wi-Fi (OEM builds with
`OEM_FEATURE_WIFI_MONITOR_ENABLED`). For a test it can also be set from the adb shell:

```
adb shell am broadcast -a com.flockyou.SET_WIFI_MONITOR --ez enabled true -p com.flockyou
```

The receiver (`WifiMonitorShellReceiver`, OEM flavor only) requires the sender to hold
`android.permission.DUMP`, which the shell and the system have and no installed app can
get. It writes the `enableWifiMonitorMode` setting and nothing else; scanning must be
running, WiFi scanning must be enabled in the app and WiFi must have been unconnected for
30 s (see "When the app captures") for capture to start
(`service/WifiMonitorSubsystem.kt`, `updateWifiMonitorCapture`). `--ez enabled false` switches it off again.

## ACTION (transmits)

```
C: ACTION freq=<MHz> dst=<unicast mac> body=<hex>
S: OK acked=0|1
```

ACTION rules (enforced by the daemon): body is a public action frame (first byte 0x04, at
most 1024 bytes) to a unicast address; one frame per second; only when no capture runs and
Wi-Fi is on; never retried. The frame's source address is the Wi-Fi station interface's
current address, the same randomized address Android uses on that interface (per network
when connected). The daemon refuses (`ERR unavailable station address is not randomized`)
rather than send the factory address. The daemon cannot set a fresh random address per frame
without taking Wi-Fi down. No transmission on the DFS channels 5260-5720 MHz or on
2467-2484 MHz (`ERR badarg`), whether or not an access point has been heard there.
`OK acked=1` means the target ACKed the frame; `acked=0` means it did not, or the firmware
did not send it.

Other replies: `ERR ratelimit`, `ERR unavailable` (WiFi off or capture running),
`ERR internal no tx status` when the driver reports nothing within 1.5 s. No reply signal
strength is available. Every frame is logged by the daemon with the destination cut to its
first three octets. Not yet verified on air that the driver keeps the station address as the
frame's source.

### How the app uses it: the WiFi presence check

One use only: the user opens a stored WiFi detection and taps "Check if this device is
present (sends one WiFi frame)". The app sends one frame to that device's address and shows
"acknowledged", "not acknowledged" or "could not send" with the reason. Not device-tested yet.

- **Frame body** (`scanner/monitor/PublicActionFrames.kt`, sources cited there): an
  unsolicited GAS Initial Response, 13 bytes, always the same:
  `04 0b 00 3b 00 00 00 6c 02 7f 00 00 00` (public action, GAS initial response, dialog
  token 0, status 59 "advertisement protocol not supported", no comeback delay, ANQP
  advertisement protocol element, empty response). It is the answer half of an exchange, so
  a device with no matching query outstanding has nothing to do with it beyond the
  MAC-layer acknowledgement. Some stacks return an action frame they do not implement with
  the category's top bit set; that is the only other thing a receiver may send. No vendor
  OUI is used.
- **Who sends**: the scanning service (`service/ActiveConfirmController.kt`), because the
  daemon serves one client and capture is that client in the same process. The UI process
  only writes a request (a detection id) into a multi-process DataStore; the service takes
  the address from its own detection store and the frequency from where it last heard that
  address.
- **Gate** (`scanner/probes/ActiveConfirmGate.kt`, evaluated in the service for every
  request, with settings read fresh, and again after `HELLO` directly before `ACTION`): the
  build has `OEM_FEATURE_WIFI_MONITOR_ENABLED`; scanning is running; active probes are
  switched on; the Digital probe category is on; an authorization note with a timestamp
  exists, passes its integrity check and has not expired; a per-probe consent list, if one is recorded, names
  `wifi_presence_check`; with a geofence, a location fix at most 2 minutes old lies inside
  it (no fix = refused); the daemon said `action=1`.
- **One frame per tap**: no retry on `acked=0`, on `ERR` or on a lost connection. A request
  id is taken once, recorded before sending, so a service restart cannot repeat it. Requests
  older than 30 s are dropped.
- **Pace**: at most one frame every 5 s, and one device at most once a minute. Both marks
  are stored (address as a digest) before the frame is requested, so ending the scanning
  process does not reset them. A clock set backwards keeps the limiter shut.
- **Destination**: a unicast address of a stored WiFi detection. Group addresses and test
  data are refused.
- **Channel**: the one the device was last heard on, and only if that was within the last
  2 minutes (monotonic clock); otherwise "The device has not been seen in the last 2
  minutes; its channel is not known". The app refuses the daemon's no-transmit ranges up
  front (allowed: 2412-2462, 5180-5240, 5745-5825 MHz).
- **Source address**: as in the ACTION rules above. `ERR unavailable station address is not
  randomized` is shown as "The phone's WiFi address is not randomized, so nothing was sent".
- **"Not acknowledged"** is shown as: no acknowledgement was heard; the device may be out of
  range, asleep or on another channel, or the phone's chip may not have sent the frame; it
  does not show that the device is absent.
- **With capture running**: the service stops capture (the daemon then restores WiFi), waits
  up to 10 s for WiFi to be on, sends, and lets capture resume. The hold on capture has a
  30 s deadline, so capture comes back even if something goes wrong in between. For the
  daemon this means: a new client connects about 1 s after the capture client closed and
  sends `HELLO` then `ACTION`; `ERR busy` or `ERR unavailable` at that point is shown to the
  user as "could not send" and is not retried.
- **Capability check**: when the user's settings would allow it and capture is not
  connected, the service connects, sends `HELLO` only and closes, at most every 10 minutes,
  to learn `action=`.
- **Banner**: while the gate is open the scanning notification starts with "Active confirm
  on: this phone can send a WiFi frame", and the screen with the action shows a banner. Both
  follow the service's own gate state.
- **Result**: noted on the detection as one pattern line ("Presence check: acknowledged,
  ..."). Threat level and score are not changed.

The adb receiver (`com.flockyou.SET_WIFI_MONITOR`) only writes the capture switch; it cannot
cause a frame.

## Not available

Raw frame injection (unicast RTS, null-data probes): `inject=0`. The stock Broadcom firmware
does not accept arbitrary frames from the host.
