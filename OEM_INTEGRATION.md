# Flock You - OEM Integration Guide

This document explains how to build and integrate Flock You in different modes:
- **Sideload**: Standard user-installable APK
- **System**: Privileged system app (installed in /system/priv-app)
- **OEM**: Platform-signed OEM embedded app (maximum privileges)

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
| OEM Debug | `oem/debug/app-oem-debug.apk` | com.flockyou.debug |
| OEM Release | `oem/release/app-oem-release-unsigned.apk` | com.flockyou (or `OEM_PACKAGE_NAME`) |

Notes:
- Release APKs are **unsigned** (`-unsigned.apk`) unless a release key is supplied. `app/build.gradle.kts` creates a `release` signingConfig only when all four environment variables `FLOCKYOU_RELEASE_STORE_FILE`, `FLOCKYOU_RELEASE_STORE_PASSWORD`, `FLOCKYOU_RELEASE_KEY_ALIAS` and `FLOCKYOU_RELEASE_KEY_PASSWORD` are set and the keystore file exists; it then applies to the `sideload` and `system` flavors (output `app-<flavor>-release.apk`). The `oem` flavor never uses it: for OEM mode the ROM build signs the APK with the platform key. For presigned System mode without those variables you must sign the APK yourself first.
- Version: local builds are `versionName` `1.0.0` (+ `-system` / `-oem`, + `-debug`), `versionCode` 1. Pass `-PFLOCKYOU_VERSION_NAME=<x.y.z>` (or the environment variable of the same name; optional `FLOCKYOU_VERSION_CODE`) to stamp a release version; the code is derived from the name when not given.
- Debug variants carry the `.debug` application-id suffix, so they do **not** match the `com.flockyou` allowlist / default-grant XMLs in `system/`. Do not embed a debug variant in a ROM without regenerating those files for the `.debug` package.

## Permission Differences by Mode

### Sideload Mode
- Runtime permission requests required
- Subject to WiFi scan throttling (4 scans / 2 minutes)
- BLE duty cycling enforced by OS
- No IMEI/IMSI access
- Battery optimization exemption requires user action
- MAC addresses may be randomized

> **Implementation status.** The scanning service now selects its behaviour from the detected privilege mode: the WiFi scan-throttle bypass and continuous BLE scanning are wired into `ScanningService` for system/OEM installs. Every privileged call is still guarded by a permission check, an SDK gate and a fallback, so a missing grant degrades to sideload behaviour instead of failing. Items that remain unfinished are marked explicitly below.

### System Mode (priv-app)
- Many permissions pre-granted via privapp-permissions whitelist
- WiFi scan throttling disabled via `WifiManager.setScanThrottleEnabled` **only when `NETWORK_SETTINGS` is held**. That is a signature permission, so a priv-app that is not platform-signed does not get it and keeps throttled scanning
- BLE continuous scanning with BLUETOOTH_PRIVILEGED
- Real MAC addresses where `PEERS_MAC_ADDRESS` / `LOCAL_MAC_ADDRESS` are granted
- Still no IMEI/IMSI (requires platform signature)

