# Main navigation and core screens: instrumented test coverage

Phase 2 of `docs/ui-rework-plan.md` replaced the old `MainScreen` pager (Home / History / Cellular /
Flipper tabs, the expand-on-first-tap history card and the detection detail bottom sheet) with real
bottom-bar destinations: Home, Detections, Nearby and Map, plus a full-screen detection detail.
The tests below follow that structure.

Two kinds of test are used:

- **Stateless content tests** (`createComposeRule`, no Hilt graph): the content composables are fed fake
  state and wrapped in `ProvideAdvancedMode(advancedMode = true/false)` from
  `ui/components/AdvancedMode.kt`. These are the main coverage and need no permissions.
- **App-level tests** (`createAndroidComposeRule<MainActivity>`, Hilt): drive the real shell. When
  MainActivity shows the permission wizard or the lock screen instead of the shell, these tests are
  skipped with a JUnit assumption instead of failing. Advanced mode is switched through the single
  persisted switch, `DetectionSettingsRepository.setAdvancedMode(...)`.

## Files

| File | Kind | Subject |
|------|------|---------|
| `ui/MainScreenE2ETest.kt` | stateless | `FlockBottomBar` / `MainTab`: destinations, Map flag, selection, Detections badge |
| `ui/screens/MainScreenTest.kt` | app-level | Shell navigation, Detections -> detail flow, search |
| `ui/screens/DetectionsScreenTest.kt` | stateless | `DetectionsList` (body of `DetectionsScreen`) |
| `ui/screens/DetectionDetailScreenTest.kt` | stateless | `DetectionDetailScreen` (content of `DetectionDetailRoute`) |
| `ui/screens/NearbyDevicesScreenTest.kt` | app-level + stateless | `NearbyDevicesScreenTest` (segments, Hold list) and `NearbyDeviceRowTest` (raw fields) |
| `ui/screens/MapScreenTest.kt` | app-level + stateless | `MapScreenTest` (chrome, empty states, Legend chip) and `MapSheetTest` (marker sheet) |

## Required coverage and where it lives

| Requirement | Tests |
|-------------|-------|
| Bottom bar shows Home / Detections / Nearby / Map | `MainScreenE2ETest.bottomBar_showsHomeDetectionsNearby`, `bottomBar_showsMapWhenMapEnabled`; `MainScreenTest.bottomBar_*` |
| Map absent when MAP is disabled | `MainScreenE2ETest.bottomBar_mapAbsentWhenMapDisabled`, `enabledTabs_followMapFlag`; `MainScreenTest.bottomBar_mapAbsentWhenDisabled`. `OEM_FEATURE_MAP_ENABLED` is a BuildConfig constant, so the "absent" tests run only in a build with `-POEM_FEATURE_MAP_ENABLED=false` and are skipped by assumption otherwise. |
| Detection row opens the detail on the FIRST tap, simple and advanced | `DetectionsScreenTest.simpleMode_firstTapOpensDetail`, `advancedMode_firstTapOpensDetail`, `longList_lastRowOpensOnFirstTap`; `MainScreenTest.detections_firstTapOpensDetail_simpleMode` / `_advancedMode` |
| Advanced detail shows "Technical details" with the detection id and MAC | `DetectionDetailScreenTest.advancedMode_showsTechnicalDetailsExpanded`, `advancedMode_technicalDetailsRenderDetectionId`, `advancedMode_technicalDetailsRenderMacAddress` |
| Simple detail keeps technical details collapsed | `DetectionDetailScreenTest.simpleMode_technicalDetailsStayCollapsed`, `simpleMode_locationTimelineSectionIsCollapsed`; and still reachable: `simpleMode_technicalDetailsStayReachable` |
| Nearby advanced shows the extra segments | `NearbyDevicesScreenTest.advancedMode_showsExtraSegments`, `advancedMode_canOpenEveryExtraSegment` |
| Nearby advanced shows raw fields (service UUIDs, manufacturer data) | `NearbyDeviceRowTest.advancedMode_showsServiceUuids`, `advancedMode_showsManufacturerData`, `advancedMode_showsRawAdvertisingFields` |
| Nearby simple mode has no GNSS segment | `NearbyDevicesScreenTest.simpleMode_hidesGnssAudioSatSegments` |
| Map marker tap opens one sheet with "Open details" | `MapSheetTest.markerTap_opensOneSheetWithOpenDetails`, `openDetails_passesIdAndDismisses`, `anotherMarker_replacesTheSheet` |
| Map Legend chip toggles | `MapScreenTest.legendChip_togglesLegendCard`, `legendChip_shownWithLocationData`, `legendChip_absentWithoutLocationData` |

### Other coverage

