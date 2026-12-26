# What each setup cannot do, and what fills the gap

A phone is a limited radio. How limited depends on how the app is installed and which
phone it is. This page lists the gaps and says which add-on (ESP32 board, Flipper Zero, or
an OEM system image) closes each one.

**Short version**

- **Any phone, any install** hears Bluetooth LE adverts, WiFi scan results, cell towers,
  GNSS and ultrasound. It hears no raw WiFi frames, nothing below 1 GHz, no Zigbee/Thread,
  no infrared.
- **Sideload** adds Android's scan limits on top of that. **System** removes some.
  **OEM** removes nearly all, and on a supporting image adds raw WiFi and modem signalling.
- **ESP32 USB sniffer** gives any phone raw WiFi and more, with no special OS.
- **Flipper Zero** adds the radios no phone has: sub-GHz, infrared, NFC.

## 1. Gaps by install type

| | Sideload | System (priv-app) | OEM (platform-signed) |
|---|---|---|---|
| WiFi scans | 4 per 2 minutes | 4 per 2 minutes | Unlimited |
| WiFi while the phone is idle (deep doze) | Paused | Paused | Keeps scanning (1 per 30 s) |
| BLE scan | 25 s on, 5 s off | 60 s on, 1 s off | 60 s on, 1 s off |
| Modem security events (null cipher, identifier requests, registration rejects) | No | Yes | Yes |
| Satellite modem state | Public API only | Listeners granted, calls may be refused | Yes |
| Raw WiFi frames (monitor mode) | No | No | Only if the image ships the daemon |
| Modem signalling (Shannon diagnostics) | No | No | Only if the image opens the modem node |
| Starts by itself at boot, survives being killed | Best effort | Best effort | Yes, restarts itself; never battery-throttled if the image exempts it |
| Permissions | You grant each one | Pre-granted | Pre-granted |
| Install | Any phone, from the APK | Needs a custom ROM | Needs a ROM signed with your platform key, such as [ChaOS](#4-the-oem-image-chaos) |

What the weaker installs miss in practice:

- **Sideload**: a camera or rogue access point you pass quickly can fall between WiFi
  scans. Cellular detection works from what Android reports about towers, without the
  modem's own security events. Android may stop the scanner in the background.
- **System**: same WiFi limits as sideload (the throttle switch needs a platform
  signature). Better BLE coverage and modem security events.
- **OEM**: the remaining gaps are hardware ones (section 2), and the image-dependent
  features (section 3).

Details: [OEM_INTEGRATION.md](../OEM_INTEGRATION.md).

## 2. Gaps every phone has

These come from the phone's hardware and from Android. No install type removes them.

| The phone cannot | So the app misses | Filled by |
|---|---|---|
| See raw WiFi frames. It only gets scan results (access points) | WiFi clients, probe requests, real deauth frames, karma, beacon inconsistency, RTS/CTS floods. Without frames the app never reports a deauth attack: it reports the phone's own repeated disconnects and forced reconnections, and says no deauth frame was seen | ESP32 USB sniffer; Flipper + ESP32; OEM monitor mode |
| Scan WiFi and stay connected freely on its one radio | Scan rate and dwell time are whatever Android allows | ESP32 USB sniffer (own radio; phone WiFi untouched) |
| Receive below 1 GHz | Sub-GHz jammers, key-fob replay, TPMS (vehicle tailing), 315/433/868/915 MHz transmitters | Flipper Zero (decodes protocols); CC1101 on an ESP32 (signal level only) |
| Receive 802.15.4 | Zigbee and Thread devices | ESP32-C5 or C6 USB sniffer |
| Measure raw 2.4 GHz channel energy | Non-WiFi, non-Bluetooth 2.4 GHz transmitters | nRF24L01+ on an ESP32 |
| Receive infrared | IR remotes, IR brute force and replay | Flipper Zero |
| Read nearby NFC cards in the background | Card and tag presence | Flipper Zero |
| Transmit test signals | Active probes (make a device reveal itself) | Flipper Zero, armed on the Flipper, where you are authorized |

**No setup sends deauth frames.** The ESP32 boards and OEM monitor mode detect deauth
attacks; none of them can carry one out. This is deliberate.

Not a gap: Bluetooth LE. The phone sees full advertisements, and trackers, body cameras
and BLE spam are detected with no add-on.

## 3. Gaps by phone

Only the OEM image features differ between phones. Everything else in sections 1 and 2
is the same on any Android 8.0+ phone.

| | Pixel 9 family | Pixel 8 / 8 Pro | Other phones |
|---|---|---|---|
| WiFi monitor mode (OEM image with daemon) | Works. Verified on a Pixel 9 Pro XL | Not expected to work: the WiFi firmware appears to have no monitor mode | No |
| Shannon modem diagnostics (OEM image) | Works on a Pixel 9 Pro XL: signalling is decoded. No anomaly rule has fired on a real device yet | Same modem family, never tried | Samsung Exynos modems only, untested. Not Qualcomm |
| On-device AI: Gemini Nano | Yes | Yes | Mostly no; use a downloaded Gemma model, or rule-based analysis |

Limits of monitor mode even where it works:

- The phone has one WiFi chip. While it captures raw frames, **WiFi is offline**. The app
  therefore captures only while WiFi is not connected, and leaves when you turn WiFi on.
- Some channels cannot be tuned in some countries (2.4 GHz channels 12 and 13, and 5 GHz
  radar channels in the US).
- It cannot inject arbitrary frames.

So on a Pixel 8, and on any phone where you want raw WiFi **and** a WiFi connection at the
same time, the ESP32 USB sniffer is the way to get it.

## 4. The OEM image: ChaOS

The OEM column above is not something you install on a stock phone. It needs a system
image that ships the app signed with the image's own platform key.
[**ChaOS**](https://github.com/MaxwellDPS/ChaOS) is the image this app is developed and
tested on: a GrapheneOS fork for the Pixel 9 Pro, Pixel 9 Pro XL and Pixel 8.

How ChaOS applies the OEM install:

| Step | What ChaOS does |
|---|---|
| Bundle the app | `./chaos app add FlockYou-oem-v<version>.apk --name FlockYou --grant-runtime --power-save-allowlist` puts the OEM APK in `/product/priv-app/ChaOS_FlockYou/` |
| Sign it | Re-signed with the image's platform key at build time. That signature is what grants the OEM column |
| Permissions | Every permission the app requests is allowlisted and pre-granted; no permission prompts |
| Never throttled | Listed as exempt from Doze, so the scanner keeps running |
| Raw WiFi | Build option `WIFI_MONITOR=1` adds the `chaos_wifimon` daemon (Pixel 9 family) |
| Modem signalling | Build option `SHANNON_DIAG=1` opens the modem diagnostic node to platform apps |
| Update without a new image | `./chaos app push FlockYou --apk <apk>` signs a newer APK with the phone's platform key and installs it over adb |

A release APK from this repo cannot be installed over the bundled app: the signatures
differ. Updates come from a new image or from `./chaos app push`.

Full steps for ChaOS and other ROMs: [OEM_INTEGRATION.md](../OEM_INTEGRATION.md).

> [!WARNING]
> **Do not use a ChaOS / OEM phone as your daily phone.** Keep it as a dedicated survey
> device.
>
> - The app holds every platform permission. A bug in it is a bug with system-level reach.
> - The image trades hardening for visibility: the modem diagnostic node is opened to
>   platform apps, and WiFi scan throttling is switched off for the whole device.
> - Monitor mode takes WiFi offline while it captures, and modem diagnostics work best with
>   a vendor modem service stopped.
> - Continuous scanning with no battery limits drains the battery fast.
> - These features are new. Several have been seen working on one phone only, and some
>   never on a real device; each release's notes say which.
> - The phone records where it has been and what was around it. On a daily phone that is
>   a detailed log of your life. Use short retention or ephemeral mode.
>
> For everyday carry, use the sideload build on your normal phone, plus an ESP32 or
> Flipper if you want more.

## 5. What each add-on gives you

### ESP32 USB sniffer

A small board on the phone's USB port. Works with every install type, no special OS.
Receive-only: it cannot transmit. [Firmware](../esp32_sniffer/README.md) ·
[protocol](ESP32_SNIFFER_PROTOCOL.md)

| Board | 2.4 GHz WiFi frames | 5 GHz WiFi frames | BLE | Zigbee/Thread |
|---|---|---|---|---|
| ESP32-C5 (recommended) | Yes | Yes | BLE 5, long range | Yes |
| ESP32-C6 | Yes | No | BLE 5 | Yes |
| ESP32-S3, ESP32-C3 | Yes | No | BLE 5 | No |
| ESP32 (original) | Yes | No | BLE 4.2 | No |

Optional modules on any board: CC1101 (sub-GHz signal level), nRF24L01+ (2.4 GHz channel
energy).

Its own shortcomings:

- One board shares one radio between WiFi and BLE. Plug in two (through a hub) to give
  each its own.
- It takes the phone's USB port, so no charging without a hub.
- No 6 GHz. Sub-GHz is signal level only, not decoded.
- Data frame contents are never forwarded, only headers.
- It detects deauth attacks; it never sends deauth frames. The firmware has no transmit
  command at all.
- New and lightly tested: see the "What has not been tested" list in the firmware README
  and the release notes.

### Flipper Zero with Flock Bridge

Connects over USB or Bluetooth. [Flock Bridge](../flipper_app/flock_bridge/README.md)

| Gives you | Notes |
|---|---|
| Sub-GHz scanning, 300 to 925 MHz | Decodes the Flipper firmware's own protocols (key fobs, remotes) and, with a listener profile, TPMS, weather and alarm sensors, meters and pagers; replay and jamming detection |
| Infrared receive | Remote protocols, brute force and replay detection |
| NFC | Card and tag type detection |
| Active probes | Transmit. Off until armed on the Flipper for 5 minutes |
| WiFi scanning and WIPS (evil twin, deauth flood, karma) | **Only with an ESP32 wired to the Flipper** |

Its own shortcomings:

- No WiFi radio of its own.
- No deauth transmit, with or without an ESP32. The ESP32 firmware refuses the command;
  WiFi probe requests are sent by Honey-Potter while armed. Routine external scans are passive
  unless **Background WiFi active TX** is explicitly ON **and** probes are armed. Android's
  native WiFi scan scheduling is unrelated. See [active-probe PR1](ACTIVE_PROBES_PR1.md).
- Its built-in Bluetooth only measures signal level; it cannot read advertisements. The
  phone already covers BLE.
- Extra radios (ESP32, CC1101, nRF24L01+) need a wired add-on board.
- One more device to carry and keep charged.

## 6. Which one do I need?

| I want to | Get |
|---|---|
| Detect trackers, known camera and police hardware, IMSI catchers | Just the phone |
| Miss fewer WiFi devices while moving | OEM install, or an ESP32 USB sniffer |
| See deauth attacks, karma, probe requests | ESP32 USB sniffer (any phone), or OEM monitor mode (Pixel 9) |
| See 5 GHz raw frames | ESP32-C5, or OEM monitor mode (Pixel 9) |
| See Zigbee or Thread devices | ESP32-C5 or C6 |
| Detect sub-GHz jammers, key-fob replay, TPMS tailing | Flipper Zero |
| Detect infrared or NFC activity | Flipper Zero |
| Stronger IMSI-catcher evidence | OEM install; Shannon diagnostics on a Pixel 9 image |
| Scanning that never stops | OEM install |