### OEM Mode (platform-signed)
- All privileged permissions in the manifest are granted by signature
- Runtime permission wizard is skipped **only if the core runtime permissions are actually granted** (normally via `default-permissions-flockyou.xml`); otherwise the normal permission flow runs
- WiFi throttle bypass and continuous BLE scanning
- Privileged telephony for IMSI-catcher detection (`READ_PRIVILEGED_PHONE_STATE`, `READ_PRECISE_PHONE_STATE`, `MODIFY_PHONE_STATE`, `READ_CELL_BROADCASTS`)
- SatelliteManager listeners (modem state, NTN signal strength, provisioning, enablement) via `SATELLITE_COMMUNICATION`; a live satellite modem link reported by the platform is treated as authoritative
- WiFi scanning in deep doze: while the device is idle `WifiManager.startScan()` is refused for every caller, so a privileged install that holds `NETWORK_SETTINGS` scans through the `android.net.wifi.WifiScanner` system API instead (`scanner/system/WifiScannerIdleBridge.kt`, policy in `service/WifiIdleScanPolicy.kt`, at most one scan per 30 s). Without that grant (sideload, or a priv-app that is not platform-signed) WiFi scanning pauses until idle ends
- Real-time modem access via Shannon diagnostics (`OEM_FEATURE_SHANNON_DIAG_ENABLED`): experimental. The image must give the app read **and write** access to `/dev/umts_dm0` (own SELinux type for the node, matching rules for the vendor modem services, node mode `0666`); no detection from it has been confirmed on a device yet (see `oem/SHANNON_INTEGRATION.md`)
- WiFi monitor-mode capture (`OEM_FEATURE_WIFI_MONITOR_ENABLED`): raw 802.11 frames from a sniffer daemon the image must ship, over the local socket `/dev/socket/chaos_wifi_monitor`. No Android permission is involved; without the daemon the app reports "not available on this system image" and keeps normal WiFi scanning. The capture switch has no settings UI yet: the OEM manifest overlay adds `com.flockyou.monitor.WifiMonitorShellReceiver` (action `com.flockyou.SET_WIFI_MONITOR`, guarded by `android.permission.DUMP`) to set it from `adb shell`. The same daemon carries the one transmit feature, the WiFi presence check, behind the active-probe authorization. Contract: `docs/WIFI_MONITOR_DAEMON.md`
- Process persistence: **opt-in**. `android:persistent` is declared only by the OEM manifest overlay and only when built with `-POEM_PERSISTENT_PROCESS=true` (default `false`). The app reports "Persistent Process" only when the installed app really carries `FLAG_PERSISTENT`. Without it, the Doze exemption in `sysconfig-flockyou.xml` is what keeps the scanning service from being throttled
- Restart and throttling of the scanner (OEM build): the scanning service runs as a foreground service in the `:scanning` process. It comes back through the boot receiver, the sticky service restart, a one-minute heartbeat alarm, a watchdog alarm and a JobScheduler job; the restart budget (10 attempts per 30 minutes) always refills, so the watchdog never gives up for good. The main process also watches the `:scanning` process (`service/OemScanSupervisor.kt`) and requests a restart the moment it dies. With `-POEM_PERSISTENT_PROCESS=true` that binding ranks the scanning process next to the persistent main process, which protects it from low-memory kills. Battery-adaptive scanning (slower scans, ultrasonic and RF off on a low battery) is **off by default** on the OEM build; the user can turn it on. What the app cannot do for itself and the image has to provide: the `allow-in-power-save` entry, and not restricting the package in any image-specific battery or background policy. A user force-stop ends scanning until the app is opened again unless the process is persistent. Before the first unlock after a reboot nothing runs (see direct boot below)
- Pre-unlock (direct boot) BLE capture: **skeleton, disabled** (`OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED=false`). See "Direct boot capture" below before enabling

### Privileged permissions requested

Every one of these must be in the privapp allowlist (`system/privapp-permissions-flockyou.xml`, which is also the template for `./gradlew generateOemSystemFiles`):

| Permission | Used for |
|------------|----------|
| `BLUETOOTH_PRIVILEGED` | Continuous BLE scanning |
| `PEERS_MAC_ADDRESS`, `LOCAL_MAC_ADDRESS` | Real MAC addresses |
| `READ_PRIVILEGED_PHONE_STATE` | IMEI/IMSI, privileged telephony reads |
| `READ_PRECISE_PHONE_STATE` | Precise data/call state, physical channel config, registration failures |
| `MODIFY_PHONE_STATE` | OEM cellular hardening controls (e.g. allowed network types) |
| `READ_CELL_BROADCASTS` | Reading cell-broadcast (WEA/CMAS/ETWS) history to correlate alerts with cell anomalies |
| `CONNECTIVITY_INTERNAL`, `NETWORK_SETTINGS` | WiFi scan-throttle control; `NETWORK_SETTINGS` also allows WiFi scans through `WifiScanner` while the device is in deep doze |
| `WATCH_APPOPS` | Device Integrity: name the app that is using the microphone or camera |
| `SCHEDULE_EXACT_ALARM` | Exact alarms for the service restart (`ServiceRestartReceiver`). Requested as a normal manifest permission, but its protection level includes `privileged`, so a priv-app must allowlist it |
| `SATELLITE_COMMUNICATION` | SatelliteManager listeners |
| `PERSISTENT_ACTIVITY`, `START_ACTIVITIES_FROM_BACKGROUND` | Full-screen emergency alert from the background |

