# ESP32 USB sniffer: protocol v1

An ESP32 board plugged into the phone's USB port gives the app raw 802.11 frames, raw BLE
advertisements and (with the right chip or add-on modules) 802.15.4 frames, sub-GHz signal
levels and 2.4 GHz channel energy. It needs no special OS image and the phone keeps its own
WiFi connection. The Flipper Zero is not involved.

This document is the contract between the firmware (`esp32_sniffer/`) and the app
(`scanner/esp/`). Either side may only rely on what is written here.

## Ground rules

- **Receive only.** The firmware never transmits on WiFi, 802.15.4, sub-GHz or nRF24, and
  scans BLE passively (no scan requests). There is no command that transmits, and the
  firmware must not link code that does (`esp_wifi_80211_tx`, active BLE scan, CC1101/nRF24
  TX). HELLO reports `tx=0`. A future transmitting build would be a different firmware with
  its own protocol version and its own authorization gate in the app.
- **Nothing leaves the phone.** The board has no network connection: WiFi station/AP mode is
  never started. Frames go over the USB cable and nowhere else.
- **Data frame contents are not forwarded.** Only the 802.11 header of data frames.

## Hardware

| Role | Board | Why |
|------|-------|-----|
| Recommended | ESP32-C5 dev board | 2.4 and 5 GHz WiFi, BLE 5 (extended and long-range advertising), 802.15.4 |
| Supported | ESP32-C6 | 2.4 GHz WiFi, BLE 5, 802.15.4 |
| Supported | ESP32-S3, ESP32-C3 | 2.4 GHz WiFi, BLE 5 |
| Supported | ESP32 (original) | 2.4 GHz WiFi, BLE 4.2 (no extended advertising) |

Optional SPI modules on any board: CC1101 (sub-GHz signal level) and nRF24L01+ (2.4 GHz
channel energy). Pins are set in the firmware's board configuration.

One board shares its single 2.4 GHz radio between WiFi and BLE. Two boards may be plugged in
(through a hub); the app then gives WiFi to one and BLE/802.15.4 to the other.

## Transport

USB CDC serial: the chip's built-in USB Serial/JTAG port, or a UART bridge (CP210x, CH34x,
FTDI) at 921600 baud 8N1. The app identifies a sniffer by a successful HELLO.

Asking a device is not harmless (opening the port can reset a board, and bytes written to a
modem, GPS receiver or instrument are commands to it), so the app sends HELLO without being
told to only to a device with Espressif's USB vendor id `0x303A` (the chip's own USB port).
A board behind a generic UART bridge is asked only after the user has picked that device in
the sniffer settings; it is remembered by vendor and product id. (The serial number is not
used: Android does not let an app read it before the user has allowed the device.)

### Packets

Each packet is COBS-encoded and terminated by one `0x00` byte. A receiver that loses sync
discards bytes up to the next `0x00`. Before encoding, a packet is:

```
type (1 byte) | payload (0..1024 bytes) | CRC-16 (2 bytes, big-endian)
```

CRC-16/CCITT-FALSE (polynomial 0x1021, initial value 0xFFFF, no reflection, no final XOR)
over type and payload. Check value: the ASCII string `123456789` gives `0x29B1`. Packets
with a bad CRC, an unknown type or a short payload are dropped silently. Multi-byte integers
in payloads are little-endian. Receivers must ignore extra payload bytes after the fields
they know, and unknown `key=value` tokens in text payloads.

### Host to device

| Type | Name | Payload |
|------|------|---------|
| 0x80 | HELLO | `u8` protocol version (1) |
| 0x81 | START | ASCII configuration, see below |
| 0x82 | STOP | none |
| 0x83 | PING | none |

Every host packet of a known type is answered with ACK; an unknown type is dropped silently. The device stops capturing by itself when it has
received no packet for 15 seconds (the host sends PING every 5 seconds), and on USB
disconnect. START while capturing replaces the configuration.

START payload, space-separated `key=value`, all optional:

| Key | Default | Meaning |
|-----|---------|---------|
| `wifi` | `0` | `1`: capture 802.11 frames |
| `channels` | empty | Comma-separated centre frequencies in MHz to hop over; empty = all channels the chip supports |
| `dwell_ms` | `250` | Time on each WiFi channel (50..5000); also the time on each 802.15.4 channel |
| `snaplen` | `256` | Bytes kept of management frames (64..512) |
| `beacon_thin_ms` | `1000` | Forward at most one beacon per BSSID per interval; `0` = all |
| `data_thin_ms` | `1000` | Forward at most one data frame header per (transmitter, receiver) pair per interval; `0` = all |
| `ble` | `0` | `1`: passive BLE scan |
| `ble_ext` | `1` | Also scan extended and long-range (coded PHY) advertising when the chip can |
| `ble_window_pct` | `30` with WiFi, `100` without | Share of each scan interval the radio spends on BLE |
| `ble_thin_ms` | `500` | Forward at most one identical advertisement (address + payload) per interval; `0` = all |
| `ieee154` | `0` | `1`: capture 802.15.4 frames, hopping channels 11..26 |
| `subghz` | empty | Comma-separated frequencies in Hz for the CC1101 to measure in turn |
| `nrf24` | `0` | `1`: nRF24 carrier-detect sweep of channels 0..125 |

An option the board cannot do makes the ACK status `unsupported`, and a value out of range
makes it `bad argument` with the key name as detail (values are refused, not clamped); in
both cases a capture that is already running continues unchanged. The app only asks for what
HELLO reported. START with `ble=1` in the first moments after boot can return `busy` while
the Bluetooth stack starts; the host retries. `channels` holds at most 64 entries, `subghz`
at most 32. The sub-GHz dwell (50 ms per frequency) and the nRF24 series (16 sweeps per
record) are fixed.

### Device to host

| Type | Name | Payload |
|------|------|---------|
| 0x01 | HELLO_RSP | ASCII `proto=1 fw=<version> chip=<name> bands=2g[,5g] caps=<list> tx=0` |
| 0x02 | ACK | `u8` type being answered, `u8` status, optional ASCII detail |
| 0x03 | LOG | ASCII text for the app's debug log |
| 0x10 | WIFI_FRAME | see below |
| 0x11 | BLE_ADV | see below |
| 0x12 | IEEE154_FRAME | see below |
| 0x13 | SUBGHZ_LEVEL | see below |
| 0x14 | NRF24_ENERGY | see below |
| 0x1F | STATS | see below, once per second while capturing |

`caps` is a comma-separated list of: `wifi`, `ble`, `ble_ext`, `ieee154`, `subghz`, `nrf24`.

ACK status: `0` ok, `1` bad argument, `2` unsupported, `3` busy, `4` internal error.

A device answers HELLO with HELLO_RSP followed by ACK. A protocol version it does not speak
gets ACK status `2` and no HELLO_RSP.

The device sends one extra `0x00` before its first packet after boot and after a failed
write, so boot text ahead of it does not swallow the packet. Receivers skip empty packets.

A long extended BLE advertisement arrives from the Bluetooth stack in fragments of up to
about 229 bytes; each fragment is sent as its own BLE_ADV record and version 1 has no marker
for it. STATS "received" counts frames before filtering and thinning; "dropped" counts only
queue and USB losses.

`ts_ms` in every record is milliseconds since the board booted, wrapping at 2^32.

**WIFI_FRAME (0x10)**

| Offset | Type | Field |
|--------|------|-------|
| 0 | u32 | ts_ms |
| 4 | u16 | channel centre frequency, MHz |
| 6 | i8 | RSSI, dBm |
| 7 | i8 | noise floor, dBm (0 = unknown) |
| 8 | u8 | flags: bit 0 frame bytes end with the FCS, bit 1 FCS was bad, bit 2 frame truncated. The ESP32 firmware strips the FCS and never receives bad-FCS frames, so it sends bits 0 and 1 as 0 |
| 9 | u8 | frames like this one that thinning held back since the last one forwarded (same BSSID for beacons, same transmitter and receiver for data), stopping at 255 |
| 10 | u16 | length of the frame on air, FCS included |
| 12 | bytes | 802.11 frame from the frame control field |

