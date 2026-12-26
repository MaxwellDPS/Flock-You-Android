# ESP32 USB sniffer firmware (receive only)

Firmware for an ESP32 board that plugs into the phone's USB port and gives the Flock-You app
raw 802.11 frames, raw BLE advertisements and, depending on the chip and add-on modules,
802.15.4 frames, sub-GHz signal levels and 2.4 GHz channel energy.

The wire format is defined in [`docs/ESP32_SNIFFER_PROTOCOL.md`](../docs/ESP32_SNIFFER_PROTOCOL.md).
This firmware implements that document; where the two disagree, the document wins.

**Status: compiles for all five targets; on a real board only boot, USB and HELLO have been
seen (ESP32-C5), never a capture.** See
[What has not been tested](#what-has-not-been-tested).

## What it does and does not do

It does:

- listen to WiFi in promiscuous mode, hopping over the channels the app asks for, and forward
  management frames, RTS/CTS and the 802.11 header of data frames;
- scan BLE passively (listening only) and forward advertisements;
- on ESP32-C5 and C6, listen to 802.15.4 (Zigbee/Thread) on channels 11 to 26;
- with a CC1101 wired up, measure signal level on sub-GHz frequencies;
- with an nRF24L01+ wired up, measure which 2.4 GHz channels have a carrier on them;
- send all of that over the USB cable, and nothing anywhere else.

It does not:

- transmit. Not on WiFi, BLE, 802.15.4, sub-GHz or the nRF24. There is no command that
  transmits. BLE scanning never sends scan requests; 802.15.4 never sends acknowledgements.
- join or create a WiFi network. No station, no access point, no IP address.
- forward the contents of data frames. Only their 802.11 header.
- store anything. The only thing written to flash is the radio calibration data that
  ESP-IDF keeps.

### How "receive only" is enforced

- `tools/check_rx_only.py` searches the firmware's own source (`.c`, `.h`, `.cpp`, `.S` under
  `main/` and `components/`) for a fixed list of identifiers: transmit, connect, advertise,
  active-scan and networking calls (`FORBIDDEN_SOURCE` in the script). It fails if one
  appears, or if `main/cap_ble.c` does not contain `.passive = 1` at least three times (one for each
  scan parameter block). It runs with the host tests and in CI. It is a text search: it
  catches the listed names, not a transmit path written some other way.
- After every firmware link, PlatformIO runs the same script on the linked image
  (`tools/pio_rx_only.py`). It fails the build if any of 13 transmit entry points
  (`esp_wifi_80211_tx`, `esp_wifi_connect`, `esp_wifi_scan_start`, `esp_ieee802154_transmit`,
  `ble_gap_adv_start`, `ble_gap_connect`, ...; `FORBIDDEN_SYMBOLS` in the script) is a
  defined symbol. The linker removes functions that nothing refers to, so a symbol that is
  present means something can call it. This check runs only in a PlatformIO build; CI does one
  for all five targets (job `firmware-bundle`), besides the host tests and the source check.
- BLE scanning is passive: every scan parameter block in `main/cap_ble.c` sets
  `.passive = 1`, so the controller is not asked to send scan requests.
- The BLE stack is built with the observer role only (`sdkconfig.defaults`), so the host has no
  advertising or connection code at all.
- The WiFi driver is started with no interface (`WIFI_MODE_NULL`).
- 802.15.4 promiscuous mode switches automatic acknowledgements off inside the ESP-IDF driver.
- The CC1101 transmit strobe and the nRF24 transmit commands are not defined in the code.
- HELLO_RSP always ends in `tx=0`, and the app refuses a board whose HELLO_RSP does not say
  exactly that (`EspSnifferSession.handshake`). This is the firmware's own statement; the
  app cannot check what a board does with its radio.

The limits of this: the checks are a source search and a symbol list, not a proof. They
show that this firmware's source does not name the listed transmit calls and that the
listed entry points are not linked. Espressif's WiFi and Bluetooth libraries are closed
binaries and contain their own transmit code internally; nothing here shows the libraries
are incapable of transmitting.

This applies to the firmware in this directory only. `flipper_app/esp32_firmware/` is a
different firmware, for the ESP32 board attached to a Flipper Zero; it runs WiFi in station
mode with ordinary scans and has nRF24 transmit code, and none of the checks above cover it.

## Supported boards

| Chip | PlatformIO environment | WiFi | BLE | 802.15.4 | USB port to use |
|------|------------------------|------|-----|----------|-----------------|
| ESP32-C5 (recommended) | `esp32c5` | 2.4 + 5 GHz | BLE 5, extended + long range | yes | the one marked **USB** (built-in USB Serial/JTAG) |
| ESP32-C6 | `esp32c6` | 2.4 GHz | BLE 5, extended + long range | yes | **USB** |
| ESP32-S3 | `esp32s3` | 2.4 GHz | BLE 5, extended + long range | no | **USB** |
| ESP32-C3 | `esp32c3` | 2.4 GHz | BLE 5, extended + long range | no | **USB** |
| ESP32 (original) | `esp32` | 2.4 GHz | BLE 4.2, legacy advertising only | no | the only one (USB-to-UART bridge, 921600 baud) |

