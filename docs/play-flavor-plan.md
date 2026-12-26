# Google Play flavor: plan

Status: **draft for Max to read. Nothing here is built.** Written 2026-12-11 from the code on
main `f21d7eb` (v0.0.14), Google's policy pages as read that day, and input from the sessions
working on the app core, the WiFi monitor / USB sniffer work, and the UI rework.

Changed since then (2026-12-25): the build uses AGP 8.13.2, Gradle 8.14.9 and Kotlin 2.3.21, `NOTICE.md`
names `play-services-location`, and release APKs carry the Flipper app and ESP32 firmware binaries.
The text below was not rewritten.

Policy text changes often. Every policy statement below has a source link; re-read the linked
page before acting on it. Statements marked *(judgement)* are opinions, not checked facts.

## 1. Answer in one paragraph

The idea of the app (detecting trackers, rogue access points, cell-site simulators, on the
device, nothing uploaded) is allowed on Google Play. The sideload APK as it is built today is
not: it would be stopped at upload by the target API level, and then in review by the
permissions it declares. A separate `play` build that drops what Play does not allow and
argues for what it restricts keeps the detection core, but loses unattended background
operation in its current form unless Google approves background location and the battery
exemption. Whether that trade is worth it is the decision this plan asks for (section 9).

## 2. What blocks the current build

Checked against main `f21d7eb`: `targetSdk 34`, one shared manifest
(`app/src/main/AndroidManifest.xml`) with all 43 `uses-permission` lines for every flavor.

| # | Item in the build | Play rule | Effect |
|---|---|---|---|
| 1 | `targetSdk 34` | New apps and updates must target Android 16 (API 36) since 31 Aug 2026 [1] | Upload refused |
| 2 | Privileged / signature permissions in the shared manifest (`READ_PRIVILEGED_PHONE_STATE`, `MODIFY_PHONE_STATE`, `NETWORK_SETTINGS`, `BLUETOOTH_PRIVILEGED`, `PEERS_MAC_ADDRESS`, `LOCAL_MAC_ADDRESS`, `CONNECTIVITY_INTERNAL`, `WATCH_APPOPS`, `PERSISTENT_ACTIVITY`, `SATELLITE_COMMUNICATION`, `READ_CELL_BROADCASTS`, `START_ACTIVITIES_FROM_BACKGROUND`) | Never granted to a store app; declared-but-unusable sensitive permissions draw review findings *(judgement)* | Must leave the manifest |
| 3 | `ACCESS_BACKGROUND_LOCATION` | Only for core functionality; declaration form, one feature, video of 30 s or less, in-app prominent disclosure with explicit consent [6][7] | Review, can be refused |
| 4 | Foreground service types `location`, `connectedDevice`, `microphone`, `specialUse` on the scanning service, and `dataSync` on WorkManager's foreground service (used for long-running workers) | Each type declared in Play Console and reviewed; microphone type expects recording the user can see [3][4] | Review per type |
| 5 | `USE_EXACT_ALARM` | Alarm, timer and calendar apps only [5] | Must be removed |
| 6 | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and the direct exemption dialog | Prohibited unless Doze or App Standby breaks the core function [5] | Needs justification, can be refused |
| 7 | `QUERY_ALL_PACKAGES` (stalkerware audit) | Allowed where broad visibility is the core, user-facing function, for example antivirus; declaration form [2] | Review |
| 8 | Features that transmit at other people's devices or networks (active probes, WiFi presence check) | Apps that interfere with or access other devices or networks without authorization are not allowed [8] | Must be compiled out |
| 9 | Native libraries (SQLCipher, MediaPipe, LiteRT) | 16 KB page-size compatibility required for updates from 1 Feb 2027 [9] | Must be verified per library |
| 10 | No privacy policy, no data-safety answers | Required for any app requesting sensitive permissions [7] | Must be written |
| 11 | Releases signed with a one-off key | Play needs a stable upload key and Play App Signing | Needs repository secrets only Max can create |
| 12 | `SYSTEM_ALERT_WINDOW` and a full-screen alert described in the app as a "CMAS/WEA-style alert ... like government emergency broadcasts" | Full-screen intent and overlay use is reviewed [3]; imitation of official alerts is a deceptive-behaviour risk *(judgement)* | Restyle, or remove from this build |
| 13 | Self-update from GitHub releases (`REQUEST_INSTALL_PACKAGES`, `app/src/sideload/AndroidManifest.xml`) | Play apps may not update themselves outside Play | Leave it out of the `play` flavor: flag off, no manifest entries |

