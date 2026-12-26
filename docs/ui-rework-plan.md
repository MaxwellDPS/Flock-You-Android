# UI rework plan

Status: built (phases 0 to 6, December 2026); kept as history. Problems and file references below describe the app before the rework. The current UI is in `docs/dev/navigation.md` and `docs/dev/file-map-ui.md`. Proposed 2026-12-10. Designs: "Flock-You UI rework" canvas (claude.ai, built on the Flock You design system).

## Why the app feels janky

Ranked by impact. Paths are under `app/src/main/java/com/flockyou/`.

1. **One ~95-field `MainUiState` drives everything.** About 25 unthrottled collectors write into it (`ui/screens/MainViewModel.kt:405-798`). Every IPC tick (GNSS, scan stats, seen-device lists, threading) makes a new state. `MainScreen` reads it at the root, so the top bar, bottom bar, current page and every visible card recompose on each tick.
2. **Every detail screen and Settings builds a second `MainViewModel`** via `hiltViewModel<MainViewModel>()` in its own back-stack entry (Nearby, RF, Ultrasonic, Wi-Fi, Satellite, Service health, Settings). Each copy starts its own IPC collectors.
3. **O(n) work runs in composition**, for example `getFilteredSatelliteAnomalies()`, `getFilteredRfAnomaliesWithFp()`, `getActiveFilterCount()`, `getFalsePositiveCount()`, and `isOwnDevice()` per item. Search re-filters and re-sorts the full list on the main thread on every keystroke.
4. **Infinite animations are read in composition or layout:**
   - `ThreatHeader` always pulses.
   - `CellularStatusCard` runs a 500 ms pulse fed into `animateColorAsState`.
   - The `QuickSettingsHero` gradient animates.
   - `ScanningRadar` animates `fillMaxSize(ringScale)` on 6 values.
   - The Emergency ring animates `size()`.

   Each of these recomposes or re-lays out every frame.
5. **Lists jump:**
   - History sorts by `lastSeenAt`, so re-seen devices leap to the top.
   - GNSS and ultrasonic rows re-sort each tick and are keyed by index.
   - No list has `contentType`.
   - Some keys collide (satellite anomaly `type-timestamp`).
6. **Map:**
   - The zoom listener writes state on every pan frame, which recomposes the whole `MapScreen`.
   - All markers are rebuilt on Main with O(n²) clustering on every refresh.
   - The map view is torn down when the empty state toggles.
7. **Navigation:**
   - No transitions are set, so navigation-compose 2.7.6 uses its default cross-fade.
   - The bottom bar ignores taps while the pager is scrolling.
   - Pull-to-refresh fakes a refresh with `delay(1500)`, and it fires on every tab.
8. **Settings lag:**
   - Nuke, Security and Test Mode sliders write to DataStore on every drag frame and read the value back, so the thumb stutters.
   - Switches wait for the DataStore round trip before they move.
9. **Per-row costs:**
   - `hiltViewModel<OuiLookupViewModel>()` is created per list item and never used.
   - `IntrinsicSize.Min` on every card row adds a second measure pass.
   - `SimpleDateFormat` is created in composition.
   - 0 uses of `collectAsStateWithLifecycle`; 26 files use `collectAsState()`.

## Why it looks inconsistent

- **No token layer.**
  - 396 hard-coded `Color(0x…)` values in `ui/`.
  - About 720 raw `.dp` values in components alone.
  - 8 different corner radii.
  - No `Shapes`, spacing or mono type token.
  - CRITICAL appears as #FF1744, #D32F2F, #FF3D71 and `colorScheme.error` on different screens.
- **Duplicated components:**
  - 3 threat badges.
  - 2 `CollapsibleSection`s and 6 hand-rolled expanders.
  - About 8 `DetailRow`s and about 10 private chip types.
  - About 10 toggle-row and 5 slider variants.
  - 6 per-screen status hero cards.
- **Dead code.** About 3,000 lines in `ui/components/` and about 1,300 in `SatelliteScreen.kt`:
  - `DetectionCard` (except `ThreatBadge` and `SignalIndicator`)
  - `AiAnalysisCard`
  - `FlipperUiComponents`
  - `OuiText`
  - `FriendlyThresholdSlider`
  - `RuleSettingsScreen`
  - `DetectionPatternsScreen`
  - the Clear-all dialog and batch selection, which nothing ever opens
