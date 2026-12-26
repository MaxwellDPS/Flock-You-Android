# Contributing to Flock You Android

Thank you for your interest in contributing! This document covers how to set up the project for development and how the CI/CD pipeline works.

## Development Setup

### Prerequisites

- Android Studio Narwhal 3 Feature Drop (2025.1.3) or newer (AGP 8.13.2, Gradle 8.14.9 via the wrapper)
- JDK 21 (the `:litertlm-bridge` module reads Java 21 class files)
- Android SDK 34, NDK 27.2.12479018 and CMake 3.22.1 (for the RTL-SDR driver in `app/src/main/cpp/`)
- Git

### Getting Started

1. **Fork and clone the repository**
   ```bash
   git clone https://github.com/YOUR_USERNAME/Flock-You-Android.git
   cd Flock-You-Android
   ```

2. **Open in Android Studio**
   - File → Open → Select the project folder
   - Wait for Gradle sync to complete

3. **Run the app**
   - Select the `sideloadDebug` build variant (the flavors are `sideload`, `system` and `oem`)
   - Select a device/emulator
   - Click Run (▶️)

No API key is needed: the map uses osmdroid with OpenStreetMap tiles.

## CI/CD Pipeline

The project uses GitHub Actions for continuous integration and deployment.

### Workflows

| Workflow | Trigger | Purpose |
|----------|---------|---------|
| `android-ci.yml` | Push, PR, Manual | Build and unit tests for each flavor (oem, sideload, system), lint, a build of the Flipper app through Gradle (`bundle-fap`), and optionally a release with all three APKs |
| `release-on-tag.yml` | Tag push (`v*.*.*`) | Automatic release of the sideload APK when a version tag is pushed |
| `design-tokens.yml` | Push, PR (design-system and theme files) | `python3 scripts/design_tokens.py --check`: generated token files match `design-system/tokens/tokens.json` |
| `esp32-sniffer-tests.yml` | Push, PR (`esp32_sniffer/**`, `scripts/build-esp-firmware-bundle.sh`) | Host tests of the ESP32 sniffer firmware's protocol code (`make -C esp32_sniffer/test test`) and a build of the firmware bundle for every supported chip |
| `flipper-fap-ci.yml` | Push, PR (`flipper_app/**`), Manual | Builds the Flipper Zero FAP |

On push and pull request, `android-ci.yml` runs only when files under `app/` or `flipper_app/`, the Gradle files, the bundle scripts it uses or the workflow itself change.

The release build steps of both workflows install `ufbt`, build the Flipper app from `flipper_app/flock_bridge/` and fail unless the APK contains that build (`scripts/ci-check-bundled-fap.sh`). No built `.fap` is committed: a local build on a machine without `ufbt` produces an APK without the Flipper app. The same steps build the ESP32 sniffer firmware (`scripts/build-esp-firmware-bundle.sh`) and check that the APK carries it (`scripts/ci-check-bundled-esp-firmware.sh`); it is not committed either, so a local build has no board firmware unless you run that script first.

### Manual Release

1. Go to **Actions** → **Android CI/CD**
2. Click **Run workflow**
3. Configure options:
   - ✅ **Create a GitHub Release** - Check to create a release
   - **Release version** - e.g., `1.2.0`
   - **Mark as pre-release** - For beta/alpha releases
   - **Release notes** - Custom release notes (optional)
4. Click **Run workflow**

### Automatic Release (via Tags)

```bash
# Create and push a version tag
git tag v1.2.0
git push origin v1.2.0
```

This automatically triggers a release build of the sideload flavor. The version name comes from the tag (`v1.2.0` → `1.2.0`, passed as `FLOCKYOU_VERSION_NAME`) and the version code is derived from it.

## Setting Up Release Signing

One permanent key signs every sideload and system release. Android installs an update only over a copy signed with the same key, so in-app updates of the sideload build (`docs/SELF_UPDATE.md`) work only between releases signed with it.

> **Back the key up before the first release.** Keep the keystore file and its passwords in at least two safe places outside GitHub: secrets cannot be read back. If the key is lost, nobody can ever be updated again; every user would have to uninstall, which erases their data. If it leaks, someone else can sign updates that Android accepts. Never commit it.

Configure these repository secrets:

### Required Secrets

| Secret | Description |
|--------|-------------|
| `KEYSTORE_BASE64` | Base64-encoded keystore file |
| `KEYSTORE_PASSWORD` | Password for the keystore |
| `KEY_ALIAS` | Alias of the signing key |
| `KEY_PASSWORD` | Password for the key |

### Creating a Keystore

```bash
# Generate a new keystore
keytool -genkey -v -keystore release-keystore.jks \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -alias flockyou

# Convert to base64 for GitHub secrets
base64 -i release-keystore.jks | pbcopy  # macOS
base64 release-keystore.jks | xclip      # Linux
```

### Adding Secrets to GitHub

1. Go to your repository → **Settings** → **Secrets and variables** → **Actions**
2. Click **New repository secret**
3. Add each secret:

   **KEYSTORE_BASE64:**
   ```
   Paste the base64 output from above
   ```

   **KEYSTORE_PASSWORD:**
   ```
   Your keystore password
   ```

   **KEY_ALIAS:**
   ```
   flockyou (or whatever alias you used)
   ```

   **KEY_PASSWORD:**
   ```
   Your key password
   ```

### Without Signing Secrets

If none of the four secrets is configured, the release APKs are signed with a one-off key generated for that build (`scripts/ci-release-signing.sh`). Such a release cannot be installed over a previous release, and a later one cannot be installed over it, without uninstalling the app first, which erases its data; the release notes carry a warning and the certificate fingerprints. If only some of the secrets are set, the release job fails. An unsigned APK is never published.

