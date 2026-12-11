# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Flock-You is a privacy-first surveillance detection Android app ("Watch the Watchers"). All processing is 100% on-device with zero cloud connectivity. The app detects nearby surveillance equipment, trackers, IMSI catchers, and monitoring devices across 7 detection protocols and 75 device types (`DeviceType`), matched by 67 SSID and 66 BLE name patterns plus OUI, service-UUID and company-ID tables.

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

# Utilities
./gradlew updateOuiDatabase              # Download latest IEEE OUI database
./gradlew prepareFlipperFap              # Build Flipper Zero FAP (requires ufbt)
```

## Architecture

**MVVM + Clean Architecture** with Hilt DI, Jetpack Compose UI, and Room (SQLCipher-encrypted) persistence.

**File size invariant**: No file should exceed ~1,500 lines. Most should be under 800. Large files have been split along responsibility boundaries:

| Original File | Split Into | Boundary |
|----------------|-----------|----------|
| `Components.kt` | `ThemeExtensions.kt`, `StatusComponents.kt`, `DetectionCard.kt`, `CommonComponents.kt`, `SwipeableDetectionCard.kt` | Visual concern (theme helpers, status widgets, card types, generic composables) |
| `PromptTemplates.kt` | `PromptTemplates.kt`, `EnrichedPromptTemplates.kt`, `DescriptionGenerator.kt`, `BatchPromptTemplates.kt` | Prompt audience (single detection, enriched heuristic, rule-based fallback, multi-detection batch) |
| `DetectionPatterns.kt` | `DetectionPatterns.kt`, `SsidPatterns.kt`, `BleNamePatterns.kt`, `DeviceTypeInfoEntries.kt` | Pattern type (core + OUI + UUIDs, SSID regex list, BLE name regex list, device info entries) |
| `MainScreen.kt` | `MainScreen.kt`, `MainScreenFlipperTab.kt`, `DetectionDetailSheet.kt`, `FilterBottomSheet.kt`, `MainScreenDialogs.kt` | UI surface (tab scaffold, Flipper tab, detail sheet, filter sheet, dialogs) |
| `MainViewModel.kt` | `MainViewModel.kt`, `MainViewModelFilters.kt`, `MainViewModelSettings.kt`, `MainViewModelFlipper.kt`, `MainViewModelDebug.kt` | Domain (core VM, filter/sort logic, settings mutations, Flipper connection, AI/debug actions) |
| `ScanningService.kt` | `ScanningService.kt`, `ScanningServiceBroadcaster.kt`, `SubsystemManager.kt`, `DetectionProcessor.kt` + `ScanningServiceState.kt`, `ScanningServiceModels.kt` | Lifecycle vs IPC broadcast vs subsystem start/stop vs detection handling vs shared state vs data classes |
| `DetectionAnalyzer.kt` | `DetectionAnalyzer.kt`, `PatternAnalyzer.kt`, `AnalysisHelpers.kt` | Analysis scope (progressive analysis orchestrator, cross-detection pattern recognition, contextual insight gathering) |
| `BleDetectionHandler.kt` | + `BleDetectionModels.kt`, `BleSpamDetection.kt`, `BleTrackerAnalysis.kt`, `BleSignatureChecks.kt` | Models, spam detection, tracker/following analysis, signature checks and prompts |
| `CellularMonitor.kt` | + `CellularMonitorAnalysis.kt`, `CellularMonitorScoring.kt`, `CellularMonitorDescriptions.kt`, `CellularMonitorPersistence.kt`, `CellularMonitorSnapshots.kt` | Anomaly analysis, IMSI-catcher scoring, wording, persistence, cell snapshots |
| `GnssSatelliteMonitor.kt` | + `GnssSatelliteMonitorAnalysis.kt`, `...Patterns.kt`, `...Conversion.kt`, `...Measurements.kt` | Spoofing/jamming analysis, attack patterns, analysis building, raw measurements |
| `SatelliteMonitor.kt` | + `...Connection.kt`, `...AnomalyChecks.kt`, `...Manager.kt`, `...Conversion.kt` | Telephony handlers and connection detection, connection anomaly checks, SatelliteManager probing, anomaly-to-detection mapping |
| `SatelliteDetectionHeuristics.kt` | + `SatelliteDetectionHeuristicsLlmText.kt`, `...Environment.kt`, `...Rules.kt` | LLM text, environment detection, rule tables |
| `UltrasonicDetector.kt` | + `UltrasonicDetectorAnalysis.kt`, `...Descriptions.kt`, `...ScanProcessing.kt` | Beacon analysis, wording, per-scan processing |
| `RogueWifiMonitor.kt` | + `RogueWifiEvilTwinDetection.kt`, `RogueWifiNetworkAnalysis.kt` | Evil twin, per-network and following analysis |
| `RfSignalAnalyzer.kt` | + `RfHiddenNetworkAnalysis.kt`, `RfSignalAnalyzerDebug.kt` | Hidden-network analysis, debug export |
| `ScanningService.kt` (second split) | + `ScanningServiceHealth.kt`, `ScanningServiceScanResults.kt`, `ScanningServicePlatform.kt` | Watchdog, BLE/WiFi result processing, wake lock/notification/battery |
| `ScanningService.kt` (third split) | + `ScanningServiceScanLoop.kt`, `ScanningServiceFeatureHooks.kt` | Scan loop coroutine; detector creation/teardown and per-feature lifecycle hooks |
| `ScanningServiceIpc.kt` | + `ScanningServiceConnection.kt` | IPC protocol object vs client connection class |
| `CellularDetectionHandler.kt` | + `CellularDetectionContext.kt`, `CellularDetectionHandlerDescriptions.kt` | Context types, mapping and wording |
| `DetectionPatterns.kt` (second split) | + `DetectionPatternsIdentityTables.kt`, `...RfProfiles.kt`, `...EquipmentProfiles.kt` | Data tables; the object delegates to them |
| `DeviceTypeProfile.kt` | + `InfrastructureAndConsumerProfiles.kt`, `NetworkAndCommercialProfiles.kt` | Profile groups |
| UI screens | `SatelliteDetection*.kt`, `MainScreenFlipper*.kt`, `AllDetections*.kt`, `NearbyDevices*.kt`, `MainScreenModulesGrid.kt`, `MainScreenHistoryList.kt`, `DetectionSettings*.kt`, `AiSettings*Cards.kt`, `ServiceHealthDashboard.kt`, `ServiceHealthDiagnostics.kt`, `SettingsScreenSections.kt`, `SettingsComponents.kt` | One file per tab / card group |

Line counts in the File Map below are `wc -l` values at v0.0.14; no source file is over 1,500 lines. `@Synchronized` members, lifecycle overrides, callbacks named in `proguard-rules.pro` and members mocked in tests stay in the class.

Split files use extension functions on the parent class (e.g., `MainViewModelFilters.kt` defines extension functions on `MainViewModel`) to maintain access to internal state while keeping files focused.

### Detection Pipeline

```
Sensors → Detection Handlers → Detection Registry → Threat Scoring → LLM Analysis (optional) → Alert
   ↓              ↓                    ↓                  ↓                   ↓                  ↓
