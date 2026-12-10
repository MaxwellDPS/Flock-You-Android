# WiFi monitor-mode daemon contract (v1)

Flock-You can read raw 802.11 frames when the OS image ships a small sniffer daemon. The app
side lives in `app/src/main/java/com/flockyou/scanner/monitor/`; this file is the contract
the OS side has to meet. Nothing here is available on sideload or stock system installs.

The app only receives. The daemon also has one transmit command (`ACTION`, below); the app
does not use it yet, and when it does it will sit behind the active-probe authorization gate.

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

Codes: `busy`, `unsupported` (chip or firmware has no monitor mode), `version`, `badarg`,
`internal` (for example the WiFi framework could not be switched off). The app treats
`unsupported` and `version` as permanent, `busy` as "ask again in a minute" and the rest as
faults to retry with backoff.

## Start

```
C: START channels=2412,2437,2462,5180 dwell_ms=250 snaplen=256
S: OK
S: <pcap stream, until the connection closes>
```

- `channels`: centre frequencies in MHz, 20 MHz width. Empty (`channels=`) means the
  daemon's default hop list: 2.4 GHz channels 1-13 and every 20 MHz 5 GHz channel 36-165.
  The app sends the empty list.
- `dwell_ms`: time per channel, 50..5000.
- `snaplen`: bytes kept per frame including the radiotap header, 128..4096.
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
```

## Stop and fail-safe

When the client sends `STOP`, closes the socket or dies, and when the daemon itself is
restarted, the daemon must leave monitor mode and give the chip back to the WiFi framework
in the state it was in before `START` (WiFi on stays on). A crashed app must never leave the
phone without WiFi.

## Switching it on for a test

Until the settings screen has the switch, the OEM build takes it from the adb shell:

```
adb shell am broadcast -a com.flockyou.SET_WIFI_MONITOR --ez enabled true -p com.flockyou
```

The receiver (`WifiMonitorShellReceiver`, OEM flavor only) requires the sender to hold
`android.permission.DUMP`, which the shell and the system have and no installed app can
get. It writes the `enableWifiMonitorMode` setting and nothing else; scanning must be
running for capture to start. `--ez enabled false` switches it off again.

## ACTION (transmits; not used by the app yet)

Only when not streaming, and only with WiFi on:

```
C: ACTION freq=<MHz> dst=<unicast mac> body=<hex>
S: OK acked=0|1
```

One public action frame (`body[0]` must be `0x04`, at most 1024 bytes) sent off-channel
through the normal firmware, from the phone's current WiFi address. `acked` says whether the
addressed device acknowledged it, which any powered WiFi device in range does. No reply
signal strength is available. Limits enforced by the daemon: one frame per second
(`ERR ratelimit`), `ERR unavailable` when WiFi is off or capture is running, and
`ERR internal no tx status` when the driver reports nothing within 1.5 s. Every frame is
logged by the daemon with the destination cut to its first three octets.

App rule: nothing may call this without a valid active-probe authorization
(`ActiveProbeSettings.hasGlobalConsent`, inside the geofence when one is set), and a banner
must be visible for as long as the feature is switched on.

## Not available

Raw frame injection (unicast RTS, null-data probes): `inject=0`. The stock Broadcom firmware
does not accept arbitrary frames from the host.
