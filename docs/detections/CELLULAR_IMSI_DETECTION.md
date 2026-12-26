# IMSI Catcher / Cell-Site Simulator Detection System

> Comprehensive documentation for Flock-You's cellular network anomaly detection system designed to identify IMSI catchers (StingRay), cell-site simulators, and other cellular surveillance equipment.

---

## Table of Contents

1. [Overview](#1-overview)
2. [Detection Methods](#2-detection-methods)
3. [Known Device Signatures](#3-known-device-signatures)
4. [Threat Scoring System](#4-threat-scoring-system)
5. [Real-World Sources](#5-real-world-sources)
6. [Runbook: Responding to Detections](#6-runbook-responding-to-detections)
7. [Known Limitations](#7-known-limitations)
8. [Technical Reference](#8-technical-reference)
9. [Legal Context](#9-legal-context)
10. [Changelog](#10-changelog)

---

## 1. Overview

### What is an IMSI Catcher?

An **IMSI catcher** (International Mobile Subscriber Identity catcher), also known as a **cell-site simulator** or by the brand name **StingRay**, is a surveillance device that masquerades as a legitimate cell tower. When a mobile phone connects to an IMSI catcher, the device can:

- **Collect the phone's IMSI** (permanent subscriber identity)
- **Track the phone's location** in real-time
- **Intercept communications** (calls, SMS) by forcing a downgrade to 2G
- **Inject content** such as fake emergency alerts
- **Deny service** to targeted devices

### IMSI Catcher Attack Flow

The following diagram illustrates how an IMSI catcher attack typically unfolds:

```mermaid
sequenceDiagram
    autonumber
    participant Phone as Victim's Phone
    participant IMSI as IMSI Catcher<br/>(Fake Tower)
    participant Real as Legitimate<br/>Cell Tower
    participant Attacker as Attacker/Operator

    Note over Phone,Real: Normal Operation
    Phone->>Real: Connected via 4G/5G (encrypted)

    Note over IMSI: IMSI Catcher Activated
    IMSI->>Phone: Broadcast strong signal<br/>(-50 to -60 dBm)

    Note over Phone,IMSI: Attack Begins
    Phone->>IMSI: Phone connects to<br/>stronger "tower"
    IMSI->>Phone: Request IMSI/IMEI
    Phone->>IMSI: Sends IMSI + IMEI
    IMSI->>Attacker: IMSI captured!<br/>Identity revealed

    Note over IMSI: Encryption Downgrade
    IMSI->>Phone: Force downgrade to 2G<br/>(A5/1 or A5/0 cipher)
    Phone->>IMSI: Accepts 2G connection

    Note over Phone,Attacker: Active Interception
    Phone->>IMSI: Voice call (weak encryption)
    IMSI->>Attacker: Decrypted call audio
    Phone->>IMSI: SMS message
    IMSI->>Attacker: SMS content captured

    Note over IMSI,Real: Optional: Forward to Real Network
    IMSI-->>Real: Relay connection<br/>(man-in-the-middle)
```

### Why Detection Matters

IMSI catchers exploit a fundamental vulnerability in cellular networks: **phones cannot verify the authenticity of cell towers**. This one-way authentication (tower verifies phone, but phone does not verify tower) means any device broadcasting as a cell tower will be trusted by nearby phones.

While IMSI catchers are used by law enforcement agencies, they also:

- Collect data from **all phones in range**, not just targets
- May be used **without proper warrants** in some jurisdictions
- Are increasingly available to **foreign intelligence services** and **criminals**
- Create **security vulnerabilities** that can be exploited by malicious actors

### Network Generation Security Comparison

Understanding the security differences between cellular generations is crucial for understanding why encryption downgrade attacks are so dangerous:

```mermaid
flowchart LR
    subgraph 2G ["2G (GSM)"]
        direction TB
        2G_AUTH["One-way Auth<br/>Tower NOT verified"]
        2G_ENC["A5/1 Cipher<br/>Crackable in real-time"]
        2G_VULN["HIGHLY VULNERABLE"]
        style 2G_VULN fill:#ff4444,color:#fff
    end

    subgraph 3G ["3G (UMTS)"]
        direction TB
        3G_AUTH["Mutual Auth<br/>Better verification"]
        3G_ENC["KASUMI Cipher<br/>Known weaknesses"]
        3G_VULN["MODERATE RISK"]
        style 3G_VULN fill:#ffaa00,color:#000
    end

    subgraph 4G ["4G (LTE)"]
        direction TB
        4G_AUTH["Mutual Auth<br/>Strong verification"]
        4G_ENC["128-bit AES/SNOW/ZUC<br/>Strong encryption"]
        4G_VULN["LOW RISK*"]
        style 4G_VULN fill:#88cc00,color:#000
    end

    subgraph 5G ["5G (NR)"]
        direction TB
        5G_AUTH["Strong Auth<br/>SUPI encryption"]
        5G_ENC["128-bit + SUCI<br/>Identity protected"]
        5G_VULN["BEST PROTECTION"]
        style 5G_VULN fill:#00aa00,color:#fff
    end

    2G --> 3G --> 4G --> 5G
```

| Generation | Authentication | Encryption | IMSI Protection | Vulnerability Level |
|:----------:|:--------------:|:----------:|:---------------:|:-------------------:|
| **2G** | One-way (tower not verified) | A5/1 (crackable) | None | **CRITICAL** |
| **3G** | Mutual authentication | KASUMI (weak) | None | **HIGH** |
| **4G** | Mutual authentication | 128-bit (AES, SNOW 3G, ZUC) | None (IMSI sent) | **MEDIUM** |
| **5G** | Strong mutual auth | 128-bit + SUCI | SUPI encrypted | **LOW** |

> **Note:** Even 4G/5G phones can be forced to connect via 2G, negating their security benefits. On a sideload or system install the app sees only the radio generation, never the cipher in use; section 2.1 explains what it reports.

### Brief History

```mermaid
gantt
    title IMSI Catcher Technology Timeline
    dateFormat  YYYY
    axisFormat  %Y

    section Development
    First IMSI catchers developed    :1993, 1998
    Harris StingRay sales begin      :2003, 2005

    section Public Awareness
    Snowden revelations              :milestone, 2013, 0d
    ACLU tracking begins             :2014, 2016

    section Legal Developments
    DOJ warrant policy               :milestone, 2015, 0d
    State v. Andrews                 :milestone, 2017, 0d
    US v. Carpenter (SCOTUS)         :milestone, 2018, 0d

    section Technology
    Foreign IMSI catchers at WH      :milestone, 2017, 0d
    5G SUPI protection               :2020, 2024
```

| Year | Event |
|------|-------|
| 1990s | First IMSI catchers developed for law enforcement |
| 2003 | Harris Corporation begins selling StingRay to US agencies |
| 2013 | Edward Snowden revelations increase public awareness |
| 2014 | ACLU begins tracking StingRay use by police departments |
| 2015 | US DOJ announces warrant requirement policy |
| 2016 | Research reveals widespread use by local police |
| 2017 | DHS confirms foreign IMSI catchers detected near White House |
| 2018 | US v. Carpenter establishes cell location data requires warrant |
| 2020+ | 5G introduces SUPI encryption to protect subscriber identity |

---

## 2. Detection Methods

Flock-You implements multiple detection methods based on documented IMSI catcher behavior. Each method has a **base score** that contributes to the overall IMSI catcher likelihood score.

**What a stock phone can measure.** Through the public telephony APIs the app sees the radio technology (2G/3G/4G/5G), the serving cell's identity (MCC-MNC, LAC/TAC, cell ID, PCI/PSC, channel number), a signal level, the neighbour cell list and, on LTE/GSM, a timing advance. It can **not** read the cipher in use on a sideload or system install. A "downgrade" in sections 2.1-2.8 is therefore a change of radio generation, worded "downgraded to 2G (cipher unknown)". Only the privileged modem sources (sections 2.9-2.10) see ciphers or signalling.

**Where the code lives:** `service/CellularMonitor.kt` holds the constants, enums and lifecycle. The side-effect-free rules (radio generation, downgrade, signal comparison, IMSI score, score floors, severity) are in `service/CellularScoring.kt`. The rest is split into extension files: `CellularMonitorAnalysis.kt` (`analyzeForAnomaliesImproved`: type choice, floors, caps, anomaly reporting), `CellularMonitorScoring.kt` (analysis building, movement), `CellularMonitorCellInfo.kt` and `CellularMonitorCellInfoReport.kt` (reading the cell list), `CellularMonitorPolling.kt` (cell info requests), `CellularMonitorSubscriptions.kt` (one watcher per SIM), `CellularMonitorTrust.kt` and `CellularMonitorRestore.kt` (cell trust, baseline gate), `CellularMonitorRadioWatch.kt` + `CellularNeighbourWatch.kt` (section 2.11), `CellularMonitorNeighbourhood.kt` + `CellularNeighbourhoodWatch.kt` (section 2.12), `CellularTwoGGuidance.kt` (section 2.1), `CellularMonitorDescriptions.kt`, `CellularMonitorPersistence.kt`, `CellularMonitorSnapshots.kt` and `CellularMonitorSupport.kt` (threshold sliders). Anomalies become detections in `detection/handler/CellularDetectionHandler.kt` (+ `CellularDetectionContext.kt`, `CellularDetectionHandlerDescriptions.kt`, `CellularDetectionPolicy.kt`). Privileged sources are in `service/telephony/` and `shannon/` (sections 2.9-2.10). Code excerpts below marked "From CellularMonitor.kt" may live in one of these extension files.

**Two scores are involved.** (1) The per-event *behaviour score* (`totalScore` in `analyzeForAnomaliesImproved`) is built from the base scores and modifiers listed in sections 2.1-2.8. (2) The *IMSI catcher likelihood score* (0-100, section 4.1) is computed from the cell analysis. For everything except suspicious network IDs and downgrades to 2G, the reported score is the highest of `imsiScore`, `imsiScore + totalScore / 3` (capped at 100) and the corroboration floor (section 4.1); the weak rules of sections 2.11-2.12 then add their points, capped below HIGH when nothing else was found. An anomaly is raised at 30 or above, a timeline-only note is written at 15-29, and nothing is recorded below 15. Severity always follows the reported score (section 4.3).

### Detection Decision Flowchart

The following flowchart is a simplified view of how Flock-You evaluates potential IMSI catcher activity (exact point values are in sections 2.1-2.8 and 4.1):

```mermaid
flowchart TD
    START([Cell Change Detected]) --> CHECK_STAT{User<br/>Stationary?}

    CHECK_STAT -->|Yes| STAT_SCORE[+"15 points<br/>Stationary cell change"]
    CHECK_STAT -->|No| CHECK_SPEED{Movement<br/>Speed?}

    STAT_SCORE --> CHECK_ENC

    CHECK_SPEED -->|Normal| CHECK_ENC{Downgraded<br/>to 2G?}
    CHECK_SPEED -->|Impossible| IMP_SCORE[+"15 points<br/>Impossible movement"]

    IMP_SCORE --> CHECK_ENC

    CHECK_ENC -->|3G/4G/5G to 2G| ENC_SCORE[+"60 points<br/>Downgrade to 2G, cipher unknown<br/>never below 50"]
    CHECK_ENC -->|No| CHECK_MCC

    ENC_SCORE --> CHECK_MCC{MCC-MNC<br/>Suspicious?}

    CHECK_MCC -->|Test/Invalid| MCC_SCORE["Score raised to 90<br/>Suspicious network ID"]
    CHECK_MCC -->|Valid| CHECK_LAC

    MCC_SCORE --> CHECK_LAC{LAC 0-10 or<br/>TAC 0-5?}

    CHECK_LAC -->|Yes| LAC_SCORE[+"25 / 20 points<br/>Test-equipment area code"]
    CHECK_LAC -->|No| CHECK_SIGNAL

    LAC_SCORE --> CHECK_SIGNAL{Signal<br/>Spike?}

    CHECK_SIGNAL -->|> 25 dB, same technology| SIG_SCORE[+"15 points<br/>Signal spike"]
    CHECK_SIGNAL -->|Normal| CHECK_TRUST

    SIG_SCORE --> CHECK_TRUST{Cell<br/>Trusted?}

    CHECK_TRUST -->|Trust < 30%| TRUST_SCORE[+"10 points<br/>Unknown cell"]
    CHECK_TRUST -->|Trusted| CALC

    TRUST_SCORE --> CALC[Calculate Total Score]
    CHECK_TRUST -->|Trusted| CALC

    CALC --> SEVERITY{Determine<br/>Severity}

    SEVERITY -->|90-100| CRIT([CRITICAL])
    SEVERITY -->|70-89| HIGH([HIGH])
    SEVERITY -->|50-69| MED([MEDIUM])
    SEVERITY -->|30-49| LOW([LOW])
    SEVERITY -->|0-29| INFO([INFO])

    style CRIT fill:#cc0000,color:#fff
    style HIGH fill:#ff4400,color:#fff
    style MED fill:#ffaa00,color:#000
    style LOW fill:#88cc00,color:#000
    style INFO fill:#0088cc,color:#fff
```

### 2.1 Encryption Downgrade Detection (Downgrade to 2G)

**Detection Method:** `CELL_ENCRYPTION_DOWNGRADE` (anomaly `ENCRYPTION_DOWNGRADE`, shown as "Downgraded to 2G (cipher unknown)"; settings pattern "Downgrade to 2G")
**Base Score:** 60 points

**What it detects:** The serving cell's radio generation dropped from 3G/4G/5G to 2G. The name is historic: the app cannot see which cipher the 2G link uses, so the report says "downgraded to 2G (cipher unknown)" and never "encryption downgrade detected". A null or broken cipher is only reported by the privileged modem sources (sections 2.9-2.10).

**Why it matters:**
- 2G uses **one-way authentication** (phone cannot verify tower)
- 2G encryption (A5/1) can be **cracked in real-time** with commodity hardware, and the network can switch it off
- Forcing phones to 2G is a common IMSI catcher technique; it also happens where only 2G coverage is left

```kotlin
// From CellularScoring.kt
/** A step from 3G/4G/5G down to 2G. Unknown generations never count. */
fun isDowngradeTo2g(previousNetworkType: Int, currentNetworkType: Int): Boolean =
    generation(previousNetworkType) >= 3 && generation(currentNetworkType) == 2
```

`analyzeForAnomaliesImproved` checks this right after the suspicious network ID, and evaluates it even during the global anomaly cooldown (the transition is seen only once). It has no per-type limit in the monitor (section 7.4). A repeated change to the same 2G cell within 24 hours refreshes the existing report instead of raising a new one, unless it comes with another radio channel, a new sign or a higher level (`DowngradeReports`, `service/CellularDowngradeReports.kt`).

**Score.** The reported score is the IMSI catcher score (section 4.1) plus the points of any place-based rule that already holds (section 2.12), never below 50 (`CellularScoring.downgradeScore`, `DOWNGRADE_SCORE_FLOOR`). A downgrade to 2G is therefore always at least MEDIUM and is stored as a detection. The downgrade itself scores 60 (30 for the step, 25 for being on 2G, 5 for the generation change: MEDIUM); onto a cell with trust below 30% it scores 75, and 85 while standing still (HIGH). CRITICAL needs a further indicator: a test-equipment area code or cell ID, impossible movement, a network change or a place-based rule that already holds. A very strong signal does not count on 2G (GSM and CDMA have no such threshold, section 2.5), and a signal spike only within the CDMA family.

**Additional factors** (behaviour score; they set the report's confidence, section 4.5):
- Downgrade with a same-technology signal spike: +15 points
- Downgrade to an unknown tower (trust below 30%): +10 points
- Downgrade while stationary or walking (only with a fresh location fix): +15 points
- Impossible movement speed: +20 points
- High IMSI catcher signature (>=70%): +30 points
- Moderate IMSI catcher signature (>=50%): +15 points
- Neighbour list collapse / timing advance near zero (section 2.11) and place-based rules (section 2.12) that hold: their points

**2G setting guidance (`CellularTwoGGuidance.kt`).** Every downgrade report carries a short text about the system "Allow 2G" switch (Android 12+). Its state is readable only by privileged installs (system / OEM, Android 13+); there the text says whether 2G is allowed for the default data SIM. A sideload install is told where the switch is (Settings > Network & internet > SIMs > Allow 2G) and that the app cannot read its position; below Android 12 it is advised to pick a network type without 2G. Where the opt-in 2G lockout exists (section 2.9) the text mentions it.

### 2.2 Suspicious Network Parameters (MCC-MNC)

**Detection Method:** `CELL_SUSPICIOUS_NETWORK`
**Base Score:** 90 points

**What it detects:** Connection to networks using test, invalid, or reserved MCC-MNC codes.

**Suspicious MCC-MNC codes flagged:**

```kotlin
// From CellularMonitor.kt
internal val SUSPICIOUS_MCC_MNC = setOf(
    // ITU Test Networks (commonly used by IMSI catchers)
    "001-01", "001-00", "001-02", "001-001",
    // Reserved test networks
    "999-99", "999-01", "999-00",
    // Invalid codes
    "000-00", "000-01",
    // Additional test codes
    "002-01", "002-02",
    // MCC 901 is NOT here: see below
)
```

**Why this is critical:** These are test, reserved or invalid codes that a public terrestrial serving cell should not carry. Seeing one is a strong indicator of surveillance equipment or a misconfigured test system.

**Always CRITICAL.** The IMSI score has no term for a test network ID, so `analyzeForAnomaliesImproved` raises the score of this report to at least 90 (`suspiciousNetworkScore` in `CellularMonitorAnalysis.kt`, floor `IMSI_CRITICAL_THRESHOLD`). A test network ID is therefore reported and stored at CRITICAL whatever the other indicators say, and no further checks run on that snapshot.

**Once per camp** (`CampedTestNetworkReports` in `service/CellularEvidence.kt`). While the phone stays on the cell, the report is not repeated on every snapshot: a re-sighting at most once a minute updates the stored row without a new alert. A new report (and alert) follows only when the phone was away from the cell for 2 minutes and came back, or after 6 hours.

**MCC 901 is evidence, not proof.** 901 is the shared international range of ITU-T E.212 (real satellite, maritime, in-flight and global IoT operators), so it is not in the list above. A land cell announcing it counts as one corroborating indicator (`CellularScoring.isSharedInternationalMcc`, fact `UNUSUAL_NETWORK`, +20 in the behaviour score); it starts a report of its own once per cell and afterwards only joins reports something else started.

### 2.3 LAC/TAC Anomaly Detection

**Detection Method:** `CELL_LAC_TAC_ANOMALY`
**Base Score:** 20 points

**What it detects:** Location Area Code (2G/3G) or Tracking Area Code (4G/5G) changes without an actual cell tower change.

**Suspicious LAC values (StingRay signature):**

```kotlin
// From CellularMonitor.kt
internal val SUSPICIOUS_LAC_VALUES = setOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
internal val SUSPICIOUS_TAC_VALUES = setOf(0, 1, 2, 3, 4, 5)
```

**Scoring:**
- LAC/TAC changed while the cell ID stayed the same (both area values non-zero, `CellularScoring.isLacTacAnomaly`): base 20 points in the behaviour score, +10 in the IMSI catcher score, and one corroborating indicator (section 4.1)
- LAC value in suspicious range (0-10): +25 points in the IMSI catcher score
- TAC value in suspicious range (0-5): +20 points in the IMSI catcher score
- A suspicious LAC/TAC or cell ID (section 2.4) on an untrusted cell also counts as one corroborating indicator when the report has other findings

**Why it matters:** Very low area codes are typical of hand-configured test equipment, and low LAC values (LAC 1 in particular) are reported for StingRay-type devices. The app treats them as score terms; it does not identify a device model from them.

### 2.4 Cell ID Pattern Analysis

**Detection Method:** Part of multiple detection methods
**Variable scoring**

**What it detects:** Suspicious patterns in Cell ID values that may indicate test or fake towers.

```kotlin
// From CellularMonitor.kt
internal fun isSuspiciousCellIdPattern(cellId: Long?): Boolean {
    if (cellId == null) return false

    // Very low cell IDs are suspicious
    if (cellId in 1..100) return true

    // Round numbers (divisible by 1000 or 10000)
    if (cellId % 10000L == 0L && cellId > 0) return true
    if (cellId % 1000L == 0L && cellId < 100000L && cellId > 0) return true

    // Check for repeated digits (11111, 22222, etc.)
    val str = cellId.toString()
    if (str.length >= 4 && str.all { it == str[0] }) return true

    // Check for sequential (12345, 54321)
    if (str.length >= 5) {
        val ascending = str.zipWithNext().all { (a, b) -> b.code == a.code + 1 }
        val descending = str.zipWithNext().all { (a, b) -> b.code == a.code - 1 }
        if (ascending || descending) return true
    }

    return false
}
```

**Scoring:**
- Suspicious cell ID pattern detected: +15 points in the IMSI catcher score

### 2.5 Signal Strength Anomalies

**Detection Method:** `CELL_SIGNAL_ANOMALY`
**Base Score:** 15 points

**What it detects:** Sudden, unusual increases in signal strength.

**Thresholds:**

```kotlin
// From CellularMonitor.kt
internal const val SIGNAL_SPIKE_THRESHOLD = 25 // dBm
internal const val SIGNAL_SPIKE_TIME_WINDOW = 5_000L // 5 seconds
```

"Unusually strong" is judged per technology (`CellularScoring.unusuallyStrongThresholdDbm`), because the platform's dBm values measure different quantities: LTE / NR RSRP -55 dBm or stronger, UMTS / TD-SCDMA RSCP -45 dBm or stronger. GSM and CDMA RSSI have no threshold: GSM reports at most -51 dBm, which any phone near a mast reaches, so a strong 2G signal scores nothing (a rural 2G fallback next to a mast used to score CRITICAL from it).

A spike is an increase of more than 25 dB between two snapshots taken less than 5 seconds apart. Only levels of the same kind are compared (`CellularScoring.comparableSignalDelta`): GSM RSSI, CDMA RSSI, UMTS RSCP or LTE/NR RSRP. RSRP reads some 20-30 dB below RSSI for the same link, so a change of technology (for example 4G to 2G) is never a spike. The 25 dB is the default: the "Signal Spike Threshold" slider in Detection Settings moves it by the same number of dB (`CellularMonitor.applyThresholds`, `ThresholdMapping.cellular`, limited to 5-60).

**Why it matters:**
- IMSI catchers broadcast **strong signals** to attract nearby phones
- **DRTbox** (airplane-mounted) often produces -50 dBm or stronger
- Close-proximity ground-based IMSI catchers also exhibit very strong signals

**Additional scoring:**
- Signal spike: base 15 points in the behaviour score and one corroborating indicator; with a cell change, +15 more
- Unusually strong signal for its technology (see above): +20 points in the IMSI catcher score
- The same from a tower with trust below 30%: +15 points in the IMSI catcher score
- A signal spike, an unusually strong untrusted cell and LTE timing advance near zero all measure distance to the antenna, so together they are one corroborating indicator (`PROXIMITY`)

### 2.6 Stationary Cell Change Patterns

**Detection Method:** `CELL_TOWER_CHANGE` (anomaly types `STATIONARY_CELL_CHANGE` and `CELL_TOWER_CHANGE`; settings pattern "Unknown Cell Tower", on by default)
**Base Score:** 15 points (stationary) / 10 points (general)

**What it detects:** A change to an untrusted cell while the user is not moving, and a cell change at an impossible movement speed (reported as `CELL_TOWER_CHANGE`). There is no separate "Cell ID Change" pattern any more; both rules are switched by "Unknown Cell Tower".

**Movement classification:**

```kotlin
// From CellularMonitor.kt
enum class MovementType(val displayName: String, val maxSpeedKmh: Double) {
    STATIONARY("Stationary", 1.0),
    WALKING("Walking", 7.0),
    RUNNING("Running", 20.0),
    CYCLING("Cycling", 40.0),
    VEHICLE("Vehicle", 150.0),
    HIGH_SPEED_VEHICLE("High-Speed Vehicle", 350.0),
    IMPOSSIBLE("Impossible/Teleport", Double.MAX_VALUE)
}
```

**Pattern analysis heuristics:**

```kotlin
// From CellularMonitor.kt
private val stationaryChangeWindowMs = 300_000L // 5 minute window
private val quickReturnThresholdMs = 60_000L    // 1 minute quick return

// Pattern types:
// - Quick return to original cell = likely network optimization (NOT suspicious)
// - Oscillating between 2-3 cells = likely edge-of-coverage (less suspicious)
// - Multiple unique cells = more suspicious
// - Sustained change to unknown cell = most suspicious
```

**Scoring modifiers:**
- 3+ cell changes in 5 minutes while stationary: +25 points
- 2 cell changes while stationary: +10 points
- Oscillating between same cells: -10 points (reduces suspicion)
- Quick return to original cell: No additional score (likely benign)
- Cell never seen before (trust 0%) and not in a familiar area: +15 points
- Same-carrier 5G-to-5G handoff: -5 points
- Impossible movement speed: +25 points (+30 when the user is moving)

"Stationary" here means the movement type is Stationary or Walking and a location fix newer than 30 seconds backs it up, with a speed measured between two different fixes; without that the user is not treated as stationary. The stationary scoring applies only when the new cell is untrusted (trust below 60%), and counts as one corroborating indicator (section 4.1). A same-carrier 5G handoff is not reported at all on carriers with aggressive handoffs (T-Mobile, Metro, Sprint) or when the IMSI catcher score is below 40.

### 2.7 Rapid Cell Switching

**Detection Method:** `CELL_RAPID_SWITCHING`
**Base Score:** 20 points

**What it detects:** Abnormally frequent tower switching.

**Thresholds:**

```kotlin
// From CellularMonitor.kt
internal const val RAPID_SWITCH_COUNT_WALKING = 5  // per minute while stationary
internal const val RAPID_SWITCH_COUNT_DRIVING = 12 // per minute while moving
```

The count must exceed the threshold (more than 5, or more than 12, cell changes in the last 60 seconds). When movement is unknown the stricter stationary threshold is used.

These are the values with the sliders at their defaults. The "Rapid Switch (Stationary)" and "Rapid Switch (Moving)" sliders in Settings > Protection > Cellular (`CellularThresholds`, defaults 3 while stationary and 8 while moving) scale the built-in 5 and 12 proportionally through `ThresholdMapping.cellular` (`CellularMonitor.applyThresholds`): the slider defaults map onto 5 and 12, they are not the limits themselves.

**Scoring:**
- Exceeds threshold: base 20 points in the behaviour score
- Exceeds threshold while stationary: +25 additional points and one corroborating indicator

Reports for the same cell within 5 minutes update one row; a more severe one gets its own (`RapidSwitchEpisodes`).

### 2.8 Unknown Cell in Familiar Area

**Detection Method:** Part of `CELL_TOWER_CHANGE` (anomaly `UNKNOWN_CELL_FAMILIAR_AREA`, settings pattern "Unknown Cell Tower")
**Base Score:** 25 points

**What it detects:** A cell that is not yet trusted (trust below 60%) in a familiar area. An area is familiar when at least 2 trusted cells have been recorded within the location radius. The finding raises a report of its own once per visit to the cell; after that it only adds to a report that something else started.

**Trust calculation:**

```kotlin
// From CellularMonitor.kt
internal const val TRUSTED_CELL_THRESHOLD = 5 // Seen 5+ times = trusted
internal const val TRUSTED_CELL_RECOUNT_INTERVAL_MS = 10 * 60_000L // one counted sighting per 10 min
internal const val TRUSTED_CELL_MIN_AGE_MS = 24 * 60 * 60_000L     // first seen at least a day ago
internal const val TRUSTED_CELL_LOCATION_RADIUS = 0.002 // ~200m

// Cell Trust Score calculation (CellTrust.score, CellularMonitorRestore.kt):
// never seen                                   -> 0%
// below the threshold: 2+ sightings -> 30%, 1  -> 10%
// threshold reached, first seen < 24 h ago     -> 30%
// seenCount >= 20 -> 100%, >= 10 -> 80%, else -> 60% (trusted from 60%)
```

- **What a sighting is.** At most one sighting per 10 minutes counts toward trust, whether the phone arrived on the cell or stayed on it (`CellTrust.sightingDue`), and a cell needs 5 counted sightings **and** 24 hours since it was first seen to be trusted.
- **What a cell is.** The trust table is keyed by `CellTrust.key`: MCC, MNC, LAC/TAC, cell ID, radio type, PCI/PSC and channel number (prefix `id3|`). A fake cell that copies a known cell ID under another network, area, physical ID or channel starts with no trust. A record saved by the previous format (`id2|`, without PCI and channel) is adopted once.
- **Cells that raised an anomaly do not earn trust** (`CellTrustHold`, `CellularMonitorTrust.kt`): for 24 hours their sightings are not counted, and the sighting made on the visit that raised the anomaly is taken back. The hold is kept in memory by bare cell ID.
- The trust table is shared by all SIMs (section 8.4).

The 5 sightings are the default of the "Trusted Cell Threshold" slider (`CellularThresholds.trustedCellThreshold`), applied by `CellularMonitor.applyThresholds` through `ThresholdMapping.cellular` (proportional to the slider default of 5, so the default reproduces 5). Below the chosen number a cell scores 30% (2 or more sightings) or 10% and is not trusted; at or above it the 60 / 80 / 100% steps apply, subject to the 24 hour age.

### 2.9 Privileged Sources (System / OEM Builds)

`service/telephony/OemTelephonyMonitor.kt` adds sources that need system or OEM privileges. It stays off on sideload builds, every platform call is gated on permission and API level, and nothing leaves the device. These anomalies carry a severity assigned per event; they are not scored by the IMSI heuristics above. Each group can be switched off in `OemCellularSettings` (all on by default except the 2G lockout).

| Anomaly type | Detection method | Base score | Source |
|---|---|---|---|
| `MODEM_NULL_CIPHER` | `CELL_MODEM_NULL_CIPHER` | 80 | Modem-reported security algorithm (no encryption or a broken cipher); `ModemSecurityEvents.kt` |
| `IDENTIFIER_DISCLOSURE` | `CELL_IDENTIFIER_DISCLOSURE` | 40 | Modem-reported IMSI/IMEI sent unencrypted, judged against recent registration state (`RegistrationStateTracker.kt`) |
| `REGISTRATION_REJECT` | `CELL_REGISTRATION_REJECT` | 40 | NAS reject causes from `onRegistrationFailed`, classified in `TelephonyRejectCauses.kt` |
| `CELL_BARRING_ANOMALY` | `CELL_BARRING_ANOMALY` | 20 | Serving cell bars normal services; LOW on a cell that is not trusted, MEDIUM when corroborated by another anomaly; a trusted cell without corroboration is only a timeline note |
| `NETWORK_SCAN_FINDING` | `CELL_NETWORK_SCAN_FINDING` | 25 | Result of the follow-up network scan (below) |
| `SUSPICIOUS_EMERGENCY_ALERT` | `CELL_FAKE_EMERGENCY_ALERT` | 50 | Contextual plausibility check of received cell-broadcast alerts (`EmergencyAlertMonitor.kt`) |

The displayed score for these types is derived from the severity: CRITICAL 95, HIGH 80, MEDIUM 60, LOW 35, INFO 15.

**Network scan after an anomaly (`OemNetworkScanner.kt`).** When an anomaly of HIGH or CRITICAL severity is raised (heuristic or privileged), a one-shot `TelephonyManager.requestNetworkScan` is run, at most once every 10 minutes with a 90 second timeout. The result only corroborates the triggering anomaly: test network identifiers on the air (MCC 001, 999 or 000), a strong serving cell (-70 dBm or more) with no neighbours from its own network, a serving network that is missing from the scan, or a 2G cell at least 10 dB louder than every LTE/5G cell. A test network is HIGH, two or more factors MEDIUM, one LOW.

**Temporary 2G lockout (`TwoGLockout.kt`).** Opt-in, off by default (`auto2gLockoutEnabled`). When enabled, 2G is switched off for a limited time (default 30 minutes, 5 minutes to 24 hours) after a downgrade to 2G or registration reject of MEDIUM severity or higher, a modem null-cipher report of HIGH or higher, or any other HIGH+ anomaly while on 2G. The previous setting is saved before the change and restored afterwards, including after a process death or reboot (`TwoGLockoutRevertWorker.kt`). 2G is never removed if that would leave no allowed cellular technology.

### 2.10 Shannon Modem Diagnostics (OEM Only)

`shannon/ShannonDiagMonitor.kt` reads the Samsung Shannon modem diagnostic interface (`/dev/umts_dm0`, SDM framing) on devices where `ShannonCapabilityDetector` finds it accessible (Shannon modems in Tensor Pixels and Exynos devices; needs an OEM image that lets the app read and write the node). It starts an SDM session limited to signalling records and converts security-relevant messages into detections with `DetectionSource.SHANNON_SDM`. It does not run when cellular monitoring or the user's modem diagnostics switch (`enableShannonDiagnostics`) is off, or when the `SHANNON_DIAG_ENABLED` feature flag is off. Everything is decoded on the device; nothing is sent anywhere.

This is the only source in the app that sees the signalling messages themselves. The other methods in this chapter infer an attack from what Android reports about the serving cell.

#### What is read

| SDM record | Content | Decoder | Used for |
|---|---|---|---|
| Common `0x03`, `0x06` | 2G/3G layer-3 signalling | `NasMessageParser` | Identity requests, cipher mode, rejects, silent SMS |
| LTE `0x5A` | 4G NAS messages | `NasMessageParser` | Security mode command, identity request, authentication request, rejects, detach, the phone's own security mode complete |
| Common `0x09` | 5G NAS messages | `NasMessageParser` | Same as 4G NAS, for 5G standalone |
| LTE `0x52` | 4G RRC messages | `LteRrcParser`, `LteRrcSysInfo`, `UperDecoder` | Release with redirect, radio-link security mode, handover security, handover to 2G, broadcast reselection priorities |
| Common `0x08` | 5G RRC messages | `NrRrcParser` (plus `RecordSampler`, which counts and samples the records) | Radio-link security mode command |

The 4G RRC record is `channel (1 byte) | direction (1 byte, 0 = downlink) | length (2 bytes, little endian) | PDU`, with channel 0 CCCH, 1 PCCH, 2 BCCH-BCH, 3 BCCH-DL-SCH, 4 DCCH. The layout comes from the SCAT project's Shannon parser and was confirmed on a Pixel 9 Pro XL (Exynos 5400) on a live network in December 2026: every channel carried messages of the expected kind and size, and all system information and DCCH messages that the decoder was given decoded.

RRC messages are ASN.1 unaligned PER. `UperDecoder` is a small schema-driven decoder; its schema (`lte_rrc_schema.json`) is generated from the 3GPP TS 36.331 definitions by `tools/rrc_schema/gen_rrc_schema.py`, which also writes test vectors encoded by an independent encoder (pycrate). The decoder reads only the messages and fields the rules use and skips the rest.

#### Rules

`shannon/ShannonAnomalyRules.kt` judges each message by what came before and after it. Severity and confidence are fixed per rule:

| What the modem saw | Shannon anomaly | Severity, confidence |
|---|---|---|
| Null cipher (EEA0 / NEA0 / A5/0) in a security mode command: NAS, 4G or 5G radio link (RRC), the security configuration of a 4G handover, or the 4G link to a second base station (dual connectivity) | `NULL_CIPHER` | CRITICAL, 1.0 |
| Null integrity (EIA0 / NIA0) with a real cipher, same places | `NULL_INTEGRITY` | HIGH, 0.9 |
| IMSI requested in a message with a NAS security header (after authentication) | `IMSI_PAGING` | CRITICAL, 0.95 |
| IMSI requested in a plain message on 2G/3G, or on 4G with no secured connection following within 15 s (longer when the modem's stream pauses, see below), or followed by a second request, a null cipher, a reject or a redirect to 2G | `IMSI_PAGING` | CRITICAL, 0.85 |
| IMSI requested in a plain message on 4G, and the phone's own security mode complete follows within 15 s | `IMSI_PAGING` | LOW, 0.9 |
| IMSI requested and, within 30 s, the connection refused or ended (attach / TAU / service / location updating reject, network detach). Reported in addition to the request. Attach reject cause #8 is left out: that is what a SIM without service gets | `IMSI_PAGING` | HIGH, 0.9; LOW, 0.9 on 4G when the tower's network is not the home network of a SIM in the phone |
| IMEI / IMEISV requested on 4G or 5G before security was set up | `DEVICE_IDENTITY_REQUEST` | LOW, 0.9 |
| 4G connection released with a redirect to 2G, or 4G handover / cell change order to 2G | `FORCED_2G` | HIGH, 0.85; MEDIUM, 0.85 when the phone itself asked for voice-call fallback up to 20 s before (Extended Service Request), or a handover carries the fallback indicator |
| 4G cell broadcasts a reselection priority for 2G (SIB7) that is not below the highest it gives any 4G frequency (its own in SIB3, others in SIB5) | `LEGACY_PRIORITY` | HIGH, 0.85 |
| Same for 3G (SIB6) | `LEGACY_PRIORITY` | MEDIUM, 0.8 |
| 4G cell's SIB1 schedules no SIB3 at all | `NO_RESELECTION_INFO` | LOW, 0.7 |
| Silent SMS (type 0) | `SILENT_SMS` | HIGH, 0.85 |
| Authentication request with an all-zero or repeating RAND / AUTN | `AUTH_ANOMALY` | MEDIUM, 0.6 |

A reject or detach with no IMSI request before it is not an anomaly here; the same causes reach the app through `onRegistrationFailed` and are rated there (section 2.9).

**The lowered IMSI request.** A plain IMSI request on 4G is what a real network sends when it cannot resolve the phone's temporary identity: after long flight mode, a SIM swap, a change of network. It is rated LOW instead of CRITICAL only when the phone's own SECURITY MODE COMPLETE follows within 15 seconds on the same connection (no new registration and no cell change in between). The phone sends that message only after it has checked the network's integrity code with the key derived from its SIM, which a fake base station does not have. Nothing the network sends can lower the rating. The alert is held until the outcome is known: 15 seconds, or up to 60 seconds when the modem's stream goes silent in that time (`OUTCOME_HOLD_MS`, `MAX_HOLD_MS`). What stays possible, and is reported LOW rather than hidden, is a relay that passes the phone's authentication through to the real network; no observer of signalling alone can tell that apart.

**Broadcast rules.** Reselection priorities (TS 36.304, 5.2.4.1) tell idle phones which technology to prefer, higher wins. Real networks rank 4G above 2G and 3G. 2G or 3G ranked above the cell's own frequency but below another 4G frequency is not reported: idle phones then go to that 4G layer. When SIB1 announces a SIB5, the rule waits up to 20 seconds for it. A cell that ranks 2G or 3G at the top is moving phones down without sending any message addressed to them, which the downgrade checks that watch for a redirect do not see. System information is broadcast to everyone, so these two rules say something about the cell and not about what was done to this phone; they are reported once per cell and technology.

#### Mapping to detections

| Shannon anomaly | Detection method | Settings pattern |
|---|---|---|
| `NULL_CIPHER`, `NULL_INTEGRITY` | `SDM_NULL_CIPHER_DETECTED` | `SDM_NULL_CIPHER` |
| `IMSI_PAGING`, `DEVICE_IDENTITY_REQUEST` | `SDM_IMSI_PAGING_DETECTED` | `SDM_IMSI_PAGING` |
| `SILENT_SMS` | `SDM_SILENT_SMS_DETECTED` | `SDM_SILENT_SMS` |
| `FORCED_2G`, `LEGACY_PRIORITY`, `NO_RESELECTION_INFO` | `SDM_FORCED_2G_DETECTED` | `SDM_FORCED_2G` |
| `AUTH_ANOMALY` | `SDM_AUTHENTICATION_ANOMALY` | `SDM_AUTH_ANOMALY` |

The threat score is the anomaly's confidence multiplied by 95 (CRITICAL), 85 (HIGH), 65 (MEDIUM) or 45 (LOW). The stored threat level follows from that score, so it can be lower than the rule's severity: CRITICAL at 0.85 gives 80 and is stored HIGH, MEDIUM at 0.6 gives 39 and is stored LOW.

In advanced mode the Cell info page lists the last decoded signalling messages with the rules' verdict on each, including the ones that were not an anomaly and why.

#### Limits

- **Only one 5G radio-link (RRC) message is read:** the security mode command, which gives the cipher and integrity algorithm of the 5G radio link. The record layout (common item `0x08`) is not documented anywhere; it was worked out from records of one modem (Exynos 5400) on one network and is described in `NrRrcParser`. 5G system information, release and handover messages are not decoded. 5G NAS is decoded.
- **Messages are timed by arrival.** The modem buffers records and the session is polled, so a message can reach the rules up to about 10 seconds after it was sent. The 15 s and 30 s windows above are measured on arrival times.
- **Radio-link drops are not seen as such.** A catcher that takes the IMSI and simply stops transmitting produces no further message; the held IMSI request is then reported at its full rating when the hold time runs out (15 to 60 seconds, see above).
- **No SIB3** is weak evidence on its own and has only been checked against one real network (no false alert). Read it together with an identity request or a downgrade.
- **Confirmed on a real network so far:** 5G standalone and 4G attach with normal ciphers (no alert), 4G RRC record layout, system-information decoding. The attack-side rules are covered by unit tests with encoded messages, not by a real catcher.

---

### 2.11 Neighbour List Collapse and Timing Advance Near Zero (v0.0.15)

Two weak heuristics that use only public telephony APIs, so they run on every build flavor.
The rules are in `service/CellularNeighbourWatch.kt` (pure, unit tested in
`CellularNeighbourWatchTest`); `service/CellularMonitorRadioWatch.kt` reads the inputs from the
cell info list and feeds them in after the baseline gate.

| Anomaly type | Detection method | Base score | What it means |
|---|---|---:|---|
| `NEIGHBOUR_LIST_COLLAPSE` | `CELL_NEIGHBOUR_COLLAPSE` | 15 | A phone that normally reports neighbour cells reports none while its serving cell is strong |
| `TIMING_ADVANCE_NEAR_ZERO` | `CELL_TIMING_ADVANCE_NEAR_ZERO` | 10 | A strong LTE serving cell that the trust database does not know reports a distance of at most about 150 m |

- Both have ordinary causes (standing next to a real tower, being indoors, a small cell nearby),
  so each rule speaks only after it has learned what this phone normally reports and the
  observation persists. A phone that has never reported neighbours, or never reported a timing
  advance above near zero, keeps the matching rule quiet and logs that once per session.
- Timing advance is judged on LTE serving cells only. The 5G value is not used.
- Everything learned is dropped when the phone has no normal cellular service (out of service,
  emergency only, airplane mode).
- Their points are added on top of the report's score (`RadioWatchScoring`). On their own
  they never rate above MEDIUM (capped at 69, `RADIO_RULES_ALONE_MAX_SCORE`); together they
  count as one corroborating indicator (section 4.1). They are meant to add weight to other
  indicators, and are reported on their own once, when a rule starts to hold.
- Each has a toggle under Cellular patterns (`CellularPattern.NEIGHBOUR_LIST_COLLAPSE`,
  `CellularPattern.TIMING_ADVANCE_NEAR_ZERO`), on by default. Switching one off also stops
  the rule in the monitor.

### 2.12 Place-Based Rules and Timing Advance History

Rules that compare the serving cell with what **this phone** recorded at **this place**. They
use only public telephony APIs and run on every build flavor. The rules are in
`service/CellularNeighbourhoodWatch.kt` (pure, unit tested in `CellularNeighbourhoodWatchTest`);
`service/CellularMonitorNeighbourhood.kt` feeds them and turns their verdicts into factors.

- **A place** is a grid square of 0.002° (about 200 m), known only while there is a fresh
  location fix. A place counts as known after 20 fresh observations over at least 10 minutes.
  Everything is learned in memory per SIM, starts again with the scanning process and is
  never stored. Place records and timing advance readings (which carry the user's exact
  position) are pruned to the retention period, and every purge path clears them together with
  the per-cell evidence (`pruneLocationTraces` / `forgetLocationTraces` in
  `CellularMonitorEvidence.kt`).

| Rule | Anomaly type (pattern) | Points | What it means |
|---|---|---:|---|
| `SERVING_NEVER_SEEN` | `NEIGHBOURHOOD_ANOMALY` (`CELL_NEIGHBOURHOOD_ANOMALY`) | 15 | At a known place, the phone is served by a physical cell that is not in its record of the place, on a channel it has been measuring there |
| `IDENTITY_REUSED` | `NEIGHBOURHOOD_ANOMALY` | 30 | The same PCI on the same channel that earlier belonged to one cell ID now carries a different cell ID |
| `ONLY_2G` | `NEIGHBOURHOOD_ANOMALY` | 10 | On 2G with no 4G/5G cell listed, at a place where a 4G/5G cell was present in at least 80% of earlier observations (3 samples over 30 s) |
| Timing advance mismatch (`TimingAdvanceHistory`) | `TIMING_ADVANCE_MISMATCH` (`TIMING_ADVANCE_MISMATCH`) | 15 | The serving cell's distance differs sharply from its own earlier readings at the same spot |

- **Timing advance mismatch:** "same spot" is within 150 m; the cell needs at least 5 earlier
  readings there over 10 minutes; a reading must lie at least max(800 m, 3 steps) outside the
  earlier range, for 3 consecutive readings over 30 s. One step is about 78 m on LTE and
  554 m on GSM. 5G timing advance is not read.
- `SERVING_NEVER_SEEN` and `IDENTITY_REUSED` count as one corroborating indicator together;
  `ONLY_2G` and the timing advance mismatch count as one each (section 4.1).
- Ordinary causes exist (a new or reconfigured tower, an outage of the usual cell, cells served
  from several antenna sites). With nothing else found their points cannot lift a report above
  69 (below HIGH, `NeighbourhoodScoring.withWeakRules`); a score that is already higher is
  kept. A rule that starts to hold is reported once on its own.
- After a downgrade to 2G, rules that already hold add their points to the downgrade score
  (section 2.1); `ONLY_2G` can only hold some 30 s later and then raises a follow-up report.
- Each toggle (`CELL_NEIGHBOURHOOD_ANOMALY`, `TIMING_ADVANCE_MISMATCH`) is on by default;
  switching it off also stops the rules in the monitor.

---

## 3. Known Device Signatures

The following IMSI catcher devices are described in the codebase (comments in `CellularMonitor.kt`, the `STINGRAY_IMSI` entry in `data/model/DeviceTypeInfoEntries.kt`) as context for the user and the AI analysis. **The app does not identify a device model**: a cellular detection has device type `STINGRAY_IMSI`, or `CELLULAR_ANOMALY` for an observation below HIGH (section 4.3). The signatures below matter only through the rules that exist: LAC 0-10 / TAC 0-5 and round or sequential cell IDs (IMSI score terms, sections 2.3-2.4), a forced step to 2G (section 2.1), and an unusually strong signal for the technology (section 2.5).

### IMSI Catcher Device Comparison

```mermaid
flowchart TB
    subgraph DEVICES ["Known IMSI Catcher Devices"]
        direction TB

        subgraph STINGRAY ["StingRay / StingRay II"]
            SR_MFG["Harris Corporation"]
            SR_USER["FBI, Local Police"]
            SR_DEPLOY["Ground/Vehicle"]
            SR_SIG["LAC 1-10, Forces 2G"]
        end

        subgraph HAILSTORM ["Hailstorm"]
            HS_MFG["Harris Corporation"]
            HS_USER["Federal Agencies"]
            HS_DEPLOY["Ground-based"]
            HS_SIG["4G capable, 2G intercept"]
        end

        subgraph DRTBOX ["DRTbox / Dirtbox"]
            DB_MFG["Digital Receiver Tech"]
            DB_USER["US Marshals, DEA"]
            DB_DEPLOY["AIRPLANE-MOUNTED"]
            DB_SIG["Very strong signal<br/>-50 dBm or better"]
            style DB_DEPLOY fill:#ff6600,color:#fff
        end

        subgraph SEPTIER ["Septier IMSI Catcher"]
            SEP_MFG["Israeli Manufacturer"]
            SEP_USER["Middle East, Europe"]
            SEP_DEPLOY["Various"]
            SEP_SIG["Similar to StingRay"]
        end

        subgraph ULIN ["Ability ULIN"]
            UL_MFG["Ability Unlimited"]
            UL_USER["Various"]
            UL_DEPLOY["Passive Collection"]
            UL_SIG["No forced downgrade<br/>HARDER TO DETECT"]
            style UL_SIG fill:#cc0000,color:#fff
        end
    end
```

| Device | Manufacturer | Primary Users | Deployment | Key Signatures | Detection Difficulty |
|:------:|:------------:|:-------------:|:----------:|:---------------|:--------------------:|
| **StingRay** | Harris (L3Harris) | FBI, Local PD | Ground/Vehicle | LAC 1-10, sequential CellIDs, 2G downgrade | Medium |
| **StingRay II** | Harris (L3Harris) | FBI, Local PD | Ground/Vehicle | Same as StingRay, updated hardware | Medium |
| **Hailstorm** | Harris (L3Harris) | Federal agencies | Ground-based | 4G capable, similar LAC patterns | Medium-Hard |
| **DRTbox** | Digital Receiver Tech | US Marshals, DEA | **Airplane** | Very strong signal (-50 dBm+), wide coverage | Easy (signal) |
| **Septier** | Israeli | ME, Europe, Global | Various | StingRay-like characteristics | Medium |
| **ULIN** | Ability Unlimited | Various | Passive | No downgrades, passive collection | **Very Hard** |
| **FinFisher** | Gamma Group | Governments | Various | May include malware injection | Hard |

### 3.1 Harris StingRay / StingRay II

| Property | Details |
|----------|---------|
| **Manufacturer** | Harris Corporation (now L3Harris) |
| **Primary Users** | FBI, local police departments |
| **Deployment** | Ground-based, vehicle-mounted, portable |
| **Key Signatures** | LAC values 1-10 (LAC 1 very common), sequential/round Cell IDs, forces 2G downgrade |
| **Capabilities** | IMSI collection, location tracking, call/SMS interception |

### 3.2 Harris Hailstorm

| Property | Details |
|----------|---------|
| **Manufacturer** | Harris Corporation (now L3Harris) |
| **Primary Users** | Federal agencies |
| **Key Features** | 4G/LTE capability, upgraded StingRay |
| **Key Signatures** | Similar LAC patterns to StingRay |
| **Capabilities** | LTE identification, often still forces 2G for content interception |

### 3.3 DRT/DRTbox (Dirtbox)

| Property | Details |
|----------|---------|
| **Full Name** | Digital Receiver Technology |
| **Primary Users** | US Marshals Service, FBI, DEA |
| **Deployment** | **Airplane-mounted** |
| **Key Signatures** | Very strong signal (-50 dBm or stronger), unusual signal patterns from above |
| **Capabilities** | Covers large geographic area, can collect from thousands of phones simultaneously |

### 3.4 Septier IMSI Catcher

| Property | Details |
|----------|---------|
| **Origin** | Israeli-manufactured |
| **Primary Users** | Middle East, Europe, exported globally |
| **Key Signatures** | Similar characteristics to StingRay |

### 3.5 Ability Unlimited ULIN

| Property | Details |
|----------|---------|
| **Type** | Passive collection variant |
| **Key Features** | May not force downgrades (harder to detect) |
| **Capabilities** | Collects IMSI/IMEI through passive monitoring |

### 3.6 Gamma Group FinFisher

| Property | Details |
|----------|---------|
| **Type** | Commercial spyware suite |
| **Primary Users** | Governments worldwide |
| **Key Features** | Includes IMSI catcher components, may include malware injection |

---

## 4. Threat Scoring System

### Threat Scoring State Diagram

The following diagram shows how threat severity levels are determined based on the calculated IMSI catcher score:

```mermaid
stateDiagram-v2
    [*] --> INFO : Score 0-29

    INFO --> LOW : Score reaches 30
    LOW --> INFO : Score drops below 30

    LOW --> MEDIUM : Score reaches 50
    MEDIUM --> LOW : Score drops below 50

    MEDIUM --> HIGH : Score reaches 70
    HIGH --> MEDIUM : Score drops below 70

    HIGH --> CRITICAL : Score reaches 90
    CRITICAL --> HIGH : Score drops below 90

    state INFO {
        [*] --> info_state
        info_state : Score: 0-29%
        info_state : Normal behavior
        info_state : No action needed
    }

    state LOW {
        [*] --> low_state
        low_state : Score: 30-49%
        low_state : Possible surveillance
        low_state : Continue monitoring
    }

    state MEDIUM {
        [*] --> med_state
        med_state : Score: 50-69%
        med_state : Likely surveillance
        med_state : Use encrypted apps
    }

    state HIGH {
        [*] --> high_state
        high_state : Score: 70-89%
        high_state : Multiple indicators
        high_state : Exercise caution
    }

    state CRITICAL {
        [*] --> crit_state
        crit_state : Score: 90-100%
        crit_state : Strong indicators
        crit_state : IMMEDIATE ACTION
    }
```

### Score Threshold Visualization

```mermaid
%%{init: {'theme': 'base', 'themeVariables': { 'pie1': '#0088cc', 'pie2': '#88cc00', 'pie3': '#ffaa00', 'pie4': '#ff4400', 'pie5': '#cc0000'}}}%%
pie showData
    title Score Threshold Ranges
    "INFO (0-29)" : 30
    "LOW (30-49)" : 20
    "MEDIUM (50-69)" : 20
    "HIGH (70-89)" : 20
    "CRITICAL (90-100)" : 10
```

### 4.1 IMSI Catcher Score Calculation

The system calculates an **IMSI Catcher Likelihood Score** (0-100%) based on multiple weighted factors. The score is computed by `CellularScoring.imsiScore` (`service/CellularScoring.kt`), called from `buildCellularAnalysis` in `CellularMonitorScoring.kt`, and clamped to 0-100:

| Indicator | Points |
|-----------|--------|
| Recent generation chain ends on 2G after 3G/4G/5G (last 5 minutes; the newest earlier entry is kept however old) | +30 |
| Currently on 2G | +25 |
| Unusually strong signal for the technology (LTE/NR RSRP >= -55, UMTS RSCP >= -45; none for GSM/CDMA) | +20 |
| Generation downgrade coincided with a same-technology signal spike (not added when the signal already scored as unusually strong) | +20 |
| Generation downgrade onto a cell with trust below 30% | +15 |
| Unusually strong signal from a cell with trust below 30% | +15 |
| Impossible movement speed | +15 |
| Stationary (not walking), backed by a fresh location fix | +10 |
| Cell trust below 30% (not added when the downgrade-onto-unknown-cell term already scored) | +10 |
| LAC/TAC changed without a cell change | +10 |
| Network (MCC+MNC) changed; the operator name is not compared | +10 |
| Network generation changed | +5 |
| LAC in 0-10 | +25 |
| TAC in 0-5 | +20 |
| Suspicious cell ID pattern | +15 |

There is no term for "MNC not in a list of US carriers": those lists were written from memory, could not be sourced and missed real operators, so they were removed.

**Reported score.** `analyzeForAnomaliesImproved` (`CellularMonitorAnalysis.kt`) turns the IMSI score into the score of a report:

- Suspicious network ID: at least 90 (section 2.2).
- Downgrade to 2G: IMSI score plus place-based points, at least 50 (section 2.1).
- Everything else: the highest of the IMSI score, `imsiScore + totalScore / 3` (capped at 100; `totalScore` is the behaviour score) and the **corroboration floor** (`CellularScoring.corroborationFloor`). Then the neighbour-collapse / timing-advance-near-zero points (section 2.11) and the place-based points (section 2.12) are added; with no other finding they cannot lift the score above 69.

**Corroboration floor.** A catcher that keeps the phone on 4G/5G shows only weak indicators, each scored low on purpose. When several independent ones agree on one cell, the report is rated at least MEDIUM (3 indicators, score 50) or HIGH (4 or more, score 70).

Indicators are distinct facts about the serving cell (`CellFact`), collected across passes for as long as the phone stays on it (`ServingCellEvidence` in `service/CellularEvidence.kt`; a fact is kept 30 minutes after it was last observed, also while the phone briefly bounces to another cell; at most 16 cells). Each fact counts once, whichever pass found it, and restatements of one fact are one fact:

| Fact | What counts as it |
|------|-------------------|
| `NEW_CELL_HERE` | An untrusted cell took over at a familiar place or while the user stood still ("stationary change" and "unknown cell in a familiar area" are this one fact) |
| `PROXIMITY` | Same-technology signal jump, unusually strong untrusted cell, or LTE timing advance near zero |
| `PLACE_MISMATCH` | Serving PCI/channel not in this phone's record of the place, or a known physical identity with another cell ID (section 2.12) |
| `FOREIGN_AREA_CODE` | The untrusted cell's TAC / LAC is used by none of the (2 or more) trusted cells of the same operator recorded at this place |
| `NO_NEIGHBOURS`, `ONLY_2G`, `TIMING_MISMATCH` | Sections 2.11 and 2.12 |
| `TEST_IDENTITY`, `AREA_CODE_CHANGE`, `NETWORK_CHANGE`, `UNUSUAL_NETWORK` | Test-equipment LAC/TAC/cell ID, LAC/TAC change on the same cell, MCC-MNC change, MCC 901 |
| `IMPOSSIBLE_MOVE` | A cell change at 350 km/h or more, judged only between fixes accurate to 100 m, on the smallest distance the accuracy circles allow |
| `RAPID_SWITCHING` | Many cell changes a minute while standing still |

A disabled pattern adds no factor, points or indicator (`CellularMonitor.patternOn`). The handler accepts a combined report when the pattern of any contributing indicator is enabled, not only its primary type's.

**Trusted-cell clone.** A trusted cell whose identity is unchanged cannot be told from a full-key copy by identity. While the user stands still, a jump of its timing advance away from a solid record at this spot, or a collapse of a neighbour list it normally reports at strong signal, is stored at MEDIUM; both together at HIGH (`CellularScoring.trustedCellCloneFloor`).

`CellularDetectionHandler` uses the monitor's score when the anomaly carries an analysis. Privileged-source anomalies get a score derived from their severity (section 2.9). The handler's own formula below is only a fallback for anomalies without an analysis:

```kotlin
// From CellularDetectionHandlerDescriptions.kt (fallback)
internal fun CellularDetectionHandler.calculateImsiScoreFromAnomaly(anomaly: CellularMonitor.CellularAnomaly): Int {
    var score = getAnomalyBaseScore(anomaly.type)

    // Boost score based on confidence
    when (anomaly.confidence) {
        CellularMonitor.AnomalyConfidence.CRITICAL -> score += 20
        CellularMonitor.AnomalyConfidence.HIGH -> score += 10
        CellularMonitor.AnomalyConfidence.MEDIUM -> score += 5
        CellularMonitor.AnomalyConfidence.LOW -> { /* no boost */ }
    }

    // Boost for multiple contributing factors
    if (anomaly.contributingFactors.size >= 4) score += 15
    else if (anomaly.contributingFactors.size >= 3) score += 10
    else if (anomaly.contributingFactors.size >= 2) score += 5

    return score.coerceIn(0, 100)
}
```

### 4.2 Base Scores by Anomaly Type

```mermaid
flowchart LR
    subgraph SCORES ["Base Scores by Anomaly Type"]
        direction TB
        S90["SUSPICIOUS_NETWORK<br/>90 pts"]
        S60["ENCRYPTION_DOWNGRADE<br/>60 pts"]
        S25["UNKNOWN_CELL_FAMILIAR<br/>25 pts"]
        S20A["RAPID_CELL_SWITCHING<br/>20 pts"]
        S20B["LAC_TAC_ANOMALY<br/>20 pts"]
        S15A["STATIONARY_CELL_CHANGE<br/>15 pts"]
        S15B["SIGNAL_SPIKE<br/>15 pts"]
        S10["CELL_TOWER_CHANGE<br/>10 pts"]
    end

    style S90 fill:#cc0000,color:#fff
    style S60 fill:#ff4400,color:#fff
    style S25 fill:#ff6600,color:#fff
    style S20A fill:#ffaa00,color:#000
    style S20B fill:#ffaa00,color:#000
    style S15A fill:#cccc00,color:#000
    style S15B fill:#cccc00,color:#000
    style S10 fill:#88cc00,color:#000
```

```kotlin
// From CellularMonitor.kt
enum class AnomalyType(val displayName: String, val baseScore: Int, ...) {
    SUSPICIOUS_NETWORK("Suspicious Network ID", 90, ...)
    ENCRYPTION_DOWNGRADE("Downgraded to 2G (cipher unknown)", 60, ...)
    UNKNOWN_CELL_FAMILIAR_AREA("Unknown Cell in Familiar Area", 25, ...)
    RAPID_CELL_SWITCHING("Rapid Cell Switching", 20, ...)
    LAC_TAC_ANOMALY("Location Area Anomaly", 20, ...)
    STATIONARY_CELL_CHANGE("Cell Changed While Stationary", 15, ...)
    SIGNAL_SPIKE("Sudden Signal Spike", 15, ...)
    CELL_TOWER_CHANGE("Cell Tower Change", 10, ...)
    // Weak public-API rules, sections 2.11-2.12
    NEIGHBOUR_LIST_COLLAPSE("Neighbour Cells Disappeared", 15, ...)
    TIMING_ADVANCE_NEAR_ZERO("Cell Unusually Close", 10, ...)
    NEIGHBOURHOOD_ANOMALY("Cell Does Not Fit This Place", 15, ...)
    TIMING_ADVANCE_MISMATCH("Cell Distance Changed", 15, ...)
    // Privileged (system / OEM) sources, see section 2.9
    MODEM_NULL_CIPHER("Modem Reported Weak/No Encryption", 80, ...)
    SUSPICIOUS_EMERGENCY_ALERT("Suspicious Emergency Alert", 50, ...)
    IDENTIFIER_DISCLOSURE("Identity Sent Unencrypted", 40, ...)
    REGISTRATION_REJECT("Suspicious Network Reject", 40, ...)
    NETWORK_SCAN_FINDING("Network Scan Finding", 25, ...)
    CELL_BARRING_ANOMALY("Cell Barring Anomaly", 20, ...)
}
```

### 4.3 Severity Level Thresholds

```kotlin
// From detection/config/DetectionConstants.kt (DetectionConstants.Cellular)
const val IMSI_CRITICAL_THRESHOLD = 90
const val IMSI_HIGH_THRESHOLD = 70
const val IMSI_MEDIUM_THRESHOLD = 50
const val IMSI_LOW_THRESHOLD = 30

// Severity determination (CellularScoring.severityForScore)
fun severityForScore(score: Int): ThreatLevel = when {
    score >= IMSI_CRITICAL_THRESHOLD -> ThreatLevel.CRITICAL  // 90-100%
    score >= IMSI_HIGH_THRESHOLD -> ThreatLevel.HIGH          // 70-89%
    score >= IMSI_MEDIUM_THRESHOLD -> ThreatLevel.MEDIUM      // 50-69%
    score >= IMSI_LOW_THRESHOLD -> ThreatLevel.LOW            // 30-49%
    else -> ThreatLevel.INFO                                  // 0-29%
}
```

The floors and caps of section 4.1 are applied before this mapping: a suspicious network ID is always CRITICAL, a downgrade to 2G at least MEDIUM, and the weak rules of sections 2.11-2.12 alone never more than MEDIUM.

**Which anomalies are stored as detections.** `CellularDetectionHandler.evaluate()` first applies the cellular master switch and the anomaly's pattern toggle, then stores HIGH and CRITICAL anomalies, and MEDIUM anomalies whose IMSI score is at least 30 (privileged-source MEDIUM anomalies are always stored). LOW and INFO anomalies stay in the cellular timeline and anomaly list but are not stored as detections. Pattern toggles (all on by default): "Downgrade to 2G" (`ENCRYPTION_DOWNGRADE`), `SUSPICIOUS_NETWORK_ID`, `UNKNOWN_CELL_TOWER` (unknown cell in a familiar area, stationary cell change, impossible-speed cell change), `RAPID_CELL_SWITCHING`, `SIGNAL_SPIKE`, `LAC_TAC_ANOMALY`, `NEIGHBOUR_LIST_COLLAPSE`, `TIMING_ADVANCE_NEAR_ZERO`, `CELL_NEIGHBOURHOOD_ANOMALY`, `TIMING_ADVANCE_MISMATCH`, and the `SDM_*` patterns of section 2.10. Privileged-source anomalies are switched in `OemCellularSettings` instead. A stored detection passes the report rate limit last (section 7.4). Observations below HIGH (cell change, rapid switching, signal, LAC/TAC, neighbour collapse, place rules, timing advance mismatch) have device type `CELLULAR_ANOMALY`; everything else, and any cellular detection at HIGH or above, is `STINGRAY_IMSI` (`ObservationDeviceTypes`).

### 4.4 Severity Level Meanings

| Level | Score Range | Assessment | Action Required |
|-------|-------------|------------|-----------------|
| **CRITICAL** | 90-100% | Strong indicators of active IMSI catcher | Immediate action required |
| **HIGH** | 70-89% | Multiple confirmed surveillance indicators | Exercise caution with communications |
| **MEDIUM** | 50-69% | Likely surveillance equipment detected | Monitor for additional indicators |
| **LOW** | 30-49% | Possible surveillance activity | Continue monitoring, no immediate action |
| **INFO** | 0-29% | Normal cellular behavior with minor anomalies | No action required |

### 4.5 Confidence Level Factors

```kotlin
// From CellularMonitor.kt
enum class AnomalyConfidence(val displayName: String, val minFactors: Int) {
    LOW("Low - Possibly Normal", 1),
    MEDIUM("Medium - Suspicious", 2),
    HIGH("High - Likely Threat", 3),
    CRITICAL("Critical - Strong Indicators", 4)
}

```

Confidence is assigned from the reported score: CRITICAL at 90+, HIGH at 70+, MEDIUM at 50+, otherwise LOW. A suspicious network ID is always CRITICAL confidence. A downgrade to 2G is CRITICAL when the reported score is 90+ or the behaviour score is 100+, HIGH when the reported score is 70+ or the behaviour score is 85+, and MEDIUM otherwise.

---

## 5. Real-World Sources

### 5.1 Digital Rights Organizations

| Organization | Resource | URL |
|--------------|----------|-----|
| **ACLU** | StingRay Tracking Project | https://www.aclu.org/issues/privacy-technology/surveillance-technologies/stingray-tracking-devices |
| **EFF** | Cell-Site Simulators | https://www.eff.org/pages/cell-site-simulatorsimsi-catchers |
| **EFF** | Street Level Surveillance | https://www.eff.org/sls |
| **EPIC** | Stingray Tracking Devices | https://epic.org/issues/consumer-privacy/stingray/ |

### 5.2 Academic Research

| Paper | Authors | Key Findings |
|-------|---------|--------------|
| "Practical Attacks Against GSM Networks" | Chris Paget | Demonstrated building IMSI catcher for $1500 |
| "LTE Security and Protocol Exploits" | Multiple | LTE vulnerabilities allowing downgrade attacks |
| "5G Security: Analysis of Threats and Solutions" | Ahmad et al. | 5G SUPI encryption improvements |

### 5.3 Significant Court Cases

| Case | Year | Significance |
|------|------|--------------|
| **US v. Carpenter** | 2018 | Cell location data requires warrant (Supreme Court) |
| **US v. Lambis** | 2016 | Evidence suppressed due to warrantless StingRay use |
| **State v. Andrews** | 2017 | Maryland requires warrant for cell-site simulators |

### 5.4 Key News Coverage

| Source | Topic |
|--------|-------|
| The Intercept | Extensive coverage of DRT/Dirtbox airplane surveillance |
| Associated Press | Foreign IMSI catchers detected near White House |
| USA Today | Local police StingRay acquisition via federal grants |
| Wired | Technical analysis of IMSI catcher capabilities |

### 5.5 Cell Tower Databases for Verification

| Database | URL | Use Case |
|----------|-----|----------|
| **CellMapper** | https://cellmapper.net | Community-mapped cell towers |
| **OpenCellID** | https://opencellid.org | Open database of cell locations |
| **Mozilla Location Services** | https://location.services.mozilla.com | Crowdsourced cell data |

---

## 6. Runbook: Responding to Detections

### Response Flowchart

Use this flowchart to determine your response based on the detected threat level:

```mermaid
flowchart TD
    START([Detection Alert]) --> LEVEL{What is the<br/>Threat Level?}

    LEVEL -->|CRITICAL<br/>90-100%| CRIT_START[CRITICAL RESPONSE]
    LEVEL -->|HIGH<br/>70-89%| HIGH_START[HIGH RESPONSE]
    LEVEL -->|MEDIUM<br/>50-69%| MED_START[MEDIUM RESPONSE]
    LEVEL -->|LOW<br/>30-49%| LOW_START[LOW RESPONSE]
    LEVEL -->|INFO<br/>0-29%| INFO_START[INFO RESPONSE]

    subgraph CRITICAL_RESPONSE ["CRITICAL: Immediate Action Required"]
        CRIT_START --> CRIT_1["1. AIRPLANE MODE NOW"]
        CRIT_1 --> CRIT_2["2. DO NOT call/SMS"]
        CRIT_2 --> CRIT_3["3. Leave area (500m+)"]
        CRIT_3 --> CRIT_4["4. Use WiFi + VPN + Signal"]
        CRIT_4 --> CRIT_5["5. Document everything"]
        CRIT_5 --> CRIT_6["6. Verify cell on<br/>cellmapper.net"]
        CRIT_6 --> CRIT_7["7. Consider reporting<br/>to EFF/ACLU"]
        style CRIT_1 fill:#cc0000,color:#fff
    end

    subgraph HIGH_RESPONSE ["HIGH: Exercise Caution"]
        HIGH_START --> HIGH_1["1. Avoid sensitive calls"]
        HIGH_1 --> HIGH_2["2. Use encrypted apps<br/>(Signal/WhatsApp)"]
        HIGH_2 --> HIGH_3["3. Verify cell ID in<br/>databases"]
        HIGH_3 --> HIGH_4["4. Check LAC value<br/>(0-10 = suspicious)"]
        HIGH_4 --> HIGH_5["5. Note context<br/>(protest? gov building?)"]
        HIGH_5 --> HIGH_6["6. Document detection"]
        style HIGH_1 fill:#ff4400,color:#fff
    end

    subgraph MEDIUM_RESPONSE ["MEDIUM: Monitor Closely"]
        MED_START --> MED_1["1. Prefer encrypted<br/>messaging"]
        MED_1 --> MED_2["2. Be mindful of<br/>sensitive calls"]
        MED_2 --> MED_3["3. Verify cell on<br/>cellmapper.net"]
        MED_3 --> MED_4["4. Watch for patterns"]
        style MED_1 fill:#ffaa00,color:#000
    end

    subgraph LOW_RESPONSE ["LOW: Continue Monitoring"]
        LOW_START --> LOW_1["1. Likely normal behavior"]
        LOW_1 --> LOW_2["2. Watch for<br/>repeated events"]
        LOW_2 --> LOW_3["3. No immediate<br/>action needed"]
        style LOW_1 fill:#88cc00,color:#000
    end

    subgraph INFO_RESPONSE ["INFO: No Action"]
        INFO_START --> INFO_1["No action needed"]
        INFO_1 --> INFO_2["Event logged for<br/>pattern analysis"]
        style INFO_1 fill:#0088cc,color:#fff
    end
```

### 6.1 CRITICAL Threat (90-100%)

**Assessment:** Strong indicators of active IMSI catcher/cell-site simulator.

**Immediate Actions:**

1. **DISCONNECT NOW**
   - Enable airplane mode IMMEDIATELY
   - This breaks connection to the suspected IMSI catcher

2. **PROTECT YOUR COMMUNICATIONS**
   - DO NOT make phone calls (can be intercepted)
   - DO NOT send SMS (can be intercepted)
   - If you must communicate, use WiFi + VPN + Signal/WhatsApp

3. **MOVE TO SAFETY**
   - Leave the immediate area if possible
   - Move at least 500 meters away
   - Briefly enable cellular to check if anomaly persists

4. **DOCUMENT EVERYTHING**
   - Screenshot this detection
   - Note: time, exact location, what you were doing
   - This could be evidence for legal action or FOIA

5. **VERIFY THE THREAT**
   - Check cell ID on cellmapper.net or opencellid.org
   - Samsung users: dial `*#0011#` for service mode
   - If cell doesn't exist in databases, highly likely fake

6. **CONSIDER REPORTING**
   - Contact EFF (eff.org) or ACLU if you believe you're targeted
   - File FOIA request with local police for StingRay records
   - Document pattern if this happens repeatedly

### 6.2 HIGH Threat (70-89%)

**Assessment:** Multiple confirmed surveillance indicators.

**Actions:**

1. **IMMEDIATE PRECAUTIONS**
   - Avoid making sensitive phone calls
   - Do not send SMS with sensitive content
   - Use Signal, WhatsApp, or other E2E encrypted apps

2. **VERIFICATION STEPS**
   - Check if cell ID exists: cellmapper.net, opencellid.org
   - Samsung: `*#0011#` shows network details
   - Note LAC value - if 0-10 (TAC 0-5), very suspicious

3. **IF DOWNGRADED TO 2G**
   - Your phone may have been forced to 2G; the app cannot see which cipher is in use
   - Voice calls on 2G can be intercepted in real-time
   - Consider airplane mode for any sensitive discussions
   - Follow the "Allow 2G" guidance in the detection: turn the switch off unless you depend on 2G coverage

4. **CONTEXT CHECK**
   - Are you near: protest, government building, airport, prison?
   - These locations commonly have IMSI catcher deployment

5. **DOCUMENTATION**
   - Save this detection for your records
   - If pattern repeats, you may be specifically targeted

### 6.3 MEDIUM Threat (50-69%)

**Assessment:** Likely surveillance equipment detected.

**Actions:**

1. **CURRENT SITUATION**
   - Multiple indicators suggest possible surveillance
   - Could still be a false positive from network issues
   - Worth monitoring but not emergency

2. **RECOMMENDED ACTIONS**
   - Prefer encrypted messaging (Signal, WhatsApp) over SMS
   - Be mindful of sensitive phone conversations
   - Note your location in case pattern develops

3. **VERIFICATION**
   - Check cell ID in cellmapper.net database
   - If cell doesn't appear, suspicion increases
   - If cell appears with correct location, likely false positive

4. **WATCH FOR**
   - Additional anomalies in same area = threat increases
   - Same anomaly in different areas = possible targeted surveillance
   - Anomaly only at specific times/events = pattern worth noting

### 6.4 LOW Threat (30-49%)

**Assessment:** Possible surveillance activity.

**Actions:**

1. **ASSESSMENT**
   - This is likely normal network behavior
   - Cell networks frequently optimize and hand off
   - Single events are usually not concerning

2. **WHAT TO WATCH FOR**
   - Repeated similar events = more concerning
   - Events combined with a downgrade to 2G = concerning
   - Pattern tied to specific locations/times = investigate

3. **NO IMMEDIATE ACTION REQUIRED**
   - Continue using your phone normally
   - The app is logging this for pattern analysis
   - You'll be alerted if threat level increases

### 6.5 INFO Level (0-29%)

**Assessment:** Normal cellular behavior with minor anomalies.

**Actions:**
- No action needed
- Event logged for pattern analysis only
- By itself, this indicates nothing suspicious

### 6.6 Evidence Preservation Steps

```mermaid
flowchart LR
    subgraph EVIDENCE ["Evidence Preservation Checklist"]
        direction TB
        E1["1. Screenshot detection<br/>with timestamp"] --> E2["2. Note GPS coordinates"]
        E2 --> E3["3. Record time + duration"]
        E3 --> E4["4. Document context<br/>(what, who, where)"]
        E4 --> E5["5. Check network details<br/>Samsung: *#0011#"]
        E5 --> E6["6. Export app logs"]
        E6 --> E7["7. Store in encrypted<br/>storage"]
    end
```

1. **Screenshot the detection** with timestamp visible
2. **Note your exact location** (GPS coordinates if possible)
3. **Record the time** and duration of the event
4. **Document context** (what you were doing, who was nearby)
5. **Check network details** using:
   - Samsung: `*#0011#`
   - Network Cell Info Lite app
   - Engineering mode if available
6. **Export detection logs** from the app
7. **Store evidence securely** (encrypted storage)

---

## 7. Known Limitations

### 7.1 What the Detection CAN'T Detect

```mermaid
flowchart TB
    subgraph UNDETECTABLE ["Detection Blind Spots"]
        direction TB
        U1["Passive IMSI Catchers<br/>(listen-only devices)"]
        U2["Sophisticated 5G Intercept<br/>(no downgrade needed)"]
        U3["Legal Carrier Wiretaps<br/>(network-level taps)"]
        U4["IMSI Catchers with<br/>Valid Network Keys"]
        U5["SS7 Backbone Attacks<br/>(not local radio)"]
    end

    style U1 fill:#cc0000,color:#fff
    style U2 fill:#cc0000,color:#fff
    style U3 fill:#cc0000,color:#fff
    style U4 fill:#cc0000,color:#fff
    style U5 fill:#cc0000,color:#fff
```

| Limitation | Explanation |
|------------|-------------|
| **Passive IMSI catchers** | Devices that only listen without broadcasting (Ability ULIN type) |
| **Sophisticated 5G intercept** | Advanced equipment that doesn't force downgrades |
| **Legal intercept via carrier** | Wiretaps implemented at the carrier network level |
| **IMSI catchers using valid credentials** | Devices with access to legitimate network keys |
| **SS7 attacks** | Attacks on the telecom backbone, not local radio |
| **Signalling content without a Shannon modem** | Identity requests, null ciphers and broadcast priorities are only visible through the modem diagnostic interface (section 2.10, OEM builds on Shannon modems). Other devices rely on the indirect methods |
| **The cipher in use (sideload / system)** | Android does not expose it to apps. A step to 2G is reported as "downgraded to 2G (cipher unknown)"; a null cipher on 3G/4G/5G is not seen without the privileged modem sources (sections 2.9-2.10) |
| **Cell info before Android 10** | The cell info request (section 8.4) needs Android 10+. Older phones see only the updates the modem pushes, which are rare with the screen off |
| **Place-based rules without location** | Section 2.12 rules need a fresh location fix and learn in memory only: they start again with every scanning process |

### 7.2 False Positive Scenarios

| Scenario | Why It Triggers | Mitigation |
|----------|-----------------|------------|
| **5G beam steering** | Frequent handoffs in 5G mmWave | Same-carrier 5G-to-5G changes while stationary are not reported on aggressive-handoff carriers or below an IMSI score of 40 |
| **Rural / roaming 2G fallback** | Real step to 2G | Still reported (at least MEDIUM); HIGH needs an unknown cell, CRITICAL a further indicator (section 2.1) |
| **Edge of coverage** | Oscillating between towers | Detected as oscillation pattern |
| **Network congestion** | Load balancing causes handoffs | Quick return pattern detected |
| **Carrier maintenance** | Temporary tower outages | Trust score reduces impact |
| **Indoor/outdoor transitions** | Signal changes rapidly | Movement context considered |
| **New legitimate towers** | Tower appears as unknown | Builds trust over time |
| **Rural areas with few towers** | Limited tower options | Familiar area tracking |

### 7.3 Environmental Factors

| Factor | Impact on Detection |
|--------|---------------------|
| **Dense urban areas** | More handoffs, more potential false positives |
| **Underground/buildings** | Signal changes may appear anomalous |
| **Moving vehicles** | Expected handoffs, reduced sensitivity |
| **International travel** | Different MCC-MNC codes appear |
| **Carrier switching** | MVNO/roaming may trigger alerts |

### 7.4 Technical Limitations

```kotlin
// From CellularMonitor.kt - rate limits of the monitor's own anomaly list
internal const val MIN_ANOMALY_INTERVAL_MS = 3_000L      // between anomalies of the same type
internal const val GLOBAL_ANOMALY_COOLDOWN_MS = 1_500L   // between low-priority anomalies of any type

// Location staleness affects movement analysis
private const val LOCATION_STALENESS_THRESHOLD_MS = 30_000L // 30 seconds
```

The limits are kept per SIM (section 8.4). Suspicious network IDs and downgrades to 2G are evaluated even during the global cooldown and have no per-type limit (`anomalyTypeIntervalMs`). `updateScanTiming()` no longer changes these limits; it sets the cell info poll interval (section 8.4). `CellularDetectionHandler` applies a second per-detection-method limit (`CellularReportRateLimiter` in `CellularDetectionPolicy.kt`, the "Anomaly Cooldown" setting `minAnomalyIntervalMs`, default 60 seconds, on the monotonic clock). Downgrades to 2G, suspicious network IDs, privileged-source anomalies and anything more severe than the last report of the same method bypass it. `STATIONARY_CELL_CHANGE`, `CELL_TOWER_CHANGE` and `UNKNOWN_CELL_FAMILIAR_AREA` share one window (`CELL_TOWER_CHANGE`). An anomaly held back by this limit is deferred, not discarded: it is evaluated again on the next emission of the anomaly list or by a retry timer.

---

## 8. Technical Reference

### 8.1 Encryption Cipher Reference

The heuristics do not read the cipher: a stored cellular detection says "Cipher: not readable by the app" (`CellularDetectionHandlerDescriptions.kt`), and the radio-class enum of section 8.2 describes generations, not measured ciphers. The table below is background for reading a downgrade report; only the privileged modem sources (sections 2.9-2.10) report an actual algorithm.

**Detailed Cipher Information:**

| Generation | Cipher | Security Level | Vulnerability |
|------------|--------|----------------|---------------|
| **2G (GSM)** | A5/0 | None | Plaintext transmission |
| **2G (GSM)** | A5/1 | Very Weak | Crackable in real-time with $1000 hardware |
| **2G (GSM)** | A5/2 | Very Weak | Export cipher, even weaker (deprecated) |
| **2G (GSM)** | A5/3 (KASUMI) | Moderate | Rarely deployed on 2G |
| **3G (UMTS)** | KASUMI | Moderate | Known weaknesses, requires significant resources |
| **4G (LTE)** | 128-bit EEA1-3 (SNOW 3G, AES, ZUC) | Strong | Considered secure, but can be forced to 2G |
| **5G (NR)** | 128-bit NEA1-3 + SUCI | Very Strong | Subscriber identity protected |

### 8.2 Network Generation Security Comparison

```mermaid
flowchart TB
    subgraph SECURITY_COMPARISON ["Security by Network Generation"]
        direction LR

        subgraph GEN_2G ["2G (GSM)"]
            direction TB
            2G_1["Authentication: ONE-WAY"]
            2G_2["Encryption: A5/1"]
            2G_3["IMSI: EXPOSED"]
            2G_4["Crack Time: REAL-TIME"]
            style 2G_1 fill:#ff0000,color:#fff
            style 2G_2 fill:#ff0000,color:#fff
            style 2G_3 fill:#ff0000,color:#fff
            style 2G_4 fill:#ff0000,color:#fff
        end

        subgraph GEN_3G ["3G (UMTS)"]
            direction TB
            3G_1["Authentication: MUTUAL"]
            3G_2["Encryption: KASUMI"]
            3G_3["IMSI: EXPOSED"]
            3G_4["Crack Time: Days-Weeks"]
            style 3G_1 fill:#00aa00,color:#fff
            style 3G_2 fill:#ffaa00,color:#000
            style 3G_3 fill:#ff0000,color:#fff
            style 3G_4 fill:#ffaa00,color:#000
        end

        subgraph GEN_4G ["4G (LTE)"]
            direction TB
            4G_1["Authentication: MUTUAL"]
            4G_2["Encryption: 128-bit"]
            4G_3["IMSI: EXPOSED*"]
            4G_4["Crack Time: Impractical"]
            style 4G_1 fill:#00aa00,color:#fff
            style 4G_2 fill:#00aa00,color:#fff
            style 4G_3 fill:#ffaa00,color:#000
            style 4G_4 fill:#00aa00,color:#fff
        end

        subgraph GEN_5G ["5G (NR)"]
            direction TB
            5G_1["Authentication: STRONG"]
            5G_2["Encryption: 128-bit"]
            5G_3["IMSI: PROTECTED"]
            5G_4["Crack Time: Impractical"]
            style 5G_1 fill:#00aa00,color:#fff
            style 5G_2 fill:#00aa00,color:#fff
            style 5G_3 fill:#00aa00,color:#fff
            style 5G_4 fill:#00aa00,color:#fff
        end
    end
```

```kotlin
// From CellularMonitor.kt - classes of radio technology, not measured ciphers
enum class EncryptionStrength(val displayName: String, val description: String) {
    STRONG("4G/5G", "4G/5G radio: phone and network authenticate each other. Cipher in use not readable by the app"),
    MODERATE("3G", "3G radio: phone and network authenticate each other. Cipher in use not readable by the app"),
    WEAK("2G (cipher unknown)", "2G radio: the phone cannot verify the tower and 2G ciphers are weak or can be switched off. Cipher in use not readable by the app"),
    NONE("None", "No encryption"), // not produced by the heuristics; kept for analyses of older builds
    UNKNOWN("Unknown", "Radio technology not reported")
}

// From CellularScoring.kt (CellularMonitor.getNetworkGeneration delegates here)
@Suppress("DEPRECATION")
fun generation(networkType: Int): Int = when (networkType) {
    TelephonyManager.NETWORK_TYPE_GPRS,
    TelephonyManager.NETWORK_TYPE_EDGE,
    TelephonyManager.NETWORK_TYPE_CDMA,
    TelephonyManager.NETWORK_TYPE_1xRTT,
    TelephonyManager.NETWORK_TYPE_IDEN,
    TelephonyManager.NETWORK_TYPE_GSM -> 2

    TelephonyManager.NETWORK_TYPE_UMTS,
    TelephonyManager.NETWORK_TYPE_EVDO_0,
    TelephonyManager.NETWORK_TYPE_EVDO_A,
    TelephonyManager.NETWORK_TYPE_HSDPA,
    TelephonyManager.NETWORK_TYPE_HSUPA,
    TelephonyManager.NETWORK_TYPE_HSPA,
    TelephonyManager.NETWORK_TYPE_EVDO_B,
    TelephonyManager.NETWORK_TYPE_EHRPD,
    TelephonyManager.NETWORK_TYPE_HSPAP,
    TelephonyManager.NETWORK_TYPE_TD_SCDMA -> 3

    TelephonyManager.NETWORK_TYPE_LTE,
    TelephonyManager.NETWORK_TYPE_IWLAN -> 4

    TelephonyManager.NETWORK_TYPE_NR -> 5

    else -> 0
}
```

`CellularScoring.radioSecurity` maps generation 4-5 to `STRONG`, 3 to `MODERATE`, 2 to `WEAK` and an unknown generation to `UNKNOWN`. An unknown radio type is never read as the weakest class and never counts as a downgrade.

### 8.3 Signal Strength Reference

```mermaid
flowchart LR
    subgraph SIGNAL ["Signal Strength Scale (dBm)"]
        direction TB
        SIG_SUSP["-55 or better<br/>SUSPICIOUS"]
        SIG_EXC["-55 to -70<br/>Excellent"]
        SIG_GOOD["-70 to -85<br/>Good"]
        SIG_FAIR["-85 to -100<br/>Fair"]
        SIG_POOR["-100 to -110<br/>Poor"]
        SIG_VPOOR["Below -110<br/>Very Poor"]

        style SIG_SUSP fill:#cc0000,color:#fff
        style SIG_EXC fill:#00aa00,color:#fff
        style SIG_GOOD fill:#88cc00,color:#000
        style SIG_FAIR fill:#ffaa00,color:#000
        style SIG_POOR fill:#ff6600,color:#fff
        style SIG_VPOOR fill:#ff4400,color:#fff
    end
```

```kotlin
// From CellularMonitorScoring.kt
private fun getSignalQuality(signalDbm: Int): String {
    return when {
        signalDbm >= -70 -> "Excellent"
        signalDbm >= -85 -> "Good"
        signalDbm >= -100 -> "Fair"
        signalDbm >= -110 -> "Poor"
        else -> "Very Poor"
    }
}

```

| Signal (dBm) | Quality | Notes |
|--------------|---------|-------|
| >= -55 | **Unusually strong** (LTE/NR RSRP; UMTS RSCP from -45; no threshold for GSM/CDMA) | May indicate close IMSI catcher or DRTbox |
| -55 to -70 | Excellent | Very close to tower |
| -70 to -85 | Good | Normal strong signal |
| -85 to -100 | Fair | Typical indoor signal |
| -100 to -110 | Poor | Edge of coverage |
| < -110 | Very Poor | Likely to drop connection |

The level is `CellSignalStrength.getDbm()`, which is a different quantity per technology: RSSI on GSM/CDMA, RSCP on UMTS, RSRP on LTE/NR. RSRP reads some 20-30 dB below RSSI for the same link, so the scale above is approximate across technologies, and signal spikes are only judged within one kind (section 2.5).

### 8.4 Cell Info Inputs: Polling and SIMs

- **Polling (`CellularMonitorPolling.kt`).** On Android 10+ the monitor asks the modem for fresh cell info with `TelephonyManager.requestCellInfoUpdate` every 3 seconds by default; the interval is the user's cellular scan interval (`updateScanTiming`, 1-300 s). The answer takes the same path as an update the modem pushes. Below Android 10 only pushed updates (`onCellInfoChanged`) are seen.
- **One watcher per SIM (`CellularMonitorSubscriptions.kt`).** Every active subscription has its own `SimTrack`: previous cell, cell history, generation chain, rate limits, neighbour / timing advance records and place-based rules, fed by a callback and a cell info request through that subscription's own `TelephonyManager`. The trusted-cell table, tower list and timeline are shared. Without the subscription list there is one watcher on the default `TelephonyManager`.
- **Baseline gate (`CellularMonitorRestore.kt`).** After a restart, serving-cell snapshots wait (at most 10 s) until the stored trusted cells and towers are loaded, so the first evaluation is not made against an empty baseline.

### 8.5 Test Mode

`testmode/scanner/CellularTestFeed.kt` feeds a scenario's serving cell through a separate, real `CellularMonitor` running as a replay session (no telephony listener, no cell info request, nothing read from or written to the cellular tables), after three snapshots of an ordinary 4G cell of the same network, so a 2G scenario is seen as a downgrade. A signal-spike scenario starts from a weaker cell of its own technology instead, and a rapid-switching scenario hops between made-up cells. Its anomalies go through `CellularDetectionHandler.evaluateAnomaly`: the monitor's analysis decides whether there is an anomaly and the handler's settings, severity gate and rate limit decide whether it becomes a detection.

---

## 9. Legal Context

### 9.1 United States Federal Law

The app's own legal wording is the privacy-concern list of the `STINGRAY_IMSI` entry in `data/model/DeviceTypeInfoEntries.kt` (for example "No warrant required in many jurisdictions (pen register theory)").

**Key Federal Considerations:**
- DOJ policy (2015) requires warrants for federal agencies
- **US v. Carpenter (2018)**: Cell location data requires warrant
- Border zones (within 100 miles): Lower warrant requirements
- National security exceptions may apply

### 9.2 State-Specific Laws

```mermaid
flowchart TB
    subgraph STATE_LAWS ["State IMSI Catcher Regulations"]
        direction TB

        subgraph WARRANT_REQ ["Warrant Required"]
            CA["California"]
            WA["Washington"]
            MD["Maryland"]
            VA["Virginia"]
            style CA fill:#00aa00,color:#fff
            style WA fill:#00aa00,color:#fff
            style MD fill:#00aa00,color:#fff
            style VA fill:#00aa00,color:#fff
        end

        subgraph STRONG_PRIVACY ["Strong Privacy Laws"]
            IL["Illinois<br/>(Two-party consent)"]
            style IL fill:#88cc00,color:#000
        end

        subgraph NO_SPECIFIC ["No Specific Regulation"]
            OTHER["Many Other States<br/>(Federal guidelines only)"]
            style OTHER fill:#ffaa00,color:#000
        end
    end
```

| State | Requirement | Notes |
|-------|-------------|-------|
| **California** | Warrant required | Public reporting required |
| **Washington** | Warrant required | Strong privacy protections |
| **Maryland** | Warrant required | State v. Andrews precedent |
| **Illinois** | Two-party consent | Electronic surveillance restrictions |
| **Virginia** | Warrant required | Since 2015 |
| **Many States** | No specific regulation | Rely on federal guidelines |

### 9.3 Law Enforcement Users

- **FBI**: Primary federal user
- **DEA**: Drug enforcement operations
- **US Marshals**: Fugitive tracking (often with DRTbox)
- **Secret Service**: Protective operations
- **CBP/ICE**: Border and immigration enforcement
- **Local Police**: Many departments via federal grants

**Note:** Many local police departments have acquired StingRay devices through federal grants, often with non-disclosure agreements (NDAs) with Harris Corporation that prevent disclosure of usage.

### 9.4 User Rights

If you believe you're being surveilled:

1. **Document** time, location, and detection details
2. **Note patterns** (same location, following you)
3. **File FOIA requests** with local police/FBI
4. **Contact digital rights organizations** (EFF, ACLU)
5. **Consult an attorney** specializing in surveillance law
6. **If immediate threat**: Enable airplane mode, use encrypted apps only

---

## 10. Changelog

### Version History

| Version | Date | Changes |
|---------|------|---------|
| 1.0.0 | Initial | Core detection system implemented |
| 1.1.0 | Update | Added IMSI catcher scoring system (0-100%) |
| 1.2.0 | Update | Improved false positive reduction with pattern analysis |
| 1.3.0 | Update | Added 5G (NR) support with NCI handling |
| 1.4.0 | Update | Added stationary cell change pattern heuristics |
| 1.5.0 | Update | Added quick return and oscillation pattern detection |
| 1.6.0 | Update | Added comprehensive AI analysis prompt generation |
| 1.7.0 | Update | Added enhanced IMSI score with LAC/TAC/CellID pattern analysis |
| 1.8.0 | Update | Added Mermaid diagrams and visual documentation |
| 1.9.0 | Update (app v0.1.19) | Shannon modem diagnostics: rules table, 4G RRC decoding (redirect and handover to 2G, radio-link and handover security, broadcast reselection priorities), plain-IMSI-request outcome rule |
| 1.10.0 | Current | Rules moved to `CellularScoring.kt`; "downgraded to 2G (cipher unknown)" wording and score floor 50; same-technology signal comparison; corroboration floor; US carrier MNC term removed; stricter cell trust (full cell key, 24 h age, one sighting per 10 min, hold after an anomaly); cell info polling; one watcher per SIM; place-based rules and timing advance history; "Allow 2G" guidance; "Cell ID Change" pattern replaced by "Unknown Cell Tower"; monitor rate limits 3 s / 1.5 s |

### Detection Method Implementation Timeline

- **Downgrade to 2G (formerly "Encryption Downgrade")**: Initial release
- **Suspicious Network Parameters**: Initial release
- **LAC/TAC Anomaly Detection**: Initial release
- **Cell ID Pattern Analysis**: v1.7.0
- **Signal Strength Anomalies**: Initial release
- **Stationary Cell Change Patterns**: v1.4.0
- **Rapid Cell Switching**: Initial release
- **Unknown Cell in Familiar Area**: Initial release
- **Same-carrier 5G handoff suppression**: v1.3.0
- **Pattern-based False Positive Reduction**: v1.5.0
- **Shannon modem signalling rules (NAS, 4G RRC)**: v1.9.0
- **Corroboration floor, place-based rules, timing advance history**: v1.10.0

---

## Appendix A: User Verification Methods

### Samsung Devices

Dial `*#0011#` to access ServiceMode and view:
- Cell ID
- LAC/TAC
- MCC-MNC
- Network type
- Signal strength

### Other Android Devices

Use apps like **Network Cell Info Lite** to view:
- Serving cell information
- Neighboring cells
- Signal measurements
- Network parameters

### Verification Steps

```mermaid
flowchart LR
    subgraph VERIFY ["Cell Verification Process"]
        direction TB
        V1["Get Cell ID from<br/>detection alert"] --> V2["Search cellmapper.net<br/>or opencellid.org"]
        V2 --> V3{Cell ID<br/>found?}
        V3 -->|No| V4["HIGH SUSPICION<br/>Likely fake tower"]
        V3 -->|Yes| V5{Location<br/>matches?}
        V5 -->|No| V6["HIGH SUSPICION<br/>Cell ID spoofed"]
        V5 -->|Yes| V7["Lower suspicion<br/>Likely legitimate"]

        style V4 fill:#cc0000,color:#fff
        style V6 fill:#cc0000,color:#fff
        style V7 fill:#00aa00,color:#fff
    end
```

1. **Check if cell exists in public databases:**
   - cellmapper.net
   - opencellid.org
   - If Cell ID doesn't appear, it may be fake

2. **Check if cell appears in multiple locations:**
   - Real towers are FIXED - they don't move
   - If same Cell ID appears in different locations = FAKE

3. **Monitor Timing Advance (if available):**
   - TA indicates distance to tower
   - IMSI catchers may have inconsistent TA values; the app compares LTE/GSM timing advance with the same cell's earlier readings at the same spot (section 2.12)

---

## Appendix B: High-Risk Locations

IMSI catchers are more commonly deployed at:

```mermaid
flowchart TB
    subgraph RISK_LOCATIONS ["IMSI Catcher Deployment Risk by Location"]
        direction TB

        subgraph HIGH_RISK ["HIGH LIKELIHOOD"]
            direction LR
            HR1["Protests &<br/>Demonstrations"]
            HR2["Government<br/>Buildings"]
            HR3["Airports &<br/>Border Crossings"]
            HR4["Prisons &<br/>Jails"]
            HR5["High-Profile<br/>Events"]
            style HR1 fill:#cc0000,color:#fff
            style HR2 fill:#cc0000,color:#fff
            style HR3 fill:#cc0000,color:#fff
            style HR4 fill:#cc0000,color:#fff
            style HR5 fill:#cc0000,color:#fff
        end

        subgraph MOD_RISK ["MODERATE LIKELIHOOD"]
            direction LR
            MR1["Major Public<br/>Events"]
            MR2["Tourist Areas<br/>in Cities"]
            MR3["Near Foreign<br/>Embassies"]
            style MR1 fill:#ffaa00,color:#000
            style MR2 fill:#ffaa00,color:#000
            style MR3 fill:#ffaa00,color:#000
        end

        subgraph LOW_RISK ["LOWER LIKELIHOOD"]
            direction LR
            LR1["Residential<br/>Areas"]
            LR2["Rural<br/>Areas"]
            LR3["Late Night<br/>Quiet Areas"]
            style LR1 fill:#88cc00,color:#000
            style LR2 fill:#88cc00,color:#000
            style LR3 fill:#88cc00,color:#000
        end
    end
```

**HIGH LIKELIHOOD:**
- Protests, demonstrations, political gatherings
- Near government buildings (federal, state, local)
- Airports, border crossings (CBP deployment)
- Prisons/jails (contraband phone detection)
- High-profile events (conferences, summits)

**MODERATE LIKELIHOOD:**
- Major public events (concerts, sports)
- Tourist areas in major cities
- Near foreign embassies/consulates

**LOWER LIKELIHOOD:**
- Residential neighborhoods (unless targeted)
- Rural areas
- Late night in quiet areas (unless following someone)

---

*This documentation is based on the actual implementation in `CellularMonitor.kt` (and its `CellularMonitor*.kt` extension files), `CellularScoring.kt`, `CellularNeighbourWatch.kt`, `CellularNeighbourhoodWatch.kt`, `CellularTwoGGuidance.kt`, `CellularDetectionHandler.kt` (+ `CellularDetectionPolicy.kt`), `service/telephony/` and `shannon/`. All thresholds, scoring values, and detection methods are extracted directly from the source code.*
