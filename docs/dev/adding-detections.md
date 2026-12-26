# Adding a New Detection

How sensitive a detection should be and what level its evidence supports: `.claude/rules/detections.md`.

## Required Changes (in order)

1. **`data/model/Detection.kt`** - Add `DeviceType` enum value (SCREAMING_SNAKE_CASE, descriptive displayName, emoji). Add `DetectionMethod` enum value if a new detection method is needed.

2. **`detection/ImpactFactors.kt`** - Add the impact factor to the `factors` map. It is the single source used by `ThreatScoring` and `Detection`; `ImpactFactorsTest` fails when a `DeviceType` has no entry.

3. **Detection patterns** - Add pattern(s) to the appropriate split file:
   - SSID regex → `data/model/SsidPatterns.kt`
   - BLE name regex → `data/model/BleNamePatterns.kt`
   - MAC OUI prefix → `data/model/DetectionPatternsIdentityTables.kt` or `DetectionPatternsVendorOuis.kt` (`MacPrefix` with `AA:BB:CC` format)
   - BLE service UUIDs → `data/model/DetectionPatterns.kt` / `DetectionPatternsIdentityTables.kt`; company-ID and member-UUID signatures → `data/model/VendorBleSignatures.kt`
   - `DeviceTypeInfo` entry → `data/model/DeviceTypeInfoEntries.kt` (short and full description, capabilities, privacy concerns, recommendations; source URLs go in the pattern's `sourceUrl`)

4. **Handler or monitor file** (if custom logic needed beyond pattern matching) - Add detection logic in the detector that owns the protocol (BLE/WiFi handlers; `service/CellularMonitor*.kt`, `monitoring/GnssSatelliteMonitor*.kt` + `detection/gnss/`, `service/Ultrasonic*.kt`, `service/RfSignalAnalyzer.kt` / `scanner/flipper/`, `monitoring/Satellite*.kt`). Prompt text belongs in `ai/` (`PromptTemplates`, `CompactPromptTemplates`), not in the handler. Map the new type to its toggle in `service/DetectionSettingsGate.kt` (cellular and satellite: in `CellularDetectionHandler` / `SatelliteDetectionHandler`).

5. **`ui/components/ThemeExtensions.kt`** - Add icon mapping if custom icon needed (emoji from DeviceType is used by default). For list display customization, see `ui/components/DetectionRow.kt` / `DetectionRowModel.kt`.

6. **`detection/profile/`** - Add a `DeviceTypeProfile` (enforced by `DeviceTypeProfileRegistryTest`).

7. **Plain wording and advice** - A title and meaning in `ai/PlainWords.kt`, a branch in `ai/ThreatAdvice.kt` and, for a tracker, an entry in `TrackerLocate.TRACKER_DEVICE_TYPES`.

8. **Tests** - Pattern regex positive/negative test cases, impact factor, handler logic. Tests call the production code (pure rule objects, the real monitor), never a copy of the rule.

## Connecting to Settings

New patterns are automatically available in the settings UI when added to the appropriate pattern enum in `DetectionSettings.kt`:
- Add to `BlePattern`, `WifiPattern`, `CellularPattern`, `GnssPattern`, `RfPattern`, `UltrasonicPattern`, or `SatellitePattern` enum
- Set `displayName` and `defaultEnabled` on the enum value
- The sensor page renders the toggle automatically
- Update `ProtectionPreset.kt` to include/exclude the pattern from each preset (ESSENTIAL, BALANCED, PARANOID)
- Threshold changes: add fields to the protocol's threshold data class (e.g., `BleThresholds`, `WifiThresholds`)

## LLM Assessment Integration

The compact prompt and the rule-based analysis take their device context from the `DeviceTypeProfile` (step 6). The `DeviceTypeInfo` entry in `data/model/DeviceTypeInfoEntries.kt` is what the user reads: shortDescription and fullDescription (what the device is), capabilities (what it can do), privacyConcerns (data collection, retention, access) and recommendations (how to verify, what to do). It does not reach a prompt.

For enriched heuristic data: add fields to the appropriate `EnrichedDetectorData` subclass and populate them where the detector builds the detection. The `DetectionAnalyzer` will automatically include enriched data in prompts when available.

## Debug & Testing

1. Add a test scenario in `testmode/TestScenario.kt` with mock scan data for the new device
2. Verify the pipeline end-to-end with a capture: record or hand-build a capture fixture and run it through `CaptureRegressionHarness` (JVM) or replay it from the test-mode screen (device). Test-mode scenarios only check classification and display
3. Write unit tests for pattern matching (positive matches AND negative matches to avoid false positives)
4. Verify threat scoring produces appropriate severity for the device type

## Feasibility Research

Before adding a detection, research and document:
- **Technical signatures**: What identifiable patterns does the device emit? (SSID, BLE name, service UUIDs, MAC OUI prefix, advertising behavior)
- **Source verification**: IEEE OUI lookup (standards-oui.ieee.org), MAC lookup (maclookup.app), Bluetooth SIG assigned numbers, FCC ID search (fccid.io), nRF Connect for BLE reverse engineering
- **Surveillance context**: DeFlock (deflock.me), EFF IMSI catcher info, ACLU StingRay tracking
- **False positive risk**: How unique are the patterns? Could they match consumer devices? Test with broad regex and refine.
- **Impact factor justification**: Devices that intercept communications (2.0) vs. record (1.2-1.3) vs. observe (0.8) vs. infrastructure (0.5-0.6)
- **Privilege requirements**: Does detection need system/OEM capabilities (real MACs, continuous scanning, IMEI/IMSI)?

## Pattern Regex Quick Reference

```regex
(?i)               # Case-insensitive
^pattern           # Starts with
[_-]?              # Optional separator
.*                 # Any characters
[0-9a-fA-F]+       # Hex characters
(foo|bar)          # Alternatives
```

Common: `(?i)^device[_-]?name.*` (prefix match), `(?i)^(variant1|variant2)[_-]?.*` (multi-variant)
