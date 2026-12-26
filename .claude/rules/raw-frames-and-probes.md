---
paths:
  - "app/src/main/java/com/flockyou/scanner/monitor/**"
  - "app/src/main/java/com/flockyou/scanner/esp/**"
  - "app/src/main/java/com/flockyou/scanner/probes/**"
  - "app/src/main/java/com/flockyou/service/WifiMonitor*.kt"
  - "app/src/main/java/com/flockyou/service/WifiRawFrame*.kt"
  - "app/src/main/java/com/flockyou/service/Esp*.kt"
  - "app/src/main/java/com/flockyou/service/ActiveConfirm*.kt"
  - "app/src/main/java/com/flockyou/ui/components/ActiveConfirm.kt"
  - "app/src/main/java/com/flockyou/ui/screens/ActiveProbe*.kt"
  - "app/src/main/java/com/flockyou/ui/screens/ActiveConfirmViewModel.kt"
  - "app/src/main/java/com/flockyou/ui/screens/settings/Esp*.kt"
  - "esp32_sniffer/**"
  - "docs/WIFI_MONITOR_DAEMON.md"
  - "docs/ESP32_SNIFFER_PROTOCOL.md"
---

# Raw frames, sniffer boards and anything that transmits

- **Monitor mode**: in no preset, because WiFi connectivity stops while it captures. The switch (`enableWifiMonitorMode`) is on by default and only allows capture, on OEM images with the sniffer daemon: it takes the WiFi chip after 30 s without a WiFi connection, never from a connected WiFi, and keeps it until the user switches WiFi on (`scanner/monitor/WifiMonitorAutoPolicy.kt`). Capture only receives. Frames come from the local socket in `docs/WIFI_MONITOR_DAEMON.md` and nowhere else. Data-frame bodies are never read, and stations with a private (rotating) address are counted but not stored. While it captures, `WifiMonitorGate.ownsRadio` makes `WifiScanController` hold back platform scans. The foreground notification then says "Monitor mode on: WiFi connection paused" (`service/ScanningStatusText.kt`), and only while frames are streaming. The switch is "Raw Wi-Fi frame capture (monitor mode)" in Settings > Protection > Wi-Fi; the OEM build also takes it from the adb shell (`com.flockyou.SET_WIFI_MONITOR`, receiver guarded by `DUMP`; `docs/WIFI_MONITOR_DAEMON.md`).
- **ESP32 sniffer**: receive-only by contract (`docs/ESP32_SNIFFER_PROTOCOL.md`): the app sends only HELLO, START, STOP and PING and refuses a board whose firmware does not report `tx=0`. It probes only USB devices with Espressif's vendor id or ones the user picked in the sniffer settings (`EspUsbTransport.mayProbe`); never widen that to every serial device. Change the protocol document, the firmware and `scanner/esp/` together. The phone's own scans stay authoritative for devices they reported recently (`EspSourceArbiter`); do not feed a board's sightings of the same device into the handlers a second time. Settings live in their own store (`esp_sniffer_settings`), off by default.
- **Raw-frame detectors** (`scanner/monitor/`: `KarmaResponderDetector`, `BeaconInconsistencyDetector`, `ChannelReservationFloodDetector`, `ProbeRequestMatcher`, `RemoteIdFrameExtractor`; fed by `RawFrameCollector` inside the aggregator, reported by `service/WifiRawFrameDetections.kt`, thresholds in `DetectionConstants.Wifi`): pure Kotlin, every table bounded, time passed in. A conflict on one BSSID counts only when both values are heard again in later batches (a rename or channel switch never does); RTS/CTS is judged on the Duration field, never on rate; a probed network name that matches no surveillance signature is dropped in `ProbeRequestMatcher`; matches are one row per kind of equipment (never per name: probe requests are forged for free), stored without any device address and paced (4 new kinds per 10 minutes, one refresh a minute). The flood floor is worded as what was measured; only the high tier says jamming, because a batch does not know the time spent on the channel. Their rows keep a key, not an address, in `macAddress` (`rts-cts-flood:<MHz>`, `probe-for:<DEVICE_TYPE>`): anything that presents that column as an address asks `DetectionAddress` (`data/model/DetectionAddress.kt`) first. Remote ID from raw frames and raw BLE advertisements goes through the existing `RemoteIdParser` and `handleRemoteIdFrame`; do not add a second parser. Management frame bodies are reached through `Dot11Frame.body` (`Dot11Body`, bounds checked).
- **WiFi presence check**: the only code that makes the phone's WiFi send to another device. One frame per explicit user tap, never retried, never started by a preset, rule, schedule or broadcast. `ActiveConfirmGate.evaluate` is the single decision and is enforced in the `:scanning` process at the send (`ActiveConfirmEngine`), not in the UI; the destination comes from the service's detection store. While the gate is open the notification and `ActiveProbeBanner` say so, from the service's state. A result is a `matchedPatterns` line and never changes level or score. Frame bytes and their sources are in `PublicActionFrames.kt`; any other frame type needs the owner's approval.
