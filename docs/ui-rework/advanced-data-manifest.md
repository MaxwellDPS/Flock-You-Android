# Advanced-mode data manifest

> **Status: snapshot from before the UI rework (December 2026).** "Today" and every file:line below mean the old UI, much of which was replaced. The superset rule still holds; code comments and tests cite the section numbers, so do not renumber them.

This manifest lists every piece of data the app shows today, and every model field it collects but never shows, sorted into the screens of `docs/ui-rework-plan.md` "Target structure". It merges four read-only inventories: main screen, sensor screens, system screens, and models.

**The rule: advanced mode is a superset.** Every row below must appear in advanced mode (the last column is YES on every row). Simple mode may hide or collapse a row. A rewrite that leaves out a row has lost data.

## How to read the tables

- **source property**: Kotlin property or expression. `uiState` is `MainUiState`; `d` is a `Detection`.
- **where shown today**: file:line, followed by the visibility today in brackets:
  - `[S]` shown in both modes;
  - `[S-only]` shown in simple mode only (advanced mode hides it today; this must be fixed);
  - `[A]` advanced mode only;
  - `[ShowAdv]` inside the Settings "Show Advanced" block;
  - `[D]` debug text export only;
  - `[exp]` only after a card or section is expanded;
  - `[cond]` only when a condition holds.
- Path prefixes: `S/` = `ui/screens/`, `C/` = `ui/components/`, `VM/` = `ui/screens/MainViewModel*.kt`. All paths are relative to `app/src/main/java/com/flockyou/`.
- **simple mode?** is the proposed simple-mode treatment:
  - `YES`: shown;
  - `collapsed`: shown inside a collapsed section;
  - `TD`: behind the "Technical details" expander (sensor screens) or the detail screen's technical section;
  - `NO`: advanced only.
- **advanced mode** is YES everywhere. In advanced mode, "Technical details" sections may still start collapsed, but they must be reachable.

## Findings that shape the rewrite

1. `DetectionDetailSheet` accepts `advancedMode` but never reads it (`S/DetectionDetailSheet.kt:49`). Heuristics and Raw Technical Data are therefore visible in simple mode today. The comment at :936 calls them advanced, which is wrong. Rows proposed as `TD` here are a deliberate change and must be signed off.
2. Some data is **simple-only** today: the CONFIRMED chip, the user note, the "N related" chip, the friendly subtitle with `fpReason`, and the signal word on the history row (`C/SwipeableDetectionCard.kt:306-425`). Advanced mode must show them.
3. There are two separate switches today: Settings "Show Advanced" (`showAdvancedSettings`) and `advancedMode`. The plan merges them into one "technical details" switch under Developer.
4. In simple mode, RF anomalies with `isAdvancedOnly` are dropped (`VM/MainViewModelFilters.kt:305-312, 468-476`). This also changes the RF tile count on Home.
5. Data that today lives only in dead code is listed in the last section ("Model fields never shown today"): the raw-data hex viewer, `SatelliteCellInfo`, `AiAnalysisCard`, and the heuristic rules tab.
6. Phase 1 removed these dead files (no callers, no route): `C/AiAnalysisCard.kt`, `C/FlipperUiComponents.kt`, `C/OuiText.kt`, `C/DetectionCard.kt`, `S/RuleSettingsScreen.kt`, `S/DetectionPatternsScreen.kt` and `S/SatelliteScreen.kt`. The live pieces moved, unchanged, to `C/FlipperListOrder.kt` (`mergeFirstSeenOrder`), `C/OuiLookupViewModel.kt`, `S/RuleSettingsViewModel.kt`, `C/RawDataHexView.kt` (`formatRawDataHex`) and `C/DetectionInsights.kt` (`generateDetectionInsight`). Every field those files drew has a row below that names the model source that still holds it.

---

## 1. Home

Target: status hero (one scan control), needs-attention list, 8 sensor tiles.

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| App title "Flock You" | `R.string.app_title_flock/_you` | S/MainScreen.kt:183-189 [S] | YES | YES |
| "OEM" chip | `viewModel.privilegeMode is PrivilegeMode.OEM` | S/MainScreen.kt:192-199 [S][cond] | YES | YES |
| Scan status IDLE / STARTING / SCANNING / STOPPING / ERROR | `uiState.scanStatus` | C/StatusComponents.kt:122-127 [S] | YES | YES |
| Scan status class name | `scanStatus.javaClass.simpleName` | S/ServiceHealthDashboard.kt:428 [S][exp] | NO | YES |
| Scan status full `toString` (with payload) | `uiState.scanStatus.toString()` | VM/MainViewModelDebug.kt:116-123 [D] | NO | YES |
| Subtitle "Surveillance Detection System" | static | C/StatusComponents.kt:141 [S] | YES | YES |
| Subsystem indicator BLE | `uiState.bleStatus` | C/StatusComponents.kt:156-185 [S][cond scanning] | YES | YES |
| Subsystem indicator WiFi | `uiState.wifiStatus` | C/StatusComponents.kt:156-185 [S][cond] | YES | YES |
| Subsystem indicator GPS | `uiState.locationStatus` | C/StatusComponents.kt:156-185 [S][cond] | YES | YES |
| Subsystem indicator Cell | `uiState.cellularStatus` | C/StatusComponents.kt:156-185 [S][cond] | YES | YES |
| Subsystem indicator Sat | `uiState.satelliteStatus` | C/StatusComponents.kt:156-185 [S][cond] | YES | YES |
| SubsystemStatus payloads (Error message/code, PermissionDenied permission, Paused reason) | `SubsystemStatus.*` fields | VM/MainViewModelDebug.kt:127-132 [D] (the UI drops them) | NO | YES |
| Recent errors count + first message | `uiState.recentErrors.size`, `[0].message` | C/StatusComponents.kt:191-249 (never drawn: `emptyList()` passed at S/MainScreen.kt:421) | YES (needs-attention) | YES |
| Recent error subsystem / recoverable | `ScanError.subsystem`, `.recoverable` | C/StatusComponents.kt:383-400 (not drawn) | NO | YES |
| TOTAL detections | `uiState.totalCount` | C/StatusComponents.kt:262 [S] | YES | YES |
| HIGH THREAT count | `uiState.highThreatCount` | C/StatusComponents.kt:267 [S] | YES | YES |
| START / STOP SCANNING | `uiState.isScanning` | C/StatusComponents.kt:292 [S] | YES | YES |
| Last detection type + name | `uiState.lastDetection.deviceType/deviceName` | VM/MainViewModelDebug.kt:136-139 [D]; dead `LastDetectionAlert` S/MainScreenDialogs.kt:206 | YES (needs-attention) | YES |
| Tile: Cellular anomaly count | `getFilteredCellularAnomalies().size` | S/MainScreen.kt:300-301 bottom-nav badge [S] | YES | YES |
| Tile: Wi-Fi anomaly count | `filteredRogueWifiAnomalies.size` | S/MainScreenModulesGrid.kt:79-86 [S] | YES | YES |
| Tile: RF anomaly count (includes `isAdvancedOnly` in advanced) | `getFilteredRfAnomalies().size` | S/MainScreenModulesGrid.kt:88-95 [S, count differs by mode] | YES (excludes low-confidence) | YES (all) |
| Tile: Ultrasonic beacon count | `uiState.ultrasonicBeacons.size` | S/MainScreenModulesGrid.kt:104-111 [S][cond ULTRASONIC flag] | YES | YES |
| Tile: Satellite anomaly count | `filteredSatelliteAnomalies.size` | S/MainScreenModulesGrid.kt:113-120 [S] | YES | YES |
| Tile: Flipper connection state | `uiState.flipperConnectionState` | S/MainScreen.kt:327-363 nav badge [S] | YES | YES |
| Tile subtitle "N anomalies detected" | badge count | S/MainScreenModulesGrid.kt:212-219 [S] | YES | YES |
| Tile: Bug Sweep entry | nav | S/MainScreenModulesGrid.kt:125-132 [S] | YES | YES |
| Service Health shortcut | nav | S/MainScreen.kt:462-497 [S] | YES | YES |
| Pull-to-refresh result "N new / Removed N" | delta of `uiState.totalCount` | S/MainScreen.kt:133-140 [S] | YES | YES |
| User message snackbars | `viewModel.userMessages` | S/MainScreen.kt:101-102 [S] | YES | YES |
| AI result dialog: model + ms | `analysisResult.modelUsed`, `.processingTimeMs` | S/MainScreenDialogs.kt:94 [S][cond] | NO | YES |
| AI result dialog: analysis | `analysisResult.analysis` | S/MainScreenDialogs.kt:106 [S] | YES | YES |
| AI result dialog: threat assessment | `analysisResult.threatAssessment` | S/MainScreenDialogs.kt:111-127 [S] | YES | YES |
| AI result dialog: recommendations | `analysisResult.recommendations` | S/MainScreenDialogs.kt:135-149 [S] | YES | YES |
| AI result dialog: confidence % | `analysisResult.confidence` | S/MainScreenDialogs.kt:157-180 [S] | YES | YES |
| AI result dialog: error | `analysisResult.error` | S/MainScreenDialogs.kt:189 [S] | YES | YES |

## 2. Detections

Target: search, filter chips, day-grouped stable list, linked-incident banner. This was the History tab.

