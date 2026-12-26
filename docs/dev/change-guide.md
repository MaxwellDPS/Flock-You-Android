# Where to make a change

**Adding a new device type?** -> [adding-detections.md](adding-detections.md)

**Tuning detection thresholds?**
- Global thresholds: `detection/config/DetectionConstants.kt` (centralized constants for all 7 protocols)
- User-facing threshold sliders: `data/DetectionSettings.kt` (threshold data classes)
- Preset multipliers: `data/ProtectionPreset.kt`

**Adding UI components?**
- Theme helpers (colors, icons): `ui/components/ThemeExtensions.kt`
- Status indicators: `StatusChip` in `ui/components/SeverityComponents.kt`; wording and tone of a subsystem status in `SubsystemStatusPresentation.kt`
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
- Service lifecycle, IPC message handling, start/stop of scanning: `service/ScanningService.kt`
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
**Adding device info for LLM context?** -> `detection/profile/` (`DeviceTypeProfile`); text the user reads -> `data/model/DeviceTypeInfoEntries.kt`