- **Emoji used as icons** in about 15 places. TalkBack reads them aloud.
- **Material 2 is pulled in** only for pull-to-refresh. Compose BOM 2023.10.01 (Compose 1.5, M3 1.1) is far behind Kotlin 2.1.
- **No edge-to-edge.** targetSdk 35 will force it and break current layouts.

## Information architecture problems

- **Satellite appears in 4 places:**
  - the banner
  - the Home module
  - a card on the Cellular tab
  - the Satellite screen

  A fifth copy, `SatelliteScreen`, is dead. Nearby's Cell, GNSS, Audio and Sat tabs duplicate the sensor screens with different cards.
- **"All Detections" is actually the rules database.** Real history is the History tab.
- **The detection-tuning screen (`detection_settings`) can't be reached.** Its sliders show placeholder text in Settings.
- **Settings has duplicates and misplaced items:**
  - 3 preset controls.
  - Ultrasonic is enabled from Privacy.
  - Battery settings sit under Security.
  - Two switches named "Show Advanced" and "Advanced Mode".
  - AI, Flipper and Test Mode are hidden behind the first of them.
- **8 destructive actions have no confirmation.** Examples: remove duress PIN, auto-purge on lock, delete AI model, reset category.
- **Main-screen bugs:**
  - In advanced mode, the first tap on a card only expands it.
  - The Cellular badge shows a green check meaning "nothing", which reads like an unread badge.
  - Emergency alert "View details" drops the detection ID.
  - The detail sheet's action bar can be pushed off screen.

## Target structure

```
Bottom bar (real nav destinations, no swipe pager)
├─ Home         status hero (one scan control), needs-attention list, 8 sensor tiles
├─ Detections   search, filter chips, day-grouped stable list, linked-incident banner
├─ Nearby       live list, Bluetooth | Wi-Fi | Cell segments, "Hold list", first-seen order
└─ Map          OSMDroid, one bottom sheet, one legend chip

Pushed screens
├─ Detection detail (full screen, pinned Safe / Threat / Share bar)
├─ Sensor screen ×7 (one template: header switch, open alert, "connected now",
│     24 h history, plain-language explainer; technical data behind "Technical details")
│     Cellular · Wi-Fi · Bluetooth LE · Satellite+GNSS (merged) · Ultrasonic · RF (Flipper)
└─ Settings
     Protection: level (preset) + per-sensor switch, sensitivity, device list   ← absorbs detection_settings
     Detection rules                                                             ← was all_detections
     Alerts: notifications, full-screen alerts, automation
     Privacy and security: app lock, emergency wipe (shows ARMED), data and retention
     Devices and AI: Flipper Zero (+ setup, active probes), on-device AI
     System: background scanning, service health, developer (one "technical details" switch, test mode, export)
```

Removed: the Home "Detection modules" grid (replaced by sensor tiles), the Cellular and Flipper bottom tabs (they become sensor screens), Nearby's GNSS/Audio/Sat tabs, the satellite banner, the top-bar Nearby and Map icons, the duplicated scan toggle, and the second "advanced" switch.

## Design system wiring

The Flock You design system already defines the target API. Build it in `ui/theme/`:

