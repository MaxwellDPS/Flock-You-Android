# Sideload vs System vs OEM Variants

Three product flavors (`sideload`, `system`, `oem`; flavor dimension `installMode`) with different capability tiers, detected at runtime by `PrivilegeModeDetector` (`privilege/PrivilegeMode.kt`). The `oem` flavor has its own source set (`app/src/oem/`). A Google Play flavor exists only as a draft plan (`docs/play-flavor-plan.md`); there is no `play` flavor in `app/build.gradle.kts`.

## Privilege Capabilities Matrix

| Capability | Sideload | System | OEM |
|------------|----------|--------|-----|
| WiFi Throttle Bypass | No (4 scans/2 min) | Only if `NETWORK_SETTINGS` is granted (a signature permission, so normally not) | Yes (`setScanThrottleEnabled` hidden API) |
| Real MAC Addresses | No (randomized) | Reported if `PEERS_MAC_ADDRESS` is granted | Always reported; no scanning code uses the permission |
| Continuous BLE Scan | No (25s scan, 5s cooldown) | Yes (60s scan, 1s cooldown) | Yes |
| IMEI/IMSI Access (permission only; the app reads neither) | No | No | Yes (`READ_PRIVILEGED_PHONE_STATE`) |
| Persistent Process | No | No | Only when built with `-POEM_PERSISTENT_PROCESS=true` (off by default) |
| WiFi Scan Interval | 30s | 30s (10s with the throttle bypass) | 10s |
| Permissions | Runtime requests | Pre-granted via whitelist | Platform-signed |

## Scanners

There is no scanner class per privilege mode. BLE scanning is in the scanning service (`service/BleScannerAccess.kt`, `ScanningServiceScanLoop.kt`), WiFi scanning is `service/WifiScanController.kt` (pacing), cellular is `service/CellularMonitor.kt` (telephony callbacks plus cell-info polling). Privilege-dependent parameters and the WiFi throttle bypass come from `scanner/ScannerModeHelper`.

## OEM Feature Flags (`config/OemFeatureFlags.kt`)

Compile-time flags set in `gradle.properties`; they apply to the `oem` flavor only (sideload and system have fixed values in `app/build.gradle.kts`). All default to `true` except `OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED`. Check with `OemFeatureFlags.FLIPPER_ZERO_ENABLED`, etc. Override on CLI: `./gradlew assembleOemRelease -POEM_FEATURE_FLIPPER_ENABLED=false`

| Flag | Controls |
|------|----------|
| `OEM_FEATURE_FLIPPER_ENABLED` | Flipper Zero RF scanning integration |
| `OEM_FEATURE_ULTRASONIC_ENABLED` | Ultrasonic/audio beacon detection |
| `OEM_FEATURE_ANDROID_AUTO_ENABLED` | Android Auto car UI |
| `OEM_FEATURE_NUKE_ENABLED` | Emergency data wipe (duress PIN, dead man's switch) |
| `OEM_FEATURE_AI_ENABLED` | On-device LLM analysis |
| `OEM_FEATURE_TOR_ENABLED` | Whether the Tor switch is offered. The stored switch alone decides about routing, and it stays visible while it is on (`torControlsShown`) |
| `OEM_FEATURE_MAP_ENABLED` | Map display and geolocation |
| `OEM_FEATURE_ADSB_ENABLED` | Aircraft receiver pages and subsystem |
| `OEM_FEATURE_SELF_UPDATE_ENABLED` | App updates page, daily check and installer (`update/`; feed from `URL_APP_UPDATES`, see `docs/SELF_UPDATE.md`). The flag is for OEM builds; sideload always has the updater, reading the GitHub releases of `URL_GITHUB_REPO` (`GitHubReleases.kt`), and system never has it |
| `OEM_FEATURE_SHANNON_DIAG_ENABLED` | Shannon modem diagnostic capture (OEM flavor only; always off in sideload and system builds) |
| `OEM_FEATURE_WIFI_MONITOR_ENABLED` | WiFi monitor-mode frame capture and the WiFi presence check (OEM flavor only; needs the image's sniffer daemon) |
| `OEM_FEATURE_ESP32_SNIFFER_ENABLED` | ESP32 USB sniffer boards (always on in sideload and system builds) |
| `OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED` | Pre-unlock (direct boot) BLE capture. Skeleton, default `false`; `gradle.properties` says enabling it crashes the `:directboot` process on every boot |

## OEM Build Configuration

OEM package name configurable: `OEM_PACKAGE_NAME` in `gradle.properties`. Network URLs (GitHub, AI model downloads, map tiles, Tor check, OUI database, app update feed) are also OEM-overridable via `gradle.properties`. `OEM_PERSISTENT_PROCESS` (default `false`) sets `android:persistent` for the OEM build.

OEM system integration files generated via: `./gradlew generateOemSystemFiles` (outputs `privapp-permissions-<package>.xml`, `default-permissions-<package>.xml`, `sysconfig-<package>.xml` and `setup-oem-integration.sh` to `app/build/generated/oem/`).