Not confirmed from Google's own text and therefore open: how a `specialUse` foreground service
must be justified, and how non-SDK (hidden API) reflection in code paths that never run in a
store build is treated by pre-launch checks.

Account requirement outside the code: a personal developer account created after 13 Nov 2023
must run a closed test with at least 12 testers opted in for 14 continuous days before
production access [10].

## 3. Shape of the build

Recommended by the app-core session, checked against `app/build.gradle.kts`:

- A fourth product flavor `play` in the existing `installMode` dimension, next to `sideload`,
  `system`, `oem`, with its own `BuildConfig` flag values and source set. At runtime it behaves
  as sideload (`PrivilegeMode` already branches on what is granted).
- **Move** privileged and signature permissions out of the shared manifest into new
  `app/src/system/` and `app/src/oem/` manifests, leaving the common set in `main`. This is
  preferred over a `tools:node="remove"` list in a play manifest, which goes stale silently when
  someone adds a permission to `main`. It also cleans the sideload APK, where those permissions
  are never granted.
- The scanning service's `foregroundServiceType` needs a per-flavor value; today it is one
  attribute with four types. The separate `dataSync` type belongs to WorkManager's
  `SystemForegroundService`, not to an app service; which workers run in the foreground was
  not checked.
- A distinct `applicationId` for play (for example a `.play` suffix) is recommended: with Play
  App Signing Google holds the signing key, so a Play install and a GitHub APK can never update
  each other anyway, and a shared id would only make that collision confusing.
- Play gets an AAB (`bundleRelease` for this flavor only). System and OEM builds stay APKs
  because they are placed in a system image.

A flag set to false does not remove a manifest permission or a service type. Each compile-out
below is a pair: flag plus manifest change. Nobody has yet verified that the existing flags
leave no dead settings rows when false outside the OEM flavor.

## 4. Feature by feature

"Flag exists" means an `OemFeatureFlags` constant is already there; only the OEM flavor reads
overrides today, the others hard-code values, so `play` would hard-code its own.

