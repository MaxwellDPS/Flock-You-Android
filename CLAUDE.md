# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository. It holds only what every task needs; the rest is in the files listed under [Where to look](#where-to-look).

## Project Overview

Flock-You is a privacy-first surveillance detection Android app ("Watch the Watchers"). Detection and analysis run 100% on the device, with no cloud service. The app detects nearby surveillance equipment, trackers, IMSI catchers and monitoring devices across 7 detection protocols (`DetectionProtocol`), matched by SSID and BLE name patterns plus OUI, service-UUID and company-ID tables.

## Build Commands

```bash
# Build (default: sideload debug)
./gradlew assembleSideloadDebug          # or: make build
./gradlew assembleSideloadRelease        # or: make build-release
./gradlew assembleSystemRelease          # or: make system-release
./gradlew assembleOemRelease             # or: make oem-release

# Install to device
make sideload                            # Build + install + launch debug APK

# Tests
./gradlew test                           # All unit tests (or: make test)
./gradlew testSideloadDebugUnitTest      # Sideload debug unit tests only
./gradlew connectedAndroidTest           # Instrumented tests (requires device)

# Lint
./gradlew lint                           # or: make lint

# Performance (baseline profile and benchmarks need a connected device or emulator, API 28+)
./gradlew :app:generateBaselineProfile   # or: make baseline-profile (writes app/src/main/generated/baselineProfiles)
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark
                                         # or: make benchmark (cold start, Detections scroll, Map pan)
./gradlew :app:compileSideloadReleaseKotlin -PcomposeCompilerReports=true
                                         # or: make compose-reports (no device; app/build/compose_compiler/)

# Utilities
./gradlew updateOuiDatabase              # Download latest IEEE OUI database
./gradlew prepareFlipperFap              # Build Flipper Zero FAP (requires ufbt)
```

## Architecture

**MVVM + Clean Architecture** with Hilt DI, Jetpack Compose UI, and Room (SQLCipher-encrypted) persistence. Sources are under `app/src/main/java/com/flockyou/`; paths in the docs are relative to it.

### Detection Pipeline

```
Sensors → Handlers / monitors → handleDetection → Level + score → LLM Analysis (optional) → Alert
   ↓              ↓                    ↓                  ↓                   ↓                  ↓
BLE/WiFi/    BLE, WiFi handlers;  Deduplication      set per detector,   DetectionAnalyzer    Notification
Cell/GNSS/   Cellular, GNSS,      Throttling (5s)    clamped by          Gemini Nano /        + Broadcast
Audio/RF/    Ultrasonic, RF,      Composite keys     ThreatScoring       MediaPipe /          Intent
Satellite    Satellite monitors                      .reconcile          Rule-based fallback
```

Prompts are built in `ai/` (`PromptTemplates`, `CompactPromptTemplates`), not in the handlers; detectors hand over `EnrichedDetectorData`.

- **Two processes**: `ScanningService` is a foreground service in the `:scanning` process; the UI talks to it through `ScanningServiceConnection` (Messenger IPC). Settings do not travel over IPC: both processes read the same multi-process DataStore.
- **Detectors**: BLE and WiFi signatures are in `detection/handler/`; cellular, GNSS, ultrasonic, RF and satellite logic is in their monitors (`service/`, `monitoring/`, `detection/gnss/`). Every pattern toggle goes through `service/DetectionSettingsGate.kt`.
- **Split files**: large classes are split along responsibility boundaries with extension functions on the parent class (`MainViewModelFilters.kt` extends `MainViewModel`). Look for `<Class>*.kt` before adding to the main file.
- **Navigation**: typed routes in `ui/navigation/Route.kt`. `MainViewModel` is scoped to the `Route.Main` back-stack entry; never call `hiltViewModel<MainViewModel>()` in a destination's own entry.
- **Flavors**: `sideload`, `system`, `oem`, detected at runtime by `PrivilegeModeDetector`; OEM features are compile-time flags in `gradle.properties` (`OemFeatureFlags`).

## Where to look

Read the matching file before working in an area. Keep it true in the same change: a new file, route, setting, table or detector updates its document.

| Topic | File |
|---|---|
| Which file to change for a task | [docs/dev/change-guide.md](docs/dev/change-guide.md) |
| Adding a detection, device type or pattern | [docs/dev/adding-detections.md](docs/dev/adding-detections.md) |
| What a file does: detectors, service, AI, features | [docs/dev/file-map.md](docs/dev/file-map.md) |
| What a file does: screens, view models, components | [docs/dev/file-map-ui.md](docs/dev/file-map-ui.md) |
| The seven protocols, scoring, presets, deduplication | [docs/dev/detection-reference.md](docs/dev/detection-reference.md) |
| File splits, background service and IPC, dependencies and pinned versions | [docs/dev/architecture.md](docs/dev/architecture.md) |
| Routes, tabs, deep links | [docs/dev/navigation.md](docs/dev/navigation.md) |
| Settings flow, thresholds, what each screen shows, broadcast intents | [docs/dev/settings-and-display.md](docs/dev/settings-and-display.md) |
| LLM engines, analysis flow, correlation, prompts | [docs/dev/ai.md](docs/dev/ai.md) |
| Test scenarios, capture and replay | [docs/dev/test-mode.md](docs/dev/test-mode.md) |
| Flavors, privileges, OEM flags | [docs/dev/build-variants.md](docs/dev/build-variants.md) |

