# Flock You - OEM Integration Guide

This document explains how to build and integrate Flock You in different modes:
- **Sideload**: Standard user-installable APK
- **System**: Privileged system app (priv-app) that is **not** platform-signed
- **OEM**: Platform-signed privileged app built into the OS image

Protection levels quoted below were read from a device running Android 17 (`adb shell pm list permissions -f`).

## Build Variants

The app uses Gradle product flavors to create different builds:

```bash
# Build sideload (standard) version
./gradlew assembleSideloadRelease

# Build system privileged version
./gradlew assembleSystemRelease

# Build OEM embedded version
./gradlew assembleOemRelease
```

### Build Outputs

Paths are relative to `app/build/outputs/apk/` (layout is `<flavor>/<buildType>/`).

| Variant | Output APK | Application ID |
|---------|-----------|----------------|
| Sideload Debug | `sideload/debug/app-sideload-debug.apk` | com.flockyou.debug |
| Sideload Release | `sideload/release/app-sideload-release-unsigned.apk` | com.flockyou |
| System Debug | `system/debug/app-system-debug.apk` | com.flockyou.debug |
| System Release | `system/release/app-system-release-unsigned.apk` | com.flockyou |
| OEM Debug | `oem/debug/app-oem-debug.apk` | com.flockyou.debug (or `<OEM_PACKAGE_NAME>.debug`) |
| OEM Release | `oem/release/app-oem-release-unsigned.apk` | com.flockyou (or `OEM_PACKAGE_NAME`) |

Notes:
- Release APKs are **unsigned** (`-unsigned.apk`) unless a release key is supplied. `app/build.gradle.kts` creates a `release` signingConfig only when all four environment variables `FLOCKYOU_RELEASE_STORE_FILE`, `FLOCKYOU_RELEASE_STORE_PASSWORD`, `FLOCKYOU_RELEASE_KEY_ALIAS` and `FLOCKYOU_RELEASE_KEY_PASSWORD` are set and the keystore file exists; it then applies to the `sideload` and `system` flavors (output `app-<flavor>-release.apk`). The `oem` flavor never uses it: for OEM mode the ROM build signs the APK with the platform key. For presigned System mode without those variables you must sign the APK yourself first.
- CI releases (`.github/workflows/android-ci.yml`) publish signed, attested `FlockYou-<flavor>-v<version>.apk` for all three flavors. A signed OEM APK can still be used with `certificate: "platform"`: `android_app_import` re-signs it.
- Version: local builds are `versionName` `1.0.0` (+ `-system` / `-oem`, + `-debug`), `versionCode` 1. Pass `-PFLOCKYOU_VERSION_NAME=<x.y.z>` (or the environment variable of the same name; optional `FLOCKYOU_VERSION_CODE`) to stamp a release version; the code is derived from the name when not given.
- Debug variants carry the `.debug` application-id suffix, so they do **not** match the `com.flockyou` allowlist / default-grant XMLs in `system/`. Do not embed a debug variant in a ROM without regenerating those files for the `.debug` package.

## Permission Differences by Mode

### Sideload Mode
- Runtime permission requests required
- Subject to WiFi scan throttling (4 scans / 2 minutes)
- BLE scans run in a burst pattern (25 s scan, 5 s gap by default)
- No privileged telephony (modem security events, registration rejects, 2G lockout)
- Battery optimization exemption requires user action

> **Implementation status.** The scanning service selects its behaviour from the detected privilege mode (`ScannerModeHelper`, `WifiScanController`, `OemTelephonyMonitor`). Every privileged call is guarded by a permission check, an SDK gate and a fallback, so a missing grant degrades to sideload behaviour instead of failing. Items that remain unfinished are marked explicitly below.

### System Mode (priv-app, not platform-signed)
- Permissions whose protection level includes `privileged` are granted when listed in the privapp allowlist: `BLUETOOTH_PRIVILEGED`, `LOCAL_MAC_ADDRESS`, `READ_PRIVILEGED_PHONE_STATE`, `READ_PRECISE_PHONE_STATE`, `MODIFY_PHONE_STATE`, `CONNECTIVITY_INTERNAL`, `WATCH_APPOPS`, `SATELLITE_COMMUNICATION`, `START_ACTIVITIES_FROM_BACKGROUND`, `SCHEDULE_EXACT_ALARM`
- **Not** granted: `NETWORK_SETTINGS` (`signature`) and `PEERS_MAC_ADDRESS` (`signature|setup|role`). So WiFi scan throttling stays on (`WifiManager.setScanThrottleEnabled` needs `NETWORK_SETTINGS`) and WiFi scanning pauses in deep doze
- Longer BLE scan windows (60 s scan, 1 s gap). This is chosen from the privilege mode; no BLE code path uses `BLUETOOTH_PRIVILEGED` itself
- Privileged telephony features (`service/telephony/`) run, because they check the granted permission rather than the mode. The app still classifies the install as System, not OEM (OEM needs the platform signature)
- SatelliteManager listeners hold the permission, but a priv-app that is not platform-signed is subject to hidden-API enforcement and the reflective calls may be refused