| Feature | In a Play build | Mechanism | Note |
|---|---|---|---|
| BLE, WiFi, cellular, GNSS, satellite detection from public APIs | Keep | none | The core |
| Tracker following, correlation, quiet trackers, place baselines | Keep | none | |
| Map (OSMDroid) | Keep | flag exists | Tile downloads go in the data-safety form |
| On-device AI analysis | Keep, Gemini Nano through AICore preferred | flag exists | Downloading a model file is data, not code; a reviewer may still ask [8] |
| OUI database update | Keep or bundle only | new flag | Simplest answer for review is bundle-only |
| ESP32 USB sniffer board | Keep | flag exists; add `uses-feature android.hardware.usb.host required="false"` | Receive-only by design, see section 8. Never run on real hardware |
| Raw-frame WiFi detectors (karma responder, inconsistent AP, long RTS/CTS, hidden-name reveal, probe-request match, Remote ID from frames) | Keep; live only with an ESP32 board plugged in | none | These six need raw frames and do not run on ordinary scan results; the scan-result detectors (evil twin, following network, SSID / OUI matches) are separate and stay |
| Flipper Zero scans | Keep sub-GHz / IR / nRF24 listening; WiFi, BLE and NFC scans only after they are traced (section 8) | flag exists | Needs `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT` or USB host |
| Flipper Zero, transmitting probes and the Active Probes screen | **Remove, at source-set level** | move out of `src/main` | Eleven transmit opcodes and the 11 `ACTIVE` plus 3 `PHYSICAL` catalog entries. The catalog file leaves `src/main` and play gets a passive-only catalog (18 entries), so Flipper listening stays. Some passive names ("Pager Snoops", "MDT Profiler") may still need store wording; their descriptions were not read. See section 8 |
| Bundled Flipper app (FAP) or ESP32 firmware binary | **Do not ship in the APK** | build config | An executable for another device inside a store APK; firmware binaries also link closed vendor radio libraries. `flipper_app/esp32_firmware/` is a second, unrelated ESP32 firmware (Flipper WiFi board) with an active scan mode |
| Ultrasonic detection | Keep as a spot check the user starts while the app is visible; no background microphone | flag exists, plus drop the `microphone` service type | Continuous background listening is the hardest type to get approved |
| Stalkerware audit | Keep if `QUERY_ALL_PACKAGES` is approved, otherwise drop | new flag | The list of apps stays on the device today |
| Emergency wipe ("nuke"): duress PIN, dead man's switch, USB / SIM triggers | Decision for Max (section 9) | flag exists | Wiping the app's own data is probably acceptable; any path that hides the app or shows a decoy must be listed exactly for review *(judgement)* |
| Emergency full-screen popup | Restyle (no siren, no "EMERGENCY ALERT" header) and show it as a heads-up notification, or drop | new flag | `USE_FULL_SCREEN_INTENT` is not declared on main, so today the popup depends on the overlay permission; adding the full-screen permission is not an option for Play (see step 8) |
| Automation broadcasts | Keep, but see finding below | new flag | |
| Tor routing | Keep or drop, low risk either way | flag exists | |
| WiFi presence check / active confirm | **Remove, at source-set level** | move out of `src/main` | Transmits a frame at another device [8] |
| WiFi monitor mode | **Remove, at source-set level** | move out of `src/main` | Needs an OEM image; code and wording are compiled into every flavor today |
| adb shell switch for monitor mode | Already absent | OEM source set | |
| Shannon modem diagnostics, privileged scanners, 2G lockout, direct-boot scan | Remove (need system privileges) | flags exist / flavor | For 2G lockout: flavor or runtime privilege check; a flag was not verified |
| Android Auto UI | Keep or drop; has its own Play review track | flag exists | |

Finding to fix regardless of Play (confirmed by the app-core session): the automation
broadcasts (`com.flockyou.DETECTION` and the others, eight sends in
`service/DetectionProcessor.kt`) are plain `sendBroadcast(intent)` with no receiver permission
and `setPackage(settings.targetPackageOrNull)`. With no target package configured the intent
is implicit and any installed app can receive it. This is a known, opt-in exposure rather than
an unnoticed leak: the feature is off by default, location is added only when a second switch
is on (also off by default), and `data/BroadcastSettings.kt` documents the empty target as the
historical behaviour. When enabled without a target, the payload includes device type and
name, hardware address, SSID, threat level and score, RSSI, timestamp and manufacturer. Fix:
require a target package, or a signature / declared permission, when the feature is enabled.

## 5. What detection loses

From the design of the code, **not measured**. Each line needs a device run before it is
relied on.

| Restriction | Loss |
|---|---|
| No background location | Largest loss. A scan the user starts with the app on screen keeps working (foreground service of type `location`). Every start without the app visible does not: boot start (`RECEIVE_BOOT_COMPLETED` is declared, so this exists today), restart after the process is killed, direct-boot scanning. Those get no BLE or WiFi results on Android 10+, rows have no coordinates, following detection and the map stop. The app would no longer survive a reboot or a kill unattended. |
| No battery-optimisation exemption | Real loss of unknown size. The screen-off and deep-doze results verified on the Pixel 9 Pro XL were with the exemption. Without it, expect scans deferred to maintenance windows on a stationary phone. |
| No `USE_EXACT_ALARM` | Small. Exact alarms are used only to restart a killed service (`ServiceRestartReceiver.kt`). `SCHEDULE_EXACT_ALARM` is already declared and the code already checks `canScheduleExactAlarms` and falls back to inexact alarms and the job, so removing the permission needs no new code. |
| Microphone only while visible | Ultrasonic detection becomes a manual check. Nothing else depends on it. Android 14 already refuses to start a microphone service from the background. |