- `FlockTheme.colors`: status, signal and network colours, plus `outlineVariant` (#30363D).
- `ThreatLevel.toColor()` / `toTextColor()` / `toContainerColor()` / `toOnContainerColor()`, and `Protocol.toColor()`.
- `FlockTheme.typography.dataMedium` / `dataSmall` (monospace), `FlockTheme.spacing` (xxs 2 … xxxl 48), `FlockTheme.shapes` (xs 4, sm 8, md 12, lg 16, xl 28), `FlockTheme.elevation`, `sizes`, `opacity`, and `motion` (150/300/500/1000/2000 ms).
- Exposed through `CompositionLocal` objects marked `@Immutable`. The scheme is built once, not on every recomposition.
- Delete the 20 deprecated colour aliases.

Shared components (`ui/components/`, one each):

- `ThreatBadge`: glyph + word + container colour, `labelSmall`.
- `DetectionRow`: severity stripe drawn with `drawBehind`, no intrinsics.
- `SettingsGroup`, `SettingsRow`, `SwitchRow`, `SliderRow` (local state, saves in `onValueChangeFinished`), `SectionHeader`.
- `KeyValueRow` (mono value), `StatusChip`, `ExpandableSection` (with `Role.Button` and a state description), `SensorTile`, `FlockTopBar`, `ConfirmDialog`.

## Phases

Each phase ships on its own and keeps the app working.

**Phase 0: stop the jank (no visual change), about 1 week**
- Switch to `collectAsStateWithLifecycle` everywhere.
- Split `MainUiState` into feature flows: detections, scan status, sensors, nearby (throttled to 1 Hz with `sample`), flipper and settings. Screens collect only what they show.
- Scope `MainViewModel` to the nav graph (or give detail screens their own small ViewModels). Settings gets `SettingsViewModel`.
- Move filtering, sorting and grouping into the ViewModel on `Dispatchers.Default`, exposed as `StateFlow<ImmutableList>`. Debounce search by 150 ms.
- Animations: run only when active, and drive them from `graphicsLayer` / `drawBehind`. Honour reduced motion.
- Lists: stable keys and `contentType` everywhere. History orders by first seen with a "seen again" indicator.
- Map: read zoom with `snapshotFlow`/`derivedStateOf`, cluster off Main, diff markers, keep one `MapView` alive.
- Remove the per-row `hiltViewModel`, the `IntrinsicSize.Min` rows and the fake pull-to-refresh.
- Fix slider writes to save on release.

**Phase 1: foundation, about 1 week**
- Upgrade the Compose BOM (2024.12+), navigation-compose 2.8 (type-safe routes, sealed `Route`) and M3 1.3. Drop Material 2 by using M3 `PullToRefreshBox` only where a refresh is real.
- Enable `enableEdgeToEdge()` with proper insets. Add shared-axis transitions (300 ms) and predictive back.
- Build the `FlockTheme` tokens and shared components listed above, each with previews and a contrast unit test for its token pairs.
- Delete the dead code listed above.

**Phase 2: new navigation and core screens, about 2 weeks**
- Bottom bar: Home, Detections, Nearby, Map as real destinations.
- Build the Home, Detections, Detection detail (full screen) and Nearby screens from the canvas.
- Detail opens on the first tap in every mode. Deep links and the emergency alert pass the detection ID.

**Phase 3: sensor template, about 1–2 weeks**
- One `SensorScreen` scaffold. Port Cellular, Wi-Fi, Bluetooth LE, Satellite+GNSS, Ultrasonic and RF into it.
- Raw API data, NR ARFCN and threading metrics move behind "Technical details".
- Replace every emoji with a Material icon.

**Phase 4: settings, about 1–2 weeks**
- New Settings hierarchy. Protection absorbs `detection_settings`, so its threshold sliders finally become reachable.
- Add confirmations to every destructive action. Emergency wipe lets you configure triggers before arming, and picks danger zones on a map instead of typing latitude and longitude.
- Add settings search.

**Phase 5: onboarding, alert and lock, about 1 week**
- Permission wizard: one request per step, using the in-context system dialog. Background location only after foreground location is granted. Microphone only when Ultrasonic is enabled.
- Emergency alert: themed and pinned actions, no relayout animation, no forced keyguard dismissal, carries the detection ID.
- Lock screen: PIN dots match the PIN length, it scrolls in landscape, and a wrong PIN gives haptic feedback.

**Phase 6: polish and verification**
- Baseline Profile plus Macrobenchmark of cold start, the History scroll and the Map pan (target under 5% janky frames).
- Compose compiler stability report.
- TalkBack pass.
- Update the CLAUDE.md file map.

## Constraints kept

- No network calls added; fonts: bundled IBM Plex Sans / IBM Plex Mono (OFL), no runtime downloads.
- Every screen works in sideload, system and OEM modes. OEM feature flags hide whole destinations and tiles, never leave holes.
- Threat levels are compared by `severity`, never `ordinal`.
- No file over about 800 lines in the new UI.