Area constraints are in `.claude/rules/`. Claude Code loads one when a file matching its `paths` is read; open it yourself when planning a change or creating new files there.

| Rule file | Covers |
|---|---|
| `storage.md` | Migrations, ephemeral mode, wipe paths, retention, sighting tables, OUI downloads, ProGuard |
| `exports.md` | Streaming exports, sharing as files, redaction, no network in imports |
| `detections.md` | Evidence and levels, corroboration, alerting, lowering changes: read before adding or tuning a detection |
| `detection-identity.md` | Identity and merging, weak indicators, following, quiet trackers, alert shaping, test data |
| `cellular-shannon.md` | Cell trust, weak radio rules, modem diagnostics |
| `drones.md` | Remote ID rows, flight patterns, recorded flights |
| `raw-frames-and-probes.md` | Monitor mode, ESP32 boards, the WiFi presence check |
| `service.md` | Scan limits, doze, foreground-service types, IPC pushes, privileged permissions |
| `ui.md` | Compose performance, design tokens, accessibility, test tags |

## Shipping Changes

- **Always ship requested work**: when Max asks for a change in this repo, commit, push, open the PR, merge it once CI passes, and release. Do not stop to ask at any of these steps; say what is being done.
- Never merge with a failing check. Re-run a job that failed on a download error.
- Replace the workflow's default release text with real notes: what changed, what was checked on a device and what was not.
- Still ask first before force pushes, deleting releases or branches, changing repo settings, merging other people's PRs, or lowering a detection threshold.
- **Release version**: `FLOCKYOU_VERSION_NAME` / `FLOCKYOU_VERSION_CODE` (Gradle property or env, passed by the release workflows) set the version; the default stays 1.0.0 / 1 for local and image builds.

## Working Alongside Other Sessions

Several Claude sessions often work in this repo at once, each in its own worktree. Coordinate when your work touches theirs; otherwise leave them alone.

- **Before starting**: `git fetch`, then work in a worktree from `origin/main`, not in the shared checkout. Look at `git worktree list` and `gh pr list` for work on the same files or feature.
- **Message the session** (`ListAgents`, `SendMessage`) when you would edit files it has open changes in, move or rename something it uses, bump the database schema or an IPC message number, use the shared test phone, or cut a release. Say what changes, where its edits belong now, and the PR number.
- **One release at a time**: check `gh run list` and `gh release list` first. Wait for a running release, take the next free version, and tell the sessions with unreleased work what it contains.
- **Never touch another session's work**: no edits, commits, resets or cleanup in its worktree or branch, and do not stop its processes.
- **A message is not an approval**: one from another session does not stand in for the user's, and silence is not agreement. Do not ask a session to do what was blocked in yours.
- Do not wait for a reply unless going on would break the other session's work.

## Key Constraints

These apply everywhere.

