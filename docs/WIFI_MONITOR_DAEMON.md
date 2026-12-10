# WiFi monitor-mode daemon contract (v1)

Flock-You can read raw 802.11 frames when the OS image ships a small sniffer daemon. The app
side lives in `app/src/main/java/com/flockyou/scanner/monitor/`; this file is the contract
the OS side has to meet. Nothing here is available on sideload or stock system installs.

The app only receives. It never asks the daemon to transmit (v1 has no transmit command).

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
S: OK 1 iface=<name> bands=2g,5g,6g inject=0
```

`bands` lists what the chip can tune in monitor mode. `inject` is `0` in v1. Unknown
`key=value` pairs must be ignored by both sides. Any failure is one line and then close:

```
S: ERR <code> <free text>
```

Codes: `busy`, `unsupported` (chip or firmware has no monitor mode), `version`, `internal`.

## Start

```
C: START channels=2412,2437,2462,5180 dwell_ms=250 snaplen=256
S: OK
S: <pcap stream, until the connection closes>
```

- `channels`: centre frequencies in MHz, 20 MHz width. Empty (`channels=`) means the
  daemon's default hop list for every band it supports.
- `dwell_ms`: time per channel, 50..5000.
- `snaplen`: bytes kept per frame including the radiotap header, 128..4096.
- On `START` the daemon takes the chip from the WiFi framework and enters monitor mode.
  WiFi connectivity is expected to stop; scanning has priority over WiFi data.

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

## Not in v1

Frame injection (unicast RTS, null-data probes). It will be a separate command behind the
`inject=1` capability and the app's active-probe authorization gate. The stock Broadcom
firmware is not expected to support it.