BLE/WiFi/    analyze()          Deduplication      ThreatScoring.kt    DetectionAnalyzer    Notification
Cell/GNSS/   matchesPattern()   Throttling (5s)    likelihood×impact   Gemini Nano /        + Broadcast
Audio/RF/    generatePrompt()   Composite keys     ×confidence         MediaPipe /          Intent
Satellite                                          (0-100 score)       Rule-based fallback
```

### Background Service

`ScanningService` runs as a foreground service in the `:scanning` process. Auto-restarts via `BootReceiver` and `ServiceRestartJobService`. Communicates with the UI via `ScanningServiceConnection` IPC.

The service class is split across extension files (see the split table above): `ScanningService.kt` (lifecycle, IPC handler), `ScanningServiceScanLoop.kt` (scan loop), `ScanningServiceFeatureHooks.kt` (detector creation/teardown, per-feature hooks), `ScanningServiceScanResults.kt` (BLE/WiFi result processing), `ScanningServiceHealth.kt` (watchdog), `ScanningServicePlatform.kt` (wake lock, notification), `ScanningServiceBroadcaster.kt` (IPC broadcast helpers), `SubsystemManager.kt` (subsystem start/stop), `DetectionProcessor.kt` (detection handling, alerts, broadcasts), `ScanningServiceState.kt` (shared state flows) and `ScanningServiceModels.kt` (data classes). `ScanningServiceIpc.kt` holds the IPC protocol constants; `ScanningServiceConnection.kt` is the client-side connection used by the UI process.

### Navigation

Compose Navigation in `MainActivity.kt` (`AppNavigation()` composable). Routes include: `main`, `map`, `settings`, `detection_settings`, `security`, `privacy`, `nuke_settings`, `ai_settings`, `flipper_settings`, `active_probes`, `bug_sweep`, `device_integrity`, `tracker_locate` (build with `TrackerLocate.route(target)`), `known_cameras` (only with `MAP_ENABLED`), `route_sweep`, `evidence_bundle`, `places`, `signature_packs`, `surface_settings`.

### Key Dependencies

- AGP 8.7.3, Gradle 8.10.2 (newest Gradle that Kotlin plugin 2.1.0 supports)
- Kotlin 2.1.0, Compose BOM 2023.10.01, Hilt 2.54, Room 2.6.1 (KSP)
- SQLCipher 4.12.0 for encrypted DB
- MediaPipe tasks-genai 0.10.24 + LiteRT 1.0.1 for on-device LLM; ML Kit GenAI Prompt 1.0.0-alpha1 for Gemini Nano
- OSMDroid 6.1.18 for maps (no API key needed)
- USB Serial (usb-serial-for-android) 3.7.0 for Flipper Zero and ESP32 sniffer boards
- DataStore Preferences 1.1.7, OkHttp 4.12.0, WorkManager 2.9.0

## File Map (files >300 lines)

All paths relative to `app/src/main/java/com/flockyou/`.

### Detection Handlers & Framework

| File | Lines | Description |
|------|------:|-------------|
| `detection/handler/BleDetectionHandler.kt` | 942 | Bluetooth LE detection entry point and thresholds; spam, tracker/following analysis and signature checks are in `BleSpamDetection.kt`, `BleTrackerAnalysis.kt`, `BleSignatureChecks.kt`
| `detection/handler/WifiDetectionHandler.kt` | 1,479 | WiFi detection: SSID pattern matching, evil twin, deauth, hidden camera, following network |
| `detection/handler/CellularDetectionHandler.kt` | 1,003 | Cellular detection: IMSI catcher scoring, encryption downgrade, cell switching, signal anomalies |
| `detection/handler/SatelliteDetectionHandler.kt` | 1,416 | Satellite/NTN detection: forced handoff, timing anomaly, orbit analysis |
| `detection/handler/DetectionHandler.kt` | 801 | Base detection handler interface and shared types (DetectionContext, DetectionResult, DeviceTypeProfile) |
| `detection/handler/GnssDetectionHandler.kt` | 1,191 | GNSS spoofing/jamming detection: C/N0 analysis, geometry anomaly, constellation checks |
| `detection/handler/RfDetectionHandler.kt` | 910 | RF spectrum detection: jammers, drones, hidden transmitters (requires Flipper Zero) |
| `detection/handler/UltrasonicDetectionHandler.kt` | 821 | Ultrasonic beacon detection: ad tracking, retail beacons, cross-device linking |
| `detection/ThreatScoring.kt` | 618 | Threat score calculation: confidence adjustments, base likelihoods, severity levels, `reconcile` (impact factors are in `ImpactFactors.kt`)
| `detection/ImpactFactors.kt` | 132 | The one impact-factor table, one entry per `DeviceType` (enforced by `ImpactFactorsTest`) |
| `detection/DetectionRegistry.kt` | 397 | Registry that maps protocols and device types to their detection handlers |
| `detection/handler/LearnedSignatureHandler.kt` | 762 | Matches user-confirmed (learned) device signatures |
| `detection/handler/BleSignatureChecks.kt` | 685 | BLE signature checks and prompts (extension functions on `BleDetectionHandler`) |
| `detection/handler/BleTrackerAnalysis.kt` | 643 | Tracker classification, possession signal and following analysis |
| `detection/handler/BleSpamDetection.kt` | 604 | BLE spam detection (Apple proximity / Fast Pair floods) |
| `detection/config/DetectionConfig.kt` | 998 | Unified detection configuration: per-protocol configs, device overrides, import/export |
| `detection/config/DetectionConstants.kt` | 466 | Centralized threshold and timing constants for all 7 detection protocols |
| `detection/config/ThresholdMapping.kt` | 278 | Maps user threshold sliders to detector thresholds (defaults = built-in constants) |
| `detection/config/ProtocolConfigGson.kt` | 88 | Gson adapters for per-protocol config import/export |
| `detection/handler/BleSpamAttribution.kt` | 159 | BLE spam: which adverts count (excludes bonded / steady long-lived accessories), source attribution, median RSSI |
| `detection/gnss/GnssConstellationMatcher.kt` | 145 | Expected vs observed GNSS constellations; not scored when too few satellites are tracked |
| `detection/profile/HackingToolProfiles.kt` | 264 | Device type profiles for hacking tools (split from `DeviceTypeProfile.kt`) |
| `detection/DetectionDeduplicator.kt` | 602 | Multi-level deduplication: MAC match, UUID similarity, composite key, location proximity, SSID fuzzy |
| `detection/profile/DeviceTypeProfile.kt` | 599 | Device type profile model and registry for rule-based analysis and LLM context; profile groups are in `HackingToolProfiles.kt`, `InfrastructureAndConsumerProfiles.kt`, `NetworkAndCommercialProfiles.kt`
| `detection/framework/TrackerDatabase.kt` | 1,072 | Tracker sighting history, following detection, location correlation |
| `detection/framework/TrackerSignature.kt` | 731 | Tracker fingerprinting: stable IDs from randomized MACs, advertising payload hashing |
| `detection/framework/BleAddressTracker.kt` | 770 | BLE address rotation tracking, locally administered bit detection |
| `detection/framework/TrackerFollowingLedger.kt` | 343 | Per-device sighting history of consumer trackers; the one source of "N distinct locations" |
| `detection/framework/UnwantedTrackingDetector.kt` | 671 | Unwanted-tracking alert detection: trackers advertising as separated from their owner |
| `detection/framework/CrossDomainCorrelator.kt` | 664 | Correlates detections across BLE, WiFi, RF and ultrasonic |
| `detection/framework/BeaconParser.kt` | 577 | Parses raw BLE advertisements into beacon formats |

### Detection Patterns & Data Model

| File | Lines | Description |
|------|------:|-------------|
| `data/model/DetectionPatterns.kt` | 1,287 | Core pattern database object: regex cache, lookups, `DeviceTypeInfo` dispatch; its data tables are in `DetectionPatternsIdentityTables.kt` (tracker specs, Raven UUIDs, MAC prefixes), `DetectionPatternsRfProfiles.kt`, `DetectionPatternsEquipmentProfiles.kt`, `DetectionPatternsVendorOuis.kt`
| `data/model/SsidPatterns.kt` | 663 | WiFi SSID regex patterns: Flock Safety, police tech, forensics, smart home, traffic, pineapple |
| `data/model/BleNamePatterns.kt` | 631 | BLE name regex patterns: body cameras, vehicle systems, trackers, Flipper, Hak5, SDR, RFID tools |
| `data/model/DeviceTypeInfoEntries.kt` | 1,289 | Per-device-type descriptions, capabilities, privacy concerns, recommendations, source URLs |
| `data/DetectionSettings.kt` | 1,147 | User-facing detection settings: per-protocol pattern enums, threshold configs, DataStore persistence |
| `data/QuietTrackerPolicy.kt` | 185 | "Quiet trackers" rule: which tracker rows and pattern cards are quieted (see Key Constraints) |
| `data/NukeSettings.kt` | 745 | Nuke trigger settings (USB, failed auth, dead man's switch, network isolation, SIM removal, rapid reboot, geofence, duress PIN) |
| `data/repository/Database.kt` | 1,057 | Room database with SQLCipher encryption, DAOs, migrations |

### AI & Analysis

| File | Lines | Description |
|------|------:|-------------|
| `ai/DetectionAnalyzer.kt` | 1,428 | Progressive analysis orchestrator: cache, rule-based, LLM fallback chain, enriched data integration (model list and download types in `DetectionAnalyzerModels.kt`, 736 lines)
| `ai/PatternAnalyzer.kt` | 1,389 | Cross-detection pattern recognition: coordinated surveillance, following, timing, geographic clustering |
| `ai/AnalysisHelpers.kt` | 814 | Contextual insight gathering, threat summary generation, detection history analysis |
| `ai/PromptTemplates.kt` | 1,049 | Single-detection LLM prompts, data classes (ContextualInsights, FalsePositiveAnalysisResult, etc.) |
| `ai/EnrichedPromptTemplates.kt` | 756 | Enriched prompts for detector-specific data (cellular analysis, GNSS analysis, beacon analysis) |
| `ai/DescriptionGenerator.kt` | 906 | Rule-based (non-LLM) enterprise-grade detection descriptions: WHAT, WHY, CONFIDENCE, ACTION, CONTEXT |
| `ai/BatchPromptTemplates.kt` | 611 | Multi-detection prompts: pattern recognition, daily summaries, batch analysis, cross-domain correlation |
| `ai/LlmOutputParser.kt` | 920 | LLM response parsing: structured extraction, JSON fallback, confidence calibration |
| `ai/GeminiNanoClient.kt` | 1,039 | Gemini Nano integration: ML Kit AICore, session management, response streaming |
| `ai/LlmEngineManager.kt` | 1,015 | Engine selection and fallback: AUTO mode, capability detection, engine lifecycle |
| `ai/MediaPipeLlmClient.kt` | 797 | MediaPipe Gemma integration: .task/.bin model loading, CPU/GPU inference |
| `ai/FalsePositiveAnalyzer.kt` | 1,280 | Multi-layer FP detection: location patterns, time-of-day, LLM-enhanced compact prompts |
| `ai/correlation/CrossDomainAnalyzer.kt` | 1,051 | Cross-protocol correlation: IMSI combo, following, coordinated surveillance, tracker network |

### Service & Scanning

| File | Lines | Description |
|------|------:|-------------|
| `service/ScanningService.kt` | 1,359 | Foreground service lifecycle, IPC message handler, start/stop of scanning (`@Synchronized` members stay here)
| `service/ScanningServiceScanLoop.kt` | 186 | Scan loop coroutine: BLE burst timing, per-cycle cleanup |
| `service/ScanningServiceFeatureHooks.kt` | 92 | Detector creation/teardown and per-feature lifecycle hooks |
| `service/ScanningServiceScanResults.kt` | 389 | BLE and WiFi scan-result processing, seen-device tracking, learned-signature checks |
| `service/ScanningServiceHealth.kt` | 423 | Watchdog, detector health, periodic jobs |
| `service/ScanningServicePlatform.kt` | 328 | Wake lock, foreground notification and service type, wipe handling, battery state |
| `service/ScanningServiceConnection.kt` | 1,169 | Client-side connection used by the UI process: binding, messaging, cross-process state sync |
| `service/WifiScanController.kt` | 647 | WiFi scan request pacing (throttle budget, idle pause, monitor-mode hold-back); pure logic |
| `service/ScanningServiceIpc.kt` | 375 | IPC protocol object: message and key constants shared by service and client
| `service/ScanningServiceBroadcaster.kt` | 730 | IPC broadcast helpers: message serialization, client notification, dead client cleanup |
| `service/SubsystemManager.kt` | 1,130 | Subsystem start/stop for all 7 detection protocols (cellular, satellite, GNSS, RF, ultrasonic, etc.) |
| `service/DetectionProcessor.kt` | 1,036 | Detection result handling: database storage, privacy filtering, alerts, automation broadcasts |
| `service/ScanningServiceState.kt` | 308 | Shared state flows for cross-process communication (process-local, synced via IPC) |
| `service/ScanningServiceModels.kt` | 205 | Data classes: ScanConfig, SeenDevice, ScanStatus (extracted for testability) |
| `service/LocationFanout.kt` | ~95 | Hands each location fix from `onLocationUpdated()` to the running monitors; a monitor registers on start (last fix replayed) and unregisters on stop. Replay after any `clearHistory()` that drops a monitor's location |
| `service/CellularMonitor.kt` | 1,298 | Cell tower monitoring core; anomaly analysis, IMSI-catcher scoring, wording, persistence and snapshots are in `CellularMonitor*.kt`
| `service/CellularNeighbourWatch.kt` | ~320 | Pure rules: neighbour-list collapse and LTE timing advance near zero, plus `RadioWatchScoring` (weak signals, capped at MEDIUM alone) |
| `service/CellularMonitorRadioWatch.kt` | ~220 | CellInfo inputs (neighbour count, timing advance, info age), service-state reset and glue between `CellularMonitor` and the rules |
| `service/RogueWifiHiddenCamera.kt` | ~140 | Rating of hidden-camera WiFi matches: maker-only or generic setup-mode name LOW, camera name MEDIUM, never HIGH; 30-minute per-network cooldown |
| `service/telephony/ListenerSignatureCheck.kt` | ~45 | Reflection check that `OemSecurityCallback` implements the platform's hidden listener interfaces; a mismatch is logged and shown in the status |
| `service/telephony/OemTelephonyMonitor.kt` | 789 | Cellular features that need system/OEM privileges: modem security events (null/weak cipher, identifier disclosure) and related monitors |
| `service/UltrasonicDetector.kt` | 1,181 | Audio capture and ultrasonic beacon detection core (spectrum maths in `UltrasonicSpectrum.kt`; analysis, wording and per-scan processing in `UltrasonicDetector*.kt`)
| `service/UltrasonicSpectrum.kt` | 137 | Hann-windowed spectrum of the ultrasonic band: dBFS peaks per 100 Hz bucket, median noise floor |
| `service/ServiceSettingsCollectors.kt` | 246 | Settings collectors of the scanning service; applies detection settings and threshold sliders to detectors |
| `service/nuke/NukeTriggerMonitor.kt` | 181 | Runtime relay of connectivity / USB-state events (not delivered to manifest receivers) to the nuke trigger receivers |
| `service/RogueWifiMonitor.kt` | 1,225 | Rogue AP detection core; evil twin and per-network/following analysis are in `RogueWifiEvilTwinDetection.kt`, `RogueWifiNetworkAnalysis.kt`
| `service/RfSignalAnalyzer.kt` | 1,214 | RF environment analysis that uses WiFi scan data as a proxy for the RF spectrum: jammer, drone, hidden transmitter indicators (hidden-network analysis and debug export in separate files)
| `service/WifiMonitorSubsystem.kt` | 349 | WiFi monitor-mode capture in the scanning service (OEM images with the sniffer daemon) |
| `service/EspSnifferSubsystem.kt` | 300 | ESP32 USB sniffer boards in the scanning service |

### Monitoring

| File | Lines | Description |
|------|------:|-------------|
| `monitoring/SatelliteMonitor.kt` | 1,346 | NTN/satellite connection monitoring core: state tracking, anomaly types; telephony handlers, connection anomaly checks, SatelliteManager probing and anomaly-to-detection mapping are in `SatelliteMonitor*.kt`
| `monitoring/GnssSatelliteMonitor.kt` | 1,255 | GNSS satellite monitoring core; spoofing/jamming analysis, attack patterns, conversion and raw measurements are in `GnssSatelliteMonitor*.kt`
| `monitoring/SatelliteDetectionHeuristics.kt` | 1,455 | Satellite-specific heuristics; LLM text, environment detection and rule tables are in `SatelliteDetectionHeuristics*.kt`
| `monitoring/ScannerThreadingMonitor.kt` | 805 | Scanner thread health monitoring: deadlock detection, duty cycle tracking |

### UI Screens

| File | Lines | Description |
|------|------:|-------------|
| `ui/screens/MainScreen.kt` | 1,811 | Main tab scaffold: history list, map tab, scanning controls, status bar |
| `ui/screens/MainScreenFlipperTab.kt` | 2,668 | Flipper Zero tab: RF scan display, sub-GHz analysis, signal visualization |
| `ui/screens/DetectionDetailSheet.kt` | 1,266 | Detection detail bottom sheet: full device info, threat analysis, map, actions |
| `ui/screens/FilterBottomSheet.kt` | ~500 | Filter bottom sheet: threat level, device type, protocol, time range, signal strength filters |
| `ui/screens/MainScreenDialogs.kt` | ~400 | Dialogs: clear history confirmation, satellite banner, test mode indicator |
| `ui/screens/AllDetectionsScreen.kt` | 2,484 | All detections list with advanced filtering and sorting |
| `ui/screens/NearbyDevicesScreen.kt` | 2,381 | Nearby devices radar view with real-time updates |
| `ui/screens/SatelliteDetectionScreen.kt` | 3,139 | Satellite detection detail view with orbital visualization |
| `ui/screens/SatelliteScreen.kt` | 1,322 | Satellite status overview screen |
| `ui/screens/DetectionSettingsScreen.kt` | 2,070 | Detection settings: 7-category tabs, pattern toggles, threshold sliders |
| `ui/screens/AiSettingsScreen.kt` | 1,898 | AI settings: engine selection, model download, analysis configuration |
| `ui/screens/SettingsScreen.kt` | 1,872 | Main settings screen: app preferences, privilege info, about |
| `ui/screens/ServiceHealthStatusScreen.kt` | 1,931 | Service health dashboard: scanner status, thread health, memory, battery |
| `ui/screens/MapScreen.kt` | 1,342 | Full-screen map view with clustered detection markers |
| `ui/screens/FlipperSettingsScreen.kt` | 1,141 | Flipper Zero settings: connection, FAP management, RF bands |
| `ui/screens/NukeSettingsScreen.kt` | 1,079 | Nuke settings: duress PIN, dead man's switch, geofence, SIM removal |
| `ui/screens/UltrasonicDetectionScreen.kt` | 1,077 | Ultrasonic detection detail with spectrogram |
| `ui/screens/WifiSecurityScreen.kt` | 1,074 | WiFi security analysis detail view |
| `ui/screens/PermissionSetupWizard.kt` | 1,067 | Permission onboarding wizard |
| `ui/screens/RfDetectionScreen.kt` | 1,174 | RF detection detail with spectrum visualization |
| `ui/screens/SecuritySettingsScreen.kt` | 825 | Security settings: app lock, biometrics, encryption |
| `ui/screens/ActiveProbesScreen.kt` | 823 | Active probe configuration and status |
| `ui/screens/FlipperSetupWizard.kt` | 796 | Flipper Zero setup wizard |
| `ui/screens/FlipperOnboardingComponents.kt` | 783 | Flipper onboarding UI components |
| `ui/screens/CellularTimelineScreen.kt` | 761 | Cellular event timeline visualization |
| `ui/screens/PrivacySettingsScreen.kt` | 937 | Privacy settings: data retention, ephemeral mode, export |
| `ui/screens/RuleSettingsScreen.kt` | 724 | Automation rule settings |
| `ui/screens/NotificationSettingsScreen.kt` | 722 | Notification settings per threat level and protocol |
| `ui/screens/DetectionPatternsScreen.kt` | ~500 | Detection pattern browser and search |

### UI ViewModels

| File | Lines | Description |
|------|------:|-------------|
| `ui/screens/MainViewModel.kt` | 933 | Core ViewModel: state management, service connection, detection flow observation |
| `ui/screens/MainViewModelFilters.kt` | ~400 | Filter/sort extension functions on MainViewModel |
| `ui/screens/MainViewModelSettings.kt` | ~350 | Settings mutation extension functions on MainViewModel |
| `ui/screens/MainViewModelFlipper.kt` | ~400 | Flipper Zero connection extension functions on MainViewModel |
| `ui/screens/MainViewModelDebug.kt` | 731 | AI analysis and debug extension functions on MainViewModel |

### UI Components

| File | Lines | Description |
|------|------:|-------------|
| `ui/components/DetectionCard.kt` | 1,133 | Expandable detection card: threat badge, device info, signal, matched patterns, AI summary |
| `ui/components/SwipeableDetectionCard.kt` | ~500 | Swipeable card wrapper: swipe-to-review, swipe-to-mark-FP, undo snackbar |
| `ui/components/StatusComponents.kt` | ~400 | Scanning status indicators: radar animation, scan progress, connection status |
| `ui/components/CommonComponents.kt` | ~350 | Shared composables: empty state, settings rows, section headers, info chips |
| `ui/components/ThemeExtensions.kt` | ~300 | Theme extension functions: ThreatLevel.toColor(), DeviceType.toIcon(), protocol colors |

### Other

| File | Lines | Description |
|------|------:|-------------|
| `MainActivity.kt` | 1,226 | App entry point, Compose navigation (AppNavigation), permission handling |
| `scanner/flipper/FlipperScannerManager.kt` | 1,240 | Flipper Zero scanner: BLE/USB connection, sub-GHz scan orchestration |
| `scanner/flipper/FlipperBluetoothClient.kt` | 1,028 | Flipper BLE GATT client: service discovery, characteristic read/write |
| `scanner/flipper/FlipperProtocol.kt` | 876 | Flipper serial protocol: command framing, response parsing, Protobuf |
| `scanner/flipper/FlipperDetectionAdapter.kt` | 656 | Converts Flipper Zero scan results to `Detection` objects |
| `scanner/system/SystemCellularScanner.kt` | 663 | System-privileged cellular scanner: real IMEI/IMSI, continuous monitoring |
| `security/AppLockManager.kt` | 931 | App lock: PIN, biometrics, duress PIN detection |
| `security/NukeManager.kt` | 629 | Executes the emergency wipe (database, settings, cache, optional multi-pass overwrite) |
| `shannon/ShannonDiagMonitor.kt` | 665 | Reads Samsung Shannon modem diagnostics from `/dev/umts_dm0` (OEM flavor only) |
| `shannon/ShannonStatusReport.kt` | ~100 | Shannon monitor state as sent to the UI over IPC (`KEY_SHANNON_STATUS`) and shown on the Service Health screen |
| `shannon/ShannonModemIdentity.kt` | ~55 | Modem name from the baseband version prefix (`g5300` / `g5400`), device code name as fallback; never from `ro.hardware.chipname` |
| `shannon/sdm/NasMessageParser.kt` | 680 | Parses layer-3 signalling carried in SDM frames into IMSI-catcher-relevant events |
| `testmode/TestModeOrchestrator.kt` | 722 | Runs test scenarios in the UI process (see Debug & Test Mode) |
| `ui/EmergencyAlertActivity.kt` | 660 | Full-screen alert shown over the lock screen, styled after WEA/CMAS |
| `worker/BackgroundAnalysisWorker.kt` | 781 | Hourly background LLM analysis: batch FP scoring, enrichment prioritization |
| `data/AiSettings.kt` | 719 | AI settings DataStore: engine selection, model paths, analysis preferences |
| `data/MultiProcessDataStore.kt` | 80 | `multiProcessPreferencesDataStore(name)` delegate; required for every preferences store |
| `data/repository/DatabaseKeyMigration.kt` | 283 | SQLCipher key migration/verification; quarantines an unreadable DB as `*.unreadable-<ts>` |
| `ai/PromptSanitizer.kt` | 68 | Strips prompt-injection markers from detection text before it reaches the LLM |
| `monitoring/SatelliteNameMatcher.kt` | 63 | Token-based satellite-operator name matching (avoids "INDOSAT"/"COMCAST" substring false matches) |

### Features added after the core detectors

One row per feature; each package has small, single-purpose files (none over ~600 lines).

| Feature | Where | What |
|---------|-------|------|
| Vendor signatures | `data/model/VendorBleSignatures.kt`, `DetectionPatternsVendorOuis.kt`, `DeviceTypeInfoVendorEntries.kt`, `detection/handler/BleVendorSignatureChecks.kt` | Bluetooth SIG company-ID / member-UUID signatures (camera glasses, Sidewalk endpoint frame, Verkada/Hikvision/Axis, Motorola Solutions) and IEEE OUIs for camera and ALPR makers; BLE check runs as priority 5b |
| Drone Remote ID | `detection/remoteid/` (parser, tracker, snapshot, factory), `service/RemoteIdScanHooks.kt`, `scanner/remoteid/RemoteIdNanScanner.kt`, `ui/components/RemoteId*.kt` | ASTM F3411 over BLE 4/5 (UUID 0xFFFA), WiFi beacon IE (API 30+), opt-in WiFi Aware; one row per drone; drone and operator position in `rawData` |
| UWB awareness | `detection/uwb/UwbCapability.kt` | Phone UWB hardware check and which tracker models carry UWB; the app never ranges |
| Tracker locate | `locate/`, `ui/screens/TrackerLocateScreen.kt` | UI-process low-latency scan, RSSI gauge, address-rotation follower, non-owner play-sound (DULT, AirTag) |
| Device Integrity | `integrity/`, `ui/screens/DeviceIntegrityScreen.kt` | Monitoring-app (stalkerware) audit (`StalkerwareAuditor`, `StalkerwareScorer`), mic/camera in-use monitor, USB findings, 2G exposure; findings are not detections |
| Bug Sweep | `sweep/`, `ui/screens/BugSweep*.kt` | Magnetometer sweep and Camera2 IR-LED spotter; manual findings stored with `DetectionSource.MANUAL_SWEEP` |
| Joined-network monitor | `service/JoinedNetwork*.kt` | Passive network-layer MITM indicators on the connected WiFi; reports through `RogueWifiMonitor.reportAnomaly` |
| TPMS vehicle tail | `detection/tpms/`, `data/TpmsOwnVehicle.kt`, `ui/screens/TpmsSensorsCard.kt`, Flipper message `0x41` | Following by repeated tyre-sensor ID; needs Flipper firmware with TPMS decoders |
| Known cameras | `data/cameras/`, `detection/cameras/KnownCameraProximity.kt`, `service/KnownCameraHooks.kt`, `ui/screens/MapKnownCameraLayer.kt`, `KnownCamerasSettingsScreen.kt` | User-imported camera dataset (GeoJSON / Overpass / CSV), map layer, proximity advisory, corroboration of live ALPR detections |
| Exports | `export/` (escaping, redaction, GPX, GeoJSON, WiGLE CSV), `export/sweep/`, `export/evidence/`, `ui/screens/RouteSweep*.kt`, `EvidenceBundle*.kt` | Route sweep report, WigleWifi-1.6 CSV, passphrase-encrypted `.fyeb` evidence bundle (`docs/EVIDENCE_BUNDLE_FORMAT.md`, `scripts/open_evidence_bundle.py`) |
| Place baselines | `baseline/`, `data/PlaceBaselineRepository.kt`, `service/PlaceBaseline*.kt`, `ui/screens/Places*.kt` | Learns what is normal at a place; changes notifications only |
| Signature packs | `data/sigpack/`, `service/SignaturePackMatcher.kt`, `ui/screens/SignaturePacks*.kt` | Signed, user-imported pattern packs (`docs/SIGNATURE_PACKS.md`, `scripts/sigpack.py`) |
| Scan capture & replay | `capture/`, `service/ServiceCaptureHooks.kt`, `ui/screens/ScanCaptureSection.kt` | See Debug & Test Mode |
| Glanceable surfaces | `surface/`, `service/DetectionAlertNotifications.kt`, `data/SurfaceSettings.kt`, `ui/screens/SurfaceSettingsScreen.kt` | Home-screen widget, Quick Settings tiles, watch-bridged alerts; all run in `:scanning` |
| WiFi monitor mode | `scanner/monitor/` (pcap, radiotap and 802.11 header parsers, aggregator, deauth flood detector, raw-frame detectors, daemon protocol, scanner), `service/WifiMonitorSubsystem.kt`, `service/WifiRawFrameDetections.kt`, shell switch `app/src/oem/java/com/flockyou/monitor/WifiMonitorShellReceiver.kt`, `docs/WIFI_MONITOR_DAEMON.md` | Raw 802.11 frame capture from an OS-side sniffer daemon over a local socket (OEM images that ship it). Receive-only. Access points enter the normal WiFi path through `processWifiResults`; adds real deauth-flood detection and OUI checks of client stations |
| ESP32 USB sniffer | `scanner/esp/` (framing, protocol records, BLE advertising data, board session, USB transport, role assignment, RF energy detector, source arbitration, manager), `service/EspSnifferSubsystem.kt`, `data/EspSnifferSettings.kt`, `ui/screens/EspSnifferSettingsEntry.kt`, firmware in `esp32_sniffer/`, contract in `docs/ESP32_SNIFFER_PROTOCOL.md` | Raw WiFi frames, BLE advertisements, 802.15.4 frames and RF levels from an ESP32 board on USB; all flavours, receive-only, no Flipper. WiFi frames reuse the monitor-mode aggregator and detectors (`RawFrameSource`) |
| WiFi presence check ("active confirm") | `scanner/probes/ActiveConfirmGate.kt`, `ActiveConfirmControl.kt`, `scanner/monitor/PublicActionFrames.kt`, `MonitorActionClient.kt`, `service/ActiveConfirmController.kt`, `ActiveConfirmEngine.kt`, `ui/components/ActiveConfirm.kt`, `ui/screens/ActiveConfirmViewModel.kt` | The one WiFi transmission: one unicast public action frame to a WiFi detection the user picked, answer "acknowledged" or not, through the monitor daemon's `ACTION` command. Sent by the scanning service only, behind the active-probe authorization gate |
| Shannon modem diagnostics | `shannon/` (capability detector, modem identity, diag monitor, reconnect policy, status report), `shannon/sdm/` (SDM frame parser, commands, NAS parser), `oem/SHANNON_INTEGRATION.md`, `oem/sepolicy/`, `docs/shannon-modem-diagnostic-implementation.md` | NAS signalling (RRC is not requested or decoded) from Samsung Shannon modems (`/dev/umts_dm0`) for IMSI-catcher evidence. OEM flavor only (`FEATURE_SHANNON_DIAG_ENABLED` is false in sideload and system); needs an image that grants access to the node. Broadcasts `com.flockyou.SHANNON_SDM_ANOMALY` |
| Quiet trackers | `data/QuietTrackerPolicy.kt`, `service/QuietTrackerGate.kt`, `DetectionSettings.quietAirTags` / `quietTiles` / `quietSmartTags` | Per-brand switches, off by default, that hold back the alert and hide the History row (and tracker-only pattern cards) of ordinary AirTags, Tiles and SmartTags; rules in Key Constraints |
| Design system | `design-system/` (not in the APK), `scripts/design_tokens.py`, `ui/theme/FlockTokens.kt`, generated `ui/theme/DesignTokens.kt`, `ui/components/SeverityComponents.kt`, `FeedbackStates.kt`, `SettingsRows.kt`, `ConfirmDialog.kt` | Tokens, shared components, preview cards for `/design-sync`; `design-system/ADOPTION.md` is the checklist for a new screen |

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

Creates privilege-appropriate scanner implementations:

```
ScannerFactory.createWifiScanner()       → StandardWifiScanner or SystemWifiScanner
ScannerFactory.createBluetoothScanner()  → StandardBluetoothScanner or SystemBluetoothScanner
ScannerFactory.createCellularScanner()   → StandardCellularScanner or SystemCellularScanner
```

`ScanningService` does not use the factory: it consumes platform scan results directly. `ScannerFactory.setTestMode(...)` and the mock scanners have no caller in the service, so they do not put data through the real handlers (see Debug & Test Mode).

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

Each protocol has a `DetectionHandler<T : DetectionContext>` with methods: `analyze(context)`, `matchesPattern(scanResult)`, `generatePrompt(detection)`, `getDeviceProfile(deviceType)`, `getThresholds()`.

**1. BLUETOOTH_LE** (`BleDetectionHandler` plus its `Ble*.kt` split files)
- **Context**: `DetectionContext.BluetoothLe` - deviceName, macAddress, serviceUuids, manufacturerData, advertisementData, isConnectable, txPowerLevel
- **Pattern matching**: BLE name regex, service UUID lookup, manufacturer ID (Apple 0x004C, Samsung 0x0075, Tile 0x067C, Google 0x00E0, Nordic 0x0059; Tile also by SIG member UUIDs 0xFEED/0xFEEC/0xFD84/0xFD83), Raven gunshot detector UUIDs
- **Behavioral detection**: Advertising rate spikes (Axon Signal: 20+ pps), BLE spam (Flipper: 30+ Apple devices in 20s), tracker following (sighting history across locations), RSSI history for proximity
- **Thresholds**: RSSI min -90, proximity alert -50, immediate proximity -40, rate limit 30s
- **Detects**: AirTag, Tile, SmartTag, Flipper Zero (all firmware variants), body cameras (Axon, Motorola), Raven gunshot detectors, police radios, Hak5 tools, Proxmark, HackRF, smart home IoT

**2. WIFI** (`WifiDetectionHandler`)
- **Context**: `DetectionContext.WiFi` - ssid, bssid, channel, frequency, capabilities, isHidden, seenCount
- **Pattern matching**: SSID regex patterns, MAC OUI prefix lookup
- **Behavioral detection**: Evil twin (same SSID, different BSSID), deauth attack rate, hidden camera patterns, following network (same AP at multiple user locations), surveillance van signatures
- **Detects**: Flock Safety ALPR, Cellebrite UFED, GrayKey, police tech WiFi hotspots, WiFi Pineapple, rogue APs, hidden cameras, retail analytics

**3. CELLULAR** (`CellularDetectionHandler`; monitoring in `service/CellularMonitor*.kt`)
- **Context**: `DetectionContext.Cellular` - mcc, mnc, lac, cid, psc, arfcn, networkType, isRoaming, previousCellInfo
- **Detection methods**: Encryption downgrade (5G/4G→2G), suspicious MCC-MNC (001-01, 999-99), rapid cell switching, signal spike (>25 dBm change), LAC/TAC anomaly, unknown cell tower
- **State tracking**: Cell tower trust database (trusted after 5 sightings), signal strength baseline, movement detection (stationary vs moving)
- **Thresholds** (`CellularMonitor` companion): Signal spike 25 dBm within 5 s, rapid switch 5/min stationary (or movement unknown) or 12/min moving

**4. GNSS** (`GnssDetectionHandler`)
- **Context**: `DetectionContext.Gnss` - satellites (list of SatelliteInfo), hdop, pdop, fixType, cn0DbHz, agcLevel
- **Detection methods**: Spoofing (uniform C/N0 variance < 0.15), jamming (signal loss), signal anomaly, geometry anomaly (impossible positions), clock anomaly (timing discontinuity), multipath (reflection interference), constellation anomaly
- **Confirmation methods**: Cell tower triangulation, WiFi positioning cross-check, accelerometer consistency, altitude sanity, NTP time comparison, Galileo OSNMA authentication
- **Note**: Disabled by default (high false positive rate in urban environments). Enabled in PARANOID preset.

**5. AUDIO** (`UltrasonicDetectionHandler`)
- **Context**: `DetectionContext.Audio` - frequencyHz, amplitudeDb, duration, spectralPeaks, modulationType, isUltrasonic
- **Detection range**: 17,500-22,000 Hz via AudioRecord + FFT (4096 window, 44100 sample rate)
- **Detection methods**: Ad tracking beacons (SilverPush, Alphonso), TV attribution, retail beacons (Shopkick), cross-device linking, continuous monitoring
- **Thresholds**: Min amplitude -35.0 dB
- **Note**: Disabled by default (`enableUltrasonicDetection = false`); needs the microphone consent acknowledgement.

**6. RF** (`RfDetectionHandler`)
- **Context**: `DetectionContext.RfSpectrum` - frequencyHz, bandwidthHz, powerDbm, modulationType, signalType, isAnomaly
- **Detection methods**: RF jammer, drone, surveillance area, spectrum anomaly, hidden transmitter
- **Sub-GHz frequencies**: 315, 433, 868, 915 MHz
- **Note**: Disabled by default (requires Flipper Zero or system-level RF access). Enabled in PARANOID preset.

**7. SATELLITE** (`SatelliteDetectionHandler`)
- **Context**: `DetectionContext.Satellite` - satelliteId, orbitType, elevation, azimuth, expectedTiming, actualTiming, handoffReason
- **Detection methods**: Unexpected NTN connection, forced handoff, suspicious NTN parameters, timing anomaly, downgrade to satellite
- **Analysis**: Orbital type from provider (LEO/MEO/GEO), provider identification (Starlink etc.), terrestrial coverage assessment. There is no RTT measurement: the network RTT probe was removed (it sent traffic off-device and Android exposes no radio RTT for NTN), so `measuredRttMs` is always null and `estimatedOrbit` stays UNKNOWN; the UI hides those rows.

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
- 1.5: All trackers (AIRTAG, TILE_TRACKER, SAMSUNG_SMARTTAG, GENERIC_BLE_TRACKER), SURVEILLANCE_VAN, VEHICLE_TPMS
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

### Detection Display & Settings UI

**Settings flow**: User changes a setting in `DetectionSettingsScreen` → `DetectionSettingsViewModel` → `DetectionSettingsRepository` (multi-process DataStore). The `:scanning` process reads the same DataStore file directly: `ScanningService.startSettingsCollectors()` (`service/ServiceSettingsCollectors.kt`) collects `detectionSettingsRepository.settings` and pushes changes into the detectors. Settings do not travel over the Messenger IPC.

**Threshold sliders**: the collector calls `applyThresholds(...)` on `BleDetectionHandler`, `WifiDetectionHandler`, `RogueWifiMonitor`, `CellularMonitor`, `GnssSatelliteMonitor`, `RfSignalAnalyzer` and `UltrasonicDetector`. `detection/config/ThresholdMapping.kt` converts slider values to detector thresholds relative to the slider's own default (additive for dBm/dB/Hz, proportional for durations/counts), so default sliders reproduce the built-in constants exactly. A new slider needs a mapping there plus a use in the detector, otherwise it is saved but has no effect.

**DetectionSettingsScreen**: Tab-based UI with 7 categories (Cellular, Satellite, BLE, WiFi, GNSS, RF, Ultrasonic). Each category has a `DetectionCategoryCard` showing: master toggle, "X of Y patterns enabled" badge, expandable individual pattern toggles with descriptions, collapsible threshold sliders (RSSI, timing, signal), and reset-to-defaults button.

**Main detection display** (split across `MainScreen.kt`, `MainScreenFlipperTab.kt`, `DetectionDetailSheet.kt`, `FilterBottomSheet.kt`, `MainScreenDialogs.kt`): History tab with `SwipeableDetectionCard` list (in `ui/components/SwipeableDetectionCard.kt`; swipe for Mark Reviewed / Mark False Positive), filter chips in `FilterBottomSheet.kt` (threat level, device type, protocol, time range, signal strength, FP hiding threshold), pull-to-refresh. Map tab shows clustered markers color-coded by threat level via OSMDroid. Detection details in `DetectionDetailSheet.kt`. Flipper tab in `MainScreenFlipperTab.kt`.

**Broadcast intents** for automation (Tasker/Automate integration):
- `com.flockyou.DETECTION` - BLE/WiFi device
- `com.flockyou.CELLULAR_ANOMALY` - IMSI catcher/cell anomaly
- `com.flockyou.SATELLITE_ANOMALY` - NTN/satellite threat
- `com.flockyou.WIFI_ANOMALY` - Evil twin/deauth
- `com.flockyou.RF_ANOMALY` - Jammer/drone
- `com.flockyou.ULTRASONIC` - Ultrasonic beacon

### LLM Assessment System (`ai/`)

**Engine fallback chain** (`LlmEngineManager`): User selection → AUTO mode → Gemini Nano → MediaPipe → Rule-based.

| Engine | Requirements | Format | Speed |
|--------|-------------|--------|-------|
| Gemini Nano | Pixel 8+, Android 14+, AICore | ML Kit managed | Best quality, NPU |
| MediaPipe (Gemma 1B/2B) | Most devices | `.task` or `.bin` (NOT raw GGUF) | Good, CPU/GPU |
| Rule-Based | Always available | DeviceTypeProfileRegistry | <10ms, no model |

**Analysis flow** (`DetectionAnalyzer.analyzeProgressively()` - split across `DetectionAnalyzer.kt`, `PatternAnalyzer.kt`, `AnalysisHelpers.kt`):
1. Check cache → instant return if hit
2. Emit rule-based result immediately (<10ms) via `DescriptionGenerator`
3. Launch LLM analysis in background
4. Cross-detection patterns analyzed by `PatternAnalyzer` (coordinated surveillance, following, clustering)
5. Contextual insights gathered by `AnalysisHelpers`
6. Emit LLM result when complete

**Enriched heuristics**: Handlers provide structured data to LLM prompts via `EnrichedDetectorData` (e.g., IMSI catcher score, encryption downgrade chain, C/N0 uniformity analysis, tracker sighting history). Cached with detection ID in `EnrichedDataCache`.

**False positive analysis** (`FalsePositiveAnalyzer`): Multi-layer FP detection using location patterns (home/work/safe areas), time-of-day context, and LLM-enhanced compact prompts. Batch-processed via `BackgroundAnalysisWorker` (periodic, every 45 minutes; default batch 15 detections, 5-25).

**Cross-domain correlation** (`CrossDomainAnalyzer`):
- IMSI Catcher Combo (CRITICAL): Cell anomaly + GNSS spoofing within 5 min → 2.5x multiplier
- Following Pattern (HIGH): Same device at 3+ locations → 1.5x
- Coordinated Surveillance (CRITICAL/HIGH): Multiple protocols within 100m and 10 min → 2.0x
- Tracker Network (HIGH): Multiple trackers from same manufacturer → 1.8x
- Timing Correlation → 1.4x
- Spatial Clustering (HIGH): 3+ devices within 200m → 1.3x

**Prompt system** (4 template files, chosen by `PromptSelector`): `PromptTemplates` (single-detection full prompts + data classes), `EnrichedPromptTemplates` (detector-specific enriched prompts), `BatchPromptTemplates` (multi-detection pattern/summary prompts), `CompactPromptTemplates` (50-70% smaller for smaller models). `DescriptionGenerator` provides rule-based fallback descriptions. Input sanitization strips prompt injection markers like `<start_of_turn>`, `[INST]`.

### Debug & Test Mode (`testmode/`)

**TestModeOrchestrator**: Manages test scenarios and writes their mock detections to the repository (see "How scenarios run"; it does not drive the real detection pipeline).

**Test scenarios** (`testmode/TestScenario.kt`): Tracker Following, Cell Site Simulator (StingRay), GPS Spoofing, Surveillance Camera Network, Ultrasonic Tracking Beacon, High Threat Environment, Normal Environment (for FP testing), Drone Surveillance, Camera Glasses & Other ALPR, Vehicle Tail (TPMS).

**How scenarios run**: `TestModeOrchestrator` runs in the UI process and writes detections for the scenario's mock devices straight to the repository; `testmode/TestModeClassifier.kt` types each mock with the real signature database. It does not go through `ScanningService` or the handlers. Rows carry `[TEST_MODE` at the start of `matchedPatterns`. Config: `TestModeConfig(enabled, activeScenarioId, dataEmissionIntervalMs=3000)`.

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

4. **Handler file** (if custom logic needed beyond pattern matching) - Add detection logic in the appropriate handler. Add LLM prompt generation for the new device type via `generatePrompt()`.

5. **`ui/components/ThemeExtensions.kt`** - Add icon mapping if custom icon needed (emoji from DeviceType is used by default). For card display customization, see `ui/components/DetectionCard.kt`.

6. **Tests** - Pattern regex positive/negative test cases, impact factor existence test.

### Connecting to Settings

New patterns are automatically available in the settings UI when added to the appropriate pattern enum in `DetectionSettings.kt`:
- Add to `BlePattern`, `WifiPattern`, `CellularPattern`, `GnssPattern`, `RfPattern`, `UltrasonicPattern`, or `SatellitePattern` enum
- Set `displayName` and `defaultEnabled` on the enum value
- The `DetectionCategoryCard` UI will automatically render the toggle
- Update `ProtectionPreset.kt` to include/exclude the pattern from each preset (ESSENTIAL, BALANCED, PARANOID)
- Threshold changes: add fields to the protocol's threshold data class (e.g., `BleThresholds`, `WifiThresholds`)

### LLM Assessment Integration

Add a `DeviceTypeInfo` entry in `data/model/DeviceTypeInfoEntries.kt` with: description (what the device is), capabilities (what it can do), privacyConcerns (data collection, retention, access), recommendations (how to verify, what to do), and realWorldSources (URLs). This info is automatically included in LLM prompts via `generatePrompt()` in the handler.

For enriched heuristic data: add fields to the appropriate `EnrichedDetectorData` subclass and populate them in the handler's `analyze()` method. The `DetectionAnalyzer` will automatically include enriched data in prompts when available.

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
5. Handler file if custom logic needed (e.g., `BleDetectionHandler.kt`)
6. `ui/components/ThemeExtensions.kt` - add icon if needed
7. `data/DetectionSettings.kt` - add to pattern enum, `data/ProtectionPreset.kt` - add to presets
8. Tests: pattern regex, impact factor, handler logic

**Tuning detection thresholds?**
- Global thresholds: `detection/config/DetectionConstants.kt` (centralized constants for all 7 protocols)
- Per-protocol config: `detection/config/DetectionConfig.kt`
- User-facing threshold sliders: `data/DetectionSettings.kt` (threshold data classes)
- Preset multipliers: `data/ProtectionPreset.kt`

**Adding UI components?**
- Theme helpers (colors, icons): `ui/components/ThemeExtensions.kt`
- Scanning status indicators: `ui/components/StatusComponents.kt`
- Detection card display: `ui/components/DetectionCard.kt`
- Swipe behavior: `ui/components/SwipeableDetectionCard.kt`
- Generic composables (empty state, settings rows): `ui/components/CommonComponents.kt`

**Changing main screen behavior?**
- Tab scaffold/layout: `ui/screens/MainScreen.kt`
- Flipper tab: `ui/screens/MainScreenFlipperTab.kt`
- Detection detail sheet: `ui/screens/DetectionDetailSheet.kt`
- Filter UI: `ui/screens/FilterBottomSheet.kt`
- Dialogs: `ui/screens/MainScreenDialogs.kt`

**Changing ViewModel logic?**
- Core state/lifecycle: `ui/screens/MainViewModel.kt`
- Filter/sort logic: `ui/screens/MainViewModelFilters.kt`
- Settings mutations: `ui/screens/MainViewModelSettings.kt`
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
**Changing what Quiet trackers hides?** -> `data/QuietTrackerPolicy.kt` (rule), `service/QuietTrackerGate.kt` (alert gate)
**Adding device info for LLM context?** -> `data/model/DeviceTypeInfoEntries.kt`

## Key Constraints

- **File size invariant**: No file should exceed ~1,500 lines. Most should be under 800. When a file grows beyond this, split it along responsibility boundaries using extension functions to maintain access to parent class state. See the Architecture section for split file conventions.
- **Privacy invariant**: Never add code that sends data off-device. No telemetry, no cloud APIs, no analytics. The WiFi presence check is the single deliberate exception in which the phone emits a frame: owner-approved, gated, one fixed frame with no detection data in it. It is not a precedent for any other transmission.
- **Privilege awareness**: Code must handle all three privilege modes (sideload/system/OEM). Use `ScannerFactory` and `PrivilegeMode` for capability branching.
- **ProGuard rules** (`app/proguard-rules.pro`): Uses conservative `-keepnames` for the entire app package, and keeps all field names (`-keepclassmembers ... <fields>`) and enum members for Gson. Add keep rules for any new classes involved in serialization, reflection, or IPC.
- **Database migrations**: Room DB is SQLCipher-encrypted. Schema changes require proper migration handling.
- **ThreatLevel comparisons**: the enum is declared `CRITICAL, HIGH, MEDIUM, LOW, INFO`, so `ordinal` and `compareTo` run backwards. Always compare and sort with `ThreatLevel.severity` (INFO = 0 … CRITICAL = 4), e.g. `a.severity >= ThreatLevel.HIGH.severity`, `sortedByDescending { it.threatLevel.severity }`.
- **DataStore is multi-process**: the UI and the `:scanning` service are separate processes. Declare every preferences store with `by multiProcessPreferencesDataStore(name = "...")` (`data/MultiProcessDataStore.kt`), never the stock `preferencesDataStore`; a single-process store caches per process and the other process never sees the change.
- **Registry values**: take OUIs from the bundled IEEE list (`assets/oui.csv`) and Bluetooth company IDs / member UUIDs from the Bluetooth SIG assigned numbers, and cite the source in a comment. Do not write them from memory.
- **Android scan throttling**: BLE (duty cycling on Android 8+) and WiFi (4 scans per 2 minutes on Android 9+) are throttled on sideload; system/OEM modes bypass these limits.
- **A missing signal reading is unknown, never a value**: rssi 0 or outside -120..-10 is stored as 0 with `SignalStrength.UNKNOWN`. Check `isMeasuredRssi` (`data/model/MeasuredRssi.kt`; WiFi path: `WifiRssi` in `service/RogueWifiSignal.kt`) before any signal maths or "close by" rule. In the UI use `Detection.signalReading()` / `measuredDbm()` (`ui/components/SignalReading.kt`); never print the stored `signalStrength` next to a live rssi.
- **Level and score agree**: the threat level is authoritative and the score is clamped into its band by `ThreatScoring.reconcile`, applied on every write path. Do not set one without the other.
- **BLE identity**: BLE rows merge on exact address only (`detection/framework/BleIdentityPolicy.kt`). Never merge BLE detections across addresses by type, name, manufacturer or UUID. Address-rotation links live only in `detection/framework/TrackerFollowingLedger.kt`, which is also the one source of "N distinct locations" for tracker rows and the Following card.
- **Own devices**: a name or SSID key must never make a device "mine" for tracking alerts; only an exact address does (`service/OwnDeviceTrackingGate.kt`). Attack detections cannot be marked.
- **One weak indicator is not a high score**: a lone fleet-router OUI, a generic vehicle-style SSID or a bare toll brand name is recorded LOW and keeps its old score only with corroboration (`service/RogueWifiVehicleRules.kt`). Which alerts are posted quietly is decided in `service/AlertPrecisionPolicy.kt`; CRITICAL, behavioural and impact >= 1.5 detections are never quiet.
- **matchedPatterns**: never split it on commas. Non-UI code uses `MatchedPatterns.parse` / `merge` (`data/model/MatchedPatterns.kt`); the UI goes through `splitMatchedPatterns()` (`ui/components/MatchedPatterns.kt`). A newer line of the same kind replaces the older one.
- **Re-sightings refresh the row**: a subsystem collector that finds a stored row must update last seen, seen count and the latest analysis text (`recordSubsystemResighting`, `recordWifiAnomalyResighting`), never drop the sighting.
- **BLE scan filters**: Android suspends a scan started without filters while the screen is off. `scanner/BleScanFilterPolicy.kt` (AOSP rules cited there) gives the list: unfiltered with the screen on, non-empty advertising-data-type filters with the screen off. Never put an empty `ScanFilter` in a list that must count as filtered: on a strict stack one empty filter makes the whole scan unfiltered (that was the v0.0.6 bug). The filter state is logged at warning level because release builds strip debug logs.
- **Analysis text** is a markdown subset drawn with `MarkdownLiteText` (`ui/components/MarkdownLite.kt`); pass radio-supplied strings (names, SSIDs) as `literals`. No HTML or WebView. Counts, a/an and durations in user-facing text go through `util/CopyText.kt`.
- **History list time is last seen** (`lastSeenAt()`), for sort, group and label alike; the list does not re-sort by itself (`ui/screens/StableListOrder.kt`).
- **Release version**: `FLOCKYOU_VERSION_NAME` / `FLOCKYOU_VERSION_CODE` (Gradle property or env, passed by the release workflows) set the version; the default stays 1.0.0 / 1 for local and image builds.
- **Foreground-service types**: `service/ForegroundServiceTypes.kt` picks the types; microphone only when ultrasonic is enabled and permitted, with a fallback instead of a crash when the type is refused.
- **WiFi in deep doze**: `WifiManager.startScan()` is refused for every caller while `PowerManager.isDeviceIdleMode()` is true. That is a pause, not an error: no backoff, no watchdog restart, status `SubsystemStatus.Paused` (`service/WifiIdleScanPolicy.kt`, AOSP lines cited). Privileged installs holding `NETWORK_SETTINGS` keep scanning through `WifiScanner` (`scanner/system/WifiScannerIdleBridge.kt`); sideload cannot.
- **Cellular baseline before first evaluation**: `CellularMonitor.processSnapshot` must not run before `loadPersistedData` has opened `baselineGate` (`service/CellularMonitorRestore.kt`); new start-up work goes in the gate's ready action. The anomaly list is rebuilt from stored detections after a restart.
- **Neighbour / timing-advance rules are weak signals**: `CellularNeighbourWatch` (neighbour list collapse, LTE timing advance near zero) adds a few points to the IMSI score and, alone or together, never lifts a report above MEDIUM (`RADIO_RULES_ALONE_MAX_SCORE`); only next to another contributing factor is the score uncapped. Stale or repeated `CellInfo` must not feed it, a handover is a settle time and never corroboration, and a trusted cell never triggers the timing-advance rule. Their factor texts must not contain "unknown", "signal spiked" or "Cell changed while" (the analysis picks its primary type by matching those words).
- **Registration-aware cellular scoring**: identifier disclosures and network rejects are both judged with `RegistrationStateTracker.context()`; only HOME/ROAMING on the WWAN transport is "registered" (IWLAN and emergency-only are not). A refused SIM retrying registration is not an IMSI catcher.
- **Long-running detectors never give up**: bounded backoff with a ceiling, and a stable access state reported once (`shannon/ShannonReconnectPolicy.kt`). Writing to `/dev/umts_dm0` needs an image that grants it (node mode 0666 and `write` for the platform app domains); without it `ShannonCapabilityDetector` (which requires read and write) reports access denied and the monitor is not started; if the check passes and the open is refused, the monitor reports it once and re-checks every 30 minutes. The state reaches the UI as `ShannonStatusReport` (`KEY_SHANNON_STATUS`) and is shown on the Service Health screen; with the feature flag off it reads "Not available on this build".
- **Remote ID rows have four methods**: a drone's row can carry `DRONE_REMOTE_ID`, `DRONE_INTERCEPT`, `DRONE_CIRCLING` or `DRONE_FOLLOWING`. Recognise one with `DroneFlightPattern.isRemoteIdMethod(method)`, never `== DRONE_REMOTE_ID`; the DAO queries list all four names, so a new flight pattern must be added there too. The row's method and level are never lowered; the current state is in the snapshot.
- **Drone flight patterns** (`detection/remoteid/DroneFlightPatternAnalyzer.kt`, thresholds in `DetectionConstants.RemoteIdFlight`) are judged on the drone's track relative to the phone and are never guessed without a phone fix. Live drone data reaches the UI through the detection row (`RemoteIdSnapshot` in `rawData`: `track`, `flightStatus`, `flightPattern`, `flightDetail`); the phone's own positions are never written there. The live map layer is `ui/components/RemoteIdLiveMapLayer.kt` with its screen wiring in `ui/screens/MapLiveDroneLayer.kt`.
- **Event-style alert wording**: `alertUser(..., alertText = AlertTextOverride(title, text))`; ignored on redacted alerts.
- **Reading `/dev/umts_dm0`**: the node's `read()` returns 0 when no frame is queued (it waits at most 100 ms), and a Java stream reports that as end of stream. Read it with `Os.poll` + `Os.read` only (`shannon/ShannonDiagMonitor.kt`); 0 bytes means "nothing yet". The node has one receive queue shared by all openers, so another reader (the vendor DM daemon) takes frames this app then never sees; silence is the `NO_DATA` state (`ShannonNoDataWatch`), not a reconnect fault.
- **Quiet trackers** (`DetectionSettings.quietAirTags` / `quietTiles` / `quietSmartTags`, per brand, all off by default; rule in `data/QuietTrackerPolicy.kt`, service gate in `service/QuietTrackerGate.kt`): only remove the alert and the History row of an ordinary `AIRTAG` / `TILE_TRACKER` / `SAMSUNG_SMARTTAG`; detection, storage, sighting history, following ledger, correlation and the automation broadcast are unchanged. Never applies to behavioural/following, HIGH or above, user-confirmed detections, or members of a correlation that counts (every correlation except a tracker-network / spatial-cluster / timing one made only of ordinary consumer trackers); these exceptions are fixed, do not make them configurable. Generic and unknown trackers are never covered. Every Apple Find My advert is classified `AIRTAG`, so that switch covers third-party Find My tags too. A "Tracker Network" / "Spatial Clustering" pattern card whose members are all ordinary trackers of quieted brands is hidden with them (`QuietTrackerPolicy.isQuietedCard`, display only, never another correlation type, never without the "Show" row on screen). A list that hides rows must use `QuietTrackerPolicy.visible` and show `QuietTrackersHiddenRow`; do not hide on a screen with no "Show" control (map, Nearby devices and Android Auto do not hide).
- **Detection accuracy**: False positives are annoying but false negatives can be dangerous. Err on the side of detection. Never reduce thresholds without documented justification and confirmation that real threats won't be masked.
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
- **Detection rows are one per device** (first seen, last seen, latest location). There is no per-sighting or GPS history; follower inference in the route sweep report depends on that.

## Testing

- Unit tests: `app/src/test/` - JUnit 4 + Mockito + MockK + Coroutines Test + Turbine
- Instrumented tests: `app/src/androidTest/` - Espresso + Compose UI Testing + Hilt Testing
- Test runner: Custom `HiltTestRunner` for instrumented tests
- Min SDK 26 (Android 8.0), Target SDK 34 (Android 14)

## Project Setup

- Android Studio Ladybug (2024.2.1)+, JDK 17, Android SDK 34
- CI: GitHub Actions (`.github/workflows/android-ci.yml`: build and unit tests per flavor, lint, manual release; `release-on-tag.yml`; `design-tokens.yml`; `esp32-sniffer-tests.yml`; `flipper-fap-ci.yml`). `SKIP_FLIPPER_BUILD=true` is the workflow default in `android-ci.yml` and `release-on-tag.yml`; their release build steps and the `bundle-fap` job install `ufbt` and set it to `false`, so release APKs carry a Flipper app built from the same commit (`scripts/ci-check-bundled-fap.sh` fails the job otherwise)