Local release builds (`./gradlew assembleSideloadRelease`) are unsigned unless the `FLOCKYOU_RELEASE_*` environment variables are set. The OEM release APK is always built unsigned by Gradle, to be signed with the platform key.

## Code Style

- Follow [Kotlin coding conventions](https://kotlinlang.org/docs/coding-conventions.html)
- Use meaningful commit messages
- Keep commits focused and atomic

### Commit Message Format

```
type(scope): description

[optional body]
```

Types: `feat`, `fix`, `docs`, `style`, `refactor`, `test`, `chore`, `ci`

Examples:
```
feat(scan): add support for new device type
fix(ble): handle null device names
docs: update README with new features
ci(deps): update gradle to 8.2.2
```

## Pull Request Process

1. Create a feature branch from `main`
   ```bash
   git checkout -b feat/your-feature
   ```

2. Make your changes and commit

3. Push and create a PR
   ```bash
   git push origin feat/your-feature
   ```

4. Ensure CI passes (build, lint, tests)

5. Request review

## Testing

### Running Tests Locally

```bash
# Unit tests (one flavor; `./gradlew test` or `make test` runs all)
./gradlew testSideloadDebugUnitTest

# Lint
./gradlew lint

# Build debug APK (sideload flavor; `assembleDebug` builds all three flavors)
./gradlew assembleSideloadDebug

# Design tokens are in sync (also run in CI)
python3 scripts/design_tokens.py --check
```

Unit tests are in `app/src/test/`, instrumented tests in `app/src/androidTest/` (`./gradlew connectedAndroidTest`, needs a device).

### Testing Detection

For testing surveillance device detection without actual devices:

1. Create a WiFi hotspot with an SSID like `Flock_Test_Camera`
2. Use a BLE advertising app to broadcast as `Flock-Device`
3. The app should report both as Flock Safety cameras (pattern `(?i)^flock[_-]?.*`)

The "Test mode" screen (route `test_mode`) writes mock detections for a set of scenarios. To run recorded scanner input through the real detection pipeline, use scan capture and replay (`docs/SCAN_CAPTURE_FORMAT.md`).

## Project Structure

```
app/src/main/java/com/flockyou/
├── adsb/               # ADS-B aircraft receiver
├── ai/                 # On-device LLM analysis, prompts, rule-based descriptions
├── auto/               # Android Auto screens
├── baseline/           # Place baselines
├── capture/            # Scan capture & replay
├── config/             # Feature flags, network URLs
├── data/
│   ├── model/          # Data classes & detection patterns
│   └── repository/     # Database & data access
├── detection/          # Detection handlers, scoring, deduplication, Remote ID, TPMS
├── di/                 # Dependency injection
├── export/             # GPX / GeoJSON / WiGLE CSV, route sweep, evidence bundle
├── integrity/          # Device integrity checks (monitoring-app audit, mic/camera, USB)
├── locate/             # Tracker locate
├── monitoring/         # Satellite and GNSS monitors
├── network/            # Tor-aware HTTP client, Orbot
├── privilege/          # Sideload / system / OEM capability detection
├── scanner/            # Scan parameters per privilege mode, Flipper, ESP32 (esp/), monitor mode (monitor/), probes
├── security/           # App lock, nuke
├── service/            # Background scanning service
├── shannon/            # Shannon modem diagnostics (OEM)
├── surface/            # Widget, Quick Settings tiles
├── sweep/              # Bug sweep
├── testmode/           # Test scenarios
├── ui/
│   ├── EmergencyAlert*.kt  # Full-screen alert activity, screen and intent extras
│   ├── components/     # Reusable UI components (rows, badges, Technical details, Accessibility.kt, UiTestTags.kt)
│   │   ├── sensor/     # SensorScreen template and shared sensor cards
│   │   └── settings/   # Shared settings rows (sensor rows, presets, search field)
│   ├── navigation/     # Typed routes (Route.kt), NavHost, bottom bar, tab scaffold
│   ├── screens/        # Screen composables & ViewModels (tabs, detail, sensor screens, settings pages)
│   │   ├── cellhistory/  # Cell tower timeline and tower detail
│   │   ├── onboarding/   # Permission onboarding
│   │   └── settings/     # Settings hub, search, Protection, Developer, Background scanning, ...
│   └── theme/          # FlockTheme tokens (generated DesignTokens.kt), Material 3 theme, type, fonts
├── update/             # App updates (sideload, OEM)
├── util/               # Small helpers
└── worker/             # WorkManager jobs
```

OEM-only code is in `app/src/oem/`. Other top-level directories: `flipper_app/` (Flipper Zero app), `esp32_sniffer/` (ESP32 sniffer firmware), `system/` and `oem/` (ROM integration), `design-system/` (design tokens), `docs/`. `CLAUDE.md` has the project's constraints (privacy, file size, registry values) and an index of the developer docs: file maps and reference in `docs/dev/`, rules per area in `.claude/rules/`.

Outside `app/src/main`: `baselineprofile/` (Baseline Profile generator and Macrobenchmarks, see
`baselineprofile/README.md`), `app/src/benchmark/` (benchmark-only seed data), `app/src/debug/` (debug-only
activities such as `HiltTestActivity` for screen tests) and `design-system/` (tokens and component previews, not in
the APK).

## Questions?

Open an issue for:
- Bug reports
- Feature requests
- Questions about the codebase

## License

The project is licensed under the GNU General Public License, version 3 or (at your option) any later version. See [LICENSE](LICENSE) and [NOTICE.md](NOTICE.md).

---

Thank you for contributing! 🎉
