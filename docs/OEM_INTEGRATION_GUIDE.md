# Flock You - OEM Integration Guide

This guide provides comprehensive documentation for OEM partners integrating Flock You into their Android devices or custom ROMs.

---

## Table of Contents

1. [Overview](#1-overview)
2. [Quick Start](#2-quick-start)
3. [Branding Customization](#3-branding-customization)
4. [Build Configuration](#4-build-configuration)
5. [System Integration](#5-system-integration-for-rom-builders)
6. [Feature Configuration](#6-feature-configuration)
7. [Testing](#7-testing)
8. [Checklist for OEM Release](#8-checklist-for-oem-release)
9. [Troubleshooting](#9-troubleshooting)

---

## 1. Overview

### Build Flavors

Flock You supports three build flavors, each designed for different deployment scenarios:

| Flavor | Description | Installation Location | Signing | Privileges |
|--------|-------------|----------------------|---------|------------|
| **sideload** | Standard APK for end users | User space (`/data/app/`) | Any certificate | Standard Android permissions |
| **system** | Privileged system app | `/system_ext/priv-app/` or `/system/priv-app/` | Presigned (your certificate) | Enhanced permissions via whitelist |
| **oem** | Platform-signed OEM app | `/system_ext/priv-app/` | Platform certificate | Maximum privileges |

### Privilege Levels and Capabilities

| Capability | Sideload | System | OEM |
|------------|----------|--------|-----|
| WiFi Scanning | Subject to throttling (4 scans/2min) | Throttling disabled only if `NETWORK_SETTINGS` is granted (a signature permission, so normally not for a presigned priv-app) | Can disable throttling |
| WiFi scanning in deep doze | Paused by the system | Continues through `WifiScanner` only if `NETWORK_SETTINGS` is granted | Continues through `WifiScanner` |
| BLE Scanning | 25 s scan, 5 s gap | 60 s scan, 1 s gap (chosen from the privilege mode, not from `BLUETOOTH_PRIVILEGED`) | 60 s scan, 1 s gap |
| MAC Address Access | Randomized only | Reported as available only if `PEERS_MAC_ADDRESS` is granted (normally not for a presigned priv-app) | Reported as available; no scanning code uses the permission |
| Phone State (IMEI/IMSI) | Limited | Limited | Full access |
| Process Persistence | Standard (may be killed) | Standard; Doze exemption via `sysconfig-flockyou.xml` | Opt-in: `android:persistent` only when built with `-POEM_PERSISTENT_PROCESS=true` (default `false`) |
| Background Start | Restricted | Allowed (`START_ACTIVITIES_FROM_BACKGROUND` in the whitelist) | Allowed |
| Shannon modem diagnostics | No (flag fixed `false`) | No (flag fixed `false`) | Yes, if the image grants access to `/dev/umts_dm0` (see section 6) |
| WiFi monitor-mode capture | No (flag fixed `false`) | No (flag fixed `false`) | Yes, if the image ships the sniffer daemon (see section 6) |

The mode is detected at runtime by `PrivilegeModeDetector` (`privilege/PrivilegeMode.kt`) from the installed app's flags and granted permissions, not from the flavor alone.

### Target Audience

This guide is intended for:
- OEM engineering teams integrating the app into device firmware
- Custom ROM developers (GrapheneOS, CalyxOS, LineageOS, etc.)
- Enterprise mobility teams deploying to managed devices
- Security-focused hardware vendors

---

## 2. Quick Start

### Building an OEM Variant

**Prerequisites:**
- JDK 21 (the LiteRT-LM bridge module reads Java 21 class files)
- Android SDK with API 34
- Gradle 8.14.9 (via the wrapper, `./gradlew`)

**Build Commands:**

```bash
# Debug build (for testing)
./gradlew assembleOemDebug

# Release build (for production)
./gradlew assembleOemRelease

# All variants at once
./gradlew assembleOem
```

**Output locations:**
- Debug: `app/build/outputs/apk/oem/debug/app-oem-debug.apk`
- Release: `app/build/outputs/apk/oem/release/app-oem-release-unsigned.apk` (the `oem` flavor has no Gradle signing config; the ROM build signs it with the platform key)

`assembleOemRelease` also runs `generateOemSystemFiles`, which writes the permission XML files for the configured package name to `app/build/generated/oem/` (see [System Integration](#5-system-integration-for-rom-builders)).

The debug build type appends `.debug` to the application ID, so `oemDebug` installs as `com.flockyou.debug` and does not match the permission files keyed on `com.flockyou`. Put release builds in system images.

### Minimum Required Customizations

For a basic OEM integration, you must:

1. **Update the app name** in `app/src/oem/res/values/strings.xml` (the OEM label is `app_name_oem`; its default in `app/src/main/res/values/strings.xml` is "Flock You (OEM)"):
   ```xml
   <string name="app_name_oem">Your Brand Scanner</string>
   ```

2. **Replace launcher icons**: the app ships an adaptive icon only (`app/src/main/res/mipmap-anydpi-v26/` plus `drawable/ic_launcher_foreground.xml`). Override those in `app/src/oem/res/` (see [Replacing Launcher Icons](#replacing-launcher-icons))

3. **Sign the APK** with your platform certificate (normally done by the ROM build)

4. **Include permission whitelists** (see [System Integration](#5-system-integration-for-rom-builders))

---

## 3. Branding Customization

### Changing the App Name

The app name is controlled via string resources. The launcher label of each flavor comes from the `appLabel` manifest placeholder: `@string/app_name` (sideload), `@string/app_name_system` (system), `@string/app_name_oem` (oem). For OEM builds, override these in the flavor-specific resource directory.

**Option 1: Override in main strings.xml**

Edit `app/src/main/res/values/strings.xml`:
```xml
<resources>
    <!-- Default app names -->
    <string name="app_name">Flock You</string>
    <string name="app_name_system">Flock You (System)</string>
    <string name="app_name_oem">Flock You (OEM)</string>  <!-- Change this -->

    <!-- App description shown in About screen -->
    <string name="app_description">Surveillance detection app</string>
</resources>
```

**Option 2: Flavor-specific resources (recommended)**

Edit `app/src/oem/res/values/strings.xml` (it exists with the overrides commented out):
```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">Your Brand Scanner</string>
    <string name="app_name_oem">Your Brand Scanner</string>
    <string name="app_description">Device security scanner</string>

    <!-- Customize notification channel -->
    <string name="notification_channel_name">Security Scanning</string>
    <string name="notification_channel_description">Background security scanning notifications</string>
</resources>
```

### Changing Colors

**File:** `app/src/main/res/values/colors.xml`

The Compose theme (`ui/theme/Theme.kt`) reads its colors from these resources, so overriding a name in the `oem` source set changes the theme. The file defines the full Material 3 set as `md_theme_dark_*` and `md_theme_light_*`; excerpt:

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <!-- Primary brand color (dark theme) -->
    <color name="md_theme_dark_primary">#00E676</color>
    <color name="md_theme_dark_secondary">#FFB74D</color>

    <!-- Background colors (dark theme) -->
    <color name="md_theme_dark_background">#0D1117</color>
    <color name="md_theme_dark_surface">#161B22</color>

    <!-- Threat level colors (keep consistent for UX) -->
    <color name="threat_critical">#FF1744</color>
    <color name="threat_high">#FF5722</color>
    <color name="threat_medium">#FFB300</color>
    <color name="threat_low">#8BC34A</color>
    <color name="threat_info">#64B5F6</color>

    <!-- Aliases -->
    <color name="primary">@color/md_theme_dark_primary</color>
    <color name="background">@color/md_theme_dark_background</color>
    <color name="surface">@color/md_theme_dark_surface</color>
    <color name="ic_launcher_background">@color/md_theme_dark_background</color>
</resources>
```

For flavor-specific colors, edit `app/src/oem/res/values/colors.xml` (it exists as a template; the `brand_primary` / `brand_secondary` names in its comments are not referenced by the app, use the names above).

### Replacing Launcher Icons

**Adaptive Icons (Android 8.0+):**

| File | Purpose |
|------|---------|
| `app/src/main/res/drawable/ic_launcher_foreground.xml` | Vector foreground |
| `app/src/main/res/values/colors.xml` → `ic_launcher_background` | Background color |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` | Adaptive icon definition |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml` | Round variant |

**Legacy PNG icons:**

`minSdk` is 26, so the adaptive icon is always used and `app/src/main` contains no PNG launcher icons. The adaptive definition in `mipmap-anydpi-v26` takes precedence over density-specific PNGs, so PNGs are used only if your own adaptive icon definition refers to them. Placeholder directories exist in the `oem` source set:
- `app/src/oem/res/mipmap-hdpi/` (72x72)
- `app/src/oem/res/mipmap-xhdpi/` (96x96)
- `app/src/oem/res/mipmap-xxhdpi/` (144x144)
- `app/src/oem/res/mipmap-xxxhdpi/` (192x192)

### Customizing Notification Icons

Notification small icons must be:
- Monochrome (white with transparency)
- 24dp x 24dp vector or appropriately sized PNGs

There is no single `ic_notification` resource. The notifications use these drawables in `app/src/main/res/drawable/`, which can be overridden in `app/src/oem/res/drawable/`:
- `ic_radar.xml`: scanning (foreground service) notification
- `ic_warning.xml`: detection alerts
- `ic_surface_neutral.xml`: redacted alerts

---

## 4. Build Configuration

### gradle.properties Options

**File:** `gradle.properties`

```properties
# Memory allocation for Gradle daemon
org.gradle.jvmargs=-Xmx6g -XX:+UseParallelGC -Dfile.encoding=UTF-8

# Kotlin daemon settings
kotlin.daemon.jvmargs=-Xmx4g -XX:+UseParallelGC

# Enable AndroidX
android.useAndroidX=true

# Kotlin code style
kotlin.code.style=official

# Non-transitive R classes (reduces APK size)
android.nonTransitiveRClass=true

# OEM feature flags (oem flavor only; see section 6)
OEM_FEATURE_FLIPPER_ENABLED=true
OEM_FEATURE_ULTRASONIC_ENABLED=true
OEM_FEATURE_ANDROID_AUTO_ENABLED=true
OEM_FEATURE_NUKE_ENABLED=true
OEM_FEATURE_AI_ENABLED=true
OEM_FEATURE_TOR_ENABLED=true
OEM_FEATURE_MAP_ENABLED=true
OEM_FEATURE_SHANNON_DIAG_ENABLED=true
OEM_FEATURE_WIFI_MONITOR_ENABLED=true
OEM_FEATURE_ESP32_SNIFFER_ENABLED=true
OEM_FEATURE_ADSB_ENABLED=true
OEM_FEATURE_SELF_UPDATE_ENABLED=true
OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED=false
OEM_PERSISTENT_PROCESS=false

# Optional, commented out in the file:
# OEM_PACKAGE_NAME=com.partner.surveillancedetector
# URL_GITHUB_REPO=..., URL_AI_MODEL_*=..., URL_MAP_TILE_A/B/C=..., URL_OUI_DATABASE=..., ...
```

Not in the file but read by the build: `skipFlipperBuild=true` (skip building the Flipper FAP), `OEM_ABI_FILTERS` (comma-separated native ABIs for the `oem` flavor, e.g. `arm64-v8a`), `FLOCKYOU_VERSION_NAME` / `FLOCKYOU_VERSION_CODE` (release version).

**Environment variables for CI:**
```bash
# Skip Flipper build in CI (no ufbt installed)
export SKIP_FLIPPER_BUILD=true
```

### Application ID Customization

The application ID of the `oem` flavor comes from the `OEM_PACKAGE_NAME` Gradle property (default `com.flockyou`); there is no need to edit `app/build.gradle.kts`. The `sideload` and `system` flavors always use `com.flockyou`.

```properties
# gradle.properties
OEM_PACKAGE_NAME=com.yourbrand.securityscanner
```

```bash
# or on the command line
./gradlew assembleOemRelease -POEM_PACKAGE_NAME=com.yourbrand.securityscanner
```

The value is also exposed as `BuildConfig.OEM_PACKAGE_NAME` (oem flavor only). With a custom package name the permission XML files must name that package: use the ones `generateOemSystemFiles` writes to `app/build/generated/oem/` instead of the static `system/*.xml`.

### Version Naming Conventions

Current configuration in `app/build.gradle.kts`:

```kotlin
defaultConfig {
    versionCode = 1
    versionName = "1.0.0"
    // overridden by FLOCKYOU_VERSION_NAME / FLOCKYOU_VERSION_CODE when set
}
```

The flavors append `-system` / `-oem` and the debug build type `-debug`. A release version is passed as `-PFLOCKYOU_VERSION_NAME=0.0.6` or as an environment variable of the same name (a leading `v` is dropped). `FLOCKYOU_VERSION_CODE` is optional; without it the code is derived as `major * 1_000_000 + minor * 10_000 + patch * 100 + 99` (`1..98` instead of `99` for a pre-release such as `-rc3`).

**Recommended OEM versioning:**
- Format: `MAJOR.MINOR.PATCH-oem.BUILD`
- Example: `1.2.0-oem.123`

### Feature Flags (BuildConfig)

The following flags are available at runtime via `BuildConfig`:

| Flag | Type | Description |
|------|------|-------------|
| `BUILD_MODE` | String | `"sideload"`, `"system"`, or `"oem"` |
| `IS_SYSTEM_BUILD` | Boolean | `true` for system and OEM builds |
| `IS_OEM_BUILD` | Boolean | `true` only for OEM builds |
| `DEBUG` | Boolean | `true` for debug builds |
| `APPLICATION_ID` | String | Package name |
| `VERSION_NAME` | String | Version string |
| `VERSION_CODE` | Int | Version code |
| `OEM_PACKAGE_NAME` | String | Configured OEM package name (oem flavor only) |
| `FEATURE_FLIPPER_ENABLED`, `FEATURE_ULTRASONIC_ENABLED`, `FEATURE_ANDROID_AUTO_ENABLED`, `FEATURE_NUKE_ENABLED`, `FEATURE_AI_ENABLED`, `FEATURE_TOR_ENABLED`, `FEATURE_MAP_ENABLED`, `FEATURE_SHANNON_DIAG_ENABLED`, `FEATURE_WIFI_MONITOR_ENABLED`, `FEATURE_ESP32_SNIFFER_ENABLED`, `FEATURE_ADSB_ENABLED`, `FEATURE_SELF_UPDATE_ENABLED`, `FEATURE_DIRECT_BOOT_SCAN_ENABLED` | Boolean | Feature flags (see section 6); read them through `config/OemFeatureFlags.kt` |
| `URL_*` | String | Network URLs, overridable with the Gradle properties of the same names |

**Usage in code:**
```kotlin
if (BuildConfig.IS_OEM_BUILD) {
    // OEM-specific behavior
}

when (BuildConfig.BUILD_MODE) {
    "sideload" -> { /* Standard user behavior */ }
    "system" -> { /* System app behavior */ }
    "oem" -> { /* Full OEM privileges */ }
}
```

---

## 5. System Integration (for ROM Builders)

### Directory Structure

```
system/
├── Android.bp              # Soong build configuration
├── Android.mk              # Legacy make configuration (use instead of Android.bp, never both)
├── flockyou.mk            # Product makefile include
├── integrate-grapheneos.sh # Copies the files and the APK into a source tree
├── privapp-permissions-flockyou.xml
├── default-permissions-flockyou.xml
└── sysconfig-flockyou.xml  # Doze / App Standby exemption
```

The three XML files are also the templates of `./gradlew generateOemSystemFiles`, which writes copies for the configured `OEM_PACKAGE_NAME` to `app/build/generated/oem/` (`privapp-permissions-<package>.xml`, `default-permissions-<package>.xml`, `sysconfig-<package>.xml`, with dots in the package replaced by dashes) together with `setup-oem-integration.sh <aosp-root> [vendor-dir]`, which copies them into `vendor/<vendor-dir>/`. The task runs automatically before `assembleOemRelease`.

### Android.bp Configuration (Soong)

**File:** `system/Android.bp`

```blueprint
// Flock You - Android.bp for AOSP build integration
android_app_import {
    name: "FlockYou",
    apk: "FlockYou.apk",

    // Install as privileged app in /system_ext/priv-app/
    privileged: true,
    system_ext_specific: true,

    // Signing configuration:
    // - Use "platform" for OEM builds (maximum privileges)
    // - Replace with `presigned: true` if the APK is already signed (System mode)
    certificate: "platform",

    // DEX optimization
    dex_preopt: {
        enabled: true,
    },

    // Required permission whitelists
    required: [
        "privapp_permissions_flockyou",
        "default_permissions_flockyou",
        "sysconfig_flockyou",
    ],
}

// Privileged permission whitelist
prebuilt_etc {
    name: "privapp_permissions_flockyou",
    src: "privapp-permissions-flockyou.xml",
    sub_dir: "permissions",
    system_ext_specific: true,
    filename: "privapp-permissions-flockyou.xml",
}

// Default runtime permissions
prebuilt_etc {
    name: "default_permissions_flockyou",
    src: "default-permissions-flockyou.xml",
    sub_dir: "default-permissions",
    system_ext_specific: true,
    filename: "default-permissions-flockyou.xml",
}

// Doze / App Standby exemption
prebuilt_etc {
    name: "sysconfig_flockyou",
    src: "sysconfig-flockyou.xml",
    sub_dir: "sysconfig",
    system_ext_specific: true,
    filename: "sysconfig-flockyou.xml",
}
```

### Android.mk Configuration (Legacy)

**File:** `system/Android.mk`

```makefile
LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := FlockYou
LOCAL_MODULE_CLASS := APPS
LOCAL_MODULE_TAGS := optional
LOCAL_PRIVILEGED_MODULE := true
LOCAL_SYSTEM_EXT_MODULE := true
LOCAL_CERTIFICATE := platform
LOCAL_SRC_FILES := FlockYou.apk
LOCAL_MODULE_SUFFIX := $(COMMON_ANDROID_PACKAGE_SUFFIX)
LOCAL_DEX_PREOPT := true
LOCAL_REQUIRED_MODULES := \
    privapp-permissions-flockyou.xml \
    default-permissions-flockyou.xml \
    sysconfig-flockyou.xml
include $(BUILD_PREBUILT)

# Permission whitelist
include $(CLEAR_VARS)
LOCAL_MODULE := privapp-permissions-flockyou.xml
LOCAL_MODULE_CLASS := ETC
LOCAL_MODULE_TAGS := optional
LOCAL_SYSTEM_EXT_MODULE := true
LOCAL_MODULE_PATH := $(TARGET_OUT_SYSTEM_EXT_ETC)/permissions
LOCAL_SRC_FILES := privapp-permissions-flockyou.xml
include $(BUILD_PREBUILT)

# Default permissions
include $(CLEAR_VARS)
LOCAL_MODULE := default-permissions-flockyou.xml
LOCAL_MODULE_CLASS := ETC
LOCAL_MODULE_TAGS := optional
LOCAL_SYSTEM_EXT_MODULE := true
LOCAL_MODULE_PATH := $(TARGET_OUT_SYSTEM_EXT_ETC)/default-permissions
LOCAL_SRC_FILES := default-permissions-flockyou.xml
include $(BUILD_PREBUILT)

# Doze / App Standby exemption
include $(CLEAR_VARS)
LOCAL_MODULE := sysconfig-flockyou.xml
LOCAL_MODULE_CLASS := ETC
LOCAL_MODULE_TAGS := optional
LOCAL_SYSTEM_EXT_MODULE := true
LOCAL_MODULE_PATH := $(TARGET_OUT_SYSTEM_EXT_ETC)/sysconfig
LOCAL_SRC_FILES := sysconfig-flockyou.xml
include $(BUILD_PREBUILT)
```

`Android.bp` and `Android.mk` both define a module named `FlockYou`: copy one of them, never both.

### Privileged Permissions Setup

**File:** `system/privapp-permissions-flockyou.xml`

This file whitelists privileged permissions for system/OEM installations:

```xml
<?xml version="1.0" encoding="utf-8"?>
<permissions>
    <privapp-permissions package="com.flockyou">
        <!-- BLE: Bypass duty cycling for continuous scanning -->
        <permission name="android.permission.BLUETOOTH_PRIVILEGED"/>

        <!-- MAC: Access real hardware addresses -->
        <permission name="android.permission.PEERS_MAC_ADDRESS"/>
        <permission name="android.permission.LOCAL_MAC_ADDRESS"/>

        <!-- Phone: Access IMEI/IMSI for IMSI catcher detection -->
        <permission name="android.permission.READ_PRIVILEGED_PHONE_STATE"/>

        <!-- Network: Control WiFi scan throttling -->
        <permission name="android.permission.CONNECTIVITY_INTERNAL"/>
        <permission name="android.permission.NETWORK_SETTINGS"/>

        <!-- Process: Keep service running persistently -->
        <permission name="android.permission.PERSISTENT_ACTIVITY"/>
        <permission name="android.permission.START_ACTIVITIES_FROM_BACKGROUND"/>

        <!-- Precise telephony state for cellular anomaly detection -->
        <permission name="android.permission.READ_PRECISE_PHONE_STATE"/>

        <!-- Privileged telephony controls used by the OEM cellular hardening settings -->
        <permission name="android.permission.MODIFY_PHONE_STATE"/>

        <!-- Cell-broadcast (WEA/CMAS/ETWS) deliveries -->
        <permission name="android.permission.READ_CELL_BROADCASTS"/>

        <!-- Device Integrity: name the app using the microphone / camera -->
        <permission name="android.permission.WATCH_APPOPS"/>

        <!-- Satellite (NTN) state for SatelliteManager -->
        <permission name="android.permission.SATELLITE_COMMUNICATION"/>

        <!-- Exact alarms for service restart -->
        <permission name="android.permission.SCHEDULE_EXACT_ALARM"/>
    </privapp-permissions>
</permissions>
```

The list must contain every privileged permission the manifest (`app/src/main/AndroidManifest.xml`) requests; `scripts/check-privapp-allowlist.py` checks that. `INTERACT_ACROSS_USERS`, `MANAGE_USERS` and `PACKAGE_USAGE_STATS` are no longer requested: remove them from an allowlist copied from an older release.

**Installation paths:**
- Android 11+: `/system_ext/etc/permissions/privapp-permissions-flockyou.xml`
- Android 10: `/system/etc/permissions/privapp-permissions-flockyou.xml`

### Default Permissions Setup

**File:** `system/default-permissions-flockyou.xml`

Pre-grants runtime permissions on first boot:

```xml
<?xml version="1.0" encoding="utf-8"?>
<exceptions>
    <exception package="com.flockyou">
        <!-- Location for WiFi/cellular scanning -->
        <permission name="android.permission.ACCESS_FINE_LOCATION" fixed="false"/>
        <permission name="android.permission.ACCESS_COARSE_LOCATION" fixed="false"/>
        <permission name="android.permission.ACCESS_BACKGROUND_LOCATION" fixed="false"/>

        <!-- Bluetooth for BLE scanning -->
        <permission name="android.permission.BLUETOOTH_SCAN" fixed="false"/>
        <permission name="android.permission.BLUETOOTH_CONNECT" fixed="false"/>

        <!-- Phone state for cellular monitoring -->
        <permission name="android.permission.READ_PHONE_STATE" fixed="false"/>

        <!-- Emergency alert plausibility checks -->
        <permission name="android.permission.READ_CELL_BROADCASTS" fixed="false"/>

        <!-- Microphone for ultrasonic beacon detection (the generated file omits
             it when built with OEM_FEATURE_ULTRASONIC_ENABLED=false) -->
        <permission name="android.permission.RECORD_AUDIO" fixed="false"/>

        <!-- Notifications -->
        <permission name="android.permission.POST_NOTIFICATIONS" fixed="false"/>

        <!-- Nearby devices (Android 12+) -->
        <permission name="android.permission.NEARBY_WIFI_DEVICES" fixed="false"/>
    </exception>
</exceptions>
```

**Installation path:** `/system_ext/etc/default-permissions/default-permissions-flockyou.xml`

### Doze Exemption Setup

**File:** `system/sysconfig-flockyou.xml`

```xml
<config>
    <allow-in-power-save package="com.flockyou"/>
</config>
```

**Installation path:** `/system_ext/etc/sysconfig/sysconfig-flockyou.xml`

### Platform Signing vs Pre-signed Options

| Option | `Android.bp` | Privileges | Use Case |
|--------|-------------|------------|----------|
| Platform | `certificate: "platform"` | Maximum | OEM-embedded builds |
| Pre-signed | `presigned: true` (replaces the `certificate` line) | Whitelist only; signature-only permissions such as `NETWORK_SETTINGS` are not granted | Third-party system apps |

**For pre-signed APKs**, change `Android.bp` (`system/integrate-grapheneos.sh <path> presigned` does this):
```blueprint
android_app_import {
    name: "FlockYou",
    apk: "FlockYou.apk",
    privileged: true,
    presigned: true,
    // ... rest of config
}
```

A presigned APK must already be signed: the `oem` flavor output is unsigned, and the `sideload` / `system` release outputs are signed by Gradle only when the `FLOCKYOU_RELEASE_STORE_FILE`, `FLOCKYOU_RELEASE_STORE_PASSWORD`, `FLOCKYOU_RELEASE_KEY_ALIAS` and `FLOCKYOU_RELEASE_KEY_PASSWORD` environment variables are all set.

### Adding to Your Build

**In your device.mk or vendor configuration:**

```makefile
# Include Flock You
$(call inherit-product, vendor/flockyou/flockyou.mk)

# Or add directly to PRODUCT_PACKAGES
PRODUCT_PACKAGES += FlockYou
```

---

## 6. Feature Configuration

### Privacy Settings Defaults

User-facing privacy settings live in `PrivacySettings` (stored in DataStore):

| Feature | Default (Sideload) | Default (OEM) | Config Key |
|---------|-------------------|---------------|------------|
| Store Location | ON | ON | `storeLocationWithDetections` |
| Ephemeral Mode | OFF | OFF | `ephemeralModeEnabled` |
| Auto-Purge on Lock | OFF | OFF | `autoPurgeOnScreenLock` |
| Ultrasonic Detection | OFF | OFF | `ultrasonicDetectionEnabled` |
| Data Retention | 3 days | 3 days | `retentionPeriod` |
| Quick Wipe Confirmation | ON | ON | `quickWipeRequiresConfirmation` |

### OEM Feature Flags

Compile-time flags for the `oem` flavor, set in `gradle.properties` or with `-P`, e.g. `./gradlew assembleOemRelease -POEM_FEATURE_FLIPPER_ENABLED=false`. They become `BuildConfig.FEATURE_*` fields, read through `config/OemFeatureFlags.kt`. The `sideload` and `system` flavors ignore the properties: every feature is on there except Shannon diagnostics, WiFi monitor mode and direct-boot capture, which are off, and the self-updater, which is off in `system`.

| Flag | Default | When `false` |
|------|---------|--------------|
| `OEM_FEATURE_FLIPPER_ENABLED` | true | Flipper settings entry and route removed; Flipper alert receiver built `android:enabled="false"` |
| `OEM_FEATURE_ULTRASONIC_ENABLED` | true | Ultrasonic UI and route removed, detector not started; `RECORD_AUDIO` left out of the generated default-permissions file |
| `OEM_FEATURE_ANDROID_AUTO_ENABLED` | true | `FlockYouCarAppService` built `android:enabled="false"` |
| `OEM_FEATURE_NUKE_ENABLED` | true | Emergency Wipe settings entry and route removed; nuke receivers built `android:enabled="false"` |
| `OEM_FEATURE_AI_ENABLED` | true | AI settings entry and route removed |
| `OEM_FEATURE_TOR_ENABLED` | true | Tor / Orbot settings section removed |
| `OEM_FEATURE_MAP_ENABLED` | true | Map, Drones and known-cameras routes removed |
| `OEM_FEATURE_SHANNON_DIAG_ENABLED` | true | Shannon diagnostic monitor not created |
| `OEM_FEATURE_WIFI_MONITOR_ENABLED` | true | No monitor-mode capture, no WiFi presence check; `WifiMonitorShellReceiver` disabled |
| `OEM_FEATURE_ESP32_SNIFFER_ENABLED` | true | ESP32 USB sniffer settings entry removed, subsystem not started |
| `OEM_FEATURE_ADSB_ENABLED` | true | Aircraft receiver pages removed and its subsystem not started; the RTL-SDR native library is left out of the APK |
| `OEM_FEATURE_SELF_UPDATE_ENABLED` | true | App updates page removed, no update check; `AppUpdateReceiver` built `android:enabled="false"` |
| `OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED` | **false** | Direct-boot receiver built `android:enabled="false"`. Skeleton: keep `false`, enabling it crashes the `:directboot` process on every boot |
| `OEM_PERSISTENT_PROCESS` | **false** | `android:persistent="false"` |

Code of a disabled feature stays in the APK; the flags gate it at runtime and in the manifest. The manifest keeps requesting `RECORD_AUDIO` when ultrasonic detection is off.

### Features That Need Support From the System Image

These are compiled into the `oem` flavor but do nothing unless the image provides the other half. Each one degrades to normal behaviour when that half is missing.

**Shannon modem diagnostics** (`shannon/`, flag `OEM_FEATURE_SHANNON_DIAG_ENABLED`). On devices with a Samsung Shannon modem the scanning service opens `/dev/umts_dm0` read-write, starts a diagnostic session limited to NAS and RRC signalling and decodes identity requests, null ciphers, silent SMS, forced moves to 2G and authentication anomalies. The image must make the node readable and writable for the app: its own SELinux type (stock `radio_device` cannot be opened by an app domain), the same access for the vendor modem services on that type, a rule for each platform app domain, and node mode `0666`. It runs only while cellular monitoring is enabled, and the Service Health screen shows its state ("Not available on this build" on sideload and system builds). Experimental; details and current device status in `oem/SHANNON_INTEGRATION.md`.

**WiFi monitor-mode capture** (`scanner/monitor/`, `service/WifiMonitorSubsystem.kt`, flag `OEM_FEATURE_WIFI_MONITOR_ENABLED`). The app reads a pcap stream of raw 802.11 frames from a sniffer daemon over the local socket `/dev/socket/chaos_wifi_monitor`. The daemon, its init service and its SELinux policy belong to the image; the contract is `docs/WIFI_MONITOR_DAEMON.md`. While capture runs the phone has no WiFi connectivity. Capture takes the WiFi chip only while WiFi is not connected. Its switch is on the Wi-Fi sensor page (Settings > Protection) and is on by default; the OEM build also takes it from the shell:

```bash
adb shell am broadcast -a com.flockyou.SET_WIFI_MONITOR --ez enabled true -p com.flockyou
```

The receiver (`com.flockyou.monitor.WifiMonitorShellReceiver`, declared in `app/src/oem/AndroidManifest.xml`) requires the sender to hold `android.permission.DUMP`. The same daemon provides the WiFi presence check, the one feature that transmits a frame; it stays shut unless active probes are authorized in the app.

**WiFi scanning in deep doze** (`scanner/system/WifiScannerIdleBridge.kt`). Needs `NETWORK_SETTINGS`, which only a platform-signed build is granted. Nothing else is required from the image.

**Persistent process** (`OEM_PERSISTENT_PROCESS`) and **direct-boot capture** (`OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED`): both default `false`; see the table above.

### Disabling Specific Features

**Flipper Zero Integration:**

`OEM_FEATURE_FLIPPER_ENABLED=false` removes the feature from an OEM build. Skipping the FAP build is a separate switch: it only stops the Flipper application from being built and bundled. Without `ufbt` the build skips it by itself. No built `.fap` is tracked in the repository, so an APK built either way contains no Flipper application and the app's Flock Bridge install help says that the build does not include it:

```bash
# Environment variable
export SKIP_FLIPPER_BUILD=true

# Or gradle property
./gradlew assembleOemRelease -PskipFlipperBuild=true
```

**Ultrasonic Detection:**

Ultrasonic detection is opt-in by default. To prevent users from enabling it, build with `-POEM_FEATURE_ULTRASONIC_ENABLED=false`.

**Cellular/IMSI Catcher Detection:**

This requires READ_PHONE_STATE permission. Without privileged permissions, functionality is limited.

### Privacy Defaults for OEM Builds

OEM builds use the same privacy defaults as the other flavors:

```kotlin
// In PrivacySettings.kt
data class PrivacySettings(
    val storeLocationWithDetections: Boolean = true,
    // ... other settings
)
```

To customize defaults, modify `app/src/main/java/com/flockyou/data/PrivacySettings.kt`.

### Retention Period Options

Available retention periods:

| Period | Hours | Display Name |
|--------|-------|--------------|
| FOUR_HOURS | 4 | "4 hours" |
| ONE_DAY | 24 | "1 day" |
| THREE_DAYS | 72 | "3 days" |
| SEVEN_DAYS | 168 | "7 days" |
| THIRTY_DAYS | 720 | "30 days" |

---

## 7. Testing

### Running OEM E2E Tests

The project includes comprehensive OEM readiness tests:

```bash
# Run all OEM tests on connected device
./gradlew connectedOemDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.oem.OemReadinessE2ETest

# Run specific test suites
./gradlew connectedOemDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.oem.OemBrandingE2ETest

./gradlew connectedOemDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.oem.OemConfigurationE2ETest

./gradlew connectedOemDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.oem.OemFeatureTogglesE2ETest

./gradlew connectedOemDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.oem.OemBuildVariantsE2ETest

./gradlew connectedOemDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.oem.OemResourceIsolationE2ETest
```

See `app/src/androidTest/java/com/flockyou/oem/README.md` for what each class covers.

### What the Tests Validate

**OemReadinessE2ETest:**
- Build variant configuration consistency
- Branding resource availability
- Privacy defaults per build type
- Privilege mode detection
- White-label completeness
- Multi-tenant data isolation
- Deployment flexibility

**OemBrandingE2ETest:**
- App name matches build variant
- Theme colors are accessible
- Launcher icons exist
- All critical strings are externalizable
- No hardcoded brand references

**OemConfigurationE2ETest:**
- Privacy defaults vary by build
- Data retention is configurable
- Feature toggles work correctly
- No hardcoded API endpoints
- Database encryption is enforced

**OemFeatureTogglesE2ETest:**
- Detection features can be toggled
- Privacy features are configurable
- Security features are available
- Privilege-based features detect correctly
- BuildConfig fields are stable API

### CI/CD Integration Examples

**GitHub Actions (existing workflow):**

```yaml
# .github/workflows/android-ci.yml already includes:
- Build jobs for all flavors (oem, sideload, system)
- Unit test jobs per flavor
- Release builds with signing options
- SLSA attestation

# Run OEM tests in CI
- name: Run OEM E2E Tests
  run: |
    ./gradlew connectedOemDebugAndroidTest \
      --stacktrace
```

**Custom CI Pipeline:**

```bash
#!/bin/bash
# oem-ci.sh

# 1. Build OEM variant
./gradlew assembleOemRelease -PskipFlipperBuild=true

# 2. Run unit tests
./gradlew testOemReleaseUnitTest

# 3. Run lint
./gradlew lintOemRelease

# 4. Run instrumented tests (requires emulator/device)
./gradlew connectedOemDebugAndroidTest

# 5. Check the privapp allowlist against the merged manifests
scripts/check-privapp-allowlist.py
```

The build has no code-coverage (JaCoCo) task.

### Test Reports

Test reports are generated in:
- Unit tests: `app/build/reports/tests/testOemDebugUnitTest/`
- Instrumented tests: `app/build/reports/androidTests/connected/`
- Lint: `app/build/reports/lint-results-oemDebug.html`

---

## 8. Checklist for OEM Release

### Pre-Release Verification Steps

- [ ] **Build Configuration**
  - [ ] Verify `BUILD_MODE` is set to `"oem"`
  - [ ] Confirm `IS_OEM_BUILD` is `true`
  - [ ] Check version name and code are correct
  - [ ] Validate application ID matches your package name

- [ ] **Branding**
  - [ ] App name customized in strings.xml
  - [ ] App description updated
  - [ ] Notification channel names customized
  - [ ] Launcher icons replaced (all densities)
  - [ ] Theme colors match brand guidelines

- [ ] **Signing**
  - [ ] APK signed with platform certificate (for full OEM) OR
  - [ ] APK signed with your release key (for pre-signed)
  - [ ] Signature verified: `apksigner verify --print-certs app.apk`

- [ ] **Permissions**
  - [ ] `privapp-permissions-flockyou.xml` included in ROM
  - [ ] `default-permissions-flockyou.xml` included in ROM
  - [ ] `sysconfig-flockyou.xml` included in ROM
  - [ ] Package name matches in permission files (use the generated files for a custom `OEM_PACKAGE_NAME`)
  - [ ] `scripts/check-privapp-allowlist.py` passes

- [ ] **Image-side features** (only if used)
  - [ ] `/dev/umts_dm0` access for Shannon diagnostics (`oem/SHANNON_INTEGRATION.md`)
  - [ ] WiFi sniffer daemon and its socket (`docs/WIFI_MONITOR_DAEMON.md`)

- [ ] **Testing**
  - [ ] All unit tests pass
  - [ ] OEM E2E tests pass
  - [ ] Manual testing on target device
  - [ ] Privilege mode detected correctly at runtime

- [ ] **Privacy**
  - [ ] Location storage default is ON (all builds); positions stay in the encrypted database
  - [ ] No analytics or telemetry endpoints configured
  - [ ] Database encryption is enforced

### Required Customizations

1. **App name** (`app_name_oem` in strings.xml)
2. **Application ID** (if different from `com.flockyou`)
3. **Launcher icons** (mipmap directories)
4. **Signing certificate** (platform or release key)
5. **Permission whitelist files** (for system/priv-app)

### Optional Customizations

- Custom theme colors
- Custom notification icons
- Modified privacy defaults
- Disabled features (OEM feature flags, section 6)
- Custom retention period defaults
- Localized strings for additional languages

---

## 9. Troubleshooting

### Common Issues and Solutions

#### Issue: Privileged permissions not granted (or a user build does not boot)

**Cause:** Privileged permissions not whitelisted. On `user` builds a priv-app that requests a privileged permission missing from the allowlist stops the device from booting; the app itself checks each grant before a privileged call and falls back to sideload behaviour.

**Solution:**
1. Verify `privapp-permissions-flockyou.xml` is in correct location
2. Check package name matches in XML file
3. Run `scripts/check-privapp-allowlist.py`
4. Rebuild ROM and reflash

```bash
# Verify permission file exists
adb shell cat /system_ext/etc/permissions/privapp-permissions-flockyou.xml
```

#### Issue: WiFi scan throttling still active

**Cause:** `NETWORK_SETTINGS` not granted. The bypass calls `WifiManager.setScanThrottleEnabled`, which needs that signature permission, so a priv-app that is not platform-signed keeps throttled scanning.

**Solution:**
1. Sign with the platform certificate (OEM mode)
2. Verify app is in `/system_ext/priv-app/` (not `/system/app/`)
3. Check with:
```bash
adb shell dumpsys package com.flockyou | grep "NETWORK_SETTINGS"
```

#### Issue: BuildConfig.IS_OEM_BUILD is false

**Cause:** Wrong build variant selected.

**Solution:**
```bash
# Ensure you're building OEM variant
./gradlew assembleOemRelease

# NOT sideloadRelease or systemRelease
```

#### Issue: App name shows "Flock You" instead of custom name

**Cause:** String resources not overridden correctly.

**Solution:**
1. Verify flavor-specific resources in `app/src/oem/res/values/`
2. Check manifest placeholder:
```kotlin
manifestPlaceholders["appLabel"] = "@string/app_name_oem"
```
3. Clean and rebuild:
```bash
./gradlew clean assembleOemRelease
```

#### Issue: Tests fail with "Privilege mode mismatch"

**Cause:** Running on non-system partition without privileged permissions.

**Solution:**
1. Install app in system partition for accurate testing
2. Or accept that sideload mode will be detected in test environment

#### Issue: Flipper FAP not building

**Cause:** ufbt not installed or SKIP_FLIPPER_BUILD set. The Gradle build does not fail in either case; the FAP is just not built, and the APK then contains no Flipper application (no built `.fap` is tracked in the repository). Only release variants build it.

**Solution:**
```bash
# Install ufbt
pip install ufbt

# Or skip Flipper build if not needed
./gradlew assembleOemRelease -PskipFlipperBuild=true
```

#### Issue: DEX optimization fails during ROM build

**Cause:** Incompatible dex2oat flags.

**Solution:** Disable DEX preopt for debugging:
```blueprint
dex_preopt: {
    enabled: false,
},
```

### Contact Information

For OEM integration support:

- **GitHub Issues:** [Repository Issues Page]
- **Security Issues:** Report privately via GitHub Security Advisories
- **Documentation Updates:** Submit PR to this repository

### Version History

| Version | Date | Changes |
|---------|------|---------|
| 1.0.0 | 2025-01 | Initial OEM integration guide |

---

## Appendix: File Reference

### Key Files for OEM Customization

| File | Purpose |
|------|---------|
| `app/build.gradle.kts` | Build configuration, flavors, signing |
| `gradle.properties` | Gradle settings, memory allocation, OEM feature flags, `OEM_PACKAGE_NAME`, URL overrides |
| `app/src/main/java/com/flockyou/config/OemFeatureFlags.kt` | Runtime access to the feature flags |
| `app/src/oem/AndroidManifest.xml` | OEM manifest overlay: self-update permissions and receiver, `android:persistent`, direct-boot receiver, WiFi-monitor shell receiver |
| `app/src/oem/res/` | OEM resource overrides (strings, colors, icons) |
| `app/src/main/res/values/strings.xml` | App strings, names, descriptions |
| `app/src/main/res/values/colors.xml` | Theme colors |
| `app/src/main/res/mipmap-*/` | Launcher icons |
| `app/src/main/AndroidManifest.xml` | Permissions, components |
| `app/src/main/java/com/flockyou/data/PrivacySettings.kt` | Default privacy settings |
| `system/Android.bp` | Soong build configuration |
| `system/Android.mk` | Make build configuration |
| `system/privapp-permissions-flockyou.xml` | Privileged permission whitelist |
| `system/default-permissions-flockyou.xml` | Pre-granted runtime permissions |
| `system/sysconfig-flockyou.xml` | Doze / App Standby exemption |
| `system/integrate-grapheneos.sh` | Copies integration files and APK into a ROM source tree |
| `scripts/check-privapp-allowlist.py` | Checks the allowlist against the merged manifests |
| `oem/SHANNON_INTEGRATION.md`, `oem/sepolicy/flockyou_shannon.te` | Shannon modem diagnostics: image requirements and example policy |
| `docs/WIFI_MONITOR_DAEMON.md` | Contract of the WiFi monitor-mode sniffer daemon |

### Test Files

| File | Purpose |
|------|---------|
| `app/src/androidTest/java/com/flockyou/oem/OemReadinessE2ETest.kt` | OEM readiness validation |
| `app/src/androidTest/java/com/flockyou/oem/OemBrandingE2ETest.kt` | Branding customization tests |
| `app/src/androidTest/java/com/flockyou/oem/OemConfigurationE2ETest.kt` | Configuration flexibility tests |
| `app/src/androidTest/java/com/flockyou/oem/OemFeatureTogglesE2ETest.kt` | Feature toggle tests |
| `app/src/androidTest/java/com/flockyou/oem/OemBuildVariantsE2ETest.kt` | Build variant correctness |
| `app/src/androidTest/java/com/flockyou/oem/OemResourceIsolationE2ETest.kt` | Data isolation tests |