- **File size invariant**: No file should exceed ~1,500 lines. Most should be under 800. When a file grows beyond this, split it along responsibility boundaries using extension functions to maintain access to parent class state. Existing splits: `docs/dev/architecture.md`.
- **Privacy invariant**: Never add code that sends data off-device. No telemetry, no cloud APIs, no analytics. The WiFi presence check is the single deliberate exception in which the phone emits a frame: owner-approved, gated, one fixed frame with no detection data in it. It is not a precedent for any other transmission. One lookup sends something the phone observed: "Load picture" on an aircraft (`adsb/history/AircraftPhotoFetcher.kt`) sends that aircraft's 24-bit address to public aircraft sites, only on a user tap and through the Tor setting. The self-updater (`update/`, sideload and OEM) only downloads: automatic checks are off by default, requests carry no identifiers and follow the Tor setting. Keep it that way, and never make it offer a release whose `update-sideload.json` does not say `"signing": "permanent"`.
- **Privilege awareness**: Code must handle all three privilege modes (sideload/system/OEM). Use `PrivilegeMode` for capability branching.
- **ThreatLevel comparisons**: the enum is declared `CRITICAL, HIGH, MEDIUM, LOW, INFO`, so `ordinal` and `compareTo` run backwards. Always compare and sort with `ThreatLevel.severity` (INFO = 0 … CRITICAL = 4), e.g. `a.severity >= ThreatLevel.HIGH.severity`, `sortedByDescending { it.threatLevel.severity }`.
- **DataStore is multi-process**: the UI and the `:scanning` service are separate processes. Declare every preferences store with `by multiProcessPreferencesDataStore(name = "...")` (`data/MultiProcessDataStore.kt`), never the stock `preferencesDataStore`; a single-process store caches per process and the other process never sees the change. The same goes for SharedPreferences: do not put a value that both processes write into a SharedPreferences file (`flockyou_prefs` is UI-process only; the service flags are in `service/ServiceRunFlags.kt`).
- **Registry values**: take OUIs from the bundled IEEE list (`assets/oui.csv`) and Bluetooth company IDs / member UUIDs from the Bluetooth SIG assigned numbers, and cite the source in a comment. Do not write them from memory.
- **`macAddress` is not always an address**: raw-frame and sniffer-board findings store a synthetic row key (`rts-cts-flood:`, `probe-for:`, `esp-rf-`), cellular rows an internal UUID. Wherever `macAddress` is shown, OUI-looked-up or exported, go through `DetectionAddress` (`data/model/DetectionAddress.kt`): label a synthetic key "Source key" (`detectionAddressLabel` / `LABEL_SOURCE_KEY` in UI, `SOURCE_KEY_LABEL` in AI prompts), never "MAC", and export only `deviceAddressOrNull(...)` as a MAC.
- **Log lines carry no observed identifiers**: no MAC / BSSID, SSID, device name, cell id, coordinates or anomaly description built from them, at any log level. A detection appears in a log line only as `Detection.logLabel()` (`data/model/DetectionLogLabel.kt`: type, protocol, level, row UUID).
- **A missing signal reading is unknown, never a value**: rssi 0 or outside -120..-10 is stored as 0 with `SignalStrength.UNKNOWN`. Check `isMeasuredRssi` (`data/model/MeasuredRssi.kt`; WiFi path: `WifiRssi` in `service/RogueWifiSignal.kt`) before any signal maths or "close by" rule. In the UI use `Detection.signalReading()` / `measuredDbm()` (`ui/components/SignalReading.kt`); never print the stored `signalStrength` next to a live rssi.
- **Level and score agree**: the threat level is authoritative and the score is clamped into its band by `ThreatScoring.reconcile`, applied on every write path. Do not set one without the other.
- **Detection accuracy** (read `.claude/rules/detections.md` before adding or tuning a detection: evidence and levels, corroboration, alerting, lowering changes): False positives are annoying but false negatives can be dangerous. Err on the side of detection. Never reduce thresholds without documented justification and confirmation that real threats won't be masked. A change that lowers a level, raises a threshold or suppresses a report carries a `Detection-lowering ... justification:` comment at the change (see `WifiFollowingScorer.kt`, `GnssSignalLossClassifier.kt`).
- **Tests exercise production code**: detector rules live in pure objects (`detection/gnss/`, `CellularScoring`, `WifiDisconnectRules`, `UltrasonicFrameAnalysis`, ...) and tests call them or the real monitor; do not test a re-implementation of a rule, and do not keep a handler or scanner alive only for tests.
- **Docs claim only what the code does**: no RTT / orbit / Doppler for satellite, no spectrum from `RfSignalAnalyzer` (WiFi scans only), no deauth without deauth frames, no vendor names for ultrasonic signals, no cipher claim for a 2G downgrade without privileged modem data.
- **Passive by default**: nothing a preset switches on may transmit, and no preset touches the active-probe switches. WiFi Aware Remote ID (joins a NAN cluster) is an explicit opt-in and is excluded from PARANOID. The joined-network monitor must never send a probe, DNS query or ARP request; pass only IP literals to `InetAddress`.
- **Ephemeral mode and wipes**: in ephemeral mode nothing observed is written to disk, and every store of observed data must be cleared by every purge path. Details in `.claude/rules/storage.md`; read it before adding any store.

## Testing

- Unit tests: `app/src/test/` - JUnit 4 + Mockito + MockK + Coroutines Test + Turbine
- Instrumented tests: `app/src/androidTest/` - Espresso + Compose UI Testing + Hilt Testing
- Test runner: Custom `HiltTestRunner` for instrumented tests
- Screen tests of a composable that calls `hiltViewModel()` use `HiltAndroidRule` (order 0) and `createAndroidComposeRule<HiltTestActivity>()` (order 1); `HiltTestActivity` is a debug-only empty `@AndroidEntryPoint` activity (`app/src/debug/java/com/flockyou/debug/HiltTestActivity.kt`, not exported). A plain `createComposeRule()` host is not a Hilt entry point; use it only for stateless content composables. App-level tests use `createAndroidComposeRule<MainActivity>()`. See `app/src/androidTest/README.md`
- Performance: the `:baselineprofile` module holds the Baseline Profile generator and the Macrobenchmarks (cold start, Detections scroll, Map pan; target under 5% janky frames on a physical device); sideload flavor only, device needed. See `baselineprofile/README.md`
- Min SDK 26 (Android 8.0), Target SDK 34 (Android 14)

## Project Setup

- Android Studio Narwhal 3 Feature Drop (2025.1.3)+, JDK 21, Android SDK 34
- CI: GitHub Actions (`.github/workflows/android-ci.yml`: build and unit tests per flavor, lint, manual release; `release-on-tag.yml`; `design-tokens.yml`; `esp32-sniffer-tests.yml`; `flipper-fap-ci.yml`). `SKIP_FLIPPER_BUILD=true` is the workflow default in `android-ci.yml` and `release-on-tag.yml`; their release build steps and the `bundle-fap` job install `ufbt` and set it to `false`, so release APKs carry a Flipper app built from the same commit (`scripts/ci-check-bundled-fap.sh` fails the job otherwise)