`INTERACT_ACROSS_USERS`, `MANAGE_USERS` and `PACKAGE_USAGE_STATS` are **no longer requested** (no code used them); remove them from any allowlist copied from an older release.

All of these are declared in `app/src/main/AndroidManifest.xml`; there is no separate system-flavor manifest. `app/src/oem/AndroidManifest.xml` adds no permissions: it holds the `android:persistent` attribute, the direct-boot receiver and the WiFi-monitor shell receiver.

`scripts/check-privapp-allowlist.py` compares the allowlist with the manifest.

`MODIFY_PHONE_STATE` and `READ_CELL_BROADCASTS` are signature|privileged. The code that uses them checks the grant first and falls back, so a pre-signed (non-platform) build that is denied them still runs.

### OEM feature flags

Set in `gradle.properties` or with `-P` on the command line; they affect the `oem` flavor only. The `sideload` and `system` flavors have fixed values: every feature on, except Shannon diagnostics, WiFi monitor mode and direct-boot capture, which are off. At runtime the values are read through `config/OemFeatureFlags.kt`.

| Flag | Default | When `false` |
|------|---------|--------------|
| `OEM_FEATURE_FLIPPER_ENABLED` | true | Flipper alert receiver built `android:enabled="false"`; Flipper routes refused |
| `OEM_FEATURE_ULTRASONIC_ENABLED` | true | Ultrasonic settings card and detail route removed; `RECORD_AUDIO` left out of the generated default-permissions file |
| `OEM_FEATURE_ANDROID_AUTO_ENABLED` | true | `FlockYouCarAppService` built `android:enabled="false"` |
| `OEM_FEATURE_NUKE_ENABLED` | true | Emergency Wipe settings entry and route removed; `UsbWatchdogReceiver`, `SimStateReceiver`, `SimStateRelayReceiver`, `NetworkIsolationReceiver`, `BootWatcher` built `android:enabled="false"` |
| `OEM_FEATURE_AI_ENABLED` | true | AI settings entry and route removed |
| `OEM_FEATURE_TOR_ENABLED` | true | Tor / Orbot settings section removed |
| `OEM_FEATURE_MAP_ENABLED` | true | Map and known-cameras routes removed |
| `OEM_FEATURE_SHANNON_DIAG_ENABLED` | true | Shannon diagnostic monitor not created; `/dev/umts_dm0` is never opened |
| `OEM_FEATURE_WIFI_MONITOR_ENABLED` | true | No monitor-mode capture and no WiFi presence check; `WifiMonitorShellReceiver` built `android:enabled="false"` |
| `OEM_FEATURE_ESP32_SNIFFER_ENABLED` | true | ESP32 USB sniffer settings entry removed and its subsystem not started |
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

The `debug` build type appends `.debug` to the application ID. `oemDebug` / `systemDebug` therefore install as `com.flockyou.debug`, which the allowlist, default-permissions and sysconfig files (all keyed on `com.flockyou`) do not match: such a build gets no privileged permissions. Put release builds in system images.

## System App Installation

### 1. Build the System APK

```bash
./gradlew assembleSystemRelease
```

### 2. Install Permission Whitelist

Copy the permission whitelist file to the device:

```bash
# For Android 10 and earlier
adb push system/privapp-permissions-flockyou.xml /system/etc/permissions/

# For Android 11+
adb push system/privapp-permissions-flockyou.xml /system_ext/etc/permissions/
```

> The allowlist must list **every** signature|privileged permission the manifest requests (including `SATELLITE_COMMUNICATION`). On `user` builds a priv-app that requests one that is not allowlisted stops the device from booting.

### 3. Install the APK

```bash
# For Android 10 and earlier
# (sign app-system-release-unsigned.apk with your release key first, e.g. apksigner -> app-system-release.apk)
adb push app/build/outputs/apk/system/release/app-system-release.apk /system/priv-app/FlockYou/FlockYou.apk

# For Android 11+
adb push app/build/outputs/apk/system/release/app-system-release.apk /system_ext/priv-app/FlockYou/FlockYou.apk
```

### 4. Set Permissions

