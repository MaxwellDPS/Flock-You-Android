# ADS-B receiver over USB (design)

Status: phase 1 (decoder core) and phase 3 (live map layer, aircraft sheet, settings page,
data path from the scanning service to the UI) are written and unit tested. Phase 2, the USB
driver, is written, builds for every flavor and is unit tested where no hardware is needed,
but **has not been run against a real RTL-SDR stick yet**; see "Phase 2: what still needs a
device" below. "Aircraft demo traffic" on the Developer page still feeds made-up aircraft
through the real tracker, labelled as demo on every screen, and replaces the stick while on.
The aircraft pages show when the driver loads (`AdsbSources.USB_DRIVER_AVAILABLE`) or demo
traffic is on. Phase 4 (surveillance-aircraft detections) is written and unit tested on
synthetic tracks, but has NOT been verified against real traffic: its thresholds
(`DetectionConstants.Adsb`) are first estimates and need real-world tuning. Decisions below
were agreed with the maintainer in issue #78.

Flock-You receives aircraft broadcasts (Mode S / ADS-B on 1090 MHz) from an RTL-SDR stick
plugged into the phone's USB-C port, shows every aircraft it hears on the map in real time,
and raises detections for aircraft that look like surveillance. Reception only: the phone
never transmits anything on the air for this feature, and no aircraft data leaves the device
except an aircraft's address when the user taps "Load picture" or a lookup link (see below).

## Decisions taken

| Question | Decision |
|----------|----------|
| Hardware first supported | RTL-SDR sticks (RTL2832U with an R820T / R820T2 / R828D tuner). Raw samples are demodulated and decoded on the phone. Receivers that decode for themselves (Beast / AVR / GDL90 over USB serial) may follow later through the same decoder interfaces. |
| Scope | Live map of all aircraft heard, plus surveillance-aircraft detections (phase 4). |
| Where it runs | In the `:scanning` service, like the other sensors, whenever the user has turned it on and a stick is attached. |
| Builds | All flavors. USB host access needs no privileges. Compile-time flag `OEM_FEATURE_ADSB_ENABLED` (default `true`) can remove it from an OEM image. |
| Default | Off. It is an explicit switch in settings and in no preset (it claims a USB device and costs battery, even though it only receives). |
| Driver (issue #78, option A) | Link `librtlsdr` and libusb through the NDK; the device is opened with the fd from `UsbDeviceConnection` (`libusb_wrap_sys_device`). Both are GPL-compatible with the app's GPL-3.0-or-later licence. Conditions: both libraries are built from pinned source (no prebuilt binaries), their notices go in `NOTICE.md` and the in-app licences asset (`assets/licenses/`, shown by `OpenSourceLicensesDialog`), CI builds the native library for every flavor, and with the flag off the native library is not packaged in the APK. A clean-room driver and an external `rtl_tcp` driver app were rejected. |
| USB permission | The normal Android USB permission dialog. ChaOS images do not pre-grant it (for now). |
| Watch list (phase 4) | The signature-pack trust model (`docs/SIGNATURE_PACKS.md`), not a plain CSV: a new entry kind for ICAO 24-bit addresses, format proposed in that document during phase 4. |
| Contributor checklist | Lives in the pull request description, not in repository files. |

Decoding Mode S needs only public standards (ICAO Annex 10 Vol IV, RTCA DO-260B) and is
written from scratch in Kotlin. Phase 1 does not depend on the driver: the demodulator takes
plain 8-bit unsigned I/Q samples from whatever source.

## Hardware notes

- Stick: RTL2832U demodulator with an R820T / R820T2 / R828D tuner. Sticks with a 1090 MHz
  SAW filter and LNA (sold for ADS-B) work much better on a phone, whose USB-C port is noisy.
- Sample rate 2.0 Msps (one sample per 0.5 µs chip), centre frequency 1090 MHz, tuner gain
  near maximum, AGC off. This is what the demodulator assumes.
- USB IDs: the stick is matched by vendor/product ID in `res/xml/adsb_device_filter.xml`,
  which is librtlsdr 2.0.3's own `known_devices[]` table (cited in the file;
  `RtlSdrDeviceFilterTest` fails if the two differ). Which of those sticks work with a phone
  still has to be checked against real sticks.
- Power: about 300 mA from the phone. Expect noticeably faster battery drain while running.
- The phone is the USB host here. `UsbWatchdogReceiver` only reacts when the phone is the
  peripheral of a host with a data function, so plugging a stick in must not trigger a wipe.
  Device Integrity must not report the stick as a suspicious USB device (it is vendor-class,
  not HID or storage). Both are verified on a device before phase 2 merges; the maintainer
  offered to run those checks.
- The ESP32 sniffer transport probes only Espressif vendor IDs or boards the user picked
  (`EspUsbTransport.mayProbe`), so it never claims an RTL-SDR stick; the ADS-B source must
  likewise open only the sticks in its own device filter.

