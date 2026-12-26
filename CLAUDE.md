# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Flock-You is a privacy-first surveillance detection Android app ("Watch the Watchers"). All processing is 100% on-device with zero cloud connectivity. The app detects nearby surveillance equipment, trackers, IMSI catchers, and monitoring devices across 7 detection protocols and 77 device types (`DeviceType`), matched by 67 SSID and 66 BLE name patterns plus OUI, service-UUID and company-ID tables.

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

**MVVM + Clean Architecture** with Hilt DI, Jetpack Compose UI, and Room (SQLCipher-encrypted) persistence.

**File size invariant**: No file should exceed ~1,500 lines. Most should be under 800. Large files have been split along responsibility boundaries:

| Original File | Split Into | Boundary |
|----------------|-----------|----------|
| `Components.kt` | `ThemeExtensions.kt`, `StatusComponents.kt`, `DetectionCard.kt` (since replaced by `DetectionRow.kt`), `CommonComponents.kt`, `SwipeableDetectionCard.kt` (since replaced by `SwipeableDetectionRow.kt`) | Visual concern (theme helpers, status widgets, card types, generic composables) |
| `PromptTemplates.kt` | `PromptTemplates.kt`, `EnrichedPromptTemplates.kt`, `DescriptionGenerator.kt`, `BatchPromptTemplates.kt` | Prompt audience (single detection, enriched heuristic, rule-based fallback, multi-detection batch) |
| `DetectionPatterns.kt` | `DetectionPatterns.kt`, `SsidPatterns.kt`, `BleNamePatterns.kt`, `DeviceTypeInfoEntries.kt` | Pattern type (core + OUI + UUIDs, SSID regex list, BLE name regex list, device info entries) |
| `MainScreen.kt` (pager, retired in Phase 2) | `ui/navigation/AppNavHost.kt` + `MainTabsScaffold.kt` + `FlockBottomBar.kt`, `HomeScreen.kt`, `DetectionsScreen.kt`, `NearbyDevicesScreen.kt`, `MapScreen.kt`, the sensor screens (`SensorScreen` template, Phase 3), `FilterBottomSheet.kt`, `MainScreenDialogs.kt` | One destination per tab / pushed screen; the scaffold only hosts the bar and snackbar |
| `DetectionDetailSheet.kt` (retired in Phase 2) | `DetectionDetailRoute.kt`, `DetectionDetailScreen.kt`, `DetectionDetailHeader.kt`, `DetectionDetailBottomBar.kt`, `DetectionFlagReasons.kt`, `DetectionEvidence.kt`, `DetectionHeuristics.kt`, `DetectionLocationSection.kt`, `DetectionDeviceInfoSections.kt`, `DetectionAnalysisSection.kt`, `DetectionRawTechnicalSection.kt`, `DetectionShareExport.kt` | Full-screen detail: route (state, dialogs, intents) vs stateless screen vs one file per section |
| `MainViewModel.kt` | `MainViewModel.kt`, `MainViewModelFilters.kt`, `MainViewModelSettings.kt`, `MainViewModelFlipper.kt`, `MainViewModelDebug.kt` | Domain (core VM, filter/sort logic, settings mutations, Flipper connection, AI/debug actions) |
| `ScanningService.kt` | `ScanningService.kt`, `ScanningServiceBroadcaster.kt`, `SubsystemManager.kt`, `DetectionProcessor.kt` + `ScanningServiceState.kt`, `ScanningServiceModels.kt` | Lifecycle vs IPC broadcast vs subsystem start/stop vs detection handling vs shared state vs data classes |
| `DetectionAnalyzer.kt` | `DetectionAnalyzer.kt`, `PatternAnalyzer.kt`, `AnalysisHelpers.kt` | Analysis scope (progressive analysis orchestrator, cross-detection pattern recognition, contextual insight gathering) |
| `BleDetectionHandler.kt` | + `BleDetectionModels.kt`, `BleSpamDetection.kt`, `BleTrackerAnalysis.kt`, `BleSignatureChecks.kt`, `BleTrackerFrames.kt`, `BleFrameChecks.kt`, `BleTrackerMotion.kt` | Models, spam detection, tracker/following analysis, signature checks, pure frame decoders, frame checks, motion evidence |
| `CellularMonitor.kt` | + `CellularMonitorAnalysis.kt`, `CellularMonitorScoring.kt`, `CellularMonitorDescriptions.kt`, `CellularMonitorPersistence.kt`, `CellularMonitorSnapshots.kt`, `CellularMonitorPolling.kt`, `CellularMonitorSubscriptions.kt`, `CellularMonitorNeighbourhood.kt`; pure rules in `CellularScoring.kt`, `CellularNeighbourWatch.kt`, `CellularNeighbourhoodWatch.kt`, `CellularTwoGGuidance.kt` | Anomaly analysis, helpers, wording, persistence, cell snapshots, cell-info polling, per-SIM watchers, place-rule glue; scoring and rules as pure objects |
| `GnssSatelliteMonitor.kt` | + `GnssSatelliteMonitorAnalysis.kt`, `...Patterns.kt`, `...Conversion.kt`, `...Measurements.kt`, `...CrossChecks.kt`, `GnssAuxSources.kt`, `GnssMotionSensor.kt`; pure checks in `detection/gnss/` | Spoofing/jamming analysis, attack patterns, analysis building, raw measurements, network/raw/dual-band/baro cross-checks, passive network fixes and barometer, accelerometer |
| `SatelliteMonitor.kt` | + `...Connection.kt`, `...Manager.kt`, `SatelliteManagerBridge.kt`, `SatelliteAnomalyKeys.kt`, `SatelliteDetermination.kt`, `SatelliteExpectation.kt`, `SatelliteTransportWatcher.kt`, `ForcedSatelliteCorrelation.kt` | Per-SIM snapshots, SatelliteManager probing and listeners, detail keys and classification, pure state machine and anomaly rules, expected service, transport callback, forced-to-satellite correlation |
| `UltrasonicDetector.kt` | + `UltrasonicDetectorAnalysis.kt`, `...Descriptions.kt`, `...ScanProcessing.kt`, `UltrasonicCapture.kt`, `UltrasonicSpectrum.kt`, `UltrasonicFrameAnalysis.kt`, `UltrasonicFingerprint.kt`, `UltrasonicJammerLogic.kt`, `UltrasonicMicResponse.kt`, `UltrasonicRecurrencePolicy.kt` | Beacon logic, wording, per-scan processing, capture, spectrum, frame tracking, fingerprint, jammer check, learnt floor, re-sighting policy |
| `RogueWifiMonitor.kt` | + `RogueWifiEvilTwinDetection.kt`, `RogueWifiNetworkAnalysis.kt`, `RogueWifiAnomalyPipeline.kt`, `RogueWifiDisconnects.kt`, `RogueWifiBssidSiblings.kt`, `RogueWifiVehicleRules.kt`, `WifiInformationElements.kt`, `WifiPlaceMemory.kt`, `WifiPlacePersistence.kt`, `RogueWifiDetectionRow.kt` | Evil twin, per-network and following analysis, store/alert pipeline, disconnect rules, sibling BSSIDs, van rules, IE parsing, place memory, anomaly-to-row conversion |
| `RfSignalAnalyzer.kt` | + `RfHiddenNetworkAnalysis.kt`, `RfSignalAnalyzerDebug.kt`, `RfJammerEvidence.kt`, `RfAnomalyDetections.kt` | Hidden-network analysis, debug export, jammer rule, anomaly-to-detection mapping |
| `ScanningService.kt` (second split) | + `ScanningServiceHealth.kt`, `ScanningServiceScanResults.kt`, `ScanningServicePlatform.kt` | Watchdog, BLE/WiFi result processing, wake lock/notification/battery |
| `ScanningService.kt` (third split) | + `ScanningServiceScanLoop.kt`, `ScanningServiceFeatureHooks.kt` | Scan loop coroutine; detector creation/teardown and per-feature lifecycle hooks |
| `ScanningServiceIpc.kt` | + `ScanningServiceConnection.kt` | IPC protocol object vs client connection class |
| `CellularDetectionHandler.kt` | + `CellularDetectionContext.kt`, `CellularDetectionHandlerDescriptions.kt`, `CellularDetectionPolicy.kt` | Context types, mapping and wording, verdicts and report rate limit |
| `DetectionPatterns.kt` (second split) | + `DetectionPatternsIdentityTables.kt`, `...RfProfiles.kt`, `...EquipmentProfiles.kt` | Data tables; the object delegates to them |
| `DeviceTypeProfile.kt` | + `InfrastructureAndConsumerProfiles.kt`, `NetworkAndCommercialProfiles.kt` | Profile groups |
| Sensor screens (Phase 3) | `ui/components/sensor/*` (scaffold + shared sensor cards), per sensor `*SensorScreen.kt` / `*DetectionScreen.kt` + `*SensorSections.kt` + `*SensorTechnical.kt`, `ui/screens/cellhistory/*` | Shared template vs per-sensor simple cards vs advanced Technical details |
| UI screens | `SatelliteDetection*.kt` + `SatelliteOverviewTab.kt`, `MainScreenFlipper*.kt`, `AllDetections*.kt`, `NearbyDevices*.kt` + `Nearby*.kt`, `Home*.kt`, `Detections*.kt`, `Detection*Section.kt`, `DetectionSettings*.kt`, `AiSettings*Cards.kt`, `ServiceHealthDashboard.kt`, `ServiceHealthDiagnostics.kt`, `ServiceHealthHardware.kt`, `ServiceHealthModel.kt`, `SettingsScreenSections.kt`, `*SettingsSections.kt`, `NukeTriggerSections.kt`, `Map*.kt` (`MapChrome.kt`, `MapSheets.kt`, `MapClusterSheet.kt`, `MapMarkerLayer.kt`, `MapMarkerClustering.kt`), `Rf*.kt` (`RfFlaggedSignals.kt`, `RfSubGhzActivity.kt`, `RfFlipperConnection.kt`), `BugSweep*Tab.kt` | One file per tab / card group |
| `SettingsScreen.kt`, `DetectionSettingsScreen.kt`, `SettingsComponents.kt` (retired in Phase 4) | `ui/screens/settings/` (hub, search, Protection, Protection sensor, Developer, Background scanning, Automation, ESP32), `ui/components/settings/` (shared settings rows) | One page per hub row; shared rows vs page bodies |
| `EmergencyAlertActivity.kt` (Phase 5) | + `EmergencyAlertScreen.kt`, `EmergencyAlertContent.kt` | Activity (window, keyguard, sound, vibration, intent) vs stateless Compose screen vs pure extras model (build from a `Detection`, read back; JVM-tested) |
| `PermissionSetupWizard.kt` (retired in Phase 5) | `ui/screens/onboarding/*`, `PermissionWizardLogic.kt`, `OnboardingGateScreens.kt` | Flow and requests vs step layout vs copy / detection-method catalogue vs advanced details; pure step model; battery step and dialogs |
| Shared UI semantics (Phase 6, no file split) | `ui/components/Accessibility.kt`, `ui/components/UiTestTags.kt` | Accessibility modifiers and spoken text used by every screen vs stable test tags shared with `:baselineprofile` |

Line counts in the UI tables of the File Map (UI Navigation and App Shell, UI Screens, UI ViewModels, UI Components) are `wc -l` counts from Phase 6 of the UI rework, after these splits; the AI table's counts are `wc -l` values at v0.0.14; the detector tables (Detection Handlers & Framework, Detection Patterns & Data Model, Service & Scanning, Monitoring, the Flipper rows of Other) were re-measured after the detector build-out (Room schema 16); counts marked `~` are approximate. No source file is over 1,500 lines; the largest UI files are `MainViewModel.kt` (1,287) and `FlipperSettingsScreen.kt` (1,122). `@Synchronized` members, lifecycle overrides, callbacks named in `proguard-rules.pro` and members mocked in tests stay in the class.

Split files use extension functions on the parent class (e.g., `MainViewModelFilters.kt` defines extension functions on `MainViewModel`) to maintain access to internal state while keeping files focused.

### Detection Pipeline

```
Sensors → Handlers / monitors → handleDetection → Level + score → LLM Analysis (optional) → Alert
   ↓              ↓                    ↓                  ↓                   ↓                  ↓
BLE/WiFi/    BLE, WiFi handlers;  Deduplication      set per detector,   DetectionAnalyzer    Notification
Cell/GNSS/   Cellular, GNSS,      Throttling (5s)    clamped by          Gemini Nano /        + Broadcast
Audio/RF/    Ultrasonic, RF,      Composite keys     ThreatScoring       MediaPipe /          Intent
Satellite    Satellite monitors                      .reconcile          Rule-based fallback
```

Prompts are built in `ai/` (`PromptTemplates`, `EnrichedPromptTemplates`, ...), not in the handlers; detectors hand over `EnrichedDetectorData`.

### Background Service

`ScanningService` runs as a foreground service in the `:scanning` process. Auto-restarts via `BootReceiver` and `ServiceRestartJobService`. Communicates with the UI via `ScanningServiceConnection` IPC.

The service class is split across extension files (see the split table above): `ScanningService.kt` (lifecycle, IPC handler), `ScanningServiceScanLoop.kt` (scan loop), `ScanningServiceFeatureHooks.kt` (detector creation/teardown, per-feature hooks), `ScanningServiceScanResults.kt` (BLE/WiFi result processing), `ScanningServiceHealth.kt` (watchdog), `ScanningServicePlatform.kt` (wake lock, notification), `ScanningServiceBroadcaster.kt` (IPC broadcast helpers), `SubsystemManager.kt` (subsystem start/stop), `DetectionProcessor.kt` (detection handling, alerts, broadcasts), `ScanningServiceState.kt` (shared state flows) and `ScanningServiceModels.kt` (data classes). `ScanningServiceIpc.kt` holds the IPC protocol constants; `ScanningServiceConnection.kt` is the client-side connection used by the UI process.

Small service-process flags the Home screen shows (microphone foreground type refused, database available, high-activity BLE devices, Shannon diag status) travel as one `MSG_SERVICE_FLAGS` message (`service/ServiceFlags.kt`, `ServiceFlagsCodec`; decoding never throws, garbage gives defaults). `SeenDevice` lists carry the raw advertisement / scan fields that advanced Nearby shows (`txPowerLevel`, `isConnectable`, `addressType`, `frequencyMhz`, `capabilities`, `channelWidth`).

Sensor-screen streams (Phase 3, advanced-data manifest 15e-15i) ride in the existing per-sensor messages, bounded by `IpcPayloadLimits` and newest first: `KEY_CELL_INFO_REPORT_JSON` (per-SIM `CellInfoReport`, JSON `null` when cleared) in `MSG_CELLULAR_DATA`, `KEY_ROGUE_WIFI_EVENTS_JSON` in `MSG_ROGUE_WIFI_DATA`, `KEY_RF_EVENTS_JSON` in `MSG_RF_DATA`, `KEY_ULTRASONIC_EVENTS_JSON` in `MSG_ULTRASONIC_DATA`, `KEY_GNSS_MONITOR_STATUS` in `MSG_STATE_UPDATE` / `MSG_SUBSYSTEM_STATUS`; plus `MSG_SHANNON_DATA` (139: Shannon SDM anomalies + decoder statistics). `ScanningService.clearCellularSnapshots()` (`ServiceDataPurge.kt`) empties the cell info report and Shannon data on every purge path and on an ephemeral-mode toggle, and broadcasts the cleared state.

### Navigation

Type-safe navigation-compose 2.8. Destinations are the sealed `Route` in `ui/navigation/Route.kt` (`@Serializable` objects, plus `Route.TrackerLocate(mac, name, type)`, `Route.DetectionDetail(id)` and `Route.CellTower(cellId)`); the graph is `AppNavHost()` in `ui/navigation/AppNavHost.kt`, transitions in `NavTransitions.kt`. Navigate with `navController.navigate(Route.Settings)`. Each route keeps its old string as `legacyName` (full list below), used only by the debug screenshot automation (`pending_route`), `OemFeatureFlags.isRouteEnabled` and logs. OEM feature flags remove whole destinations (`Route.isEnabled()`: `Map` and `KnownCameras` need `MAP_ENABLED`, `NukeSettings` `NUKE_ENABLED`, `AiSettings` `AI_ENABLED`, `UltrasonicDetection` and the ultrasonic `ProtectionSensor` `ULTRASONIC_DETECTION_ENABLED`, `Flipper` and `FlipperSettings` `FLIPPER_ZERO_ENABLED`, `EspSniffer` `ESP32_SNIFFER_ENABLED`); the NavHost does not register a disabled destination.

| Graph part | Routes | Notes |
|---|---|---|
| Tab graph `Route.Main` (legacy `main`) | `Home` (start), `Detections`, `Nearby`, `Map` | Nested graph, drawn inside `MainTabsScaffold` with `FlockBottomBar` (`MainTab` enum, `enabledMainTabs()`); `Route.isTabDestination` is true for the four tabs only. Tab switches save and restore each tab's state (`popUpTo<Route.Home> { saveState = true }`); Detections carries the "needs review" badge (`MainViewModel.detectionsBadgeCount`) |
| Pushed | `DetectionDetail(id)`, every settings / sensor screen | Full screen above the tabs, no bottom bar |
| Summary | `PeriodSummary` | Pushed from Home > More. Shares the `Route.Main` `MainViewModel`; period and AI overview are in its own `PeriodSummaryViewModel` |
| Drones map | `Drones` (`MAP_ENABLED`) | Pushed from the live drone banner (`MainTabsScaffold`, shown above every screen but this one while Remote ID is received) and from Home > More |
| Sensor screens (`SensorScreen` template) | `Cellular`, `WifiSecurity`, `Bluetooth`, `SatelliteDetection` + `Gnss` (same screen, opened on its GNSS tab), `UltrasonicDetection` (`ULTRASONIC_DETECTION_ENABLED`), `RfDetection`; `Flipper` (`FLIPPER_ZERO_ENABLED`) opens the RF screen on its Flipper tab | Pushed from the Home sensor tiles. All share `MainViewModel` and collect only their slice |
| Settings (`ui/screens/settings/`) | Hub `Settings` (search, groups Protection / Alerts / Privacy and security / Devices and AI / System, footer). Pages: `Protection` (legacy `protection`) -> `ProtectionSensor(sensor)` (`protection_sensor?sensor=`, ids in `ProtectionSensors`, checked by `Route.isValidProtectionSensor`), `AllDetections` (Detection rules), `Notifications`, `AlertCustomization` (`alert_customization`), `Automation` (`automation`), `SurfaceSettings`, `Places`, `KnownCameras`, `Security` (App lock), `NukeSettings` (Emergency wipe), `Privacy` (Data and retention), `DeviceIntegrity`, `FlipperSettings`, `EspSniffer` (`esp_sniffer`, `ESP32_SNIFFER_ENABLED`), `ActiveProbes`, `AiSettings`, `BugSweep`, `BackgroundScanning` (`background_scanning`), `ServiceHealth`, `Developer` (`developer`); `SignaturePacks` from Detection rules ("Packs"), `TestMode` from Developer | `DetectionSettings` (`detection_settings`) is an alias: it opens `ProtectionScreen`. Hub rows whose route is compiled out are left out (`Route.isEnabled()`). `Developer` and `EspSniffer` share the `Route.Main` `MainViewModel` |
| Cell history | `CellInfo` (serving + neighbour cells per SIM, Shannon modem diag), `CellTimeline` (search, filter chips, map synced with a paged day-grouped list), `CellTower(cellId)` (tower detail; `cellId` must pass `Route.isValidCellId`, max 64 chars) | Pushed from the Cellular screen; `CellTimeline` / `CellTower` have their own Hilt ViewModels (`CellHistoryViewModel`, `CellTowerDetailViewModel`), not `MainViewModel` |
| Deep links | `DeepLink.Detection(id)` -> pop to `Route.Home`, push `Route.DetectionDetail(id)`; `DeepLink.Correlation(id)` -> Detections, then `Route.LinkedPattern(id)` above it | Handled in `AppNavHost` once the tab graph's `MainViewModel` exists. `id` must pass `DeepLink.isValidId`; the detail resolves Room or the ephemeral store (`findDetectionForDeepLink`) and shows "no longer available" when gone. Details stack (a related detection opens above); a second tap on the showing detail is ignored |

Every route in `ui/navigation/Route.kt`, with its `legacyName`:

| Group | `Route` (`legacyName`) |
|---|---|
| Tab graph | `Main` (`main`), `Home` (`home`), `Detections` (`detections`), `Nearby` (`nearby`), `Map` (`map`) |
| Detail and tools | `DetectionDetail(id)` (`detection_detail?id=`), `TrackerLocate(mac, name, type)` (`tracker_locate?mac=&name=&type=`), `RouteSweep` (`route_sweep`), `EvidenceBundle` (`evidence_bundle`), `BugSweep` (`bug_sweep`), `PeriodSummary` (`period_summary`) |
| Sensor screens | `Cellular` (`cellular`), `WifiSecurity` (`wifi_security`), `Bluetooth` (`bluetooth`), `SatelliteDetection` (`satellite_detection`), `Gnss` (`gnss`), `UltrasonicDetection` (`ultrasonic_detection`), `RfDetection` (`rf_detection`), `Flipper` (`flipper`) |
| Cell history | `CellInfo` (`cell_info`), `CellTimeline` (`cell_timeline`), `CellTower(cellId)` (`cell_tower?id=`) |
| Settings: hub, Protection | `Settings` (`settings`), `Protection` (`protection`), `DetectionSettings` (`detection_settings`, opens Protection), `ProtectionSensor(sensor)` (`protection_sensor?sensor=`), `AllDetections` (`all_detections`), `SignaturePacks` (`signature_packs`) |
| Settings: Alerts | `Notifications` (`notifications`), `AlertCustomization` (`alert_customization`), `Automation` (`automation`), `SurfaceSettings` (`surface_settings`), `Places` (`places`), `KnownCameras` (`known_cameras`) |
| Settings: Privacy and security | `Security` (`security`), `NukeSettings` (`nuke_settings`), `Privacy` (`privacy`), `DeviceIntegrity` (`device_integrity`) |
| Settings: Devices and AI | `FlipperSettings` (`flipper_settings`), `EspSniffer` (`esp_sniffer`), `ActiveProbes` (`active_probes`), `AiSettings` (`ai_settings`), `BugSweep` (also a hub row) |
| Settings: System | `BackgroundScanning` (`background_scanning`), `ServiceHealth` (`service_health`), `AppUpdates` (`app_updates`, `SELF_UPDATE_ENABLED`), `Developer` (`developer`), `TestMode` (`test_mode`, from Developer) |

`MainViewModel` is scoped to the `Route.Main` back-stack entry (`hiltViewModel(navController.getBackStackEntry<Route.Main>())`): the four tabs and the pushed detail and sensor screens share that one instance. Never `hiltViewModel<MainViewModel>()` in a destination's own entry (it would start a second set of IPC collectors). The detail opens on the **first tap** in every mode; swipes on list rows are shortcuts, never the only path. One app-wide snackbar host (`LocalAppSnackbarHostState`, `ui/components/AppSnackbar.kt`) is provided by the scaffold and survives tab switches.

### Key Dependencies

- AGP 8.13.2, Gradle 8.14.9
- Kotlin 2.3.21, KSP 2.3.16, Compose BOM 2024.12.01 (Material 3 1.3), navigation-compose 2.8 with typed routes, Hilt 2.58 (2.59.1+ needs AGP 9), Room 2.7.2 (KSP)
- No Material 2: only `material3` plus `material-icons-extended` (`androidx.compose.material.icons.*` is the only `androidx.compose.material.` import allowed)
- SQLCipher 4.12.0 for encrypted DB
- MediaPipe tasks-genai 0.10.24 + LiteRT 1.0.1 for on-device LLM; ML Kit GenAI Prompt 1.0.0-alpha1 for Gemini Nano
- LiteRT-LM 0.19.1 (`.litertlm` models) through the Java module `:litertlm-bridge`. 0.19.1 is the oldest release that loads the Gemma 4 files and the newest that builds: its kotlin-stdlib 2.4.0 needs the Kotlin 2.3 compiler, and 0.20+ has Java 25 class files, which need a newer AGP. The bridge stays Java and a separate module so the library's Kotlin metadata never has to be readable by the project's compiler: keep `com.google.ai.edge.litertlm` out of Kotlin sources and off `:app`'s compile classpath. The Gemma 4 download URLs are pinned to a Hugging Face revision; re-pin them when the runtime changes. The build needs JDK 21
- OSMDroid 6.1.18 for maps (no API key needed)
- USB Serial (usb-serial-for-android) 3.7.0 for Flipper Zero and ESP32 sniffer boards
- NDK 27.2.12479018 + CMake 3.22.1 (pinned in `app/build.gradle.kts`, installed in CI) for the aircraft receiver's RTL-SDR driver: libusb 1.0.29 and librtlsdr 2.0.3 built from the unmodified sources in `app/src/main/cpp/third_party/` (see its README) into `libflockyou_rtlsdr.so`. With `-POEM_FEATURE_ADSB_ENABLED=false` the library is left out of the OEM APK. Never add prebuilt `.so` files
- DataStore Preferences 1.1.7, OkHttp 4.12.0, WorkManager 2.9.0
- Baseline Profile: `androidx.baselineprofile` Gradle plugin 1.3.3 (consumer in `:app`, producer `:baselineprofile`), `androidx.profileinstaller` 1.4.1, Macrobenchmark `benchmark-macro-junit4` 1.3.3 + UiAutomator 2.3.0 in `:baselineprofile` only
- Fonts: bundled IBM Plex Sans (all UI text) and IBM Plex Mono (data styles: identifiers, measurements) as static TTFs in `res/font` (weights 400/500/600/700), SIL OFL 1.1 (`assets/licenses/IBM-Plex-OFL.txt`, `IBM-Plex-NOTICE.txt`, shown in Settings, "Open source licenses" dialog, `OpenSourceLicensesDialog.kt`). Exposed as `FlockFonts.Sans` / `FlockFonts.Mono` in `ui/theme/Fonts.kt` and used by `Type.kt`. No downloadable fonts, no runtime font requests

## File Map (files >300 lines)

All paths relative to `app/src/main/java/com/flockyou/`.

### Detection Handlers & Framework