### OEM Mode (platform-signed)
- Every privileged or signature permission the manifest requests is granted by the platform signature. `READ_CELL_BROADCASTS` is a runtime permission and is granted only through `default-permissions-flockyou.xml`
- Runtime permission wizard is skipped **only if the core runtime permissions are actually granted** (normally via `default-permissions-flockyou.xml`); otherwise the normal permission flow runs. (The same check applies in System mode)
- The scanning service is enabled and auto-started by default (on process start and at boot) until the user stops it (`BootReceiver.initializeOemDefaults`)
- WiFi throttle bypass: while scanning, the app calls `WifiManager.setScanThrottleEnabled(false)`. This is the **device-wide** setting (the same one as Developer options > "Wi-Fi scan throttling"); the previous value is saved and restored when scanning stops
- Longer BLE scan windows (60 s scan, 1 s gap)
- Privileged telephony for cellular anomaly detection (`service/telephony/OemTelephonyMonitor.kt`): modem security events (null/weak cipher, identifier disclosure; `READ_PRIVILEGED_PHONE_STATE`), registration rejects, barring and physical channel config (`READ_PRECISE_PHONE_STATE`), optional temporary 2G lockout (`MODIFY_PHONE_STATE`), emergency-alert plausibility checks (`READ_CELL_BROADCASTS`). The app does not read the device's own IMEI/IMSI in the scanning path
- SatelliteManager listeners (modem state, NTN signal strength, provisioning, enablement) via `SATELLITE_COMMUNICATION`; a live satellite modem link reported by the platform is treated as authoritative
- WiFi scanning in deep doze: while the device is idle `WifiManager.startScan()` is refused for every caller, so a privileged install that holds `NETWORK_SETTINGS` scans through the `android.net.wifi.WifiScanner` system API instead (`scanner/system/WifiScannerIdleBridge.kt`, policy in `service/WifiIdleScanPolicy.kt`, at most one scan per 30 s). Without that grant (sideload, or a priv-app that is not platform-signed) WiFi scanning pauses until idle ends
- Real-time modem access via Shannon diagnostics (`OEM_FEATURE_SHANNON_DIAG_ENABLED`): experimental. The image must give the platform app domain read **and write** access to `/dev/umts_dm0` (own SELinux type for the node, matching rules for the vendor modem services, node mode `0666`). On a Pixel 9 Pro XL NAS messages are decoded when the vendor `dmd` daemon is stopped; no SDM anomaly rule has fired on a device yet (see `oem/SHANNON_INTEGRATION.md`)
- WiFi monitor-mode capture (`OEM_FEATURE_WIFI_MONITOR_ENABLED`): raw 802.11 frames from a sniffer daemon the image must ship, over the local socket `/dev/socket/chaos_wifi_monitor`. No Android permission is involved (the image's SELinux policy decides which app domains may connect); without the daemon the app reports "not available on this system image" and keeps normal WiFi scanning. The capture switch is on the Wi-Fi sensor page (Settings > Protection) and is on by default; capture takes the WiFi chip only while WiFi is not connected. The OEM manifest overlay also adds `com.flockyou.monitor.WifiMonitorShellReceiver` (action `com.flockyou.SET_WIFI_MONITOR`, guarded by `android.permission.DUMP`) to set it from `adb shell`. The same daemon carries the one transmit feature, the WiFi presence check, behind the active-probe authorization. Contract: `docs/WIFI_MONITOR_DAEMON.md`
- Process persistence: **opt-in**. `android:persistent` is declared only by the OEM manifest overlay and only when built with `-POEM_PERSISTENT_PROCESS=true` (default `false`). The app reports "Persistent Process" only when the installed app really carries `FLAG_PERSISTENT`. Without it, the Doze exemption in `sysconfig-flockyou.xml` is what keeps the scanning service from being throttled
- Restart and throttling of the scanner (OEM build): the scanning service runs as a foreground service in the `:scanning` process. It comes back through the boot receiver, the sticky service restart, a one-minute heartbeat alarm, a watchdog alarm and a JobScheduler job; the restart budget (10 attempts per 30 minutes) always refills, so the watchdog never gives up for good. The main process also watches the `:scanning` process (`service/OemScanSupervisor.kt`) and requests a restart the moment it dies. With `-POEM_PERSISTENT_PROCESS=true` that binding ranks the scanning process next to the persistent main process, which protects it from low-memory kills. Battery-adaptive scanning (slower scans, ultrasonic and RF off on a low battery) is **off by default** on the OEM build; the user can turn it on. What the app cannot do for itself and the image has to provide: the `allow-in-power-save` entry, and not restricting the package in any image-specific battery or background policy. A user force-stop ends scanning until the app is opened again unless the process is persistent. Before the first unlock after a reboot nothing runs (see direct boot below)
- Pre-unlock (direct boot) BLE capture: **skeleton, disabled** (`OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED=false`). See "Direct boot capture" below before enabling

### Privileged permissions requested

All of these are in the privapp allowlist (`system/privapp-permissions-flockyou.xml`, which is also the template for `./gradlew generateOemSystemFiles`). On images that enforce the allowlist (user builds), every permission with `privileged` in its protection level must be listed there for a priv-app, or the device does not boot.

| Permission | Protection level | Used for |
|------------|------------------|----------|
| `BLUETOOTH_PRIVILEGED` | signature\|privileged | Only privilege-mode detection; no BLE code path uses it |
| `PEERS_MAC_ADDRESS` | signature\|setup\|role | Only reported ("Real MAC addresses" row); no code path uses it. Not granted to a priv-app |
| `LOCAL_MAC_ADDRESS` | signature\|privileged | Only privilege-mode detection; no code path uses it |
| `READ_PRIVILEGED_PHONE_STATE` | signature\|privileged\|role | Modem security events; reading the allowed network types for the 2G lockout |
| `READ_PRECISE_PHONE_STATE` | signature\|privileged | Precise data/call state, physical channel config, registration failures |
| `MODIFY_PHONE_STATE` | signature\|privileged\|role | OEM cellular hardening controls (e.g. allowed network types) |
| `CONNECTIVITY_INTERNAL` | signature\|privileged | Requested for WiFi scan-throttle control, but the code only needs `NETWORK_SETTINGS` |
| `NETWORK_SETTINGS` | signature | WiFi scan-throttle control; WiFi scans through `WifiScanner` in deep doze. Not granted to a priv-app |
| `WATCH_APPOPS` | signature\|privileged | Device Integrity: name the app that is using the microphone or camera |
| `SCHEDULE_EXACT_ALARM` | signature\|privileged\|appop | Exact alarms for the service restart (`ServiceRestartReceiver`). A priv-app must allowlist it |
| `SATELLITE_COMMUNICATION` | signature\|privileged\|role | SatelliteManager listeners |
| `START_ACTIVITIES_FROM_BACKGROUND` | signature\|privileged\|… | Full-screen emergency alert from the background |

Also in the allowlist but not privileged: `READ_CELL_BROADCASTS` is a runtime (dangerous) permission, granted by `default-permissions-flockyou.xml`, not by the allowlist; `PERSISTENT_ACTIVITY` is a deprecated `normal` permission that has no effect and is not used by any code.

`INTERACT_ACROSS_USERS`, `MANAGE_USERS` and `PACKAGE_USAGE_STATS` are **no longer requested** (no code used them); remove them from any allowlist copied from an older release.

All of these are declared in `app/src/main/AndroidManifest.xml`; there is no separate system-flavor manifest. `app/src/oem/AndroidManifest.xml` adds two permissions for the self-updater, `REQUEST_INSTALL_PACKAGES` and `UPDATE_PACKAGES_WITHOUT_USER_ACTION` (neither is privileged, so neither is in the allowlist), and holds the `android:persistent` attribute, the direct-boot receiver, the WiFi-monitor shell receiver and `AppUpdateReceiver`.

`scripts/check-privapp-allowlist.py` compares the allowlist with the manifest.

The code that uses `MODIFY_PHONE_STATE`, `READ_PRIVILEGED_PHONE_STATE`, `READ_PRECISE_PHONE_STATE` and `READ_CELL_BROADCASTS` checks the grant first and falls back, so a build that is denied them still runs.

### OEM feature flags

Set in `gradle.properties` or with `-P` on the command line; they affect the `oem` flavor only. The `sideload` and `system` flavors have fixed values: every feature on, except Shannon diagnostics, WiFi monitor mode and direct-boot capture, which are off, and the self-updater, which is off in `system`. At runtime the values are read through `config/OemFeatureFlags.kt`.

| Flag | Default | When `false` |
|------|---------|--------------|
| `OEM_FEATURE_FLIPPER_ENABLED` | true | Flipper alert receiver built `android:enabled="false"`; Flipper routes refused |
| `OEM_FEATURE_ULTRASONIC_ENABLED` | true | Ultrasonic settings card and detail route removed; `RECORD_AUDIO` left out of the generated default-permissions file |
| `OEM_FEATURE_ANDROID_AUTO_ENABLED` | true | `FlockYouCarAppService` built `android:enabled="false"` |
| `OEM_FEATURE_NUKE_ENABLED` | true | Emergency Wipe settings entry and route removed; `UsbWatchdogReceiver`, `SimStateReceiver`, `SimStateRelayReceiver`, `NetworkIsolationReceiver`, `BootWatcher` built `android:enabled="false"` |
| `OEM_FEATURE_AI_ENABLED` | true | AI settings entry and route removed |
| `OEM_FEATURE_TOR_ENABLED` | true | Tor / Orbot settings section removed |
| `OEM_FEATURE_MAP_ENABLED` | true | Map, Drones and known-cameras routes removed |
| `OEM_FEATURE_SHANNON_DIAG_ENABLED` | true | Shannon diagnostic monitor not created; `/dev/umts_dm0` is never opened |
| `OEM_FEATURE_WIFI_MONITOR_ENABLED` | true | No monitor-mode capture and no WiFi presence check; `WifiMonitorShellReceiver` built `android:enabled="false"` |
| `OEM_FEATURE_ESP32_SNIFFER_ENABLED` | true | ESP32 USB sniffer settings entry removed and its subsystem not started |
| `OEM_FEATURE_ADSB_ENABLED` | true | Aircraft receiver pages removed and its subsystem not started; the RTL-SDR native library is left out of the APK |
| `OEM_FEATURE_SELF_UPDATE_ENABLED` | true | App updates page removed, no update check; `AppUpdateReceiver` built `android:enabled="false"` |
| `OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED` | **false** | Direct-boot receiver built `android:enabled="false"` |
| `OEM_PERSISTENT_PROCESS` | **false** | `android:persistent="false"` |

Other build properties: `OEM_PACKAGE_NAME` (application ID of the `oem` flavor, default `com.flockyou`), `OEM_ABI_FILTERS` (comma-separated native ABIs to bundle in the `oem` flavor, e.g. `-POEM_ABI_FILTERS=arm64-v8a`; unset = all), and the `URL_*` overrides listed in `gradle.properties`.

Limits that still apply: the manifest keeps requesting `RECORD_AUDIO` and the `microphone` foreground-service type when ultrasonic detection is off (the permission is simply never used), and code for a disabled feature is still present in the APK; the flags gate it at runtime rather than stripping it.

### Direct boot capture (skeleton)

`app/src/oem` adds a direct-boot-aware receiver, `com.flockyou.directboot.DirectBootReceiver`, that can run a Bluetooth-stack-owned BLE scan between boot and first unlock and append raw observations (time, address, name, RSSI) to a bounded file in device-protected storage (`DirectBootObservationBuffer`, 2000 entries / 512 KB).

It is **off by default and must stay off for now**:

- Android creates `FlockYouApplication` in every process, including the receiver's `:directboot` process. The application's start-up path uses credential-protected storage, which is unavailable before first unlock, so enabling the receiver today crashes that process on every boot. The application must first be made safe before unlock.
- Nothing drains the buffer into the detection pipeline yet.
- Device-protected storage is not protected by the user's credential, so the buffer is readable on a seized device that has been booted but never unlocked. It holds no location and is deleted when drained.

### Generated system files (`generateOemSystemFiles`)

`./gradlew generateOemSystemFiles` renders the three XML files in `system/` for the configured `OEM_PACKAGE_NAME` (it replaces the `package="com.flockyou"` attribute and nothing else) and writes them, with a helper script, to `app/build/generated/oem/`:

| Output | Source template |
|--------|-----------------|
| `privapp-permissions-<package>.xml` | `system/privapp-permissions-flockyou.xml` |
| `default-permissions-<package>.xml` | `system/default-permissions-flockyou.xml` (the `RECORD_AUDIO` line is dropped when `OEM_FEATURE_ULTRASONIC_ENABLED=false`) |
| `sysconfig-<package>.xml` | `system/sysconfig-flockyou.xml` |
| `setup-oem-integration.sh <aosp-root> [vendor-dir]` | Copies the three files to `<aosp-root>/vendor/<vendor-dir>/` under their `-flockyou.xml` names |

`<package>` is the package name with dots replaced by dashes (`com-flockyou`). The task also runs automatically before `assembleOemRelease`; its parts are `generatePrivappPermissions`, `generateDefaultPermissions` and `generateSysconfig`. It does not generate `Android.bp`, SELinux policy or init files.

### A note on `.debug` builds

The `debug` build type appends `.debug` to the application ID. `oemDebug` / `systemDebug` therefore install as `com.flockyou.debug`, which the allowlist, default-permissions and sysconfig files (all keyed on `com.flockyou`) do not match: on an image that enforces the allowlist such a priv-app stops the device from booting, and elsewhere it gets no privileged permissions. Debug APKs are also debuggable, which lets anyone with adb run code with the app's permissions. Put release builds in system images.

## System App Installation (writable system partition only)

Pushing files into a system partition needs `adb root` and `adb remount`, i.e. a `userdebug`/`eng` build with verity disabled. It is **not possible on a locked `user` build** (GrapheneOS, ChaOS, stock Pixel): there the app has to be built into the image (see "GrapheneOS Integration"). The privapp and default-permissions files must sit on the same partition as the APK.

```bash
./gradlew assembleSystemRelease
# sign app-system-release-unsigned.apk with your release key first (apksigner) -> app-system-release.apk

adb root && adb remount
adb shell mkdir -p /system_ext/priv-app/FlockYou
adb push app/build/outputs/apk/system/release/app-system-release.apk /system_ext/priv-app/FlockYou/FlockYou.apk
adb push system/privapp-permissions-flockyou.xml /system_ext/etc/permissions/
adb push system/default-permissions-flockyou.xml /system_ext/etc/default-permissions/
adb push system/sysconfig-flockyou.xml /system_ext/etc/sysconfig/
adb shell chmod 644 /system_ext/priv-app/FlockYou/FlockYou.apk /system_ext/etc/permissions/privapp-permissions-flockyou.xml
adb reboot
```

> The allowlist must list **every** permission with `privileged` in its protection level that the manifest requests (including `SATELLITE_COMMUNICATION` and `SCHEDULE_EXACT_ALARM`). On `user` builds a priv-app that requests one that is not allowlisted stops the device from booting.

## GrapheneOS Integration

Pre-built integration files are available in the `system/` directory:

| File | Purpose |
|------|---------|
| `system/Android.bp` | Soong module `FlockYou` (`android_app_import`, `privileged`, `system_ext_specific`, `certificate: "platform"`) plus the three XML files as `prebuilt_etc` |
| `system/Android.mk` | Legacy Make module (use **instead of** `Android.bp`, never alongside it — both define module `FlockYou`). Not usable on soong-only trees such as Android 17 GrapheneOS |
| `system/flockyou.mk` | Adds `FlockYou` to `PRODUCT_PACKAGES` |
| `system/integrate-grapheneos.sh` | Automated integration script |
| `system/privapp-permissions-flockyou.xml` | Privileged permissions allowlist |
| `system/default-permissions-flockyou.xml` | Runtime permissions pre-grant (location, Bluetooth, nearby WiFi, phone state, cell broadcasts, microphone, notifications) |
| `system/sysconfig-flockyou.xml` | Doze / App Standby exemption (`allow-in-power-save`) |

With these files the app is installed to `/system_ext/priv-app/FlockYou/`.

### Quick Integration (Automated)

Use the provided helper script:

```bash
# Build and integrate with platform signing (OEM mode)
./system/integrate-grapheneos.sh ~/grapheneos

# Or with pre-signed APK (System mode)
./system/integrate-grapheneos.sh ~/grapheneos presigned
```

The script will:
1. Build the appropriate APK if not already built (accepts the `-unsigned` release output)
2. Copy `Android.bp`, `flockyou.mk`, the three XML files and the APK to `vendor/flockyou/` (not `Android.mk`)
3. If `OEM_PACKAGE_NAME` is customised, use the XMLs from `./gradlew generateOemSystemFiles` instead of the static `com.flockyou` ones
4. Configure signing mode (`presigned` requires an APK you have already signed)
5. Display next steps

### Manual Integration

#### 1. Copy integration files to your source tree

```bash
mkdir -p ~/grapheneos/vendor/flockyou
cp system/Android.bp ~/grapheneos/vendor/flockyou/
cp system/flockyou.mk ~/grapheneos/vendor/flockyou/
cp system/privapp-permissions-flockyou.xml ~/grapheneos/vendor/flockyou/
cp system/default-permissions-flockyou.xml ~/grapheneos/vendor/flockyou/
cp system/sysconfig-flockyou.xml ~/grapheneos/vendor/flockyou/

# Build and copy the APK (unsigned; the ROM build signs it with the platform key)
./gradlew assembleOemRelease
cp app/build/outputs/apk/oem/release/app-oem-release-unsigned.apk ~/grapheneos/vendor/flockyou/FlockYou.apk
```

#### 2. Add to the product makefile

```makefile
# Option A: Include the makefile
$(call inherit-product, vendor/flockyou/flockyou.mk)

# Option B: Add directly
PRODUCT_PACKAGES += FlockYou
```

#### 3. Build your ROM

```bash
source build/envsetup.sh
lunch <target>
m
```

### Platform Signing (OEM Mode)

OEM mode needs the APK signed with the image's platform certificate. With `certificate: "platform"` the build signs the APK with the tree's platform key; GrapheneOS release signing (`script/generate-release.sh`, i.e. `sign_target_files_apks`) then re-signs it with the release platform key of each device. Ship the APK unsigned (or signed: `android_app_import` replaces the signature).

To sign an APK with platform keys by hand (e.g. to install an update over adb on a device whose image already contains the app):

```bash
zipalign -f -p 4 app-oem-release-unsigned.apk aligned.apk

# Using AOSP signing tools
java -jar signapk.jar platform.x509.pem platform.pk8 aligned.apk app-oem-release.apk

# Using apksigner
apksigner sign --key platform.pk8 --cert platform.x509.pem --out app-oem-release.apk aligned.apk
```

On GrapheneOS an out-of-band update to a system app also needs fs-verity: sign with `--v4-signing-enabled true` and install the APK and its `.idsig` in one `pm install-create` / `install-write` / `install-commit` session (see ChaOS `./chaos app push` below).

### Pre-signed APK (System Mode)

If you prefer to use a pre-signed APK (with your own release key), modify `Android.bp`:

```diff
- certificate: "platform",
+ presigned: true,
```

A presigned priv-app is not platform-signed, so it runs in System mode and receives only the privileged permissions listed in `privapp-permissions-flockyou.xml`. Signature-only permissions (`NETWORK_SETTINGS`, `PEERS_MAC_ADDRESS`) are not granted.

### Worked example: ChaOS

ChaOS (a GrapheneOS fork, Android 17, soong-only build) does not use the files in `system/`. Its `./chaos app add` generates the integration from the APK itself (`branding/apps.py`):

```bash
./chaos app add FlockYou-oem-v<version>.apk --name FlockYou --grant-runtime --power-save-allowlist
# --cert platform (default) | presigned; --no-privileged installs to /product/app
```

This writes `vendor/chaos/apps/FlockYou/` (`app.json`, the APK, and generated `privapp-permissions.xml`, `default-permissions.xml`, `sysconfig.xml`) and regenerates `vendor/chaos/apps/Android.bp` and `apps.mk`. The module `ChaOS_FlockYou` is an `android_app_import` with `certificate: "platform"`, `privileged: true`, `product_specific: true` and `dex_preopt` disabled, installed to `/product/priv-app/ChaOS_FlockYou/`. Differences from this repo's files: the allowlist lists **every** permission the APK requests (so a missing entry cannot cause a boot loop), `--grant-runtime` pre-grants every runtime permission the APK requests (including `CAMERA`), and the Doze exemption is `/product/etc/sysconfig/chaos-com.flockyou.xml`. Debuggable APKs are refused.

`./chaos app push FlockYou --apk <apk>` signs an APK with the connected device's platform key (v4 signature included) and installs it over adb as an update to the system app in `/data`; `./chaos app revert FlockYou` removes the update. Shannon access is the build option `SHANNON_DIAG=1` (`remote/shannon.sh`: node type `chaos_shannon_diag_device`, mode 0666, access for platform app domains), and the vendor DM daemon is controlled by `DMD` / `persist.chaos.dmd`. WiFi monitor mode is `WIFI_MONITOR=1` (Pixel 9 family: daemon `chaos_wifimon` in `vendor/chaos/wifimon`, socket `/dev/socket/chaos_wifi_monitor`, clients limited to platform-signed app domains). See the ChaOS README ("Customize", "Shannon modem diagnostics", "Wi-Fi monitor mode").

## CalyxOS / LineageOS Integration

Not tested. The `Android.bp` module and XML files are plain AOSP Soong / sysconfig and should apply to other AOSP-based trees; check the target's partition layout and allowlist enforcement.

## Runtime Detection

The app detects its privilege level at runtime (`privilege/PrivilegeMode.kt`). OEM requires a platform signature **and** a granted `READ_PRIVILEGED_PHONE_STATE`; System is any other system/priv-app install (or one holding `PEERS_MAC_ADDRESS`, `BLUETOOTH_PRIVILEGED` or `LOCAL_MAC_ADDRESS`); everything else is Sideload.

```kotlin
// Check current mode
val mode = PrivilegeModeDetector.detect(context)
when (mode) {
    is PrivilegeMode.Sideload -> // Standard mode
    is PrivilegeMode.System -> // Privileged system app
    is PrivilegeMode.OEM -> // Platform-signed OEM app
}

if (mode.canDisableWifiThrottling) {
    // System mode: only when NETWORK_SETTINGS is granted; OEM mode: always true
}
if (mode.hasPrivilegedPhoneAccess) {
    // OEM mode only (System mode reports false even when the permission is granted)
}
```

## Scanner Architecture

There is one scanning path for all build modes; the mode changes its timing and what it may bypass:

| Concern | Code | Behaviour by mode |
|---------|------|-------------------|
| WiFi throttle bypass and scan interval | `scanner/ScannerModeHelper.kt`, `service/WifiScanController.kt` | With `NETWORK_SETTINGS`: throttle off while scanning, interval capped at 10 s; otherwise the configured interval under the platform throttle |
| WiFi in deep doze | `scanner/system/WifiScannerIdleBridge.kt`, `service/WifiIdleScanPolicy.kt` | With `NETWORK_SETTINGS`: `WifiScanner`, at most every 30 s; otherwise paused |
| BLE timing | `service/ScanningServiceScanLoop.kt` | System/OEM: 60 s scan, 1 s gap; Sideload: 25 s / 5 s |
| Privileged telephony | `service/telephony/OemTelephonyMonitor.kt` | Started for System/OEM; each feature checks its permission |

## Verification

The Settings screen has no row that shows the build mode or privilege level. After installation, check from the shell:

```bash
# versionName ends in -system or -oem; codePath shows the image copy and any update in /data
adb shell dumpsys package com.flockyou | grep -E "versionName|codePath"
# privileged permissions actually granted
adb shell dumpsys package com.flockyou | grep -E "BLUETOOTH_PRIVILEGED|NETWORK_SETTINGS|READ_PRIVILEGED_PHONE_STATE"
# OEM mode, while scanning: device-wide throttle switched off
adb shell dumpsys wifi | grep wifi_scan_throttle_enabled
```

`MainActivity` logs `Privilege mode detected: ...` and `Build mode: ...` at info level at start-up; release builds strip info and debug log calls (`app/proguard-rules.pro`), so those lines appear in debug builds only.

Or programmatically:

```kotlin
val summary = SystemPermissionHelper.getPermissionSummary(context)
Log.d("FlockYou", summary.toDisplayString())
```

## Troubleshooting

### Permissions Not Granted

If privileged permissions aren't granted:

1. Verify the privapp-permissions XML is in `etc/permissions/` of the same partition as the APK
2. Check the package name matches exactly (no `.debug` suffix)
3. Ensure the APK is in priv-app, not the regular app directory
4. Permissions that are `signature` only (`NETWORK_SETTINGS`, `PEERS_MAC_ADDRESS`) need the platform signature; the allowlist cannot grant them
5. Check logcat for permission denial messages:
   ```bash
   adb logcat | grep -i "permission\|flockyou"
   ```

### WiFi Throttling Not Disabled

The bypass needs API 30+ and `NETWORK_SETTINGS` (platform signature). `WifiManager.setScanThrottleEnabled` is a system API the app calls by reflection:

1. Check `NETWORK_SETTINGS` is granted (see Verification)
2. If the method is missing on the ROM, the app logs `setScanThrottleEnabled method not available` and keeps scanning under the platform throttle
3. `adb shell dumpsys wifi | grep wifi_scan_throttle_enabled` shows the current state (on Android 11+ it is not stored in `settings global`)

### BLE Scan Gaps

System/OEM installs scan in 60 s windows with 1 s gaps; sideload installs in 25 s windows with 5 s gaps. Battery-adaptive mode and boost mode scale these values. The choice depends only on the detected privilege mode, not on `BLUETOOTH_PRIVILEGED`.

## Security Considerations

> **Important**: System/OEM installations grant significant device access. Understand the trade-offs before deploying.

### The Privilege Paradox

Installing Flock You as a system or OEM app creates a security trade-off:

| Capability | Benefit (Detection) | Risk (If Compromised) |
|------------|---------------------|----------------------|
| `READ_PRIVILEGED_PHONE_STATE` / `READ_PRECISE_PHONE_STATE` | Modem security events, registration rejects | Could read device and subscriber identifiers (IMEI/IMSI) |
| `MODIFY_PHONE_STATE` | Temporary 2G lockout | Could change radio settings |
| `NETWORK_SETTINGS` (with `CONNECTIVITY_INTERNAL`) | Disable WiFi scan throttling; WiFi scans in deep doze | Could change network configuration and scan aggressively |
| `WATCH_APPOPS` | Name the app using the microphone or camera | Could observe which apps use sensors and when |
| `START_ACTIVITIES_FROM_BACKGROUND` | Alert user immediately | Could launch phishing overlays |
| `QUERY_ALL_PACKAGES` (all modes) | Device Integrity monitoring-app audit | Sees every installed app |
| Platform signature | Signature permissions, hidden-API exemption, `platform_app` SELinux domain (Shannon node and monitor socket on images that allow it) | Raw modem diagnostics and commands, WiFi monitor mode, every permission granted to the platform certificate |

### Attack Surface by Installation Mode

#### Sideload Mode (Lowest Risk)
```
Attack Surface: Application sandbox only
Compromise Impact: Limited to app's data directory and granted runtime permissions
Recovery: Uninstall app
```
- No privileged permissions
- Subject to all Android security restrictions
- Standard app sandboxing applies

#### System Mode (Medium Risk)
```
Attack Surface: Privileged app permissions
Compromise Impact: Access to privileged APIs, installation in the OS image
Recovery: Disable / uninstall for the user, or ship an image without it
```
- Pre-granted privileged permissions, including device identifiers via `READ_PRIVILEGED_PHONE_STATE`
- Survives app data clear and factory reset (the APK is part of the image); can be disabled per user via adb

#### OEM Mode (Highest Risk)
```
Attack Surface: Platform certificate trust
Compromise Impact: Everything the platform certificate grants
Recovery: Ship an image without the app
```
- Platform signature grants all signature permissions it requests and exempts it from hidden-API enforcement
- Runs under its own app uid in the `platform_app` SELinux domain (not as `system`), so it cannot modify verified-boot partitions
- On images that allow it, direct access to the modem diagnostic node and WiFi monitor mode
- Survives factory reset (the APK is part of the image; its data is wiped)

### Specific Risk Scenarios

#### 1. Supply Chain Attack
**Risk**: Malicious code injected into the APK before signing
```
Vector: Compromised build system, dependency poisoning, or malicious contributor
Impact: Attacker gains whatever privileges the app has
```
**Mitigations**:
- Verify SLSA attestation on all APKs: `gh attestation verify FlockYou-<flavor>-v<version>.apk --owner MaxwellDPS`
- Build from source and audit changes
- Pin dependency versions in build.gradle

#### 2. Compromised Update
**Risk**: Malicious update pushed to installed system app
```
Vector: Compromised signing key, or sideloaded malicious APK with same package name
Impact: Privilege escalation if update has higher privileges
```
**Mitigations**:
- An update to a system app must carry the same signature as the image copy
- Platform-signed apps can only be updated by platform-signed APKs; protect the platform key
- On GrapheneOS an out-of-band system-app update also needs a matching fs-verity signature (`.idsig`)
- Use verified boot to detect system partition modifications

#### 3. Data Exfiltration
**Risk**: App collects sensitive data and sends it to attacker
```
Vector: Malicious code in app, or compromised network library
Impact: Location history, cell history, nearby device information leaked
```
**Mitigations**:
- The app requests `INTERNET` (map tiles, AI model and OUI database downloads, Tor check, app updates). The endpoints are the `URL_*` build fields in `app/build.gradle.kts`
- Use network monitoring to detect unexpected connections
- Review source code for data collection patterns

#### 4. Privilege Escalation
**Risk**: Attacker uses app's privileges to attack other system components
```
Vector: IPC vulnerabilities, intent injection, or confused deputy attacks
Impact: Attacker gains access beyond app's intended scope
```
**Mitigations**:
- ContentProviders are not exported
- Exported components to review (`app/src/main/AndroidManifest.xml`): `MainActivity` (launcher); `BootReceiver` and the nuke `BootWatcher` and `SimStateReceiver`, exported without a permission to receive system broadcasts; `FlockYouCarAppService` for Android Auto; the widget providers `StatusWidgetProvider` and `CompactStatusWidgetProvider`; and the Quick Settings tiles `QuickWipeTileService`, `ScanToggleTileService` and `ThreatStatusTileService`, which require `BIND_QUICK_SETTINGS_TILE`. The OEM flavor adds `WifiMonitorShellReceiver`, exported and guarded by `android.permission.DUMP`. `ServiceRestartJobService` is not exported and requires `BIND_JOB_SERVICE`

### Mitigation Strategies

#### For ROM Builders

1. **Audit the code** before including in your build:
   ```bash
   # Review all permissions requested
   aapt2 dump permissions app-oem-release-unsigned.apk

   # Check exported components
   aapt2 dump xmltree --file AndroidManifest.xml app-oem-release-unsigned.apk | grep -i export

   # Network endpoints
   grep -n "URL_" app/build.gradle.kts gradle.properties
   ```

2. **Use System mode instead of OEM** unless you specifically need:
   - WiFi scan-throttle bypass and deep-doze WiFi scanning (`NETWORK_SETTINGS`)
   - Shannon diagnostics or WiFi monitor mode
   - SatelliteManager listeners without hidden-API refusals

3. **Restrict permissions further** (System mode only) by modifying the allowlist. A platform-signed app gets these permissions from its signature, so the allowlist cannot restrict an OEM install. Do not simply delete entries: on `user` builds a privileged permission that the manifest requests but the allowlist neither grants nor denies stops the device from booting. Use `<deny-permission>` for each one you withhold:
   ```xml
   <!-- Minimal allowlist for detection without telephony / sensor access -->
   <privapp-permissions package="com.flockyou">
       <permission name="android.permission.BLUETOOTH_PRIVILEGED"/>
       <permission name="android.permission.CONNECTIVITY_INTERNAL"/>
       <permission name="android.permission.SCHEDULE_EXACT_ALARM"/>
       <!-- Explicitly deny everything else privileged that the manifest requests -->
       <deny-permission name="android.permission.READ_PRIVILEGED_PHONE_STATE"/>
       <deny-permission name="android.permission.LOCAL_MAC_ADDRESS"/>
       <deny-permission name="android.permission.START_ACTIVITIES_FROM_BACKGROUND"/>
       <deny-permission name="android.permission.READ_PRECISE_PHONE_STATE"/>
       <deny-permission name="android.permission.MODIFY_PHONE_STATE"/>
       <deny-permission name="android.permission.SATELLITE_COMMUNICATION"/>
       <deny-permission name="android.permission.WATCH_APPOPS"/>
   </privapp-permissions>
   ```
   Runtime permissions (e.g. `READ_CELL_BROADCASTS`, `RECORD_AUDIO`) are controlled by `default-permissions-flockyou.xml`, not by this file.

4. **SELinux policy** (advanced): this repository ships no policy that confines the app. A platform-signed app runs in `platform_app`; confining it further would need its own domain via `seapp_contexts`. `neverallow` rules only fail the build if something grants the access; they do not remove access.

#### For End Users

1. **Prefer sideload mode** for personal devices unless you have a specific need for enhanced detection

2. **Verify builds** before installing:
   ```bash
   # Check APK signature
   apksigner verify --print-certs FlockYou-<flavor>-v<version>.apk

   # Verify attestation
   gh attestation verify FlockYou-<flavor>-v<version>.apk --owner MaxwellDPS
   ```

3. **Monitor app behavior**:
   ```bash
   # Watch for unexpected network activity
   adb shell dumpsys netstats detail | grep flockyou

   # Check what the app is accessing
   adb shell dumpsys package com.flockyou | grep "granted=true"
   ```

4. **Use a dedicated device** for high-risk scenarios rather than your primary phone

### Trust Model Summary

| If you trust... | Use this mode |
|-----------------|---------------|
| Only yourself (build from source, audit code) | OEM with platform signing |
| The project maintainers and CI/CD | System with a presigned APK |
| No one (maximum caution) | Sideload only |

### Incident Response

If you suspect the app has been compromised:

**Sideload Mode**:
```bash
adb uninstall com.flockyou
```

**System and OEM Mode**:
```bash
adb shell pm disable-user --user 0 com.flockyou
adb shell pm uninstall -k --user 0 com.flockyou
# The image copy stays on the device; full removal needs an image without the app
# (ChaOS: ./chaos app rm FlockYou, rebuild, install the update)
```

## Data Collection & The Surveillance Paradox

> **To detect if you're being surveilled, this app must surveil you first.**

### What Data Is Collected

The app keeps a local, encrypted database (`data/repository/Database.kt`):

| Table | What's Stored | Removed by |
|-------|---------------|------------|
| `detections` | Detected devices, signal, time; GPS position when "store location" is on (default on in every build) | Retention (4 hours, 1, 3, 7 or 30 days; default 3 days), clear, wipe |
| `drone_flights` | Remote ID flight tracks, operator position | Retention, clear, wipe |
| `cell_sightings` | Serving cell, signal, timing advance, your position (if "store location" is on); up to 500 per cell / 20,000 total | Retention, clear, wipe |
| `tracker_sightings` | Sightings of Bluetooth trackers, your position (if "store location" is on); at most 24 hours | Retention, clear, wipe |
| `wifi_place_sightings` | Access points and the places you heard them (only while "store location" is on); at most 30 days | Retention, clear, wipe |
| `aircraft_sightings` | Aircraft the receiver heard; no positions | Retention, clear, wipe |
| `detector_readings` | The detector's measurements behind a detection; no coordinates | With its detection |
| `probe_runs`, `probe_observations` | Active-probe runs and what they observed | Retention; Quick Wipe, ephemeral mode, Emergency Wipe |
| `seen_cell_towers` | Cell ID, LAC/TAC, MCC/MNC, operator, signal range, first/last seen, position (if "store location" is on) | Retention, clear, wipe |
| `cellular_events` | Cellular timeline and anomalies, position (if "store location" is on) | Retention, clear, wipe |
| `trusted_cells` | Per-cell sighting counts (a cell is trusted from 5 sightings and 24 hours after it was first seen), with up to 10 positions each, **stored whatever the "store location" setting says** | Not by retention; Quick Wipe, clearing cellular history, ephemeral mode, Emergency Wipe |
| `own_devices` | Devices the user marked as their own | Not by retention; Quick Wipe, Emergency Wipe |

Further on-disk stores outside the database (remembered WiFi network fingerprints, tyre-sensor history, device-integrity events, saved places, scan captures, cached map tiles) are listed in `data/EphemeralStoredDataPurge.kt`. Ultrasonic, satellite and RF analysis history is held in memory by the service only.

### The Forensic Risk

**If your device is seized, lost, or forensically examined**, this data can reveal:

- **Where you have been** (positions on detections, cell sightings, trusted cells)
- **Your daily patterns** (trusted cell history shows routine)
- **Networks near you or joined** (WiFi detections and network fingerprints)
- **Devices near you** (Bluetooth scan results with timestamps)
- **Your cellular provider** (MCC/MNC, operator)

This is exactly the kind of data law enforcement, border agents, or adversaries would want.

### Database Encryption

The detection database is encrypted with SQLCipher. Its passphrase is wrapped by an Android Keystore key:

```
Database: flockyou_database_encrypted (SQLCipher)
Passphrase: 32 random bytes, stored wrapped with AES/GCM/NoPadding (256-bit key)
Wrapping key: Android Keystore alias flockyou_db_key_v2; StrongBox when available, else TEE, else software-only
```

**Current Implementation** (`DatabaseKeyManager` in `data/repository/Database.kt`):
- Passphrase generated on first launch
- Wrapping key requested StrongBox-backed, falling back to TEE and, as a last resort, a software-only key; it does not require user authentication and does not set `setUnlockedDeviceRequired`, because the database must open in the background and while the device is locked
- Database encrypted at rest
- Key usable whenever the app runs (after first unlock)

### Encryption Limitations

| Threat | Protected? | Why |
|--------|------------|-----|
| Casual device theft | ✅ Yes | Database file is encrypted |
| Forensic extraction before first unlock | ✅ Yes | File-based encryption plus SQLCipher; the app cannot run |
| Forensic extraction after first unlock, screen locked | ⚠️ Partial | The key is usable without unlocking, so a tool that gets code execution as the app can decrypt |
| Forensic extraction (unlocked device) | ❌ No | App can decrypt, so can forensic tools |
| Device seizure with compelled unlock | ❌ No | Once unlocked, data is accessible |
| Malware on device | ❌ No | Malware with the app's privileges can read it |
| Cloud backup / device transfer | ✅ Yes | `allowBackup="false"`; backup and data-extraction rules exclude all app data |

### Would Auth-Bound Keys Help?

**Short answer: Marginal improvement, not a solution.** The key is already hardware-backed where possible; what it lacks is binding to user authentication:

```kotlin
// Hypothetical auth-bound key (the app already requests StrongBox; the other
// three settings are NOT used for the database key)
KeyGenParameterSpec.Builder(...)
    .setIsStrongBoxBacked(true)           // Use dedicated security chip
    .setUserAuthenticationRequired(true)   // Require unlock
    .setUserAuthenticationValidityDurationSeconds(300) // Re-auth every 5 min
    .setUnlockedDeviceRequired(true)       // Only when device unlocked
```

Why it doesn't solve the problem:

1. **The app needs to read the data to function**
   - Detection queries historical data (trusted cells, seen towers)
   - If the app can read it, forensic tools can too (when device is unlocked)

2. **Background service contradiction**
   - The scanning service runs continuously as a foreground service, also with the screen locked
   - It needs database access to detect anomalies, so it cannot wait for user authentication

3. **StrongBox availability**
   - All GrapheneOS-supported Pixels have StrongBox (Titan M2); other devices may not, and the app then falls back to TEE or software keys

#### What Actually Helps

| Mitigation | In the app | Trade-off |
|------------|------------|-----------|
| **Minimal retention** (4 hours to 3 days) | Privacy settings | Less historical anomaly detection |
| **Manual purge before risk** (Quick Wipe tile / action) | Yes | Requires user action |
| **Auto-purge on screen lock** | Privacy setting, default off | Loses history on every lock |
| **Duress PIN / emergency wipe** (Emergency Wipe settings, `OEM_FEATURE_NUKE_ENABLED`) | Yes | Complex UX, legal implications |
| **No location storage** ("store location", on by default) | Yes; trusted-cell positions are still kept | Reduced detection capability |
| **Ephemeral mode** (detections kept in RAM only) | Privacy setting, default off | No persistence across service restarts |
| **Remote wipe** | Not implemented | — |

### Recommended Configurations by Threat Model

#### Journalist/Activist (Seizure Risk)

```
Retention: 4 hours or 1 day
Location storage: Disabled
Pre-crossing routine: Clear all data (including cellular history)
Consider: Ephemeral mode, duress PIN
```

#### Security Researcher (Testing)

```
Retention: 7 days
Full features: Enabled
Export regularly: For analysis
Clear before: Travel, sensitive meetings
```

#### General Privacy User

```
Retention: 3 days (default) up to 30 days
Ultrasonic: Disabled (the default; it is opt-in)
Location: Keep enabled for anomaly detection
```

#### High-Security Deployment (OEM)

```
Mode: System (not OEM) unless the OEM-only features are required
Retention: 3 days (the default in every flavor)
Audit: Regular log review
```

### Privacy Controls (current behaviour)

- **Ephemeral mode** (`data/PrivacySettings.kt`, off by default): detections are kept in RAM only and lost when the service restarts. Switching it on deletes the stored data listed in `data/EphemeralStoredDataPurge.kt` (detections, drone flights, cell tower history, WiFi network fingerprints, tyre-sensor history, active-probe runs, device-integrity events, export copies); every writer of those stores checks the flag. Settings, saved places, scan captures, own-device marks and cached map tiles are kept.
- **Store location with detections** (default on in every build): when off, positions are stripped from detections, cell sightings, seen towers and cellular events. Trusted-cell positions are kept regardless (they are the baseline for familiar-area scoring).
- **Retention**: 4 hours, 1, 3, 7 or 30 days; default 3 days in every flavor (`RetentionPeriod`). Applies to detections, drone flights, cell, tracker, WiFi place and aircraft sightings, cellular events, seen towers and active-probe runs.
- **Emergency Wipe** (`data/NukeSettings.kt`, off by default): wipes the database, settings and cache, with a 3-pass overwrite by default. Triggers: duress PIN on the app lock screen (`security/DuressAuthenticator.kt`, optionally showing an empty app afterwards), USB data/ADB connection, failed app-unlock attempts, dead-man switch, network isolation, SIM removal, rapid reboots, geofenced danger zones.

### Transparency Summary

**This app collects significant data locally. No encryption scheme fully protects against:**
- Unlocked device forensics
- Compelled cooperation
- Malware with equivalent privileges

**The best protection is minimizing what's stored:**
- Use shortest retention period acceptable for your use case
- Manually clear data before high-risk situations
- Consider whether you need all detection features enabled

## License

This integration guide and associated code is provided under the same license as the main Flock You application.
