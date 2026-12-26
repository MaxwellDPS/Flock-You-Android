# File map: UI

All paths relative to `app/src/main/java/com/flockyou/` unless noted. The map lists the main files, not every file. It has no line counts on purpose (they went stale); use `wc -l`. Everything else is in [file-map.md](file-map.md).

## UI Navigation and App Shell

| File | Description |
|------|-------------|
| `ui/navigation/Route.kt` | Sealed `@Serializable` `Route` set, `legacyName` of every route, `Route.isEnabled()` (OEM flags), `isTabDestination`, `ProtectionSensors`, id / cell id / sensor validation |
| `ui/navigation/AppNavHost.kt` | The NavHost: tab graph `Route.Main`, every pushed destination, deep links (`DeepLink.Detection`, `DeepLink.Correlation`), `MainViewModel` scoped to the `Route.Main` entry |
| `ui/navigation/NavTransitions.kt` | Shared-axis transitions (`DesignTokens.Motion.standard`), honours reduced motion |
| `ui/navigation/MainTabsScaffold.kt` | App scaffold around the NavHost: bottom bar only on tab destinations (`mainTabFor`), the app snackbar host, `userMessages` relay, bar insets |
| `ui/navigation/FlockBottomBar.kt` | `FlockBottomBar(selected, onSelect, detectionsBadgeCount)`, `MainTab`, `enabledMainTabs()` (OEM flags remove tabs); bar and items carry `UiTestTags` |
| `ui/EmergencyAlertActivity.kt` | Full-screen alert activity: over the lock screen, never dismisses the keyguard itself, alarm sound / vibration, Silence, "Open detection" with the detection id |
| `ui/EmergencyAlertScreen.kt` | Stateless themed alert UI: static severity tile, pinned actions, advanced Technical details with every intent extra |
| `ui/EmergencyAlertContent.kt` | `buildEmergencyAlertExtras(detection)` / `readEmergencyAlertContent(...)`: the alert's intent extras (pure) |

## UI Screens

All paths below are under `ui/screens/` unless they start with `ui/`.

**Home and Detections**

