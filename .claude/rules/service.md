---
paths:
  - "app/src/main/java/com/flockyou/service/**"
  - "app/src/main/java/com/flockyou/surface/**"
  - "app/src/main/java/com/flockyou/worker/**"
  - "app/src/main/java/com/flockyou/sweep/**"
  - "app/src/main/java/com/flockyou/integrity/**"
  - "app/src/main/java/com/flockyou/scanner/BleScanFilterPolicy.kt"
  - "app/src/main/java/com/flockyou/scanner/system/**"
  - "app/src/main/java/com/flockyou/privilege/**"
  - "app/src/main/AndroidManifest.xml"
  - "system/**"
  - "oem/**"
---

# Scanning service and Android platform limits

- **Per-sighting IPC pushes are coalesced**: code paths that run for every re-sighting call `broadcastLastDetection(force = false)` and `broadcastDetectionRefresh(force = false)`; `service/IpcPushCoalescer.kt` rate-limits them (trailing edge, nothing dropped) and skips an unchanged list. New detections, user actions and purges stay immediate.
- **Event-style alert wording**: `alertUser(..., alertText = AlertTextOverride(title, text))`; ignored on redacted alerts.
- **Android scan throttling**: BLE (duty cycling on Android 8+) and WiFi (4 scans per 2 minutes on Android 9+) are throttled on sideload. System/OEM modes scan BLE almost continuously; the WiFi throttle is lifted only for installs that hold `NETWORK_SETTINGS` (platform-signed), and the screen-off rule below applies to every build.
- **BLE scan filters**: Android suspends a scan started without filters while the screen is off. `scanner/BleScanFilterPolicy.kt` (AOSP rules cited there) gives the list: unfiltered with the screen on, non-empty advertising-data-type filters with the screen off (Android 13+; Android 8-12 gets one empty filter, which those stacks count as filtered). Never put an empty `ScanFilter` in a list that must count as filtered: on a strict stack one empty filter makes the whole scan unfiltered (that was the v0.0.6 bug). The filter state is logged at warning level because release builds strip debug logs.
- **WiFi in deep doze**: `WifiManager.startScan()` is refused for every caller while `PowerManager.isDeviceIdleMode()` is true. That is a pause, not an error: no backoff, no watchdog restart, status `SubsystemStatus.Paused` (`service/WifiIdleScanPolicy.kt`, AOSP lines cited). Privileged installs holding `NETWORK_SETTINGS` keep scanning through `WifiScanner` (`scanner/system/WifiScannerIdleBridge.kt`); sideload cannot.
- **Foreground-service types**: `service/ForegroundServiceTypes.kt` picks the types; microphone only when ultrasonic is enabled and permitted, with a fallback instead of a crash when the type is refused. A service that already holds the microphone type keeps its types when a re-promotion is refused (start command while the app is in the background) instead of falling back to a mask without it.
- **Workers do not call `setForeground()`**: expedited requests plus `getForegroundInfo()` are enough; the explicit call crashed the main process with `ForegroundServiceDidNotStartInTimeException`.
- **Starting scanning from a widget, tile or notification** goes through `surface/ScanControlActivity`: a location/microphone foreground service cannot be started from the background on Android 14. From the UI process use `SurfaceSignals`, never `SurfaceUpdater`.
- **New `AudioRecord` users** register their session with `OwnAudioSessions.add()`, or the mic monitor reports the app's own recording.
- **Privileged permissions**: adding one means updating the manifest, `system/privapp-permissions-flockyou.xml` and `SystemPermissionHelper.PRIVILEGED_PERMISSIONS` together, then running `scripts/check-privapp-allowlist.py`; a missing allowlist entry stops a user build from booting.
- **Diagnostics over ADB**: `adb shell dumpsys activity service com.flockyou/.service.ScanningService` prints `service/ScanningServiceDump.kt` (build, service, restart, power, motion, raw WiFi capture, GNSS checks, tracker-following ledger, quiet trackers). No coordinates, addresses or names go into it: add distances and counts only.