Many dev boards have two USB sockets. One is wired to the chip's own USB controller (usually
marked "USB"), the other to a USB-to-UART bridge chip (marked "UART" or "COM"). On every chip
except the original ESP32 the firmware talks on the first one. The "UART" socket still works
for flashing and shows ESP-IDF's own console output, which is harmless.

Boards with a C3/C6/S3/C5 chip but only a UART bridge socket: set the data port to UART0 by
adding to `sdkconfig.defaults.<chip>`

```
CONFIG_SNIFFER_TRANSPORT_UART=y
CONFIG_ESP_CONSOLE_NONE=y
CONFIG_BOOTLOADER_LOG_LEVEL_NONE=y
```

and delete the generated `sdkconfig.<environment>` file before rebuilding.

## Optional modules: wiring

Both modules are 3.3 V only and share one SPI bus. They are detected at start-up; a module
that is not there is simply not reported to the app. The interrupt pins (CC1101 GDO0/GDO2,
nRF24 IRQ) are not used.

| Signal | ESP32-C5 | ESP32-C6 | ESP32-S3 | ESP32-C3 | ESP32 |
|--------|----------|----------|----------|----------|-------|
| SCK (both modules) | 6 | 6 | 12 | 4 | 18 |
| MISO (both) | 9 | 2 | 13 | 5 | 19 |
| MOSI (both) | 8 | 7 | 11 | 6 | 23 |
| CC1101 CSN | 10 | 18 | 10 | 7 | 5 |
| nRF24 CSN | 4 | 19 | 9 | 10 | 15 |
| nRF24 CE | 5 | 20 | 14 | 3 | 22 |

Plus 3.3 V and ground to each module. The numbers are GPIO numbers. They are defaults chosen
from Espressif's dev-board pinouts and have not been tried on hardware: check them against
your board. To change them, edit `main/board_pins.h` or add e.g.
`build_flags = -DPIN_CC1101_CS=21` to the environment in `platformio.ini`. Setting
`PIN_CC1101_CS` or `PIN_NRF24_CS` to `-1` disables that module. The original ESP32
uses the same pins as the older Flipper multi-board firmware in `flipper_app/esp32_firmware/`.

## Build and flash