```bash
# Set correct permissions
adb shell chmod 644 /system/priv-app/FlockYou/FlockYou.apk
adb shell chmod 644 /system/etc/permissions/privapp-permissions-flockyou.xml

# For Android 11+
adb shell chmod 644 /system_ext/priv-app/FlockYou/FlockYou.apk
adb shell chmod 644 /system_ext/etc/permissions/privapp-permissions-flockyou.xml
```

### 5. Reboot

```bash
adb reboot
```

## GrapheneOS Integration

Pre-built integration files are available in the `system/` directory:

| File | Purpose |
|------|---------|
| `system/Android.bp` | Soong build system module (recommended) |
| `system/Android.mk` | Legacy Make build system module (use **instead of** `Android.bp`, never alongside it — both define module `FlockYou`) |
| `system/flockyou.mk` | Device makefile include |
| `system/integrate-grapheneos.sh` | Automated integration script |
| `system/privapp-permissions-flockyou.xml` | Privileged permissions whitelist |
| `system/default-permissions-flockyou.xml` | Runtime permissions pre-grant (location, Bluetooth, phone state, microphone, notifications) |
| `system/sysconfig-flockyou.xml` | Doze / App Standby exemption (`allow-in-power-save`) |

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

#### 2. Add to device.mk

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

For maximum privileges (IMEI/IMSI access), the APK must be signed with the device's platform certificate. The `Android.bp` uses `certificate: "platform"` by default, which signs during the ROM build.

To manually sign an APK with platform keys:

```bash
# Using AOSP signing tools
java -jar signapk.jar platform.x509.pem platform.pk8 app-oem-release-unsigned.apk app-oem-release.apk

# Using apksigner
apksigner sign --ks platform.keystore --ks-key-alias platform app-oem-release.apk
```

### Pre-signed APK (System Mode)

If you prefer to use a pre-signed APK (with your own release key), modify `Android.bp`:

```diff
- certificate: "platform",
+ presigned: true,
```

A presigned priv-app is not platform-signed, so it runs in System mode and receives only the privileged permissions listed in `privapp-permissions-flockyou.xml`. Signature-only permissions (e.g. `NETWORK_SETTINGS`) are not granted.

## CalyxOS / LineageOS Integration

The same integration files work for CalyxOS and LineageOS. Use the automated script or manual process described above.

## Runtime Detection

The app automatically detects its privilege level at runtime:

```kotlin
// Check current mode
val mode = PrivilegeModeDetector.detect(context)
when (mode) {
    is PrivilegeMode.Sideload -> // Standard mode
    is PrivilegeMode.System -> // Privileged system app
    is PrivilegeMode.OEM -> // Platform-signed OEM app
}

// Check capabilities
val capabilities = ScannerFactory.getInstance(context).getCapabilities()
if (capabilities.canDisableWifiThrottling) {
    // WiFi throttling can be disabled
}
if (capabilities.hasPrivilegedPhoneAccess) {
    // IMEI/IMSI access available
}
```

## Scanner Architecture

The app uses a factory pattern to create appropriate scanners based on the detected privilege level:

```
┌─────────────────────────────────────────────────────────────┐
│                     ScannerFactory                          │
│                                                             │
│  ┌─────────────┐    ┌─────────────┐    ┌─────────────┐     │
│  │ IWifiScanner│    │IBluetoothScanner│ │ICellularScanner│  │
│  └──────┬──────┘    └──────┬──────┘    └──────┬──────┘     │
│         │                  │                  │             │
│    ┌────┴────┐        ┌────┴────┐        ┌────┴────┐       │
│    │         │        │         │        │         │       │
│ Standard  System   Standard  System   Standard  System     │
│ Scanner   Scanner  Scanner   Scanner  Scanner   Scanner    │
│    │         │        │         │        │         │       │
│    └────┬────┘        └────┬────┘        └────┬────┘       │
│         │                  │                  │             │
│  Sideload Mode       System/OEM Mode    System/OEM Mode    │
└─────────────────────────────────────────────────────────────┘
```

## Verification

The Settings screen has no row that shows the build mode or privilege level. After installation, check from the shell:

```bash
# versionName ends in -system or -oem for those flavors
adb shell dumpsys package com.flockyou | grep versionName
# privileged permissions actually granted
adb shell dumpsys package com.flockyou | grep -E "BLUETOOTH_PRIVILEGED|NETWORK_SETTINGS|READ_PRIVILEGED_PHONE_STATE"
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

1. Verify the privapp-permissions XML is in the correct location
2. Check the package name matches exactly
3. Ensure the APK is in priv-app, not regular app directory
4. Check logcat for permission denial messages:
   ```bash
   adb logcat | grep -i "permission\|flockyou"
   ```

### WiFi Throttling Not Disabled

The bypass is wired into the scanning service and needs `NETWORK_SETTINGS` (platform signature). If scans are still throttled:

The hidden API `setScanThrottleEnabled` may not be available on all ROMs:

1. Check if the method exists via reflection
2. Some ROMs remove or rename this method
3. Fallback behavior continues with throttled scanning

### BLE Duty Cycling Still Active

Continuous BLE scanning is wired into the scanning service for system/OEM installs.

Without BLUETOOTH_PRIVILEGED, the OS will still duty-cycle scans:

1. Verify BLUETOOTH_PRIVILEGED is in the whitelist
2. Check it's actually granted: `dumpsys package com.flockyou | grep BLUETOOTH`
3. Some ROMs may override this behavior

## Security Considerations

> **Important**: System/OEM installations grant significant device access. Understand the trade-offs before deploying.

### The Privilege Paradox

Installing Flock You as a system or OEM app creates a security trade-off:

| Capability | Benefit (Detection) | Risk (If Compromised) |
|------------|---------------------|----------------------|
| `BLUETOOTH_PRIVILEGED` | Continuous BLE scanning without duty cycling | Could enumerate all nearby Bluetooth devices continuously |
| `READ_PRIVILEGED_PHONE_STATE` | IMEI/IMSI access for IMSI catcher detection | Could exfiltrate device identifiers for tracking |
| `PEERS_MAC_ADDRESS` / `LOCAL_MAC_ADDRESS` | Real MAC addresses for accurate device fingerprinting | Could deanonymize the device on networks |
| `NETWORK_SETTINGS` (with `CONNECTIVITY_INTERNAL`) | Disable WiFi scan throttling; WiFi scans in deep doze | Could perform aggressive network reconnaissance |
| `WATCH_APPOPS` | Name the app using the microphone or camera | Could observe which apps use sensors and when |
| `PERSISTENT_ACTIVITY` | Reliable background detection | Harder to stop if compromised |
| `START_ACTIVITIES_FROM_BACKGROUND` | Alert user immediately | Could launch phishing overlays |
| Platform signature | Full hidden API access, modem interaction | Complete device compromise potential |

### Attack Surface by Installation Mode

#### Sideload Mode (Lowest Risk)
```
Attack Surface: Application sandbox only
Compromise Impact: Limited to app's data directory
Recovery: Uninstall app, clear data
```
- No privileged permissions
- Subject to all Android security restrictions
- Cannot access hardware identifiers
- Standard app sandboxing applies

#### System Mode (Medium Risk)
```
Attack Surface: Privileged app permissions
Compromise Impact: Access to privileged APIs, persistent installation
Recovery: Factory reset or reflash system partition
```
- Pre-granted privileged permissions
- Survives app data clear (must be disabled via ADB or root)
- Access to protected broadcasts
- Can read some hardware identifiers

#### OEM Mode (Highest Risk)
```
Attack Surface: Platform-level trust
Compromise Impact: Full device compromise, potential persistence across factory reset
Recovery: Full reflash of all partitions
```
- Platform signature grants implicit trust
- Can access all hidden APIs
- Can interact directly with hardware (modem, radios)
- May survive factory reset if in system partition
- Equivalent trust level to core Android components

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
- Use reproducible builds when possible
- Pin dependency versions in build.gradle

#### 2. Compromised Update
**Risk**: Malicious update pushed to installed system app
```
Vector: Compromised signing key, or sideloaded malicious APK with same package name
Impact: Privilege escalation if update has higher privileges
```
**Mitigations**:
- System apps cannot be updated by user-installed APKs (signature mismatch)
- Platform-signed apps can only be updated by platform-signed APKs
- Disable "Install from unknown sources" on production devices
- Use verified boot to detect system partition modifications

#### 3. Data Exfiltration
**Risk**: App collects sensitive data and sends it to attacker
```
Vector: Malicious code in app, or compromised network library
Impact: Location history, device identifiers, nearby device information leaked
```
**Mitigations**:
- Audit network permissions and traffic
- App requests no INTERNET permission beyond what's needed
- Use network monitoring to detect unexpected connections
- Review source code for data collection patterns

#### 4. Privilege Escalation
**Risk**: Attacker uses app's privileges to attack other system components
```
Vector: IPC vulnerabilities, intent injection, or confused deputy attacks
Impact: Attacker gains access beyond app's intended scope
```
**Mitigations**:
- App exports minimal components (check AndroidManifest.xml)
- ContentProviders are not exported
- Exported components to review (`app/src/main/AndroidManifest.xml`): `MainActivity` (launcher); `BootReceiver` and the nuke `BootWatcher` and `SimStateReceiver`, exported without a permission to receive system broadcasts; `FlockYouCarAppService` for Android Auto; the widget providers `StatusWidgetProvider` and `CompactStatusWidgetProvider`; and the Quick Settings tiles `QuickWipeTileService`, `ScanToggleTileService` and `ThreatStatusTileService`, which require `BIND_QUICK_SETTINGS_TILE`. The OEM flavor adds `WifiMonitorShellReceiver`, exported and guarded by `android.permission.DUMP`. `ServiceRestartJobService` is not exported and requires `BIND_JOB_SERVICE`

### Mitigation Strategies

#### For ROM Builders

1. **Audit the code** before including in your build:
   ```bash
   # Review all permissions requested
   aapt dump permissions app-oem-release.apk

   # Check exported components
   aapt dump xmltree app-oem-release.apk AndroidManifest.xml | grep -i export

   # Verify no unexpected network endpoints
   grep -r "http" app/src/main/java/
   ```

2. **Use System mode instead of OEM** unless you specifically need:
   - IMEI/IMSI access for enhanced IMSI catcher detection
   - Direct modem interaction
   - Full hidden API access

3. **Restrict permissions further** by modifying the whitelist. Do not simply delete entries: on `user` builds a privileged permission that the manifest requests but the allowlist neither grants nor denies stops the device from booting. Use `<deny-permission>` for each one you withhold:
   ```xml
   <!-- Minimal whitelist for detection without sensitive access -->
   <privapp-permissions package="com.flockyou">
       <permission name="android.permission.BLUETOOTH_PRIVILEGED"/>
       <permission name="android.permission.CONNECTIVITY_INTERNAL"/>
       <permission name="android.permission.SCHEDULE_EXACT_ALARM"/>
       <!-- Explicitly deny everything else privileged that the manifest requests -->
       <deny-permission name="android.permission.READ_PRIVILEGED_PHONE_STATE"/>
       <deny-permission name="android.permission.PEERS_MAC_ADDRESS"/>
       <deny-permission name="android.permission.LOCAL_MAC_ADDRESS"/>
       <deny-permission name="android.permission.NETWORK_SETTINGS"/>
       <deny-permission name="android.permission.PERSISTENT_ACTIVITY"/>
       <deny-permission name="android.permission.START_ACTIVITIES_FROM_BACKGROUND"/>
       <deny-permission name="android.permission.READ_PRECISE_PHONE_STATE"/>
       <deny-permission name="android.permission.MODIFY_PHONE_STATE"/>
       <deny-permission name="android.permission.READ_CELL_BROADCASTS"/>
       <deny-permission name="android.permission.SATELLITE_COMMUNICATION"/>
       <deny-permission name="android.permission.WATCH_APPOPS"/>
   </privapp-permissions>
   ```

4. **SELinux policy** (advanced): Create a custom SELinux domain:
   ```
   # Restrict network access
   neverallow flockyou_app { domain -flockyou_app }:tcp_socket *;

   # Restrict file access
   neverallow flockyou_app system_data_file:file write;
   ```

#### For End Users

1. **Prefer sideload mode** for personal devices unless you have a specific need for enhanced detection

2. **Verify builds** before installing:
   ```bash
   # Check APK signature
   apksigner verify --print-certs app-release.apk

   # Verify attestation
   gh attestation verify app-release.apk --owner MaxwellDPS
   ```

3. **Monitor app behavior**:
   ```bash
   # Watch for unexpected network activity
   adb shell dumpsys netstats detail | grep flockyou

   # Check what the app is accessing
   adb shell dumpsys package com.flockyou | grep -A20 "granted=true"
   ```

4. **Use a dedicated device** for high-risk scenarios rather than your primary phone

### Trust Model Summary

| If you trust... | Use this mode |
|-----------------|---------------|
| Only yourself (build from source, audit code) | OEM with platform signing |
| The project maintainers and CI/CD | System with PRESIGNED |
| No one (maximum caution) | Sideload only |

### Incident Response

If you suspect the app has been compromised:

**Sideload Mode**:
```bash
adb uninstall com.flockyou
adb shell pm clear com.flockyou  # Clear any residual data
```

**System Mode**:
```bash
adb shell pm disable-user --user 0 com.flockyou
adb shell pm uninstall -k --user 0 com.flockyou
# Full removal requires reflashing system partition
```

**OEM Mode**:
```bash
# Cannot be removed without reflashing
# Factory reset may not be sufficient
# Reflash system, system_ext, and vendor partitions
fastboot flash system system.img
fastboot flash system_ext system_ext.img
```

## Data Collection & The Surveillance Paradox

> **To detect if you're being surveilled, this app must surveil you first.**

### What Data Is Collected

The app creates a comprehensive local database of your environment:

| Data Type | What's Stored | Retention |
|-----------|---------------|-----------|
| **Location** | GPS coordinates attached to detection events when "store location" is on (default on; off in OEM builds) | Detection history: 4 hours, 1, 3, 7 or 30 days (default 3 days) |
| **Cell Towers** | Cell ID, LAC/TAC, MCC/MNC, signal strength, timestamps | Up to 100 trusted cells |
| **WiFi Networks** | BSSID, SSID, signal strength, location where seen | Up to 500 network profiles |
| **Bluetooth Devices** | MAC address, name, service UUIDs, signal strength | Per-detection |
| **Ultrasonic Events** | Frequency, amplitude, duration, beacon type | Up to 100 events |
| **Satellite Connections** | Network type, operator, signal, connection history | Up to 1000 events |
| **RF Environment** | Network density, channel distribution, drone patterns | 60-sample rolling window |

### The Forensic Risk

**If your device is seized, lost, or forensically examined**, this database reveals:

- **Everywhere you've been** (location tied to every detection)
- **Your daily patterns** (trusted cell tower history shows routine)
- **Networks you've connected to** (WiFi history with locations)
- **Devices near you** (Bluetooth scan results with timestamps)
- **Your cellular provider and SIM** (MCC/MNC, and IMEI/IMSI in OEM mode)

This is exactly the kind of data law enforcement, border agents, or adversaries would want.

### Database Encryption

The detection database is encrypted with SQLCipher. Its passphrase is wrapped by an Android Keystore key:

```
Database: flockyou_database_encrypted (SQLCipher)
Passphrase: 32 random bytes, stored wrapped with AES/GCM/NoPadding (256-bit key)
Wrapping key: Android Keystore alias flockyou_db_key_v2, StrongBox when available, TEE otherwise
```

**Current Implementation** (`DatabaseKeyManager` in `data/repository/Database.kt`):
- Passphrase generated on first launch
- Wrapping key requested StrongBox-backed, with TEE fallback; it does not require user authentication and does not set `setUnlockedDeviceRequired`, because the database must open in the background and while the device is locked
- Database encrypted at rest
- Key accessible whenever app runs

### Encryption Limitations

| Threat | Protected? | Why |
|--------|------------|-----|
| Casual device theft | ✅ Yes | Database file is encrypted |
| Forensic extraction (locked device) | ✅ Mostly | Requires device unlock or Keystore extraction |
| Forensic extraction (unlocked device) | ❌ No | App can decrypt, so can forensic tools |
| Device seizure with compelled unlock | ❌ No | Once unlocked, data is accessible |
| Cellebrite/GrayKey with device unlocked | ❌ No | Can extract decrypted data |
| Malware on device | ❌ No | Malware runs in same context as app |
| Cloud backup extraction | ⚠️ Partial | Database excluded from backup, but device state isn't |

### Would TPM-Bound Secrets Help?

**Short answer: Marginal improvement, not a solution.**

#### What StrongBox/TPM Could Do

Android devices with hardware security modules (StrongBox on Pixel, Samsung Knox, etc.) can bind keys to:

```kotlin
// Hypothetical auth-bound key (the app already requests StrongBox; the other
// three settings are NOT used for the database key)
KeyGenParameterSpec.Builder(...)
    .setIsStrongBoxBacked(true)           // Use dedicated security chip
    .setUserAuthenticationRequired(true)   // Require unlock
    .setUserAuthenticationValidityDurationSeconds(300) // Re-auth every 5 min
    .setUnlockedDeviceRequired(true)       // Only when device unlocked
    .setInvalidatedByBiometricEnrollment(true) // Invalidate if biometrics change