| File | Lines | Description |
|------|------:|-------------|
| `detection/handler/BleDetectionHandler.kt` | 657 | Bluetooth LE detection entry point (check order in `handleDetection`), thresholds; spam, tracker/following analysis and signature checks are in `BleSpamDetection.kt`, `BleTrackerAnalysis.kt`, `BleSignatureChecks.kt`
| `detection/handler/BleTrackerFrames.kt` | 279 | Pure decoders: Apple Find My (owner state, device class, battery), unwanted-tracking 0xFCB2, Find My Device network 0xFEAA, iBeacon / Eddystone |
| `detection/handler/BleFrameChecks.kt` | 154 | Standard tracker frames and beacon frames as detections |
| `detection/handler/BleTrackerMotion.kt` | 81 | Tracker motion evidence from the significant-motion sensor (phone moved / stationary, stays close across motion) |
| `detection/handler/WifiDetectionHandler.kt` | 628 | WiFi signature matching in one scan: SSID patterns, MAC prefixes, `VehicleWifiRules`, learned watch list. Behaviour (evil twin, disconnects, following, van, hidden camera) is in `service/RogueWifi*.kt` |
| `detection/handler/CellularDetectionHandler.kt` | 378 | Cellular anomaly -> `Detection`: master switch, pattern toggles, severity gate, report rate limit (`CellularDetectionPolicy.kt`). Scoring is in `service/CellularScoring.kt` |
| `detection/handler/SatelliteDetectionHandler.kt` | 452 | Satellite anomaly -> `Detection`: toggles, level, score, device type, `EnrichedDetectorData.Satellite` |
| `detection/handler/RegistryHandlerAdapters.kt` | 411 | `DetectionRegistry` adapters per protocol; `analyze()` returns null for satellite, ultrasonic, GNSS and RF (their detection runs in the monitors) |
| `detection/handler/DetectionHandler.kt` | 801 | Base detection handler interface and shared types (DetectionContext, DetectionResult, DeviceTypeProfile). `BaseDetectionHandler.generatePrompt` is a generic default with no production caller; the `Gnss`, `Audio`, `RfSpectrum` and `Satellite` contexts are not constructed anywhere |
| `detection/gnss/` | ~2,500 | Pure GNSS checks (one object per file): `GnssCn0Flatness`, `GnssSpoofingScorer`, `GnssAgcTracker`, `GnssSignalLossClassifier`, `GnssReportGate`, `GnssPositionJumpDetector`, `GnssGeometry` (computed DOP, constellation dropout), `GnssClockAnalyzer`, `GnssConstellationMatcher`, `GnssPositionCrossCheck`, `GnssRawConsistency`, `GnssDualBandCheck`, `GnssBaroAltitudeCheck`, `GnssSignalTimeline` |
| `ai/correlation/BroadbandJammingRule.kt` | 239 | `BROADBAND_JAMMING` correlation: jamming in two bands (sub-GHz, WiFi, GNSS), or one plus supporting evidence, within 5 min |
| `detection/ThreatScoring.kt` | 618 | Threat score calculation: confidence adjustments, base likelihoods, severity levels, `reconcile` (impact factors are in `ImpactFactors.kt`)
| `detection/ImpactFactors.kt` | 136 | The one impact-factor table, one entry per `DeviceType` (enforced by `ImpactFactorsTest`) |
| `detection/DetectionRegistry.kt` | 397 | Registry that maps protocols and device types to their detection handlers |
| `detection/handler/LearnedSignatureHandler.kt` | 607 | Devices the user learned ("Learn this device" in the detail menu, `ui/screens/MainViewModelLearn.kt`; removed one by one in Developer). A match needs the exact address or two agreeing factors: a service UUID or a MAC prefix alone never matches. Refused in ephemeral mode; not cut by category switches (`DetectionSettingsGate`); cleared by quick wipe and the screen-lock purge |
| `service/StoppedDetectorState.kt` | 45 | Clears the live reading of a detector that was switched off while scanning goes on (findings stay) |
| `service/DetectorRestartPolicy.kt` | 120 | When the watchdog restarts a detector; `WifiRestartPolicy` skips a WiFi restart that cannot help (doze, WiFi off, no permission, monitor mode) |
| `ai/AnalysisFeedbackTracker.kt` | 128 | "Feedback Learning": from 5 verdicts per device type the stored verdicts move the confidence shown with an analysis. Display only: never level, score, false-positive estimate or alerts; no store of its own |
| `detection/handler/BleSignatureChecks.kt` | 481 | BLE signature checks (extension functions on `BleDetectionHandler`): Axon spike evidence (CONFIRMED / UNCONFIRMED), Raven |
| `detection/handler/BleTrackerAnalysis.kt` | 553 | Tracker classification, possession signal and following analysis |
| `detection/handler/BleSpamDetection.kt` | 531 | BLE spam detection (Apple proximity / Fast Pair floods) |
| `detection/config/DetectionConfig.kt` | 917 | Unified detection configuration: per-protocol configs, device overrides, import/export |
| `detection/config/DetectionConstants.kt` | 674 | Centralized threshold and timing constants for all 7 detection protocols |
| `detection/config/ThresholdMapping.kt` | 304 | Maps user threshold sliders to detector thresholds (defaults = built-in constants) |
| `detection/config/ProtocolConfigGson.kt` | 101 | Gson adapters for per-protocol config import/export |
| `detection/handler/BleSpamAttribution.kt` | 159 | BLE spam: which adverts count (excludes bonded / steady long-lived accessories), source attribution, median RSSI |
| `detection/handler/BleTrackerRows.kt` | ~185 | When a tracker sighting gets a row (passer-by hold, rotation hand-over hold), held-at-low rule, "sat with the phone, then travelled" line, Apple class 0 frame wording |
| `detection/framework/TrackerDeviceKey.kt` | ~50 | `Detection.deviceKey` of a tracker ("ble-tracker:<first address>", from the ledger link): one row per rotating device, "this is mine" by key while the link holds |
| `detection/handler/BleBeaconSightings.kt` | ~170 | Proximity beacons: stored once they recur (2 min or a second sighting), one row per beacon identity and place; vehicle phone-key labels |
| `service/BleScannerAccess.kt` | ~60 | Fetches the BLE scanner from the adapter at every scan start (a scanner cached while Bluetooth was off stays null) and says why none is available |
| `ai/correlation/CorrelationTiming.kt` | ~40 | Presence-overlap time spans for cross-domain correlation; recency uses `lastSeenTimestamp`, not first-seen |
| `detection/handler/BleFlockSignatures.kt` | 103 | Flock Safety camera hardware by BLE: XUNTONG 0x09C8 manufacturer data, Flock accessory GATT service, Penguin battery names (sourced from the flock-you firmware-derived set) |
| `scanner/monitor/WifiMonitorAutoPolicy.kt` | ~170 | When monitor-mode capture may take the WiFi chip: after 30 s without a WiFi connection, until the user turns WiFi on; not re-entered while WiFi stays on. Pure logic |
| `service/WifiMonitorAutoMode.kt` | ~220 | Android half of the above: WiFi connectivity and switch watcher, `STOP wifi=on` exit, ongoing notification with "Use WiFi" |
| `scanner/monitor/FlockStationDetector.kt` | ~100 | Flock cameras as WiFi stations in monitor-mode batches: registered, firmware-default and community address prefixes; reports a count, never an address |
| `detection/gnss/GnssConstellationMatcher.kt` | 144 | Expected vs observed GNSS constellations; not scored when too few satellites are tracked |
| `detection/profile/HackingToolProfiles.kt` | 264 | Device type profiles for hacking tools (split from `DeviceTypeProfile.kt`) |
| `detection/DetectionDeduplicator.kt` | 602 | Multi-level deduplication: MAC match, UUID similarity, composite key, location proximity, SSID fuzzy |
| `detection/profile/DeviceTypeProfile.kt` | 618 | Device type profile model and registry for rule-based analysis and LLM context; profile groups are in `HackingToolProfiles.kt`, `InfrastructureAndConsumerProfiles.kt`, `NetworkAndCommercialProfiles.kt`
| `detection/framework/TrackerDatabase.kt` | 749 | Tracker sighting history, following detection, location correlation |
| `detection/framework/TrackerSignature.kt` | 481 | Tracker fingerprinting: stable IDs from randomized MACs, advertising payload hashing |
| `detection/framework/BleAddressTracker.kt` | 770 | BLE address rotation tracking, locally administered bit detection |
| `detection/framework/TrackerFollowingLedger.kt` | 465 | Per-device sighting history of consumer trackers; the one source of "N distinct locations"; `restore` replays the stored `tracker_sightings` at scan start |
| `detection/framework/TrackerHistoryWipeSignal.kt` | 56 | Package-local broadcast "tracker history wiped" so both processes (BLE ledger, Flipper adapter) clear their copies |
| `detection/framework/UnwantedTrackingDetector.kt` | 688 | Unwanted-tracking alert detection: trackers advertising as separated from their owner |
| `detection/framework/CrossDomainCorrelator.kt` | 664 | Correlates detections across BLE, WiFi, RF and ultrasonic |
| `detection/framework/BeaconParser.kt` | 577 | Parses raw BLE advertisements into beacon formats |

### Detection Patterns & Data Model