So there are two honest versions of a Play build:

- **A, "argue for it":** request background location and the battery exemption, with the
  declarations and videos. Keeps unattended operation. Risk: refusal, repeated review rounds.
- **B, "minimum scope":** neither. Passes review far more easily. Protection exists only while
  the user has started a scan since the last reboot or kill; the app must say so plainly.

Recommendation *(judgement)*: submit A, because unattended detection is the core function and
that is exactly the test both rules apply; design the build so B is a configuration change, not
a rewrite, in case A is refused.

## 6. Technical work, in order

1. **After the UI rework merges (v0.1.0).** The settings tree, onboarding and flag checks all
   move in it; starting earlier means doing the work twice. v0.1.0 also renames routes and
   moves settings screens, so any Play-specific screen list has to be written against the
   tree after the rework, not against today's main.
2. **Stable signing key.** Max creates `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
   `KEY_PASSWORD` as repository secrets; the release workflow already uses them when present.
   No agent generates or holds this key. Worth doing now, independent of Play: it makes GitHub
   releases upgradable.
3. **Manifest split** (section 3). Benefits sideload immediately.
4. **Toolchain and target level.** AGP 8.7.3 is a likely blocker for `compileSdk 36`; the
   upgrade pulls Gradle and possibly Kotlin (the repo records Gradle 8.10.2 as the newest that
   Kotlin plugin 2.1.0 supports). Scope this chain first; it is the largest unknown.
5. **Target 35, then 36.** Edge-to-edge is enforced. On main nothing opts in (no
   `enableEdgeToEdge` call). On the UI rework branch the two UI activities (`MainActivity`,
   `EmergencyAlertActivity`) do, and it uses Scaffold insets with Compose BOM 2024.12.01; the
   other two activities in the manifest were not checked. An inset audit is
   needed: bottom sheets, map, keyboard on search, and the full-screen alert activity (shown
   over the lock screen). Foreground-service rules tighten: `dataSync` gets a daily
   time budget and some types cannot be started from `BOOT_COMPLETED`; both the `dataSync`
   service and the boot start need review. Target-36 specifics were not researched.
6. **16 KB page size.** Check each native library in the built APK (`zipalign -c -P 16 -v`, ELF
   load alignment) for SQLCipher 4.12.0, MediaPipe tasks-genai 0.10.24, LiteRT 1.0.1. Old
   MediaPipe / LiteRT builds are the likeliest to fail. Read the existing packaging rule for
   `libsqlcipher.so` before changing packaging.
7. **`play` flavor and one feature-availability source.** Today features are hidden by
   per-site flag checks, in about 40 files under `ui/` on the rework branch (main differs). Add
   one source (flag plus flavor) read by the settings tree, settings search, onboarding, Home
   and navigation, and also by the surfaces outside `ui/`: Android Auto screens, notification
   actions, automation broadcasts and the full-screen alert path. Add a test that a hidden
   feature has no reachable route and no search hit. This step only **hides** features.
   **Removing** the code of the transmitting features (section 8: a separate source set or
   stubs) is a different step and both are needed.
8. **Disclosure and consent.** The reworked onboarding has one screen per permission before the
   system dialog. Still needed: wording that says what is collected, why, how long it is kept
   and that nothing leaves the device; an explicit Agree / Not now step; a disclosure when a
   permission is requested later (some sensor screens go straight to the system dialog today;
   this is new work, not a reuse of the onboarding screens); a separate background-location
   disclosure using Google's required wording [6]; a privacy-policy entry in Settings > About.
   Full-screen alerts: the app calls `setFullScreenIntent`
   (`service/DetectionAlertNotifications.kt`) but main does not declare
   `USE_FULL_SCREEN_INTENT`, so that path cannot be granted today and the notification falls
   back to heads-up. On Android 14+ Play allows that permission by default only for calling and
   alarm apps [3], so the Play build should keep it undeclared, drop `SYSTEM_ALERT_WINDOW`, and
   rely on the heads-up fallback.
9. **Store wording as a string / flavor overlay, not code forks.** "Nuke" to "Emergency wipe",
   "Paranoid" to "Maximum", "Hacking tools" to "Security testing tools"; "indicators of" language
   for IMSI-catcher claims. Restyle the full-screen alert so it cannot be mistaken for a
   government or wireless emergency alert: no siren, no "EMERGENCY ALERT" header, app branding
   and the threat colour. Screenshots from test-mode data need a dedicated scenario or a way to
   hide the `[TEST_MODE]` markers and test banners, or the store images show debug UI.
10. **Privacy policy and data-safety form.** Location, device identifiers of nearby devices,
    audio and the installed-app list all count as collected and processed on device. The policy
    must say whose devices are logged and why. A reviewer can read a tracker log as a
    surveillance tool; the listing has to make the defensive purpose obvious.
11. **Play Console.** Account, declarations (background location, each foreground service type,
    `QUERY_ALL_PACKAGES`, battery exemption), videos, closed test with 12 testers for 14 days.

## 7. Licence

The repository is GPL-3.0-or-later. None of the contributing sessions gave a legal view; these
are observations from published licences, not from reading each dependency's licence file.

- Distribution on Play: no conflict known; the listing or About screen should link the exact
  source of the shipped build.
- Apache-2.0, MIT and BSD-style dependencies (AndroidX, Hilt, OSMDroid, MediaPipe, LiteRT,
  OkHttp, Okio, Gson, Guava, usb-serial-for-android, SQLCipher community) are GPL-3 compatible.
- **Not compatible on paper:** proprietary Google Play services and ML Kit artifacts linked
  into the app, at least `com.google.android.gms:play-services-location` and
  `com.google.mlkit:genai-prompt`; `kotlinx-coroutines-play-services` pulls in Play services
  base / tasks as well. The dependency tree was not resolved. Max as
  copyright holder can ship anyway or add a linking exception; outside contributions under
  GPL-3 would complicate that. `NOTICE.md` already names ML Kit GenAI / AICore as not free
  software; it does not mention play-services-location (21.1.0). Replacing is cheap for
  location (`service/LocationUpdatesController.kt` already falls back to the platform
  `LocationManager`) and a real loss only for Gemini Nano (genai-prompt 1.0.0-alpha1).
  Decision for Max.

## 8. What transmits and what only receives

From the monitor / USB sniffer session, by reading main `f21d7eb`; nothing was built or run.

| Component | Direction | In `src/main` for every flavor today |
|---|---|---|
| The phone's own WiFi and BLE scans | Ordinary platform behaviour: WiFi scans send probe requests, the BLE scanner may active-scan. Every scanner app does this. Which BLE scan settings the app requests was not checked | yes |
| ESP32 USB sniffer board (`esp32_sniffer/`): WiFi frames, BLE adverts, 802.15.4 count, CC1101 / nRF24 energy | Receive-only by design. The host sends only HELLO / START / STOP / PING over the cable; the app refuses a board whose HELLO does not report `tx=0`; BLE scanning is passive (`cap_ble.c`); CI greps the firmware source for transmit API calls (`esp32_sniffer/tools/check_rx_only.py`), which is a source check, not proof | yes |
| Flipper Zero scans | Sub-GHz, IR and nRF24 listening are receive-only by nature. **Not traced:** the WiFi scan mode and BLE scan type sent to the Flipper (its WiFi-board firmware in `flipper_app/esp32_firmware/` supports passive, active and monitor modes); an NFC scan polls, which energizes a field. Needs a pass over `flipper_app/` before any submission | yes |
| Flipper Zero transmit opcodes, `FlipperProtocol.kt` 0x0E to 0x18: `MSG_LF_PROBE_TX` (125 kHz TPMS wake), `MSG_IR_STROBE_TX` (traffic-signal preemption strobe), `MSG_WIFI_PROBE_TX`, `MSG_BLE_ACTIVE_SCAN`, `MSG_ZIGBEE_BEACON_TX`, `MSG_GPIO_PULSE_TX` (inductive-loop spoof), `MSG_SUBGHZ_REPLAY_TX`, `MSG_WIEGAND_REPLAY_TX`, `MSG_MAGSPOOF_TX`, `MSG_IBUTTON_EMULATE`, `MSG_NRF24_INJECT_TX` | **Transmit** | yes, behind the active-probe authorization; the firmware refuses them unless armed |
| WiFi presence check (one GAS frame through the OEM daemon) | **Transmit** | yes, gated by `WIFI_MONITOR_ENABLED`; it is also an entry in the probe catalog |
| WiFi monitor mode capture | Receive-only, but needs an OEM image | yes, gated by the same flag |
| adb shell receiver | n/a | no, OEM source set only |

The probe catalog (`ProbeCatalog` in `scanner/probes/ProbeConfig.kt`) has, by a grep
count, 18 entries typed `PASSIVE` (listening only, for example TPMS listener, Drone ID, pager),
11 typed `ACTIVE` (blueforce_handshake, honey_potter, opticom_verifier, tire_kicker, zigbee_knocker,
ghost_car, optical_bridge, sleep_denial, magspoof, mousejacker, wifi_presence_check) and 3
typed `PHYSICAL` (wire_tap, replay_injector, master_key). Two of the `PHYSICAL` ones,
replay_injector (card-reader replay "to bypass reader auth") and master_key (iButton
emulation), transmit or emulate; removing probes by filtering on the `ACTIVE` type would leave
them in. Which opcode optical_bridge (utility-meter IR port) uses was not found. Opcodes
outside 0x0E to 0x18 do not emit by their names; that was not verified.

Caveats: `tx=0` is the board's own claim, and third-party firmware could lie about it. The
receive-only statement covers `esp32_sniffer/` only, not the unrelated Flipper WiFi-board
firmware in `flipper_app/esp32_firmware/`. The flags are compile-time constants, so a release
build probably strips the dead branches, but no release APK has been inspected; assume the
classes, names and descriptions ("Sleep Denial", "MouseJacker", "Tire Kicker", "Opticom
Verifier", "Ghost Car", "Honey-Potter", "Replay Injector", "Master Key") are present. For Play
they have to be absent: remove by source set and explicit list (or give play a no-op stub). A
flag alone is not enough, and the wording by itself would be a review problem.

## 9. Decisions for Max

1. Do it at all, or use F-Droid / a self-hosted F-Droid repository / Obtainium instead?
   A self-hosted
   repository or Obtainium needs only the stable signing key (step 2) and none of sections 3
   to 6. F-Droid's official repository builds from source itself and is understood not to
   accept proprietary Google dependencies, so it would need a build without the SDKs of
   section 7 (to verify against F-Droid's inclusion policy).
2. Version A or B of section 5.
3. Emergency wipe in the Play build: keep (and describe every trigger to the reviewer) or leave
   out.
4. Developer account: personal (closed-test rule, your name on the listing) or organisation
   (needs a D-U-N-S number).
5. Separate `applicationId` for Play: yes (recommended) or no.
6. The proprietary Google SDKs under a GPL-3 licence (section 7): ship as is, add a linking
   exception, or replace them.

## Sources

1. Target API level requirements: https://support.google.com/googleplay/android-developer/answer/11926878
2. QUERY_ALL_PACKAGES: https://support.google.com/googleplay/android-developer/answer/10158779
3. Foreground service and full-screen intent requirements: https://support.google.com/googleplay/android-developer/answer/13392821
4. Foreground service types: https://developer.android.com/develop/background-work/services/fgs/service-types
5. Exact alarms: https://developer.android.com/about/versions/14/changes/schedule-exact-alarms ; Doze and App Standby: https://developer.android.com/training/monitoring-device-state/doze-standby
6. Location in the background: https://support.google.com/googleplay/android-developer/answer/9799150
7. Prominent disclosure and consent: https://support.google.com/googleplay/android-developer/answer/11150561 ; User Data: https://support.google.com/googleplay/android-developer/answer/10144311
8. Device and Network Abuse: https://support.google.com/googleplay/android-developer/answer/16559646
9. 16 KB page sizes: https://developer.android.com/guide/practices/page-sizes
10. Closed testing for new personal accounts: https://support.google.com/googleplay/android-developer/answer/14151465