```

#### TPM Binding Analysis

| Scenario | Without TPM | With TPM Binding | Improvement |
|----------|-------------|------------------|-------------|
| Device locked, physical extraction | Key in Keystore | Key in StrongBox | ✅ Harder to extract |
| Device unlocked, forensic tool | App decrypts | App still decrypts | ❌ No change |
| Compelled unlock (legal/coercion) | Data accessible | Data accessible | ❌ No change |
| Chip-off attack | Key extractable | Key hardware-bound | ✅ Significant |
| Cold boot attack | Possible | Mitigated | ✅ Some improvement |
| Malware with root | Full access | Still accessible | ❌ No change |

#### Why TPM Isn't a Complete Solution

1. **The app needs to read the data to function**
   - Detection requires querying historical data (trusted cells, known networks)
   - If the app can read it, forensic tools can too (when device is unlocked)

2. **User authentication window problem**
   - Can't require auth for every database read (scanning happens every 30 seconds)
   - Must cache decryption capability, creating a window of vulnerability

3. **Background service contradiction**
   - App runs as a foreground service continuously
   - Can't require biometric auth while screen is off
   - Service needs database access to detect anomalies

4. **StrongBox availability**
   - Not all devices have StrongBox
   - GrapheneOS supports it, but not all targets do
   - Fallback to software Keystore defeats the purpose

#### What Would Actually Help

| Mitigation | Effectiveness | Trade-off |
|------------|---------------|-----------|
| **Minimal retention** (4 hours to 3 days) | ✅ High | Less historical anomaly detection |
| **Manual purge before risk** (Quick Wipe) | ✅ High | Requires user action |
| **Duress PIN / emergency wipe** (Nuke settings, `OEM_FEATURE_NUKE_ENABLED`) | ✅ High | Complex UX, legal implications |
| **No location storage** (Privacy setting "store location", off by default in OEM builds) | ✅ Medium | Reduced detection capability |
| **Ephemeral mode** (Privacy setting; detections kept in RAM only) | ✅ High | No persistence across service restarts |
| **TPM + short auth window** | ⚠️ Medium | Battery drain, UX friction |
| **Remote wipe capability** | ⚠️ Medium | Requires network, trust issues |

### Recommended Configurations by Threat Model

#### Journalist/Activist (Seizure Risk)

```
Retention: 4 hours or 1 day
Location storage: Disabled
Pre-crossing routine: Clear all data
Consider: Ephemeral mode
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
Mode: System (not OEM) unless IMSI detection required
Retention: 3 days
SELinux: Custom policy restricting network
Audit: Regular log review
```

### Implementation Recommendations

Items 1 to 3 below already exist in the app in some form (Ephemeral mode and "store location" in `data/PrivacySettings.kt`; duress PIN in `security/DuressAuthenticator.kt` and the Nuke settings), and the default retention is already 3 days for every flavor. The snippets are illustrations, not the app's code.

#### 1. Add Memory-Only Mode
```kotlin
// Store detections in memory only, never persist to disk
class VolatileDetectionRepository : DetectionRepository {
    private val detections = mutableListOf<Detection>()
    // Data lost on app restart - maximum privacy
}
```

#### 2. Add Location-Free Mode
```kotlin
// Detect without storing coordinates
data class Detection(
    // ... other fields
    val latitude: Double? = null,  // Optional
    val longitude: Double? = null, // Optional
)
```

#### 3. Add Duress Wipe
```kotlin
// Secondary PIN that wipes database
if (enteredPin == duressPin) {
    database.clearAllTables()
    // Optionally: corrupt the encryption key
}
```

#### 4. Reduce Default Retention for OEM
```xml
<!-- In default SharedPreferences for OEM builds -->
<integer name="retention_days">3</integer>
```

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