Forwarded: all management frames (beacons thinned), RTS and CTS control frames, and data
frames cut to their 802.11 header. Deauthentication and disassociation frames are never
thinned or dropped in favour of other frames.

**BLE_ADV (0x11)**

| Offset | Type | Field |
|--------|------|-------|
| 0 | u32 | ts_ms |
| 4 | 6 bytes | advertiser address, in the order it is written (`AA:BB:..` first byte first) |
| 10 | u8 | address type: 0 public, 1 random, 2 public identity, 3 random identity |
| 11 | u8 | properties: bit 0 connectable, bit 1 scannable, bit 2 directed, bit 3 scan response, bit 4 legacy PDU |
| 12 | i8 | RSSI, dBm |
| 13 | i8 | advertised TX power, dBm (127 = not present) |
| 14 | u8 | primary PHY: 1 = 1M, 3 = coded |
| 15 | u8 | secondary PHY: 0 none, 1 = 1M, 2 = 2M, 3 = coded |
| 16 | u8 | advertising set id (255 = none) |
| 17 | u16 | data length |
| 19 | u8 | identical advertisements that thinning held back since the last one forwarded, stopping at 255 |
| 20 | bytes | advertising data (AD structures) |

**IEEE154_FRAME (0x12)**

| Offset | Type | Field |
|--------|------|-------|
| 0 | u32 | ts_ms |
| 4 | u8 | channel (11..26) |
| 5 | i8 | RSSI, dBm |
| 6 | u8 | link quality |
| 7 | u8 | frame length |
| 8 | bytes | 802.15.4 MAC frame without the FCS |

**SUBGHZ_LEVEL (0x13)**: one per frequency per pass.

| Offset | Type | Field |
|--------|------|-------|
| 0 | u32 | ts_ms |
| 4 | u32 | frequency, Hz |
| 8 | i8 | highest RSSI seen during the dwell, dBm |
| 9 | i8 | average RSSI during the dwell, dBm |
| 10 | u16 | dwell, ms |

**NRF24_ENERGY (0x14)**: one per sweep series.

| Offset | Type | Field |
|--------|------|-------|
| 0 | u32 | ts_ms |
| 4 | u8 | first channel (channel n = 2400 + n MHz) |
| 5 | u8 | number of channels |
| 6 | u8 | sweeps in this series |
| 7 | bytes | per channel: number of sweeps in which carrier was detected |

**STATS (0x1F)**

| Offset | Type | Field |
|--------|------|-------|
| 0 | u32 | ts_ms |
| 4 | u32 | WiFi frames received from the radio since START |
| 8 | u32 | WiFi frames dropped (queue or USB too slow) |
| 12 | u32 | BLE advertisements received |
| 16 | u32 | BLE advertisements dropped |
| 20 | u32 | other records dropped |
| 24 | u16 | current WiFi channel frequency, MHz (0 = WiFi off) |
| 26 | i8 | noise floor on that channel, dBm (0 = unknown) |
| 27 | u8 | reserved |
| 28 | u16 | free heap, kB |

## Flow control

USB is the bottleneck on a busy band. The firmware queues records; when the queue is full it
drops the newest non-priority record and counts it in STATS. Priority (never dropped while
anything else can be): deauthentication, disassociation, ACK, HELLO_RSP, STATS.

## App behaviour

- Off by default; a setting switches it on. With the setting on, the app opens a board when
  it is plugged in (Android asks the user to allow the USB device the first time). Only
  Espressif USB devices and devices the user picked are opened; see Transport.
- Receive-only rests on the firmware's own report (`tx=0`) and on the firmware's build
  checks. The app cannot verify what a board does with its radio.
- A board is an untrusted input, like the air: whatever answers HELLO can make the app show
  detections. Rows that come from a board alone say so ("Heard by the USB sniffer board").
- One board: WiFi and BLE share it. Two boards: the one with the most WiFi bands does WiFi,
  the other does BLE and 802.15.4.
- A board that stops answering is retried with bounded backoff; the app never gives up while
  the setting is on.