| File | Description |
|------|-------------|
| `HomeScreen.kt` | Home tab: test-mode banner, hero (its review button opens the "Needs attention" tab of Detections), sensor grid, "More" group (Summary, Flipper, Bug sweep, Route sweep, Drones, Aircraft history), technical details; collects `homeState`, plus the test-mode banner and ephemeral-mode flags |
| `HomeStatusHero.kt` | Status hero: headline, severity chips, last pass, system items (scan error, mic, DB, battery, Shannon, high activity), scan control |
| `HomeSensorGrid.kt` | `homeSensorTiles()` (design order, OEM flags drop tiles, Paused kept) + grid; each tile pushes its sensor route |
| `HomeTechnicalDetails.kt` | Advanced Home: scan status, every subsystem status + raw fields, recent errors, battery, `ServiceFlags`, raw `HomeUiState` fallback |
| `DetectionsScreen.kt` | Detections screen with the tabs All and "Needs attention" (`DetectionsTab`): top bar search, Linked patterns button, sort and overflow menus ("All filters", Route sweep), swipe marks with undo snackbar, empty states |
| `DetectionsAttentionTab.kt` | "Needs attention" tab: MEDIUM and above without a verdict, seen in the last 24 hours, worst first (`needsAttentionDetections`) |
| `DetectionsFilterBar.kt` | Chip row: needs review, min threat, sensor, time range, FP / baseline hiding, FP threshold (advanced), device types, match all/any |
| `DetectionsList.kt` | Date-grouped `SwipeableDetectionRow` list (stable keys + contentType, `UiTestTags.DETECTIONS_LIST` and per-row tags), safe rows dimmed |
| `DetectionStacks.kt` + `ui/components/DetectionStackRow.kt` | Three or more list rows that read the same drawn as one row that opens; which rows never stack is documented in `DetectionStacks.kt` (pure) |
| `MainScreenHistoryList.kt` | `TimeGroupHeader` (sticky day header) and `ListOrderPill` ("list order kept" pill) of the Detections list |
| `StableListOrder.kt` | `reconcileOrder` / `orderIsStale`: the Detections list keeps its order until the user asks to re-sort |
| `FilterBottomSheet.kt` | "All filters" sheet from the Detections overflow: threat level, device type, protocol, time range, signal strength, FP threshold |
| `MainScreenDialogs.kt` | `AiAnalysisResultDialog` (result of an AI analysis started from the detail or debug actions) |
| `DetectionStore.kt` + `LifecycleResume.kt` | Where UI edits of a detection go (Room, or the service's memory in ephemeral mode); a resume counter used as a `remember` key for system state |

**Detection detail**

| File | Description |
|------|-------------|
| `DetectionDetailRoute.kt` | Detail host: per-id state, loading / not found, note + delete dialogs, share / export / navigate intents, AI result attribution |
| `DetectionDetailScreen.kt` | Stateless full-screen detail: section order, overflow menu, "Location, timeline and raw data", Technical details |
| `DetectionDetailHeader.kt` | Hero: plain title, badge + severity word, last seen, meaning; advanced adds score, type, identifier, detector explanation and first/last/seen chips |
| `DetectionDetailBottomBar.kt` | Sticky "It's fine" / "Concerning" bar showing the user's verdict (stored as false positive / confirmed threat) |
| `PlainExplanation.kt` | Pure builder of the plain content: key facts, certainty (from the kind of evidence, never from sighting count), reasons for and against, identifying values |
| `DetectionPlainSections.kt` | The plain cards: key facts, "What to do", "Why we think so", "What your phone picked up" |
| `TagFactsSection.kt` | "What the tag says": facts read from a tracker tag's own broadcast |
| `DetectionSightingTrack.kt` | Timeline events and map track of a detection from its stored sightings (pure) |
| `ai/PlainWords.kt` | Plain title, meaning and severity word per `DeviceType` / method; exhaustive, so a new `DeviceType` needs both |
| `DetectionFlagReasons.kt` | "Why it was flagged": reasons with point estimates from the score basis |
| `DetectionEvidence.kt` | "Evidence" facts per protocol (incl. parsed `rawData` key/values) |
| `DetectionHeuristics.kt` | Heuristic labels (signal confidence, persistence) drawn by the "Threat score" technical group |
| `DetectionLocationSection.kt` | Mini map (private tiles) and coordinates |
| `DetectionDeviceInfoSections.kt` | About / capabilities / privacy concerns / recommendations, Remote ID, UWB, reliability note, Locate, details |
| `DetectionAircraftSection.kt` | "Aircraft" section of a surveillance-aircraft detection: what it broadcast, what the list says, honesty notes |
| `DetectionExplanationSection.kt` | "Explain this": explanation on request at Simple / More detail / Technical, with a line saying whether AI or the app wrote it; own small ViewModel |
| `DetectionAnalysisSection.kt` | FP verdict and category, AI analysis text, analysis and tips |
| `DetectionRawTechnicalSection.kt` | Every raw `Detection` column (nulls shown) + raw hex dump |
| `DetectionTechnicalModel.kt` + `DetectionAnalysisTechModel.kt` | Pure models of the detail's technical panels (score, signal, sightings, identity; analysis and Remote ID) |
| `DetectionShareExport.kt` | Share text and JSON export of a detection |

**Nearby and Map**

| File | Description |
|------|-------------|
| `NearbyDevicesScreen.kt` | Nearby tab: live count line, "Hold list", `CountSegmentedRow` Bluetooth / Wi-Fi / Cell (+ "Zigbee / Thread" with the ESP32 sniffer; an old saved segment key falls back to Bluetooth), first-seen order; quieted trackers behind a `QuietTrackersHiddenRow` |
| `NearbyRows.kt` + `NearbyDeviceRow.kt` | Nearby row models (unique stable keys, tags, random-address shortening, hold-list snapshot) and the row (advanced raw fields) |
| `NearbyDevicesCellularTab.kt` | Nearby "Cell" segment: serving cell, anomalies, seen towers (Material icons, no emoji) |
| `NearbyDevicesCellularDetails.kt` | Technical details of the "Cell" segment: serving cell, anomalies, seen towers |
| `NearbyDevicesDeviceCards.kt` | Icon tint and plain wording of a seen device's RSSI band |
| `NearbyZigbeeSection.kt` | Nearby "Zigbee / Thread" segment: device keys "PAN/ADDRESS" from `MainViewModel.hardwareState`, parsed off the main thread, malformed keys kept |
| `MapScreen.kt` | Map tab: one `MapView` kept alive, clustered detection markers, marker titles follow advanced mode, one bottom sheet; `UiTestTags.MAP_VIEW` |
| `MapChrome.kt` | Floating chrome: pill bar, legend chip, map controls, summary sheet (stateless) |
| `MapSheets.kt` | Map bottom sheets: detection (advanced: every field), known camera, filters; marker title and legend helpers |
| `MapClusterSheet.kt` | Sheet for a tapped group marker: "N detections here", rows most severe first |
| `MapMarkerLayer.kt` | MapView side of the map: marker layer diffed in place, view fitting, tile source, marker sheet (no accuracy circle: it was estimated from signal strength) |
| `MapMarkerClustering.kt` | Pure-Kotlin grid clustering of map markers; runs on `Dispatchers.Default` and in unit tests |
| `MapKnownCameraLayer.kt` + `MapLiveDroneLayer.kt` | Imported camera dataset layer; live Remote ID drone mode (own view models) |
| `MapAdsbLayer.kt` + `MapAdsbSheet.kt` + `ui/components/AdsbLiveMapLayer.kt` | Live aircraft mode of the map (own view model), the aircraft sheet, the osmdroid layer; hidden without an aircraft source (`adsbFeatureVisible`) |
| `drones/DronesScreen.kt` + `DronesPanels.kt` + `DroneReplayPanel.kt` + `DronesViewModel.kt` | Drones map (`Route.Drones`), Map design: full-bleed map, floating chrome (`MapRoundButton`, `MapControlsColumn`), bottom sheet (`DronesSheet`) with live drone cards (facts from `DroneInfo`), recorded flights and the flight replay (slider, 10 s skip, 1× to 60×). Phone position from `DronesViewModel.userPosition` (last known fix, not stored). The replay position is its own flow (`replayPositionMs`), read only by the overlay and the transport, so playback does not recompose the screen. Live drones come from `LiveDroneMapViewModel` |
| `drones/DronesMapCamera.kt` | Camera arithmetic of the Drones map: keeps points clear of the header and the sheet (pure) |

**Sensor screens** (all on the `ui/components/sensor/SensorScreen.kt` template)

| File | Description |
|------|-------------|
| `CellularSensorScreen.kt` | Cellular sensor screen (`Route.Cellular`): alert banner, Connected now (opens Cell info), 24 h strip, recent towers (open Tower detail), timeline link, anomalies, explainer |
| `CellularSensorSections.kt` + `CellularSensorTechnical.kt` | Cellular cards and pure text helpers; advanced Technical details (serving cell, cell info report, Shannon diag status with payload, export counts, sensor diagnostics) |
| `CellInfoScreen.kt` + `CellInfoSections.kt` + `CellInfoFormat.kt` | Cell info page (`Route.CellInfo`): serving cell(s) per SIM, every neighbour, Shannon modem diag; UI model built off the main thread (missing values read "Unknown") |
| `cellhistory/CellTimelineScreen.kt` | Tower timeline (`Route.CellTimeline`): search + chips, `ObservationMap` synced with the list (stacked / side by side from 600 dp), paging, private-mode banner, advanced list/map Technical details |
| `cellhistory/CellTimelineFilters.kt` + `CellTimelineList.kt` + `CellTimelineMapPane.kt` | Chip row (date, generation, trust, anomalies, SIM, event type, Clear); day-grouped event rows (advanced: identifier chips + raw fields); map pane |
| `cellhistory/CellTimelineModels.kt` + `CellTimelineTowers.kt` | Timeline UI models; recent-tower rows |
| `cellhistory/CellTowerDetailScreen.kt` + `CellTowerDetailSections.kt` | Tower detail (`Route.CellTower(cellId)`): trust state, sightings map (user positions only), overview, paged sightings and events |
| `WifiSecurityScreen.kt` | Wi-Fi sensor screen, one list without tabs: threat banner, Scanning, Flagged networks, Wi-Fi threats, history, events; Paused (device idle) kept; lists prepared off the main thread (`prepareWifiScreenModel`) |
| `WifiSensorSections.kt` + `WifiSensorScanning.kt` + `WifiSensorTechnical.kt` | Hero / anomaly / network cards; the "Scanning" card (idle pause, raw frame capture state); network details and advanced environment, scan statistics, rogue-WiFi export summary |
| `WifiThrottleStatusSection.kt` | Wi-Fi scan throttle and device-idle state (`WifiIdleNotice`, `SubsystemStatus.Paused` wording) |
| `BluetoothSensorScreen.kt` + `BluetoothSensorSections.kt` + `BluetoothSensorTechnical.kt` | Bluetooth LE sensor screen (`Route.Bluetooth`): hero, 24 h detections, nearby preview ("See all in Nearby"), read-only scan settings per privilege mode; Technical details and BLE diagnostics |
| `SatelliteDetectionScreen.kt` | Satellite + GNSS sensor screen (`Route.SatelliteDetection`, `Route.Gnss` opens the GNSS tab): tabs Overview, Satellite link, GNSS, Anomalies, Coverage & rules |
| `SatelliteOverviewTab.kt` + `SatelliteDetectionConnectionCards.kt` | Overview tab (satellite link grid, position); Satellite link tab with the connection history (simple: 24 h, advanced: every event) |
| `SatelliteLinkExplained.kt` | Values of the satellite link, each with a line saying what it means |
| `SatelliteDetectionAnomaliesTab.kt` + `SatelliteDetectionCoverageRulesTab.kt` + `SatelliteDetectionSupportCards.kt` | Anomalies by category; direct-to-device carriers, Skylo SOS regions and rules; "What this sensor watches" and phone support |
| `GnssSensorTab.kt` + `SatelliteDetectionGnssCards.kt` + `GnssSensorTechnical.kt` | GNSS tab items (hero, constellations, events, anomalies) and shared helpers; raw measurements, per-satellite C/N0, analyses in Technical details |
| `SatelliteSensorTechnical.kt` | Satellite link Technical details: connection parameters, NR-ARFCN analysis, RTT / orbit (never measured), raw API state, satellite cell info, API support, data-collection matrix, diagnostics |
| `UltrasonicDetectionScreen.kt` | Ultrasonic sensor screen: banners (mic refused, not scanning), hero, 18-22 kHz band card, 24 h strip, beacons, anomalies, events |
| `UltrasonicSensorSections.kt` + `UltrasonicSensorTechnical.kt` + `UltrasonicFormat.kt` | Banners, hero, band card, event rows, anomaly cards, explainers; beacon cards and advanced Technical details; kHz / dB formatting |
| `RfDetectionScreen.kt` | RF sensor screen: one list with RF analysis and the Flipper Zero section (`FLIPPER_ZERO_ENABLED`, also `Route.Flipper`); advanced overflow "Export debug info" |
| `RfSensorSections.kt` + `RfFlaggedSignals.kt` + `RfSubGhzActivity.kt` + `RfFlipperConnection.kt` + `RfSensorTechnical.kt` | RF analysis lists (`rfAnalysisLists`), risk hero, drone cards; "Flagged signals" rows; sub-GHz band bars; Flipper connection card; noise / congestion / band details, RF diagnostics, debug export share |
| `FlipperSensorTab.kt` + `FlipperSensorTechnical.kt` | Flipper items of the RF screen (connection, status, result switches, TPMS); every Flipper state field through `RawFieldsSection` |
| `MainScreenFlipperTab.kt` + `MainScreenFlipperConnection.kt` + `MainScreenFlipperStatus.kt` + `MainScreenFlipperScanControls.kt` | Flipper empty state; connection, status and result controls. Flock Bridge install help (steps, save the bundled .fap to a file) is in `FlipperFapHelp.kt`; the app does not install over the serial link |
| `MainScreenTabRoutes.kt` | `FlipperTabRoute` (the Flipper items as a list of their own; no caller, the RF screen places the items itself), `FilterSheetHost`, `AiAnalysisResultHost` |
| `TpmsSensorsCard.kt` | TPMS sensor items (summary card and sensor rows) |
| `GnssTechnicalModel.kt`, `SatelliteTechnicalModel.kt`, `UltrasonicTechnicalModel.kt`, `RfTechnicalModel.kt`, `FlipperTechnicalModel.kt`, `WifiTechModel.kt` | Pure models of each sensor's Technical details panels, drawn by `ui/components/viz/` |
| `RadioTechBlocks.kt` + `RadioTechVizSupport.kt` | Shared signal and trust gauges and value helpers for the radio panels |
| `SensorHistory.kt` | Pure 24 h hourly bucketing for `SensorHistoryStrip` (called from `MainFeatureFlows.kt` off the main thread) |

**Settings** (hub rows in `settings/SettingsHubSummary.kt`)

| File | Description |
|------|-------------|
| `settings/SettingsHubScreen.kt` + `SettingsHubSummary.kt` | Settings hub (`Route.Settings`): search field, five groups of `SettingsNavRow` with live subtitles (pure `buildSettingsHubState`), ARMED flag, About dialog, footer; advanced Technical details |
| `settings/SettingsSearchIndex.kt` + `SettingsSearchResults.kt` | Settings search: every hub row and notable in-page setting with breadcrumb, keywords and route; ranking (`searchSettings`); results / no-match list |
| `settings/ProtectionScreen.kt` + `ProtectionSections.kt` + `ProtectionSummary.kt` | Settings > Protection > Protection level (`Route.Protection`, also legacy `detection_settings`): preset cards (confirmed), Sensors card with switch, `SensitivitySlider`, quiet trackers (Bluetooth LE row), link to the sensor page; advanced Technical details |
| `settings/ProtectionSensorScreen.kt` | One sensor's page (`Route.ProtectionSensor`): header switch, help, reset (confirmed), "Alerts by device type"; hosts the pattern toggles and every threshold slider |
| `DetectionSettingsComponents.kt` + `DetectionSettingsBleWifi.kt` + `DetectionSettingsWifi.kt` + `DetectionSettingsCellularSatellite.kt` + `DetectionSettingsGnssRfUltrasonic.kt` | Per-sensor `*SettingsContent` (pattern lists, threshold sliders, Wi-Fi raw frame capture switch) and their shared pieces / advanced Technical details |
| `QuietTrackersSetting.kt` + `ScanTimingSettingsState.kt` | Quiet trackers block with its own small ViewModel; persisted scan timing state |
| `AllDetectionsScreen.kt` | Detection rules (`Route.AllDetections`): built-in patterns, categories, custom rules, "Packs" action (Signature packs); advanced-only Technical details tab |
| `AllDetectionsPatternsTab.kt` + `AllDetectionsRulesTabs.kt` + `AllDetectionsRuleSheets.kt` + `AllDetectionsTechnical.kt` | Patterns tab; Categories / Custom rules tabs; add / edit sheets; Technical details (pattern counts, Raven UUIDs, stored heuristic rules) |
| `SignaturePacksScreen.kt` | Signature packs (`Route.SignaturePacks`): import (file picker only), keys, enable / remove (confirmed) |
| `NotificationSettingsScreen.kt` + `NotificationSettingsSections.kt` | Notification settings per threat level and protocol, full-screen alerts, quiet hours |
| `AlertCustomizationScreen.kt` | Alerts by device type and my devices (`Route.AlertCustomization`) |
| `settings/AutomationSettingsScreen.kt` | Alerts > Automation: broadcast switches (`AutomationBroadcastSection`), explainer; advanced intent actions and extras |
| `SurfaceSettingsScreen.kt` | Alerts > Widget, tiles and watch |
| `PlacesScreen.kt` + `PlacesScreenComponents.kt` | Alerts > Places: place list, add place dialog, baseline state |
| `KnownCamerasSettingsScreen.kt` | Alerts > Known cameras: dataset import, info, clear, toggles |
| `SecuritySettingsScreen.kt` + `SecuritySettingsSections.kt` | App lock: PIN, biometrics, lock timing; turning off / removing the PIN confirmed; advanced lock and lockout state (secrets as set / not set) |
| `NukeSettingsScreen.kt` + `NukeTriggerSections.kt` + `NukeArmingPolicy.kt` | Emergency wipe: arm card (ARMED / not armed, arm only once a trigger can fire, confirmed; failed unlocks and the duress PIN count only while the app asks for a PIN, `AppLockManager.pinLockActive`), every trigger group editable while disarmed; pure arming rules |
| `DangerZonePicker.kt` | Danger zone map picker (OSMDroid via `PrivateMapGate`, radius slider saved on release) and the coordinate-entry fallback |
| `PrivacySettingsScreen.kt` + `PrivacySettingsSections.kt` | Data and retention: retention, ephemeral mode, location, Tor, privileged cellular options, microphone consent, clear data; every deleting change confirmed |
| `OemCellularSettingsSection.kt` | Privileged cellular options group (self-contained, reads its own repository) |
| `SettingsScreenSections.kt` | Shared sections of the settings pages: `NetworkPrivacySection` (Tor), `AutomationBroadcastSection`, `DangerZoneSection` (clear-data actions, confirmed) |
| `DeviceIntegrityScreen.kt` | Privacy and security > Device integrity: monitoring-app audit, mic/camera in use, USB, 2G; dismiss findings |
| `FlipperSettingsScreen.kt` | Devices and AI > Flipper Zero: connection, install help, which results are kept, WIPS, RF bands |
| `FlipperSetupWizard.kt` + `FlipperOnboardingComponents.kt` | Flipper Zero setup wizard and its onboarding components |
| `settings/EspSnifferSettingsScreen.kt` | Devices and AI > USB sniffer board (`Route.EspSniffer`, `ESP32_SNIFFER_ENABLED`): switch, capture roles, adapters, boards from `MainViewModel.hardwareState` |
| `settings/EspFirmwareSection.kt` + `EspFirmwareViewModel.kt` | Firmware group of the USB sniffer page: writes the bundled firmware to a board |
| `settings/AdsbSettingsScreen.kt` | Devices and AI > Aircraft receiver (`Route.AdsbReceiver`, `ADSB_ENABLED`): status card, switch, map options; the hub row shows only when a source exists |
| `settings/AdsbWatchListScreen.kt` + `AdsbLeRegistryCard.kt` | Aircraft watch lists (`Route.AdsbWatchList`; signature packs with aircraft addresses) and the built-in law-enforcement list |
| `settings/AdsbHistoryScreen.kt` | Aircraft heard before (`Route.AdsbHistory`, from Home > More) |
| `settings/AirframeSection.kt` + `AircraftPhoto.kt` | Bundled US registry facts of an aircraft; its picture, loaded only on a tap |
| `ActiveProbesScreen.kt` | Devices and AI > Active probes: authorisation dialog, probe configuration and status |
| `ActiveProbeAvailability.kt` + `ActiveProbeInputCards.kt` + `ActiveProbePolicyCards.kt` | Which probe rows can run and why not; probe inputs; consent and geofence cards |
| `PassiveProbeSheet.kt` + `PassiveProbesViewModel.kt` | Sheet of a passive (listen-only) probe: state and hits |
| `ActiveProbeHistoryScreen.kt` + `ActiveProbeRunDetailScreen.kt` + `ActiveProbeRunExportDialog.kt` + `ActiveProbeHistoryViewModel.kt` | Probe run history, one run, and its export (identifying fields are opt-in) |
| `AiSettingsScreen.kt` + `AiSettingsEngineCards.kt` + `AiSettingsModelCards.kt` + `AiSettingsTechnical.kt` | AI settings: engine selection (Gemini Nano only with AICore), model download / delete (confirmed), analysis configuration; advanced Technical details |
| `settings/BackgroundScanningScreen.kt` | System > Background scanning: battery optimisation, start on boot, scan interval sliders, seen-device tracking; advanced power / throttle state |
| `ServiceHealthStatusScreen.kt` | System > Service health: summary, sensors card, threading, memory, battery |
| `ServiceHealthDashboard.kt` + `ServiceHealthDiagnostics.kt` + `ServiceHealthHardware.kt` + `ServiceHealthModel.kt` | Sensors card with filter chip and expandable rows with the watchdog's detector health; raw Wi-Fi capture and USB sniffer rows; pure screen model |
| `ServiceHealthTechModel.kt` | Pure model of the Service health technical panels |
| `settings/AppUpdatesScreen.kt` | System > App updates (`Route.AppUpdates`, `SELF_UPDATE_ENABLED`): check, download, install |
| `settings/DeveloperSettingsScreen.kt` + `DeveloperSettingsSections.kt` | System > Developer (`Route.Developer`): the one Advanced mode switch, Test mode row, debug export / copy, OUI database, stop / force stop (confirmed); advanced build, flags, scan config, detection breakdown, learned signatures |
| `OuiSettingsSection.kt` | OUI database rows of Developer (manifest 13: counts, last update, errors, interval); names the host a download contacts |
| `TestModeSettingsScreen.kt` + `ScanCaptureSection.kt` | Developer > Test mode (`Route.TestMode`): scenarios, simulation settings, "Scan capture & replay" section |
| `OpenSourceLicensesDialog.kt` | Settings dialog showing bundled licence texts (IBM Plex OFL) from `assets/licenses/` |

**Tools, onboarding, lock**

| File | Description |
|------|-------------|
| `TrackerLocateScreen.kt` | Locate a BLE tracker (`Route.TrackerLocate`): RSSI gauge, rotation follower, play sound |
| `BugSweepScreen.kt` + `BugSweepMagnetTab.kt` + `BugSweepIrTab.kt` | Bug sweep (`Route.BugSweep`): magnetometer sweep and IR camera spotter tabs |
| `PeriodSummaryScreen.kt` + `PeriodSummaryViewModel.kt` | Summary of a period (`Route.PeriodSummary`, from Home > More): counted figures, detections to look at first, AI overview on request |
| `RouteSweepScreen.kt` + `RouteSweepTrace.kt` | Route sweep report (`Route.RouteSweep`, from the Map and Detections menus); trace drawn from coordinates only, no tiles |
| `EvidenceBundleScreen.kt` | Evidence bundle export / import (`Route.EvidenceBundle`, from Route sweep) |
| `onboarding/OnboardingScreen.kt` | Permission onboarding flow: welcome, one step per permission group (system dialog in context, background location last and only after foreground, microphone only with Ultrasonic on), essentials check, "Open settings" after a permanent denial |
| `onboarding/OnboardingStepContent.kt` | `OnboardingStepLayout`: progress row, scrolling middle, pinned actions (also used by the battery step) |
| `onboarding/OnboardingPermissionCatalog.kt` | Per-step copy, hue, and the detection methods each permission enables |
| `onboarding/OnboardingTechnicalDetails.kt` | "What this lets Flock You detect" section; advanced Technical details (permission strings, grant state, rationale, minSdk, plan, privilege mode, raw map) |
| `PermissionWizardLogic.kt` | Pure onboarding step model: `OnboardingStep`, plan, next / previous step, essentials, permanent-denial heuristic (unit-tested) |
| `OnboardingGateScreens.kt` | Battery-optimisation step (in the onboarding layout), Getting Started dialog |
| `LockScreen.kt` | App lock: PIN verification (duress looks like success), biometrics, device-credential fallback, lockout, REJECT haptic + shake on a wrong PIN |
| `LockScreenLayout.kt` | `pinDotCount` = max(4, entered), `lockScreenLayout` (two panes in short landscape windows, key sizing), `PinDots`, `NumberPad` |

## UI ViewModels

| File | Description |
|------|-------------|
| `ui/screens/MainViewModel.kt` | Core ViewModel (scoped to `Route.Main`): service connection, feature-slice flows, detection actions |
| `ui/screens/MainFeatureState.kt` + `MainFeatureFlows.kt` | Feature-slice state classes of `MainUiState` and their builders off the main thread; filter / sort / grouping happens here, never in composition |
| `ui/screens/HomeFeatureState.kt` + `HomeFeatureFlows.kt` | `HomeUiState` and its builder (`homeUiStateFlow`, `detectionsBadgeCountFlow`) |
| `ui/screens/DetectionListArrangement.kt` | Pure grouping of the Detections list into sticky-header time groups |
| `ui/screens/MainViewModelFilters.kt` | Filter/sort extension functions on MainViewModel |
| `ui/screens/MainViewModelDetail.kt` + `MainViewModelDeepLink.kt` | `detectionDetailState(id)`: per-id cold flow (detection, enriched data, all related detections, place tag, own device, AI state); deep-link lookup |
| `ui/screens/MainViewModelSensors.kt` | Collectors of the sensor IPC streams into `MainUiState`; per-sensor On/Off switch of the sensor header (ultrasonic needs consent) |
| `ui/screens/MainViewModelFlipper.kt` | Flipper Zero connection extension functions on MainViewModel |
| `ui/screens/MainViewModelDebug.kt` | AI analysis and debug extension functions on MainViewModel |
| `ui/screens/MainViewModelQuietTrackers.kt` + `MainViewModelOwnDevices.kt` + `MainViewModelPlaces.kt` | Quiet tracker filtering, "this is my device" actions, place tags |
| `ui/screens/MainViewModelEphemeral.kt` + `MainViewModelLearn.kt` | Forwards UI-process detections to the service's list in ephemeral mode; "Learn this device" |
| `ui/screens/MainViewModelSettings.kt` | Pointer only: settings state and mutations moved to `SettingsViewModel.kt` |
| `ui/screens/SettingsViewModel.kt` | Settings state and mutations: presets, patterns, OUI updates, Tor/Orbot, broadcasts, privacy, advanced mode |
| `ui/screens/settings/SettingsHubViewModel.kt` + `ProtectionViewModel.kt` + `EspSnifferSettingsViewModel.kt` | Settings hub, Protection and USB sniffer page state |
| `ui/screens/DetectionSettingsViewModel.kt` + `RuleSettingsViewModel.kt` | Sensor page patterns / thresholds; Detection rules |
| `ui/screens/MapViewModel.kt` | Map state off the main thread (markers, clusters, location summary, quiet state, GPS status) |
| `ui/screens/cellhistory/CellHistoryViewModel.kt` + `CellTowerDetailViewModel.kt` | Tower timeline and tower detail (own Hilt ViewModels, not `MainViewModel`) |
| `ui/screens/BluetoothSensorSettingsViewModel.kt` | Read-only scan settings of the Bluetooth LE screen |
| `ui/screens/AiSettingsViewModel.kt` + `FlipperSettingsViewModel.kt` + `ActiveProbesViewModel.kt` | AI, Flipper Zero and active-probe settings |
| `ui/screens/ActiveProbesViewModelExecution.kt` | `ActiveProbesCoordinator`: the one application-owned runner of active probes |
| `ui/screens/TestModeSettingsViewModel.kt` + `ScanCaptureViewModel.kt` | Test mode; capture / replay requests to the service |
| `ui/screens/TestModeBannerViewModel.kt` | Whether Home shows the "Test mode active" banner |
| `ui/screens/PlacesViewModel.kt` + `KnownCamerasViewModel.kt` + `SignaturePacksViewModel.kt` + `DeviceIntegrityViewModel.kt` | Places, Known cameras, Signature packs, Device integrity |
| `ui/screens/TrackerLocateViewModel.kt` + `BugSweepViewModel.kt` + `RouteSweepViewModel.kt` + `EvidenceBundleViewModel.kt` + `ActiveConfirmViewModel.kt` | Tools: tracker locate, bug sweep, route sweep, evidence bundle, Wi-Fi presence check |
| `ui/components/OuiLookupViewModel.kt` | Shared OUI lookups with a cache |

## UI Components

| File | Description |
|------|-------------|
| `ui/components/Accessibility.kt` | Accessibility helpers: `headingSemantics`, `accessibleClickable`, `accessibleToggleable`, `stateDescriptionSemantics`, `expandableSemantics`, `minTouchTarget`, `swipeActionsSemantics`; spoken text (`signalContentDescription`, `threatLevelContentDescription`, `countContentDescription`, `onOffStateDescription`) |
| `ui/components/UiTestTags.kt` | Stable test tags (bottom bar, tabs, Home, Detections list and rows, map view) used by the Macrobenchmarks and UI tests; do not rename |
| `ui/components/AdvancedMode.kt` | `LocalAdvancedMode` CompositionLocal and its provider, fed by `DetectionSettingsRepository.advancedMode` |
| `ui/components/ThreatBadge.kt` | `ThreatBadge(threatLevel, compact, showIcon)`: glyph + level word on the level container, labelSmall, flat |
| `ui/components/SeverityComponents.kt` | `StatusChip` / `StatusTone` (incl. `PAUSED`), `ProtocolChip`, `FindingCard`, `Modifier.severityStripe`, `ThreatScoreText` |
| `ui/components/SubsystemStatusPresentation.kt` | `SubsystemStatus.presentation()`: label, detail (pause reason, error code) and tone for every branch |
| `ui/components/StatusComponents.kt` | `StatItem` |
| `ui/components/DetectionRow.kt` + `DetectionRowModel.kt` | List row of a detection (one merged TalkBack node with the full spoken summary); model built off the main thread; advanced mode adds identifier, dBm, FP score, analysis state |
| `ui/components/DetectionRowFacts.kt` | Name, kind line and labelled facts of a detection row (pure) |
| `ui/components/SwipeableDetectionRow.kt` | `DetectionRow` with swipe right = reviewed, left = false positive (also TalkBack custom actions); snaps back, off once a verdict exists; tap opens detail |
| `ui/components/DetectionFields.kt` + `DetectionTimeText.kt` + `CorrelationText.kt` | Labelled detection values (`detectionAddressLabel`, "Source key"); last-seen time text; pattern score wording |
| `ui/components/DetectionInsights.kt` | Plain-language insights for a detection |
| `ui/components/DetectionTimeline.kt` | Detection timeline of the detail screen |
| `ui/components/RelatedDetections.kt` | Related detections of the detail screen ("See all" in simple mode) |
| `ui/components/MatchedPatterns.kt` | `splitMatchedPatterns()` and the matched-patterns display |
| `ui/components/MarkdownLite.kt` | `MarkdownLiteText`: the markdown subset of analysis text (radio strings as literals) |
| `ui/components/ThreatScoreBreakdown.kt` | Wording of the score in the detail's Technical details: what the score is, impact-factor bands |
| `ui/components/EnrichedDataWidgets.kt` + `EnrichedDataAdvanced.kt` | Enriched detector data: curated widgets per subtype; in advanced mode every key of every `EnrichedDetectorData` subtype |
| `ui/components/EnrichedDataViz.kt` | Enriched detector data as technical panels (gauges, tiles) |
| `ui/components/viz/TechModel.kt` + `TechViz.kt` | Technical panel: pure model of gauges, chips, tiles and bars, and its renderers (`TechGroups`); `ui/components/StatusToneTech.kt` maps status tones |
| `ui/components/LinkedPatternCard.kt` | Linked pattern card, used by the Linked patterns page (nothing is drawn above the Detections list) |
| `ui/screens/LinkedPatternsScreen.kt` + `LinkedPatternDetailScreen.kt` | Linked patterns page, opened from the Detections top bar button with its count badge (`LinkedPatternsAction`; red when a pattern is HIGH, CRITICAL or following): overview (active, quieted note, dismissed) and the page of one pattern (evidence, limits, timeline, places, members, actions) |
| `ui/screens/LinkedPatternModel.kt` + `LinkedPatternPlaces.kt` + `LinkedPatternState.kt` | Pure wording and evidence strength, places, and the flows / resolver / mark-safe actions. Display only: no rule reads them |
| `ui/components/KeyValueRow.kt` | Label/value row (mono, copyable, em dash when missing; "label: value" for TalkBack); the building block of Technical details |
| `ui/components/ExpandableSection.kt` + `TechnicalDetailsSection.kt` | Hoisted or self-managed expand/collapse section (`Role.Button`, heading, Expanded / Collapsed state); "Technical details" section: hidden or collapsed in simple mode, collapsed by default in advanced mode too (opens on tap; `initiallyExpanded = true` to override) |
| `ui/components/CollapsibleSection.kt` | `CollapsibleSection` with persisted state |
| `ui/components/RawFieldsSection.kt` + `RawFields.kt` | Advanced-mode fallback rendering every field of a map / object; filters only `excludeKeys` that have a bespoke row |
| `ui/components/RawDataHexView.kt` | Hex + ASCII dump of raw bytes (manufacturer data, payloads) |
| `ui/components/SignalIndicator.kt` + `SignalReading.kt` | Signal word (and dBm in advanced mode) in the signal colour; `Detection.signalReading()` / `measuredDbm()` |
| `ui/components/SensorTile.kt` | Home sensor grid tile (name, hue, state; `SubsystemStatus` overload) |
| `ui/components/FlockTopBar.kt` | App bar: title, optional back, protocol hue, actions |
| `ui/components/CommonComponents.kt` | Shared composables: empty state, `SectionHeader` (heading) |
| `ui/components/FeedbackStates.kt` | `EmptyStateView`, `ErrorState`, `LoadingState` |
| `ui/components/ConfirmDialog.kt` | Confirmation dialog, destructive variant |
| `ui/components/SettingsRows.kt` + `SliderRow.kt` | `SettingsGroup(title)`, `SettingsRow`, `SwitchRow`, `SettingsNavRow` (chevron, optional flag chip such as ARMED), `SettingsDivider`; `SliderRow` saves once on release |
| `ui/components/FilterChipMenu.kt` + `FilterComponents.kt` | `ToggleFilterChip` / `DropdownFilterChip`; filter sections of the "All filters" sheet (protocol, time range, signal, `QuickFiltersRow`) |
| `ui/components/CountSegmentedRow.kt` | `CountSegmentedRow(segments, selectedKey, onSelect)`: single-choice segments with counts; scrolls above 4 |
| `ui/components/AppSnackbar.kt` | `LocalAppSnackbarHostState`, `rememberAppSnackbarHostState()` |
| `ui/components/EphemeralModeIndicator.kt` + `SensitiveClipboard.kt` | Name, chip and banner of ephemeral mode; clipboard that marks identifying values sensitive |
| `ui/components/QuietTrackersComponents.kt` | Quiet trackers switch rows and `QuietTrackersHiddenRow` |
| `ui/components/OwnDeviceComponents.kt` + `PlaceBaselineComponents.kt` | "This is mine" action and place-baseline markers (CompositionLocals provided by the owning screen) |
| `ui/components/ActiveConfirm.kt` | Wi-Fi presence check banner (`ActiveProbeBanner`) and action |
| `ui/components/MicrophonePermission.kt` | Microphone asked in context (`rememberMicrophonePermissionRequest`, `MicPermissionState`, `openAppPermissionSettings`, `rememberUltrasonicConsentAcknowledged`) |
| `ui/components/PrivateMapTiles.kt` | Tile source gate (`PrivateMapGate`): no tile request without consent |
| `ui/components/MapFit.kt` | `fitBoxSafely`: the one way to fit a map to positions; never call `zoomToBoundingBox` directly (a box without extent freezes the app) |
| `ui/components/RemoteIdComponents.kt` + `RemoteIdTrackEntry.kt` + `RemoteIdMapOverlays.kt` + `RemoteIdLiveMapLayer.kt` | Remote ID detail section, flight track row, map overlays, live drone layer |
| `ui/components/LiveDroneBanner.kt` + `DroneReplayMapLayer.kt` | App-wide banner while a drone's Remote ID is being received (hosted by `MainTabsScaffold`, text from `LiveDroneBanners`); replay overlay and "You" overlay (`UserPositionMapLayer`) of the Drones map |
| `detection/remoteid/DroneInfo.kt` | Label / value facts of a live drone and of a replay moment (distance and bearing from the phone, heading, climb, max speed); pure, unit tested |
| `ui/components/FlipperListOrder.kt` | Stable order of the Flipper device picker |
| `ui/components/Motion.kt` | `rememberPulse`: gated, reduced-motion-aware loop animation read only in draw/layer lambdas |
| `ui/components/UiTimeFormat.kt` | Cached thread-safe date/time formatters for UI text (no `SimpleDateFormat` in composition) |
| `ui/components/ThemeExtensions.kt` | Theme extension functions: ThreatLevel.toColor(), DeviceType.toIcon(), protocol colors |
| `ui/components/sensor/SensorScreen.kt` | `SensorScreen` scaffold of every sensor screen: `FlockTopBar` + `SensorHeaderStatus` chip + On/Off switch, optional `SensorTab`s (per-tab saved scroll), one `LazyColumn` built with `sensorSection(key, contentType)` / `sensorSectionHeader` |
| `ui/components/sensor/SensorHeroCard.kt` | "Connected now" hero (badge, headline, two-column `KeyValueRow` grid) and `SensorAlertBanner` (level container, live region, action) |
| `ui/components/sensor/SensorHistoryStrip.kt` | "Last 24 hours" bar strip drawn in `drawBehind`; no-data ticks, legend, summary (spoken), "See all" |
| `ui/components/sensor/SensorAnomalyCard.kt` | Anomaly card of every sensor (on `FindingCard`); Technical details with every `technicalDetails` key, advanced adds `RawFieldsSection(rawObject)` |
| `ui/components/sensor/SensorExplainer.kt` | `SensorExplainerCard`, `SensorLinkRow`, `SensorEmptyState`, `SensorStatGrid` / `SensorStat` |
| `ui/components/sensor/SensorDiagnosticsSection.kt` + `SensorDiagnosticsTechModel.kt` | Advanced-only per-sensor slice of service health (detector health) |
| `ui/components/sensor/SensorHardwareCard.kt` | "Hardware" card of the Wi-Fi / BLE / RF sensor screens: phone radio + ESP32 boards covering it |
| `ui/components/sensor/ObservationMap.kt` | OSMDroid map of user positions at observation time (`MapPoint`, markers diffed by id, private tile gate); "not available" without `MAP_ENABLED` |
| `ui/components/sensor/SensorIcons.kt` | Material icon per cellular / Wi-Fi / RF / ultrasonic / GNSS / satellite event and anomaly type (no emojis) |
| `ui/components/settings/SensorSettingsRows.kt` + `SettingsSelectionRows.kt` + `SettingsSearchField.kt` | `SensorSettingsRow`, `SettingsLinkRow`, `SensitivitySlider` (saves on release); `PresetOptionGroup` / `PresetOptionCard`; `SettingsSearchField`, `SettingsFooter` |
| `ui/components/settings/DetectionCategoryCard.kt` | `DetectionCategory` and its icons |
| `ui/components/settings/PresetSelectionPolicy.kt` + `RuleSupportNotices.kt` + `BroadcastTargetPackageField.kt` | Preset taps never apply by accident; notice in place of the heuristic rule editor; "Only send to" field for broadcasts |
| `ui/theme/FlockTokens.kt` + `Theme.kt` + `Type.kt` + `Fonts.kt` | `FlockTheme.colors / spacing / shapes / sizes / elevation / motion`, `FlockYouTheme`, type scale, bundled IBM Plex families |
| `ui/theme/DesignTokens.kt` | Generated from `design-system/tokens/tokens.json` by `scripts/design_tokens.py`; do not edit |

**Outside `app/src/main`** (Phase 6 performance and test infrastructure; paths from the repository root)

| Path | What |
|------|------|
| `baselineprofile/` | Test module `:baselineprofile`: `BaselineProfileGenerator`, `StartupBenchmark`, `DetectionsScrollBenchmark`, `MapPanBenchmark`, shared `BenchmarkTargets`. Sideload flavor only; see `baselineprofile/README.md` |
| `app/src/benchmark/` | Benchmark-only `BenchmarkSeedActivity` + `BenchmarkSeedData` (300 synthetic `[TEST_MODE]` detections), merged only into the `nonMinifiedRelease` / `benchmarkRelease` build types; DUMP-protected |
| `app/compose_stability.conf` | Compose compiler stability configuration (`kotlin.collections.*`, `java.time.*` treated as stable; `StateFlow` deliberately not) |
| `app/src/debug/java/com/flockyou/debug/HiltTestActivity.kt` | Debug-only empty `@AndroidEntryPoint` activity for `createAndroidComposeRule<HiltTestActivity>()` screen tests |
