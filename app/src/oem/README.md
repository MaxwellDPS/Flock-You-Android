# OEM Customization Directory

This directory is the `oem` product-flavor source set. It contains resources for OEM partners to customize the Flock You application with their own branding, plus the manifest overlay and the two classes that exist only in OEM builds.

## Directory Structure

```
app/src/oem/
├── README.md                    # This file
├── AndroidManifest.xml          # OEM manifest overlay (see "OEM-only components")
├── java/com/flockyou/
│   ├── directboot/DirectBootReceiver.kt      # Pre-unlock BLE capture (skeleton, disabled)
│   └── monitor/WifiMonitorShellReceiver.kt   # adb switch for WiFi monitor mode
└── res/
    ├── values/
    │   ├── strings.xml          # String overrides (app name, descriptions)
    │   └── colors.xml           # Color overrides (brand colors)
    ├── drawable/                # OEM-specific drawables
    ├── mipmap-hdpi/             # Launcher icons (72x72px)
    ├── mipmap-xhdpi/            # Launcher icons (96x96px)
    ├── mipmap-xxhdpi/           # Launcher icons (144x144px)
    └── mipmap-xxxhdpi/          # Launcher icons (192x192px)
```

## How to Customize

### 1. App Name and Strings

Edit `res/values/strings.xml` to override the application name and other text:

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">Your Brand Detector</string>
    <string name="app_name_oem">Your Brand Detector</string>
    <string name="app_description">Your custom app description</string>
</resources>
```

### 2. Brand Colors

Edit `res/values/colors.xml` to apply your brand colors. A color takes effect only if it overrides a name the app uses: the theme reads the `md_theme_dark_*` / `md_theme_light_*` colors defined in `app/src/main/res/values/colors.xml`. The `brand_primary` / `brand_secondary` names in the template's comments are not referenced by any code.

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="md_theme_dark_primary">#1A73E8</color>
    <color name="md_theme_dark_secondary">#34A853</color>
</resources>
```

### 3. Launcher Icons

The app's launcher icon is an adaptive icon defined in `app/src/main/res/mipmap-anydpi-v26/` (`ic_launcher.xml`, `ic_launcher_round.xml`): background `@color/ic_launcher_background`, foreground `@drawable/ic_launcher_foreground`. `minSdk` is 26, so that definition is used on every supported device and takes precedence over density-specific PNGs. To rebrand, override the foreground drawable (`res/drawable/ic_launcher_foreground.xml`) and the `ic_launcher_background` color here, or add your own `res/mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml`.

PNG icons in the placeholder mipmap directories are picked up only if your adaptive icon definition refers to them (or the adaptive definition is removed from `main`):

| Directory         | Size      | Files Needed                              |
|-------------------|-----------|-------------------------------------------|
| mipmap-hdpi       | 72x72px   | ic_launcher.png, ic_launcher_round.png    |
| mipmap-xhdpi      | 96x96px   | ic_launcher.png, ic_launcher_round.png    |
| mipmap-xxhdpi     | 144x144px | ic_launcher.png, ic_launcher_round.png    |
| mipmap-xxxhdpi    | 192x192px | ic_launcher.png, ic_launcher_round.png    |

Adaptive icon files:
- `ic_launcher.xml` (adaptive icon definition)
- `ic_launcher_foreground.xml` or `ic_launcher_foreground.png`
- `ic_launcher_background.xml` or a background color

### 4. Custom Drawables

Add any OEM-specific drawable resources (logos, backgrounds, etc.) to the `res/drawable/` directory.

## Building the OEM Variant

To build the OEM variant of the application:

```bash
# Debug build
./gradlew assembleOemDebug

# Release build
./gradlew assembleOemRelease
```

Outputs: `app/build/outputs/apk/oem/debug/app-oem-debug.apk` and `app/build/outputs/apk/oem/release/app-oem-release-unsigned.apk`. The debug build installs as `<package>.debug`, which the permission files for system images do not match. The release build also runs `generateOemSystemFiles` (permission XML files for the configured package name, in `app/build/generated/oem/`).

## Resource Merging

Android Gradle Plugin automatically merges resources from the `oem` source set with the `main` source set. Resources in `oem` take precedence over `main`, allowing you to override any resource without modifying the base application.

### Merge Priority (highest to lowest):
1. Build type resources (e.g., `debug/`)
2. Product flavor resources (e.g., `oem/`)
3. Main source set (`main/`)

## Build Configuration

The OEM build variant includes special build configuration flags:

- `IS_SYSTEM_BUILD = true` - Enables system-level features
- `IS_OEM_BUILD = true` - Enables OEM-specific behavior
- `BUILD_MODE = "oem"` - Identifies the build as OEM variant
- `OEM_PACKAGE_NAME` - The application ID, from the `OEM_PACKAGE_NAME` Gradle property (default `com.flockyou`)
- `FEATURE_*` - Feature flags from the `OEM_FEATURE_*` Gradle properties in `gradle.properties`; read them through `com.flockyou.config.OemFeatureFlags`

These can be accessed in code via `BuildConfig`:

```kotlin
if (BuildConfig.IS_OEM_BUILD) {
    // OEM-specific logic
}
```

## OEM-only components

`AndroidManifest.xml` in this directory is merged over `app/src/main/AndroidManifest.xml` for the `oem` flavor only. It requests `REQUEST_INSTALL_PACKAGES` and `UPDATE_PACKAGES_WITHOUT_USER_ACTION` for the self-updater (neither is privileged; `app/src/sideload/AndroidManifest.xml` does the same for sideload builds). It sets:

- `android:persistent` on the application from `-POEM_PERSISTENT_PROCESS` (default `false`).
- `com.flockyou.directboot.DirectBootReceiver`, enabled by `-POEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED` (default `false`). A skeleton: enabling it crashes the `:directboot` process on every boot until the application class is safe to create before first unlock.
- `com.flockyou.monitor.WifiMonitorShellReceiver`, enabled by `-POEM_FEATURE_WIFI_MONITOR_ENABLED` (default `true`). Exported, guarded by `android.permission.DUMP`; it stores the WiFi monitor-mode switch when the shell sends `com.flockyou.SET_WIFI_MONITOR` with the boolean extra `enabled` (see `docs/WIFI_MONITOR_DAEMON.md`).
- `com.flockyou.update.AppUpdateReceiver`, enabled by `-POEM_FEATURE_SELF_UPDATE_ENABLED` (default `true`). Not exported; receives install results and `MY_PACKAGE_REPLACED` (see `docs/SELF_UPDATE.md`).

## Signing

The `oem` flavor has no Gradle signing config: the release APK is unsigned and is meant to be signed with the platform certificate, normally by the ROM build (`certificate: "platform"` in `system/Android.bp`). See `OEM_INTEGRATION.md` in the repository root.

## Notes

- Delete the `.gitkeep` placeholder files after adding your actual resources
- All resources are optional - only override what you need to change
- Test your customizations with both debug and release builds
- Ensure launcher icons meet Google's design guidelines for adaptive icons