### 2a. Controls and list chrome

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Active filter count | `viewModel.getActiveFilterCount()` | S/MainScreen.kt:212-216 [S] | YES | YES |
| Filter mode Match ALL / ANY | `uiState.filterMatchAll` | S/MainScreen.kt:576-600; FilterBottomSheet 223-248 [S] | YES | YES |
| Threat-level filter chip | `uiState.filterThreatLevel` | S/MainScreen.kt:608-612 [S] | YES | YES |
| Device-type filter chips (+N more) | `uiState.filterDeviceTypes` | S/MainScreen.kt:625-648 [S] | YES | YES |
| Protocol filter | `uiState.filterProtocols` | S/FilterBottomSheet.kt:101-214 [S] | YES | YES |
| Time range filter + custom start/end | `filterTimeRange`, `filterCustomStartTime/EndTime` | S/FilterBottomSheet.kt [S] | YES | YES |
| Signal strength filter | `uiState.filterSignalStrength` | S/FilterBottomSheet.kt [S] | YES | YES |
| Active-only quick filter | `uiState.filterActiveOnly` | C/FilterComponents.kt:372-400 [S] | YES | YES |
| Search (type, mac, ssid, name, manufacturer, note) | `uiState.searchQuery` | S/MainScreen.kt:658-683 [S] | YES | YES |
| Timeline / Incidents view toggle | `uiState.viewMode` | S/MainScreen.kt:708-729 [S][cond correlations] | YES | YES |
| Sort order | `uiState.sortOrder` | S/MainScreen.kt:736-770 [S] | YES | YES |
| FP chip "Show FPs (N hidden)" | `getFalsePositiveCount()`, `hideFalsePositives` | S/MainScreen.kt:778-797 [S] | YES | YES |
| FP filter threshold value | `uiState.fpFilterThreshold` (0.6) | not shown | NO | YES |
| Baseline chip "Baseline hidden (N)" | `getBaselineCount()`, `hideBaseline` | S/MainScreen.kt:808-827 [S][cond] | YES | YES |
| Loading / empty / filtered-empty states | `isLoading`, `detections`, `isScanning` | S/MainScreen.kt:838-876 [S] | YES | YES |
| Selection bar "N of M selected" | `selectedDetectionIds.size`, `filteredDetections.size` | removed in Phase 1 (was unreachable: `selectionMode` could only be cleared, never entered; `toggleSelectionMode` was called only from the bar's own Cancel). Was S/MainScreenHistoryList.kt:195-220 | n/a (removed; batch selection never worked) | n/a (removed; no data is lost, the count was UI state only) |
| "Clear all detections" confirmation (main screen) | `showClearDialog` | removed in Phase 1 (never opened: `showClearDialog` was never set to true). Deleting all detection data stays available in Privacy settings: S/PrivacySettingsScreen.kt "Quick Wipe > Wipe All Data Now" → `SettingsViewModel.performQuickWipe()` → `DetectionRepository.deleteAllDetections()` | YES (in Privacy) | YES (in Privacy) |
| Day/time group header: label, count, severity dot | `timeGroupLabel(lastSeenAt)`, max `threatScore` | S/MainScreenHistoryList.kt:98-135 [S] | YES | YES |
| "New activity · Update order" pill | `arrangedDetections.reorderPending` | S/MainScreenHistoryList.kt:146-159 [S][cond] | YES | YES |
| "Yours" own-device marker | `viewModel.isOwnDevice(d, ownDeviceKeys)` | C/OwnDeviceComponents.kt:59 [S][cond] | YES | YES |
| Place baseline marker "Baseline at X" / "New at X" | `uiState.placeTags[id]` | C/PlaceBaselineComponents.kt:63-85 [S][cond] | YES | YES |
| Undo snackbar | local | S/MainScreen.kt:536-551 [S] | YES | YES |

### 2b. Detection row

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Severity stripe | `d.threatLevel.toColor()` | C/SwipeableDetectionCard.kt:98-103 [S] | YES | YES |
| Device icon | `d.deviceType.toIcon()` | C/SwipeableDetectionCard.kt:110-126 [S] | YES | YES |
| Title (friendly) | `d.deviceType.displayName` | C/SwipeableDetectionCard.kt:138 [S-only] | YES | YES |
| Title (raw enum) | `d.deviceType.name` | C/SwipeableDetectionCard.kt:136 [A] | NO | YES |
| Severity badge | `ThreatBadge(d.threatLevel)` | C/SwipeableDetectionCard.kt:150 [S] | YES | YES |
| Friendly subtitle (Reviewed / FP / Likely safe - reason / severity sentence / active / seen N) | `fpCategory`, `fpScore`, `fpReason`, `threatLevel`, `isActive`, `seenCount` | C/SwipeableDetectionCard.kt:157-163, 705-717 [S-only] | YES | YES |
| Protocol icon + identifier line | `d.protocol.toIcon()`, `detectionIdentifierLine(d)` | C/SwipeableDetectionCard.kt:166-180 [A] | NO | YES |
| Last-seen relative time | `lastSeenRowLabel(d, now)` | C/SwipeableDetectionCard.kt:190-193 [S] | YES | YES |
| Signal dBm text | `d.signalReading().shortLabel` | C/SwipeableDetectionCard.kt:198-202 [A] | NO | YES |
| Signal indicator word + bars | `d.signalReading().strength` | C/SwipeableDetectionCard.kt:205-208 [S-only] | YES | YES |
| CONFIRMED chip | `d.confirmedThreat` | C/SwipeableDetectionCard.kt:308-330 [S-only] | YES | YES |
| User note (1 line) | `d.userNote` | C/SwipeableDetectionCard.kt:334-350 [S-only] | YES | YES |
| "Seen N times" | `d.seenCount` | C/SwipeableDetectionCard.kt:352-370 [S-only][cond >1] | YES | YES |
| "N related" chip | `uiState.relatedDetectionCounts[id]` | C/SwipeableDetectionCard.kt:372-423 [S-only][cond] | YES | YES |
| Inline Reviewed / False Positive actions | `d.fpCategory` (hidden when user verdict) | C/SwipeableDetectionCard.kt:254-293 [A][exp]; swipe [S] | YES (swipe) | YES |
| Enrichment state: analyzed icon, label, "FP: N%" | `llmAnalyzed`, `EnrichmentStatus.label`, `fpScore`, `analyzedAt` | C/SwipeableDetectionCard.kt:565-700 [A][exp] | NO | YES |
| "Analyzing..." / "Queued" | `uiState.analyzingDetectionId`, `prioritizedEnrichmentIds` | C/SwipeableDetectionCard.kt:565-700 [A][exp] | NO | YES |
| Prioritize / AI analysis button | `canPrioritize` (active LLM, no verdict) | C/SwipeableDetectionCard.kt:565-700 [A][exp] | NO | YES |

The expanded technical grid of the row (`ExpandedTechnicalDetails`, :441-526) and `ThreatScoreBreakdown` move to Detection detail (section 3), because the plan opens the detail screen on the first tap.

### 2c. Linked-incident banner and incident cards

Superseded: these fields are on the Linked patterns page (`Route.LinkedPatterns`) and the page of each pattern. The Detections list has no pattern block and no "Other Detections" group; its top bar button carries the count.

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| "PATTERN ALERTS" + count | `visibleCorrelations.size` | C/PatternAlertBanner.kt:59-192 [S][cond] | YES | YES |
| Correlation type icon + label | `correlatedThreat.correlationType` | C/PatternAlertBanner.kt; C/IncidentCard.kt:97 [S] | YES | YES |
| Combined threat level | `correlatedThreat.combinedThreatLevel` | C/IncidentCard.kt:115 [S] | YES | YES |
| Analysis text (markdown) | `correlatedThreat.analysis` | C/IncidentCard.kt:129-132 [S] | YES | YES |
| Score label | `correlatedThreat.scoreLabel()` | C/IncidentCard.kt:165 [S] | YES | YES |
| "N detections · time span" | `detections.size`, min/max `timestamp` | C/IncidentCard.kt:48-57, 103 [S] | YES | YES |
| Protocol chips | distinct `detections[].protocol` | C/IncidentCard.kt:145-151 [S] | YES | YES |
| Related detections list (dot, type, identifier, score, HH:mm) | `detections[]` | C/IncidentCard.kt:183-194, 272-330 [S][exp] | YES | YES |
| Recommendations | `correlatedThreat.recommendations` | C/IncidentCard.kt:200-222 [S][exp] | YES | YES |
| Location count / radius / tracker count | `metadata.locationCount`, `spatialProximity`, `metadata.trackerCount` | C/IncidentCard.kt:231-245 [S][exp] | YES | YES |
| "Other Detections" header with count and highest score | uncorrelated detections | S/MainScreen.kt:926-930 [S] | YES | YES |

## 3. Detection detail

Target: a full screen with a pinned Safe / Threat / Share bar. This merges `DetectionDetailSheet` (all sections shown in both modes today), the advanced expanded row, `ThreatScoreBreakdown`, and the map popup.

### 3a. Header, timeline and context

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Device emoji/icon + type name | `d.deviceType.emoji/displayName/toIcon()` | C/ThreatHeader.kt:183-206 [S] | YES | YES |
| Severity badge | `d.threatLevel` | C/ThreatHeader.kt:246-292 [S] | YES | YES |
| Threat score N/100 | `d.threatScore` | C/ThreatHeader.kt:211-216 [S] | YES | YES |
| Context line "<severity> - <context>" | `getThreatContextText(threatLevel, deviceType)` | C/ThreatHeader.kt:37-98, 221 [S] | YES | YES |
| "ACTIVE THREAT" pulse | `d.isActive && threatLevel == CRITICAL` | C/ThreatHeader.kt:231-237 [S][cond] | YES | YES |
| Place baseline label + explanation + block reason | `placeTags[id].placeName/status/blockReason` | C/PlaceBaselineComponents.kt:43-60, 95-124 [S][cond] | YES | YES |
| Timeline dots (size by RSSI, glow when active) | `d.rssi`, `d.isActive` | C/DetectionTimeline.kt:87-209 [S] | YES | YES |
| Timeline first seen / last seen / N events | `d.timestamp`, `d.lastSeenTimestamp`, `d.seenCount` | C/DetectionTimeline.kt:212-278 [S] | YES | YES |
| Seen summary sentence | `seenSummary(d, now)` | C/SwipeableDetectionCard.kt:459 [A][exp] | YES | YES |
| About This Device | `DeviceTypeInfo.fullDescription` | S/DetectionDetailSheet.kt:182-189 [S] | YES | YES |
| Known capabilities | `DeviceTypeInfo.capabilities` | S/DetectionDetailSheet.kt:591-620 [S][collapsed] | collapsed | YES |
| Privacy concerns | `DeviceTypeInfo.privacyConcerns` | S/DetectionDetailSheet.kt:626-655 [S][collapsed] | collapsed | YES |
| What you can do | `DeviceTypeInfo.recommendations` | S/DetectionDetailSheet.kt:661-684 [S][collapsed] | collapsed | YES |
| UWB note + phone UWB status | `UwbCapability.trackerUwb(deviceType)` | C/RemoteIdComponents.kt:176-220 [S][cond] | YES | YES |
| Reliability note | `FeasibilityData.getDetectionReliabilityNote(d, privilegeMode)` | S/DetectionDetailSheet.kt:214-240 [S][cond] | YES | YES |
| Locate this tracker | `TrackerLocate.targetFor(d)` | S/DetectionDetailSheet.kt:1193-1202 [S][cond] | YES | YES |

### 3b. Drone Remote ID (when `d.rawData` decodes as Remote ID)

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| UAS ID / "Not received yet" | `RemoteIdSnapshot.uasId` | C/RemoteIdComponents.kt:45-120 [S][cond] | YES | YES |
| ID type | `idTypeEnum` | same [S][cond] | YES | YES |
| UA type | `uaTypeEnum` | same [S][cond] | YES | YES |
| Status | `statusEnum` | same [S][cond] | YES | YES |
| Drone coordinates | drone lat/lon | same [S][cond] | YES | YES |
| Distance from you | computed | same [S][cond] | YES | YES |
| Height | height | same [S][cond] | YES | YES |
| Altitude geodetic / barometric | altitudes | same [S][cond] | TD | YES |
| Ground speed m/s (km/h) | speed | same [S][cond] | YES | YES |
| Vertical speed | vertical speed | same [S][cond] | TD | YES |
| Track ° | track | same [S][cond] | TD | YES |
| Position received | timestamp | same [S][cond] | YES | YES |
| Operator coordinates | operator lat/lon | same [S][cond] | YES | YES |
| Operator "Position is" | `operatorLocationTypeEnum` | same [S][cond] | TD | YES |
| Operator distance / altitude | computed, altitude | same [S][cond] | YES | YES |
| Operator ID | operatorId | same [S][cond] | YES | YES |
| Description (selfId) | selfId | same [S][cond] | YES | YES |
| Received via | transports | same [S][cond] | TD | YES |
| Beacon SSID | beaconSsid | same [S][cond] | TD | YES |
| Last update | lastUpdate | same [S][cond] | YES | YES |
| Drone/operator map overlay | `rawData` | S/DetectionDetailSheet.kt:558 [S][cond] | YES | YES |

### 3b-2. Drones map (`ui/screens/drones/`) and live drone banner

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Banner: count, nearest drone ID, distance, height, flight pattern | `LiveDroneBanners.textFor(drones)` | C/LiveDroneBanner.kt (host: MainTabsScaffold) [S][cond] | YES | YES |
| Live drone: ID, aircraft type, flight pattern / status chips, flight summary, distance and bearing, height, speed, heading, climb, operator distance, signal, last heard | `LiveDrone`, `DroneInfo.liveFacts` | S/drones/DronesPanels.kt `LiveDroneCard` [S] | YES | YES |
| Live drone identity (card selected): status, ID type, operator ID, description, transports, time in range | `DroneInfo.liveIdentity` | `LiveDroneCard` `KeyValueRow`s [S][cond] | YES | YES |
| Live drone coordinates, operator coordinates, track point count | `LiveDrone.latitude/longitude/operator*/track` | `LiveDroneCard` (selected) | no | YES |
| Phone position ("You" marker, distances) | `DronesViewModel.userPosition` | C/DroneReplayMapLayer.kt `UserPositionMapLayer` [S][cond] | YES | YES |
| Recorded flight: drone ID, start, duration, path length, max height | `DroneFlightSummary` | S/drones/DronesPanels.kt `FlightRow` [S] | YES | YES |
| Replay position: elapsed / duration, height, speed, heading, distance from operator and from the phone now, gap | `DroneReplayState`, `DroneInfo.replayFacts` | S/drones/DroneReplayPanel.kt [S] | YES | YES |
| Whole flight: start, end, duration, path, highest, fastest, farthest from operator, positions | `DroneReplayUi`, `flightSummaryFacts` | S/drones/DroneReplayPanel.kt [S] | YES | YES |
| Flight record: flightId, droneKey, uasId, startedAt, endedAt, pointCount, pathLengthM, maxHeightM, maxSpeedMps, farthestFromOperatorM, operator lat/lon; replay lat/lon/time | `DroneReplayUi`, `DroneReplayState` | `RawFieldsSection` "Flight record" and "At this moment" in `DroneReplayPanel` | no | YES |

### 3c. Analysis (FP / AI)

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Section title AI Analysis / Analysis + engine badge | `d.llmAnalyzed` | S/DetectionDetailSheet.kt:248-276 [S][cond fpScore] | YES | YES |
| "AI analysis not run yet" chip | `!llmAnalyzed && analyzedAt != null && llmStillPossible` | S/DetectionDetailSheet.kt:285-298 [S][cond] | YES | YES |
| Verdict likely FP / possibly FP / likely genuine | `d.fpScore` | S/DetectionDetailSheet.kt:309-336 [S] | YES | YES |
| FP likelihood text + progress bar | `EnrichmentStatus.fpLikelihoodText(fpScore)` | S/DetectionDetailSheet.kt:345-355 [S] | YES | YES |
| FP reason | `d.fpReason` | S/DetectionDetailSheet.kt:365-375 [S][cond] | YES | YES |
| FP category | `d.fpCategory` | S/DetectionDetailSheet.kt:382-393 [S][cond] | YES | YES |
| Method + analyzed time | `d.llmAnalyzed`, `d.analyzedAt` | S/DetectionDetailSheet.kt:401-418 [S][cond] | YES | YES |
| FP % on row / enrichment status / Prioritize | see 2b | C/SwipeableDetectionCard.kt:565-700 [A] | NO | YES |

### 3d. Detection details

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| First detected | `d.timestamp` | S/DetectionDetailSheet.kt:441-443 [S] | YES | YES |
| Last seen | `d.lastSeenTimestamp` | S/DetectionDetailSheet.kt:446-450 [S][cond] | YES | YES |
| Times seen | `d.seenCount` | S/DetectionDetailSheet.kt:453-457 [S][cond] | YES | YES |
| Status Active / Inactive | `d.isActive` | S/DetectionDetailSheet.kt:460-462 [S] | YES | YES |
| Protocol | `d.protocol.displayName` | S/DetectionDetailSheet.kt:465-467 [S] | YES | YES |
| Method | `d.detectionMethod.displayName` | S/DetectionDetailSheet.kt:470-472 [S] | YES | YES |
| MAC address / Identifier | `d.macAddress` via `detectionIdentityFields` | C/DetectionFields.kt; sheet 477-479 [S] | YES | YES |
| SSID / Network | `d.ssid` | same [S] | YES | YES |
| Name / Event | `d.deviceName` | same [S] | YES | YES |
| Manufacturer / Provider / Reported by | `d.manufacturer` | same [S] | YES | YES |
| OUI vendor resolved from the MAC prefix | `OuiLookupService.getManufacturer(d.macAddress)` via `C/OuiLookupViewModel.kt` (`lookupResults`) | not on this screen; removed in Phase 1 (was dead code: `OuiText`, `ManufacturerText`, `MacAddressWithManufacturer` in C/OuiText.kt). Live today only on MAC pattern cards (S/AllDetectionsPatternsTab.kt:257-290) | TD | YES |
| Firmware / Cell info | `d.firmwareVersion` | same, non-primary [S] | YES | YES |
| Cell ID | `d.cellId()` | same [S] | YES | YES |
| Signal label | `d.signalReading().label` | S/DetectionDetailSheet.kt:482-485 [S] | YES | YES |
| Estimated distance | `rssiToDistance(d.rssi)` | S/DetectionDetailSheet.kt:488-494 [S][cond] | YES | YES |
| Source | `d.detectionSource.displayName` | S/DetectionDetailSheet.kt:497-499 [S][cond ≠UNKNOWN] | YES | YES |
| Location coordinates %.6f + mini-map | `d.latitude`, `d.longitude` | S/DetectionDetailSheet.kt:506-585 [S][collapsed] | collapsed | YES |
| Location %.5f (row grid) | `d.latitude/longitude` | C/SwipeableDetectionCard.kt:485-490 [A][exp] | collapsed | YES |
| Service UUIDs | `d.serviceUuids` | C/SwipeableDetectionCard.kt:507-512 [A][exp] | TD | YES |
| Matched patterns (readable + technical fold) | `MatchedPatternsBlock(d.matchedPatterns)` | C/MatchedPatterns.kt:319; row :515 [A]; sheet :883 [S] | TD | YES |

### 3e. Heuristics and score breakdown

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Impact factor + description | `ThreatScoring.getImpactFactor(deviceType)` | S/DetectionDetailSheet.kt:708-760 [S][collapsed]; C/ThreatScoreBreakdown.kt:180-191 [A] | TD | YES |
| Signal confidence + basis | `d.rssi`, `measuredDbm()`, `signalReading().valueText` | S/DetectionDetailSheet.kt:765-810 [S][collapsed] | TD | YES |
| Persistence factor (seen Nx) | `d.seenCount` | S/DetectionDetailSheet.kt:816-848 [S][collapsed] | TD | YES |
| Detection method description | `d.detectionMethod.description` | S/DetectionDetailSheet.kt:853-878 [S][collapsed] | TD | YES |
| Score calculation formula + "Final Score N/100 → Level" | `threatScore`, `threatLevel.displayName` | S/DetectionDetailSheet.kt:889-918 [S][collapsed] | TD | YES (late integration: shown as "Score basis", stored score + level + note; the formula is no longer shown) |
| Score bar + "Score basis" row | `threatScore`, `threatLevel`, `ImpactFactors.get(deviceType)` (context) | C/ThreatScoreBreakdown.kt; Raw technical fields "Score basis" | TD | YES |
| ~~3-segment bar likelihood / impact / confidence, base likelihood %, confidence % + factors~~ | reverse-estimated from the stored score | removed in late integration: stored scores are per-protocol constants or anomaly scores clamped into their level's band, not likelihood × impact × confidence. The confidence factors (signal, seen Nx) stay as the Signal confidence and Persistence rows above | - | - |

### 3f. Enriched analysis (`EnrichedDetectorData`, from `viewModel.getEnrichedData(id)`)

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Header "Enriched Analysis" + protocol | `protocolLabel()` | C/EnrichedDataWidgets.kt:64-75 [S][collapsed] | collapsed | YES |
| Cellular: IMSI catcher score | `imsiCatcherScore` | C/EnrichedDataWidgets.kt:124-176 [S][collapsed] | collapsed | YES |
| Cellular: encryption chain | `encryptionDowngradeChain` | same | collapsed | YES |
| Cellular: cell trust (seen Nx) | `cellTrustScore`, `cellSeenCount` | same | collapsed | YES |
| Cellular: signal (quality) | `currentSignalDbm`, `signalQuality` | same | collapsed | YES |
| Cellular: FP likelihood + indicators | `falsePositiveLikelihood`, `fpIndicators` (>30) | same | collapsed | YES |
| GNSS: spoofing / jamming gauges | `spoofingLikelihood`, `jammingLikelihood` | C/EnrichedDataWidgets.kt:180-237 | collapsed | YES |
| GNSS: C/N0 mean (var) | `currentCn0Mean`, `cn0Variance` | same | collapsed | YES |
| GNSS: constellations observed, sats visible / in fix | `observedConstellations.size`, `totalSatellitesVisible`, `satellitesUsedInFix` | same | collapsed | YES |
| GNSS: environment (conf) | `environmentType`, `environmentConfidence` | same | collapsed | YES |
| GNSS: spoofing indicators | `spoofingIndicators` | same | collapsed | YES |
| BLE: tracker suspicion, sightings across locations | `suspicionScore`, `trackerSightingCount`, `distinctLocationCount` (if `isTrackerDevice`) | C/EnrichedDataWidgets.kt:241-289 | collapsed | YES |
| BLE: following flag | `isFollowingUser` | same | collapsed | YES |
| BLE: rssi / advertising rate / distance | `rssi`, `advertisingRate`, `estimatedDistanceMeters` | same | collapsed | YES |
| BLE: spam type + rate | `spamType`, `spamEventsPerSecond` (if `isBleSpam`) | same | collapsed | YES |
| BLE: suspicion factors | `suspicionReasons` | same | collapsed | YES |
| Ultrasonic: source | `probableSourceDescription` | C/EnrichedDataWidgets.kt:293-331 | collapsed | YES |
| Ultrasonic: tracking likelihood | `trackingLikelihood` | same | collapsed | YES |
| Ultrasonic: frequency / peak dB / SNR | `frequencyHz`, `peakAmplitudeDb`, `snrDb` | same | collapsed | YES |
| Ultrasonic: persistence | `totalDetectionCount`, `locationsDetected`, `followingUser` | same | collapsed | YES |
| Ultrasonic: risk factors | `riskIndicators` | same | collapsed | YES |
| WiFi following: confidence | `followingConfidence` | C/EnrichedDataWidgets.kt:335-375 | collapsed | YES |
| WiFi following: sightings, locations | `sightingCount`, `distinctLocations` | same | collapsed | YES |
| WiFi following: movement + path correlation | `vehicleMounted`, `possibleFootSurveillance`, `likelyMobile`, `pathCorrelation` | same | collapsed | YES |
| WiFi following: avg signal, consistency | `avgSignalStrength`, `signalConsistency` | same | collapsed | YES |
| Satellite: detector type | `detectorType` | C/EnrichedDataWidgets.kt:378-403 | collapsed | YES |
| Satellite: metadata provider / orbitalType / anomalyType / anomalySeverity | `metadata[...]` | same | collapsed | YES |
| Satellite: risk indicators | `riskIndicators` | same | collapsed | YES |
| RF env: RF threat score | `rfThreatScore` | C/EnrichedDataWidgets.kt:407-437 | collapsed | YES |
| RF env: networks total / hidden | `totalNetworks`, `hiddenNetworkCount` | same | collapsed | YES |
| RF env: avg signal (variance) | `avgSignalStrength`, `signalVariance` | same | collapsed | YES |
| RF env: suspicious patterns | `suspiciousPatterns` | same | collapsed | YES |
| WiFi SSID: ssid / hidden | `ssid`, `isHidden` | C/EnrichedDataWidgets.kt:441-469 | collapsed | YES |
| WiFi SSID: channel, band, rssi | `channel`, `frequencyBand`, `rssiDbm` | same | collapsed | YES |
| WiFi SSID: vendor | `ouiVendor` | same | collapsed | YES |
| WiFi SSID: matched pattern | `matchedPatternDescription` | same | collapsed | YES |
| Shannon: static "Modem diagnostic data captured" | none | C/EnrichedDataWidgets.kt:473-481 | collapsed | YES |
| TPMS: following score | `score` | C/EnrichedDataWidgets.kt:485-522 | collapsed | YES |
| TPMS: sightings, places, encounters, days | `sightings`, `distinctLocations`, `episodes`, `days` | same | collapsed | YES |
| TPMS: sensor ID (protocol) | `sensorId`, `protocol` | same | collapsed | YES |
| TPMS: possibly own vehicle | `ownVehicleCandidate` | same | collapsed | YES |
| TPMS: evidence | `reasons` | same | collapsed | YES |

### 3g. Raw technical data (collapsed today and in both modes)

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Detection ID | `d.id` | S/DetectionDetailSheet.kt:954-960 [S][collapsed]; row :523 [A] | TD | YES |
| Protocol (raw enum) | `d.protocol.name` | S/DetectionDetailSheet.kt:972-980 | TD | YES |
| Method (raw enum) | `d.detectionMethod.name` | S/DetectionDetailSheet.kt:982-990 | TD | YES |
| Device type (raw enum) | `d.deviceType.name` | S/DetectionDetailSheet.kt:998-1004 | TD | YES |
| Threat level (raw) / score | `d.threatLevel.name`, `d.threatScore` | S/DetectionDetailSheet.kt:1015-1034 | TD | YES |
| RSSI raw dBm (including filler values) | `d.rssi` | S/DetectionDetailSheet.kt:1049-1057 | TD | YES |
| Signal category | `d.signalReading().strength.name` | S/DetectionDetailSheet.kt:1059-1067 | TD | YES |
| Signal strength enum (stored) | `d.signalStrength` | JSON export only (S/DetectionDetailSheet.kt:1327-1357) | TD | YES |
| First / last seen Unix | `d.timestamp`, `d.lastSeenTimestamp` | S/DetectionDetailSheet.kt:1075-1092 | TD | YES |
| Seen count / is active | `d.seenCount`, `d.isActive` | S/DetectionDetailSheet.kt:1103-1121 | TD | YES |
| Service UUIDs | `d.serviceUuids` | S/DetectionDetailSheet.kt:1129-1137 [cond] | TD | YES |
| Matched patterns raw list | `splitMatchedPatterns(d.matchedPatterns)` | S/DetectionDetailSheet.kt:1145-1153 [cond] | TD | YES |
| Raw coordinates full precision | `d.latitude`, `d.longitude` | S/DetectionDetailSheet.kt:1161-1168 [cond] | TD | YES |
| Detection source raw enum | `d.detectionSource.name` | JSON export only | TD | YES |

### 3h. Related, actions, user data

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Related detections (count, compact cards) | `viewModel.relatedDetections` | C/RelatedDetections.kt:130-300 [S] (capped at 5; "See all" never wired) | YES | YES (all, not capped) |
| Related card secondary text | `macAddress ?: ssid ?: manufacturer` | C/RelatedDetections.kt:209-300 [S] | YES | YES |
| Safe button (disabled if USER_MARKED_FP) | `d.fpCategory` | C/DetectionActionBar.kt:98-261 [S] | YES | YES |
| Threat button (disabled if confirmed) | `d.confirmedThreat` | C/DetectionActionBar.kt [S] | YES | YES |
| Confirmed-threat state shown as text | `d.confirmedThreat` | only disables the Threat button today | YES | YES |
| User note shown in detail | `d.userNote` | only in the note dialog prefill (S/DetectionDetailSheet.kt:96-128) and share text | YES | YES |
| Share / Navigate / Add note / Export / Delete | actions | C/DetectionActionBar.kt [S] | YES | YES |
| Share text fields | `buildDetectionShareText` | S/DetectionDetailSheet.kt:1292-1321 | YES | YES |
| JSON export (must add serviceUuids, matchedPatterns, firmwareVersion, rawData, analyzedAt, llmAnalyzed) | `buildDetectionExportJson` | S/DetectionDetailSheet.kt:1327-1357 | YES | YES |

## 4. Nearby

Target: live list, segments Bluetooth | Wi-Fi | Cell, "Hold list", first-seen order. The GNSS, Audio and Sat tabs go to their sensor screens (sections 9 and 10).

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Segment count badges BLE / WiFi | `seenBleDevices.size`, `seenWifiNetworks.size` | S/NearbyDevicesScreen.kt:151-174 [S] | YES | YES |
| "Start scanning…" banner | `!isScanning` | S/NearbyDevicesScreen.kt:184-201 [S] | YES | YES |
| Stat Total Seen | `devices.size` | S/NearbyDevicesDeviceCards.kt:39, Screen 267 [S] | YES | YES |
| Stat With Names | count of non-empty `name` | Screen 271 [S] | YES | YES |
| Stat Known Mfr | count of `manufacturer != null` | Screen 275 [S] | YES | YES |
| Device icon tinted by RSSI band | `SeenDevice.rssi` | S/NearbyDevicesDeviceCards.kt:79-89 [S] | YES | YES |
| Name / "(No name)" | `SeenDevice.name` | :96 [S] | YES | YES |
| ID (MAC/BSSID) | `SeenDevice.id` | :107 [S] | YES | YES |
| Manufacturer | `SeenDevice.manufacturer` | :113, :167 [S][cond] | YES | YES |
| OUI vendor resolved from the MAC/BSSID prefix (when `manufacturer` is null) | `OuiLookupService.getManufacturer(SeenDevice.id)` via `C/OuiLookupViewModel.kt` | not shown; removed in Phase 1 (was dead code: C/OuiText.kt `MacAddressWithManufacturer`) | TD | YES |
| RSSI dBm | `SeenDevice.rssi` | :123 [S] | YES | YES |
| Signal description | `rssiToDescription(rssi)` | :166 [S][exp] | YES | YES |
| Last seen HH:mm:ss | `SeenDevice.lastSeen` | :129 [S] | YES | YES |
| Seen Nx | `SeenDevice.seenCount` | :134 [S][cond] | YES | YES |
| First seen | `SeenDevice.firstSeen` | :163 [S][exp] | YES | YES |
| Service UUIDs (first 5 + N more) | `SeenDevice.serviceUuids` | :169-188 [S][exp] | TD | YES |
| Locate tracker | `TrackerLocate.targetFor(device)` | :149-153 [S][cond] | YES | YES |
| Active device count (<60 s) | `seenBleDevices/WifiNetworks` by `lastSeen` | S/ServiceHealthDashboard.kt:369-381 [S][collapsed] | YES | YES |
| Cell: monitoring status Active / No Permission / Error / Idle | `uiState.cellularStatus` | S/NearbyDevicesCellularTab.kt:100-119 [S] | YES | YES |
| Cell: READ_PHONE_STATE warning | `cellularStatus is PermissionDenied` | :128-131 [S][cond] | YES | YES |
| Cell: generation / type / operator | `cellStatus.networkGeneration/networkType/operator` | :147-187 [S] | YES | YES |
| Cell: dBm, bars | `cellStatus.signalStrength`, `signalBars` | :195-202 [S] | YES | YES |
| Cell: Cell ID, MCC, MNC | `cellStatus.cellId/mcc/mnc` | :216-221 [S] | YES | YES |
| Cell: LAC, TAC | `cellStatus.lac`, `cellStatus.tac` | :231-235 [S] (only place TAC is shown) | TD | YES |
| Cell: New Tower | `!cellStatus.isTrustedCell` | :244-250 [S][cond] | YES | YES |
| Cell: Roaming | `cellStatus.isRoaming` | :256-262 [S][cond] | YES | YES |
| Cell tower list: generation, operator, cell id, last signal, seen Nx | `SeenCellTower.*` | :513-575 [S] | YES | YES |
| Cell tower expanded: MCC, MNC, LAC, TAC, first, last | `tower.mcc/mnc/lac/tac/firstSeen/lastSeen` | :592-630 [S][exp] | TD | YES |
| Cell tower expanded: lat, lon (6 dp) | `tower.latitude/longitude` | :636-639 [S][exp] (only place) | TD | YES |
| Cell tower count total / active | `uiState.seenCellTowers` | S/ServiceHealthDashboard.kt:383-388 [S][collapsed] | YES | YES |

## 5. Map

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Active filter count | `getActiveFilterCount()` | S/MapScreen.kt:346-349 [S] | YES | YES |
| Known-cameras toggle | `knownCameraLayer` | S/MapScreen.kt:352; MapKnownCameraLayer.kt:471 [S][cond] | YES | YES |
| Marker colour by threat level | `d.threatLevel` | S/MapScreen.kt:245, 288 [S] | YES | YES |
| Marker title | `d.deviceType.name` (raw today) | S/MapScreen.kt:242 [S] | YES (displayName) | YES |
| Marker snippet MAC / SSID | `d.macAddress ?: d.ssid` | S/MapScreen.kt:243, 286 [S] | YES | YES |
| Cluster "N detections", colour = highest threat | `cluster.detections` | S/MapScreen.kt:230-265, 761-763 [S][cond] | YES | YES |
| Accuracy circle | `gpsAccuracyMeters` | removed (map-accuracy fix: value was estimated from RSSI, Detection stores no fix accuracy; see already-done.md). Was S/MapScreen.kt:300-301 (`MapMarkerLayer.setAccuracyCircle` / `createAccuracyCircle`) | n/a (removed) | n/a (removed; no real data is lost, do not restore) |
| GPS status chip Active / Searching / Disabled | derived from detections with coordinates | S/MapScreen.kt:159-166, 1104-1148 [S] | YES | YES |
| "+/- Nm" / "≈ N m, estimated from signal" (invented from signal strength, not GPS) | latest `d.signalStrength` | removed (map-accuracy fix: value was estimated from RSSI, Detection stores no fix accuracy; see already-done.md). Was S/MapScreen.kt:175-180 (`GpsStatusIndicator`, `mapAccuracyEstimateLabel`, `MapLocationSummary.accuracyMeters`) | n/a (removed) | n/a (removed; no real data is lost, do not restore) |
| "N locations" | count with latitude | S/MapScreen.kt:509-510 [S] | YES | YES |
| Legend threat levels + known cameras | static | S/MapScreen.kt:524-534 [S][cond] | YES | YES |
| Empty states (no location / no detections / filters) | `allDetectionsWithLocation` | S/MapScreen.kt:421-476 [S][cond] | YES | YES |
| Sheet: icon + type | `d.deviceType` | S/MapScreen.kt:838-844 [S] | YES | YES |
| Sheet: manufacturer | `d.manufacturer` | :847-849 [S][cond] | YES | YES |
| Sheet: threat badge | `d.threatLevel` | :855 [S] | YES | YES |
| Sheet: seen N times | `d.seenCount` | :883-884 [S] | YES | YES |
| Sheet: first / last seen | `d.timestamp`, `d.lastSeenTimestamp` | :905-939 [S] | YES | YES |
| Sheet: MAC | `d.macAddress` | :951-961 [S][cond] | YES | YES |
| Sheet: SSID | `d.ssid` | :967-977 [S][cond] | YES | YES |
| Sheet: signal label | `d.signalReading().label` | :990-991 [S] | YES | YES |
| Sheet: location %.6f + copy | `d.latitude/longitude` | :997-1048 [S][cond] | YES | YES |
| Sheet: threat score, protocol, method, rssi (missing today) | `d.threatScore`, `protocol`, `detectionMethod`, `rssi` | not shown on map | NO | YES |
| Known camera sheet: label, type, manufacturer, operator, facing, source ID, position | `KnownCamera.*` | MapKnownCameraLayer.kt:398-433 [S][cond] | YES | YES |
| Map filters (time, protocol, threat, signal, device type, active) | `uiState.filter*` | S/MapScreen.kt:1274-1426 [S] | YES | YES |

## 6. Sensor: Cellular

Sources: the Home `CellularStatusCard`, the Cellular tab, `CellularTimelineScreen`, and the Nearby cell anomaly cards.

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Header: monitoring Active / No Permission / Error / Idle | `uiState.cellularStatus` | S/MainScreenCellularTab.kt:131-136 [S] | YES | YES |
| Permission warning + recovery | `cellularStatus is PermissionDenied` | :144-150, 722 [S][cond] | YES | YES |
| Start/Stop | `isScanning` | :102-117 [S] | YES (header switch) | YES |
| Connected now: generation badge | `cellStatus.networkGeneration` | :183; C/CellularStatusCard.kt:117 [S] | YES | YES |
| Network type | `cellStatus.networkType` | :193 [S] | YES | YES |
| Operator | `cellStatus.operator` | :198 [S] | YES | YES |
| Signal dBm / bars | `cellStatus.signalStrength`, `signalBars` | :207, 213 [S] | YES | YES |
| Cell ID (full) | `cellStatus.cellId` | :228 [S] | TD | YES |
| MCC / MNC | `cellStatus.mcc/mnc` | :231-243 [S] | TD | YES |
| LAC | `cellStatus.lac` | C/CellularStatusCard.kt:151 [S] | TD | YES |
| TAC | `cellStatus.tac` | Nearby only (see section 4) | TD | YES |
| Trusted / Learning | `cellStatus.isTrustedCell` | S/CellularTimelineScreen.kt:530-550 [S] | YES | YES |
| Untrusted note from trust score | `CellTrust.untrustedNote(cellStatus.trustScore)` | C/CellularStatusCard.kt:163-186 [S] (only place) | YES | YES |
| Trust score numeric | `cellStatus.trustScore` | not shown numerically | TD | YES |
| Roaming | `cellStatus.isRoaming` | C/CellularStatusCard.kt:190 [S] | YES | YES |
| Anomaly: type emoji/name | `CellularAnomaly.type` | :478; C/CellularStatusCard.kt:325-336 [S] | YES | YES |
| Anomaly: severity | `CellularAnomaly.severity` | :489 [S] | YES | YES |
| Anomaly: confidence | `CellularAnomaly.confidence` | C/CellularStatusCard.kt:343-352 [S] (Home top 3 only) | YES | YES |
| Anomaly: description | `CellularAnomaly.description` | :500 [S] | YES | YES |
| Anomaly: timestamp | `CellularAnomaly.timestamp` | :514 [S] | YES | YES |
| Anomaly: signal dBm • network type | `CellularAnomaly.signalStrength`, `networkType` | :519 [S] | YES | YES |
| Anomaly: contributing factors | `CellularAnomaly.contributingFactors` | C/CellularStatusCard.kt:375-403 [S][exp] (Home only) | TD | YES |
| Anomaly: technical details (today only when factors non-empty) | `CellularAnomaly.technicalDetails` | C/CellularStatusCard.kt:410-413 [S][exp] | TD | YES (always) |
| Anomaly list size (10 newest today; Home top 3) | filtered list | :250-262 [S] | YES | YES (all) |
| Tower history: generation, operator, cell id, last signal, seen Nx | `SeenCellTower.*` | :532-592 [S] | YES | YES |
| Tower history expanded: MCC, MNC, LAC, first, last | `tower.mcc/mnc/lac/firstSeen/lastSeen` | :596-641 [S][exp] | TD | YES |
| Tower: network type | `tower.networkType` | S/CellularTimelineScreen.kt:363-369 [S] | YES | YES |
| Tower: Trusted badge | `tower.isTrusted` | S/CellularTimelineScreen.kt:327-344 [S] | YES | YES |
| Tower: signal range min–max | `tower.minSignal`, `tower.maxSignal` | S/CellularTimelineScreen.kt:434-440 [S] (only place) | TD | YES |
| Tower: MCC-MNC | `tower.mcc`, `tower.mnc` | S/CellularTimelineScreen.kt:407-416 [S] | TD | YES |
| Event timeline: time | `CellularEvent.timestamp` | S/CellularTimelineScreen.kt:619 [S] | YES | YES |
| Event: emoji / title / description | `type`, `title`, `description` | :687-709 [S] | YES | YES |
| Event: cell id / network type / dBm chips | `cellId`, `networkType`, `signalStrength` | :721-733 [S][cond] | TD | YES |
| Event: threat chip when anomaly | `isAnomaly`, `threatLevel` | :743-750 [S][cond] | YES | YES |
| Event: dot colour (returned to trusted) | `type == RETURNED_TO_TRUSTED` | :639-666 [S] | YES | YES |
| "About IMSI Catcher Detection" | static | S/MainScreenCellularTab.kt:432-447 [S] | YES (explainer) | YES |
| Debug export cellular status / towers / anomalies / events | various | VM/MainViewModelDebug.kt:187-235 [D] | NO | YES |

## 7. Sensor: Wi-Fi

Source: `WifiSecurityScreen`.

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Environment text (not scanning / evil twin / N suspicious / safe) | `wifiStatus.potentialEvilTwins`, `.suspiciousNetworks` | S/WifiSecurityScreen.kt:232-312 [S] | YES | YES |
| Networks / Open / Hidden / Evil twins | `totalNetworks`, `openNetworks`, `hiddenNetworks`, `potentialEvilTwins` | :332-352 [S] | YES | YES |
| Evil twin card "N SSIDs have multiple APs" | `potentialEvilTwins` | :396-433 [S] | YES | YES |
| Most congested channel | `channelCongestion.maxBy` | :445-488 [S] | TD | YES |
| Top 5 channel bars | `channelCongestion` | :499-550 [S][exp] | TD | YES |
| Suspicious networks count | `wifiStatus.suspiciousNetworks` | :584-594 [S] | YES | YES |
| Strongest signal | `wifiStatus.strongestSignal` | :584-594 [S][cond] | TD | YES |
| Last scan | `wifiStatus.lastScanTime` | :584-594 [S] | YES | YES |
| About (6 threat types) | static | :622-670 [S] | YES (explainer) | YES |
| Threat: emoji, type, SSID, time | `WifiAnomaly.type/ssid/timestamp` | :784-828 [S] | YES | YES |
| Threat: severity | `WifiAnomaly.severity` | :784-828 [S] | YES | YES |
| Threat: confidence (first word) | `WifiAnomaly.confidence` | :784-828 [S] | YES | YES |
| Threat: description | `WifiAnomaly.description` | :784-828 [S] | YES | YES |
| Threat: technical details | `WifiAnomaly.technicalDetails` | :838-845 [S][exp] | TD | YES |
| Threat: BSSID | `WifiAnomaly.bssid` | :850 [S][exp] | TD | YES |
| Threat: signal | `WifiAnomaly.rssi` | :854 [S][exp] | TD | YES |
| Threat: contributing factors | `WifiAnomaly.contributingFactors` | :858-868 [S][exp] | TD | YES |
| Threat: related networks (first 5) | `WifiAnomaly.relatedNetworks` | :875-885 [S][exp] | TD | YES (all) |
| Network: lock icon | `SuspiciousNetwork.isOpen` | :1003 [S] | YES | YES |
| Network: SSID / "(Hidden)" | `.ssid` | :1011 [S] | YES | YES |
| Network: threat level | `.threatLevel` | card [S] | YES | YES |
| Network: reason | `.reason` | :1018 [S] | YES | YES |
| Network: rssi, seen Nx | `.rssi`, `.seenCount` | :1029-1035 [S] | YES | YES |
| Network expanded: BSSID, frequency, security, first, last, times | `.bssid`, `.frequency`, `.isOpen`, `.firstSeen`, `.lastSeen`, `.seenCount` | :1048-1053 [S][exp] | TD | YES |
| Network expanded: location 5 dp | `.latitude/.longitude` | :1055-1058 [S][exp][cond] | TD | YES |
| Debug export rogue WiFi status / suspicious / anomalies | various | VM/MainViewModelDebug.kt:419-454 [D] | NO | YES |

## 8. Sensor: Bluetooth LE

This screen is new: no screen of its own exists today. It takes the BLE data from Nearby, Service Health and Settings. The per-detection enriched BLE data stays on Detection detail.

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| BLE subsystem status | `uiState.bleStatus` | C/StatusComponents.kt:156-185; S/ServiceHealthDashboard.kt:465 [S] | YES | YES |
| BLE devices seen (count) | `scanStats.bleDevicesSeen` | S/ServiceHealthDashboard.kt:339; S/SettingsScreen.kt:923 [ShowAdv] | YES | YES |
| Total BLE scans | `scanStats.totalBleScans` | S/ServiceHealthDashboard.kt:327; S/SettingsScreen.kt:926 [ShowAdv] | TD | YES |
| Last BLE success | `scanStats.lastBleSuccessTime` | S/SettingsScreen.kt:938-941 [ShowAdv][cond]; D export | TD | YES |
| BLE scan duration setting | `persistedScanSettings.bleScanDurationSeconds` | S/SettingsScreen.kt:367 [S] | TD | YES |
| Seen BLE devices list (top 50 in export) | `uiState.seenBleDevices` | Nearby [S]; VM/MainViewModelDebug.kt:155-165 [D] | YES | YES |
| BLE detections in the last 24 h (history) | detections with `protocol == BLUETOOTH_LE` | Detections list [S] | YES | YES |
| Locate tracker entry | `TrackerLocate.targetFor(...)` | S/NearbyDevicesDeviceCards.kt:149-153 [S] | YES | YES |

## 9. Sensor: Satellite + GNSS (merged)

Sources: `SatelliteDetectionScreen` (Status, GNSS, Anomalies, Coverage, Rules tabs), Nearby GNSS/Sat tabs, the Cellular tab satellite cards, and the satellite banner.

### 9a. Satellite connection

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Connected banner "Connected to X Satellite" | `satelliteState.provider` / `networkName` | S/MainScreenDialogs.kt:28-70 [S][cond] (removed from global; moves here as "connected now") | YES | YES |
| Satellite Connected / Terrestrial | `state.isConnected` | S/SatelliteDetectionConnectionCards.kt:101 [S] | YES | YES |
| Network name / Direct-to-Cell | `state.networkName` | :106-109 [S] | YES | YES |
| Signal level | `state.signalStrength` | :118-137 [S][cond] | YES | YES |
| Type | `formatConnectionType(state.connectionType)` | :155 [S] | YES | YES |
| Provider | `formatProvider(state.provider)` | :160 [S] | YES | YES |
| Technology | `formatRadioTech(state.radioTechnology)` | :164 [S] | TD | YES |
| Monitoring status active / permission / paused | `uiState.satelliteStatus` | :170-212 [S] | YES | YES |
| Operator name | `state.operatorName` | :345-348 [S][exp] | TD | YES |
| NTN band valid | `state.isNTNBand` | :345-348 [S][exp]; Nearby Sat 1145-1166 [S] | TD | YES |
| Frequency MHz | `state.frequency` | :349 [S][exp] | TD | YES |
| NR ARFCN + derived NTN band | `state.nrarfcn`, `NTNBands.getNtnBandFromArfcn` | :354-365 [S][exp] | TD | YES |
| Modem state | `formatModemState(state.modemState)` | :370-371 [S][exp] | TD | YES |
| RTT (always null today) | `state.measuredRttMs` | :300-304 [S][cond, never] | TD | YES |
| Orbit estimate (UNKNOWN today) | `state.estimatedOrbit` | :307-311 [S][cond, never] | TD | YES |
| RTT/orbit validation banner | `measuredRttMs`, `estimatedOrbit`, `provider` | :323, 412-469 [S][cond] | TD | YES |
| Standard "3GPP R17" + provider info | static per `state.provider` | :318, 376-402 [S] | YES | YES |
| Capabilities SMS / MMS / Voice / Data / SOS / Location | `capabilities.supports*` | S/SatelliteDetectionConnectionCards.kt:566-582 [S] | YES | YES |
| Max message length | `capabilities.maxMessageLength` | :586-589 [S] | TD | YES |
| Raw API: connection state (all fields incl. lastUpdate ms) | `SatelliteConnectionState.*` | :692-702 [S][exp] | TD | YES |
| Raw API: satelliteManagerSupported | `state.satelliteManagerSupported` | :715-723 [S][exp] | TD | YES |
| Raw API: NTN signal level / dBm | `state.ntnSignalStrength.level/.dbm` | :726-736 [S][exp] (only place) | TD | YES |
| Raw API: NR ARFCN analysis (valid, band) | `NTNBands.isValidNtnArfcn` | :740-753 [S][exp] | TD | YES |
| API support: device API level | `Build.VERSION.SDK_INT` | S/SatelliteDetectionSupportCards.kt:72-73 [S] | TD | YES |
| API support: SatelliteManager / CellInfoNr / TelephonyCallback | API checks | :81-96 [S] | TD | YES |
| API support: modem detected | `state.satelliteManagerSupported` | :101-104 [S] | TD | YES |
| Data collection availability matrix (8 fields) | null checks on `state` | :114-158 [S] | TD | YES |
| Device support lists, detection info | static | :239, :307 [S] | YES (explainer) | YES |
| Coverage: D2D carriers, coming soon, Skylo SOS regions | static | S/SatelliteDetectionCoverageRulesTab.kt:62-161 [S] | collapsed | YES |
| Rules: name, description, severity | `SatelliteDetectionHeuristics.DetectionRules.RULES` | S/SatelliteDetectionCoverageRulesTab.kt:257-308 [S] | collapsed | YES |
| Debug export satellite status | `isConnected`, `connectionType`, `provider`, `signalStrength` | VM/MainViewModelDebug.kt:241-249 [D] | NO | YES |

### 9b. Satellite anomalies

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Empty state "Monitoring 70+ anomaly types" + category chips | `AnomalyCategory.displayName` | S/SatelliteDetectionAnomaliesTab.kt:73-203 [S] | YES | YES |
| Category summary "N detected (M critical)" | per category | :216-275 [S] | YES | YES |
| Type | `formatAnomalyType(type)` | :343 [S] | YES | YES |
| Category | category `displayName` | :352 [S] | YES | YES |
| Timestamp | `SatelliteAnomaly.timestamp` | :362 [S] | YES | YES |
| Severity | `SatelliteAnomaly.severity` | :375 [S] | YES | YES |
| Description | `SatelliteAnomaly.description` | :386 [S] | YES | YES |
| Technical details map | `SatelliteAnomaly.technicalDetails` | :397-406 [S][exp] | TD | YES |
| Recommendations | `SatelliteAnomaly.recommendations` | :413-423 [S][exp] | YES | YES |
| Clear all | action | :115-123 [S] | YES | YES |

### 9c. GNSS

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Fix active / no fix | `gnssStatus.hasFix` | S/SatelliteDetectionGnssCards.kt:106-178; Nearby 857 [S] | YES | YES |
| N satellites in fix | `gnssStatus.satellitesUsedInFix` | same [S] | YES | YES |
| Spoofing risk chip | `gnssStatus.spoofingRiskLevel` | same [S] | YES | YES |
| JAMMING chip | `gnssStatus.jammingDetected` | same [S][cond] | YES | YES |
| Satellites total | `gnssStatus.totalSatellites` | same [S] | YES | YES |
| Avg C/N0 | `gnssStatus.averageCn0DbHz` | same [S] | TD | YES |
| Raw data available | `gnssStatus.hasRawMeasurements` | same [S] | TD | YES |
| Constellation counts | `gnssStatus.constellationCounts` | :229-235 [S] | YES | YES |
| HDOP / VDOP / PDOP | `gnssStatus.hdop/vdop/pdop` | :246-265 [S] (only place) | TD | YES |
| Fix accuracy m | `gnssStatus.fixAccuracyMeters` | :246-265 [S]; D export | TD | YES |
| Satellite: constellation code, name + svid | `SatelliteInfo.constellation`, `svid` | :274-361 [S] | TD | YES |
| Satellite: IN FIX | `usedInFix` | same [S] | TD | YES |
| Satellite: elevation / azimuth | `elevationDegrees`, `azimuthDegrees` | same [S] | TD | YES |
| Satellite: C/N0 | `cn0DbHz` | same [S] | TD | YES |
| Satellite: EPH / ALM | `hasEphemeris`, `hasAlmanac` | :347-354 [S] (only place) | TD | YES |
| Satellite: carrier MHz | `carrierFrequencyHz` | :361 [S] (only place) | TD | YES |
| Anomaly: emoji, type, time, confidence, description | `GnssAnomaly.*` | :417-450 [S] | YES | YES |
| Anomaly: severity | `GnssAnomaly.severity` | Nearby GNSS cards [S] | YES | YES |
| Anomaly: technical details | `GnssAnomaly.technicalDetails` | :460-466 [S][exp] | TD | YES |
| Anomaly: contributing factors | `GnssAnomaly.contributingFactors` | :472-481 [S][exp] | TD | YES |
| Anomaly: affected constellations | `GnssAnomaly.affectedConstellations` | :488-491 [S][exp] | TD | YES |
| Raw measurements count | `gnssMeasurements.measurementCount` | :540 [S][cond] | TD | YES |
| Pseudorange / carrier phase / Doppler availability | `gnssMeasurements.*` | :543-551 [S] | TD | YES |
| Clock bias ms | `gnssMeasurements.clockBiasNs` | :560 [S] | TD | YES |
| Clock drift ns/s | `gnssMeasurements.clockDriftNsPerSec` | :567 [S] | TD | YES |
| Clock discontinuities | `gnssMeasurements.clockDiscontinuityCount` | :574 [S] | TD | YES |
| Multipath satellites | `gnssMeasurements.multipathIndicators` | :585-592 [S][cond] | TD | YES |
| Recent events: title, description, time, anomaly colour | `GnssEvent.title/description/timestamp/isAnomaly` | :604-642 [S] (first 10) | YES | YES (all) |
| Event threat level | `GnssEvent.threatLevel` | colour only | YES | YES |

## 10. Sensor: Ultrasonic

Sources: `UltrasonicDetectionScreen` and the Nearby Audio tab.

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Monitor state text (beacons detected / scanning / waiting / not scanning) | `status.ultrasonicActivityDetected`, `status.isScanning`, `isScanning` | S/UltrasonicDetectionScreen.kt:287-297 [S] | YES | YES |
| Threat level text | `ultrasonicStatus.threatLevel.displayName` | S/NearbyDevicesScreen.kt:364, 439 [S] (only text form) | YES | YES |
| Active beacon count | `status.activeBeaconCount` | :306-358 [S] | YES | YES |
| Noise floor dB | `status.noiseFloorDb` | :343-358 [S] | TD | YES |
| Peak frequency | `status.peakFrequency` | :343-358, 416-485 [S][cond] | TD | YES |
| Peak amplitude dB | `status.peakAmplitudeDb` | :416-485 [S][cond]; Nearby 476-483 [S] | TD | YES |
| Last scan | `status.lastScanTime` | :365-369 [S][cond] | YES | YES |
| Privacy / About cards | static | :495-594 [S] | YES (explainer) | YES |
| Beacon: frequency kHz | `BeaconDetection.frequency` | :714 [S] | YES | YES |
| Beacon: possible source | `.possibleSource` | :720 [S] | YES | YES |
| Beacon: peak amplitude | `.peakAmplitudeDb` | :731 [S] | YES | YES |
| Beacon: detection count | `.detectionCount` | :737 [S] | YES | YES |
| Beacon: first / last detected | `.firstDetected`, `.lastDetected` | :750-755 [S][exp] | TD | YES |
| Beacon: location 5 dp | `.latitude/.longitude` | :757-760 [S][exp][cond] (only place) | TD | YES |
| Known beacon frequencies table | static | :792 [S][exp] | collapsed | YES |
| Anomaly: emoji, type, time, confidence, description | `UltrasonicAnomaly.*` | :972-1007 [S] | YES | YES |
| Anomaly: severity | `UltrasonicAnomaly.severity` | card [S] | YES | YES |
| Anomaly: technical details | `.technicalDetails` | :1017-1024 [S][exp] | TD | YES |
| Anomaly: frequency | `.frequency` | :1029-1031 [S][exp][cond] | TD | YES |
| Anomaly: amplitude dB | `.amplitudeDb` | :1034-1035 [S][exp][cond] (only place) | TD | YES |
| Anomaly: contributing factors | `.contributingFactors` | :1038-1048 [S][exp] | TD | YES |
| Debug export ultrasonic status / anomalies / beacons | various | VM/MainViewModelDebug.kt:318-353 [D] | NO | YES |

## 11. Sensor: RF (Flipper)

Sources: `RfDetectionScreen`, the Flipper tab, the device picker, and TPMS.

### 11a. RF analysis

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Environment risk | `rfStatus.environmentRisk` | S/RfDetectionScreen.kt:265-335 [S] | YES | YES |
| Networks / avg signal / drones / cameras | `totalNetworks`, `averageSignalStrength`, `dronesDetected`, `surveillanceCameras` | :352-371 [S] | YES | YES |
| Possible jammer banner | `rfStatus.jammerSuspected` | :377-402 [S][cond] | YES | YES |
| Noise level | `rfStatus.noiseLevel` | :496-509 [S] | TD | YES |
| Channel congestion | `rfStatus.channelCongestion` | :522-531, 651-701 [S] | TD | YES |
| Last scan | `rfStatus.lastScanTime` | :531 [S][exp] | YES | YES |
| Band distribution 2.4 / 5 / 6 GHz | `rfStatus.band24GHz/band5GHz/band6GHz` | :562-632 [S] | TD | YES |
| About RF analysis | static | :713-765 [S] | YES (explainer) | YES |
| Anomaly list (non-advanced-only) | `getFilteredRfAnomaliesWithFp()` | :849 [S] | YES | YES |
| Anomaly list items with `isAdvancedOnly` (LOW confidence, interference, spectrum, unusual activity) | `RfAnomaly.isAdvancedOnly` | VM/MainViewModelFilters.kt:468-476 [A] | NO | YES |
| Anomaly: emoji, name, time | `type.emoji`, `displayName`, `timestamp` | :877-888 [S] | YES | YES |
| Anomaly: severity | `RfAnomaly.severity` | card [S] | YES | YES |
| Anomaly: confidence | `RfAnomaly.confidence` | :900 [S] | YES | YES |
| Anomaly: description | `RfAnomaly.description` | :911 [S] | YES | YES |
| Anomaly: technical details | `RfAnomaly.technicalDetails` | :922-929 [S][exp] | TD | YES |
| Anomaly: contributing factors | `RfAnomaly.contributingFactors` | :934-944 [S][exp] | TD | YES |
| Drone: manufacturer, SSID, distance, rssi | `DroneInfo.manufacturer/ssid/estimatedDistance/rssi` | :1096-1120 [S] | YES | YES |
| Drone: BSSID, first, last, times, signal | `DroneInfo.bssid/firstSeen/lastSeen/seenCount/rssi` | :1134-1138 [S][exp] | TD | YES |
| Drone: location 5 dp | `DroneInfo.latitude/longitude` | :1140-1143 [S][exp][cond] | TD | YES |
| Export Debug Info action | `viewModel.exportAllDebugInfo()` | S/RfDetectionScreen.kt:101-121 [A] (moves to Developer) | NO | YES |

### 11b. Flipper connection and status

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Connection status text (reconnecting n/max, connected via, handshaking, …) | `flipperConnectionState`, `connectionType`, `lastError`, `autoReconnectState.attemptNumber/maxAttempts` | S/MainScreenFlipperConnection.kt:544-561 [S] | YES | YES |
| BLE link dBm + bars | `uiState.flipperConnectionRssi` | :567-570, 672-711 [S][cond] | TD | YES |
| Connection type badge | `connectionType.name` | :573-593 [S][cond] | YES | YES |
| Connecting / error card + last error | `flipperLastError` | :239-318 [S][cond] | YES | YES |
| Device picker: recent devices name, address, type | `flipperRecentDevices[]` | :785-796, 944-974 [S] | YES | YES |
| Device picker: nearby name, address, RSSI | `flipperDiscoveredDevices[]` | :997-1036 [S] | YES | YES |
| Scanning-for-devices state | `flipperIsScanningForDevices` | :817-873 [S] | YES | YES |
| Battery % | `flipperStatus.batteryPercent` | S/MainScreenFlipperStatus.kt:72-88 [S]; D | YES | YES |
| Uptime formatted | `flipperStatus.uptimeSeconds` | :117 [S] | YES | YES |
| Uptime raw seconds | `flipperStatus.uptimeSeconds` | :475-481 [A] | NO | YES |
| Scanning ACTIVE / IDLE | `flipperIsScanning` | :150 [S] | YES | YES |
| Detections | `flipperDetectionCount` | :195 [S] | YES | YES |
| WIPS alerts (app-side) | `flipperWipsAlertCount` | :200-204 [S] | YES | YES |
| WIPS alerts (device-side) | `flipperStatus.wipsAlertCount` | :444-465 [A] (only place) | NO | YES |
| Mini stats WiFi / Sub-GHz / BLE / NFC | `wifiScanCount`, `subGhzDetectionCount`, `bleScanCount`, `nfcDetectionCount` | :218-221 [S] | TD | YES |
| IR detections | `flipperStatus.irDetectionCount` | :444-465 [A] (only place) | NO | YES |
| Capabilities WiFi board / Sub-GHz / BLE / IR / NFC ready | `wifiBoardConnected`, `subGhzReady`, `bleReady`, `irReady`, `nfcReady` | :295-315 [S] | YES | YES |
| Scanner status chips with counts | ready flags + counts | :420-436 [A] | NO | YES |
| Protocol version | `flipperStatus.protocolVersion` | :402-408 [A] (only place) | NO | YES |
| Scheduler paused / running | `scanSchedulerStatus.isPaused` | S/MainScreenFlipperScanControls.kt:109-130 [S] | YES | YES |
| WiFi loop: active, scanning, interval, last scan, cooldown | `wifiScanActive`, `isWifiScanning`, `wifiScanIntervalSeconds`, `lastWifiScanTime`, `wifiScanCooldownUntil` | :141-150, 268-390 [S] | TD | YES |
| Sub-GHz loop (same fields) | `subGhzScanActive`, `isSubGhzScanning`, `subGhzScanIntervalSeconds`, `lastSubGhzScanTime`, `subGhzScanCooldownUntil` | :152-161 [S] | TD | YES |
| BLE loop (same fields) | `bleScanActive`, `isBleScanning`, `bleScanIntervalSeconds`, `lastBleScanTime`, `bleScanCooldownUntil` | :163-172 [S] | TD | YES |
| NFC on-demand loop | `nfcScanEnabled`, `isNfcScanning`, `lastNfcScanTime`, `nfcScanCooldownUntil` | :194-205 [S][cond] | TD | YES |
| IR on-demand loop | `irScanEnabled`, `isIrScanning`, `lastIrScanTime`, `irScanCooldownUntil` | :207-218 [S][cond] | TD | YES |
| WIPS chip "Active monitoring" | `wipsEnabled` | :220-228 [S][cond] | YES | YES |
| Sub-GHz range | `subGhzFrequencyStart/End` | :238-241 [S][cond] | TD | YES |
| Heartbeat | `heartbeatActive`, `heartbeatIntervalSeconds` | :248-258 [S] | TD | YES |
| FAP install progress | `flipperIsInstalling`, `flipperInstallProgress` | S/MainScreenFlipperTab.kt:362-417 [S] | YES | YES |
| Disconnected empty state (depends on history) | `onboardingSettings.hasEverConnected` | S/MainScreenFlipperTab.kt:291-300 [S] | YES | YES |

### 11c. TPMS (`TpmsSensorsCard.kt`)

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Sensor count, own sensor count | `TpmsUiState.*`, `ownSensorCount` | TpmsSensorsCard.kt [S] | YES | YES |
| Trips observed, frames received, has location | `tripsObserved`, `framesReceived`, `hasLocation` | same [S] | TD | YES |
| Row: ownership, assessment score / threat level | `TpmsSensorView.*` | same [S] | YES | YES |
| Row: sightings, places, last seen | `TpmsSensorView.*` | same [S] | YES | YES |
| Row: frequency MHz, last pressure kPa, last temperature °C | `frequency`, `lastPressureKpa`, `lastTemperatureC` | same [S] | TD | YES |

Flipper configuration (connection preferences, scan modules, WIPS settings, active probes) is settings, not telemetry. It moves to Settings > Devices and AI and is out of scope here.

## 12. Settings > System > Service health

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| "Updated HH:mm:ss" | local `lastUpdated` | S/ServiceHealthStatusScreen.kt:93-96, 262-266 [S] | YES | YES |
| Scanning pulse | `uiState.isScanning` | :131 [S][cond] | YES | YES |
| Alert banner "N unhealthy • M errors" | unhealthy count, `recentErrors.size` | :391-446 [S][cond] | YES | YES |
| Tab badges (detector errors, total errors) | `detectorErrorCount`, `+ recentErrors.size` | :89-90, 179-180 [S][cond] | YES | YES |
| Health score (healthy / running) + phrase + ring | `detectorHealth` | S/ServiceHealthDashboard.kt:158-226 [S] | YES | YES |
| Quick chips N errors / N unhealthy / All OK | counts | :251-290 [S][cond] | YES | YES |
| Subsystem rows BLE / WiFi / Location / Cellular / Satellite + state | `uiState.*Status` | :465-512 [S] | YES | YES |
| Subsystem Error / PermissionDenied / Paused payload text | `SubsystemStatus` fields | not shown (D export only) | TD | YES |
| BLE scans | `scanStats.totalBleScans` | :327 [S] | YES | YES |
| WiFi scans (successful) | `scanStats.successfulWifiScans` | :333 [S]; Settings :928 [ShowAdv] | YES | YES |
| BLE seen / WiFi seen | `bleDevicesSeen`, `wifiNetworksSeen` | :339-345 [S]; Settings :923-924 [ShowAdv] | YES | YES |
| Total WiFi scans (requested) | `scanStats.totalWifiScans` | WifiThrottleStatusSection.kt:74; Settings :927 [ShowAdv] | YES | YES |
| Throttled WiFi scans | `throttledWifiScans` | :75; Settings :930-935 [ShowAdv] | YES | YES |
| Failed WiFi scans | `failedWifiScans` | :76 [S] | YES | YES |
| System throttle state | `wifiScanThrottleEnabled`, `wifiThrottleBypassActive` | :40-43, 70 [S] | YES | YES |
| Scan interval | `wifiScanIntervalMs` | :48-50, 73 [S] | YES | YES |
| Not made (device idle) | `wifiIdleSkippedScans` | :77 [S] | YES | YES |
| Idle notice (paused / scanning / resumed, elapsed) | `wifiDeviceIdleSinceMs`, `wifiIdlePrivilegedScan`, `wifiLastIdleEndMs`, `wifiLastIdleDurationMs`, `wifiLastIdlePaused`, `lastWifiSuccessTime` | :93-135 [S][cond] | YES | YES |
| Last BLE / WiFi success | `lastBleSuccessTime`, `lastWifiSuccessTime` | S/SettingsScreen.kt:938-947 [ShowAdv][cond] | TD | YES |
| Detections created | `scanStats.detectionsCreated` | VM/MainViewModelDebug.kt:150 [D] only | TD | YES |
| Seen devices: BLE / WiFi / cell total and active | `seenBleDevices`, `seenWifiNetworks`, `seenCellTowers` | S/ServiceHealthDashboard.kt:369-388 [S][collapsed] | collapsed | YES |
| IPC connection bound | `viewModel.serviceConnectionBound` | :408-416 [S][collapsed] | TD | YES |
| Scan status / scanning active | `scanStatus`, `isScanning` | :428-441 [S][collapsed] | TD | YES |
| Detector filter chips All / Running / Unhealthy / Errors | local | S/ServiceHealthStatusScreen.kt:584-624 [S] | YES | YES |
| Detector card name, dot, Stopped / Unhealthy / Healthy | `detectorHealth[*].isRunning/isHealthy` | :705-740 [S] | YES | YES |
| Detector last success | `health.lastSuccessfulScan` | :764-765 [S][cond] | YES | YES |
| Detector consecutive failures | `health.consecutiveFailures` | :768-770 [S][cond] | YES | YES |
| Detector restarts | `health.restartCount` | :773-775 [S][cond] | YES | YES |
| Detector last error + time | `health.lastError`, `health.lastErrorTime` | :780-813 [S][cond] | YES | YES |
| Detector errors (diagnostics): source, message, time, recoverable (<5 failures) | `detectorHealth` with `lastError` | S/ServiceHealthDiagnostics.kt:39-80, 245-270 [S][cond] | YES | YES |
| Service errors: subsystem, message, time, recoverable | `recentErrors[]` | :94-101 [S][cond] | YES | YES |
| Threading health score | `threadingSystemState.healthScore` | :357-395 [S][collapsed] | collapsed | YES |
| Threads | `.processThreadCount` | :329 [S][collapsed] | TD | YES |
| Active jobs | `.totalActiveJobs` | :335 [S][collapsed] | TD | YES |
| Executions /min | `.totalExecutionsPerMinute` | :341 [S][collapsed] | TD | YES |
| Average success % | `.averageSuccessRate` | :347 [S][collapsed] | TD | YES |
| Threading alerts severity / title / time / message | `threadingAlerts[]` | :405-452 [S][collapsed][cond] | collapsed | YES |
| Scanner card name, Stalled / Active / Idle | `threadingScannerStates[id].isStalled/activeJobCount` | :466-526 [S][collapsed] | TD | YES |
| Scanner executions (per min) | `.totalExecutions`, `.executionsPerMinute` | :547-553 [S][collapsed] | TD | YES |
| Scanner success % | `.successRate` | :560-566 [S][collapsed] | TD | YES |
| Scanner avg time ms | `.avgExecutionTimeMs` | :574-580 [S][collapsed] | TD | YES |
| Stop all scanning / force stop service | actions | S/SettingsScreen.kt:1035-1095 [ShowAdv] | NO | YES |

## 13. Settings > System > Developer

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Technical details switch (merges Show Advanced + Advanced Mode) | `detectionSettings.showAdvancedSettings`, `uiState.advancedMode` | S/SettingsScreen.kt:832-908 [S]/[ShowAdv] | YES (the switch itself) | YES |
| Export Debug Info (full text export, all sections in VM/MainViewModelDebug.kt:110-580) | `exportAllDebugInfo()` | S/MainScreen.kt:241; S/RfDetectionScreen.kt:101 [A] | NO | YES |
| Export header: app version, device, Android/API, advanced mode | `getAppVersion()`, `Build.*` | VM/MainViewModelDebug.kt:116-123 [D] | NO | YES |
| Export detection breakdown by type / protocol / method / level, time span, rate | detections | VM/MainViewModelDebug.kt:486-533 [D] (only place) | NO | YES |
| Export all detections list | detections | VM/MainViewModelDebug.kt:539-557 [D] | NO | YES |
| Test mode enable | `config.enabled` | S/TestModeSettingsScreen.kt:69, 166-177 [ShowAdv] | NO | YES |
| Test mode active banner | `config.enabled` | :82-84, 205 [cond] | YES (if on) | YES |
| Active scenario name, detections, duration | `status.activeScenarioName`, `detectionCount`, `sessionDurationMs` | :380-403 [cond] | NO | YES |
| Scenario cards: name, description, protocols, threat, running | `scenario.*`, `status.activeScenarioId` | :243-271 [ShowAdv] | NO | YES |
| Data emission interval | `config.dataEmissionIntervalMs` | :291-304 [ShowAdv] | NO | YES |
| Simulate signal variation | `config.simulateSignalVariation` | :318-326 [ShowAdv] | NO | YES |
| Show test mode banner | `config.showTestModeBanner` | :342-350 [ShowAdv] | NO | YES |
| Capture recording progress (time, events, size, limits) | `status.recordingStartedAtMs`, `recordedEvents`, `recordedBytes`, `request.maxMinutes/maxMegabytes` | ScanCaptureSection.kt:215-219 [cond] | NO | YES |
| Capture options: redact, location precision, stop after, size limit | `request.*` | :222-300 [ShowAdv] | NO | YES |
| Recording message | `status.recordingMessage` | :301-311 [cond] | NO | YES |
| Replay speed + progress (done/total, detections) + message | `replaySpeed`, `status.replayDone/replayTotal/replayDetections/replayMessage` | :347-388 [ShowAdv][cond] | NO | YES |
| Captures list: name, size, modified | `captures[].name/sizeBytes/modifiedAtMs` | :130-137, 430-447 [ShowAdv] | NO | YES |
| OUI database entry count | `ouiSettings.totalEntries` | OuiSettingsSection.kt:65-66 [ShowAdv] | NO | YES |
| OUI last updated / error | `ouiSettings.lastUpdateTimestamp`, `lastUpdateError`, `lastUpdateSuccess` | :75-92 [ShowAdv] | NO | YES |
| OUI updating, auto update, interval, WiFi only | `isOuiUpdating`, `autoUpdateEnabled`, `updateIntervalHours`, `useWifiOnly` | :106-235 [ShowAdv] | NO | YES |

## 14. Alert (emergency full-screen alert)

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| "ALERT" header | static | ui/EmergencyAlertActivity.kt:451-452 [S] | YES | YES |
| Title (upper-case) | `EXTRA_TITLE` | :168, 509-510 [S] | YES | YES |
| Time | `EXTRA_TIMESTAMP` | :174, 522-523, 658 [S] | YES | YES |
| Device type | `EXTRA_DEVICE_TYPE` | :170, 536-537 [S] | YES | YES |
| Message | `EXTRA_MESSAGE` | :169, 558-559 [S] | YES | YES |
| Threat level + accent colour | `EXTRA_THREAT_LEVEL` | :171-173, 376-383, 573-583 [S] | YES | YES |
| Detection ID (navigation only, not shown) | `EXTRA_DETECTION_ID` | :614-646 | NO | YES (as text in technical line) |
| Sound / vibration | `EXTRA_PLAY_SOUND`, `EXTRA_VIBRATE` | :160-164 [S] | YES | YES |
| Dismiss / View details | actions | :614-646 [S] | YES | YES |

---

## 15. Model fields never shown today

These fields are collected but no reachable screen draws them; some are drawn only by dead code. Advanced mode must show them too, normally under "Technical details" on the target screen named in each subsection. Simple mode: NO unless stated otherwise.

### 15a. Detection detail

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Raw data hex/ASCII frame | `Detection.rawData` | `C/RawDataHexView.kt` (`formatRawDataHex`; moved in Phase 1 from the dead `DetectionCard.kt`), not rendered yet: Phase 2 must render it in advanced Technical details, skipping Remote ID JSON. `rawData` is otherwise used only to decode Remote ID | NO | YES |
| Analysis & tips contextual insight | `ContextualInsights`; tips logic `generateDetectionInsight(d)` | `C/DetectionInsights.kt` (`generateDetectionInsight`; moved in Phase 1 from the dead `DetectionCard.kt`), not rendered yet: Phase 2 must render it | YES (tips) | YES |
| AI analysis card: model status, on-device vs cloud, processing ms | `AiAnalysisResult.wasOnDevice`, `processingTimeMs`; `AiModelStatus` (`DetectionAnalyzer.modelStatus`: NotDownloaded / Downloading % / Initializing / Ready / Error message) | removed in Phase 1 (was dead code: C/AiAnalysisCard.kt `AiAnalysisCard`). `processingTimeMs` + `modelUsed` still show in the AI result dialog (row in section 1); model status still shows in S/AiSettingsScreen.kt:425-470; `wasOnDevice` is shown nowhere | NO | YES |
| AI analysis card: analysis markdown, recommendations, error | `AiAnalysisResult.analysis`, `recommendations`, `error` | removed in Phase 1 (was dead code: C/AiAnalysisCard.kt); same fields still in the AI result dialog (section 1) | YES | YES |
| Fleet threat assessment card (assessment text, total / critical / high counts) | `AiAnalysisResult.threatAssessment` from `PatternAnalyzer.generateThreatAssessmentInternal`; detection counts | removed in Phase 1 (was dead code: C/AiAnalysisCard.kt `ThreatAssessmentCard`); assessment text still in the AI result dialog (section 1) | YES | YES |
| AI FP fields | `AiAnalysisResult.isFalsePositive`, `falsePositiveConfidence`, `falsePositiveBanner`, `falsePositiveReasons`, `isFalsePositiveLikely`, `falsePositiveLikelihoodPercent` | removed in Phase 1 (was dead code: C/AiAnalysisCard.kt `AiAnalysisCard`, `FalsePositiveBanner`); the fields remain on `AiAnalysisResult` (data/AiSettings.kt) | YES (banner) | YES |
| AI simple explanation | `AiAnalysisResult.simpleExplanation` | never | YES | YES |
| AI technical details / structured data / cancelled | `AiAnalysisResult.technicalDetails`, `structuredData`, `wasCancelled` | never | NO | YES |
| Structured analysis (all 8 fields) | `StructuredAnalysis.*` | never | NO | YES |
| Remote ID addresses, first seen, protocol version | `RemoteIdSnapshot.addresses`, `firstSeenAt`, `protocolVersion` | never | NO | YES |
| Enriched cellular, not shown | `CellularAnomalyAnalysis.downgradeWithSignalSpike`, `downgradeWithNewTower`, `encryptionDowngraded`, `distanceMeters`, `speedKmh`, `movementType`, `impossibleSpeed`, `timeBetweenSamplesMs`, `isInFamiliarArea`, `nearbyTrustedCells`, `cellAgeSeconds`, `currentEncryption`, `previousEncryption`, `vulnerabilityNote`, `networkGenerationChange`, `lacTacChanged`, `operatorChanged`, `isRoaming`, `signalDeltaDbm`, `signalSpikeDetected`, `movementKnown`, `isLikelyNormalHandoff`, `isLikelyCarrierBehavior`, `isLikelyEdgeCoverage`, `isLikely5gBeamSteering` | never | NO | YES |
| Enriched cellular FP fields below 30 % | `falsePositiveLikelihood`, `fpIndicators` (hidden when ≤30) | hidden | NO | YES |
| Enriched GNSS, not shown | `GnssAnomalyAnalysis.expectedConstellations`, `missingConstellations`, `unexpectedConstellation`, `constellationMatchScore`, `historicalCn0Mean`, `historicalCn0StdDev`, `cn0DeviationSigmas`, `cn0Anomalous`, `cn0TooUniform`, `cumulativeDriftNs`, `driftTrend`, `driftAnomalous`, `maxDriftInWindowNs`, `driftJumpCount`, `geometryScore`, `elevationDistribution`, `azimuthCoverage`, `lowElevHighSignalCount`, `uniformityScore`, `signalSpikeCount`, `signalDropCount`, `jammingIndicators`, `crossConstellationCount`, `crossConstellationConsistent`, `allConstellationsIdenticalSignals`, `crossConstellationSpoofingAdjustment`, `isLikelyNormalOperation`, `isLikelyUrbanMultipath`, `isLikelyIndoorSignalLoss`, `hasFix`, `hdop`, `pdop`, `environmentGuidance`, observed constellation names | never | NO | YES |
| Enriched ultrasonic, not shown | `BeaconAnalysis.avgAmplitudeDb`, `amplitudeVariance`, `amplitudeProfile`, `matchedSource`, `sourceConfidence`, `sourceCategory`, `persistenceScore`, `detectionDurationMs`, `noiseFloorDb`, `environmentalContext`, `concurrentBeaconCount`, `isLikelyAmbientNoise`, `isLikelyDeviceArtifact`, `frequencyStabilityHz`, `isFrequencyStable`, `hasKnownModulationPattern`, `modulationPatternType`, `whatItDoes`, `recommendedAction`, `isFollowingAcrossLocations` | never | YES (`whatItDoes`, `recommendedAction`) | YES |
| Enriched WiFi following, not shown | `FollowingNetworkAnalysis.avgTimeBetweenSightingsMs`, `timePattern`, `trackingDurationMs`, `leadsUser`, `lagTimeMs`, `totalDistanceTraveledMeters`, `signalTrend`, `signalVariance`, `followingDurationMs`, `riskIndicators`, `isLikelyNeighborNetwork`, `isLikelyMobileHotspot`, `isLikelyCommuterDevice`, `isLikelyPublicTransit` | never | NO | YES |
| Enriched satellite, not shown | other `metadata` keys, `signalCharacteristics`, `timestamp` | never | NO | YES |
| Enriched RF environment, not shown | `anomalyType`, `anomalyConfidence`, `anomalyDescription`, `contributingFactors`, `environmentStatus`, `isWifiProxyBased` | never | NO | YES |
| Hidden network analysis (all ~20 fields) | `RfEnvironment.hiddenNetworkAnalysis` (`HiddenNetworkAnalysis.*`) | never | NO | YES |
| Enriched WiFi SSID, not shown | `bssid`, `frequencyMhz`, `capabilities`, `nearbyApCount`, `detectionMethodName`, `patternManufacturer` | never | NO | YES |
| Enriched BLE, not shown | `BleAnalysisData.deviceName`, `macAddress`, `manufacturer`, `deviceCategory`, `isConnectable`, `txPowerLevel`, `serviceUuids`, `manufacturerIds`, `durationMinutes`, `averageRssi`, `rssiVariance`, `isPossessionSignal`, `spamEventsCount`, `isLikelyConsumerDevice`, `isLikelyOwnDevice`, `isPassingBy` | never | NO | YES |
| Enriched TPMS, not shown | `frequencyHz`, `firstSeen`, `lastSeen`, `lastRssi`, `lastPressureKpa`, `lastTemperatureC` | never | NO | YES |
| Shannon anomaly (all fields) | `ShannonAnomaly.id`, `timestamp`, `type`, `severity`, `confidence`, `description`, `details` | static text only (C/EnrichedDataWidgets.kt:477) | YES (type, description) | YES |

### 15b. Detections

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Correlation score | `CorrelatedThreat.correlationScore` | never | NO | YES |
| Correlation time window | `CorrelatedThreat.timeWindow` | never | NO | YES |
| Detections 6+ in related list | `relatedDetections` beyond 5 | unreachable ("See all" not wired) | YES | YES |

### 15c. Home

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Battery mode / level / charging | `currentBatteryMode`, `currentBatteryLevel`, `isBatteryCharging`, IPC `BatteryState` | flow not consumed | YES (when it limits scanning) | YES |
| Microphone foreground refused | `microphoneForegroundRefused` | flow not consumed | YES (needs attention) | YES |
| Database available | `isDatabaseAvailable` | flow not consumed | YES (needs attention) | YES |
| High-activity devices | `highActivityDevices` | flow not consumed | YES | YES |

### 15d. Nearby

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Device type | `SeenDevice.type` | never | NO | YES |
| Manufacturer data | `SeenDevice.manufacturerData` | used only for the locate target | NO | YES |
| Advertising rate | `SeenDevice.advertisingRate` | never | NO | YES |

### 15e. Sensor: Cellular

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Current cell location | `CellStatus.latitude`, `longitude` | never | NO | YES |
| Anomaly cell id / previous cell / previous signal / previous network | `CellularAnomaly.cellId`, `previousCellId`, `previousSignalStrength`, `previousNetworkType` | never | NO | YES |
| Anomaly MCC-MNC | `CellularAnomaly.mccMnc` | never | NO | YES |
| Anomaly location | `CellularAnomaly.latitude`, `longitude` | never | NO | YES |
| Anomaly analysis object | `CellularAnomaly.analysis` | never (only via enriched data in detail) | NO | YES |
| Event location | `CellularEvent.latitude`, `longitude` | never | NO | YES |
| Seen tower LAC/MCC/MNC in export only lists | `SeenCellTower.*` | D export | NO | YES |

### 15f. Sensor: Wi-Fi

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Anomaly location | `WifiAnomaly.latitude`, `longitude` | never | NO | YES |
| Anomaly following analysis | `WifiAnomaly.followingAnalysis` | never | NO | YES |
| Anomaly threat score | `WifiAnomaly.threatScore` | never | YES | YES |
| WiFi event stream (all fields) | `rogueWifiEvents` (`WifiEvent.*`) | flow not consumed | YES (24 h history) | YES |
| Network history / sightings / signal samples | `NetworkHistory`, `NetworkSighting`, `SignalSample` | never | NO | YES |

### 15g. Sensor: Satellite + GNSS

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Satellite cell info: PLMN, MCC, MNC, NCI, TAC, PCI | `SatelliteConnectionState.cellInfo.*` (`SatelliteCellInfo`) | removed in Phase 1 (was dead code: `S/SatelliteScreen.kt:407-451`); still held in `SatelliteMonitor.satelliteState` | NO | YES |
| Satellite cell info: NRARFCN + band name, NTN band confirmed | `ci.nrarfcn`, `ci.bandName`, `ci.isNtnBand` | removed in Phase 1 (was dead code: S/SatelliteScreen.kt) | NO | YES |
| Satellite cell info: RSRP / RSRQ / SINR, SS-* and CSI-* | `ci.rsrp`, `rsrq`, `sinr`, `ssRsrp`, `ssRsrq`, `ssSinr`, `csiRsrp`, `csiRsrq`, `csiSinr` | removed in Phase 1 (was dead code: S/SatelliteScreen.kt, SS-* and CSI-* only); `rsrp`/`rsrq`/`sinr` never shown | NO | YES |
| Satellite cell info timestamp | `ci.timestamp` | never (not even in the removed S/SatelliteScreen.kt) | NO | YES |
| Device supports satellite | `SatelliteStatusSummary.deviceSupported` (and rest of summary) | removed in Phase 1 (was dead code: `S/SatelliteScreen.kt:748-815`); source `SatelliteMonitor.getSatelliteStatusSummary()` | YES | YES |
| Satellite status summary: recent unexpected-connection count (last hour) | `SatelliteStatusSummary.recentAnomalyCount` | never (summary was passed to the removed S/SatelliteScreen.kt, which read only `deviceSupported`) | YES | YES |
| Provider latency / orbit altitude estimates, HARQ, emergency partner, messaging limits | static per provider | removed in Phase 1 (was dead code: `S/SatelliteScreen.kt:356-506`). Constellation, D2D sats, orbital speed, pass duration, technology, modem, partner, free period, coverage still in S/SatelliteDetectionConnectionCards.kt:376-402; max message length at :586-589. Gone: typical latency (~30/~50 ms), orbit altitude (540/780/35,786 km), "HARQ Processes 32", "Send Time ~10-60 s". The live screen dropped the latency/orbit values on purpose because they looked like measurements; if shown again, label them "typical, not measured" | NO | YES (labelled typical) |
| Removed SatelliteScreen cards still shown elsewhere: connection card (connected/terrestrial, network name, signal level, type, provider, technology), capability chips (SMS / MMS / 911 / Location / Voice), connection parameters (network, operator, radio tech, NTN band, frequency), anomaly cards (type, time, severity, description, technical details map, recommendations), carrier coverage list, "About Satellite Monitoring", detection rules card (`SatelliteDetectionHeuristics.DetectionRules.RULES` name / description / severity) | `SatelliteConnectionState.*`, `SatelliteAnomaly.*`, static | removed in Phase 1 (was dead code: S/SatelliteScreen.kt); every field is still drawn by the sections 9a and 9b rows (S/SatelliteDetection*.kt) | as in 9a/9b | YES |
| Satellite connection history | `satelliteHistory` (`SatelliteConnectionEvent.*`) | ViewModel only | YES (24 h history) | YES |
| TLE, satellite position, NTN signal characteristics, protocol parameters, modem state transitions | `TleData`, `SatellitePosition`, `NtnSignalCharacteristics`, `NtnProtocolParameters`, `ModemStateTransition` | never | NO | YES |
| GNSS status timestamp | `GnssEnvironmentStatus.timestamp` | never | NO | YES |
| Baseband C/N0 | `SatelliteInfo.basebandCn0DbHz` | never | NO | YES |
| Measurements timestamp | `GnssMeasurementData.timestamp` | never | NO | YES |
| GNSS anomaly location / analysis | `GnssAnomaly.latitude`, `longitude`, `analysis` | never | NO | YES |
| GNSS event location | `GnssEvent.latitude`, `longitude` | never | NO | YES |
| GNSS monitor status | `gnssMonitorStatus` | flow not consumed | YES | YES |
| Confirmation / cross-constellation / Kremlin pattern / gradual drift / constellation targeting / environment / constellation health | `ConfirmationState`, `CrossConstellationAnalysis`, `KremlinPatternAnalysis`, `GradualDriftAnalysis`, `ConstellationTargetingAnalysis`, `EnvironmentAssessment`, `ConstellationHealth` | never | NO | YES |
| Shannon modem diag status + statistics (10 fields) | `shannonDiagStatus`, `ShannonDiagStatistics.*` | flow not consumed | NO | YES |
| Shannon anomaly stream | `shannonAnomalies` | flow not consumed | YES | YES |

Shannon is modem diagnostics. Show it on Satellite+GNSS or Cellular, whichever owns the modem section.

### 15h. Sensor: Ultrasonic

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Anomaly location / analysis | `UltrasonicAnomaly.latitude`, `longitude`, `analysis` | never | NO | YES |
| Beacon histories | `BeaconDetection.amplitudeHistory`, `locationHistory`, `frequencyHistory` | never | NO | YES |
| Beacon environment / home / other locations / reported | `environmentalContext`, `seenAtHomeLocation`, `seenAtOtherLocations`, `anomalyReported` | never | YES (home / other) | YES |
| Ultrasonic event stream, frequency bins, signature details | `ultrasonicEvents`, `FrequencyBin`, `LocationEntry`, `SignatureDetails` | flow not consumed | YES (24 h history) | YES |

### 15i. Sensor: RF (Flipper)

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| RF anomaly location | `RfAnomaly.latitude`, `longitude` | dead `exportRfDebugInfo` (VM/MainViewModelDebug.kt:630-648) | NO | YES |
| RF anomaly id | `RfAnomaly.id` | dead export | NO | YES |
| RF event stream / snapshots | `rfEvents`, `RfSnapshot` | flow not consumed | YES (24 h history) | YES |
| Flipper at-a-glance status level + text (Connection Error / Disconnected / Connecting... / Scan Error / Low Battery (N%) at ≤20 % / Scanning Paused / All Systems Active) | derived from `flipperConnectionState`, `flipperStatus.batteryPercent`, `flipperIsScanning`, `flipperLastError` | removed in Phase 1 (was dead code: C/FlipperUiComponents.kt `calculateFlipperStatusLevel`, `getFlipperStatusText`, `FlipperStatusHeader`). The inputs are still shown by the section 11b rows | YES | YES |
| Flipper quick-status summary: Connection, Battery %, Active scans (count of WiFi / Sub-GHz / BLE loops active), Detections, Scanning Active / Paused | `flipperConnectionState`, `flipperStatus.batteryPercent`, `scanSchedulerStatus.wifiScanActive/subGhzScanActive/bleScanActive`, `flipperDetectionCount`, `flipperIsScanning` | removed in Phase 1 (was dead code: C/FlipperUiComponents.kt `FlipperSummaryCard`, `FlipperViewModeToggle`). Each value is still shown by the section 11b rows; only the active-loop count is new | YES | YES |
| Auto-reconnect last attempt / next delay | `AutoReconnectState.lastAttemptTimestamp`, `nextAttemptDelayMs` | never | NO | YES |
| Discovered device last seen | `DiscoveredFlipperDevice.lastSeen` | never | NO | YES |
| Recent device last connected | `RecentFlipperDevice.lastConnectedTimestamp` | never | YES | YES |
| TPMS record last RSSI | `TpmsSensorRecord.lastRssi` | unverified / not shown | NO | YES |

### 15j. Settings > System > Service health

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Detector last restart time | `DetectorHealthStatus.lastRestartTime` | never | NO | YES |
| Restart budget exhausted | `DetectorHealthStatus.restartBudgetExhaustedReported` | never | YES (needs attention) | YES |
| Scan error code | `ScanError.code` | never | NO | YES |
| Threading system timestamp | `SystemThreadingState.timestamp` | never | NO | YES |
| Total active threads | `SystemThreadingState.totalActiveThreads` | never | NO | YES |
| Heap used / max / native MB | `heapUsedMb`, `heapMaxMb`, `nativeHeapMb` | never | NO | YES |
| IPC messages sent / received per min | `ipcMessagesSentPerMinute`, `ipcMessagesReceivedPerMinute` | never | NO | YES |
| IPC average latency / connected clients | `ipcAverageLatencyMs`, `ipcConnectedClients` | never | NO | YES |
| Stalled scanners | `SystemThreadingState.stalledScanners` | never | YES (needs attention) | YES |
| Scanner active threads, jobs started | `ScannerThreadState.activeThreadCount`, `totalJobsStarted` | never | NO | YES |
| Scanner queue depth current / max | `currentQueueDepth`, `maxQueueDepth` | never | NO | YES |
| Scanner min / max execution ms | `minExecutionTimeMs`, `maxExecutionTimeMs` | never | NO | YES |
| Scanner successes / failures / items processed | `totalSuccesses`, `totalFailures`, `totalItemsProcessed` | never | NO | YES |
| Scanner last execution / last error time / message | `lastExecutionTime`, `lastErrorTime`, `lastErrorMessage` | never | NO | YES |
| Scanner recent errors | `ScannerThreadState.recentErrors` (`ErrorRecord`) | never | NO | YES |
| Scanner stalled duration | `stalledDurationMs` | never | NO | YES |
| Scanner thread names | `threadNames` | never | NO | YES |
| Threading alert scanner id | `ThreadingAlert.scannerId` | never | NO | YES |
| Memory info / job info / execution records | `MemoryInfo`, `JobInfo`, `ExecutionRecord` | never | NO | YES |
| Error log | `errorLog` | ViewModel only | NO | YES |

### 15k. Settings > System > Developer

| field | source property | where shown today | simple mode? | advanced mode |
|---|---|---|---|---|
| Active scan configuration (all fields) | `ScanConfig.*` | never | NO | YES |
| Learned signatures + learning mode | `learnedSignatures` (`LearnedSignature.*`), `learningModeEnabled` | flow not consumed | NO | YES |
| Heuristic rules: name, disabled, conditions, logic, score, description, cooldown | `HeuristicRule.*` | dead `HeuristicRulesTab`/`HeuristicRuleCard` (S/AllDetectionsRulesTabs.kt:313-641); only the count is shown | NO | YES |
| Raven service UUIDs: name, UUID, description, data exposed, firmware versions (counted, never listed) | `DetectionPatterns.ravenServiceUuids` (`name`, `uuid`, `description`, `dataExposed`, `firmwareVersions`) | count only (S/AllDetectionsScreen.kt:116-119, :419). The list was in S/DetectionPatternsScreen.kt `RavenUuidsList`, removed in Phase 1 (was dead code) | NO | YES |
| Built-in pattern counts per type: SSID, BLE name, MAC prefix, Raven UUID, total | `DetectionPatterns.ssidPatterns/bleNamePatterns/macPrefixes/ravenServiceUuids.size` | only the total shows today (S/AllDetectionsScreen.kt:116-119 summary card). Per-type counts were in S/DetectionPatternsScreen.kt and S/RuleSettingsScreen.kt "PATTERN COUNTS", both removed in Phase 1 (were dead code) | NO | YES |
| SSID / BLE-name / MAC-prefix pattern lists (pattern, description, type, device type, threat score %, manufacturer or OUI-resolved vendor) | `DetectionPatterns.ssidPatterns`, `bleNamePatterns`, `macPrefixes` | S/AllDetectionsPatternsTab.kt:64-290 [S]. Duplicate lists in S/DetectionPatternsScreen.kt removed in Phase 1 (were dead code) | YES | YES |
| Built-in category toggles + per-category pattern counts; custom rules (name, type, pattern, description, threat score + level, enabled) | `RuleSettingsRepository.RuleSettings` (`BuiltInRuleCategory`, `CustomRule.*`) via `S/RuleSettingsViewModel.kt` | S/AllDetectionsScreen.kt:363-500 (Categories tab), S/AllDetectionsRulesTabs.kt:44-260 (Custom Rules tab) [S]. Duplicate S/RuleSettingsScreen.kt removed in Phase 1 (was dead code) | YES | YES |

Heuristic rules and Raven UUIDs belong under Settings > Detection rules. They are listed here because Developer is the nearest in-scope screen.

---

Totals (data rows): Home 35; Detections 50; Detection detail 137; Nearby 29; Map 24 (2 marked n/a: accuracy circle and "+/- Nm" estimate, removed by the map-accuracy fix); Cellular 37; Wi-Fi 26; Bluetooth LE 8; Satellite+GNSS 70; Ultrasonic 22; RF (Flipper) 55; Service health 42; Developer 20; Alert 9 (564 shown-today rows); never shown today 94. Phase 1 adds 3 shown-today rows (main Clear-all dialog, two OUI vendor rows) and 9 never-shown rows (AI analysis text, threat assessment card, status summary count, removed SatelliteScreen cards, Flipper status ×2, pattern counts, pattern lists, rule settings). The selection-bar row stays but is marked n/a (removed feature). The two Map accuracy rows stay but are marked n/a (fabricated value removed), so 3 rows in all are n/a. Total 670 (667 required in advanced mode).