| File | Lines | Description |
|------|------:|-------------|
| `data/model/DetectionPatterns.kt` | 1,222 | Core pattern database object: regex cache, lookups, `DeviceTypeInfo` dispatch; its data tables are in `DetectionPatternsIdentityTables.kt` (tracker specs, Raven UUIDs, MAC prefixes), `DetectionPatternsRfProfiles.kt`, `DetectionPatternsEquipmentProfiles.kt`, `DetectionPatternsVendorOuis.kt`
| `data/model/SsidPatterns.kt` | 663 | WiFi SSID regex patterns: Flock Safety, police tech, forensics, smart home, traffic, pineapple |
| `data/model/BleNamePatterns.kt` | 631 | BLE name regex patterns: body cameras, vehicle systems, trackers, Flipper, Hak5, SDR, RFID tools |
| `data/model/DeviceTypeInfoEntries.kt` | 1,326 | Per-device-type descriptions, capabilities, privacy concerns, recommendations, source URLs |
| `data/DetectionSettings.kt` | 1,241 | User-facing detection settings: per-protocol pattern enums, threshold configs, DataStore persistence |
| `data/QuietTrackerPolicy.kt` | 227 | "Quiet trackers" rule: which tracker rows and pattern cards are quieted (see Key Constraints) |
| `data/NukeSettings.kt` | 745 | Nuke trigger settings (USB, failed auth, dead man's switch, network isolation, SIM removal, rapid reboot, geofence, duress PIN) |
| `data/repository/Database.kt` | 1,270 | Room database with SQLCipher encryption, DAOs, migrations (schema version 19) |
| `data/repository/DetectorReadings.kt` | ~215 | Stored detector readings (`detector_readings`, schema 19): entity, DAO, `DetectorReadingsStore`, JSON codec, migration. One row per detection, no coordinates; written by the service (`service/DetectorReadingsHooks.kt`; nothing in ephemeral mode, at most once a minute for a re-sighting), read by the detail screen and the analysis worker; deleted with its detection. Readings written with another class layout (fingerprint) are ignored, not half-read |
| `data/repository/TrackerSighting.kt` | 234 | Stored BLE tracker sightings (`tracker_sightings`, schema 15): entity, DAO, `MIGRATION_14_15`, repository, writer. At most 24 h and 60,000 rows; replayed into `TrackerFollowingLedger` at scan start so following survives a process restart; written by `service/BleTrackerPersistence.kt` |
| `data/repository/WifiPlaceSighting.kt` | 151 | Stored WiFi place sightings (`wifi_place_sightings`, schema 16): one row per access point and place (the user's position), at most 30,000 rows and 30 days; read by `service/WifiPlaceMemory.kt` for following and van mobility |
| `data/repository/DroneFlight.kt` | 170 | Recorded drone flights (`drone_flights`, schema 12): entity, DAO and `DroneFlightRepository`; the service writes, the Drones map reads. Drone positions only, never the phone's; deleted with the detection history (`DetectionRepository.deleteAllDetections` / `deleteOldDetections`) |
| `data/repository/CellSighting.kt` | ~200 | Stored cell sightings (`cell_sightings`, schema 13): entity, `CellSightingDao`, `CellSightingRepository` (500 rows per cell, 20,000 overall, trimmed on write; nothing in ephemeral mode) and `CellSightingWriter` (orders the service's writes against a clear). The user's position per serving cell, never a tower position; not exported; deleted with the detection history (`DetectionRepository.deleteAllDetections` / `deleteOldDetections`) and with the cellular history |
| `ui/screens/cellhistory/CellHistoryViewModel.kt`, `CellTowerDetailViewModel.kt` | - | Cell history for the timeline and tower detail, built from the cell events and seen towers the scanning service holds (`ScanningServiceConnection`; restored by the service from `cellular_events` / `seen_cell_towers`). The tower detail's Sightings tab also reads `cell_sightings` directly through `CellSightingRepository` (`sightingsOf` merges them with the tower's located events); not in ephemeral mode |

### AI & Analysis

| File | Lines | Description |
|------|------:|-------------|
| `ai/DetectionAnalyzer.kt` | 1,288 | Progressive analysis orchestrator: cache, rule-based, LLM fallback chain, enriched data integration (model list and download types in `DetectionAnalyzerModels.kt`, 736 lines)
| `ai/PatternAnalyzer.kt` | 1,151 | Cross-detection pattern recognition: coordinated surveillance, following, timing, geographic clustering |
| `ai/AnalysisHelpers.kt` | 745 | Contextual insight gathering, threat summary generation, detection history analysis |
| `ai/PromptTemplates.kt` | 1,051 | Single-detection LLM prompts, data classes (ContextualInsights, FalsePositiveAnalysisResult, etc.) |
| `ai/EnrichedPromptTemplates.kt` | 771 | Enriched prompts for detector-specific data (cellular analysis, GNSS analysis, beacon analysis) |
| `ai/DescriptionGenerator.kt` | 961 | Rule-based (non-LLM) enterprise-grade detection descriptions: WHAT, WHY, CONFIDENCE, ACTION, CONTEXT |
| `ai/BatchPromptTemplates.kt` | 517 | Multi-detection prompts: pattern recognition, batch analysis |
| `ai/PeriodSummary.kt` + `SurveillanceSummarizer.kt` | ~230 + 20 | Summary of the last 24 hours, 7 or 30 days: every figure is counted from the stored rows (`PeriodSummaryBuilder`, pure); the optional overview by the local model gets counts and type names only, and is dropped when it holds a number that is not among them (`SummaryOverview`) |
| `ai/UserExplanation.kt` | ~80 | "Explain this" text at three levels: the app's own text, and what of a model's reply is used (never its title, never instructions) |
| `ai/LlmOutputParser.kt` | 920 | LLM response parsing: structured extraction, JSON fallback, confidence calibration |
| `ai/GeminiNanoClient.kt` | 1,054 | Gemini Nano integration: ML Kit AICore, session management, response streaming |
| `ai/LlmEngineManager.kt` | 1,015 | Engine selection and fallback: AUTO mode, capability detection, engine lifecycle |
| `ai/MediaPipeLlmClient.kt` | ~770 | Local-model client (engine `LlmEngine.MEDIAPIPE`): crash tracking, GPU fallback, timeouts. The runtime is chosen by file extension |
| `ai/LocalLlmRuntime.kt` | ~140 | The two runtimes behind that client: MediaPipe (`.task`/`.bin`) and LiteRT-LM (`.litertlm`, via `LiteRtLmBridge`) |
| `ai/FalsePositiveAnalyzer.kt` | 1,256 | Multi-layer FP detection: safe areas, time-of-day, LLM-enhanced compact prompts |
| `ai/correlation/CrossDomainAnalyzer.kt` | 1,062 | Cross-protocol correlation: IMSI combo, following, coordinated surveillance, tracker network, broadband jamming (`BroadbandJammingRule.kt`) |

### Service & Scanning

| File | Lines | Description |
|------|------:|-------------|
| `service/ScanningService.kt` | 1,432 | Foreground service lifecycle, IPC message handler, start/stop of scanning (`@Synchronized` members stay here)
| `service/ScanningServiceScanLoop.kt` | 186 | Scan loop coroutine: BLE burst timing, per-cycle cleanup |
| `service/ScanningServiceFeatureHooks.kt` | 96 | Detector creation/teardown and per-feature lifecycle hooks |
| `service/ScanningServiceScanResults.kt` | 457 | BLE and WiFi scan-result processing, seen-device tracking, learned-signature checks |
| `service/ScanningServiceHealth.kt` | 465 | Watchdog, detector health, periodic jobs |
| `service/OemScanSupervisor.kt` | ~95 | OEM build, main process: binding (no auto-create) that watches the `:scanning` process and requests a restart when it dies |
| `service/RestartAttemptBudget.kt` | ~30 | Restart attempts of the service watchdog: 10 per 30-minute window counted from the first attempt, so it always refills |
| `service/ScanningServicePlatform.kt` | 350 | Wake lock, foreground notification and service type, wipe handling, battery state |
| `service/ScanningServiceConnection.kt` | 1,459 | Client-side connection used by the UI process: binding, messaging, cross-process state sync |
| `service/WifiScanController.kt` | 662 | WiFi scan request pacing (throttle budget, idle pause, monitor-mode hold-back); pure logic |
| `service/ScanningServiceIpc.kt` | 438 | IPC protocol object: message and key constants shared by service and client
| `service/ScanningServiceBroadcaster.kt` | 910 | IPC broadcast helpers: message serialization, client notification, dead client cleanup |
| `service/SubsystemManager.kt` | 1,276 | Subsystem start/stop for all 7 detection protocols (cellular, satellite, GNSS, RF, ultrasonic, etc.) |
| `service/DetectionProcessor.kt` | 1,104 | Detection result handling: database storage, privacy filtering, alerts, automation broadcasts |
| `service/ScanningServiceState.kt` | 308 | Shared state flows for cross-process communication (process-local, synced via IPC) |
| `service/ScanningServiceModels.kt` | 301 | Data classes: ScanConfig, SeenDevice, ScanStatus (extracted for testability). `SeenDevice` carries nullable raw fields for advanced Nearby: `txPowerLevel`, `isConnectable`, `addressType` (`bleAddressTypeOf`), `frequencyMhz`, `capabilities`, `channelWidth` (missing in old JSON = null) |
| `service/ServiceFlags.kt` | ~100 | `ServiceFlags` (mic foreground refused, database available, high-activity devices, `shannonDiagStatus`) + `ServiceFlagsCodec`; sent service -> UI as `ScanningServiceIpc.MSG_SERVICE_FLAGS` (138), read by Home via `ScanningServiceConnection.serviceFlags` |
| `service/LocationFanout.kt` | ~95 | Hands each location fix from `onLocationUpdated()` to the running monitors; a monitor registers on start (last fix replayed) and unregisters on stop. Replay after any `clearHistory()` that drops a monitor's location |
| `service/SensorIpcPushes.kt` | ~30 | One `IpcPushCoalescer` per sensor message: the five collectors of one cell-info poll give one send now and one at the end of the window, not five |
| `service/CoarseFixPolicy.kt` | ~70 | Which fixes `LocationUpdatesController` passes on: a cell-tower fix (accuracy over 100 m) whose error circle contains the precise fix already held is dropped. `DistinctPlaces` (trackers) and `RogueWifiMonitor` (following sightings) apply the same limit to a coarse fix that does get through |
| `service/CellularMonitor.kt` | 1,392 | Cell tower monitoring core, constants, `AnomalyType`; analysis, wording, persistence, snapshots, polling and per-SIM watchers are in `CellularMonitor*.kt`
| `service/CellularScoring.kt` | 372 | Pure cellular scoring: generation, 2G downgrade, comparable signal delta (same signal family), PLMN change, LAC/TAC anomaly, IMSI score, corroboration floor (3+ independent weak indicators on one cell: MEDIUM, 4+: HIGH) |
| `service/CellularEvidence.kt` | 219 | Pure per-serving-cell facts (`CellFact`: new cell here, proximity, place mismatch, foreign area code, no neighbours, ...) kept 30 min, each counted once |
| `service/CellularMonitorEvidence.kt` | 94 | Glue: evidence key per serving cell, pattern-toggle check for each contributing indicator |
| `service/CellularMonitorPolling.kt` | 76 | `requestCellInfoUpdate` poll per watched SIM (Android 10+, default every 3 s, the user's cellular scan interval) |
| `service/CellularMonitorSubscriptions.kt` | 424 | One `SimTrack` per active subscription (own history, generation chain, rules, rate limits); trust table, towers and timeline shared |
| `service/CellularNeighbourhoodWatch.kt` | 638 | Pure place rules on a ~200 m grid (serving cell never seen there, PCI+ARFCN reused by another cell ID, only 2G where 4G/5G was listed), `TimingAdvanceHistory`, `NeighbourhoodScoring`; glue in `CellularMonitorNeighbourhood.kt` (152) |
| `service/CellularTwoGGuidance.kt` | 63 | Advice about the system "Allow 2G" switch, attached to 2G-downgrade reports |
| `service/CellularMonitorCellInfo.kt` | ~330 | `ServingRadio` (PCI/PSC, ARFCN + kind, bands, bandwidth, RSRP/RSRQ/SINR, TA, SIM slot), event context (`withServingCellContext`), generation / LAC-TAC transition events, per-cell sighting history (`CellSighting`, `recordSightingIfDue`, `persistCellSighting` writes through `CellularMonitor.sightingWriter`; nothing written in ephemeral mode) |
| `service/CellSightingPolicy.kt` | ~65 | When a sighting is recorded: new cell, same cell after 15 min, or moved 200 m; pure, unit tested |
| `service/IpcPayloadLimits.kt` | ~60 | Caps of the IPC JSON lists (item count, payload size) used by the broadcaster |
| `service/CellularNeighbourWatch.kt` | 324 | Pure rules: neighbour-list collapse and LTE timing advance near zero, plus `RadioWatchScoring` (weak signals, capped at MEDIUM alone) |
| `service/CellularMonitorRadioWatch.kt` | 283 | CellInfo inputs (neighbour count, timing advance, info age), service-state reset and glue between `CellularMonitor` and the rules |
| `service/RogueWifiHiddenCamera.kt` | ~280 | Rating of hidden-camera WiFi matches: maker-only, generic setup-mode, consumer-brand, typed (no digit) and two-band names LOW, other camera names MEDIUM, never HIGH |
| `service/WifiDeviceReports.kt` | ~65 | Cooldown per device (bands and mesh nodes are one), passed only by a higher rating |
| `service/telephony/ListenerSignatureCheck.kt` | ~45 | Reflection check that `OemSecurityCallback` implements the platform's hidden listener interfaces; a mismatch is logged and shown in the status |
| `service/telephony/OemTelephonyMonitor.kt` | 789 | Cellular features that need system/OEM privileges: modem security events (null/weak cipher, identifier disclosure) and related monitors |
| `service/UltrasonicDetector.kt` | 1,236 | Ultrasonic detector core: AudioRecord loop, state, `applyThresholds`, anomaly -> `Detection` (beacon logic, wording and per-scan processing in `UltrasonicDetector*.kt`)
| `service/UltrasonicCapture.kt` | 149 | Audio source (UNPROCESSED when supported, then VOICE_RECOGNITION, MIC) and rate (48 kHz, 44.1 kHz fallback); capture health OK / CLIPPING / SILENT / FAILED |
| `service/UltrasonicFrameAnalysis.kt` | 532 | Frame-by-frame tracking within one scan: tones, bursts and gaps, modulation (alternating tones, swept, multi-tone, wideband) |
| `service/UltrasonicFingerprint.kt` | 278 | Shape of a coded signal (tone set, symbol duration, repeating sequence) used as the emitter identity; not a decoder |
| `service/UltrasonicJammerLogic.kt` | 271 | Microphone-jammer signature (rise above 22 kHz against 18-21 kHz; 48 kHz capture only) |
| `service/UltrasonicMicResponse.kt` | 87 | Learnt per-bucket noise floor of this device's microphone |
| `service/UltrasonicSpectrum.kt` | 202 | Hann-windowed spectrum of the ultrasonic band: dBFS peaks per 100 Hz bucket, median noise floor |
| `service/ServiceSettingsCollectors.kt` | 326 | Settings collectors of the scanning service; applies detection settings and threshold sliders to detectors |
| `service/nuke/NukeTriggerMonitor.kt` | 184 | Runtime relay of connectivity / USB-state events (not delivered to manifest receivers) to the nuke trigger receivers |
| `service/RogueWifiMonitor.kt` | 1,447 | Rogue AP detection core, anomaly types, `applyThresholds`; evil twin and per-network/following analysis are in `RogueWifiEvilTwinDetection.kt` (697), `RogueWifiNetworkAnalysis.kt` (509)
| `service/RogueWifiAnomalyPipeline.kt` | 278 | Every WiFi anomaly: pattern gate, broadcast, insert / escalate / re-sight the stored row, correlation, alert (HIGH and above) |
| `service/RogueWifiDisconnects.kt` | 411 | `WifiDisconnectRules` (repeated drops of the phone's own link) and `WifiReconnectRules` (rejoin of the same name on other hardware or weaker security); never called deauth without frames |
| `service/WifiInformationElements.kt` | 327 | Information-element parsing (HT, VHT, HE, vendor, WPS; Android 11+): camera self-description, hardware comparison for evil twin and reconnect |
| `service/WifiPlaceMemory.kt` | 307 | Places per BSSID for following and van mobility; persisted through `WifiPlacePersistence.kt` (153) |
| `service/RfSignalAnalyzer.kt` | 1,202 | RF inferences from WiFi scan results (it measures no spectrum): jammer (networks vanish, `RfJammerEvidence.kt`), drone and camera-maker SSIDs/OUIs, interference, hidden networks; mapping in `RfAnomalyDetections.kt`
| `service/FlipperIngest.kt` | 277 | Scanning-service side of Flipper detections (`MSG_INGEST_FLIPPER_DETECTION`): service location, settings gate, `handleDetection`, sub-GHz identity recurrence, RF broadcast. The link runs in the main process (`FlipperLinkService`, bound by `FlipperLinkBinding.kt` while scanning) |
| `service/FlipperIngestExchange.kt` | 82 | Idempotent ingest: request id + deadline, "accepted" ack, at-most-once ledger in the service |
| `service/RfAnomalyRows.kt` | 48 | One row per WiFi-inferred jamming episode; the confirmation raises the suspected row |
| `service/SubGhzIdentityRecurrence.kt` | 291 | Decoded sub-GHz device identities in memory: FOLLOWING (3+ places, capped at MEDIUM) and AMBIENT (one place, lowered to INFO) |
| `service/BleTrackerPersistence.kt` | 249 | Writes and restores `tracker_sightings`; nothing in ephemeral mode or replay; pruned to the retention period when it is under 24 h; cleared with history, on `TrackerHistoryWipeSignal` and when Consumer trackers is switched off |
| `service/BleExtendedScan.kt` | 43 | Non-legacy BLE scan (`setLegacy(false)`, all PHYs) when the adapter supports extended advertising or coded PHY |
| `service/SatelliteForcedEvidence.kt` | 160 | Inputs of the forced-to-satellite correlation from the detection store and cellular trust records |
| `service/DetectionSettingsGate.kt` | 302 | Pattern toggle per `DeviceType` / method / anomaly type for every protocol |
| `service/WifiMonitorSubsystem.kt` | 382 | WiFi monitor-mode capture in the scanning service (OEM images with the sniffer daemon) |
| `service/EspSnifferSubsystem.kt` | 328 | ESP32 USB sniffer boards in the scanning service |
| `scanner/esp/flash/` | ~900 | Writes the bundled sniffer firmware to a board over USB: `EspRomProtocol.kt` / `EspRomLoader.kt` (the ROM bootloader protocol esptool speaks, no stub), `EspRomFlasher.kt` (erase, write, MD5 verify), `EspFirmwareBundle.kt` (`assets/esp_firmware/manifest.json`, built by `scripts/build-esp-firmware-bundle.sh`, never committed or downloaded), `EspResetSequence.kt`, `EspFirmwareFlasher.kt` (UI-process singleton; pauses the scanning service via `EspSnifferSettingsRepository.setFlashPause`). Protocol numbers come from esptool 5.4.0 and are cited; requests are tested against recorded esptool traffic (`tools/esp_flash_vectors/`) |

### Monitoring

| File | Lines | Description |
|------|------:|-------------|
| `monitoring/SatelliteMonitor.kt` | 821 | NTN/satellite monitoring core: platform reads, the one evaluation loop over all SIMs, SatelliteManager listener, publishing; evaluation in `SatelliteTracker.kt`, per-SIM snapshots in `SatelliteMonitorConnection.kt` |
| `monitoring/SatelliteTracker.kt` | 336 | Pure per-subscription evaluation: connection state, terrestrial baselines, history, connection anomalies, forced-to-satellite re-checks; device-level signals go with the primary SIM |
| `monitoring/SatelliteDetermination.kt` | 554 | Pure: terrestrial baseline, connection state machine (UNCHANGED / CONNECTED / UPDATED / DISCONNECTED with evidence), `SatelliteAnomalyRules` |
| `monitoring/SatelliteTransportWatcher.kt` | 164 | Passive `TRANSPORT_SATELLITE` network callback (API 35+, `ACCESS_NETWORK_STATE` only) |
| `monitoring/SatelliteExpectation.kt`, `ForcedSatelliteCorrelation.kt` | 52 / 139 | Pure: "the user has satellite service" and whether this link is it; forced-to-satellite correlation |
| `monitoring/GnssSatelliteMonitor.kt` | 1,222 | GNSS monitoring core, constants, `applyThresholds`, anomaly -> `Detection`; analysis, attack patterns, conversion, raw measurements and cross-checks are in `GnssSatelliteMonitor*.kt`, the pure checks in `detection/gnss/` |
| `monitoring/GnssSatelliteMonitorCrossChecks.kt` | 494 | Feeds the network-position, raw-measurement, dual-band and barometer checks |
| `service/GnssEpisodeRowPolicy.kt` | 54 | One stored row per GNSS interference episode; a stronger report raises it, never lowers |
| `monitoring/GnssAuxSources.kt`, `GnssMotionSensor.kt` | 169 / 77 | Passive network fixes (`PASSIVE_PROVIDER`, network-provider fixes only) and barometer; accelerometer for stillness |
| `monitoring/ScannerThreadingMonitor.kt` | 116 | Heap, native heap, threads and IPC clients of the scanning process, sampled for Service health; no per-scanner figures (nothing measured them) |

### UI Navigation and App Shell

UI line counts (this table and the three below) are `wc -l` counts taken in Phase 6 of the UI rework. Every file under `ui/` is listed; small helpers share a row.

| File | Lines | Description |
|------|------:|-------------|
| `ui/navigation/Route.kt` | 404 | Sealed `@Serializable` `Route` set, `legacyName` of every route, `Route.isEnabled()` (OEM flags), `isTabDestination`, `ProtectionSensors`, id / cell id / sensor validation |
| `ui/navigation/AppNavHost.kt` | 674 | The NavHost: tab graph `Route.Main`, every pushed destination, deep links (`DeepLink.Detection`, `DeepLink.Correlation`), `MainViewModel` scoped to the `Route.Main` entry |
| `ui/navigation/NavTransitions.kt` | 86 | Shared-axis transitions (`DesignTokens.Motion.standard`), honours reduced motion |
| `ui/navigation/MainTabsScaffold.kt` | 210 | App scaffold around the NavHost: bottom bar only on tab destinations (`mainTabFor`), the app snackbar host, `userMessages` relay, bar insets |
| `ui/navigation/FlockBottomBar.kt` | 216 | `FlockBottomBar(selected, onSelect, detectionsBadgeCount)`, `MainTab`, `enabledMainTabs()` (OEM flags remove tabs); bar and items carry `UiTestTags` |
| `ui/EmergencyAlertActivity.kt` | 398 | Full-screen alert activity: over the lock screen, never dismisses the keyguard itself, alarm sound / vibration, Silence, "Open detection" with the detection id |
| `ui/EmergencyAlertScreen.kt` | 427 | Stateless themed alert UI: static severity tile, pinned actions, advanced Technical details with every intent extra |
| `ui/EmergencyAlertContent.kt` | 227 | `buildEmergencyAlertExtras(detection)` / `readEmergencyAlertContent(...)`: the alert's intent extras (pure) |

### UI Screens

All paths below are under `ui/screens/` unless they start with `ui/`.

**Home and Detections**

| File | Lines | Description |
|------|------:|-------------|
| `HomeScreen.kt` | 276 | Home tab: hero, "Needs attention", sensor grid, "More" group (Summary, Flipper, Bug sweep, Route sweep, Drones, Aircraft history), technical details; collects only `homeState` |
| `HomeStatusHero.kt` | 476 | Status hero: headline, severity chips, last pass, system items (scan error, mic, DB, battery, Shannon, high activity), scan control |
| `HomeSensorGrid.kt` | 493 | `homeSensorTiles()` (design order, OEM flags drop tiles, Paused kept) + grid; each tile pushes its sensor route |
| `HomeTechnicalDetails.kt` | 251 | Advanced Home: scan status, every subsystem status + raw fields, recent errors, battery, `ServiceFlags`, raw `HomeUiState` fallback |
| `DetectionsScreen.kt` | 528 | Detections tab: top bar search, Linked patterns button, sort and overflow menus ("All filters", Route sweep), swipe marks with undo snackbar, empty states |
| `DetectionsFilterBar.kt` | 299 | Chip row: needs review, min threat, sensor, time range, FP / baseline hiding, FP threshold (advanced), device types, match all/any |
| `DetectionsList.kt` | 254 | Date-grouped `SwipeableDetectionRow` list (stable keys + contentType, `UiTestTags.DETECTIONS_LIST` and per-row tags), safe rows dimmed |
| `MainScreenHistoryList.kt` | 161 | `TimeGroupHeader` (sticky day header) and `ListOrderPill` ("list order kept" pill) of the Detections list |
| `StableListOrder.kt` | 131 | `reconcileOrder` / `orderIsStale`: the Detections list keeps its order until the user asks to re-sort |
| `FilterBottomSheet.kt` | 286 | "All filters" sheet from the Detections overflow: threat level, device type, protocol, time range, signal strength, FP threshold |
| `MainScreenDialogs.kt` | 159 | `AiAnalysisResultDialog` (result of an AI analysis started from the detail or debug actions) |
| `DetectionStore.kt` + `LifecycleResume.kt` | 40 + 32 | Where UI edits of a detection go (Room, or the service's memory in ephemeral mode); a resume counter used as a `remember` key for system state |

**Detection detail**

| File | Lines | Description |
|------|------:|-------------|
| `DetectionDetailRoute.kt` | 436 | Detail host: per-id state, loading / not found, note + delete dialogs, share / export / navigate intents, AI result attribution |
| `DetectionDetailScreen.kt` | 616 | Stateless full-screen detail: section order, overflow menu, "Location, timeline and raw data", Technical details |
| `DetectionDetailHeader.kt` | 448 | Hero: plain title, badge + severity word, last seen, meaning; advanced adds score, type, identifier, detector explanation and first/last/seen chips |
| `DetectionDetailBottomBar.kt` | 198 | Sticky "It's fine" / "Concerning" bar showing the user's verdict (stored as false positive / confirmed threat) |
| `PlainExplanation.kt` | 379 | Pure builder of the plain content: key facts, certainty (from the kind of evidence, never from sighting count), reasons for and against, identifying values |
| `DetectionPlainSections.kt` | 261 | The plain cards: key facts, "What to do", "Why we think so", "What your phone picked up" |
| `ai/PlainWords.kt` | 332 | Plain title, meaning and severity word per `DeviceType` / method; exhaustive, so a new `DeviceType` needs both |
| `DetectionFlagReasons.kt` | 312 | "Why it was flagged": reasons with point estimates from the score basis |
| `DetectionEvidence.kt` | 316 | "Evidence" facts per protocol (incl. parsed `rawData` key/values) |
| `DetectionHeuristics.kt` | 26 | Heuristic labels (signal confidence, persistence) drawn by the "Threat score" technical group |
| `DetectionLocationSection.kt` | 261 | Mini map (private tiles) and coordinates |
| `DetectionDeviceInfoSections.kt` | 366 | About / capabilities / privacy concerns / recommendations, Remote ID, UWB, reliability note, Locate, details |
| `DetectionExplanationSection.kt` | ~180 | "Explain this": explanation on request at Simple / More detail / Technical, with a line saying whether AI or the app wrote it; own small ViewModel |
| `DetectionAnalysisSection.kt` | 485 | FP verdict and category, AI analysis text, analysis and tips |
| `DetectionRawTechnicalSection.kt` | 126 | Every raw `Detection` column (nulls shown) + raw hex dump |
| `DetectionShareExport.kt` | 130 | Share text and JSON export of a detection |

**Nearby and Map**

| File | Lines | Description |
|------|------:|-------------|
| `NearbyDevicesScreen.kt` | 572 | Nearby tab: live count line, "Hold list", `CountSegmentedRow` Bluetooth / Wi-Fi / Cell (+ "Zigbee / Thread" with the ESP32 sniffer; an old saved segment key falls back to Bluetooth), first-seen order; quieted trackers behind a `QuietTrackersHiddenRow` |
| `NearbyRows.kt` + `NearbyDeviceRow.kt` | 361 + 344 | Nearby row models (unique stable keys, tags, random-address shortening, hold-list snapshot) and the row (advanced raw fields) |
| `NearbyDevicesCellularTab.kt` | 771 | Nearby "Cell" segment: serving cell, anomalies, seen towers (Material icons, no emoji) |
| `NearbyDevicesDeviceCards.kt` | 35 | Icon tint and plain wording of a seen device's RSSI band |
| `NearbyZigbeeSection.kt` | 347 | Nearby "Zigbee / Thread" segment: device keys "PAN/ADDRESS" from `MainViewModel.hardwareState`, parsed off the main thread, malformed keys kept |
| `MapScreen.kt` | 496 | Map tab: one `MapView` kept alive, clustered detection markers, marker titles follow advanced mode, one bottom sheet; `UiTestTags.MAP_VIEW` |
| `MapChrome.kt` | 446 | Floating chrome: pill bar, legend chip, map controls, summary sheet (stateless) |
| `MapSheets.kt` | 708 | Map bottom sheets: detection (advanced: every field), known camera, filters; marker title and legend helpers |
| `MapClusterSheet.kt` | 186 | Sheet for a tapped group marker: "N detections here", rows most severe first |
| `MapMarkerLayer.kt` | 511 | MapView side of the map: marker layer diffed in place, view fitting, tile source, marker sheet (no accuracy circle: it was estimated from signal strength) |
| `MapMarkerClustering.kt` | 255 | Pure-Kotlin grid clustering of map markers; runs on `Dispatchers.Default` and in unit tests |
| `MapKnownCameraLayer.kt` + `MapLiveDroneLayer.kt` | 436 + 384 | Imported camera dataset layer; live Remote ID drone mode (own view models) |
| `drones/DronesScreen.kt` + `DronesPanels.kt` + `DroneReplayPanel.kt` + `DronesViewModel.kt` | 432 + 514 + 258 + 264 | Drones map (`Route.Drones`), Map design: full-bleed map, floating chrome (`MapRoundButton`, `MapControlsColumn`), bottom sheet (`DronesSheet`) with live drone cards (facts from `DroneInfo`), recorded flights and the flight replay (slider, 10 s skip, 1× to 60×). Phone position from `DronesViewModel.userPosition` (last known fix, not stored). The replay position is its own flow (`replayPositionMs`), read only by the overlay and the transport, so playback does not recompose the screen. Live drones come from `LiveDroneMapViewModel` |

**Sensor screens** (all on the `ui/components/sensor/SensorScreen.kt` template)

| File | Lines | Description |
|------|------:|-------------|
| `CellularSensorScreen.kt` | 300 | Cellular sensor screen (`Route.Cellular`): alert banner, Connected now (opens Cell info), 24 h strip, recent towers (open Tower detail), timeline link, anomalies, explainer |
| `CellularSensorSections.kt` + `CellularSensorTechnical.kt` | 515 + 258 | Cellular cards and pure text helpers; advanced Technical details (serving cell, cell info report, Shannon diag status with payload, export counts, sensor diagnostics) |
| `CellInfoScreen.kt` + `CellInfoSections.kt` + `CellInfoFormat.kt` | 214 + 290 + 506 | Cell info page (`Route.CellInfo`): serving cell(s) per SIM, every neighbour, Shannon modem diag; UI model built off the main thread (missing values read "Unknown") |
| `cellhistory/CellTimelineScreen.kt` | 351 | Tower timeline (`Route.CellTimeline`): search + chips, `ObservationMap` synced with the list (stacked / side by side from 600 dp), paging, private-mode banner, advanced list/map Technical details |
| `cellhistory/CellTimelineFilters.kt` + `CellTimelineList.kt` + `CellTimelineMapPane.kt` | 344 + 459 + 75 | Chip row (date, generation, trust, anomalies, SIM, event type, Clear); day-grouped event rows (advanced: identifier chips + raw fields); map pane |
| `cellhistory/CellTimelineModels.kt` + `CellTimelineTowers.kt` | 183 + 178 | Timeline UI models; recent-tower rows |
| `cellhistory/CellTowerDetailScreen.kt` + `CellTowerDetailSections.kt` | 463 + 565 | Tower detail (`Route.CellTower(cellId)`): trust state, sightings map (user positions only), overview, paged sightings and events |
| `WifiSecurityScreen.kt` | 484 | Wi-Fi sensor screen: tabs Now / Threats / Networks / Events, Paused (device idle) kept; lists prepared off the main thread (`prepareWifiScreenModel`) |
| `WifiSensorSections.kt` + `WifiSensorScanning.kt` + `WifiSensorTechnical.kt` | 292 + 313 + 384 | Hero / anomaly / network cards; the "Scanning" card (idle pause, raw frame capture state); network details and advanced environment, scan statistics, rogue-WiFi export summary |
| `WifiThrottleStatusSection.kt` | 229 | Wi-Fi scan throttle and device-idle state (`WifiIdleNotice`, `SubsystemStatus.Paused` wording) |
| `BluetoothSensorScreen.kt` + `BluetoothSensorSections.kt` + `BluetoothSensorTechnical.kt` | 357 + 406 + 287 | Bluetooth LE sensor screen (`Route.Bluetooth`): hero, 24 h detections, nearby preview ("See all in Nearby"), read-only scan settings per privilege mode; Technical details and BLE diagnostics |
| `SatelliteDetectionScreen.kt` | 326 | Satellite + GNSS sensor screen (`Route.SatelliteDetection`, `Route.Gnss` opens the GNSS tab): tabs Overview, GNSS, Anomalies, Coverage & rules |
| `SatelliteOverviewTab.kt` + `SatelliteDetectionConnectionCards.kt` | 512 + 412 | Satellite link grid, connection history (simple: 24 h, advanced: every event) |
| `SatelliteDetectionAnomaliesTab.kt` + `SatelliteDetectionCoverageRulesTab.kt` + `SatelliteDetectionSupportCards.kt` | 430 + 186 + 133 | Anomalies by category; direct-to-device carriers, Skylo SOS regions and rules; "What this sensor watches" and phone support |
| `GnssSensorTab.kt` + `SatelliteDetectionGnssCards.kt` + `GnssSensorTechnical.kt` | 282 + 195 + 342 | GNSS tab items (hero, constellations, events, anomalies) and shared helpers; raw measurements, per-satellite C/N0, analyses in Technical details |
| `SatelliteSensorTechnical.kt` | 213 | Satellite link Technical details: connection parameters, NR-ARFCN analysis, RTT / orbit (never measured), raw API state, satellite cell info, API support, data-collection matrix, diagnostics |
| `UltrasonicDetectionScreen.kt` | 308 | Ultrasonic sensor screen: banners (mic refused, not scanning), hero, 18-22 kHz band card, 24 h strip, beacons, anomalies, events |
| `UltrasonicSensorSections.kt` + `UltrasonicSensorTechnical.kt` + `UltrasonicFormat.kt` | 443 + 244 + 248 | Banners, hero, band card, event rows, anomaly cards, explainers; beacon cards and advanced Technical details; kHz / dB formatting |
| `RfDetectionScreen.kt` | 308 | RF sensor screen: one list with RF analysis and the Flipper Zero section (`FLIPPER_ZERO_ENABLED`, also `Route.Flipper`); advanced overflow "Export debug info" |
| `RfSensorSections.kt` + `RfFlaggedSignals.kt` + `RfSubGhzActivity.kt` + `RfFlipperConnection.kt` + `RfSensorTechnical.kt` | 377 + 231 + 216 + 167 + 320 | RF analysis lists (`rfAnalysisLists`), risk hero, drone cards; "Flagged signals" rows; sub-GHz band bars; Flipper connection card; noise / congestion / band details, RF diagnostics, debug export share |
| `FlipperSensorTab.kt` + `FlipperSensorTechnical.kt` | 400 + 170 | Flipper items of the RF screen (connection, status, result switches, TPMS); every Flipper state field through `RawFieldsSection` |
| `MainScreenFlipperTab.kt` + `MainScreenFlipperConnection.kt` + `MainScreenFlipperStatus.kt` + `MainScreenFlipperScanControls.kt` | 56 + 651 + 206 + 207 | Flipper empty state; connection, status and result controls. Flock Bridge install help (steps, save the bundled .fap to a file) is in `FlipperFapHelp.kt`; the app does not install over the serial link |
| `MainScreenTabRoutes.kt` | 89 | `FlipperTabRoute` (Flipper state host used by the RF screen), `FilterSheetHost`, `AiAnalysisResultHost` |
| `TpmsSensorsCard.kt` | 356 | TPMS sensor items (summary card and sensor rows) |
| `SensorHistory.kt` | 179 | Pure 24 h hourly bucketing for `SensorHistoryStrip` (called from `MainFeatureFlows.kt` off the main thread) |

**Settings** (hub rows in `settings/SettingsHubSummary.kt`)

| File | Lines | Description |
|------|------:|-------------|
| `settings/SettingsHubScreen.kt` + `SettingsHubSummary.kt` | 402 + 357 | Settings hub (`Route.Settings`): search field, five groups of `SettingsNavRow` with live subtitles (pure `buildSettingsHubState`), ARMED flag, About dialog, footer; advanced Technical details |
| `settings/SettingsSearchIndex.kt` + `SettingsSearchResults.kt` | 302 + 119 | Settings search: every hub row and notable in-page setting with breadcrumb, keywords and route; ranking (`searchSettings`); results / no-match list |
| `settings/ProtectionScreen.kt` + `ProtectionSections.kt` + `ProtectionSummary.kt` | 281 + 522 + 94 | Settings > Protection > Protection level (`Route.Protection`, also legacy `detection_settings`): preset cards (confirmed), Sensors card with switch, `SensitivitySlider`, quiet trackers (Bluetooth LE row), link to the sensor page; advanced Technical details |
| `settings/ProtectionSensorScreen.kt` | 360 | One sensor's page (`Route.ProtectionSensor`): header switch, help, reset (confirmed), "Alerts by device type"; hosts the pattern toggles and every threshold slider |
| `DetectionSettingsComponents.kt` + `DetectionSettingsBleWifi.kt` + `DetectionSettingsWifi.kt` + `DetectionSettingsCellularSatellite.kt` + `DetectionSettingsGnssRfUltrasonic.kt` | 623 + 453 + 387 + 379 + 467 | Per-sensor `*SettingsContent` (pattern lists, threshold sliders, Wi-Fi raw frame capture switch) and their shared pieces / advanced Technical details |
| `QuietTrackersSetting.kt` + `ScanTimingSettingsState.kt` + `CooldownInput.kt` | 47 + 60 + 22 | Quiet trackers block with its own small ViewModel; persisted scan timing state; rule-editor cooldown input limits |
| `AllDetectionsScreen.kt` | 524 | Detection rules (`Route.AllDetections`): built-in patterns, categories, custom rules, "Packs" action (Signature packs); advanced-only Technical details tab |
| `AllDetectionsPatternsTab.kt` + `AllDetectionsRulesTabs.kt` + `AllDetectionsRuleSheets.kt` + `AllDetectionsTechnical.kt` | 559 + 405 + 450 + 369 | Patterns tab; Categories / Custom rules tabs; add / edit sheets; Technical details (pattern counts, Raven UUIDs, stored heuristic rules) |
| `SignaturePacksScreen.kt` | 605 | Signature packs (`Route.SignaturePacks`): import (file picker only), keys, enable / remove (confirmed) |
| `NotificationSettingsScreen.kt` + `NotificationSettingsSections.kt` | 275 + 438 | Notification settings per threat level and protocol, full-screen alerts, quiet hours |
| `AlertCustomizationScreen.kt` | 559 | Alerts by device type and my devices (`Route.AlertCustomization`; also a dialog from the sensor pages) |
| `settings/AutomationSettingsScreen.kt` | 216 | Alerts > Automation: broadcast switches (`AutomationBroadcastSection`), explainer; advanced intent actions and extras |
| `SurfaceSettingsScreen.kt` | 312 | Alerts > Widget, tiles and watch |
| `PlacesScreen.kt` + `PlacesScreenComponents.kt` | 357 + 481 | Alerts > Places: place list, add place dialog, baseline state |
| `KnownCamerasSettingsScreen.kt` | 418 | Alerts > Known cameras: dataset import, info, clear, toggles |
| `SecuritySettingsScreen.kt` + `SecuritySettingsSections.kt` | 647 + 381 | App lock: PIN, biometrics, lock timing; turning off / removing the PIN confirmed; advanced lock and lockout state (secrets as set / not set) |
| `NukeSettingsScreen.kt` + `NukeTriggerSections.kt` + `NukeArmingPolicy.kt` | 561 + 658 + 206 | Emergency wipe: arm card (ARMED / not armed, arm only once a trigger can fire, confirmed; failed unlocks and the duress PIN count only while the app asks for a PIN, `AppLockManager.pinLockActive`), every trigger group editable while disarmed; pure arming rules |
| `DangerZonePicker.kt` | 700 | Danger zone map picker (OSMDroid via `PrivateMapGate`, radius slider saved on release) and the coordinate-entry fallback |
| `PrivacySettingsScreen.kt` + `PrivacySettingsSections.kt` | 448 + 422 | Data and retention: retention, ephemeral mode, location, Tor, privileged cellular options, microphone consent, clear data; every deleting change confirmed |
| `OemCellularSettingsSection.kt` | 292 | Privileged cellular options group (self-contained, reads its own repository) |
| `SettingsScreenSections.kt` | 761 | Shared sections of the settings pages: `NetworkPrivacySection` (Tor), `AutomationBroadcastSection`, `DangerZoneSection` (clear-data actions, confirmed) |
| `DeviceIntegrityScreen.kt` | 546 | Privacy and security > Device integrity: monitoring-app audit, mic/camera in use, USB, 2G; dismiss findings |
| `FlipperSettingsScreen.kt` | 1,075 | Devices and AI > Flipper Zero: connection, install help, which results are kept, WIPS, RF bands |
| `FlipperSetupWizard.kt` + `FlipperOnboardingComponents.kt` | 795 + 310 | Flipper Zero setup wizard and its onboarding components |
| `settings/EspSnifferSettingsScreen.kt` | 533 | Devices and AI > USB sniffer board (`Route.EspSniffer`, `ESP32_SNIFFER_ENABLED`): switch, capture roles, adapters, boards from `MainViewModel.hardwareState` |
| `ActiveProbesScreen.kt` | 955 | Devices and AI > Active probes: authorisation dialog, probe configuration and status |
| `AiSettingsScreen.kt` + `AiSettingsEngineCards.kt` + `AiSettingsModelCards.kt` + `AiSettingsTechnical.kt` | 711 + 328 + 792 + 261 | AI settings: engine selection (Gemini Nano only with AICore), model download / delete (confirmed), analysis configuration; advanced Technical details |
| `settings/BackgroundScanningScreen.kt` | 523 | System > Background scanning: battery optimisation, start on boot, scan interval sliders, seen-device tracking; advanced power / throttle state |
| `ServiceHealthStatusScreen.kt` | 449 | System > Service health: summary, sensors card, threading, memory, battery |
| `ServiceHealthDashboard.kt` + `ServiceHealthDiagnostics.kt` + `ServiceHealthHardware.kt` + `ServiceHealthModel.kt` | 374 + 260 + 344 + 324 | Sensors card with filter chip and expandable rows with the watchdog's detector health; raw Wi-Fi capture and USB sniffer rows; pure screen model |
| `settings/DeveloperSettingsScreen.kt` + `DeveloperSettingsSections.kt` | 468 + 464 | System > Developer (`Route.Developer`): the one Advanced mode switch, Test mode row, debug export / copy, OUI database, stop / force stop (confirmed); advanced build, flags, scan config, detection breakdown, learned signatures |
| `OuiSettingsSection.kt` | 204 | OUI database rows of Developer (manifest 13: counts, last update, errors, interval); names the host a download contacts |
| `TestModeSettingsScreen.kt` + `ScanCaptureSection.kt` | 396 + 518 | Developer > Test mode (`Route.TestMode`): scenarios, simulation settings, "Scan capture & replay" section |
| `OpenSourceLicensesDialog.kt` | 98 | Settings dialog showing bundled licence texts (IBM Plex OFL) from `assets/licenses/` |

**Tools, onboarding, lock**

| File | Lines | Description |
|------|------:|-------------|
| `TrackerLocateScreen.kt` | 775 | Locate a BLE tracker (`Route.TrackerLocate`): RSSI gauge, rotation follower, play sound |
| `BugSweepScreen.kt` + `BugSweepMagnetTab.kt` + `BugSweepIrTab.kt` | 229 + 464 + 370 | Bug sweep (`Route.BugSweep`): magnetometer sweep and IR camera spotter tabs |
| `PeriodSummaryScreen.kt` + `PeriodSummaryViewModel.kt` | ~330 + 110 | Summary of a period (`Route.PeriodSummary`, from Home > More): counted figures, detections to look at first, AI overview on request |
| `RouteSweepScreen.kt` + `RouteSweepTrace.kt` | 485 + 85 | Route sweep report (`Route.RouteSweep`, from the Map and Detections menus); trace drawn from coordinates only, no tiles |
| `EvidenceBundleScreen.kt` | 585 | Evidence bundle export / import (`Route.EvidenceBundle`, from Route sweep) |
| `onboarding/OnboardingScreen.kt` | 555 | Permission onboarding flow: welcome, one step per permission group (system dialog in context, background location last and only after foreground, microphone only with Ultrasonic on), essentials check, "Open settings" after a permanent denial |
| `onboarding/OnboardingStepContent.kt` | 247 | `OnboardingStepLayout`: progress row, scrolling middle, pinned actions (also used by the battery step) |
| `onboarding/OnboardingPermissionCatalog.kt` | 499 | Per-step copy, hue, and the detection methods each permission enables |
| `onboarding/OnboardingTechnicalDetails.kt` | 289 | "What this lets Flock You detect" section; advanced Technical details (permission strings, grant state, rationale, minSdk, plan, privilege mode, raw map) |
| `PermissionWizardLogic.kt` | 188 | Pure onboarding step model: `OnboardingStep`, plan, next / previous step, essentials, permanent-denial heuristic (unit-tested) |
| `OnboardingGateScreens.kt` | 423 | Battery-optimisation step (in the onboarding layout), `PrivilegeModeInfoCard`, Getting Started dialog |
| `LockScreen.kt` | 678 | App lock: PIN verification (duress looks like success), biometrics, device-credential fallback, lockout, REJECT haptic + shake on a wrong PIN |
| `LockScreenLayout.kt` | 223 | `pinDotCount` = max(4, entered), `lockScreenLayout` (two panes in short landscape windows, key sizing), `PinDots`, `NumberPad` |

### UI ViewModels

| File | Lines | Description |
|------|------:|-------------|
| `ui/screens/MainViewModel.kt` | 1,277 | Core ViewModel (scoped to `Route.Main`): service connection, feature-slice flows, detection actions |
| `ui/screens/MainFeatureState.kt` + `MainFeatureFlows.kt` | 415 + 788 | Feature-slice state classes of `MainUiState` and their builders off the main thread; filter / sort / grouping happens here, never in composition |
| `ui/screens/HomeFeatureState.kt` + `HomeFeatureFlows.kt` | 131 + 208 | `HomeUiState` and its builder (`homeUiStateFlow`, `detectionsBadgeCountFlow`) |
| `ui/screens/DetectionListArrangement.kt` | 47 | Pure grouping of the Detections list into sticky-header time groups |
| `ui/screens/MainViewModelFilters.kt` | 515 | Filter/sort extension functions on MainViewModel |
| `ui/screens/MainViewModelDetail.kt` + `MainViewModelDeepLink.kt` | 246 + 20 | `detectionDetailState(id)`: per-id cold flow (detection, enriched data, related up to 100, place tag, own device, AI state); deep-link lookup |
| `ui/screens/MainViewModelSensors.kt` | 149 | Collectors of the sensor IPC streams into `MainUiState`; per-sensor On/Off switch of the sensor header (ultrasonic needs consent) |
| `ui/screens/MainViewModelFlipper.kt` | 521 | Flipper Zero connection extension functions on MainViewModel |
| `ui/screens/MainViewModelDebug.kt` | 770 | AI analysis and debug extension functions on MainViewModel |
| `ui/screens/MainViewModelQuietTrackers.kt` + `MainViewModelOwnDevices.kt` + `MainViewModelPlaces.kt` | 166 + 69 + 76 | Quiet tracker filtering, "this is my device" actions, place tags |
| `ui/screens/MainViewModelSettings.kt` | 23 | Pointer only: settings state and mutations moved to `SettingsViewModel.kt` |
| `ui/screens/SettingsViewModel.kt` | 490 | Settings state and mutations: presets, patterns, OUI updates, Tor/Orbot, broadcasts, privacy, advanced mode |
| `ui/screens/settings/SettingsHubViewModel.kt` + `ProtectionViewModel.kt` + `EspSnifferSettingsViewModel.kt` | 410 + 254 + 112 | Settings hub, Protection and USB sniffer page state |
| `ui/screens/DetectionSettingsViewModel.kt` + `RuleSettingsViewModel.kt` | 276 + 81 | Sensor page patterns / thresholds; Detection rules |
| `ui/screens/MapViewModel.kt` | 616 | Map state off the main thread (markers, clusters, location summary, quiet state, GPS status) |
| `ui/screens/cellhistory/CellHistoryViewModel.kt` + `CellTowerDetailViewModel.kt` | 141 + 164 | Tower timeline and tower detail (own Hilt ViewModels, not `MainViewModel`) |
| `ui/screens/BluetoothSensorSettingsViewModel.kt` | 121 | Read-only scan settings of the Bluetooth LE screen |
| `ui/screens/AiSettingsViewModel.kt` + `FlipperSettingsViewModel.kt` + `ActiveProbesViewModel.kt` | 675 + 410 + 354 | AI, Flipper Zero and active-probe settings |
| `ui/screens/TestModeSettingsViewModel.kt` + `ScanCaptureViewModel.kt` | 99 + 167 | Test mode; capture / replay requests to the service |
| `ui/screens/PlacesViewModel.kt` + `KnownCamerasViewModel.kt` + `SignaturePacksViewModel.kt` + `DeviceIntegrityViewModel.kt` | 243 + 87 + 120 + 170 | Places, Known cameras, Signature packs, Device integrity |
| `ui/screens/TrackerLocateViewModel.kt` + `BugSweepViewModel.kt` + `RouteSweepViewModel.kt` + `EvidenceBundleViewModel.kt` + `ActiveConfirmViewModel.kt` | 287 + 345 + 213 + 498 + 124 | Tools: tracker locate, bug sweep, route sweep, evidence bundle, Wi-Fi presence check |
| `ui/components/OuiLookupViewModel.kt` | 94 | Shared OUI lookups with a cache |

### UI Components

| File | Lines | Description |
|------|------:|-------------|
| `ui/components/Accessibility.kt` | 180 | Accessibility helpers: `headingSemantics`, `accessibleClickable`, `accessibleToggleable`, `stateDescriptionSemantics`, `expandableSemantics`, `minTouchTarget`, `swipeActionsSemantics`; spoken text (`signalContentDescription`, `threatLevelContentDescription`, `countContentDescription`, `onOffStateDescription`) |
| `ui/components/UiTestTags.kt` | 42 | Stable test tags (bottom bar, tabs, Home, Detections list and rows, map view) used by the Macrobenchmarks and UI tests; do not rename |
| `ui/components/AdvancedMode.kt` | 42 | `LocalAdvancedMode` CompositionLocal and its provider, fed by `DetectionSettingsRepository.advancedMode` |
| `ui/components/ThreatBadge.kt` | 125 | `ThreatBadge(level, compact, showIcon)`: glyph + level word on the level container, labelSmall, flat |
| `ui/components/SeverityComponents.kt` | 325 | `StatusChip` / `StatusTone` (incl. `PAUSED`), `ProtocolChip`, `FindingCard`, `Modifier.severityStripe`, `ThreatScoreText` |
| `ui/components/SubsystemStatusPresentation.kt` | 52 | `SubsystemStatus.presentation()`: label, detail (pause reason, error code) and tone for every branch |
| `ui/components/StatusComponents.kt` | 448 | `ScanningRadar`, `StatusCard`, `SubsystemIndicator` (Paused kept), `ErrorLogItem`, `StatItem` |
| `ui/components/DetectionRow.kt` + `DetectionRowModel.kt` | 663 + 163 | List row of a detection (one merged TalkBack node with the full spoken summary); model built off the main thread; advanced mode adds identifier, dBm, FP score, analysis state |
| `ui/components/SwipeableDetectionRow.kt` | 322 | `DetectionRow` with swipe right = reviewed, left = false positive (also TalkBack custom actions); snaps back, off once a verdict exists; tap opens detail |
| `ui/components/DetectionFields.kt` + `DetectionTimeText.kt` + `CorrelationText.kt` | 182 + 100 + 35 | Labelled detection values (`detectionAddressLabel`, "Source key"); last-seen time text; pattern score wording |
| `ui/components/DetectionInsights.kt` | 228 | Plain-language insights for a detection |
| `ui/components/DetectionTimeline.kt` | 529 | Detection timeline of the detail screen |
| `ui/components/RelatedDetections.kt` | 567 | Related detections of the detail screen ("See all" in simple mode) |
| `ui/components/MatchedPatterns.kt` | 383 | `splitMatchedPatterns()` and the matched-patterns display |
| `ui/components/MarkdownLite.kt` | 266 | `MarkdownLiteText`: the markdown subset of analysis text (radio strings as literals) |
| `ui/components/ThreatScoreBreakdown.kt` | 235 | Score widget of the detail's Technical details (stored score, impact factor, estimated components) |
| `ui/components/EnrichedDataWidgets.kt` + `EnrichedDataAdvanced.kt` | 749 + 406 | Enriched detector data: curated widgets per subtype; in advanced mode every key of every `EnrichedDetectorData` subtype |
| `ui/components/LinkedPatternCard.kt` | 213 | Linked pattern card, used by the Linked patterns page (nothing is drawn above the Detections list) |
| `ui/screens/LinkedPatternsScreen.kt` + `LinkedPatternDetailScreen.kt` | 241 + 648 | Linked patterns page, opened from the Detections top bar button with its count badge (`LinkedPatternsAction`; red when a pattern is HIGH, CRITICAL or following): overview (active, quieted note, dismissed) and the page of one pattern (evidence, limits, timeline, places, members, actions) |
| `ui/screens/LinkedPatternModel.kt` + `LinkedPatternPlaces.kt` + `LinkedPatternState.kt` | 386 + 98 + 328 | Pure wording and evidence strength, places, and the flows / resolver / mark-safe actions. Display only: no rule reads them |
| `ui/components/KeyValueRow.kt` | 219 | Label/value row (mono, copyable, em dash when missing; "label: value" for TalkBack); the building block of Technical details |
| `ui/components/ExpandableSection.kt` + `TechnicalDetailsSection.kt` | 235 + 120 | Hoisted or self-managed expand/collapse section (`Role.Button`, heading, Expanded / Collapsed state); "Technical details" section: hidden or collapsed in simple mode, collapsed by default in advanced mode too (opens on tap; `initiallyExpanded = true` to override) |
| `ui/components/CollapsibleSection.kt` | 454 | `CollapsibleSection` / `CollapsibleCard` with persisted state |
| `ui/components/RawFieldsSection.kt` + `RawFields.kt` | 174 + 205 | Advanced-mode fallback rendering every field of a map / object; filters only `excludeKeys` that have a bespoke row |
| `ui/components/RawDataHexView.kt` | 235 | Hex + ASCII dump of raw bytes (manufacturer data, payloads) |
| `ui/components/SignalIndicator.kt` + `SignalReading.kt` | 116 + 123 | Signal word (and dBm in advanced mode) in the signal colour; `Detection.signalReading()` / `measuredDbm()` |
| `ui/components/SensorTile.kt` | 284 | Home sensor grid tile (name, hue, state; `SubsystemStatus` overload) |
| `ui/components/FlockTopBar.kt` | 179 | App bar: title, optional back, protocol hue, actions |
| `ui/components/CommonComponents.kt` | 116 | Shared composables: empty state, `SectionHeader` (heading) |
| `ui/components/FeedbackStates.kt` | 245 | `EmptyStateView`, `ErrorState`, `LoadingState` |
| `ui/components/ConfirmDialog.kt` | 101 | Confirmation dialog, destructive variant |
| `ui/components/SettingsRows.kt` + `SliderRow.kt` | 433 + 162 | `SettingsGroup(title)`, `SettingsRow`, `SwitchRow`, `SettingsNavRow` (chevron, optional flag chip such as ARMED), `SettingsDivider`; `SliderRow` saves once on release |
| `ui/components/FilterChipMenu.kt` + `FilterComponents.kt` | 294 + 494 | `ToggleFilterChip` / `DropdownFilterChip`; filter sections of the "All filters" sheet (`FilterBadge`, protocol, time range, signal, `QuickFiltersRow`) |
| `ui/components/CountSegmentedRow.kt` | 226 | `CountSegmentedRow(segments, selectedKey, onSelect)`: single-choice segments with counts; scrolls above 4 |
| `ui/components/AppSnackbar.kt` | 26 | `LocalAppSnackbarHostState`, `rememberAppSnackbarHostState()` |
| `ui/components/QuietTrackersComponents.kt` | 146 | Quiet trackers switch rows and `QuietTrackersHiddenRow` |
| `ui/components/OwnDeviceComponents.kt` + `PlaceBaselineComponents.kt` | 68 + 130 | "This is mine" action and place-baseline markers (CompositionLocals provided by the owning screen) |
| `ui/components/ActiveConfirm.kt` | 244 | Wi-Fi presence check banner (`ActiveProbeBanner`) and action |
| `ui/components/MicrophonePermission.kt` | 167 | Microphone asked in context (`rememberMicrophonePermissionRequest`, `MicPermissionState`, `openAppPermissionSettings`, `rememberUltrasonicConsentAcknowledged`) |
| `ui/components/PrivateMapTiles.kt` | 294 | Tile source gate (`PrivateMapGate`): no tile request without consent |
| `ui/components/RemoteIdComponents.kt` + `RemoteIdTrackEntry.kt` + `RemoteIdMapOverlays.kt` + `RemoteIdLiveMapLayer.kt` | 255 + 99 + 108 + 393 | Remote ID detail section, flight track row, map overlays, live drone layer |
| `ui/components/LiveDroneBanner.kt` + `DroneReplayMapLayer.kt` | 113 + 354 | App-wide banner while a drone's Remote ID is being received (hosted by `MainTabsScaffold`, text from `LiveDroneBanners`); replay overlay and "You" overlay (`UserPositionMapLayer`) of the Drones map |
| `detection/remoteid/DroneInfo.kt` | 157 | Label / value facts of a live drone and of a replay moment (distance and bearing from the phone, heading, climb, max speed); pure, unit tested |
| `ui/components/FlipperListOrder.kt` | 15 | Stable order of the Flipper device picker |
| `ui/components/Motion.kt` | 115 | `rememberPulse` / `rememberSweepDegrees`: gated, reduced-motion-aware loop animations read only in draw/layer lambdas |
| `ui/components/UiTimeFormat.kt` | 29 | Cached thread-safe date/time formatters for UI text (no `SimpleDateFormat` in composition) |
| `ui/components/ThemeExtensions.kt` | 169 | Theme extension functions: ThreatLevel.toColor(), DeviceType.toIcon(), protocol colors |
| `ui/components/sensor/SensorScreen.kt` | 408 | `SensorScreen` scaffold of every sensor screen: `FlockTopBar` + `SensorHeaderStatus` chip + On/Off switch, optional `SensorTab`s (per-tab saved scroll), one `LazyColumn` built with `sensorSection(key, contentType)` / `sensorSectionHeader` |
| `ui/components/sensor/SensorHeroCard.kt` | 337 | "Connected now" hero (badge, headline, two-column `KeyValueRow` grid) and `SensorAlertBanner` (level container, live region, action) |
| `ui/components/sensor/SensorHistoryStrip.kt` | 314 | "Last 24 hours" bar strip drawn in `drawBehind`; no-data ticks, legend, summary (spoken), "See all" |
| `ui/components/sensor/SensorAnomalyCard.kt` | 278 | Anomaly card of every sensor (on `FindingCard`); Technical details with every `technicalDetails` key, advanced adds `RawFieldsSection(rawObject)` |
| `ui/components/sensor/SensorExplainer.kt` | 325 | `SensorExplainerCard`, `SensorLinkRow`, `SensorEmptyState`, `SensorStatGrid` / `SensorStat` |
| `ui/components/sensor/SensorDiagnosticsSection.kt` | 131 | Advanced-only per-sensor slice of service health (detector health) |
| `ui/components/sensor/SensorHardwareCard.kt` | 329 | "Hardware" card of the Wi-Fi / BLE / RF sensor screens: phone radio + ESP32 boards covering it |
| `ui/components/sensor/ObservationMap.kt` | 396 | OSMDroid map of user positions at observation time (`MapPoint`, markers diffed by id, private tile gate); "not available" without `MAP_ENABLED` |
| `ui/components/sensor/SensorIcons.kt` | 279 | Material icon per cellular / Wi-Fi / RF / ultrasonic / GNSS / satellite event and anomaly type (no emojis) |
| `ui/components/settings/SensorSettingsRows.kt` + `SettingsSelectionRows.kt` + `SettingsSearchField.kt` | 435 + 175 + 139 | `SensorSettingsRow`, `SettingsLinkRow`, `SensitivitySlider` (saves on release); `PresetOptionGroup` / `PresetOptionCard`; `SettingsSearchField`, `SettingsFooter` |
| `ui/components/settings/DetectionCategoryCard.kt` | 455 | `DetectionCategoryCard`: "X of Y patterns on", pattern toggles, threshold sliders, reset |
| `ui/components/settings/PresetSelectionPolicy.kt` + `RuleSupportNotices.kt` + `BroadcastTargetPackageField.kt` | 53 + 56 + 93 | Preset taps never apply by accident; notice in place of the heuristic rule editor; "Only send to" field for broadcasts |
| `ui/theme/FlockTokens.kt` + `Theme.kt` + `Type.kt` + `Fonts.kt` | 317 + 205 + 51 + 35 | `FlockTheme.colors / spacing / shapes / sizes / elevation / motion`, `FlockYouTheme`, type scale, bundled IBM Plex families |
| `ui/theme/DesignTokens.kt` | 318 | Generated from `design-system/tokens/tokens.json` by `scripts/design_tokens.py`; do not edit |

**Outside `app/src/main`** (Phase 6 performance and test infrastructure; paths from the repository root)

| Path | What |
|------|------|
| `baselineprofile/` | Test module `:baselineprofile`: `BaselineProfileGenerator`, `StartupBenchmark`, `DetectionsScrollBenchmark`, `MapPanBenchmark`, shared `BenchmarkTargets`. Sideload flavor only; see `baselineprofile/README.md` |
| `app/src/benchmark/` | Benchmark-only `BenchmarkSeedActivity` + `BenchmarkSeedData` (300 synthetic `[TEST_MODE]` detections), merged only into the `nonMinifiedRelease` / `benchmarkRelease` build types; DUMP-protected |
| `app/compose_stability.conf` | Compose compiler stability configuration (`kotlin.collections.*`, `java.time.*` treated as stable; `StateFlow` deliberately not) |
| `app/src/debug/java/com/flockyou/debug/HiltTestActivity.kt` | Debug-only empty `@AndroidEntryPoint` activity for `createAndroidComposeRule<HiltTestActivity>()` screen tests |

### Other

| File | Lines | Description |
|------|------:|-------------|
| `MainActivity.kt` | 411 | App entry point: onboarding gate (open until `OnboardingScreen.onFinished`; skipped by privileged builds with pre-granted permissions), battery step, `AppNavHost`, lock screen dialog above it, `ProvideAdvancedMode`; the root sets `testTagsAsResourceId` so `UiTestTags` reach UiAutomator |
| `scanner/flipper/FlipperScannerManager.kt` | 1,164 | Flipper Zero link: BLE/USB connection, heartbeat, and which results are kept (`flipperScanResultsAccepted`, `flipperWipsEventAccepted`). The Flipper runs its own scanners; the phone's switches and pause only decide what is kept |
| `scanner/flipper/FlipperBluetoothClient.kt` | 1,026 | Flipper BLE GATT client: service discovery, characteristic read/write |
| `scanner/flipper/FlipperProtocol.kt` | 952 | Flipper serial protocol: command framing, response parsing, Protobuf |
| `scanner/flipper/FlipperDetectionAdapter.kt` | 668 | Converts Flipper Zero scan results to `Detection` objects |
| `scanner/flipper/FlipperDetectionIngest.kt` | 121 | Main-process sink (`FlipperDetectionSink`, bound in `di/FlipperModule.kt`): sends each detection to the scanning service; stores and alerts locally only when the service is not scanning or does not answer in 5 s |
| `scanner/flipper/FlipperSubGhzClassifier.kt` | 207 | Sub-GHz record -> kind, method, level (held carrier per `SubGhzHeldCarrier.kt`, rolling code from firmware flag / identity / table, identity row key) |
| `scanner/flipper/SubGhzFloorJamming.kt` | 289 | Noise-floor jamming from the status floor tail: 3+ frequencies raised 10 dB over their median with no decodes; MEDIUM after 20 s, HIGH after 60 s; start-up LOW; one row per episode; `SubGhzHopTiming` (firmware hop constants) |
| `scanner/flipper/SubGhzHeldCarrier.kt` | 120 | Held-carrier episodes (10 min gap) and ladder: MEDIUM, HIGH on 3+ frequencies or 3+ reports over 60 s; row `subghz_jam_ep_<start>` |
| `scanner/flipper/FlipperStoreQueue.kt` | 53 | Ordered store queue off the Flipper message reader; bounded (1,000), suspends instead of dropping |
| `scanner/flipper/SubGhzIdentityFields.kt` | 37 | `identity:` / `identity_flags:` in `rawData` |
| `security/AppLockManager.kt` | 946 | App lock: PIN, biometrics, duress PIN detection |
| `security/NukeManager.kt` | 711 | Executes the emergency wipe (database, settings, cache, optional multi-pass overwrite) |
| `shannon/ShannonDiagMonitor.kt` | 762 | Reads Samsung Shannon modem diagnostics from `/dev/umts_dm0` (OEM flavor only) |
| `shannon/sdm/LteRrcParser.kt` | ~230 | LTE RRC records from the modem: routes by channel, reads release-with-redirect and the RRC security mode command bit by bit, counts records by channel for layout diagnostics |
| `shannon/sdm/LteRrcSysInfo.kt` | ~190 | LTE system information (2G/3G reselection priority vs the cell's own, SIB1 without SIB3), handover security algorithms, handover to 2G |
| `shannon/sdm/NrRrcParser.kt` | ~120 | 5G RRC SecurityModeCommand reader, fed from SDM common item 0x08. The record layout (documented in the file) was worked out on an Exynos 5400; `RecordSampler.kt` keeps sampling the records |
| `shannon/sdm/UperDecoder.kt` | ~290 | Schema-driven ASN.1 unaligned PER decoder. Schema `app/src/main/resources/com/flockyou/shannon/sdm/lte_rrc_schema.json` and the test vectors are generated by `tools/rrc_schema/gen_rrc_schema.py` (pycrate); do not edit them by hand |
| `shannon/ShannonAnomalyRules.kt` | ~210 | Which NAS events from the modem are anomalies, and their severity / confidence (pure, unit tested) |
| `shannon/ShannonHistory.kt` | ~100 | Rule state, anomalies and signalling log behind one lock; `clear()` is what the purge paths use |
| `shannon/ShannonModemLogDaemon.kt` | ~125 | Stops the vendor's `dmd` (`persist.chaos.dmd`) while the monitor runs, remembers and restores the earlier value |
| `shannon/ShannonStatusReport.kt` | ~100 | Shannon monitor state as sent to the UI over IPC (`KEY_SHANNON_STATUS`) and shown on the Service Health screen |
| `shannon/ShannonSwitchPolicy.kt` | ~85 | Pure decision whether the Shannon monitor runs (build flag x capability x user switch `DetectionSettings.enableShannonDiagnostics` x cellular switch) and whether the settings switch is shown |
| `service/ShannonServiceSwitch.kt` | ~60 | `:scanning` side of the user's modem diagnostics switch: `applyShannonUserSwitch` (called by the detection settings collector), subsystem status per decision |
| `shannon/ShannonModemIdentity.kt` | ~55 | Modem name from the baseband version prefix (`g5300` / `g5400`), device code name as fallback; never from `ro.hardware.chipname` |
| `shannon/sdm/NasMessageParser.kt` | 831 | Parses layer-3 signalling carried in SDM frames into IMSI-catcher-relevant events |
| `testmode/TestModeOrchestrator.kt` | 747 | Runs test scenarios in the UI process (see Debug & Test Mode) |
| `testmode/scanner/CellularTestFeed.kt`, `GnssTestFeed.kt` | 160 / 113 | Feed scenario cells and skies through a separate production `CellularMonitor` (replay session, no DB) + `CellularDetectionHandler`, and through `GnssSatelliteMonitor.processSatelliteFrame` |
| `security/LegacyAudioKeySweep.kt` | 47 | Deletes the Keystore keys (`secure_audio_buffer_*`) of the removed per-frame audio encryption; audio frames are now only zeroed |
| `ui/EmergencyAlertActivity.kt` | 398 | Full-screen alert shown over the lock screen, styled after WEA/CMAS (screen in `EmergencyAlertScreen.kt`, extras model in `EmergencyAlertContent.kt`) |
| `worker/BackgroundAnalysisWorker.kt` | 769 | Hourly background LLM analysis: batch FP scoring, enrichment prioritization |
| `data/AiSettings.kt` | 816 | AI settings DataStore: engine selection, model paths, analysis preferences |
| `scanner/probes/passive/PassiveProbeEngine.kt` | ~330 | Passive (listen-only) probes: start/stop over the Flipper, confirmation by PassiveStatus, per-probe analyzers, hit ring (in memory, UI process) |
| `scanner/probes/passive/SubGhzPassiveProbes.kt`, `OtherPassiveProbes.kt` | ~130 each | One `PassiveProbeSpec` per passive catalog probe: backend, hardware limitation text, analyzer (analyzers in `passive/analyzers/`) |
| `scanner/flipper/FlipperPassiveModels.kt` | ~225 | Passive listener wire messages 0x45-0x48: models and parsers |
| `ui/screens/ActiveProbeAvailability.kt` | ~130 | Probe row model: `probeAvailability` (may it transmit; also the ViewModel's guard) and `probeRowAvailability` / `probeRowEnabled` (passive rows stay clickable and open `PassiveProbeSheet.kt`) |
| `flipper_app/flock_bridge/handlers/passive/`, `handlers/hw_arbiter.{c,h}` (repo root) | ~230 / ~60 | Flock Bridge passive listeners (configs 0x20-0x22, 0x26, 0x27, one PassiveStatus each); the arbiter keeps a transmitting probe and the listener on the same hardware (PC0, nRF24, IR, Sub-GHz) apart. Lock order in `hw_arbiter.h` |
| `flipper_app/flock_bridge/scanners/subghz/subghz_profiles.c`, `scanners/subghz/protocols/` (repo root) | ~400 | Sub-GHz listener profiles (frequency lists, presets, decode or activity) and own decoders (POCSAG, ERT SCM, Acurite, LaCrosse, Honeywell 5800, TPMS); host tests in `tests/unit/` |
| `data/MultiProcessDataStore.kt` | 80 | `multiProcessPreferencesDataStore(name)` delegate; required for every preferences store |
| `data/repository/DatabaseKeyMigration.kt` | 283 | SQLCipher key migration/verification; quarantines an unreadable DB as `*.unreadable-<ts>` |
| `ai/AnalysisResponseFormatter.kt` | ~180 | Turns a local model's JSON reply (code fence, heading, cut-off end tolerated) into card text; the app's own false-alarm estimate sets the tone |
| `ai/PromptSanitizer.kt` | 91 | Strips prompt-injection markers from detection text before it reaches the LLM |
| `ai/GemmaPromptFraming.kt` | ~120 | Prompt cleaning that keeps the template's own Gemma turn markers and strips control tokens from the body only; `sanitizeUnframed` gives the body alone for LiteRT-LM, which applies the chat template itself |
| `ai/FpVerdictParser.kt` | ~25 | Reads `FALSE_POSITIVE: YES/NO` from an LLM reply; an echoed "YES or NO" format line is not a verdict |
| `service/ServiceRunFlags.kt` | ~160 | Service-enabled / start-at-boot flags in a multi-process DataStore (both processes write them); one-time migration from `flockyou_prefs`. `BootReceiver`'s companion delegates here |
| `monitoring/SatelliteNameMatcher.kt` | 79 | Token-based satellite-operator name matching (avoids "INDOSAT"/"COMCAST" substring false matches) |
| `detection/handler/WifiNameOnlyRules.kt`, `BleNameOnlyRules.kt` | ~170 / ~150 | Names that are also ordinary words: MEDIUM unless the maker's address or another identifier agrees; keyed by the exact pattern text of the name tables |
| `detection/handler/BleTrackerSharedRide.kt` | ~140 | Holds Apple devices and near-owner tags at MEDIUM while one shared ride explains the sightings |
| `ai/correlation/CorrelationMembers.kt` | ~65 | Which rows count in a correlation, and at which level (own devices, outdated HIGH ratings) |
| `service/CellularDowngradeReports.kt` | ~145 | One row and one alert a day for repeated changes to the same 2G cell |
| `detection/handler/WifiNameOnlyRules.kt`, `service/WifiStationRules.kt` | ~70 / ~50 | Ordinary-word SSID patterns (falcon, APX, V300) keep their score only on the maker's OUI; vendor-prefix-only monitor-mode stations are LOW |
| `adsb/detect/LeAircraftRegistry.kt` | 145 | Built-in list of aircraft registered to US law-enforcement agencies (`assets/le_aircraft.csv`, from the FAA registry by `scripts/le_aircraft.py` / `./gradlew updateLeAircraftDatabase`) |
| `adsb/detect/AircraftSpeedEnforcementAnalyzer.kt` | 294 | ADS-B speed-enforcement pattern: low, slow passes back and forth along a line near the phone |
| `security/DuressUnlockPolicy.kt` | ~100 | Duress PIN never unlocks: the app stays covered by a neutral surface until the wipe replaces the process (`AppLockManager.duressHold`); `PinMatcher` makes duress, real and wrong PIN cost the same PBKDF2 work |
| `worker/DeadManSwitchClock.kt` | ~150 | Dead man's switch time rule: monotonic time within a boot, wall clock only across reboots and only after a confirming later check |
| `data/QuickWipe.kt` | ~100 | Step list of the in-app "Wipe all data now"; documents what is cleared and what is deliberately kept |
| `util/ContextActivity.kt` | ~30 | `Context.findFragmentActivity()`: unwraps the `ContextWrapper` chain (needed inside a Compose `Dialog`, e.g. the lock screen's biometric prompt) |
| `testmode/SignalVariation.kt` | ~80 | Bounded, injectable-Random jitter for mock scanner signal values; driven by `TestModeConfig.simulateSignalVariation` via `TestModeOrchestrator.applyScannerSettings`. Scenario data holds exact base values; off = exact replay. Scenario positions come from the system's cached fix (`testmode/LastKnownFix.kt`, never requested, only while positions may be stored) |

### Features added after the core detectors

One row per feature; each package has small, single-purpose files (none over ~600 lines).

| Feature | Where | What |
|---------|-------|------|
| Vendor signatures | `data/model/VendorBleSignatures.kt`, `DetectionPatternsVendorOuis.kt`, `DeviceTypeInfoVendorEntries.kt`, `detection/handler/BleVendorSignatureChecks.kt` | Bluetooth SIG company-ID / member-UUID signatures (camera glasses, Sidewalk endpoint frame, Verkada/Hikvision/Axis, Motorola Solutions) and IEEE OUIs for camera and ALPR makers; BLE check runs as priority 5b |
| Drone Remote ID | `detection/remoteid/` (parser, tracker, snapshot, factory), `service/RemoteIdScanHooks.kt`, `scanner/remoteid/RemoteIdNanScanner.kt`, `ui/components/RemoteId*.kt` | ASTM F3411 over BLE 4/5 (UUID 0xFFFA), WiFi beacon IE (API 30+), opt-in WiFi Aware; one row per drone; drone and operator position in `rawData` |
| Aircraft receiver (ADS-B) | `adsb/` (decode, demod, track; `live/` snapshot, wording and IPC bounds; `source/` message sources), `service/AdsbSubsystem.kt`, `data/AdsbSettings.kt`, `ui/components/AdsbLiveMapLayer.kt`, `ui/screens/MapAdsbLayer.kt` + `MapAdsbSheet.kt`, `ui/screens/settings/AdsbSettingsScreen.kt` | Live aircraft on the map, not detection rows: tracker snapshot once a second over IPC (`MSG_ADSB_DATA`). The USB driver does not exist yet (`AdsbSources.USB_DRIVER_AVAILABLE`); the only source is the developer demo traffic, and the pages are hidden without it. See `docs/ADSB_RECEIVER.md` |
| UWB awareness | `detection/uwb/UwbCapability.kt` | Phone UWB hardware check and which tracker models carry UWB; the app never ranges |
| Tracker locate | `locate/`, `ui/screens/TrackerLocateScreen.kt` | UI-process low-latency scan, RSSI gauge, address-rotation follower, non-owner play-sound (DULT, AirTag) |
| Device Integrity | `integrity/`, `ui/screens/DeviceIntegrityScreen.kt` | Monitoring-app (stalkerware) audit (`StalkerwareAuditor`, `StalkerwareScorer`), mic/camera in-use monitor, USB findings, 2G exposure; findings are not detections |
| Bug Sweep | `sweep/`, `ui/screens/BugSweep*.kt` | Magnetometer sweep and Camera2 IR-LED spotter; manual findings stored with `DetectionSource.MANUAL_SWEEP` |
| Joined-network monitor | `service/JoinedNetwork*.kt` | Passive network-layer MITM indicators on the connected WiFi; reports through `RogueWifiMonitor.reportAnomaly`. Joined access points are stored as an HMAC of the address under a per-install key (`JoinedNetworkStore`, `.key` file deleted with the store) |
| TPMS vehicle tail | `detection/tpms/`, `data/TpmsOwnVehicle.kt`, `ui/screens/TpmsSensorsCard.kt`, Flipper message `0x41` | Following by repeated tyre-sensor ID; needs Flipper firmware with TPMS decoders; governed by `RfPattern.TPMS_FOLLOWING` alone, not the RF master switch |
| Known cameras | `data/cameras/`, `detection/cameras/KnownCameraProximity.kt`, `service/KnownCameraHooks.kt`, `ui/screens/MapKnownCameraLayer.kt`, `KnownCamerasSettingsScreen.kt` | User-imported camera dataset (GeoJSON / Overpass / CSV), map layer, proximity advisory, corroboration of live ALPR detections |
| Exports | `export/` (escaping, redaction, GPX, GeoJSON, WiGLE CSV), `export/sweep/`, `export/evidence/`, `ui/screens/RouteSweep*.kt`, `EvidenceBundle*.kt` | Route sweep report, WigleWifi-1.6 CSV, passphrase-encrypted `.fyeb` evidence bundle (`docs/EVIDENCE_BUNDLE_FORMAT.md`, `scripts/open_evidence_bundle.py`) |
| Place baselines | `baseline/`, `data/PlaceBaselineRepository.kt`, `service/PlaceBaseline*.kt`, `ui/screens/Places*.kt` | Learns what is normal at a place; changes notifications only |
| Signature packs | `data/sigpack/`, `service/SignaturePackMatcher.kt`, `ui/screens/SignaturePacks*.kt` | Signed, user-imported pattern packs (`docs/SIGNATURE_PACKS.md`, `scripts/sigpack.py`) |
| Scan capture & replay | `capture/`, `service/ServiceCaptureHooks.kt`, `ui/screens/ScanCaptureSection.kt` | See Debug & Test Mode |
| Glanceable surfaces | `surface/`, `service/DetectionAlertNotifications.kt`, `data/SurfaceSettings.kt`, `ui/screens/SurfaceSettingsScreen.kt` | Home-screen widget, Quick Settings tiles, watch-bridged alerts; all run in `:scanning` |
| WiFi monitor mode | `scanner/monitor/` (pcap, radiotap and 802.11 header parsers, aggregator, deauth flood detector, raw-frame detectors, daemon protocol, scanner), `service/WifiMonitorSubsystem.kt`, `service/WifiRawFrameDetections.kt`, shell switch `app/src/oem/java/com/flockyou/monitor/WifiMonitorShellReceiver.kt`, `docs/WIFI_MONITOR_DAEMON.md` | Raw 802.11 frame capture from an OS-side sniffer daemon over a local socket (OEM images that ship it). Receive-only. Access points enter the normal WiFi path through `processWifiResults`; adds real deauth-flood detection and OUI checks of client stations |
| ESP32 USB sniffer | `scanner/esp/` (framing, protocol records, BLE advertising data, board session, USB transport, role assignment, RF energy detector, source arbitration, manager), `service/EspSnifferSubsystem.kt`, `data/EspSnifferSettings.kt`, `ui/screens/settings/EspSnifferSettingsScreen.kt` (settings page), `ui/components/sensor/SensorHardwareCard.kt` + `ui/screens/ServiceHealthHardware.kt` + `NearbyZigbeeSection.kt` (status, via `ServiceFlags.espSnifferStatus` -> `MainViewModel.hardwareState`), firmware in `esp32_sniffer/`, contract in `docs/ESP32_SNIFFER_PROTOCOL.md` | Raw WiFi frames, BLE advertisements, 802.15.4 frames and RF levels from an ESP32 board on USB; all flavours, receive-only, no Flipper. WiFi frames reuse the monitor-mode aggregator and detectors (`RawFrameSource`) |
| WiFi presence check ("active confirm") | `scanner/probes/ActiveConfirmGate.kt`, `ActiveConfirmControl.kt`, `scanner/monitor/PublicActionFrames.kt`, `MonitorActionClient.kt`, `service/ActiveConfirmController.kt`, `ActiveConfirmEngine.kt`, `ui/components/ActiveConfirm.kt`, `ui/screens/ActiveConfirmViewModel.kt` | The one WiFi transmission: one unicast public action frame to a WiFi detection the user picked, answer "acknowledged" or not, through the monitor daemon's `ACTION` command. Sent by the scanning service only, behind the active-probe authorization gate |
| Shannon modem diagnostics | `shannon/` (capability detector, modem identity, diag monitor, reconnect policy, status report), `shannon/sdm/` (SDM frame parser, commands, NAS parser), `oem/SHANNON_INTEGRATION.md`, `oem/sepolicy/`, `docs/shannon-modem-diagnostic-implementation.md` | NAS signalling (RRC is not requested or decoded) from Samsung Shannon modems (`/dev/umts_dm0`) for IMSI-catcher evidence. OEM flavor only (`FEATURE_SHANNON_DIAG_ENABLED` is false in sideload and system); needs an image that grants access to the node. Broadcasts `com.flockyou.SHANNON_SDM_ANOMALY` |
| Quiet trackers | `data/QuietTrackerPolicy.kt`, `service/QuietTrackerGate.kt`, `DetectionSettings.quietAirTags` / `quietTiles` / `quietSmartTags` | Per-brand switches, off by default, that hold back the alert and hide the History row (and tracker-only pattern cards) of ordinary AirTags, Tiles and SmartTags; rules in Key Constraints |
| Design system | `design-system/` (not in the APK), `scripts/design_tokens.py`, `ui/theme/FlockTokens.kt`, generated `ui/theme/DesignTokens.kt`, `ui/components/SeverityComponents.kt`, `FeedbackStates.kt`, `SettingsRows.kt`, `ConfirmDialog.kt` and the components listed under UI Components | Tokens, shared components, preview cards for `/design-sync` (incl. `pattern-sensor`, `component-sensor-anomaly-card`, `pattern-cell-timeline`); fonts are the bundled IBM Plex stacks; `design-system/ADOPTION.md` is the checklist for a new screen; `ComponentContrastTest` checks each component's colour pairs |

## Sideload vs System vs OEM Variants

Three product flavors (`sideload`, `system`, `oem`; flavor dimension `installMode`) with different capability tiers, detected at runtime by `PrivilegeModeDetector` (`privilege/PrivilegeMode.kt`). The `oem` flavor has its own source set (`app/src/oem/`). A Google Play flavor exists only as a draft plan (`docs/play-flavor-plan.md`); there is no `play` flavor in `app/build.gradle.kts`.

### Privilege Capabilities Matrix

| Capability | Sideload | System | OEM |
|------------|----------|--------|-----|
| WiFi Throttle Bypass | No (4 scans/2 min) | Yes (`setScanThrottleEnabled` hidden API) | Yes |
| Real MAC Addresses | No (randomized) | Yes (if `PEERS_MAC_ADDRESS` granted) | Yes |
| Continuous BLE Scan | No (25s scan, 5s cooldown) | Yes (60s scan, 1s cooldown) | Yes |
| IMEI/IMSI Access | No | No | Yes (`READ_PRIVILEGED_PHONE_STATE`) |
| Persistent Process | No | No | Only when built with `-POEM_PERSISTENT_PROCESS=true` (off by default) |
| WiFi Scan Interval | 30s | 10s | 10s |
| Permissions | Runtime requests | Pre-granted via whitelist | Platform-signed |

### Scanner Factory (`scanner/ScannerFactory.kt`)

Creates the privilege-appropriate BLE scanner only:

```
ScannerFactory.createBluetoothScanner()  → StandardBluetoothScanner or SystemBluetoothScanner
```

There is no WiFi or cellular scanner class: WiFi scanning is `service/WifiScanController.kt` (pacing, throttle handling through `ScannerModeHelper`), cellular is `service/CellularMonitor.kt` (telephony callbacks plus cell-info polling). The unreachable Standard/System WiFi and cellular scanners and `ScannerBundle` were removed. `ScanningService` does not use the factory; `setTestMode(...)` and the mock scanners have no caller in the service (see Debug & Test Mode).

### OEM Feature Flags (`config/OemFeatureFlags.kt`)

Compile-time flags set in `gradle.properties`; they apply to the `oem` flavor only (sideload and system have fixed values in `app/build.gradle.kts`). All default to `true` except `OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED`. Check with `OemFeatureFlags.FLIPPER_ZERO_ENABLED`, etc. Override on CLI: `./gradlew assembleOemRelease -POEM_FEATURE_FLIPPER_ENABLED=false`

| Flag | Controls |
|------|----------|
| `OEM_FEATURE_FLIPPER_ENABLED` | Flipper Zero RF scanning integration |
| `OEM_FEATURE_ULTRASONIC_ENABLED` | Ultrasonic/audio beacon detection |
| `OEM_FEATURE_ANDROID_AUTO_ENABLED` | Android Auto car UI |
| `OEM_FEATURE_NUKE_ENABLED` | Emergency data wipe (duress PIN, dead man's switch) |
| `OEM_FEATURE_AI_ENABLED` | On-device LLM analysis |
| `OEM_FEATURE_TOR_ENABLED` | Tor network routing |
| `OEM_FEATURE_MAP_ENABLED` | Map display and geolocation |
| `OEM_FEATURE_ADSB_ENABLED` | Aircraft receiver pages and subsystem |
| `OEM_FEATURE_SELF_UPDATE_ENABLED` | App updates page, daily check and installer (`update/`; feed from `URL_APP_UPDATES`, see `docs/SELF_UPDATE.md`). The flag is for OEM builds; sideload always has the updater, reading the GitHub releases of `URL_GITHUB_REPO` (`GitHubReleases.kt`), and system never has it |
| `OEM_FEATURE_SHANNON_DIAG_ENABLED` | Shannon modem diagnostic capture (OEM flavor only; always off in sideload and system builds) |
| `OEM_FEATURE_WIFI_MONITOR_ENABLED` | WiFi monitor-mode frame capture and the WiFi presence check (OEM flavor only; needs the image's sniffer daemon) |
| `OEM_FEATURE_ESP32_SNIFFER_ENABLED` | ESP32 USB sniffer boards (always on in sideload and system builds) |
| `OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED` | Pre-unlock (direct boot) BLE capture. Skeleton, default `false`; `gradle.properties` says enabling it crashes the `:directboot` process on every boot |

### OEM Build Configuration

OEM package name configurable: `OEM_PACKAGE_NAME` in `gradle.properties`. Network URLs (GitHub, AI model downloads, map tiles, Tor check, IP lookup, OUI database) are also OEM-overridable via `gradle.properties`. `OEM_PERSISTENT_PROCESS` (default `false`) sets `android:persistent` for the OEM build.

OEM system integration files generated via: `./gradlew generateOemSystemFiles` (outputs `privapp-permissions-<package>.xml`, `default-permissions-<package>.xml`, `sysconfig-<package>.xml` and `setup-oem-integration.sh` to `app/build/generated/oem/`).

## Detection Framework Reference

### Core Data Model (`data/model/Detection.kt`)

The `Detection` Room entity stores every detection with: `id` (UUID), `protocol`, `detectionMethod`, `deviceType`, `threatLevel`, `threatScore` (0-100), `rssi`, `latitude`/`longitude`, `macAddress`, `ssid`, `serviceUuids`, `matchedPatterns`, `rawData`, `seenCount`, `fpScore` (0.0-1.0, null if unanalyzed), `llmAnalyzed`, `userNote`, `confirmedThreat`.

### Seven Detection Protocols

BLE and WiFi signatures go through `DetectionHandler<T>` implementations (`analyze`, `matchesPattern`, `getDeviceProfile`, `getThresholds`); cellular and satellite anomalies are turned into detections by their handlers; GNSS, ultrasonic and RF are detected and mapped in their monitors. No handler builds LLM prompts. Every pattern toggle is applied through `service/DetectionSettingsGate.kt`.

**1. BLUETOOTH_LE** (`BleDetectionHandler` plus its `Ble*.kt` split files)
- **Context**: `BleDetectionContext` (`BleDetectionModels.kt`) - macAddress, deviceName, rssi, serviceUuids, manufacturerData, serviceData16, fastPairServiceData, advertisingRate, location with accuracy and age, lastMotionAtMs
- **Pattern matching** (order in `handleDetection`): spam, Axon confirmed, Raven, Flock hardware, name regex, tracker UUIDs, standard tracker frames (the maker's own frame in the same advert is read first, so an AirTag stays an AirTag), vendor signatures, MAC prefix, tracker manufacturer data, Axon unconfirmed, beacons. Company IDs: Apple 0x004C, Samsung 0x0075 (SmartTag also needs UUID 0xFD5A or a "smarttag" name), Tile 0x067C, Google 0x00E0, Nordic 0x0059, XUNTONG 0x09C8; Tile SIG member UUIDs 0xFEED/0xFEEC/0xFD84 (0xFD83 is iNFORM Technology, not Tile)
- **Frames** (`BleTrackerFrames.kt`): Apple Find My (owner state separated / near owner, device class, battery; `AIRTAG` / `AIRTAG_DETECTED` for an AirTag or no class, else `APPLE_FIND_MY_DEVICE` / `UNKNOWN_TRACKER` for AirPods, Find My accessories, offline Apple devices; the Find My service UUID alone is `APPLE_FIND_MY_DEVICE` too), unwanted-tracking adverts 0xFCB2 and Find My Device network 0xFEAA (`GENERIC_BLE_TRACKER`), iBeacon / Eddystone UID, URL, EID (`BLUETOOTH_BEACON`, INFO)
- **Behavioral detection**: Axon Signal spike (20+ pps over a 5 s window) with evidence CONFIRMED (Axon name or a name word starting "axon" / MAC block, score 95) or UNCONFIRMED (Nordic or Apple ID with a weak name, 55; a rotating address stays on one row per burst episode, `UnconfirmedBurstEpisodes`), method `AXON_SIGNAL_ACTIVATION`; BLE spam (20 s window: 30+ Apple Continuity 0x07/0x0F, 25+ Fast Pair, 12+ name changes; two confirmations); tracker following from `TrackerFollowingLedger` (persisted in `tracker_sightings`), possession signal and motion evidence (`BleTrackerMotion.kt`)
- **Thresholds**: RSSI min -90, possession RSSI -55, rate limit 30 s per MAC, tracker window 24 h; the following thresholds (3 places, 30 min) are scaled by the sliders
- **Toggles** (`BlePattern`): includes CONSUMER_TRACKERS (also stops sighting storage, in the Flipper path too; nothing is recorded until it is read), BLE_SPAM, HACKING_TOOLS, POLICE_EQUIPMENT, SMART_HOME_CAMERAS, BEACONS besides the per-equipment ones
- **Scan**: non-legacy (`setLegacy(false)`, all PHYs) when the adapter supports extended advertising or coded PHY (`service/BleExtendedScan.kt`)

**2. WIFI** (`WifiDetectionHandler` for signatures; behaviour in `service/RogueWifiMonitor.kt` and its split files)
- **Context**: `WifiDetectionContext` - ssid, bssid, rssi, frequency, channel, capabilities, isHidden, location
- **Pattern matching**: SSID regex patterns, MAC OUI prefix lookup, `VehicleWifiRules`, learned watch list
- **Raw-frame patterns**: `WifiPattern.CHANNEL_RESERVATION_FLOOD` (RTS/CTS flood, `WIFI_CHANNEL_RESERVATION_FLOOD`) and `PROBE_REQUEST_MATCH` (probe requests for surveillance SSIDs, `WIFI_PROBE_REQUEST_MATCH`) need raw 802.11 frames from monitor mode (OEM) or a USB sniffer board (`service/WifiRawFrameReports.kt`). `FeasibilityData.RAW_FRAME_WIFI_PATTERNS` marks them DEGRADED; Settings > Protection > Wi-Fi lists them under "Raw-frame capture" (disabled with "Not available in this build" when neither source is compiled in); both are in `SettingsSearchIndex`
- **Behavioral detection**: evil twin, including a security-downgrade twin (protected and open/WEP access points with one name in one scan; checked before every exemption); arrival order from `firstHeardHere` (session history or place memory); a late access point of a vendor new to the name, or 15 dB stronger than every established one, is reported whatever the signal gap; the shared-name exemption takes whole public names or "<venue brand> <words>" only, never per-household defaults ("Verizon_7XKQ9P"); `FORCED_DISCONNECTS` (3+ drops of the phone's own link in 60 s) and `FORCED_RECONNECT` (rejoin of the same name on other hardware or weaker security), both stored as `WIFI_FORCED_DISCONNECT`. A deauth attack (`DEAUTH_ATTACK`) is reported only from real deauth frames (monitor mode, ESP32 board, Flipper WIPS). Following network from `WifiFollowingScorer` with places persisted in `wifi_place_sightings`; surveillance van with mobility evidence (spread, recurring places, arrived-and-stayed); hidden cameras by name and by information elements (`WifiInformationElements.kt`, Android 11+); joined-network MITM indicators
- **Pipeline**: every anomaly goes through `RogueWifiAnomalyPipeline.kt` (gate, insert / escalate / re-sight, alert at HIGH and above); each anomaly type is its own row (matched by row name, since types share methods); one hidden-camera row per access point
- **Toggles** (`WifiPattern`): includes EVIL_TWIN, DEAUTH_DISCONNECT, KARMA_ATTACK, FOLLOWING_NETWORK, HIDDEN_CAMERA_WIFI; GENERIC_SUSPECT ("Strong Open Network") is on by default; DRONE_WIFI was removed (drone-maker networks follow `RfPattern.DRONE`)
- **Detects**: Flock Safety ALPR, Cellebrite UFED, GrayKey, police tech WiFi hotspots, WiFi Pineapple, rogue APs, hidden cameras, retail analytics

**3. CELLULAR** (`service/CellularMonitor*.kt`; `CellularDetectionHandler` maps anomalies to detections)
- **Context**: `CellularDetectionContext` - serving cell (MCC/MNC, LAC/TAC, cell ID), previous cell, signal and network type, generation chain, cell trust score and seen count, movement and speed, 2G guidance
- **Input**: telephony callbacks plus `requestCellInfoUpdate` polling (every 3 s by default, Android 10+), one watcher per active SIM (`CellularMonitorSubscriptions.kt`)
- **Detection methods**: downgrade to 2G (worded "downgraded to 2G (cipher unknown)": the cipher is not visible without privileges; carries `CellularTwoGGuidance` text), suspicious MCC-MNC (test networks such as 001-01, 999-99; list in `CellularMonitor`; CRITICAL, reported once per camped cell with re-sightings, `CampedTestNetworkReports`; MCC 901 is one corroborating indicator, not definitive), foreign area code (TAC/LAC used by none of the trusted cells here), rapid cell switching, signal spike, LAC/TAC anomaly, unknown cell / stationary cell change / cell in familiar area, neighbour-list collapse, LTE timing advance near zero, place rules (`CellularNeighbourhoodWatch`: serving cell never seen at this place, PCI+ARFCN reused, only 2G where 4G/5G was listed), timing-advance mismatch against the cell's history at the same spot; privileged sources add modem null cipher, identifier disclosure, registration reject, cell barring, network scan findings
- **Scoring**: `CellularScoring` (pure): IMSI score, downgrade floor 50, corroboration floor (3+ independent weak indicators on one cell: 50, 4+: 70); weak radio and place rules alone stay below HIGH. Indicators are distinct facts (`CellFact`) accumulated per serving cell across passes (`ServingCellEvidence`, `service/CellularEvidence.kt`, kept 30 min after last seen), each counted once; restatements (stationary change / unknown cell in familiar area; spike / strong signal / TA near zero) are one fact. "Unusually strong" is per technology (LTE/NR RSRP -55, UMTS RSCP -45, none for GSM/CDMA). A disabled pattern adds nothing to a combined report, and the handler passes a combined report when any contributing pattern is enabled
- **State tracking**: trusted cells keyed by `CellTrust.key` (PLMN, LAC/TAC, cell ID, radio type, PCI, ARFCN), trusted after 5 counted sightings (at most one per 10 min) and 24 h since first seen; signal baseline; movement (stationary vs moving)
- **Thresholds** (`CellularMonitor` companion): signal spike 25 dB within 5 s (same signal family only), rapid switch 5/min stationary (or movement unknown) or 12/min moving
- **Toggles** (`CellularPattern`): CELL_NEIGHBOURHOOD_ANOMALY and TIMING_ADVANCE_MISMATCH are new; CELL_ID_CHANGE was removed (its rules are under UNKNOWN_CELL_TOWER)

**4. GNSS** (`monitoring/GnssSatelliteMonitor*.kt` with pure checks in `detection/gnss/`)
- **Input**: `GnssStatus`, raw measurements, AGC per band (L1/E6/L2/E5b/L5), the fix; passive network-provider fixes, barometer and accelerometer (`GnssAuxSources.kt`, `GnssMotionSensor.kt`)
- **Spoofing**: additive score (`GnssSpoofingScorer`, LOW 20 ... CRITICAL 80; weak indicators together capped at 50, `WEAK_INDICATORS_MAX`) from C/N0 flatness (`GnssCn0Flatness`: spread <= 1.5 dB flat, <= 2.5 dB near-flat, and no elevation slope; needs 6+ satellites, 30° elevation span, mean >= 25 dB-Hz; FLAT needs the whole band sky, most constellation groups or a 10+ satellite group, over 6 consecutive frames), strong low-elevation signals, position jumps, clock and GNSS-time steps, AGC drop with a healthy fix, missing ephemeris or constellations, mock provider, and the cross-checks below
- **Jamming**: `GnssSignalLossClassifier` with per-band AGC (drop >= 5 dB = interference; a responsive AGC that barely moved = obstruction); total loss with AGC drop CRITICAL, stationary at onset and >= 20 s HIGH; a loss with no interference evidence is `GNSS_SIGNAL_LOSS` (MEDIUM total, LOW partial), not jamming, and only a timeline event when a responsive gain did not fall on a moving device; AGC and C/N0 both down 5 dB+ below the collapse threshold is MEDIUM jamming. Stillness is judged from the last fixes before the onset, with an accelerometer veto (`movedDuringLoss`). Collapse is measured median to median (`GnssSignalTimeline`). One report per episode (`GnssReportGate`) and one row per episode (`service/GnssEpisodeRowPolicy.kt`), raised only when severity rises
- **Other methods**: position jump (`GnssPositionJumpDetector`: beyond reachable distance by > 100 m, impossible speed step, moving while the accelerometer is still), clock anomaly, geometry anomaly, constellation anomaly / dropout, multipath; DOP is computed from satellite geometry (`GnssDop`; Android exposes none)
- **Cross-checks**: network position (`GnssPositionCrossCheck`, passive only, >= 500 m mismatch, sustained = 3 comparisons over 60 s; HIGH only after an agreement within 10 min and 1 km), clock (GNSS time step needs the receiver's `GnssClock.elapsedRealtimeNanos`), raw-measurement consistency (code vs carrier, Doppler common mode), dual band (L5/E5a missing under strong L1, band gap shift), barometer vs GNSS altitude. Only the network position is reported by itself; the others need a second check that agrees and otherwise only add to the spoofing score. A code/carrier offset common to every satellite is the phone's oscillator, not a mismatch. There is no cell triangulation, WiFi positioning, NTP or OSNMA check
- **Toggles** (`GnssPattern`): includes POSITION_JUMP, CONSTELLATION_CROSSCHECK, NETWORK_POSITION_CROSSCHECK, RAW_MEASUREMENT_CONSISTENCY, DUAL_FREQUENCY, BARO_ALTITUDE; MULTIPATH off by default
- **Note**: Disabled by default (`enableGnssDetection = false`; keeps GPS running, the settings text states the battery cost); PARANOID enables it with every pattern, ESSENTIAL keeps spoofing and jamming. Every purge path clears GNSS memory (`clearGnssMemory`). Test mode feeds scenario skies through the real monitor (`testmode/scanner/GnssTestFeed.kt`)

**5. AUDIO** (`service/Ultrasonic*.kt`)
- **Capture** (`UltrasonicCapture.kt`): UNPROCESSED source when supported (then VOICE_RECOGNITION, MIC), 48 kHz with 44.1 kHz fallback, FFT 4096, 100 Hz buckets, band 17,500-22,000 Hz (capped at Nyquist), 5 s scan every 20 s (the mic listens only in these windows, so a single short burst can be missed); capture health OK / CLIPPING / SILENT / FAILED; within a scan only clipped frames are unknown (muted frames are silent). Frames are zeroed after analysis; there is no per-frame Keystore encryption (`security/LegacyAudioKeySweep.kt` deletes the old keys)
- **Analysis**: frame-level tracking (`UltrasonicFrameAnalysis.kt`: tones, bursts, modulation; a sweep needs adjacent buckets), learnt per-bucket noise floor (`UltrasonicMicResponse.kt`), coded-signal fingerprint as emitter identity (`UltrasonicFingerprint.kt`); a signal joins a tracked carrier only with the same shape (`sameShape`: wideband with wideband, tone with tone, tone sets through a shared tone). Confirmed when on >= 1 s within a scan or heard in 5 scans. Stored score = the decided tracking likelihood aligned into the level's band. Retention and every purge path clear anomalies, places and the mirrored state
- **Detection methods**: coded signal, short burst, repeating beacon, continuous carrier (>= 5 min), carrier following you (3+ places >= 100 m apart; tonal only, wideband energy never "follows"), unknown carrier, microphone-jammer signature (`UltrasonicJammerLogic.kt`, 48 kHz only, `ULTRASONIC_JAMMER`). Labels describe measured traits; the app names no vendor (no brand frequency table)
- **Thresholds**: `minAmplitude` is relative: tones must stand 20 dB (default) above the noise floor, shifted by the slider
- **Toggles** (`UltrasonicPattern`): AD_TRACKING, RETAIL_ANALYTICS, CROSS_DEVICE_LINKING, CONTINUOUS_MONITORING (off), MIC_JAMMER (new); coded and unknown signals always report
- **Note**: Disabled by default (`enableUltrasonicDetection = false`); needs the microphone consent acknowledgement.

**6. RF** (`service/RfSignalAnalyzer.kt` and the Flipper Zero path)
- **Phone**: `RfSignalAnalyzer` measures no spectrum; it infers from WiFi scan results: possible jammer (network count falls to a third of baseline with strong networks lost, RSSI drop or zero networks; `RfJammerEvidence.kt`), drone and camera-maker SSIDs/OUIs, interference, hidden networks
- **Flipper sub-GHz**: the link runs in the main process; detections go to the scanning service (`service/FlipperIngest.kt`: gate, `handleDetection`, recurrence, broadcast) idempotently (`service/FlipperIngestExchange.kt`: request id + deadline, "accepted" at once, never processed twice; no answer by deadline + 2 s = stored locally), through a bounded, never-dropping store queue off the message reader (`scanner/flipper/FlipperStoreQueue.kt`). Firmware held carrier: one row per episode (`subghz_jam_ep_<start>`), MEDIUM at first, HIGH on 3+ frequencies or 3+ reports over 60 s (`scanner/flipper/SubGhzHeldCarrier.kt`); noise-floor jamming (`SubGhzFloorJamming.kt`, one row per episode, start-up LOW); replay (`RfPattern.SUBGHZ_REPLAY`, rolling code from the firmware flag or the app's table); decoded signals and decoded-device identity (FNV-1a hash from the firmware) with following (`SubGhzIdentityRecurrence.kt`: 3+ places, capped at MEDIUM). Default hop list 315, 433.92, 868.35, 915, 300, 390, 418, 426, 445, 925 MHz, 1 s per visit, hopped continuously (no phone-side scan interval); hop timing constants (`SubGhzHopTiming`) are checked against the firmware. LoRa signatures were removed (the CC1101 cannot receive LoRa)
- **Wire format**: extra fields are tails on existing messages: per-record signal type on Sub-GHz Scan Result (0x04), a versioned identity tail (single-record results) and a versioned floor tail on Sub-GHz Scan Status (0x40). Old readers ignore them; a missing or other-version tail reads as unknown; a rolling-code frame with nothing stable to hash sends the identity tail with the rolling flag only. `SubGhzFirmwareParityTest` checks the app constants against the firmware headers; golden frames (`app/src/test/resources/flipper/subghz_golden_frames.txt`) are checked byte for byte by the firmware's serializers (`flipper_app/flock_bridge/tests/unit/test_golden_frames.c`) and the app's parser (`SubGhzGoldenFramesTest`)
- **Toggles** (`RfPattern`): SUBGHZ_SIGNAL, SUBGHZ_FOLLOWING and SUBGHZ_REPLAY (in every preset) are new, SPECTRUM_ANOMALY was removed; HIDDEN_NETWORK (now the only switch of the hidden-network check) and INTERFERENCE off by default. `subGhzFrequencies`, `enableHiddenNetworkRfAnomaly`, `RfProtocolConfig` (older imports with an RF entry still load) and the Flipper sub-GHz scan interval were removed: nothing read them
- **Note**: `enableRfDetection` is off by default and on in PARANOID; it governs only the WiFi-derived analyzer (whose jamming "suspected" / "confirmed" reports share one row per episode, `service/RfAnomalyRows.kt`). Flipper findings, TPMS following included, follow their own pattern toggles only.

**7. SATELLITE** (`monitoring/SatelliteMonitor.kt`, `SatelliteDetermination.kt`; `SatelliteDetectionHandler` maps anomalies)
- **Input**: one evaluation loop over every active SIM (default 5 s, 5-60 s); telephony callbacks, modem / session state and the passive `TRANSPORT_SATELLITE` callback (`SatelliteTransportWatcher.kt`, API 35+) only wake it early. Evidence: registration NTN flag, modem state, network transport, session enabled, network name
- **Detection methods**: unexpected satellite connection (MEDIUM, LOW when the user has satellite service: `DetectionSettings.satelliteServiceExpected`, default from the platform feature), satellite while terrestrial coverage is strong, unknown satellite network (one on a terrestrial band is stored as `STINGRAY_IMSI`), NR-ARFCN outside NTN bands, rapid switching, forced to satellite (`ForcedSatelliteCorrelation`: interference-type cellular finding before attach, GNSS / RF jamming around it, abrupt terrestrial loss, trusted cells seen here within 5 min; 1 sign LOW, jamming alone MEDIUM, 2 HIGH, 3-4 CRITICAL). Each satellite SIM is evaluated on its own (`SatelliteTracker.kt`); only the SIM's own NTN flag confirms a named network (device-level evidence does not). Rows keyed `satellite:<TYPE>:<episode>` in `macAddress`, no `ssid`
- **Thresholds**: the four sliders (unexpected window, minimum terrestrial signal, rapid-switch window and count) are applied by `SatelliteMonitor.applyThresholds`
- **Toggles** (`SatellitePattern`): FORCED_TO_SATELLITE is new; FORCED_HANDOFF, SUSPICIOUS_NTN_PARAMS, TIMING_ANOMALY, DOWNGRADE_TO_SATELLITE were removed (nothing raised them)
- **Not measured**: no RTT, orbit, Doppler or TLE; the satellite heuristics tables were deleted.

### Detection Patterns Database (4 files, originally `DetectionPatterns.kt`)

The pattern database has been split across four files for maintainability:

- **`data/model/DetectionPatterns.kt`** - Core pattern infrastructure: MAC OUI prefixes, BLE service UUIDs, tracker specifications, pre-compiled regex cache, `DeviceTypeInfo` lookup dispatch. This file aggregates patterns from the other three files.
- **`data/model/SsidPatterns.kt`** - WiFi SSID regex patterns: Flock Safety, police tech (Axon, Motorola, L3Harris), forensics (Cellebrite, GrayKey, MSAB XRY, Oxygen), smart home (Ring, Nest, Wyze, Arlo, Eufy, Blink), traffic systems, WiFi Pineapple, retail analytics, hidden cameras.
- **`data/model/BleNamePatterns.kt`** - BLE device name regex patterns: Flock Safety/Raven, police body cameras (Axon, Motorola), police vehicle systems (Whelen CenCom, Federal Signal, SoundOff), forensics tools, all tracker brands, Flipper Zero (all firmware: unleashed, roguemaster, xtreme, momentum), Hak5 tools, SDR tools (HackRF, PortaPack, RTL-SDR), RFID tools (Proxmark, ChameleonMini).
- **`data/model/DeviceTypeInfoEntries.kt`** - Per-device-type descriptions, capabilities, privacy concerns, recommendations, and source URLs. Used by LLM prompts and rule-based analysis.

Additional pattern types in `DetectionPatterns.kt`:
- **Raven service UUIDs** (table in `DetectionPatternsIdentityTables.kt`): 8 BLE service UUIDs for ShotSpotter/Raven gunshot detectors (based on GainSec research): Device Info (0x180a), GPS (0x3100), Power (0x3200), Network (0x3300), Upload Stats (0x3400), Diagnostics (0x3500), and the legacy Health Thermometer (0x1809) and Location/Navigation (0x1819). The standard SIG services are not Raven-specific on their own (`ravenStandardSigServiceUuids`).
- **Tracker specifications**: Detailed profiles for AirTag (Apple, HIGH stalking risk, auto-alerts 8-24h), Tile (Life360, CRITICAL stalking risk - NO auto-alerts), SmartTag (Samsung, MEDIUM risk), generic BLE trackers (Chipolo, Eufy, Pebblebee).

### Threat Scoring (`detection/ThreatScoring.kt`, `detection/ImpactFactors.kt`)

**What stored scores really are**: no stored `threatScore` or `threatLevel` is computed with the formula below. Each protocol sets its own score (BLE / WiFi signatures: a per-pattern constant; WiFi, RF and ultrasonic anomalies: the anomaly type's base score with the monitor's confidence as level; GNSS: confidence mapped to 95/75/50/25; cellular: the IMSI score; satellite: severity base plus context bonuses), and `ThreatScoring.reconcile` then clamps the score into the band of its level on every write. `ImpactFactors` is live only in `AlertPrecisionPolicy` and the UI breakdown. The formula and factor tables below describe `ThreatScoring.calculateThreat`, which has no production caller.

**Formula**: `threat_score = base_likelihood × impact_factor × confidence`

**Impact factors by device type** (0.5-2.0, the table is `ImpactFactors.kt`):
- 2.0: STINGRAY_IMSI, CELLEBRITE_FORENSICS, GRAYKEY_DEVICE, MAN_IN_MIDDLE
- 1.8: GNSS_SPOOFER, GNSS_JAMMER, RF_JAMMER, WIFI_PINEAPPLE
- 1.5-1.9: Hacking tools (FLIPPER_ZERO 1.5, FLIPPER_ZERO_SPAM 1.9, Hak5 tools 1.6-1.8, PROXMARK 1.7); ROGUE_AP 1.7
- 1.5: All trackers (AIRTAG, APPLE_FIND_MY_DEVICE, TILE_TRACKER, SAMSUNG_SMARTTAG, GENERIC_BLE_TRACKER), SURVEILLANCE_VAN, VEHICLE_TPMS
- 1.4: DRONE
- 1.3: HIDDEN_CAMERA, SMART_GLASSES, HIDDEN_TRANSMITTER, PACKET_SNIFFER
- 1.2: FLOCK_SAFETY_CAMERA, LICENSE_PLATE_READER, FACIAL_RECOGNITION, RAVEN_GUNSHOT_DETECTOR, SHOTSPOTTER
- 1.0: BODY_CAMERA, police equipment, CCTV, ULTRASONIC_BEACON, SATELLITE_NTN
- 0.7-0.8: Consumer IoT (Ring, Nest, Wyze, etc. 0.8; AMAZON_SIDEWALK, BLUETOOTH_BEACON, RETAIL_TRACKER 0.7)
- 0.5-0.6: TRAFFIC_SENSOR, TOLL_READER, SPEED_CAMERA, FLEET_VEHICLE, RF_INTERFERENCE

**Confidence adjustments**: +0.3 cross-protocol correlation, +0.2 persistence/multiple indicators, +0.1 high RSSI, -0.5 known false positive, -0.3 single weak indicator, -0.2 common consumer device, -0.3 multipath likely.

**Severity levels**: CRITICAL (90-100), HIGH (70-89), MEDIUM (50-69), LOW (30-49), INFO (0-29).

### Detection Settings & Presets

**DetectionSettings** (`data/DetectionSettings.kt`): User-facing settings with per-protocol pattern enums (CellularPattern, SatellitePattern, BlePattern, WifiPattern, GnssPattern, RfPattern, UltrasonicPattern), per-protocol threshold configs, and global protocol enable/disable flags. Stored via DataStore.

**DetectionConfig** (`detection/config/DetectionConfig.kt`): Newer unified configuration system with `GlobalDetectionSettings`, per-protocol config classes (BleProtocolConfig, WifiProtocolConfig, CellularProtocolConfig, etc.), device type overrides, and import/export.

**ProtectionPreset** (`data/ProtectionPreset.kt`): Four presets with different pattern selections and threshold multipliers:

| Preset | Threshold Multiplier | GNSS Enabled | RF Enabled | Focus |
|--------|---------------------|--------------|------------|-------|
| ESSENTIAL | 1.5x (conservative) | No | No | IMSI catchers, StingRay, body cams, Flock cameras only |
| BALANCED | 1.0x (default) | No | No | All default-enabled patterns |
| PARANOID | 0.7x (sensitive) | Yes | Yes | ALL patterns enabled, maximum sensitivity |
| CUSTOM | User-defined | User-defined | User-defined | User-modified settings |

Sightings before a cell tower is trusted (`trustedCellThreshold`) are floored at the default in every preset: ESSENTIAL 5, BALANCED 5, PARANOID 7. A conservative preset never trusts a cell sooner than the default.

### Detection Display & Settings UI

**Settings flow**: User changes a setting in Settings > Protection (`ui/screens/settings/ProtectionScreen.kt`: preset, per-sensor switch and sensitivity) or on a sensor's page, Protection > sensor (`ProtectionSensorScreen.kt`, `Route.ProtectionSensor`, which hosts the pattern toggles and every threshold slider) → `ProtectionViewModel` / `DetectionSettingsViewModel` → `DetectionSettingsRepository` (multi-process DataStore). The `:scanning` process reads the same DataStore file directly: `ScanningService.startSettingsCollectors()` (`service/ServiceSettingsCollectors.kt`) collects `detectionSettingsRepository.settings` and pushes changes into the detectors. Settings do not travel over the Messenger IPC.

**Threshold sliders**: the collector calls `applyThresholds(...)` on `BleDetectionHandler`, `WifiDetectionHandler`, `RogueWifiMonitor`, `CellularMonitor`, `GnssSatelliteMonitor`, `RfSignalAnalyzer`, `UltrasonicDetector` and `SatelliteMonitor`. Known gap: the cellular "Anomaly Cooldown" (`minAnomalyIntervalMs`) is the handler's report rate limit, not a monitor threshold. `detection/config/ThresholdMapping.kt` converts slider values to detector thresholds relative to the slider's own default (additive for dBm/dB/Hz, proportional for durations/counts), so default sliders reproduce the built-in constants exactly. A new slider needs a mapping there plus a use in the detector, otherwise it is saved but has no effect.

**Protection and sensor pages** (the tabbed `DetectionSettingsScreen` is gone; `detection_settings` opens Protection): Protection lists `PresetOptionCard`s and one `SensorSettingsRow` per sensor (switch, `SensitivitySlider` on the primary threshold, quiet trackers on Bluetooth LE, link "Which devices to look for"). The sensor page (`Route.ProtectionSensor`: header switch, Help, overflow "Alerts by device type" / "Reset to defaults") draws the sensor's `*SettingsContent` (`DetectionSettingsBleWifi.kt`, `DetectionSettingsWifi.kt`, `DetectionSettingsCellularSatellite.kt`, `DetectionSettingsGnssRfUltrasonic.kt`) with a `DetectionCategoryCard`: "X of Y patterns on", pattern toggles with descriptions (pattern id in advanced mode), threshold sliders (expanded in advanced mode), reset-to-defaults (confirmed).

**Main detection display** (bottom-bar tabs, see Navigation):

| Surface | Files | Content |
|---|---|---|
| Home | `HomeScreen.kt`, `HomeStatusHero.kt`, `HomeSensorGrid.kt`, `HomeTechnicalDetails.kt`, state `HomeFeatureState.kt` / `HomeFeatureFlows.kt` | Status hero (the only scan control, severity chips, system items such as mic refused / DB unavailable / Shannon), "Needs attention" (24 h, cap 5), sensor tiles (`SensorTile`, Paused shown), "More" (Flipper, Bug sweep, Route sweep); advanced: Technical details with every subsystem status, recent errors, battery, `ServiceFlags`, raw `HomeUiState` fallback. Collects only `MainViewModel.homeState` |
| Detections | `DetectionsScreen.kt`, `DetectionsFilterBar.kt`, `DetectionsList.kt` | Search, chip filters (`ToggleFilterChip` / `DropdownFilterChip`: needs review, min threat, sensor, time range, FP / baseline hiding, device types), Linked patterns button with badge, sort menu, overflow "All filters" (`FilterBottomSheet.kt`), date-grouped `SwipeableDetectionRow` list (swipe right = reviewed, left = safe, snackbar undo); list order stays stable (`StableListOrder.kt`) |
| Detection detail | `DetectionDetailRoute.kt` (state, dialogs, share/export intents) + `DetectionDetailScreen.kt` (stateless) + section files | Header (plain title, badge, severity word, meaning), key facts, "What to do" (`ThreatAdvice.plainSteps`, with Find it / This is mine / network settings), "Why we think so", map or places, "What your phone picked up", AI analysis, Remote ID / reliability; advanced mode adds "Why it was flagged" (`DetectionFlagReasons.kt`), "Evidence", the rule-based insight and UWB (simple mode has UWB in the expander), "Location, timeline and raw data" (collapsed by default in both modes), Technical details (every `Detection` column, raw hex, heuristics, score breakdown, enriched data with every key via `EnrichedDataAdvanced.kt`, all related detections up to `DETAIL_RELATED_LIMIT`), sticky "It's fine" / "Concerning" bar. Per-id state: `MainViewModel.detectionDetailState(id)` (`MainViewModelDetail.kt`) |
| Nearby | `NearbyDevicesScreen.kt`, `NearbyRows.kt`, `NearbyDeviceRow.kt` | `CountSegmentedRow` Bluetooth / Wi-Fi / Cell in first-seen order with "Hold list"; advanced adds per-row raw fields (UUIDs, manufacturer data hex, tx power, connectable, address type, Wi-Fi frequency / width / capabilities). GNSS / Audio / Sat content lives on the sensor screens |
| Map | `MapScreen.kt`, `MapSheets.kt`, `MapMarkerLayer.kt` | Clustered markers by threat level (OSMDroid); marker sheet opens the detail; advanced adds raw enum names to titles and every detection field in the sheet |
| Sensor screens | `ui/components/sensor/SensorScreen.kt` + `CellularSensorScreen.kt`, `WifiSecurityScreen.kt`, `BluetoothSensorScreen.kt`, `SatelliteDetectionScreen.kt` (+ `GnssSensorTab.kt`), `UltrasonicDetectionScreen.kt`, `RfDetectionScreen.kt` (+ `FlipperSensorTab.kt`) | One template: header status + On/Off, alert banner, Connected now, Last 24 hours, lists / `SensorAnomalyCard`s, explainer; advanced: Technical details (collapsed by default, ending in `RawFieldsSection`) and Sensor diagnostics. Opened from the Home sensor tiles |
| Cell history | `CellInfoScreen.kt`, `ui/screens/cellhistory/` | Cell info (serving + neighbours per SIM), Tower timeline (search, chips, map synced with a paged list), Tower detail |
| Settings | `ui/screens/settings/` (hub, search, Protection, sensor pages, Developer, Background scanning, Automation, ESP32) + the restyled pages (`SecuritySettings*.kt`, `NukeSettingsScreen.kt` / `NukeTriggerSections.kt` / `DangerZonePicker.kt`, `PrivacySettings*.kt`, `NotificationSettings*.kt`, `AlertCustomizationScreen.kt`, `AiSettings*.kt`, `AllDetections*.kt`) | Hub with search and live subtitles (ARMED flag on Emergency wipe); Protection presets + per-sensor switch / sensitivity / quiet trackers; threshold sliders on the sensor pages; destructive actions behind `ConfirmDialog`; emergency wipe configured before arming, danger zones picked on a map; one Technical details section per page in advanced mode |

**Broadcast intents** for automation (Tasker/Automate integration). The minimum threat level and "Include location" apply to every one of them (`meetsMinThreatLevel`, `putPosition` in `service/DetectionProcessor.kt`):
- `com.flockyou.DETECTION` - BLE/WiFi device
- `com.flockyou.CELLULAR_ANOMALY` - IMSI catcher/cell anomaly
- `com.flockyou.SATELLITE_ANOMALY` - NTN/satellite threat
- `com.flockyou.WIFI_ANOMALY` - Evil twin/deauth
- `com.flockyou.RF_ANOMALY` - Jammer/drone
- `com.flockyou.ULTRASONIC` - Ultrasonic beacon
- `com.flockyou.GNSS_ANOMALY` - GNSS spoofing / jamming
- `com.flockyou.SHANNON_SDM_ANOMALY` - modem signalling (OEM builds with Shannon diagnostics)

### LLM Assessment System (`ai/`)

**Engine fallback chain** (`LlmEngineManager`): User selection → AUTO mode → Gemini Nano → local model (MediaPipe or LiteRT-LM) → Rule-based.

**Phones without AICore** (e.g. GrapheneOS / ChaOS without Google Play services) have no Gemini Nano: the Gemma model (MediaPipe) or the rule-based engine is the backend. The UI never calls AICore or Gemini Nano missing or broken and never asks for a Play services update there: Gemini Nano is not offered or listed without AICore, and the wording comes from `ai/AiBackendPresentation.kt` (`aiBackendLabel`, e.g. "Automatic: Gemma (on-device)"; `geminiNanoUnavailableMessage` suggests updating Play services only when Play services is installed).

| Engine | Requirements | Format | Speed |
|--------|-------------|--------|-------|
| Gemini Nano | Pixel 8+, Android 14+, AICore | ML Kit managed | Best quality, NPU |
| MediaPipe (Gemma 1B/2B) | Most devices | `.task` or `.bin` (NOT raw GGUF) | Good, CPU/GPU |
| LiteRT-LM (Gemma 3 1B, Gemma 3n E2B, Gemma 4 E2B/E4B) | 64-bit devices, no Play services needed | `.litertlm` (AI Edge Gallery format) | Same engine slot as MediaPipe; the file extension picks the runtime |
| Rule-Based | Always available | DeviceTypeProfileRegistry | <10ms, no model |

**Analysis flow** (`DetectionAnalyzer.analyzeProgressively()` - split across `DetectionAnalyzer.kt`, `PatternAnalyzer.kt`, `AnalysisHelpers.kt`):
1. Check cache → instant return if hit
2. Emit rule-based result immediately (<10ms) via `DescriptionGenerator`
3. Launch LLM analysis in background
4. Cross-detection patterns analyzed by `PatternAnalyzer` (coordinated surveillance, following, clustering)
5. Contextual insights gathered by `AnalysisHelpers`
6. Emit LLM result when complete

**Enriched heuristics**: Handlers provide structured data to LLM prompts via `EnrichedDetectorData` (e.g., IMSI catcher score, encryption downgrade chain, C/N0 uniformity analysis, tracker sighting history). Cached with detection ID in `EnrichedDataCache` (per process) and stored in the encrypted `detector_readings` table, because they are measured in `:scanning` and used in the UI process. Pass them as `readings` to `handleDetection(...)`, or put them in the cache before `insertDetectionWithAnalysis(...)`; readers in the UI process use `enrichedDataCache.load(id)`. A new `EnrichedDetectorData` subclass needs an entry in `DetectorReadingsCodec.KINDS`. BLE readings are built in `detection/handler/BleReadings.kt`, RF readings in `service/RfReadings.kt`; both keep the false-positive estimate the detection has without them.

**False positive analysis** (`FalsePositiveAnalyzer`): Multi-layer FP detection using known safe areas, time-of-day context, and LLM-enhanced compact prompts. Batch-processed via `BackgroundAnalysisWorker` (periodic, every 45 minutes; default batch 15 detections, 5-25).

**Cross-domain correlation** (`CrossDomainAnalyzer`; each rule sets `combinedThreatLevel` itself, there is no per-type severity multiplier):
- IMSI Catcher Combo (CRITICAL): Cell anomaly + GNSS spoofing within 5 min
- Following Pattern (HIGH): Same device at 3+ locations
- Coordinated Surveillance (CRITICAL/HIGH when a member is HIGH by itself, else MEDIUM): Multiple protocols within 100m and 10 min
- Tracker Network (MEDIUM): Multiple trackers from same manufacturer
- Timing Correlation (HIGH when a member is HIGH, else MEDIUM)
- Spatial Clustering (HIGH): 3+ devices within 200m
- Broadband Jamming (MEDIUM/HIGH, never above HIGH; `BroadbandJammingRule.kt`): jamming in two of sub-GHz / WiFi / GNSS, or one plus supporting evidence, within 5 min. A GNSS loss without interference evidence (`GNSS_SIGNAL_LOSS`), a 2G downgrade and a neighbour collapse are supporting only, never a band. A Flipper held carrier is a band only once HIGH (a single MEDIUM carrier is a handheld radio as often as a jammer); the noise-floor row from MEDIUM

**Prompt system** (4 template files, chosen by `PromptSelector`): `PromptTemplates` (single-detection full prompts + data classes), `EnrichedPromptTemplates` (detector-specific enriched prompts), `BatchPromptTemplates` (multi-detection pattern prompts), `CompactPromptTemplates` (50-70% smaller for smaller models). `DescriptionGenerator` provides rule-based fallback descriptions. Input sanitization strips prompt injection markers like `<start_of_turn>`, `[INST]`.

### Debug & Test Mode (`testmode/`)

**TestModeOrchestrator**: Manages test scenarios and writes their detections to the repository (see "How scenarios run"; only the cellular and GNSS parts use production detectors).

**Test scenarios** (`testmode/TestScenario.kt`): Tracker Following, Cell Site Simulator (StingRay), GPS Spoofing, Surveillance Camera Network, Ultrasonic Tracking Beacon, High Threat Environment, Normal Environment (for FP testing), Drone Surveillance, Camera Glasses & Other ALPR, Vehicle Tail (TPMS).

**How scenarios run**: `TestModeOrchestrator` runs in the UI process and writes detections for the scenario's mock devices straight to the repository; `testmode/TestModeClassifier.kt` types each mock with the real signature database. It does not go through `ScanningService`. Cellular and GNSS scenarios run through production detectors in the UI process: `CellularTestFeed` feeds the scenario cells to a separate `CellularMonitor` (replay session, no listener, no DB) and `CellularDetectionHandler.evaluateAnomaly`, `GnssTestFeed` feeds the scenario skies to `GnssSatelliteMonitor.processSatelliteFrame` without starting it; nothing is stored unless the real detector reports. Signal-spike and rapid-switch cell scenarios step 10 s at a time with one cell, so they may not fire. Rows carry `[TEST_MODE` at the start of `matchedPatterns`. Config: `TestModeConfig(enabled, activeScenarioId, dataEmissionIntervalMs=3000)`.

**Scan capture & replay** (`capture/`, `docs/SCAN_CAPTURE_FORMAT.md`): the path that does exercise the real pipeline. A user-started recorder in the `:scanning` process writes raw scanner inputs (BLE, WiFi, cell snapshots, location; GNSS and ultrasonic summaries record-only) to a gzip JSONL capture, redacted by default. Replay feeds a capture through the real BLE/WiFi/cellular handlers and `handleDetection`; replayed rows carry `"[TEST_MODE,REPLAY]"` as the first `matchedPatterns` element. JVM regression: `CaptureRegressionHarness.runFixture("capture-fixtures/<file>")` with fixtures in `app/src/test/resources/capture-fixtures/` (`captures/` is git-ignored).

### Detection Deduplication (`detection/DetectionDeduplicator.kt`)

Multi-level matching (priority order): MAC exact match → Service UUID Jaccard similarity (≥0.5) → Composite key hash (deviceType+protocol+manufacturer+MAC OUI) → Location+type proximity (10m, Haversine) → SSID fuzzy match (Levenshtein ≥85%). Rapid detection throttle: 5-second window prevents UI flooding.

**BLE randomized MAC handling**: Generates stable identifier from service UUIDs + manufacturer data pattern + device name + advertising payload hash. Detects randomized MACs via locally administered bit check.

## Adding a New Detection

### Required Changes (in order)

1. **`data/model/Detection.kt`** - Add `DeviceType` enum value (SCREAMING_SNAKE_CASE, descriptive displayName, emoji). Add `DetectionMethod` enum value if a new detection method is needed.

2. **`detection/ImpactFactors.kt`** - Add the impact factor to the `factors` map. It is the single source used by `ThreatScoring` and `Detection`; `ImpactFactorsTest` fails when a `DeviceType` has no entry.

3. **Detection patterns** - Add pattern(s) to the appropriate split file:
   - SSID regex → `data/model/SsidPatterns.kt`
   - BLE name regex → `data/model/BleNamePatterns.kt`
   - MAC OUI prefix → `data/model/DetectionPatternsIdentityTables.kt` or `DetectionPatternsVendorOuis.kt` (`MacPrefix` with `AA:BB:CC` format)
   - BLE service UUIDs → `data/model/DetectionPatterns.kt` / `DetectionPatternsIdentityTables.kt`; company-ID and member-UUID signatures → `data/model/VendorBleSignatures.kt`
   - `DeviceTypeInfo` entry → `data/model/DeviceTypeInfoEntries.kt` (description, capabilities, privacy concerns, recommendations, source URLs)

4. **Handler or monitor file** (if custom logic needed beyond pattern matching) - Add detection logic in the detector that owns the protocol (BLE/WiFi handlers; `service/CellularMonitor*.kt`, `monitoring/GnssSatelliteMonitor*.kt` + `detection/gnss/`, `service/Ultrasonic*.kt`, `service/RfSignalAnalyzer.kt` / `scanner/flipper/`, `monitoring/Satellite*.kt`). Prompt text belongs in `ai/` (`PromptTemplates`, `EnrichedPromptTemplates`), not in the handler. Map the new type to its toggle in `service/DetectionSettingsGate.kt`.

5. **`ui/components/ThemeExtensions.kt`** - Add icon mapping if custom icon needed (emoji from DeviceType is used by default). For list display customization, see `ui/components/DetectionRow.kt` / `DetectionRowModel.kt`.

6. **Tests** - Pattern regex positive/negative test cases, impact factor existence test.

### Connecting to Settings

New patterns are automatically available in the settings UI when added to the appropriate pattern enum in `DetectionSettings.kt`:
- Add to `BlePattern`, `WifiPattern`, `CellularPattern`, `GnssPattern`, `RfPattern`, `UltrasonicPattern`, or `SatellitePattern` enum
- Set `displayName` and `defaultEnabled` on the enum value
- The `DetectionCategoryCard` UI will automatically render the toggle
- Update `ProtectionPreset.kt` to include/exclude the pattern from each preset (ESSENTIAL, BALANCED, PARANOID)
- Threshold changes: add fields to the protocol's threshold data class (e.g., `BleThresholds`, `WifiThresholds`)

### LLM Assessment Integration

Add a `DeviceTypeInfo` entry in `data/model/DeviceTypeInfoEntries.kt` with: description (what the device is), capabilities (what it can do), privacyConcerns (data collection, retention, access), recommendations (how to verify, what to do), and realWorldSources (URLs). This info is included in LLM prompts by the `ai/` prompt templates.

For enriched heuristic data: add fields to the appropriate `EnrichedDetectorData` subclass and populate them where the detector builds the detection. The `DetectionAnalyzer` will automatically include enriched data in prompts when available.

### Debug & Testing

1. Add a test scenario in `testmode/TestScenario.kt` with mock scan data for the new device
2. Verify the pipeline end-to-end with a capture: record or hand-build a capture fixture and run it through `CaptureRegressionHarness` (JVM) or replay it from the test-mode screen (device). Test-mode scenarios only check classification and display
3. Write unit tests for pattern matching (positive matches AND negative matches to avoid false positives)
4. Verify threat scoring produces appropriate severity for the device type

### Feasibility Research

Before adding a detection, research and document:
- **Technical signatures**: What identifiable patterns does the device emit? (SSID, BLE name, service UUIDs, MAC OUI prefix, advertising behavior)
- **Source verification**: IEEE OUI lookup (standards-oui.ieee.org), MAC lookup (maclookup.app), Bluetooth SIG assigned numbers, FCC ID search (fccid.io), nRF Connect for BLE reverse engineering
- **Surveillance context**: DeFlock (deflock.me), EFF IMSI catcher info, ACLU StingRay tracking
- **False positive risk**: How unique are the patterns? Could they match consumer devices? Test with broad regex and refine.
- **Impact factor justification**: Devices that intercept communications (2.0) vs. record (1.2-1.3) vs. observe (0.8) vs. infrastructure (0.5-0.6)
- **Privilege requirements**: Does detection need system/OEM capabilities (real MACs, continuous scanning, IMEI/IMSI)?

### Pattern Regex Quick Reference

```regex
(?i)               # Case-insensitive
^pattern           # Starts with
[_-]?              # Optional separator
.*                 # Any characters
[0-9a-fA-F]+       # Hex characters
(foo|bar)          # Alternatives
```

Common: `(?i)^device[_-]?name.*` (prefix match), `(?i)^(variant1|variant2)[_-]?.*` (multi-variant)

## Making Changes (Decision Tree)

**Adding a new device type?**
1. `data/model/Detection.kt` - add `DeviceType` enum value
2. `detection/ImpactFactors.kt` - add impact factor
3. Pattern file(s): `SsidPatterns.kt` and/or `BleNamePatterns.kt` and/or `DetectionPatternsIdentityTables.kt` / `DetectionPatternsVendorOuis.kt` (OUI/UUID)
4. `data/model/DeviceTypeInfoEntries.kt` - add `DeviceTypeInfo` entry
5. Handler or monitor file if custom logic needed (e.g., `BleDetectionHandler.kt`, `service/RogueWifiMonitor.kt`); toggle mapping in `service/DetectionSettingsGate.kt`
6. `ui/components/ThemeExtensions.kt` - add icon if needed
7. `data/DetectionSettings.kt` - add to pattern enum, `data/ProtectionPreset.kt` - add to presets
8. Tests: pattern regex, impact factor, handler logic; tests call the production code (pure rule objects, the real monitor), never a copy of the rule

**Tuning detection thresholds?**
- Global thresholds: `detection/config/DetectionConstants.kt` (centralized constants for all 7 protocols)
- Per-protocol config: `detection/config/DetectionConfig.kt`
- User-facing threshold sliders: `data/DetectionSettings.kt` (threshold data classes)
- Preset multipliers: `data/ProtectionPreset.kt`

**Adding UI components?**
- Theme helpers (colors, icons): `ui/components/ThemeExtensions.kt`
- Scanning status indicators: `ui/components/StatusComponents.kt`
- Detection list row: `ui/components/DetectionRow.kt` (+ `DetectionRowModel.kt`); labelled values: `KeyValueRow.kt`; advanced-only data: `TechnicalDetailsSection.kt` + `RawFieldsSection.kt`
- Swipe behavior: `ui/components/SwipeableDetectionRow.kt`; filter chips: `FilterChipMenu.kt`; segmented counts: `CountSegmentedRow.kt`; bottom bar: `ui/navigation/FlockBottomBar.kt`
- Accessibility: `ui/components/Accessibility.kt` (`headingSemantics`, `accessibleClickable`, `accessibleToggleable`, `stateDescriptionSemantics`, `expandableSemantics`, `minTouchTarget`, `swipeActionsSemantics`, spoken signal / level / count text); test tags for benchmarks and UI tests: `UiTestTags.kt`
- Generic composables (empty state, section header): `ui/components/CommonComponents.kt`; settings rows: `SettingsRows.kt` (incl. `SettingsNavRow`), `SliderRow.kt`, `ui/components/settings/` (`SensorSettingsRow`, `SettingsLinkRow`, `SensitivitySlider`, `PresetOptionCard`, `SettingsSearchField`, `SettingsFooter`)

**Changing main screen behavior?**
- Tabs, bottom bar, routes, deep links: `ui/navigation/AppNavHost.kt`, `MainTabsScaffold.kt`, `FlockBottomBar.kt`, `Route.kt`
- Home tab: `ui/screens/HomeScreen.kt` (+ `HomeStatusHero.kt`, `HomeSensorGrid.kt`, `HomeTechnicalDetails.kt`; state in `HomeFeatureState.kt` / `HomeFeatureFlows.kt`)
- Detections tab: `ui/screens/DetectionsScreen.kt` (+ `DetectionsFilterBar.kt`, `DetectionsList.kt`, group header / order pill in `MainScreenHistoryList.kt`); full filter sheet: `FilterBottomSheet.kt`
- Detection detail (full screen): `ui/screens/DetectionDetailRoute.kt` (state, dialogs, intents) + `DetectionDetailScreen.kt` (layout) + `Detection*Section.kt` / `DetectionFlagReasons.kt` / `DetectionEvidence.kt`; per-id state in `MainViewModelDetail.kt`
- Nearby tab: `ui/screens/NearbyDevicesScreen.kt` (+ `NearbyRows.kt`, `NearbyDeviceRow.kt`)
- Map tab: `ui/screens/MapScreen.kt`, sheets in `MapSheets.kt`
- Sensor screens: scaffold and shared sensor cards in `ui/components/sensor/`; per sensor the `*SensorScreen.kt` / `*DetectionScreen.kt`, `*SensorSections.kt` and `*SensorTechnical.kt` files (Flipper content: `FlipperSensorTab.kt` + `MainScreenFlipper*.kt`)
- Dialogs: `ui/screens/MainScreenDialogs.kt`

**Adding a sensor screen section?**
- Reuse `ui/components/sensor/` (`sensorSection(key, contentType)`, `SensorHeroCard`, `SensorHistoryStrip`, `SensorAnomalyCard`, `SensorExplainerCard`, `SensorDiagnosticsSection`, `ObservationMap`, icons in `SensorIcons.kt`)
- Simple-mode card in the sensor's `*SensorSections.kt`; advanced-only rows in its `*SensorTechnical.kt` inside a `TechnicalDetailsSection` ending in `RawFieldsSection`
- New data: add it to the sensor's slice in `MainFeatureState.kt` / `MainFeatureFlows.kt` (built off the main thread); a new service stream needs an IPC key (`ScanningServiceIpc.kt`, `ScanningServiceBroadcaster.kt`, `ScanningServiceConnection.kt`) and a collector in `MainViewModelSensors.kt`
- Design card: `design-system/src/cards/pattern-sensor.html` / `component-sensor-anomaly-card.html`

**Adding a setting?**
1. Put it on the page that owns it (`ui/screens/settings/` or the existing page of its hub row; a detection threshold goes on the sensor page, `Route.ProtectionSensor`, with a mapping in `detection/config/ThresholdMapping.kt`). Rows from `SettingsRows.kt` / `ui/components/settings/`; switches move at once; sliders save on release (`SliderRow`, `SensitivitySlider`)
2. Store it in a `multiProcessPreferencesDataStore`; never show a secret (PIN, hash, salt, token), only set / not set
3. Add a `SettingsSearchEntry` in `ui/screens/settings/SettingsSearchIndex.kt` (title, breadcrumb, keywords, route; `advancedOnly` if it is advanced-only) and extend `SettingsSearchIndexTest`
4. Destructive (deletes, wipes, replaces, stops): ask with `ConfirmDialog` (title is the question, message the consequence, confirm label the verb, `destructive = true`)
5. Advanced-only fields go in the page's one `TechnicalDetailsSection`, ending in `RawFieldsSection`
6. A new page: a `Route` (+ `legacyName`, `isEnabled()` for its OEM flag), a `composable<>` in `AppNavHost.kt`, a hub row in `SettingsHubSummary.kt` (subtitle built there, unit-tested), a search entry, a card update in `design-system/src/cards/pattern-settings.html`

**Cell history (timeline, tower detail, sightings)?**
- Data: recording in `service/CellularMonitorCellInfo.kt` (+ `CellSightingPolicy.kt`); sightings are stored in `cell_sightings` (`data/repository/CellSighting.kt`); the view models in `ui/screens/cellhistory/` read live events and towers from `ScanningServiceConnection`, and the tower detail reads the stored sightings from the database
- UI: `ui/screens/cellhistory/` (timeline, filters, list, map pane, tower detail); Cell info page `CellInfoScreen.kt` + `CellInfoFormat.kt`

**Changing ViewModel logic?**
- Core state/lifecycle: `ui/screens/MainViewModel.kt`
- Filter/sort logic: `ui/screens/MainViewModelFilters.kt`
- Settings mutations: `ui/screens/SettingsViewModel.kt`
- Flipper connection: `ui/screens/MainViewModelFlipper.kt`
- AI analysis/debug: `ui/screens/MainViewModelDebug.kt`

**Changing service behavior?**
- Service lifecycle/scan loop: `service/ScanningService.kt`
- IPC broadcasting: `service/ScanningServiceBroadcaster.kt`
- Subsystem start/stop: `service/SubsystemManager.kt`
- Detection processing/alerts: `service/DetectionProcessor.kt`
- Cross-process state: `service/ScanningServiceState.kt`
- IPC protocol constants: `service/ScanningServiceIpc.kt`; client connection (UI process): `service/ScanningServiceConnection.kt`
- BLE/WiFi scan-result processing: `service/ScanningServiceScanResults.kt`; WiFi scan pacing: `service/WifiScanController.kt`
- Watchdog/health: `service/ScanningServiceHealth.kt`; wake lock, notification, service type: `service/ScanningServicePlatform.kt`
- Settings pushed into detectors: `service/ServiceSettingsCollectors.kt`
- Scan loop body (BLE burst timing, per-cycle cleanup): `service/ScanningServiceScanLoop.kt`
- New feature needing create/destroy wiring in the service: `service/ScanningServiceFeatureHooks.kt` (add to the existing hook functions, not to `onCreate`/`onDestroy`)

**Changing LLM prompts?**
- Single-detection prompts: `ai/PromptTemplates.kt`
- Enriched (detector-specific) prompts: `ai/EnrichedPromptTemplates.kt`
- Multi-detection/batch prompts: `ai/BatchPromptTemplates.kt`
- Compact prompts (smaller models): `ai/CompactPromptTemplates.kt`
- Rule-based fallback descriptions: `ai/DescriptionGenerator.kt`

**Adding a new SSID pattern?** -> `data/model/SsidPatterns.kt`
**Adding a new BLE name pattern?** -> `data/model/BleNamePatterns.kt`
**Adding a MAC OUI prefix or service UUID?** -> `data/model/DetectionPatternsIdentityTables.kt` / `DetectionPatternsVendorOuis.kt` (tables behind `DetectionPatterns`)
**Changing an impact factor?** -> `detection/ImpactFactors.kt`
**Changing raw-frame WiFi capture (monitor mode, ESP32 boards)?** -> `scanner/monitor/`, `scanner/esp/`, `service/WifiMonitorSubsystem.kt`, `service/EspSnifferSubsystem.kt`; change the contract documents (`docs/WIFI_MONITOR_DAEMON.md`, `docs/ESP32_SNIFFER_PROTOCOL.md`) together with the code
**Changing Shannon modem diagnostics?** -> `shannon/`, `oem/SHANNON_INTEGRATION.md`
**Shannon on/off?** -> user switch `DetectionSettings.enableShannonDiagnostics` (default on, in no preset; Protection > Cellular, shown only when `ShannonSwitchPolicy.switchVisible`). `startShannonDiagMonitoring` asks `ShannonSwitchPolicy.decide` every time; switched off reads `ShannonStatusReport.State.USER_OFF` / `SubsystemStatus.Disabled`. The service does not open the node before the switch has been read from DataStore.
**Changing what Quiet trackers hides?** -> `data/QuietTrackerPolicy.kt` (rule), `service/QuietTrackerGate.kt` (alert gate)
**Adding device info for LLM context?** -> `data/model/DeviceTypeInfoEntries.kt`

## Shipping Changes

- **Always ship requested work**: when Max asks for a change in this repo, commit, push, open the PR, merge it once CI passes, and release. Do not stop to ask at any of these steps; say what is being done.
- Never merge with a failing check. Re-run a job that failed on a download error.
- Replace the workflow's default release text with real notes: what changed, what was checked on a device and what was not.
- Still ask first before force pushes, deleting releases or branches, changing repo settings, merging other people's PRs, or lowering a detection threshold.

## Key Constraints

- **File size invariant**: No file should exceed ~1,500 lines. Most should be under 800. When a file grows beyond this, split it along responsibility boundaries using extension functions to maintain access to parent class state. See the Architecture section for split file conventions.
- **Privacy invariant**: Never add code that sends data off-device. No telemetry, no cloud APIs, no analytics. The WiFi presence check is the single deliberate exception in which the phone emits a frame: owner-approved, gated, one fixed frame with no detection data in it. It is not a precedent for any other transmission. The self-updater (`update/`, sideload and OEM) only downloads: automatic checks are off by default, requests carry no identifiers and follow the Tor setting. Keep it that way, and never make it offer a release whose `update-sideload.json` does not say `"signing": "permanent"`.
- **Privilege awareness**: Code must handle all three privilege modes (sideload/system/OEM). Use `PrivilegeMode` for capability branching (`ScannerFactory` only for the BLE scanner).
- **ProGuard rules** (`app/proguard-rules.pro`): Uses conservative `-keepnames` for the entire app package, and keeps all field names (`-keepclassmembers ... <fields>`) and enum members for Gson. Add keep rules for any new classes involved in serialization, reflection, or IPC.
- **Database migrations**: Room DB is SQLCipher-encrypted. Schema changes require proper migration handling. Room does not fall back to a destructive rebuild on upgrade (only on downgrade, and from the pre-migration versions 1 and 2). Bumping `FlockYouDatabase.SCHEMA_VERSION` requires a migration in `ALL_MIGRATIONS`; without one the app cannot open the database. `DatabaseMigrationCoverageTest` enforces this. Current schema: version 16 (`wifi_place_sightings`, `WifiPlaceSightingMigration`; 15 added `tracker_sightings`, `TrackerSightingMigration.MIGRATION_14_15`; 14 the active-probe run tables; 13 `cell_sightings`; 12 `drone_flights`).
- **Cell sightings** (`cell_sightings`, `data/repository/CellSighting.kt`): one row per recorded sighting (`recordSightingIfDue`), holding the user's position, never a tower position. At most 500 per cell and 20,000 overall (trimmed on write), nothing written in ephemeral mode, never exported and the cell is not logged. The position columns (latitude, longitude, accuracyM) are written only while `PrivacySettings.storeLocationWithDetections` is on (`CellularMonitor.storeLocation`, set at start-up and by the privacy collector, false until the setting has been read); rows already stored are not rewritten when the setting changes, the same as stored detections. The same flag gates the position columns of `seen_cell_towers` and `cellular_events` (`seenCellTowerToEntity` / `cellularEventToEntity` in `service/CellularMonitorPersistence.kt`; display only, nothing in the analysis reads them back). `trusted_cells.locationsJson` is deliberately stored regardless of the setting: it is the baseline of `isInFamiliarArea()` / `countNearbyTrustedCells()`, and dropping it would stop `UNKNOWN_CELL_FAMILIAR_AREA` from scoring after a restart. Deleted by `DetectionRepository.deleteAllDetections` / `deleteOldDetections` (clear history, quick wipe, screen-lock purge, `DataRetentionWorker`), by the cellular history clear (`CellularMonitor.clearHistory` / `clearPersistedData`, `clearStoredCellSightings` in `service/ServiceDataPurge.kt`) and with the database file on nuke. Written by `:scanning`, read by the UI through Room's multi-instance invalidation; nothing is restored into `CellularMonitor`, so the trusted-cell baseline does not depend on it. A new purge path must delete this table too.
- **Tracker and WiFi place sightings** (`tracker_sightings`, `wifi_place_sightings`): where the user was, like `cell_sightings`. Encrypted DB only, never exported, nothing written in ephemeral mode (nor during a capture replay for trackers), no position (WiFi: no row) while "store location with detections" is off. Both are deleted with the detection history (`DetectionRepository.deleteAllDetections` / `deleteOldDetections`, and `clearTrackerSightingHistory` / `clearWifiPlaceSightings` in `service/ServiceDataPurge.kt` on every purge path) and capped by age (trackers 24 h, places 30 days) and row count. Tracker sightings are also deleted when Consumer trackers is switched off, and a retention period under 24 h prunes the in-memory ledger too. Every wipe announces `TrackerHistoryWipeSignal` (package-local broadcast) so both processes drop their copy: the service's ledger and the Flipper link's address tracker / unwanted-tracking detector (main process, at most 4 h).
- **ThreatLevel comparisons**: the enum is declared `CRITICAL, HIGH, MEDIUM, LOW, INFO`, so `ordinal` and `compareTo` run backwards. Always compare and sort with `ThreatLevel.severity` (INFO = 0 … CRITICAL = 4), e.g. `a.severity >= ThreatLevel.HIGH.severity`, `sortedByDescending { it.threatLevel.severity }`.
- **DataStore is multi-process**: the UI and the `:scanning` service are separate processes. Declare every preferences store with `by multiProcessPreferencesDataStore(name = "...")` (`data/MultiProcessDataStore.kt`), never the stock `preferencesDataStore`; a single-process store caches per process and the other process never sees the change. The same goes for SharedPreferences: do not put a value that both processes write into a SharedPreferences file (`flockyou_prefs` is UI-process only; the service flags are in `service/ServiceRunFlags.kt`).
- **UI performance rules**: use `collectAsStateWithLifecycle` only (never `collectAsState`). Screens collect only their feature slice (`MainViewModel.scanStatusState`, `detectionListState`, `cellularState`, ...), not the whole `uiState`. No filtering or sorting in composition: do it in the ViewModel on `Dispatchers.Default` (`MainFeatureFlows.kt`). Every lazy list item gets a stable `key` and a `contentType`; no `hiltViewModel()` inside a lazy item. Infinite animations run only while active (`rememberPulse` / `rememberSweepDegrees` in `ui/components/Motion.kt`) and are read only in `graphicsLayer {}` / `drawBehind {}`. Sliders keep local state and persist in `onValueChangeFinished`. There is a single Advanced mode setting: read it with `LocalAdvancedMode.current` in composables, stored as `DetectionSettingsRepository.advancedMode`.
- **No colour literals in `ui/`**: no `Color(0x...)`, `Color.White` / `Black` / `Gray` / ..., `Color.rgb` / `argb` or `parseColor` in UI code; use `FlockTheme.colors`, `MaterialTheme.colorScheme` or the severity helpers (`Color.Transparent` / `Unspecified` are allowed). Enforced by `NoColorLiteralsInUiTest` (`app/src/test/java/com/flockyou/ui/theme/`); the only excluded file is the generated `ui/theme/DesignTokens.kt`.
- **Accessibility baseline**: clickable rows and controls carry a `Role` and an action label (`accessibleClickable`); a row with a switch is one `accessibleToggleable` node with `onCheckedChange = null` on the inner `Switch`; state shown by colour or icon has a state description (`stateDescriptionSemantics`, `expandableSemantics`); touch targets at least 48dp (`minTouchTarget`, `FlockTheme.sizes.touchTarget`); section titles are headings (`headingSemantics`, `SectionHeader`); swipe-only actions are also TalkBack custom actions (`swipeActionsSemantics`); colour is never the only signal (severity = colour + glyph + word). Helpers live in `ui/components/Accessibility.kt`; their spoken text is unit-tested (`AccessibilityTextTest`, `CoreComponentSemanticsTest`, `SensorSemanticsTest`, `MainTabsSemanticsTest`, `MapSemanticsTest`).
- **UI test tags are a contract**: the strings in `ui/components/UiTestTags.kt` are copied into `baselineprofile/.../BenchmarkTargets.kt` and used by the instrumented tests; do not rename one without changing both. `MainActivity` sets `testTagsAsResourceId = true` on the root so UiAutomator finds them with `By.res(...)` (dialog windows do not inherit it).
- **Compose stability config**: `app/compose_stability.conf` (wired in `app/build.gradle.kts`, `composeCompiler {}`) marks `kotlin.collections.*` and `java.time.*` as stable. That holds only because every UI state flow emits a new collection instance on change: never mutate a list or map after emitting it. App UI models are annotated `@Immutable` / `@Stable` where they are declared, not listed in the file; `StateFlow` is deliberately not stable (collect it at screen level). Check with `make compose-reports`.
- **OUI downloads are opt-in**: `OuiSettings.autoUpdateEnabled` defaults to `false` and an unset key reads as off. `data/OuiUpdatePolicy.kt` holds the rules; `OuiUpdateWorker.applyAutoUpdateSetting` schedules the periodic job only while the switch is on and cancels it otherwise (app start and every OUI setting change), and the worker downloads only for a run flagged `KEY_USER_INITIATED` ("Update now") or while the switch is on. An empty table is filled from the bundled `assets/oui.csv` by a run that never uses the network. Do not add a download path that bypasses `OuiUpdatePolicy.mayDownload`.
- **Registry values**: take OUIs from the bundled IEEE list (`assets/oui.csv`) and Bluetooth company IDs / member UUIDs from the Bluetooth SIG assigned numbers, and cite the source in a comment. Do not write them from memory.
- **`macAddress` is not always an address**: raw-frame and sniffer-board findings store a synthetic row key (`rts-cts-flood:`, `probe-for:`, `esp-rf-`), cellular rows an internal UUID. Wherever `macAddress` is shown, OUI-looked-up or exported, go through `DetectionAddress` (`data/model/DetectionAddress.kt`): label a synthetic key "Source key" (`detectionAddressLabel` / `LABEL_SOURCE_KEY` in UI, `SOURCE_KEY_LABEL` in AI prompts), never "MAC", and export only `deviceAddressOrNull(...)` as a MAC.
- **Log lines carry no observed identifiers**: no MAC / BSSID, SSID, device name, cell id, coordinates or anomaly description built from them, at any log level. A detection appears in a log line only as `Detection.logLabel()` (`data/model/DetectionLogLabel.kt`: type, protocol, level, row UUID).
- **Per-sighting IPC pushes are coalesced**: code paths that run for every re-sighting call `broadcastLastDetection(force = false)` and `broadcastDetectionRefresh(force = false)`; `service/IpcPushCoalescer.kt` rate-limits them (trailing edge, nothing dropped) and skips an unchanged list. New detections, user actions and purges stay immediate.
- **Quiet trackers**: a held-back alert is released by a following pattern or by the row's own escalation, never by a co-presence correlation (tracker network, spatial cluster, timing, coordinated surveillance); see `data/QuietTrackerPolicy.kt`.
- **Android scan throttling**: BLE (duty cycling on Android 8+) and WiFi (4 scans per 2 minutes on Android 9+) are throttled on sideload; system/OEM modes bypass these limits.
- **A missing signal reading is unknown, never a value**: rssi 0 or outside -120..-10 is stored as 0 with `SignalStrength.UNKNOWN`. Check `isMeasuredRssi` (`data/model/MeasuredRssi.kt`; WiFi path: `WifiRssi` in `service/RogueWifiSignal.kt`) before any signal maths or "close by" rule. In the UI use `Detection.signalReading()` / `measuredDbm()` (`ui/components/SignalReading.kt`); never print the stored `signalStrength` next to a live rssi.
- **Level and score agree**: the threat level is authoritative and the score is clamped into its band by `ThreatScoring.reconcile`, applied on every write path. Do not set one without the other.
- **BLE identity**: BLE rows merge on exact address only (`detection/framework/BleIdentityPolicy.kt`). Never merge BLE detections across addresses by type, name, manufacturer or UUID. The one exception is an unconfirmed Axon-style burst (`UnconfirmedBurstEpisodes`, `BleSignatureChecks.kt`): a rotated address with the same advert shape continues the episode's row. Address-rotation links live only in `detection/framework/TrackerFollowingLedger.kt`, which is also the one source of "N distinct locations" for tracker rows and the Following card.
- **Own devices**: a name or SSID key must never make a device "mine" for tracking alerts; only an exact address does (`service/OwnDeviceTrackingGate.kt`). Attack detections cannot be marked.
- **One weak indicator is not a high score**: a lone fleet-router OUI, a generic vehicle-style SSID or a bare toll brand name is recorded LOW and keeps its old score only with corroboration (`service/RogueWifiVehicleRules.kt`). Which alerts are posted quietly is decided in `service/AlertPrecisionPolicy.kt`; CRITICAL, behavioural and impact >= 1.5 detections are never quiet.
- **Police / emergency vehicles**: an agency or vehicle-system SSID ("CALFIRE_AVL", "CITYFD_EMS", MDT, sheriff...) is `POLICE_VEHICLE` (`VehicleWifiRules.emergencyVehicleVerdict`): HIGH with a fleet-router vendor MAC or movement, MEDIUM / LOW on the name alone. A vehicle-grade router's factory SSID (Cradlepoint IBR900 / IBR1100 / IBR1700 / R1900, Sierra MP70) on its maker's MAC is also `POLICE_VEHICLE` at HIGH, described as a fleet vehicle router with the operator unknown; other fleet-router default names keep the fleet / surveillance-van path.
- **Car hotspots are not followers**: a network with a car-infotainment name (`WifiFollowingScorer.CAR_HOTSPOT_SSID_PATTERNS`) is reported as following only after 30 minutes with the user or when it disappears for 5+ minutes and comes back. Its sightings are kept meanwhile. Other networks are unchanged.
- **Large text never goes in an Intent or the clipboard**: share it as a file (`export/DebugExportShare.kt`, FileProvider `cacheDir/exports/`). Megabytes of `EXTRA_TEXT` throw `TransactionTooLargeException`.
- **An export that grows with the history is written as a stream**: never as one `String`, JSON tree or `ByteArray` (a 17,700-detection evidence bundle died on a 75 MB `StringBuilder` in a 256 MB heap). Write rows into the sink (`EvidenceBundleContent.writeDetectionsJson` / `writeTimelineCsv`, `SweepReportRenderer.writeHtml`, `EvidenceBundle.write` / `inspect`) and hand `ExportManager.writeTo(uri) { out -> }` / `shareIntent(name, mime) { out -> }` a function, not bytes. The platform AES-GCM cipher is no stream on Android (Conscrypt keeps every `update()` in memory until `doFinal()`, so `CipherOutputStream` does not help): the bundle is encrypted and opened through `export/evidence/GcmStreams.kt` (`EvidenceContainer.encryptTo` / `open`), which writes the same bytes and is tested against the platform cipher. A new field of a detection record goes into `EvidenceBundleContent.writeDetectionFields`. A bundle has no plaintext copy on disk; `cacheDir/export-work/` holds only the encrypted file picked for "Open and verify" and is cleared by `ExportShareFiles.wipe(cacheDir)`.
- **Workers do not call `setForeground()`**: expedited requests plus `getForegroundInfo()` are enough; the explicit call crashed the main process with `ForegroundServiceDidNotStartInTimeException`.
- **matchedPatterns**: never split it on commas. Non-UI code uses `MatchedPatterns.parse` / `merge` (`data/model/MatchedPatterns.kt`); the UI goes through `splitMatchedPatterns()` (`ui/components/MatchedPatterns.kt`). A newer line of the same kind replaces the older one.
- **Re-sightings refresh the row**: a subsystem collector that finds a stored row must update last seen, seen count and the latest analysis text (`recordSubsystemResighting`, `recordWifiAnomalyResighting`), never drop the sighting.
- **BLE scan filters**: Android suspends a scan started without filters while the screen is off. `scanner/BleScanFilterPolicy.kt` (AOSP rules cited there) gives the list: unfiltered with the screen on, non-empty advertising-data-type filters with the screen off. Never put an empty `ScanFilter` in a list that must count as filtered: on a strict stack one empty filter makes the whole scan unfiltered (that was the v0.0.6 bug). The filter state is logged at warning level because release builds strip debug logs.
- **Analysis text** is a markdown subset drawn with `MarkdownLiteText` (`ui/components/MarkdownLite.kt`); pass radio-supplied strings (names, SSIDs) as `literals`. No HTML or WebView. Counts, a/an and durations in user-facing text go through `util/CopyText.kt`.
- **Detections list time is last seen** (`lastSeenAt()`), for sort, group and label alike; the list does not re-sort by itself (`ui/screens/StableListOrder.kt`).
- **Release version**: `FLOCKYOU_VERSION_NAME` / `FLOCKYOU_VERSION_CODE` (Gradle property or env, passed by the release workflows) set the version; the default stays 1.0.0 / 1 for local and image builds.
- **Foreground-service types**: `service/ForegroundServiceTypes.kt` picks the types; microphone only when ultrasonic is enabled and permitted, with a fallback instead of a crash when the type is refused. A service that already holds the microphone type keeps its types when a re-promotion is refused (start command while the app is in the background) instead of falling back to a mask without it.
- **Distinct places need the fix accuracy and real motion**: `DistinctPlaces` (tracker following) adds the horizontal accuracy of both fixes (each capped at 100 m) to the 50 m radius, and while the significant-motion sensor (`detection/framework/DeviceMotionMonitor.kt`) has not fired since the last counted place a new place needs 500 m. A stationary phone is therefore never "followed". Pass accuracy and last-motion time with every sighting (`BleDetectionContext.locationAccuracyMeters` / `lastMotionAtMs`, `TrackerFollowingLedger.record`); a sighting without them is judged from positions alone.
- **Diagnostics over ADB**: `adb shell dumpsys activity service com.flockyou/.service.ScanningService` prints `service/ScanningServiceDump.kt` (service, restart, power, motion, GNSS checks, tracker-following ledger). No coordinates, addresses or names go into it: add distances and counts only.
- **WiFi in deep doze**: `WifiManager.startScan()` is refused for every caller while `PowerManager.isDeviceIdleMode()` is true. That is a pause, not an error: no backoff, no watchdog restart, status `SubsystemStatus.Paused` (`service/WifiIdleScanPolicy.kt`, AOSP lines cited). Privileged installs holding `NETWORK_SETTINGS` keep scanning through `WifiScanner` (`scanner/system/WifiScannerIdleBridge.kt`); sideload cannot.
- **Cellular baseline before first evaluation**: `CellularMonitor.processSnapshot` must not run before `loadPersistedData` has opened `baselineGate` (`service/CellularMonitorRestore.kt`); new start-up work goes in the gate's ready action. The anomaly list is rebuilt from stored detections after a restart.
- **Cell trust** (`service/CellularMonitorTrust.kt`, `CellTrust` in `CellularMonitorRestore.kt`): the trusted-cell table is keyed by `CellTrust.key` (`id3|`: PLMN, TAC/LAC, cell ID, radio type, PCI, ARFCN; an `id2|` row is adopted once), stored in the `cellId` column of `trusted_cells`; a cell is trusted after 5 counted sightings (at most one per 10 min) and 24 h since it was first seen; look a cell up with `trustedInfoFor(snapshot)`, never by the bare cell ID. Rows under the old bare-ID key are ignored and deleted at load. A visit that raises an anomaly does not count toward trust, and the cell's sightings are not counted for `CellTrustHold.HOLD_MS` (24 h, in memory) afterwards. `persistTrustedCell` does not replace a saved row while the saved table is not loaded.
- **Neighbour / timing-advance rules are weak signals**: `CellularNeighbourWatch` (neighbour list collapse, LTE timing advance near zero) and `CellularNeighbourhoodWatch` (place rules, timing-advance mismatch; `NeighbourhoodScoring.withWeakRules`, which never lowers a higher base) add a few points to the IMSI score and, alone or together, never lifts a report above MEDIUM (`RADIO_RULES_ALONE_MAX_SCORE`); only next to another contributing factor is the score uncapped. Stale or repeated `CellInfo` must not feed it, a handover is a settle time and never corroboration, and a trusted cell never triggers the timing-advance rule; the one exception is `CellularScoring.trustedCellCloneFloor` (trusted cell, user stationary: a timing-advance jump against a solid record, 10+ readings over an hour, or a neighbour collapse is stored MEDIUM, both HIGH). The cap limits what the weak rules add; it never lowers a base score earned elsewhere. Their factor texts must not contain "unknown", "signal spiked" or "Cell changed while" (the analysis picks its primary type by matching those words).
- **Registration-aware cellular scoring**: identifier disclosures and network rejects are both judged with `RegistrationStateTracker.context()`; only HOME/ROAMING on the WWAN transport is "registered" (IWLAN and emergency-only are not). A refused SIM retrying registration is not an IMSI catcher.
- **Long-running detectors never give up**: bounded backoff with a ceiling, and a stable access state reported once (`shannon/ShannonReconnectPolicy.kt`). Writing to `/dev/umts_dm0` needs an image that grants it (node mode 0666 and `write` for the platform app domains); without it `ShannonCapabilityDetector` (which requires read and write) reports access denied and the monitor is not started; if the check passes and the open is refused, the monitor reports it once and re-checks every 30 minutes. The state reaches the UI as `ShannonStatusReport` (`KEY_SHANNON_STATUS`) and is shown on the Service Health screen; with the feature flag off it reads "Not available on this build".
- **Remote ID rows have four methods**: a drone's row can carry `DRONE_REMOTE_ID`, `DRONE_INTERCEPT`, `DRONE_CIRCLING` or `DRONE_FOLLOWING`. Recognise one with `DroneFlightPattern.isRemoteIdMethod(method)`, never `== DRONE_REMOTE_ID`; the DAO queries list all four names, so a new flight pattern must be added there too. The row's method and level are never lowered; the current state is in the snapshot.
- **Drone flight patterns** (`detection/remoteid/DroneFlightPatternAnalyzer.kt`, thresholds in `DetectionConstants.RemoteIdFlight`) are judged on the drone's track relative to the phone and are never guessed without a phone fix. Live drone data reaches the UI through the detection row (`RemoteIdSnapshot` in `rawData`: `track`, `flightStatus`, `flightPattern`, `flightDetail`); the phone's own positions are never written there. The live map layer is `ui/components/RemoteIdLiveMapLayer.kt` with its screen wiring in `ui/screens/MapLiveDroneLayer.kt`.
- **Ephemeral mode writes nothing observed to disk**: the rule covers every store, not only the detection table. `service/StoragePrivacyStartup.kt` reads the stored ephemeral / position settings at every start of scanning, before the first subsystem starts (the collector's first emission is too late; if they cannot be read every store holds its writes, and deletes nothing, until they can: `storagePrivacyAssumed`, `CellularMonitor.persistenceHeld`, `JoinedNetworkStore.holdWrites`), and deletes stored rows again from the service when the mode is switched on while running. Leaving the mode drops what is in memory, it never writes it (`CellularMonitor.setEphemeralMode`, `JoinedNetworkStore.setPersist`, `TpmsMonitor`). Also gated: place-baseline learning (`PlaceBaselineEngine.isLearningAllowed`), Device Integrity events (process memory only), scan capture (refused), test mode. A detection made in the UI process (Flipper Zero, TPMS, test mode) is shown through the service's list: `ui/screens/MainViewModelEphemeral.kt` forwards it with `MSG_ADD_EPHEMERAL_DETECTION` (idempotent per id, user edits of the service row are kept), deletes it there when it is deleted here, and drops the UI-process copies when the service's list is emptied. Device Integrity events of the `:scanning` process (microphone / camera) are notified but not listed in this mode. A new store of observed data needs the same three things: no write while the flag is on, deletion when it is switched on, no write-back when it is switched off.
- **Recorded drone flights**: `detection/remoteid/DroneFlightRecorder.kt` (pure, unit tested) collects each drone's positions from the tracker's one-per-second track into flights (a 5 minute gap starts a new one, at most 2,000 points, thinned beyond); `service/RemoteIdFlightRecording.kt` writes a flight every 15 s and once after its last position. Nothing is recorded in ephemeral mode, and the phone's position is never part of a flight. `DroneFlightReplay.kt` interpolates the position for the replay. A flight row that was deleted (history cleared from the UI process) is not written back (`DroneFlightRepository.save(record, firstWrite)`), and `clear(now)` / `forget(id, now)` set a cutoff so the tracker's 10 minute window cannot bring wiped or ephemeral positions back. Flights are keyed by UAS ID once the drone has one (a changed row address does not split a flight). One vertical kind per flight: height, or altitude when no height was sent (`verticalIsAltitude`), never mixed.
- **Event-style alert wording**: `alertUser(..., alertText = AlertTextOverride(title, text))`; ignored on redacted alerts.
- **Reading `/dev/umts_dm0`**: the node's `read()` returns 0 when no frame is queued (it waits at most 100 ms), and a Java stream reports that as end of stream. Read it with `Os.poll` + `Os.read` only (`shannon/ShannonDiagMonitor.kt`); 0 bytes means "nothing yet". The node has one receive queue shared by all openers, so another reader (the vendor DM daemon) takes frames this app then never sees; silence is the `NO_DATA` state (`ShannonNoDataWatch`), not a reconnect fault.
- **Quiet trackers** (`DetectionSettings.quietAirTags` / `quietTiles` / `quietSmartTags`, per brand, all off by default; switches in Settings > Protection, Bluetooth LE row (`QuietTrackersSetting`); rule in `data/QuietTrackerPolicy.kt`, service gate in `service/QuietTrackerGate.kt`): only remove the alert and the History row of an ordinary `AIRTAG` / `TILE_TRACKER` / `SAMSUNG_SMARTTAG`; detection, storage, sighting history, following ledger, correlation and the automation broadcast are unchanged. Never applies to behavioural/following, HIGH or above, user-confirmed detections, or members of a correlation that counts (every correlation except a tracker-network / spatial-cluster / timing one made only of ordinary consumer trackers); these exceptions are fixed, do not make them configurable. Generic and unknown trackers are never covered. The AirTag switch covers the whole Find My family (`AIRTAG` and `APPLE_FIND_MY_DEVICE`: AirPods, third-party Find My tags, offline Apple devices) by definition (`quietedTrackerTypes`). A "Tracker Network" / "Spatial Clustering" pattern card whose members are all ordinary trackers of quieted brands is hidden with them (`QuietTrackerPolicy.isQuietedCard`, applied in `MainFeatureFlows.buildDetectionList`; display only, never another correlation type, never without the "Show" row on screen). A list that hides rows must use `QuietTrackerPolicy.visible` and show `QuietTrackersHiddenRow`; do not hide on a screen with no "Show" control. Nearby (`MainViewModelQuietTrackers.kt`: a seen device is hidden only when no detection of its address is loud) and the Map (`MapViewModel.quietState`) hide with a "Show" row; Android Auto does not hide.
- **Detection accuracy**: False positives are annoying but false negatives can be dangerous. Err on the side of detection. Never reduce thresholds without documented justification and confirmation that real threats won't be masked. A change that lowers a level, raises a threshold or suppresses a report carries a `Detection-lowering ... justification:` comment at the change (see `WifiFollowingScorer.kt`, `GnssSignalLossClassifier.kt`).
- **GNSS network-position cross-check is passive only**: `GnssNetworkFixSource` (`monitoring/GnssAuxSources.kt`) listens on `PASSIVE_PROVIDER` and keeps network-provider fixes other apps caused; never request network location or call `getLastKnownLocation` for it (that would make the phone ask a location service).
- **Tests exercise production code**: detector rules live in pure objects (`detection/gnss/`, `CellularScoring`, `WifiDisconnectRules`, `UltrasonicFrameAnalysis`, ...) and tests call them or the real monitor; do not test a re-implementation of a rule, and do not keep a handler or scanner alive only for tests.
- **Docs claim only what the code does**: no RTT / orbit / Doppler for satellite, no spectrum from `RfSignalAnalyzer` (WiFi scans only), no deauth without deauth frames, no vendor names for ultrasonic signals, no cipher claim for a 2G downgrade without privileged modem data.
- **Test data never alerts**: `handleDetection` stores test and replay detections without alerting or feeding `CrossDomainAnalyzer`. They are recognised only by the marker at the start of `matchedPatterns` (`DetectionUpsertPolicy.isTestMode`). Never match `[TEST_MODE` elsewhere in that field: device names, SSIDs and pack or rule labels end up in it.
- **Passive by default**: nothing a preset switches on may transmit, and no preset touches the active-probe switches. WiFi Aware Remote ID (joins a NAN cluster) is an explicit opt-in and is excluded from PARANOID. The joined-network monitor must never send a probe, DNS query or ARP request; pass only IP literals to `InetAddress`.
- **Monitor mode**: off by default and in no preset, because WiFi connectivity stops while it captures (`enableWifiMonitorMode`). Capture only receives. Frames come from the local socket in `docs/WIFI_MONITOR_DAEMON.md` and nowhere else. Data-frame bodies are never read, and stations with a private (rotating) address are counted but not stored. While it captures, `WifiMonitorGate.ownsRadio` makes `WifiScanController` hold back platform scans. The foreground notification then says "Monitor mode on: WiFi connection paused" (`service/ScanningStatusText.kt`), and only while frames are streaming. Until the settings screen has the switch, the OEM build takes it from the adb shell (`com.flockyou.SET_WIFI_MONITOR`, receiver guarded by `DUMP`; `docs/WIFI_MONITOR_DAEMON.md`).
- **WiFi presence check**: the only code that makes the phone's WiFi send to another device. One frame per explicit user tap, never retried, never started by a preset, rule, schedule or broadcast. `ActiveConfirmGate.evaluate` is the single decision and is enforced in the `:scanning` process at the send (`ActiveConfirmEngine`), not in the UI; the destination comes from the service's detection store. While the gate is open the notification and `ActiveProbeBanner` say so, from the service's state. A result is a `matchedPatterns` line and never changes level or score. Frame bytes and their sources are in `PublicActionFrames.kt`; any other frame type needs the owner's approval.
- **ESP32 sniffer**: receive-only by contract (`docs/ESP32_SNIFFER_PROTOCOL.md`): the app sends only HELLO, START, STOP and PING and refuses a board whose firmware does not report `tx=0`. It probes only USB devices with Espressif's vendor id or ones the user picked in the sniffer settings (`EspUsbTransport.mayProbe`); never widen that to every serial device. Change the protocol document, the firmware and `scanner/esp/` together. The phone's own scans stay authoritative for devices they reported recently (`EspSourceArbiter`); do not feed a board's sightings of the same device into the handlers a second time. Settings live in their own store (`esp_sniffer_settings`), off by default.
- **Raw-frame detectors** (`scanner/monitor/`: `KarmaResponderDetector`, `BeaconInconsistencyDetector`, `ChannelReservationFloodDetector`, `ProbeRequestMatcher`, `RemoteIdFrameExtractor`; fed by `RawFrameCollector` inside the aggregator, reported by `service/WifiRawFrameDetections.kt`, thresholds in `DetectionConstants.Wifi`): pure Kotlin, every table bounded, time passed in. A conflict on one BSSID counts only when both values are heard again in later batches (a rename or channel switch never does); RTS/CTS is judged on the Duration field, never on rate; a probed network name that matches no surveillance signature is dropped in `ProbeRequestMatcher`; matches are one row per kind of equipment (never per name: probe requests are forged for free), stored without any device address and paced (4 new kinds per 10 minutes, one refresh a minute). The flood floor is worded as what was measured; only the high tier says jamming, because a batch does not know the time spent on the channel. Their rows keep a key, not an address, in `macAddress` (`rts-cts-flood:<MHz>`, `probe-for:<DEVICE_TYPE>`): anything that presents that column as an address asks `DetectionAddress` (`data/model/DetectionAddress.kt`) first. Remote ID from raw frames and raw BLE advertisements goes through the existing `RemoteIdParser` and `handleRemoteIdFrame`; do not add a second parser. Management frame bodies are reached through `Dot11Frame.body` (`Dot11Body`, bounds checked).
- **No network in imports and exports**: known-camera datasets, signature packs, publisher keys and captures come from user-picked files (SAF); exports go to a SAF document or the share sheet. Every export writer takes detections already passed through `ExportRedaction`, which also scrubs positions held outside `latitude`/`longitude` (Remote ID snapshot, dataset camera ids): extend it when a detector starts storing a position in a text field.
- **Wipe paths**: data a feature stores outside Room (place baselines, captures, TPMS sensor log, joined-network fingerprints, widget state) must be cleared by the nuke, quick wipe and screen-lock purge paths.
- **Advisories and alert shaping do not change detection**: known-camera advisories are always INFO and skip `handleDetection`; dataset corroboration only raises a score, never above HIGH; place baselines only silence or drop a notification and never for CRITICAL, cellular, forensics, behavioural or escalating detections (`PlaceBaselinePolicy.neverSuppressReason`). Signature packs only add patterns after built-ins and custom rules.
- **Vendor IDs are not product IDs**: score vendor-only Bluetooth signatures (e.g. Meta, which also covers Quest) below product-specific ones, and require the full Sidewalk frame layout rather than the UUID or company ID alone.
- **Privileged permissions**: adding one means updating the manifest, `system/privapp-permissions-flockyou.xml` and `SystemPermissionHelper.PRIVILEGED_PERMISSIONS` together, then running `scripts/check-privapp-allowlist.py`; a missing allowlist entry stops a user build from booting.
- **Starting scanning from a widget, tile or notification** goes through `surface/ScanControlActivity`: a location/microphone foreground service cannot be started from the background on Android 14. From the UI process use `SurfaceSignals`, never `SurfaceUpdater`.
- **New `AudioRecord` users** register their session with `OwnAudioSessions.add()`, or the mic monitor reports the app's own recording.
- **Design tokens**: colours, sizes, radii, durations and type sizes live in `design-system/tokens/tokens.json`; edit there, run `python3 scripts/design_tokens.py`, commit the generated files. UI code reads `MaterialTheme` and `FlockTheme`; severity is always `ThreatBadge` / `FindingCard` (colour + glyph + word), never a per-screen colour map. `python3 scripts/design_tokens.py --check` runs in CI. Map overlay category colours are tokens too (`FlockTheme.colors.mapKnownAlpr` etc., resources `R.color.map_*`): osmdroid overlays read the resources, Compose legends read `FlockTheme`. The Claude Design System page is built from the same tokens by `scripts/design_system_artifact.py` and is read-only (synced from code; re-sync with `/design-sync`).
- **A new `DeviceType`** also needs a `DeviceTypeProfile` (enforced by `DeviceTypeProfileRegistryTest`), branches in `ai/ThreatAdvice.kt` and `ai/PatternAnalyzer.kt`, and, for a tracker, an entry in `TrackerLocate.TRACKER_DEVICE_TYPES`.
- **Detection rows are one per device** (first seen, last seen, latest location). The detection table holds no per-sighting or GPS history (sighting history is only in `cell_sightings`, `tracker_sightings` and `wifi_place_sightings`); follower inference in the route sweep report depends on that.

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