- Detections list: advanced rows carry the identifier and RSSI (`advancedMode_rowShowsIdentifierAndRssi`),
  the raw type name and a per-row "Technical details" section; simple rows do not. Day group headers,
  loading, no-detections and filtered-empty states ("Clear Filters"), swipe actions through their
  accessibility actions (`Mark reviewed`, `Mark false positive`).
- Detection detail: top bar title / Back / Share, More actions (Delete, Export JSON, advanced-only
  "Analyze with AI" and "Prioritize enrichment"), Safe / Threat bottom bar and its disabled state,
  detections with null fields.
- Nearby: Bluetooth default segment, segment switching, an advanced segment falls back to Bluetooth
  when advanced mode is switched off, Hold list freeze, clear confirmation dialog, row expansion,
  simple-mode technical details (address and UUIDs, no manufacturer data).
- Map: top bar actions (Filters, Route sweep report, Reset View, My Location), filter sheet, attribution,
  "No Detections Yet" / "No Location Data" states, location count and live updates, large and edge-case
  datasets, the sheet's identifiers and location, advanced-only technical details in the sheet, GPS status
  indicator, legend order (by `ThreatLevel.severity`).

## Removed or replaced tests

| Old test (file) | Why | Replacement |
|-----------------|-----|-------------|
| `mainScreen_canNavigateToHistoryTab`, `..._canNavigateToCellularTab`, `..._canNavigateToFlipperTab`, `..._cellularTabShowsContent`, `..._cellularTabShowsAnomalyBadge`, `..._flipper*` (MainScreenTest) | The pager and its History / Cellular / Flipper tabs were deleted. Cellular moved into Nearby (Cell segment) and the sensor screens; Flipper is reached from Home "More". | `MainScreenE2ETest.bottomBar_oldPagerTabsAreGone`, `MainScreenTest.canNavigateTo*`, `NearbyDevicesScreenTest.canSwitchSegments` |
| `mainScreen_topBarNavigationButtons`, `..._serviceHealthButtonVisibleOnHomeTab`, `..._filterButtonVisibleOnHistoryTab`, `..._detectionModulesGridVisible`, `..._serviceHealthShortcutVisible` (MainScreenTest) | The shared pager top bar (Map / Settings / Nearby buttons, context buttons) and the modules grid no longer exist; each destination has its own top bar. | Detections search/sort/overflow in `MainScreenTest.detections_searchFieldAcceptsText`; Map actions in `MapScreenTest.topBar_showsActions` |
| `mainScreen_pullToRefresh*`, `..._refresh*` (MainScreenTest) | Pull-to-refresh is now only on the Detections list (a real refresh); it is not driven by a swipe gesture in tests. | List updates: `MainScreenTest.detections_updateWhenDetectionAdded` |
| `mainScreen_filterBy*`, `..._clearFilter*`, `..._filterIndicator*` (MainScreenTest) | The History filter sheet flow was replaced by the Detections filter bar; filtering runs in the ViewModel. | `DetectionsScreenTest.filtersHideEverything_showsClearFilters` (list side); ViewModel filter logic is unit tested |
| `mainScreen_detectionCard*`, `..._displays*` (MainScreenTest, MainScreenE2ETest) | The expand-on-first-tap card was deleted; rows open the detail on the first tap. MainScreenE2ETest's old tests only inserted data and waited, asserting nothing. | `DetectionsScreenTest`, `DetectionDetailScreenTest` |
| Detail bottom sheet tests (`mapScreen_clickingMarkerShowsDetails`, `..._detailSheetShowsCoordinates`) | The detection detail sheet was replaced by the full-screen detail; the map has one sheet with "Open details". | `MapSheetTest.*`, `DetectionDetailScreenTest.*` |
| `nearbyDevicesScreen_displaysAllTabs`, `..._tabsShowCorrectIcons`, `..._*Tab_*` stats/badge tests (NearbyDevicesScreenTest) | Six pager tabs became segments (three in simple mode); the summary stats line and per-tab badges changed. Most old tests asserted nothing. | `NearbyDevicesScreenTest.*`, `NearbyDeviceRowTest.*` |
| `mapScreen_*` tests calling `MapScreen(onNavigateBack = ...)` in `createComposeRule` (MapScreenTest) | `MapScreen` needs `hiltViewModel()`, which cannot resolve outside a Hilt activity; the title is now "Map", and marker colour / clustering live in osmdroid overlays with no Compose semantics. | App-level `MapScreenTest.*`; clustering is unit tested |
| `mapScreen_backButton*` | Map is a bottom-bar tab; whether it shows a back arrow depends on how it is hosted. | (none) |

## Notes

- `MapScreen` markers are osmdroid overlays. `MapSheetTest` reproduces MapScreen's single nullable sheet
  state with stand-in buttons for markers and checks that only one sheet (one "Open details") is ever shown.
- KeyValueRow clears its children's semantics and exposes `"label: value"` as its content description,
  so value assertions match text or content description.
- No test talks to the network; map tiles are never requested by the stateless tests.
