# File map: detection, service, AI, other

All paths relative to `app/src/main/java/com/flockyou/` unless noted. The map lists the main files, not every file. It has no line counts on purpose (they went stale); use `wc -l`. UI files are in [file-map-ui.md](file-map-ui.md).

## Detection Handlers & Framework

| File | Description |
|------|-------------|
| `detection/handler/BleDetectionHandler.kt` | Bluetooth LE detection entry point (check order in `handleDetection`), thresholds; spam, tracker/following analysis and signature checks are in `BleSpamDetection.kt`, `BleTrackerAnalysis.kt`, `BleSignatureChecks.kt` |
| `detection/handler/BleTrackerFrames.kt` | Pure decoders: Apple Find My (owner state, device class, battery), unwanted-tracking 0xFCB2, Find My Device network 0xFEAA, iBeacon / Eddystone |
| `detection/handler/BleFrameChecks.kt` | Standard tracker frames and beacon frames as detections |
| `detection/handler/BleTrackerMotion.kt` | Tracker motion evidence from the significant-motion sensor (phone moved / stationary, stays close across motion) |
| `detection/handler/WifiDetectionHandler.kt` | WiFi signature matching in one scan: SSID patterns, MAC prefixes, `VehicleWifiRules`, learned watch list. Behaviour (evil twin, disconnects, following, van, hidden camera) is in `service/RogueWifi*.kt` |
| `detection/handler/CellularDetectionHandler.kt` | Cellular anomaly -> `Detection`: master switch, pattern toggles, severity gate, report rate limit (`CellularDetectionPolicy.kt`). Scoring is in `service/CellularScoring.kt` |
| `detection/handler/SatelliteDetectionHandler.kt` | Satellite anomaly -> `Detection`: toggles, level, score, device type, `EnrichedDetectorData.Satellite` |
| `detection/gnss/` | Pure GNSS checks (one object per file): `GnssCn0Flatness`, `GnssSpoofingScorer`, `GnssAgcTracker`, `GnssSignalLossClassifier`, `GnssReportGate`, `GnssPositionJumpDetector`, `GnssGeometry` (computed DOP, constellation dropout), `GnssClockAnalyzer`, `GnssConstellationMatcher`, `GnssPositionCrossCheck`, `GnssRawConsistency`, `GnssDualBandCheck`, `GnssBaroAltitudeCheck`, `GnssSignalTimeline` |
| `ai/correlation/BroadbandJammingRule.kt` | `BROADBAND_JAMMING` correlation: jamming in two bands (sub-GHz, WiFi, GNSS), or one plus supporting evidence, within 5 min |
| `detection/ThreatScoring.kt` | Severity bands, `scoreToSeverity`, `reconcile` (level and score agree); impact factors are in `ImpactFactors.kt` |
| `detection/ImpactFactors.kt` | The one impact-factor table, one entry per `DeviceType` (enforced by `ImpactFactorsTest`) |
| `detection/handler/LearnedSignatureHandler.kt` | Devices the user learned ("Learn this device" in the detail menu, `ui/screens/MainViewModelLearn.kt`; removed one by one in Developer). A match needs the exact address or two agreeing factors: a service UUID or a MAC prefix alone never matches. In ephemeral mode the list is in memory only (saved devices are deleted when the mode is switched on, session devices dropped when it ends); not cut by category switches (`DetectionSettingsGate`); cleared by quick wipe and the screen-lock purge |
| `service/StoppedDetectorState.kt` | Clears the live reading of a detector that was switched off while scanning goes on (findings stay) |
| `service/DetectorRestartPolicy.kt` | When the watchdog restarts a detector; `WifiRestartPolicy` skips a WiFi restart that cannot help (doze, WiFi off, no permission, monitor mode) |
| `ai/AnalysisFeedbackTracker.kt` | "Feedback Learning": from 5 verdicts per device type the stored verdicts move the confidence shown with an analysis. Display only: never level, score, false-positive estimate or alerts; no store of its own |
| `detection/handler/BleSignatureChecks.kt` | BLE signature checks (extension functions on `BleDetectionHandler`): Axon spike evidence (CONFIRMED / UNCONFIRMED), Raven |
| `detection/handler/BleTrackerAnalysis.kt` | Tracker classification, possession signal and following analysis |
| `detection/handler/BleSpamDetection.kt` | BLE spam detection (Apple proximity / Fast Pair floods) |
| `detection/config/DetectionConstants.kt` | Centralized threshold and timing constants for all 7 detection protocols |
| `detection/config/ThresholdMapping.kt` | Maps user threshold sliders to detector thresholds (defaults = built-in constants) |
| `detection/handler/BleSpamAttribution.kt` | BLE spam: which adverts count (excludes bonded / steady long-lived accessories), source attribution, median RSSI |
| `detection/handler/BleTrackerRows.kt` | When a tracker sighting gets a row (passer-by hold, rotation hand-over hold), held-at-low rule, "sat with the phone, then travelled" line, Apple class 0 frame wording |
| `detection/framework/TrackerDeviceKey.kt` | `Detection.deviceKey` of a tracker ("ble-tracker:<first address>", from the ledger link): one row per rotating device, "this is mine" by key while the link holds |
| `detection/handler/BleBeaconSightings.kt` | Proximity beacons: stored once they recur (2 min or a second sighting), one row per beacon identity and place; vehicle phone-key labels |
| `service/BleScannerAccess.kt` | Fetches the BLE scanner from the adapter at every scan start (a scanner cached while Bluetooth was off stays null) and says why none is available |
| `ai/correlation/CorrelationTiming.kt` | Presence-overlap time spans for cross-domain correlation; recency uses `lastSeenTimestamp`, not first-seen |
| `detection/handler/BleFlockSignatures.kt` | Flock Safety camera hardware by BLE: XUNTONG 0x09C8 manufacturer data, Flock accessory GATT service, Penguin battery names (sourced from the flock-you firmware-derived set) |
| `scanner/monitor/WifiMonitorAutoPolicy.kt` | When monitor-mode capture may take the WiFi chip: after 30 s without a WiFi connection, until the user turns WiFi on; not re-entered while WiFi stays on. Pure logic |
| `service/WifiMonitorAutoMode.kt` | Android half of the above: WiFi connectivity and switch watcher, `STOP wifi=on` exit, ongoing notification with "Use WiFi" |
| `scanner/monitor/FlockStationDetector.kt` | Flock cameras as WiFi stations in monitor-mode batches: registered, firmware-default and community address prefixes; reports a count, never an address |
| `detection/gnss/GnssConstellationMatcher.kt` | Expected vs observed GNSS constellations; not scored when too few satellites are tracked |
| `detection/profile/HackingToolProfiles.kt` | Device type profiles for hacking tools (split from `DeviceTypeProfile.kt`) |
| `detection/profile/DeviceTypeProfile.kt` | Device type profile model and registry for rule-based analysis and LLM context; profile groups are in `HackingToolProfiles.kt`, `InfrastructureAndConsumerProfiles.kt`, `NetworkAndCommercialProfiles.kt` |
| `detection/framework/TrackerDatabase.kt` | Static table of tracker signatures and company / service IDs (BLE and sub-GHz) with lookups (`isFindMyPayload`, `hasSmartTagService`, `isTrackerAdvertisement`); no history |
| `detection/framework/TrackerSignature.kt` | Shared data types of the framework: BLE / RF tracker signatures, iBeacon and Eddystone frames, address analysis, correlated threats |
| `detection/framework/BleAddressTracker.kt` | BLE address rotation tracking by advertisement payload, for the Flipper link and the tracker locate screen (the phone's own scan uses `TrackerFollowingLedger`) |
| `detection/framework/CrossDomainCorrelator.kt` | Correlates the Flipper link's detections (BLE, WiFi, RF, ultrasonic) in time and place; used by `FlipperDetectionAdapter` only. Stored detections are correlated by `ai/correlation/CrossDomainAnalyzer.kt` |
| `detection/framework/TrackerFollowingLedger.kt` | Per-device sighting history of consumer trackers; the one source of "N distinct locations"; `restore` replays the stored `tracker_sightings` at scan start |
| `detection/framework/TrackerHistoryWipeSignal.kt` | Package-local broadcast "tracker history wiped" so both processes (BLE ledger, Flipper adapter) clear their copies |
| `detection/framework/UnwantedTrackingDetector.kt` | Unwanted-tracking alert detection for the Flipper link: trackers advertising as separated from their owner |
| `detection/framework/BeaconParser.kt` | Parses raw BLE advertisements into beacon formats |

## Detection Patterns & Data Model

| File | Description |
|------|-------------|
| `data/model/DetectionPatterns.kt` | Core pattern database object: regex cache, lookups, `DeviceTypeInfo` dispatch; its data tables are in `DetectionPatternsIdentityTables.kt` (tracker specs, Raven UUIDs, MAC prefixes) and `DetectionPatternsVendorOuis.kt` |
| `data/model/SsidPatterns.kt` | WiFi SSID regex patterns: Flock Safety, police tech, forensics, smart home, traffic, pineapple |
| `data/model/OpticsSignatures.kt`, `RoadsideSignatures.kt` | Hotspot and Bluetooth names of thermal / night-vision optics and of road speed displays, quoted from the makers' manuals; appended after the older tables |
| `data/model/BleNamePatterns.kt` | BLE name regex patterns: body cameras, vehicle systems, trackers, Flipper, Hak5, SDR, RFID tools |
| `data/model/DeviceTypeInfoEntries.kt` | Per-device-type descriptions, capabilities, privacy concerns, recommendations (what the user reads) |
| `data/DetectionSettings.kt` | User-facing detection settings: per-protocol pattern enums, threshold configs, DataStore persistence |
| `data/QuietTrackerPolicy.kt` | "Quiet trackers" rule: which tracker rows and pattern cards are quieted (see `.claude/rules/detection-identity.md`) |
| `data/NukeSettings.kt` | Nuke trigger settings (USB, failed auth, dead man's switch, network isolation, SIM removal, rapid reboot, geofence, duress PIN) |
| `data/repository/Database.kt` | Room database with SQLCipher encryption, DAOs, migrations (schema version 19) |
| `data/repository/DetectionRepository.kt` | Access to the stored detections: upsert, queries, user marks, and the deletes the purge paths use (`deleteAllDetections`, `deleteOldDetections`) |
| `data/repository/DetectionUpsert.kt` | `UpsertResult` and `DetectionUpsertPolicy`: pure rules for merging a sighting into a stored row |
| `data/repository/AircraftSighting.kt` | Stored aircraft sightings (`aircraft_sightings`, schema 17): no position, not exported, deleted with the detection history |
| `data/repository/ProbeRunRepository.kt` | Stored active-probe runs and observations |
| `data/FeasibilityData.kt` | How well each protocol and pattern works in the current privilege mode |
| `data/RuleAndNotificationSettings.kt` | Notification settings, custom and heuristic rules, built-in rule categories: models and their stores |
| `data/EphemeralStoredDataPurge.kt` | Steps that delete observed data from disk; shared by the quick wipes, the screen-lock purge and the switch to ephemeral mode |
| `data/repository/DetectorReadings.kt` | Stored detector readings (`detector_readings`, schema 19): entity, DAO, `DetectorReadingsStore`, JSON codec, migration. One row per detection, no coordinates; written by the service (`service/DetectorReadingsHooks.kt`) and, for tyre sensors, by the UI process (`TpmsMonitor`) (nothing in ephemeral mode, at most once a minute for a re-sighting), read by the detail screen and the analysis worker; deleted with its detection. Readings written with another class layout (fingerprint) are ignored, not half-read |
| `data/repository/TrackerSighting.kt` | Stored BLE tracker sightings (`tracker_sightings`, schema 15): entity, DAO, `MIGRATION_14_15`, repository, writer. At most 24 h and 60,000 rows; replayed into `TrackerFollowingLedger` at scan start so following survives a process restart; written by `service/BleTrackerPersistence.kt` |
| `data/repository/WifiPlaceSighting.kt` | Stored WiFi place sightings (`wifi_place_sightings`, schema 16): one row per access point and place (the user's position), at most 30,000 rows and 30 days; read by `service/WifiPlaceMemory.kt` for following and van mobility |
| `data/repository/DroneFlight.kt` | Recorded drone flights (`drone_flights`, schema 12): entity, DAO and `DroneFlightRepository`; the service writes, the Drones map reads. Drone positions only, never the phone's; deleted with the detection history (`DetectionRepository.deleteAllDetections` / `deleteOldDetections`) |
| `data/repository/CellSighting.kt` | Stored cell sightings (`cell_sightings`, schema 13): entity, `CellSightingDao`, `CellSightingRepository` (500 rows per cell, 20,000 overall, trimmed on write; nothing in ephemeral mode) and `CellSightingWriter` (orders the service's writes against a clear). The user's position per serving cell, never a tower position; not exported; deleted with the detection history (`DetectionRepository.deleteAllDetections` / `deleteOldDetections`) and with the cellular history |
| `ui/screens/cellhistory/CellHistoryViewModel.kt`, `CellTowerDetailViewModel.kt` | Cell history for the timeline and tower detail, built from the cell events and seen towers the scanning service holds (`ScanningServiceConnection`; restored by the service from `cellular_events` / `seen_cell_towers`). The tower detail's Sightings tab also reads `cell_sightings` directly through `CellSightingRepository` (`sightingsOf` merges them with the tower's located events); not in ephemeral mode |

## AI & Analysis

| File | Description |
|------|-------------|
| `ai/DetectionAnalyzer.kt` | Analysis orchestrator: cache, rule-based, LLM fallback chain, enriched data integration (model list and download types in `DetectionAnalyzerModels.kt`) |
| `ai/PatternAnalyzer.kt` | Rule-based analysis of one detection: device info, risk factors, recommendations, structured data. Patterns across detections are in `ai/correlation/CrossDomainAnalyzer.kt` |
| `ai/AnalysisHelpers.kt` | Contextual insight gathering, threat summary generation, detection history analysis |
| `ai/PromptTemplates.kt` | Single-detection LLM prompts, data classes (ContextualInsights, FalsePositiveAnalysisResult, etc.) |
| `ai/CompactPromptTemplates.kt` | Shortened prompts for the local models |
| `ai/EnrichedPromptTemplates.kt` | Detector-specific prompts; not used by the live analysis, reached only through `PromptTemplates` / `PromptSelector` |
| `ai/BatchPromptTemplates.kt` | Multi-detection prompts: pattern recognition, batches |
| `ai/LlmOutputParser.kt` | Parses LLM replies for plain-language explanations and patterns |
| `ai/PromptSelector.kt` + `DetectionBatcher.kt` | Choice between full and compact prompts ("Explain this"); batching of detections, groundwork without a caller yet: do not remove it as dead code |
| `ai/DescriptionGenerator.kt` | Rule-based (non-LLM) enterprise-grade detection descriptions: WHAT, WHY, CONFIDENCE, ACTION, CONTEXT |
| `ai/PeriodSummary.kt` + `SurveillanceSummarizer.kt` | Summary of the last 24 hours, 7 or 30 days: every figure is counted from the stored rows (`PeriodSummaryBuilder`, pure); the optional overview by the local model gets counts and type names only, and is dropped when it holds a number that is not among them (`SummaryOverview`) |
| `ai/UserExplanation.kt` | "Explain this" text at three levels: the app's own text, and what of a model's reply is used (never its title, never instructions) |
| `ai/ThreatAdvice.kt` | The app's own "what to do" steps per kind of device (exhaustive over `DeviceType`) |
| `ai/GeminiNanoClient.kt` | Gemini Nano integration: ML Kit AICore, session management, response streaming |
| `ai/LlmEngineManager.kt` | Engine selection and fallback: AUTO mode, capability detection, engine lifecycle |
| `ai/MediaPipeLlmClient.kt` | Local-model client (engine `LlmEngine.MEDIAPIPE`): crash tracking, GPU fallback, timeouts. The runtime is chosen by file extension |
| `ai/LocalLlmRuntime.kt` | The two runtimes behind that client: MediaPipe (`.task`/`.bin`) and LiteRT-LM (`.litertlm`, via `LiteRtLmBridge`) |
| `ai/FalsePositiveAnalyzer.kt` | Multi-layer FP detection: safe areas, time-of-day, LLM-enhanced compact prompts |
| `ai/correlation/CrossDomainAnalyzer.kt` | Cross-protocol correlation: IMSI combo, following, coordinated surveillance, tracker network, broadband jamming (`BroadbandJammingRule.kt`) |

## Service & Scanning

| File | Description |
|------|-------------|
| `service/ScanningService.kt` | Foreground service lifecycle, IPC message handler, start/stop of scanning (`@Synchronized` members stay here) |
| `service/ScanningServiceScanLoop.kt` | Scan loop coroutine: BLE burst timing, per-cycle cleanup |
| `service/ScanningServiceFeatureHooks.kt` | Detector creation/teardown and per-feature lifecycle hooks |
| `service/ScanningServiceScanResults.kt` | BLE and WiFi scan-result processing, seen-device tracking, learned-signature checks |
| `service/ScanningServiceHealth.kt` | Watchdog, detector health, periodic jobs |
| `service/OemScanSupervisor.kt` | OEM build, main process: binding (no auto-create) that watches the `:scanning` process and requests a restart when it dies |
| `service/RestartAttemptBudget.kt` | Restart attempts of the service watchdog: 10 per 30-minute window counted from the first attempt, so it always refills |
| `service/ServiceRestartReceiver.kt` | Heartbeat and restart alarms (`:scanning`), with a job as fallback |
| `service/ServiceDataPurge.kt` | Clears what the `:scanning` process holds in memory on a purge and pushes the emptied state to the clients |
| `service/StoragePrivacyStartup.kt` | Reads the ephemeral / position settings before the first subsystem starts |
| `service/ScanningServicePlatform.kt` | Wake lock, foreground notification and service type, wipe handling, battery state |
| `service/ScanningServiceConnection.kt` | Client-side connection used by the UI process: binding, messaging, cross-process state sync |
| `service/WifiScanController.kt` | WiFi scan request pacing (throttle budget, idle pause, monitor-mode hold-back); pure logic |
| `service/ScanningServiceIpc.kt` | IPC protocol object: message and key constants shared by service and client |
| `service/ScanningServiceBroadcaster.kt` | IPC broadcast helpers: message serialization, client notification, dead client cleanup |
| `service/SubsystemManager.kt` | Subsystem start/stop for all 7 detection protocols (cellular, satellite, GNSS, RF, ultrasonic, etc.) |
| `service/DetectionProcessor.kt` | Detection result handling: database storage, privacy filtering, alerts, automation broadcasts |
| `service/ScanningServiceState.kt` | Shared state flows for cross-process communication (process-local, synced via IPC) |
| `service/ScanningServiceModels.kt` | Data classes: ScanConfig, SeenDevice, ScanStatus (extracted for testability). `SeenDevice` carries nullable raw fields for advanced Nearby: `txPowerLevel`, `isConnectable`, `addressType` (`bleAddressTypeOf`), `frequencyMhz`, `capabilities`, `channelWidth` (missing in old JSON = null) |
| `service/ServiceFlags.kt` | `ServiceFlags` (mic foreground refused, database available, high-activity devices, `shannonDiagStatus`, `wifiMonitorStatus`, `espSnifferStatus`) + `ServiceFlagsCodec`; sent service -> UI as `ScanningServiceIpc.MSG_SERVICE_FLAGS` (138), read by Home via `ScanningServiceConnection.serviceFlags` |
| `service/LocationFanout.kt` | Hands each location fix from `onLocationUpdated()` to the running monitors; a monitor registers on start (last fix replayed) and unregisters on stop. Replay after any `clearHistory()` that drops a monitor's location |
| `service/SensorIpcPushes.kt` | One `IpcPushCoalescer` per sensor message: the five collectors of one cell-info poll give one send now and one at the end of the window, not five |
| `service/CoarseFixPolicy.kt` | Which fixes `LocationUpdatesController` passes on: a cell-tower fix (accuracy over 100 m) whose error circle contains the precise fix already held is dropped. `DistinctPlaces` (trackers) and `RogueWifiMonitor` (following sightings) apply the same limit to a coarse fix that does get through |
| `service/CellularMonitor.kt` | Cell tower monitoring core, constants, `AnomalyType`; analysis, wording, persistence, snapshots, polling and per-SIM watchers are in `CellularMonitor*.kt` |
| `service/CellularScoring.kt` | Pure cellular scoring: generation, 2G downgrade, comparable signal delta (same signal family), PLMN change, LAC/TAC anomaly, IMSI score, corroboration floor (3+ independent weak indicators on one cell: MEDIUM, 4+: HIGH) |
| `service/CellularMonitorAnalysis.kt` | Compares two serving-cell snapshots, collects the indicators and reports the anomaly |
| `service/CellularMonitorSnapshots.kt` | `CellInfo` -> `CellSnapshot`, cell status and the seen-tower list |
| `service/CellularEvidence.kt` | Pure per-serving-cell facts (`CellFact`: new cell here, proximity, place mismatch, foreign area code, no neighbours, ...) kept 30 min, each counted once |
| `service/CellularMonitorEvidence.kt` | Glue: evidence key per serving cell, pattern-toggle check for each contributing indicator |
| `service/CellularMonitorPolling.kt` | `requestCellInfoUpdate` poll per watched SIM (Android 10+, default every 3 s, the user's cellular scan interval) |
| `service/CellularMonitorSubscriptions.kt` | One `SimTrack` per active subscription (own history, generation chain, rules, rate limits); trust table, towers and timeline shared |
| `service/CellularNeighbourhoodWatch.kt` | Pure place rules on a ~200 m grid (serving cell never seen there, PCI+ARFCN reused by another cell ID, only 2G where 4G/5G was listed), `TimingAdvanceHistory`, `NeighbourhoodScoring`; glue in `CellularMonitorNeighbourhood.kt` |
| `service/CellularTwoGGuidance.kt` | Advice about the system "Allow 2G" switch, attached to 2G-downgrade reports |
| `service/CellularMonitorCellInfo.kt` | `ServingRadio` (PCI/PSC, ARFCN + kind, bands, bandwidth, RSRP/RSRQ/SINR, TA, SIM slot), event context (`withServingCellContext`), generation / LAC-TAC transition events, per-cell sighting history (`CellSighting`, `recordSightingIfDue`, `persistCellSighting` writes through `CellularMonitor.sightingWriter`; nothing written in ephemeral mode) |
| `service/CellSightingPolicy.kt` | When a sighting is recorded: new cell, same cell after 15 min, or moved 200 m; pure, unit tested |
| `service/IpcPayloadLimits.kt` | Caps of the IPC JSON lists (item count, payload size) used by the broadcaster |
| `service/CellularNeighbourWatch.kt` | Pure rules: neighbour-list collapse and LTE timing advance near zero, plus `RadioWatchScoring` (weak signals, capped at MEDIUM alone) |
| `service/CellularMonitorRadioWatch.kt` | CellInfo inputs (neighbour count, timing advance, info age), service-state reset and glue between `CellularMonitor` and the rules |
| `service/RogueWifiHiddenCamera.kt` | Rating of hidden-camera WiFi matches: maker-only, generic setup-mode, consumer-brand, typed (no digit) and two-band names LOW, other camera names MEDIUM, never HIGH |
| `service/WifiDeviceReports.kt` | Cooldown per device (bands and mesh nodes are one), passed only by a higher rating |
| `service/telephony/ListenerSignatureCheck.kt` | Reflection check that `OemSecurityCallback` implements the platform's hidden listener interfaces; a mismatch is logged and shown in the status |
| `service/telephony/OemTelephonyMonitor.kt` | Cellular features that need system/OEM privileges: modem security events (null/weak cipher, identifier disclosure), registration reject causes, cell barring, network scan, 2G lockout, emergency-alert check |
| `service/telephony/ModemSecurityEvents.kt` | Interprets the platform's cipher and identifier-disclosure events (read by reflection) |
| `service/UltrasonicDetector.kt` | Ultrasonic detector core: AudioRecord loop, state, `applyThresholds`, anomaly -> `Detection` (beacon logic, wording and per-scan processing in `UltrasonicDetector*.kt`) |
| `service/UltrasonicDetectorAnalysis.kt` | Pure carrier tracking, classification, scoring and report decisions (`UltrasonicBeaconLogic`) |
| `service/UltrasonicCapture.kt` | Audio source (UNPROCESSED when supported, then VOICE_RECOGNITION, MIC) and rate (48 kHz, 44.1 kHz fallback); capture health OK / CLIPPING / SILENT / FAILED |
| `service/UltrasonicFrameAnalysis.kt` | Frame-by-frame tracking within one scan: tones, bursts and gaps, modulation (alternating tones, swept, multi-tone, wideband) |
| `service/UltrasonicFingerprint.kt` | Shape of a coded signal (tone set, symbol duration, repeating sequence) used as the emitter identity; not a decoder |
| `service/UltrasonicJammerLogic.kt` | Microphone-jammer signature (rise above 22 kHz against 18-21 kHz; 48 kHz capture only) |
| `service/UltrasonicMicResponse.kt` | Learnt per-bucket noise floor of this device's microphone |
| `service/UltrasonicSpectrum.kt` | Hann-windowed spectrum of the ultrasonic band: dBFS peaks per 100 Hz bucket, median noise floor |
| `service/ServiceSettingsCollectors.kt` | Settings collectors of the scanning service; applies detection settings and threshold sliders to detectors |
| `service/nuke/NukeTriggerMonitor.kt` | Runtime relay of connectivity / USB-state events (not delivered to manifest receivers) to the nuke trigger receivers |
| `service/RogueWifiMonitor.kt` | Rogue AP detection core, anomaly types, `applyThresholds`; evil twin and per-network/following analysis are in `RogueWifiEvilTwinDetection.kt`, `RogueWifiNetworkAnalysis.kt` |
| `service/RogueWifiAnomalyPipeline.kt` | Every WiFi anomaly: pattern gate, broadcast, insert / escalate / re-sight the stored row, correlation, alert (HIGH and above) |
| `service/WifiFollowingScorer.kt` | Pure following-network score and report decision, incl. the car-hotspot rule |
| `service/RogueWifiVehicleRules.kt` | `VehicleWifiRules`: strong and weak signs of a fleet, emergency or surveillance vehicle's WiFi; shared with `WifiDetectionHandler` |
| `service/RogueWifiDisconnects.kt` | `WifiDisconnectRules` (repeated drops of the phone's own link) and `WifiReconnectRules` (rejoin of the same name on other hardware or weaker security); never called deauth without frames |
| `service/WifiInformationElements.kt` | Information-element parsing (HT, VHT, HE, vendor, WPS; Android 11+): camera self-description, hardware comparison for evil twin and reconnect |
| `service/WifiPlaceMemory.kt` | Places per BSSID for following and van mobility; persisted through `WifiPlacePersistence.kt` |
| `service/RfSignalAnalyzer.kt` | RF inferences from WiFi scan results (it measures no spectrum): jammer (networks vanish, `RfJammerEvidence.kt`), drone and camera-maker SSIDs/OUIs, interference, hidden networks; mapping in `RfAnomalyDetections.kt` |
| `service/RfHiddenNetworkAnalysis.kt` | Hidden-network analysis of `RfSignalAnalyzer`: confidence, wording, factors |
| `service/FlipperIngest.kt` | Scanning-service side of Flipper detections (`MSG_INGEST_FLIPPER_DETECTION`): service location, settings gate, `handleDetection`, sub-GHz identity recurrence, RF broadcast. The link runs in the main process (`FlipperLinkService`, bound by `FlipperLinkBinding.kt` while scanning) |
| `service/FlipperIngestExchange.kt` | Idempotent ingest: request id + deadline, "accepted" ack, at-most-once ledger in the service |
| `service/RfAnomalyRows.kt` | One row per WiFi-inferred jamming episode; the confirmation raises the suspected row |
| `service/SubGhzIdentityRecurrence.kt` | Decoded sub-GHz device identities in memory: FOLLOWING (3+ places, capped at MEDIUM) and AMBIENT (one place, lowered to INFO) |
| `service/BleTrackerPersistence.kt` | Writes and restores `tracker_sightings`; nothing in ephemeral mode or replay; pruned to the retention period when it is under 24 h; cleared with history, on `TrackerHistoryWipeSignal` and when Consumer trackers is switched off |
| `service/BleExtendedScan.kt` | Non-legacy BLE scan (`setLegacy(false)`, all PHYs) when the adapter supports extended advertising or coded PHY |
| `service/SatelliteForcedEvidence.kt` | Inputs of the forced-to-satellite correlation from the detection store and cellular trust records |
| `service/DetectionSettingsGate.kt` | Pattern toggle per `DeviceType` / method / anomaly type for every protocol |
| `service/WifiMonitorSubsystem.kt` | WiFi monitor-mode capture in the scanning service (OEM images with the sniffer daemon) |
| `service/EspSnifferSubsystem.kt` | ESP32 USB sniffer boards in the scanning service |
| `scanner/esp/flash/` | Writes the bundled sniffer firmware to a board over USB: `EspRomProtocol.kt` / `EspRomLoader.kt` (the ROM bootloader protocol esptool speaks, no stub), `EspRomFlasher.kt` (erase, write, MD5 verify), `EspFirmwareBundle.kt` (`assets/esp_firmware/manifest.json`, built by `scripts/build-esp-firmware-bundle.sh`, never committed or downloaded), `EspResetSequence.kt`, `EspFirmwareFlasher.kt` (UI-process singleton; pauses the scanning service via `EspSnifferSettingsRepository.setFlashPause`). Protocol numbers come from esptool 5.4.0 and are cited; requests are tested against recorded esptool traffic (`tools/esp_flash_vectors/`) |

## Monitoring

| File | Description |
|------|-------------|
| `monitoring/SatelliteMonitor.kt` | NTN/satellite monitoring core: platform reads, the one evaluation loop over all SIMs, SatelliteManager listener, publishing; evaluation in `SatelliteTracker.kt`, per-SIM snapshots in `SatelliteMonitorConnection.kt` |
| `monitoring/SatelliteTracker.kt` | Pure per-subscription evaluation: connection state, terrestrial baselines, history, connection anomalies, forced-to-satellite re-checks; device-level signals go with the primary SIM |
| `monitoring/SatelliteDetermination.kt` | Pure: terrestrial baseline, connection state machine (UNCHANGED / CONNECTED / UPDATED / DISCONNECTED with evidence), `SatelliteAnomalyRules` |
| `monitoring/SatelliteTransportWatcher.kt` | Passive `TRANSPORT_SATELLITE` network callback (API 35+, `ACCESS_NETWORK_STATE` only) |
| `monitoring/SatelliteManagerBridge.kt` | Registers `SatelliteManager` listeners by reflection (not in the API 34 stubs) |
| `monitoring/SatelliteExpectation.kt`, `ForcedSatelliteCorrelation.kt` | Pure: "the user has satellite service" and whether this link is it; forced-to-satellite correlation |
| `monitoring/GnssSatelliteMonitor.kt` | GNSS monitoring core, constants, `applyThresholds`, anomaly -> `Detection`; analysis, attack patterns, conversion, raw measurements and cross-checks are in `GnssSatelliteMonitor*.kt`, the pure checks in `detection/gnss/` |
| `monitoring/GnssSatelliteMonitorCrossChecks.kt` | Feeds the network-position, raw-measurement, dual-band and barometer checks |
| `monitoring/GnssSatelliteMonitorAnalysis.kt` | Per-frame analysis (`processSatelliteFrame`, `processFix`): interference episodes, spoofing evaluation, anomaly reports |
| `service/GnssEpisodeRowPolicy.kt` | One stored row per GNSS interference episode; a stronger report raises it, never lowers |
| `monitoring/GnssAuxSources.kt`, `GnssMotionSensor.kt` | Passive network fixes (`PASSIVE_PROVIDER`, network-provider fixes only) and barometer; accelerometer for stillness |
| `monitoring/ScannerThreadingMonitor.kt` | Heap, native heap, threads and IPC clients of the scanning process, sampled for Service health; no per-scanner figures (nothing measured them) |

## Other

| File | Description |
|------|-------------|
| `MainActivity.kt` | App entry point: onboarding gate (open until `OnboardingScreen.onFinished`; skipped by privileged builds with pre-granted permissions), battery step, `AppNavHost`, lock screen dialog above it, `ProvideAdvancedMode`; the root sets `testTagsAsResourceId` so `UiTestTags` reach UiAutomator |
| `auto/AutoMainScreen.kt` | Android Auto main screen: status indicators instead of detection lists |
| `scanner/flipper/FlipperScannerManager.kt` | Flipper Zero link: BLE/USB connection, heartbeat, and which results are kept (`flipperScanResultsAccepted`, `flipperWipsEventAccepted`). The Flipper runs its own scanners; the phone's switches and pause only decide what is kept |
| `scanner/flipper/FlipperBluetoothClient.kt` | Flipper BLE GATT client: service discovery, characteristic read/write |
| `scanner/flipper/FlipperUsbClient.kt` | The same link over USB CDC serial |
| `scanner/flipper/FlipperClient.kt` | One client over the Bluetooth and USB transports |
| `scanner/flipper/FlipperModels.kt` | Data models of the Flock Bridge messages |
| `scanner/flipper/FlipperAlertManager.kt` | Notifications, sound and vibration for Flipper detections stored by the main process itself (when the scanning service did not take them) |
| `scanner/flipper/FlipperProtocol.kt` | Flock Bridge binary protocol (version, type, length, payload; little-endian): command framing and response parsing |
| `scanner/flipper/FlipperDetectionAdapter.kt` | Converts Flipper Zero scan results to `Detection` objects |
| `scanner/flipper/FlipperDetectionIngest.kt` | Main-process sink (`FlipperDetectionSink`, bound in `di/FlipperModule.kt`): sends each detection to the scanning service; stores and alerts locally only when the service is not scanning or does not answer in 5 s |
| `scanner/flipper/FlipperSubGhzClassifier.kt` | Sub-GHz record -> kind, method, level (held carrier per `SubGhzHeldCarrier.kt`, rolling code from firmware flag / identity / table, identity row key) |
| `scanner/flipper/SubGhzFloorJamming.kt` | Noise-floor jamming from the status floor tail: 3+ frequencies raised 10 dB over their median with no decodes; MEDIUM after 20 s, HIGH after 60 s; start-up LOW; one row per episode; `SubGhzHopTiming` (firmware hop constants) |
| `scanner/flipper/SubGhzSteadyCarrier.kt` | Possible hidden transmitter from the same floor readings: one or two hop frequencies 20 dB above the others for 5 minutes, nothing decoded; LOW, MEDIUM when the floor is -60 dBm or more; one row per run (`subghz_steady_<Hz>_<start>`) |
| `scanner/flipper/SubGhzHeldCarrier.kt` | Held-carrier episodes (10 min gap) and ladder: MEDIUM, HIGH on 3+ frequencies or 3+ reports over 60 s; row `subghz_jam_ep_<start>` |
| `scanner/flipper/FlipperStoreQueue.kt` | Ordered store queue off the Flipper message reader; bounded (1,000), suspends instead of dropping |
| `scanner/flipper/SubGhzIdentityFields.kt` | `identity:` / `identity_flags:` in `rawData` |
| `security/AppLockManager.kt` | App lock: PIN, biometrics, duress PIN detection |
| `security/NukeManager.kt` | Executes the emergency wipe (database, settings, cache, optional multi-pass overwrite) |
| `shannon/ShannonDiagMonitor.kt` | Reads Samsung Shannon modem diagnostics from `/dev/umts_dm0` (OEM flavor only) |
| `shannon/sdm/LteRrcParser.kt` | LTE RRC records from the modem: routes by channel, reads release-with-redirect and the RRC security mode command bit by bit, counts records by channel for layout diagnostics |
| `shannon/sdm/LteRrcSysInfo.kt` | LTE system information (2G/3G reselection priority vs the cell's own, SIB1 without SIB3), handover security algorithms, handover to 2G |
| `shannon/sdm/NrRrcParser.kt` | 5G RRC SecurityModeCommand reader, fed from SDM common item 0x08. The record layout (documented in the file) was worked out on an Exynos 5400; `RecordSampler.kt` keeps sampling the records |
| `shannon/sdm/UperDecoder.kt` | Schema-driven ASN.1 unaligned PER decoder. Schema `app/src/main/resources/com/flockyou/shannon/sdm/lte_rrc_schema.json` and the test vectors are generated by `tools/rrc_schema/gen_rrc_schema.py` (pycrate); do not edit them by hand |
| `shannon/ShannonAnomalyRules.kt` | Which NAS and RRC events from the modem are anomalies, and their severity / confidence (pure, unit tested) |
| `shannon/ShannonHistory.kt` | Rule state, anomalies and signalling log behind one lock; `clear()` is what the purge paths use |
| `shannon/ShannonModemLogDaemon.kt` | Stops the vendor's `dmd` (`persist.chaos.dmd`) while the monitor runs, remembers and restores the earlier value |
| `shannon/ShannonStatusReport.kt` | Shannon monitor state as sent to the UI over IPC (`KEY_SHANNON_STATUS`) and shown on the Service Health screen |
| `shannon/ShannonSwitchPolicy.kt` | Pure decision whether the Shannon monitor runs (build flag x capability x user switch `DetectionSettings.enableShannonDiagnostics` x cellular switch) and whether the settings switch is shown |
| `service/ShannonServiceSwitch.kt` | `:scanning` side of the user's modem diagnostics switch: `applyShannonUserSwitch` (called by the detection settings collector), subsystem status per decision |
| `shannon/ShannonModemIdentity.kt` | Modem name from the baseband version prefix (`g5300` / `g5400`), device code name as fallback; never from `ro.hardware.chipname` |
| `shannon/sdm/NasMessageParser.kt` | Parses layer-3 signalling carried in SDM frames into IMSI-catcher-relevant events |
| `testmode/TestModeOrchestrator.kt` | Runs test scenarios in the UI process (see [test-mode.md](test-mode.md)) |
| `testmode/TestScenario.kt`, `TestScenarioProvider.kt` | The scenarios and their mock data |
| `testmode/scanner/CellularTestFeed.kt`, `GnssTestFeed.kt` | Feed scenario cells and skies through a separate production `CellularMonitor` (replay session, no DB) + `CellularDetectionHandler`, and through `GnssSatelliteMonitor.processSatelliteFrame` |
| `security/LegacyAudioKeySweep.kt` | Deletes the Keystore keys (`secure_audio_buffer_*`) of the removed per-frame audio encryption; audio frames are now only zeroed |
| `worker/BackgroundAnalysisWorker.kt` | Periodic background analysis: a pass every 45 minutes and one for unanalyzed detections every 15; batch FP scoring, enrichment prioritization |
| `data/AiSettings.kt` | AI settings DataStore: engine selection, model paths, analysis preferences |
| `scanner/probes/passive/PassiveProbeEngine.kt` | Passive (listen-only) probes: start/stop over the Flipper, confirmation by PassiveStatus, per-probe analyzers, hit ring (in memory, UI process) |
| `scanner/probes/ProbeConfig.kt`, `ActiveProbeSettings.kt` | `ProbeCatalog` of all probes; consent, switches and limits (active probes off by default) |
| `scanner/probes/execution/FlipperProbeExecutor.kt` | Sends one active probe to the Flipper and follows its result; never retransmits by itself |
| `scanner/probes/passive/SubGhzPassiveProbes.kt`, `OtherPassiveProbes.kt` | One `PassiveProbeSpec` per passive catalog probe: backend, hardware limitation text, analyzer (analyzers in `passive/analyzers/`) |
| `scanner/flipper/FlipperPassiveModels.kt` | Passive listener wire messages 0x45-0x48: models and parsers |
| `ui/screens/ActiveProbeAvailability.kt` | Probe row model: `probeAvailability` (may it transmit; also the ViewModel's guard) and `probeRowAvailability` / `probeRowEnabled` (passive rows stay clickable and open `PassiveProbeSheet.kt`) |
| `flipper_app/flock_bridge/handlers/passive/`, `handlers/hw_arbiter.{c,h}` (repo root) | Flock Bridge passive listeners (configs 0x20-0x22, 0x26, 0x27, one PassiveStatus each); the arbiter keeps a transmitting probe and the listener on the same hardware (PC0, nRF24, IR, Sub-GHz) apart. Lock order in `hw_arbiter.h` |
| `flipper_app/flock_bridge/scanners/subghz/subghz_profiles.c`, `scanners/subghz/protocols/` (repo root) | Sub-GHz listener profiles (frequency lists, presets, decode or activity) and own decoders (POCSAG, ERT SCM, Acurite, LaCrosse, Honeywell 5800, TPMS); host tests in `tests/unit/` |
| `data/MultiProcessDataStore.kt` | `multiProcessPreferencesDataStore(name)` delegate; required for every preferences store |
| `data/repository/DatabaseKeyMigration.kt` | SQLCipher key migration/verification; quarantines an unreadable DB as `*.unreadable-<ts>` |
| `ai/AnalysisResponseFormatter.kt` | Turns a local model's JSON reply (code fence, heading, cut-off end tolerated) into card text; the app's own false-alarm estimate sets the tone |
| `ai/PromptSanitizer.kt` | Strips prompt-injection markers from detection text before it reaches the LLM |
| `ai/GemmaPromptFraming.kt` | Prompt cleaning that keeps the template's own Gemma turn markers and strips control tokens from the body only; `sanitizeUnframed` gives the body alone for LiteRT-LM, which applies the chat template itself |
| `ai/FpVerdictParser.kt` | Reads `FALSE_POSITIVE: YES/NO` from an LLM reply; an echoed "YES or NO" format line is not a verdict |
| `service/ServiceRunFlags.kt` | Service-enabled / start-at-boot flags in a multi-process DataStore (both processes write them); one-time migration from `flockyou_prefs`. `BootReceiver`'s companion delegates here |
| `monitoring/SatelliteNameMatcher.kt` | Token-based satellite-operator name matching (avoids "INDOSAT"/"COMCAST" substring false matches) |
| `detection/handler/WifiNameOnlyRules.kt`, `BleNameOnlyRules.kt` | Names that are also ordinary words: MEDIUM unless the maker's address or another identifier agrees; keyed by the exact pattern text of the name tables |
| `detection/handler/AccessTerminalRules.kt` | "AP_<serial>" on a Hikvision address: door terminal in setup mode, possible face recognition (MEDIUM) |
| `detection/handler/BleTrackerSharedRide.kt` | Holds Apple devices and near-owner tags at MEDIUM while one shared ride explains the sightings |
| `ai/correlation/CorrelationMembers.kt` | Which rows count in a correlation, and at which level (own devices, outdated HIGH ratings) |
| `service/CellularDowngradeReports.kt` | One row and one alert a day for repeated changes to the same 2G cell |
| `service/WifiStationRules.kt` | Vendor-prefix-only monitor-mode stations are LOW |
| `adsb/detect/LeAircraftRegistry.kt` | Built-in list of US aircraft with the reason for each entry (`LeBasis`): agency name, community list, an agency's address, or other government (map only, never a detection). From the FAA registry (`assets/le_aircraft.csv`, `scripts/le_aircraft.py` / `./gradlew updateLeAircraftDatabase`) and `scripts/le_aircraft_community.py` |
| `adsb/detect/AircraftSpeedEnforcementAnalyzer.kt` | ADS-B speed-enforcement pattern: low, slow passes back and forth along a line near the phone |
| `security/DuressUnlockPolicy.kt` | Duress PIN never unlocks: the app stays covered by a neutral surface until the wipe replaces the process (`AppLockManager.duressHold`); `PinMatcher` makes duress, real and wrong PIN cost the same PBKDF2 work |
| `worker/DeadManSwitchClock.kt` | Dead man's switch time rule: monotonic time within a boot, wall clock only across reboots and only after a confirming later check |
| `data/QuickWipe.kt` | Step list of the in-app "Wipe all data now"; documents what is cleared and what is deliberately kept |
| `util/ContextActivity.kt` | `Context.findFragmentActivity()`: unwraps the `ContextWrapper` chain (needed inside a Compose `Dialog`, e.g. the lock screen's biometric prompt) |
| `testmode/SignalVariation.kt` | Bounded, injectable-Random jitter for mock scanner signal values; driven by `TestModeConfig.simulateSignalVariation` via `TestModeOrchestrator.applyScannerSettings`. Scenario data holds exact base values; off = exact replay. Scenario positions come from the system's cached fix (`testmode/LastKnownFix.kt`, never requested, only while positions may be stored) |

## Features added after the core detectors

One row per feature.

| Feature | Where | What |
|---------|-------|------|
| Vendor signatures | `data/model/VendorBleSignatures.kt`, `DetectionPatternsVendorOuis.kt`, `DeviceTypeInfoVendorEntries.kt`, `detection/handler/BleVendorSignatureChecks.kt` | Bluetooth SIG company-ID / member-UUID signatures (camera glasses, Sidewalk endpoint frame, Verkada/Hikvision/Axis, Motorola Solutions) and IEEE OUIs for camera and ALPR makers; BLE check runs as priority 5b |
| Drone Remote ID | `detection/remoteid/` (parser, tracker, snapshot, factory), `service/RemoteIdScanHooks.kt`, `scanner/remoteid/RemoteIdNanScanner.kt`, `ui/components/RemoteId*.kt` | ASTM F3411 over BLE 4/5 (UUID 0xFFFA), WiFi beacon IE (API 30+), opt-in WiFi Aware; one row per drone; drone and operator position in `rawData` |
| Aircraft receiver (ADS-B) | `adsb/` (`decode/`, `demod/`, `track/`; `live/` snapshot, wording and IPC bounds; `source/` RTL-SDR USB driver and demo source; `detect/` surveillance-aircraft rules; `history/`, `airframe/`), `app/src/main/cpp/`, `service/AdsbSubsystem.kt`, `data/AdsbSettings.kt`, `data/repository/AircraftSighting.kt`, `ui/components/AdsbLiveMapLayer.kt`, `ui/screens/MapAdsbLayer.kt` + `MapAdsbSheet.kt`, `ui/screens/settings/Adsb*.kt` | Live aircraft on the map from an RTL-SDR stick (`RtlSdrUsbSource`, native driver) or the developer demo traffic: tracker snapshot once a second over IPC (`MSG_ADSB_DATA`). Aircraft on a watch list, circling, law-enforcement registered or flying a speed-enforcement pattern become `SURVEILLANCE_AIRCRAFT` detections (`RfPattern.AIRCRAFT_*`). The pages show when the native driver loads (`AdsbSources.USB_DRIVER_AVAILABLE`) or demo traffic is on. What has and has not been run on hardware: `docs/ADSB_RECEIVER.md` |
| UWB awareness | `detection/uwb/UwbCapability.kt` | Phone UWB hardware check and which tracker models carry UWB; the app never ranges |
| Tracker locate | `locate/`, `ui/screens/TrackerLocateScreen.kt` | UI-process low-latency scan, RSSI gauge, address-rotation follower, non-owner play-sound (DULT, AirTag) |
| Device Integrity | `integrity/`, `ui/screens/DeviceIntegrityScreen.kt` | Monitoring-app (stalkerware) audit (`StalkerwareAuditor`, `StalkerwareScorer`), mic/camera in-use monitor, USB findings, 2G exposure; findings are not detections |
| Bug Sweep | `sweep/`, `ui/screens/BugSweep*.kt` | Magnetometer sweep and Camera2 IR-LED spotter; manual findings stored with `DetectionSource.MANUAL_SWEEP` |
| Joined-network monitor | `service/JoinedNetwork*.kt` | Passive network-layer MITM indicators on the connected WiFi; reports through `RogueWifiMonitor.reportAnomaly`. Joined access points are stored as an HMAC of the address under a per-install key (`JoinedNetworkStore`, `.key` file deleted with the store) |
| TPMS vehicle tail | `detection/tpms/`, `data/TpmsOwnVehicle.kt`, `ui/screens/TpmsSensorsCard.kt`, Flipper message `0x41` | Following by repeated tyre-sensor ID; needs Flipper firmware with TPMS decoders; governed by `RfPattern.TPMS_FOLLOWING` alone, not the RF master switch |
| Known cameras | `data/cameras/`, `detection/cameras/KnownCameraProximity.kt`, `service/KnownCameraHooks.kt`, `ui/screens/MapKnownCameraLayer.kt`, `KnownCamerasSettingsScreen.kt` | User-imported camera dataset (GeoJSON / Overpass / CSV), map layer, proximity advisory, corroboration of live ALPR detections |
| Exports | `export/` (escaping, redaction, GPX, GeoJSON, WiGLE CSV), `export/sweep/`, `export/evidence/`, `ui/screens/RouteSweep*.kt`, `EvidenceBundle*.kt` | Route sweep report, WigleWifi-1.6 CSV, passphrase-encrypted `.fyeb` evidence bundle (`docs/EVIDENCE_BUNDLE_FORMAT.md`, `scripts/open_evidence_bundle.py`) |
| Self-update | `update/` (`AppUpdater`, `GitHubReleases`, `AppUpdateFeed`, `AppUpdateWorker`, `ApkIdentity`), `docs/SELF_UPDATE.md` | Checks for, downloads and installs a newer release; sideload (GitHub releases) and OEM (own feed) only, automatic checks off by default |
| Place baselines | `baseline/`, `data/PlaceBaselineRepository.kt`, `service/PlaceBaseline*.kt`, `ui/screens/Places*.kt` | Learns what is normal at a place; changes notifications only |
| Signature packs | `data/sigpack/`, `service/SignaturePackMatcher.kt`, `ui/screens/SignaturePacks*.kt` | Signed, user-imported pattern packs (`docs/SIGNATURE_PACKS.md`, `scripts/sigpack.py`) |
| Scan capture & replay | `capture/`, `service/ServiceCaptureHooks.kt`, `ui/screens/ScanCaptureSection.kt` | See [test-mode.md](test-mode.md) |
| Glanceable surfaces | `surface/`, `service/DetectionAlertNotifications.kt`, `data/SurfaceSettings.kt`, `ui/screens/SurfaceSettingsScreen.kt` | Home-screen widget, Quick Settings tiles, watch-bridged alerts; they run in `:scanning`, except `ScanControlActivity` |
| WiFi monitor mode | `scanner/monitor/` (pcap, radiotap and 802.11 header parsers, aggregator, deauth flood detector, raw-frame detectors, daemon protocol, scanner), `service/WifiMonitorSubsystem.kt`, `service/WifiRawFrameDetections.kt`, shell switch `app/src/oem/java/com/flockyou/monitor/WifiMonitorShellReceiver.kt`, `docs/WIFI_MONITOR_DAEMON.md` | Raw 802.11 frame capture from an OS-side sniffer daemon over a local socket (OEM images that ship it). Receive-only. Access points enter the normal WiFi path through `processWifiResults`; adds real deauth-flood detection and OUI checks of client stations |
| ESP32 USB sniffer | `scanner/esp/` (framing, protocol records, BLE advertising data, board session, USB transport, role assignment, RF energy detector, source arbitration, manager), `service/EspSnifferSubsystem.kt`, `data/EspSnifferSettings.kt`, `ui/screens/settings/EspSnifferSettingsScreen.kt` (settings page), `ui/components/sensor/SensorHardwareCard.kt` + `ui/screens/ServiceHealthHardware.kt` + `NearbyZigbeeSection.kt` (status, via `ServiceFlags.espSnifferStatus` -> `MainViewModel.hardwareState`), firmware in `esp32_sniffer/`, contract in `docs/ESP32_SNIFFER_PROTOCOL.md` | Raw WiFi frames, BLE advertisements, 802.15.4 frames and RF levels from an ESP32 board on USB; all flavours, receive-only, no Flipper. WiFi frames reuse the monitor-mode aggregator and detectors (`RawFrameSource`) |
| WiFi presence check ("active confirm") | `scanner/probes/ActiveConfirmGate.kt`, `ActiveConfirmControl.kt`, `scanner/monitor/PublicActionFrames.kt`, `MonitorActionClient.kt`, `service/ActiveConfirmController.kt`, `ActiveConfirmEngine.kt`, `ui/components/ActiveConfirm.kt`, `ui/screens/ActiveConfirmViewModel.kt` | The one WiFi transmission: one unicast public action frame to a WiFi detection the user picked, answer "acknowledged" or not, through the monitor daemon's `ACTION` command. Sent by the scanning service only, behind the active-probe authorization gate |
| Shannon modem diagnostics | `shannon/` (capability detector, modem identity, diag monitor, reconnect policy, status report), `shannon/sdm/` (SDM frame parser, commands, NAS parser), `oem/SHANNON_INTEGRATION.md`, `oem/sepolicy/`, `docs/shannon-modem-diagnostic-implementation.md` | NAS, LTE RRC and 5G RRC signalling from Samsung Shannon modems (`/dev/umts_dm0`) for IMSI-catcher evidence. OEM flavor only (`FEATURE_SHANNON_DIAG_ENABLED` is false in sideload and system); needs an image that grants access to the node. Broadcasts `com.flockyou.SHANNON_SDM_ANOMALY` |
| Quiet trackers | `data/QuietTrackerPolicy.kt`, `service/QuietTrackerGate.kt`, `DetectionSettings.quietAirTags` / `quietTiles` / `quietSmartTags` / `quietOtherTrackers` | Per-brand switches, off by default, that hold back the alert and hide the History row (and tracker-only pattern cards) of ordinary AirTags (and other Find My devices), Tiles, SmartTags and generic BLE trackers; rules in `.claude/rules/detection-identity.md` |
| Design system | `design-system/` (not in the APK), `scripts/design_tokens.py`, `ui/theme/FlockTokens.kt`, generated `ui/theme/DesignTokens.kt`, `ui/components/SeverityComponents.kt`, `FeedbackStates.kt`, `SettingsRows.kt`, `ConfirmDialog.kt` and the components listed under UI Components | Tokens, shared components, preview cards for `/design-sync` (incl. `pattern-sensor`, `component-sensor-anomaly-card`, `pattern-cell-timeline`); fonts are the bundled IBM Plex stacks; `design-system/ADOPTION.md` is the checklist for a new screen; `ComponentContrastTest` checks each component's colour pairs |