## Architecture

New package `com.flockyou.adsb`, small single-purpose files (none over ~600 lines).

```
RTL-SDR stick
   │  USB bulk transfers, 8-bit I/Q at 2 Msps            (phase 2, librtlsdr + libusb via NDK)
   ▼
SampleSource ──► ModeSDemodulator ──► ModeSFrame ──► Crc24 check / repair
                 magnitude, preamble,   112 bits, DF 17/18 (1-bit repair for DF17/18 only)
                 PPM bit slicing        only for now
                                                    │
                                                    ▼
                                             AdsbDecoder (DF 17, DF 18 with CF 0)
                                             identification, airborne & surface position
                                             with altitude, velocity
                                                    │
                                                    ▼
                                             AircraftTracker  (per ICAO address, in memory)
                                             CPR global + local decode, expiry after 60 s
                                                    │
                          ┌─────────────────────────┴───────────────────────┐
                          ▼                                                 ▼
             live snapshot to the UI (1 Hz, bounded)          SurveillanceAircraftRules (phase 4)
             AdsbLiveMapLayer on the map                      → handleDetection like other sensors
```

| Part | File(s) | Notes |
|------|---------|-------|
| Sample source (phase 2, written) | `adsb/source/SampleSource.kt`, `RtlSdrDevice.kt`, `RtlSdrNative.kt`, `RtlSdrUsbSource.kt`, `IqMessageDecoder.kt`, `RtlSdrGain.kt` | `SampleSource.read(buffer): Int` blocks at most about a second (a 1 s bulk-transfer timeout), on Dispatchers.IO. `RtlSdrDevice` opens the stick through JNI (`libflockyou_rtlsdr.so`, `app/src/main/cpp`), sets 2.0 Msps, 1090 MHz, RTL AGC off, manual tuner gain (gain step 0 = the tuner's highest, each step 7.5 dB lower, nearest supported value), bias tee left off. 256 KiB synchronous reads; `IqMessageDecoder` feeds `ModeSDemodulator` and `AdsbDecoder` and keeps an odd trailing byte for the next block. An `rtl_tcp` source was rejected. |
| Native driver (phase 2, written) | `app/src/main/cpp/` | libusb 1.0.29 and librtlsdr 2.0.3, unmodified, from `cpp/third_party/` (versions, SHA-256, file list in its `README.md`), static libraries in one JNI library. `rtlsdr_fd_open.c` compiles `librtlsdr.c` in its own translation unit and replaces the device listing of `rtlsdr_open()` (init with `LIBUSB_OPTION_NO_DEVICE_DISCOVERY`, `libusb_wrap_sys_device` on the fd from `UsbDeviceConnection`), so the rest of librtlsdr's open and tuner set-up runs as upstream wrote it. Every JNI call returns a status code. |
| USB access (phase 2, written) | `adsb/source/RtlSdrUsbAccess.kt`, `RtlSdrDeviceFilter.kt`, `res/xml/adsb_device_filter.xml` | Only sticks in the filter are looked at. Permission dialog by `PendingIntent` from the service, only when the user taps "Allow USB access" (UI → `MSG_ADSB_REQUEST_USB_PERMISSION` → service). Plug, unplug and permission answers by a runtime receiver, plus a look every 3 s. One owner at a time (a process-wide mutex held from open to close). No `USB_DEVICE_ATTACHED` intent filter in the manifest, so plugging a stick in starts nothing by itself. |
| Demodulator (phase 1, done) | `adsb/demod/ModeSDemodulator.kt` | Pure Kotlin, magnitude lookup table, preamble check, PPM slicing; frames that straddle two sample blocks are found. A transmission that starts between two samples spreads every pulse over two of them; a second preamble check and a two-state Viterbi slicer (levels measured from the preamble, then again from the decided bits) handle that. In a simple synthetic model (linear pulse split, Gaussian noise, all start offsets) the share of frames found went from 93% to 100% at 27 dB, 55% to 74% at 13.5 dB and 33% to 41% at 11 dB; near half a sample late a medium or weak frame is still mostly lost, which magnitudes at 2 Msps cannot recover (a higher sample rate or working on I/Q would). Real numbers need a recording from a stick (phase 2). Emits only DF 17/18 frames with good or one-bit-repaired parity for now. Move to C through the NDK only if profiling on a Pixel shows the JVM cannot keep up with 2 Msps. |
| Frame checks (phase 1, done) | `adsb/decode/Crc24.kt`, `ModeSFrame.kt` | CRC-24 per DO-260B; one-bit repair for DF 17/18 only, never in the format bits. Address/parity replies (DF 4/5/20/21) are a later step: accepted only for aircraft already confirmed by a DF 17/18 frame. |
| Decoder (phase 1, done) | `adsb/decode/AdsbDecoder.kt`, `AdsbMessages.kt` | DF 17, and DF 18 with control field 0: identification and category (TC 1-4), surface position (5-8), airborne position with barometric (9-18) or GNSS (20-22) altitude, velocity subtypes 1-4 (19). Aircraft status (TC 28 subtype 1): emergency state and Mode A code. Other type codes are passed on as `Other`. Gillham-coded altitudes (Q bit clear, used above 50,175 ft) are returned as unknown. |
| CPR (phase 1, done) | `adsb/decode/CprDecoder.kt` | Global airborne and surface (surface needs a reference for its 90° ambiguity), local airborne and surface. Latitudes outside -90..90 are rejected; the surface zone check uses the hemisphere actually decoded. |
| Tracker (phase 1, done) | `adsb/track/AircraftTracker.kt`, `AircraftState.kt` | State per ICAO address, memory only, time passed in. Global decoding from an even/odd pair: 10 s apart at most airborne; on the surface 50 s when both messages report a ground speed of 25 kt or less, otherwise (faster, or speed unknown) 25 s (DO-260B A.1.7.8, ICAO Doc 9871). Surface pairs also need a reference: the aircraft's own recent position, else the phone's. Local decoding from the aircraft's own position while under 30 s old. A position implying over 1,200 kt (the interval floored at 1 s) is dropped and the stored even/odd pair cleared; when it came from a global pair, the last position and the trail are cleared too, so the next clean pair starts a new track. Expiry 60 s; at most 1,000 aircraft (least recently heard dropped first); trail of the last 60 positions. The phone's position is used only as a surface reference and never stored on an aircraft. An address counts as an aircraft after three messages (`confirmed`); until then it is kept but left out of `snapshot()` unless asked for, and counted in `unconfirmedCount`. A frame that needed a one-bit repair updates a known aircraft but never starts one. Airspeed, Mode A code and emergency state are kept when sent. Time should come from a clock that does not jump; a step back of more than a second moves all stored times with it, so expiry keeps working. |
| Service wiring | `service/AdsbSubsystem.kt`, `service/AdsbUsbReceiver.kt`, hooks in `ScanningServiceFeatureHooks.kt` | Started and stopped through the existing feature hooks, never in `onCreate`/`onDestroy` directly. With the driver: "No receiver attached" (no stick), "USB permission needed", "Receiving", "Receiver error" with the reason (stick failed while still plugged in; cleared by replugging or "Try again"); unplugged while receiving goes back to "No receiver attached". State mapping in `adsb/source/RtlSdrReceiverState.kt`. A gain change restarts the receiver with the new gain. |
| Live data to UI | new state flow in `ScanningServiceState.kt`, carried over the existing IPC | Not detection rows: hundreds of aircraft would flood the history. Snapshot capped (e.g. 300 aircraft), sent at most once a second. |
| Map | `ui/components/AdsbLiveMapLayer.kt`, `ui/screens/MapAdsbLayer.kt` | Same pattern as the live drone layer (`RemoteIdLiveMapLayer.kt` / `MapLiveDroneLayer.kt`). `MapScreen.kt` keeps only a one-line call into the new file; the map's layers each live in their own file. |
| Settings | `data/AdsbSettings.kt` (multi-process DataStore), a page under `ui/screens/settings/` (the old tabbed detection settings screen is gone) | Switch, gain, "show aircraft on map", optional range limit. |

### Map layer

- Aircraft marker rotated to track, label with callsign (or ICAO address), altitude and speed;
  tapping opens a small sheet with all decoded fields and how long since the last message.
- Short trail per aircraft. Markers fade after 30 s without position and disappear at 60 s.
- Marker colours come from new design tokens (`map-adsb-*`), not per-screen colours. Severity
  colours are used only for aircraft that are also detections, through the usual badge.
- Map tiles keep the existing `PrivateMapTiles` behaviour (Tor-aware, fail closed).

### Surveillance aircraft (phase 4)

Detections go through `handleDetection` like every other sensor and follow the usual rules.
The signals, each with its own justification and tests:

| Signal | How | Level on its own |
|--------|-----|------------------|
| Watch list match | ICAO address in a user-imported signature pack (SAF file, signed like the existing packs, new ICAO entry kind; no network) | HIGH for lists marked "surveillance", otherwise MEDIUM |
| Orbiting over the user | Repeated circles whose centre is within a set distance of the phone's fix, judged on the aircraft track relative to the phone (same geometry approach as `DroneFlightPatternAnalyzer`; never guessed without a phone fix) | MEDIUM |
| Watch list match and orbiting | both of the above | HIGH. Not CRITICAL: both signals come from the same unauthenticated broadcast, so a transmitter that fakes one can fake both |
| Emergency squawk 7500 / 7600 / 7700 | squawk field | INFO, never an alert by itself |
| Registered to a law-enforcement agency | ICAO address on the built-in lists: the FAA registry by registrant name or by the registered address of such an aircraft, or the community list (`assets/le_aircraft.csv`, `assets/le_aircraft_community.csv`, see "Law-enforcement registry" below; no network). A merely government-owned aircraft is shown, not flagged | MEDIUM; HIGH with an orbit or the speed-enforcement pattern |
| Speed-enforcement pattern | Repeated low, slow passes back and forth along the same line over a few km near the phone, along the phone's direction of travel when it moves (`AircraftSpeedEnforcementAnalyzer`; never judged without a phone fix) | MEDIUM; HIGH with any watch list or the law-enforcement registry |

Rules that follow from the existing constraints:

- One weak indicator is not a high score: an orbit alone (survey flights, training, news
  helicopters), a speed-enforcement pattern alone (pipeline and power-line patrols, survey
  lines) and a law-enforcement registration alone (transport, training, search and rescue)
  stay MEDIUM.
- Aircraft that broadcast no position (no ADS-B, or Mode S only) are listed by address with
  "no position"; the app never estimates a position from signal strength.
- A new `DeviceType` (e.g. `SURVEILLANCE_AIRCRAFT`) needs its `DeviceTypeProfile`, impact
  factor, `DeviceTypeInfo` entry, branches in `ThreatAdvice.kt` and `PatternAnalyzer.kt`, and
  pattern enum entries with preset membership.
- Detection rows stay one per aircraft (first seen, last seen, latest location).
- The imported watch list lives with the signature packs; check that their wipe handling
  covers the new entry kind (nuke, quick wipe, screen-lock purge).
- Any schema change (for example a new column) gets a real Room migration in
  `ALL_MIGRATIONS`; `DatabaseMigrationCoverageTest` enforces it. Live tracker state is memory only and goes with the process.
- History of aircraft heard (schema 17, table `aircraft_sightings`, `AircraftSighting.kt`): one row per
  aircraft and stretch of reception (a new row after 15 minutes of silence), written by the scanning
  service from the live snapshots (`adsb/history/AircraftSightingRecorder.kt`,
  `service/AdsbSightingRecording.kt`) at most every 30 s and at the end. Columns: address, callsign,
  category, what the built-in list knows (registration, registrant, basis, type, source), first and last
  heard, message count, lowest and highest altitude in the air, whether a position was sent, last
  transponder code, the detection id and level when flagged. **No position is stored**, neither the
  aircraft's nor the phone's. Not written in ephemeral mode, never for demo traffic, not before three
  messages (an address from one damaged frame), at most 5,000 rows; deleted with the detection history
  (clear, retention, quick wipe, screen-lock purge, nuke). Shown under Settings > Aircraft receiver >
  Aircraft heard before (`AdsbHistoryScreen.kt`).
- Lookup links (`adsb/history/AircraftLookupLinks.kt`) on the history sheet and the live aircraft
  sheet: Airframes (`app.airframes.io/airframes?search=`), Planespotters (`planespotters.net/hex/`)
  and FlightAware (`flightaware.com/live/flight/<registration>`, or `/live/modes/<hex>/redirect`
  without one). The app fetches none of them: a tap opens the browser, and the page says that the
  site then sees which aircraft was looked up.
- Load picture (`adsb/history/AircraftPhotoFetcher.kt`, `AircraftPhotoParser.kt`, `AircraftPhoto.kt`):
  the one request the aircraft pages make themselves, and only after a tap on "Load picture" for that
  aircraft. It reads the aircraft's Planespotters page and takes the picture address from the markup
  (their interface needs a contact address in every request, so it is not used), then falls back to
  hexdb.io. Sent: the 24-bit address and a generic browser user agent; no cookies, nothing about the
  app or phone. Through `TorAwareHttpClient` (over Tor when Tor is on, nothing sent when Tor is on but
  unavailable). Picture addresses are accepted only as HTTPS on the sites' picture hosts; the picture
  is held in memory and never written. Planespotters may answer with a browser check, then only
  hexdb.io is left.

#### As built (phase 4)

- Code: `adsb/detect/` (pure, JVM-tested): `AircraftWatchList` (the `icao_address` entries of
  the active signature packs, strongest list wins), `LeAircraftRegistry` (the built-in
  law-enforcement list), `AircraftOrbitAnalyzer`, `AircraftSpeedEnforcementAnalyzer`,
  `SurveillanceAircraftScoring`, `SurveillanceAircraftRules` (per-aircraft state, one
  detection per aircraft, rate limit), `AircraftSnapshot` (stored in `rawData` with the prefix
  `AIRCRAFT:`), `AircraftDetectionText` (row and detail wording). Service glue:
  `service/AdsbDetections.kt`, called from the publisher loop of `AdsbSubsystem.runAdsb`.
- Row: `DeviceType.SURVEILLANCE_AIRCRAFT`, protocol RF, source `ADSB_RECEIVER`, row key
  `aircraft:<ICAO>` (`DetectionAddress.AIRCRAFT_ROW_PREFIX`), no signal strength. Methods
  `ADSB_WATCH_LIST`, `ADSB_ORBIT`, `ADSB_WATCH_LIST_ORBIT`, `ADSB_EMERGENCY_SQUAWK`,
  `ADSB_LE_REGISTRY`, `ADSB_LE_REGISTRY_ORBIT`, `ADSB_SPEED_ENFORCEMENT`,
  `ADSB_LE_REGISTRY_SPEED_ENFORCEMENT`, `ADSB_WATCH_LIST_SPEED_ENFORCEMENT`. Scores 78 / 58
  (surveillance / other list), 62 (orbit), 85 (list and orbit), 20 (squawk), 60
  (law-enforcement registry), 64 (speed pattern), 80 (registry and orbit, registry and speed
  pattern), 85 (list and speed pattern). When several combinations apply the highest score
  names the row (a combination resting on an unverified list is capped first); every signal
  found is listed in `matchedPatterns`. A flight that is both an orbit and a speed pattern is
  named by the speed pattern. The usual escalation rule raises a row and never lowers it. No
  schema change (methods are stored by name; the new fields of `AircraftSnapshot` live in the
  `rawData` JSON).
- Impact factor 1.4, the same as `DRONE`: an aircraft can watch and follow from the air like a
  drone; nothing here shows interception (2.0).
- Toggles: RF patterns `AIRCRAFT_WATCH_LIST` (on; in every preset including Essential, as the
  user imported the list on purpose), `AIRCRAFT_LE_REGISTRY` (on; Essential, Balanced,
  Paranoid), `AIRCRAFT_ORBIT` (on; Balanced, Paranoid), `AIRCRAFT_SPEED_ENFORCEMENT` (on;
  Balanced, Paranoid), `AIRCRAFT_EMERGENCY_SQUAWK` (off; Paranoid only). A combined method
  needs both toggles (the rules only combine signals that are switched on); the settings gate
  maps it to the identity toggle (list or registry). The receiver itself stays off by default
  and in every preset.
- Orbit: samples every 5 s of the aircraft's position relative to the phone's fix at the same
  moment (a fix older than 2 minutes counts as none). An orbit needs at least 12 samples over
  2 minutes, 540 degrees of net turn (1.5 circles), a least-squares circle of 150 m to 6 km
  radius that fits within 35 % of the radius, and its centre within 2 km of the phone
  (`AircraftOrbitAnalyzer.Config.maxCentreDistanceM`). Without a fix nothing is judged.
- Rate limit: emitted when an aircraft is first flagged or its verdict gets more serious, else
  at most once a minute while it keeps a verdict. Rule state is dropped 20 minutes after an
  aircraft was last heard, when the receiver stops, and by every purge path.
- Privacy: with location storage off, the row carries neither the aircraft's position nor the
  orbit's radius and centre distance (they would place the phone); exports without exact
  locations round or drop the aircraft position and drop the orbit distances.
- Speed-enforcement pattern (`AircraftSpeedEnforcementAnalyzer`, thresholds `SPEED_*` in
  `DetectionConstants.Adsb`, each with its reasoning; first estimates): the same 5 s samples,
  taken on the ground (metres from the phone's current fix) rather than relative to the phone,
  because the road stays put while the phone drives along it. A pass is a straight leg of at
  least 1 km (every step within 15° of its first). The newest passes must reverse one another
  (180° ± 30°), each within 2 minutes of the last, over the same line (within 1.5 km) and the
  same stretch (overlapping by half), at least 4 of them, over 1.5 to 15 km, within the last
  15 minutes, the last one at most 4 minutes ago. Low and slow: median height at most 3,000 ft
  (above the phone when its fix has an altitude, else above sea level), altitude held within
  600 ft (circuits with touch-and-goes fail), median ground speed at most 160 kt. Near: the
  phone's current fix within 3 km of the line flown. When the phone moved 200 m or more in the
  last 2 minutes, its course must be within 30° of the line (the road under the passes);
  standing still it is not checked. A circle has no 1 km straight legs, so an orbit is never a
  speed pattern; the orbit analyser rejects the racetrack (its circle fit is too poor). Both are
  tested against each other's synthetic tracks. The stored line ("4 passes over a 3.2 km
  stretch, along your direction of travel") holds no distance from the phone, so it is kept as
  is when locations are not stored.
- Demo traffic: its detections are stored as test data (`[TEST_MODE]` prepended in
  `service/AdsbDetections.kt`; `DetectionProcessor` stores and shows them but never alerts,
  never feeds the correlation history). Two demo aircraft fly the patterns: `000A0A` (TEST987)
  circles 1.2 km round a point 300 m from the phone at 1,500 ft (an orbit detection after about
  4 minutes) and `000A0B` (TEST246) flies 4 km passes north and south 400 m east of the phone at
  1,200 ft and 95 kt (a speed-enforcement detection after about 5.5 minutes).
  `DemoAdsbSourceTest` runs the demo through the tracker and the rules on simulated time and
  checks that exactly those two are flagged. No demo aircraft is on the law-enforcement list
  (demo addresses are made up); the registry is covered by unit tests. The test-mode scenarios
  (`testmode/TestScenario.kt`) have no aircraft scenario: they feed mock WiFi / BLE / cell /
  GNSS scanners, while the demo switch already runs made-up aircraft through the real receiver
  path in the scanning service.
- Wipe paths: the nuke wipes `files/sigpacks` (all of `filesDir`). Quick wipe and the
  screen-lock purge keep watch lists, like custom rules and other packs (configuration), and
  clear the in-memory rule state (`ServiceDataPurge.clearWifiRfAnomalies`); aircraft rows go
  with the other detections. The maintainer may want quick wipe to remove watch lists too.
- Not verified: real-world orbit geometry (racetracks, wide fixed-wing loiters, helicopters
  hovering), false orbit rates near airports and training areas, and the 2 km default. For the
  speed pattern: real enforcement flights (leg lengths, turn shapes, heights), false rates from
  pipeline / power-line patrols, survey lines and circuit training, and heights over high
  ground when the phone's fix has no altitude.

#### Law-enforcement registry

- Asset `app/src/main/assets/le_aircraft.csv` (about 550 KB; 5,769 aircraft from the file
  downloaded 2026-12-17, 1,477 of them law enforcement). Header: source URL, download date,
  the zip's SHA-256, entry count, law-enforcement count. Rows: ICAO address, N-number,
  registrant, make and model, aircraft type, which rule matched. Three kinds of row, by the
  last column (`LeBasis` in the app):
  - a name rule (1,389): the registrant is a law-enforcement agency by name;
  - `SAME_ADDRESS` (88): a government registrant whose name matches no rule, at the registered
    street address and ZIP code of an aircraft of the first kind. Found on the first run with
    a real receiver: San Diego's police helicopters N881SD and N882SD are registered as plain
    "CITY OF SAN DIEGO", N883SD at the same address carries "POLICE AIR SUPPORT UNIT". An
    inference; the detection text says "at the address of its law-enforcement aircraft".
    Fire, rescue and EMS names are left out, and a post-office box is not an address;
  - `GOVERNMENT` (4,292): every other government registrant. Never a detection; the map sheet
    shows the registrant with "government aircraft, agency not known".
- Asset `app/src/main/assets/le_aircraft_community.csv` (about 110 KB; 1,289 aircraft):
  police and federal law-enforcement aircraft from plane-alert-db
  (`https://github.com/sdr-enthusiasts/plane-alert-db`, Open Database License 1.0; the asset
  is a derived database under the same license, see `NOTICE.md`). It adds police aircraft
  registered outside the US (741) and US aircraft the FAA names do not give away: companies
  documented as fronts of the Department of Justice, and agencies registered under a city's
  name. Generator: `scripts/le_aircraft_community.py`. US rows are checked against the FAA
  file of the same day and dropped when the registration is gone (82) or now belongs to
  someone else (55); rows of other countries cannot be checked and are kept as listed. Where
  both files have an aircraft, the order is name rule, community, same address, government.
- Source: the FAA Releasable Aircraft Database (public domain US government data),
  `https://registry.faa.gov/database/ReleasableAircraft.zip`: `MASTER.txt` (registrations:
  `NAME`, `TYPE REGISTRANT`, `OTHER NAMES(1-5)`, `MODE S CODE HEX`, ...) and `ACFTREF.txt`
  (make and model by `MFR MDL CODE`). Field codes from the FAA's description of the files,
  `https://registry.faa.gov/database/ardata.pdf`.
- Generator: `scripts/le_aircraft.py` (Python 3, standard library). Its `RULES` table
  (word-boundary, case-insensitive registrant-name rules such as STATE POLICE, HIGHWAY / STATE
  PATROL, PUBLIC SAFETY, SHERIFF with the misspellings found in the file, POLICE / POLICIA,
  LAW ENFORCEMENT, CUSTOMS AND BORDER, DEPARTMENT OF HOMELAND SECURITY, US MARSHALS,
  DEPARTMENT OF JUSTICE, AIR SUPPORT and PD for government registrants only) and `EXCLUSIONS`
  (POLICE JURY, fire marshals, athletic / benevolent clubs, fire / rescue / EMS units) carry
  an example from the real file each. Non-government registrants whose name has a company or
  club word (INC, LLC, ASSOC, CLUB, ...) are dropped, and person-type registrants need an agency
  word (a "SHERIFF CHRISTOPHER J" is a surname). The other names of government registrants are
  used: states and cities often register as "STATE OF ARIZONA" with the agency as an other name.
  Rule tests: `python3 -m unittest scripts/test_le_aircraft.py`; `LeAircraftRegistryTest`
  checks the bundled asset.
- Regenerate: `./gradlew updateLeAircraftDatabase` (or `make update-le-aircraft`): downloads
  the zip to `build/tmp`, runs the generator, prints the count per rule and what the
  exclusions dropped, and replaces the asset only on success. Review the counts and commit the
  asset. The FAA's CDN answered 403 to requests without a User-Agent or with a browser-like one
  and accepted a plain tool name (December 2026).
- App: loaded once, lazily, in the `:scanning` process the first time the receiver publishes a
  snapshot (`AircraftDetectionState.leRegistry`); a missing or broken asset gives an empty
  list. The registrant is filled into the live snapshot for the aircraft sheet ("Registered
  to") and stored in the detection's `AircraftSnapshot`. The watch-list page shows the list's
  source, date and size from the asset header (`AdsbLeRegistryCard.kt`).
- Limits of the FAA-derived list (`le_aircraft.csv`): US registrations only; matched on the
  registrant's name or the address of such an aircraft, so other aircraft registered to a city,
  county or state in general ("CITY OF HOUSTON") are not flagged, and front companies are only on
  the community list, when documented (no FBI or DEA registrant matched in the 2026-12-16 file); a
  registration says who owns the aircraft, not what it is doing; the broadcast address can be
  faked. Callsigns are not used: no citable public source for law-enforcement callsign
  patterns was found, so none were written.

#### Airframe registry

- Asset `app/src/main/assets/faa_airframes.bin` (about 18 MB, stored uncompressed in the APK;
  320,088 aircraft from the file downloaded 2026-12-18): every aircraft of the FAA's
  `MASTER.txt` that has a Mode S code. Per aircraft: registration mark, registrant (name, other
  names, registrant type, city, state, country), serial number, year, make and model with
  engines, seats, weight class and cruise speed (`ACFTREF.txt`), engine make, model and power
  (`ENGINE.txt`), type of aircraft and engine, airworthiness class, month the certificate of
  registration was issued, status code, fractional ownership. Left out: street address and ZIP
  code. An owner can have the name withheld from the public file (49 U.S.C. 44114(b)); 5,170
  records come without one and the card says "Name withheld from the public registry".
- Same source as the law-enforcement list above: public-domain US government data. No other
  aircraft database is bundled. The worldwide database behind tar1090 (Mictronics) carries no
  license in its repository, so it was not used; aircraft registered outside the US get
  "Not in the US registry file".
- Generator: `scripts/faa_airframes.py` (Python 3, standard library); the binary format is
  described at the top of the script, and `--db FILE --lookup HEX` prints one record. Tests:
  `python3 -m unittest scripts/test_faa_airframes.py`; `FaaAirframeDbTest` reads the bundled
  asset. Regenerated by the same `./gradlew updateLeAircraftDatabase` run.
- App: `FaaAirframeDb` maps the asset out of the APK and finds a record by binary search;
  nothing is loaded up front and nothing is looked up online. A missing or damaged file gives
  an empty registry. Used in three places:
  - "Airframe" card (`AirframeSection.kt`) on the live aircraft sheet, the history sheet and
    the aircraft detection: the rows of `AirframeText.rows`, the file's date, and the note that
    the broadcast address is not authenticated;
  - the live snapshot: registration and FAA type of aircraft where the law-enforcement list
    has none (`FaaAirframeDb.annotate`). The type picks the map symbol of an aircraft that
    sent no emitter category; the registration goes to the lookup links. The registrant is not
    put on the live aircraft, where that field means "on the law-enforcement list";
  - the history: a sighting without a registrant gets owner, registration and type from the
    registry when it is written (`FaaAirframeDb.fill`), with "FAA registry, date" as source.
- Not a detection signal: the registry is read after the rules have run and changes no rule,
  score or threshold.
- Limits (shown on the card): US registrations only; as old as the file's date; the address an
  aircraft broadcasts can be faked, so a match names the airframe the address belongs to.

## Constraints checklist

- Receive only. No transmission of any kind; nothing a preset switches on.
- No network: no online aircraft or registration lookups by the app itself. Anything beyond what
  the aircraft broadcasts comes from user-imported files or the lists built into the APK. The one
  exception is "Load picture", on a tap (described above).
- Exports that include aircraft detections go through `ExportRedaction`.
- Foreground service type `connectedDevice` already exists in the manifest.
- Doze: USB bulk reads keep running while the service holds its wake lock; confirm on device.
- Scan capture and replay: add a record type for decoded frames (not raw I/Q, which is about
  4 MB/s) so the tracker and the phase 4 rules can be regression-tested on the JVM.

## Phases

| Phase | Content | Needs a stick? |
|-------|---------|----------------|
| 1 (done) | Decoder core: CRC-24, frame parsing, DF17/18 messages, CPR, aircraft tracker, demodulator fed from 8-bit I/Q. JVM unit tests with cited test vectors and synthetic I/Q built from them; a recorded I/Q fixture from a real stick follows with phase 2. Pure Kotlin, no Android types; wired into the app by phases 2 and 3. | No |
| 2 (code written, not yet run on a stick) | `librtlsdr` + libusb from pinned source through the NDK (CI installs NDK 27.2.12479018 and CMake 3.22.1 and builds it for every flavor; `-POEM_FEATURE_ADSB_ENABLED=false` leaves `libflockyou_rtlsdr.so` out of the APK through a packaging exclude on the OEM variants), notices in `NOTICE.md` and `assets/licenses/`, USB permission dialog and attach/detach, `AdsbSubsystem`, gain applied, service status. JVM tests: device filter against librtlsdr's table, gain mapping, state mapping, I/Q blocks of any size through the decoder. Device checks below before merge. | Yes |
| 3 (done, on demo traffic) | Live map layer, aircraft sheet, "Aircraft heard" list, settings page, hub row, design tokens; data path `AdsbPipeline` → `ScanningServiceState.adsbLive` → IPC (`MSG_ADSB_DATA`, one bounded snapshot a second) → `AdsbViewModel`. Gated by `OEM_FEATURE_ADSB_ENABLED`. Checked on a Pixel 9 Pro XL with demo traffic (v0.1.21); not against real traffic, which needs phase 2. Trail: one point every 5 s, 30 points sent (two and a half minutes), shortened to 8 before any aircraft is dropped from a crowded snapshot. | Yes, to verify |
| 4 (code done) | Surveillance aircraft detections, watch-list import, orbit analysis, wipe paths. Unit tested on synthetic tracks only; needs real-world tuning, not verified against real traffic. | Yes, plus real-world tuning |

## Phase 2: what still needs a device

Nothing below has been tried; the code was written and built without a stick.

- Real traffic: that a stick opens from the `UsbDeviceConnection` fd on a Pixel (unrooted),
  the tuner is found, and aircraft appear. Compare with `rtl_adsb` / dump1090 on a computer
  at the same place if possible.
- Sample drops: reads are synchronous 256 KiB bulk transfers; the RTL2832U's FIFO has to
  hold the samples between two reads. Check the demodulator counters (frames per second)
  for gaps, and switch to librtlsdr's asynchronous reads if it drops.
- Which sticks work: at least an RTL-SDR Blog V3 (R820T2) and V4 (R828D), and an ADS-B stick
  with a 1090 MHz filter and LNA. The filter lists every stick librtlsdr knows; trim it if
  some cannot work on a phone.
- Wipe trigger: plugging a stick in with the USB wipe trigger armed (data connection and ADB
  options both on) must not wipe. Reading of the code: `UsbWatchdogReceiver` acts on the
  device-side `USB_STATE` (the phone as a peripheral) and `POWER_CONNECTED`, neither of which
  a stick causes with the phone as host, and `USB_DEVICE_ATTACHED` is not a trigger; no
  exclusion was added.
- Device Integrity: the stick must not be reported. Reading of the code: `UsbThreatClassifier`
  flags only HID (class 3) and mass storage (class 8) devices plugged into the phone; an
  RTL2832U presents vendor-specific interfaces (class 255). Confirm with the real interface
  classes; no exclusion was added.
- Unplug while receiving: the read fails, the state goes back to "No receiver attached", and
  replugging starts receiving again (after permission, which Android may remember only until
  the stick is unplugged).
- Doze / screen off: reads keep running while the service holds its wake lock.
- Battery and heat over half an hour of receiving.
- Recorded I/Q fixture: record a few seconds of real 2 Msps I/Q near traffic (for example
  with `rtl_sdr -f 1090000000 -s 2000000`), add a small cut of it under `app/src/test/` and a
  test that decodes it, as planned for the demodulator.

## What phase 3 left for phase 4

- Aircraft that are also detections (badge on the label and the sheet, detections first in
  the list) were added in phase 4.
- The demo source (`adsb/source/DemoAdsbSource.kt`) centres on the phone's position inside the
  service and builds messages with `CprEncoder`; nothing of it is stored or sent anywhere.

## Known gaps of the decoder core (audit, December 2026)

- Only ADS-B on 1090 MHz is decoded. Aircraft with Mode S but no ADS-B (DF 4/5/11/20/21),
  aircraft on 978 MHz UAT, and rebroadcasts of those on 1090 MHz (DF 18 with a control
  field other than 0: TIS-B, ADS-R) are not seen. Many police and other light aircraft
  and helicopters in the US fall in these groups. The UI must say so.
- No altitude above 50,175 ft (Gillham code not decoded).
- ADS-B is not authenticated. Any valid frame is believed, and a first position is
  accepted anywhere on Earth (no check against the phone's position). Phase 4 rules must
  treat an aircraft detection as an indication.
- The chance of a false frame from noise was not measured on real radio data (30 s of
  synthetic noise gave none).

## Open questions

1. 978 MHz UAT (US general aviation below 18,000 ft) needs a second stick and a different
   decoder. Out of scope for now.
2. Should ChaOS images pre-grant the USB permission for known sticks later, once phase 2 has
   been used with the dialog?