You need [PlatformIO Core](https://platformio.org/install/cli) **6.2 or newer**
(`pio --version`). The first build downloads ESP-IDF 5.5 and the compilers; that takes a while.

```
cd esp32_sniffer
pio run -e esp32c5                 # build
pio run -e esp32c5 -t upload       # build and flash over USB
```

Replace `esp32c5` with `esp32c6`, `esp32s3`, `esp32c3` or `esp32`. If the upload cannot find
the board, hold the BOOT button while plugging it in.

The project uses the pioarduino build of the Espressif PlatformIO platform
(pinned in `platformio.ini`), because PlatformIO's own `espressif32` platform does not ship
the ESP-IDF version the ESP32-C5 needs. **Do not build with PlatformIO Core older than 6.2:**
it rejects this platform and *uninstalls* it from `~/.platformio/platforms`.

Each build ends with the receive-only check; `receive-only check: ok` should be the last
thing it prints before the size report.

### Flashing from the Android app

Release builds of the app carry this firmware for all five chips and can write it to a board
plugged into the phone: **Settings > Devices and AI > USB sniffer board (ESP32) > Board
firmware**. No computer is needed, for a new board or for an update. Nothing is downloaded:
the app writes the firmware it was built with.

How it works (`app/src/main/java/com/flockyou/scanner/esp/flash/`):

- The app talks to the chip's ROM bootloader with the same serial protocol as `esptool`
  (no flasher stub is loaded). Its requests are tested byte for byte against a recording of
  esptool 5.4.0 (`tools/esp_flash_vectors/`).
- It restarts the board into the bootloader through the serial control lines, asks the ROM
  which chip it is, and only writes images whose header carries that chip's id.
- Each image is verified: the chip computes the MD5 of what is in flash and it must match.
  An image that is already there (usually the bootloader and the partition table) is left
  alone.
- A board with secure boot or flash encryption switched on is refused.
- If the board does not enter the bootloader by itself, hold BOOT, tap RESET (or plug it
  in while holding BOOT) and try again. A write that was interrupted does no lasting harm:
  the ROM bootloader cannot be overwritten, so the board can always be written again.
- A board on the chip's own USB port leaves the bus when it restarts, so Android asks for
  the USB permission again during the write.

The firmware bundle (`app/src/main/assets/esp_firmware/`) is not committed. Release
workflows build it from this directory with `scripts/build-esp-firmware-bundle.sh` (all five
targets, then `tools/make_flash_bundle.py`); run the same script before a local Gradle build
to get an APK that carries firmware. A build without the bundle says so on that page.

The image header says 4 MB flash (`board_upload.flash_size` in `platformio.ini`), the
smallest size on the supported boards; the firmware needs less than 2 MB.

## Host tests

The protocol code (`components/proto/`: framing, CRC, the START parser, record layouts,
thinning, the queue) has no ESP-IDF dependency and is tested on the build machine:

```
make -C esp32_sniffer/test test
```

This needs a C compiler and `python3`. It also checks that `test/vectors.txt` is current and
runs the receive-only source check. `make -C esp32_sniffer/test SAN=1 test` builds with the
address and undefined-behaviour sanitizers, as CI does.
`test/vectors.txt` holds one encoded packet of every kind with its field values written
next to it; the Android side tests against the same bytes. Regenerate it with
`make -C esp32_sniffer/test vectors` after a protocol change.

## Layout

| Path | What |
|------|------|
| `components/proto/` | Protocol code in plain C: `sp_codec` (CRC, COBS, packets), `sp_start` (START parser), `sp_records` (payload builders), `sp_thin` (thinning tables), `sp_dot11` (which 802.11 frames to forward and how much), `sp_recq` (queue with priority), `sp_radio` (CC1101 arithmetic) |
| `main/control.c` | Host commands, ACKs, 15-second host watchdog, STATS |
| `main/txq.c` | Queue and the task that writes packets to the port; routes ESP-IDF logs into LOG packets |
| `main/transport.c` | USB Serial/JTAG or UART0 |
| `main/cap_wifi.c`, `cap_ble.c`, `cap_154.c` | The three built-in radios |
| `main/spi_mods.c`, `cap_cc1101.c`, `cap_nrf24.c` | The optional modules |
| `main/board_pins.h` | Pins |
| `sdkconfig.defaults*` | Build configuration, common and per chip |
| `tools/` | Receive-only check, flash bundle builder (`make_flash_bundle.py`) |
| `test/` | Host tests and golden vectors |

## Known limits

- **One radio.** WiFi, BLE and 802.15.4 share a single 2.4 GHz radio. While it is on a BLE
  scan window or an 802.15.4 channel it is not hearing WiFi, and the other way round. Two
  boards avoid this.
- **Channel hopping misses things.** With 13 channels and the default 250 ms dwell, each
  channel is heard about 8 % of the time; on an ESP32-C5 hopping all 41 channels, about 2.4 %.
- **USB is slower than a busy band.** When the queue fills, the newest ordinary records are
  dropped and counted in STATS. Deauthentication and disassociation frames, HELLO_RSP, ACKs
  and STATS are kept ahead of everything else.
- **20 MHz channels only.** Frames sent on the secondary part of a 40/80 MHz channel, and
  802.11ac/ax data frames the chip cannot demodulate, are not seen. Management frames are
  normally sent in a form every chip can hear.
- **Frames with a bad checksum are not delivered** by ESP-IDF in this configuration, so the
  "FCS was bad" flag is never set, and the FCS bytes themselves are not forwarded.
- **Control frames:** only RTS and CTS are forwarded.
- **Extended BLE advertisements** longer than about 229 bytes arrive from the controller in
  pieces, which are joined into one BLE_ADV record. Beyond 255 bytes only the first part is
  forwarded, marked as partial.
- **Thinning memory is fixed:** 256 access points, 512 transmitter/receiver pairs and 512
  distinct BLE advertisements are remembered. Beyond that the oldest is forgotten and is
  simply forwarded again when next seen (more records, never fewer); its "held back" count
  restarts.
- **Sub-GHz and nRF24 are level meters, not decoders.** The CC1101 covers 300-348, 387-464
  and 779-928 MHz and spends 50 ms on each frequency; the nRF24 reports only whether a
  carrier stronger than about -64 dBm was present on each 1 MHz channel.
- **UART boards cannot tell that the cable was unplugged**; capture stops when the host has
  been silent for 15 seconds.

## What has not been tested

The code compiles and the protocol code passes its host tests. On a real ESP32-C5 the
firmware has been seen to boot, enumerate on USB and answer HELLO; nothing more. None of the
following has been seen working:

- START/STOP and capture on real hardware, and anything at all on the other four chips;
- frame rates over USB and behaviour when the queue overflows;
- 5 GHz capture and channel changes on the ESP32-C5;
- whether RTS/CTS frames are really delivered with the control-frame filter used;
- WiFi/BLE/802.15.4 time sharing: that `ble_window_pct` gives the split it is meant to, and
  that scanning 1M and coded PHY together is accepted by each chip's controller;
- noise floor values (units and plausibility differ between chips);
- that the frame length reported by the driver includes the 4-byte FCS on every chip, as the
  ESP-IDF headers say;
- tuning to WiFi channels 12 to 14 with the country setting used;
- CC1101 and nRF24 detection, the default pins, and the measurements themselves;
- flashing from the Android app, on a phone. The app's loader and flasher code has flashed
  a real ESP32-C5 over its own USB port from a computer (`EspHardwareFlashTest` through
  `tools/esp_flash_vectors/serial_bridge.py`: bootloader entry, write, MD5 verification,
  restart, 58 s for all three images, and the new firmware answered HELLO). Not seen: the
  same on a phone (Android's USB serial drivers, the permission prompt, re-enumeration as
  Android sees it), any chip other than the C5, and boards behind a UART bridge chip.
