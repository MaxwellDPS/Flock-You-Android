package com.flockyou.monitoring

// LLM context text of SatelliteDetectionHeuristics (satellite and GNSS research notes) and the analysis prompt.

internal val SATELLITE_LLM_SURVEILLANCE_CONCERNS = """
            |## Why Satellite-Based Surveillance is Concerning
            |
            |1. **Harder to Audit**: Satellite infrastructure is controlled by a small number of operators,
            |   making it difficult to audit for surveillance capabilities compared to terrestrial networks.
            |
            |2. **Forced Downgrade Risk**: An attacker could jam terrestrial signals to force a device onto
            |   satellite, where interception may be easier or less regulated.
            |
            |3. **Cross-Border Implications**: Satellite communications may traverse different jurisdictions
            |   with varying legal protections for communications privacy.
            |
            |4. **Less Encryption Scrutiny**: NTN protocols are newer and may have implementation weaknesses
            |   that haven't been as thoroughly audited as mature terrestrial protocols.
            |
            |5. **Location Tracking**: Satellite connections require precise location data for pointing,
            |   which could be exploited for tracking if the system is compromised.
        """.trimMargin()

internal val SATELLITE_LLM_LEGITIMATE_USE_CASES = """
            |## Legitimate Satellite Connection Scenarios
            |
            |Satellite connectivity is NOT inherently suspicious. Normal scenarios include:
            |
            |1. **Remote Areas**: Hikers, campers, and travelers in areas without cellular coverage
            |2. **Maritime**: Ships at sea rely on satellite for all communications
            |3. **Aviation**: Aircraft use satellite for passenger connectivity and cockpit comms
            |4. **Emergency SOS**: iPhone and Pixel devices can send emergency messages via satellite
            |5. **Natural Disasters**: When terrestrial infrastructure is damaged
            |6. **Rural Areas**: Farms, ranches, and rural communities with poor cellular coverage
            |7. **International Roaming**: Some areas lack roaming agreements but have satellite coverage
            |
            |**Key Question**: Is satellite the ONLY viable connection option for this location and time?
        """.trimMargin()

internal val SATELLITE_LLM_SUSPICIOUS_INDICATORS = """
            |## Indicators of Suspicious Satellite Activity
            |
            |**High Confidence Indicators (likely surveillance/spoofing):**
            |- RTT latency < 20ms on claimed satellite connection (physically impossible)
            |- Satellite connection while indoors/underground (signal cannot reach)
            |- Unknown satellite provider not matching any known operator
            |- NTN band frequencies outside allocated spectrum
            |- Immediate satellite handoff after phone call (targeting pattern)
            |
            |**Medium Confidence Indicators (investigate further):**
            |- Satellite connection in urban area with excellent coverage
            |- Rapid switching between satellite and terrestrial
            |- Signal strength too strong for satellite (-70 dBm or better)
            |- Claimed GEO satellite with LEO timing, or vice versa
            |- HARQ processes configured for terrestrial instead of NTN
            |
            |**Low Confidence Indicators (may be normal):**
            |- Satellite connection in semi-rural area
            |- Temporary satellite during network congestion
            |- Satellite during carrier maintenance window
            |
            |**Analysis Approach**: Look for MULTIPLE indicators occurring together.
            |A single indicator may be benign; several together increase concern.
        """.trimMargin()

internal val SATELLITE_LLM_USER_EXPLANATION_TEMPLATE = """
            |## Explaining Satellite Anomaly to User
            |
            |When communicating findings, consider:
            |
            |1. **Context First**: Explain what normal satellite behavior looks like
            |2. **Specific Observation**: What exactly was detected that's unusual
            |3. **Possible Explanations**: Both benign and concerning interpretations
            |4. **Confidence Level**: How certain we are this is malicious
            |5. **Recommended Actions**: What the user can do to protect themselves
            |
            |**Avoid**:
            |- Technical jargon without explanation
            |- Alarming the user unnecessarily
            |- Presenting low-confidence findings as definite threats
            |- Ignoring legitimate explanations
            |
            |**Example balanced explanation**:
            |"Your device connected to satellite service despite having good cellular signal.
            |This is unusual because satellite is typically only used when no other option exists.
            |While this could indicate a potential interception attempt, it might also be a
            |temporary network routing decision. We recommend monitoring for recurrence and
            |avoiding sensitive communications until the behavior stops."
        """.trimMargin()

internal val SATELLITE_LLM_TECHNICAL_REFERENCE = """
            |## Technical Reference for Satellite Analysis
            |
            |### Orbit Types and Expected Latencies
            |- **LEO** (Low Earth Orbit, 200-2000km): 20-80ms RTT
            |  - Examples: Starlink (540km), Iridium (780km), Globalstar (1400km)
            |  - Satellites move fast, typical pass: 10-15 minutes
            |  - Doppler shift: 20-50 kHz due to high velocity
            |
            |- **MEO** (Medium Earth Orbit, 2000-35786km): 80-200ms RTT
            |  - Examples: O3b (8000km), GPS (20200km)
            |  - Longer passes, moderate Doppler
            |
            |- **GEO** (Geostationary, 35786km): 250-600ms RTT
            |  - Examples: Inmarsat, ViaSat
            |  - Satellite appears stationary, no Doppler from orbital motion
            |  - Cannot cover polar regions (above ~76 latitude)
            |
            |### 3GPP NTN Frequency Bands
            |- **L-band** (n253/n254/n255): 1525-1559 MHz DL, 1626-1660 MHz UL
            |- **S-band** (n256): 1980-2010 MHz UL, 2170-2200 MHz DL
            |- **Ka-band** (n510/n511, future): 17.7-20.2 GHz DL, 27.5-30 GHz UL
            |
            |### Provider Identification
            |- **T-Mobile Starlink**: "T-Mobile SpaceX", "T-Satellite", MCC 310 MNC 260
            |- **Skylo (Pixel)**: "Skylo", "Satellite SOS", NB-IoT NTN
            |- **Apple/Globalstar**: Emergency SOS only, proprietary protocol
            |
            |### Physical Constraints
            |- Light speed: ~3.3 microseconds per km (one way)
            |- Min RTT from LEO (500km): ~3.3ms physics + ~15ms processing = ~18ms
            |- Min RTT from GEO (36000km): ~240ms physics + processing = ~280ms
            |- Satellite signal CANNOT penetrate indoors without direct sky view
        """.trimMargin()

internal const val GNSS_LLM_EPHEMERIS_EXPLANATION = """
Ephemeris data contains precise orbital parameters for each satellite, allowing the receiver
to calculate satellite positions at any given time.

KEY POINTS:
- Valid for approximately 4 hours (must be periodically refreshed)
- Broadcast by each satellite in 30-second frames
- Contains: satellite position (X, Y, Z), velocity, clock corrections
- Cold start requires ~30 seconds to download ephemeris
- Hot start uses cached ephemeris for faster fix

SPOOFING RELEVANCE:
- Spoofed signals must provide valid ephemeris to be believable
- Stale ephemeris (wrong satellite positions) can be detected
- Cross-check predicted vs actual satellite positions
- Ephemeris age > 4 hours is suspicious if receiver claims fresh data
"""

internal const val GNSS_LLM_PRN_CODE_EXPLANATION = """
PRN (Pseudo-Random Noise) codes are unique binary sequences that identify each satellite.

KEY POINTS:
- GPS C/A code: 1023 chips, 1 millisecond period
- Each satellite has unique PRN (PRN 1-32 for GPS)
- Receiver correlates received signal with known PRN codes
- Correlation peak indicates satellite presence and timing

SPOOFING RELEVANCE:
- Spoofer must generate correct PRN for claimed satellite
- GPS C/A codes are publicly documented (easy to spoof)
- Military P(Y) codes are encrypted (very hard to spoof)
- Galileo OSNMA adds cryptographic authentication to PRN

HOW DETECTION WORKS:
- If multiple "satellites" have identical PRN correlation = spoofing
- PRN code phase can reveal timing manipulation
- Cross-correlation between multiple receivers can detect spoofed PRN
"""

internal const val GNSS_LLM_MULTI_CONSTELLATION_EXPLANATION = """
Modern receivers use multiple GNSS constellations for improved performance and integrity.

AVAILABLE CONSTELLATIONS:
- GPS (USA): 31 satellites, L1/L2/L5 frequencies
- GLONASS (Russia): 24 satellites, FDMA-based, G1/G2/G3 frequencies
- Galileo (EU): 30 satellites, E1/E5/E6 frequencies, has OSNMA authentication
- BeiDou (China): 45+ satellites, B1/B2/B3 frequencies
- QZSS (Japan): 4 satellites, regional augmentation
- IRNSS/NavIC (India): 7 satellites, regional system

SPOOFING DEFENSE:
- Attacker must spoof ALL constellations coherently
- Different frequencies make simultaneous spoofing difficult
- GLONASS uses FDMA (frequency division) vs CDMA - different spoofing approach needed
- Cross-constellation position comparison can detect inconsistencies
- If GPS is anomalous but GLONASS is normal = selective attack
"""

internal const val GNSS_LLM_RAIM_EXPLANATION = """
RAIM (Receiver Autonomous Integrity Monitoring) is a built-in integrity check.

HOW IT WORKS:
- Requires 5+ satellites to DETECT a single faulty signal
- Requires 6+ satellites to EXCLUDE the faulty signal
- Computes position using different satellite subsets
- Inconsistent subsets indicate faulty measurement
- Provides Horizontal Protection Level (HPL) estimate

LIMITATIONS:
- Cannot detect multiple simultaneous faults
- Assumes at most one satellite is faulty
- May not detect sophisticated coordinated spoofing
- Performance depends on satellite geometry (DOP)

ADVANCED RAIM (ARAIM):
- Uses dual-frequency measurements
- Includes satellite clock/ephemeris error bounds
- Provides vertical protection levels for aviation
"""

internal const val GNSS_LLM_SIGNAL_STRENGTH_PHYSICS = """
GNSS signal strength is governed by the link budget equation.

SPACE-TO-EARTH PATH:
- Satellite transmit power: ~50W (GPS)
- Free space path loss: ~180 dB at 20,200 km
- Received power at Earth: ~-160 dBW (very weak!)
- Equivalent to a 25-watt bulb viewed from 10,000 miles

ELEVATION EFFECTS:
- High elevation (>60 deg): shortest path, strongest signal
- Low elevation (<10 deg): longest path through atmosphere, weakest signal
- Typical variation: 10-20 dB across sky
- Signal at 5 degrees elevation should be 10-15 dB weaker than at 60 degrees

SPOOFING SIGNATURES:
- All satellites same strength = single terrestrial transmitter
- Low elevation satellite with high signal = physically impossible without nearby source
- Signal > 55 dB-Hz suggests terrestrial transmitter (too strong for space)
"""

internal const val GNSS_LLM_TIME_POSITION_RELATIONSHIP = """
GPS position and time are fundamentally linked through the speed of light.

CORE RELATIONSHIP:
- Position error (meters) = Time error (seconds) x 299,792,458 m/s
- 1 nanosecond timing error = 0.3 meters position error
- 1 microsecond timing error = 300 meters position error
- 1 millisecond timing error = 300 kilometers position error!

MEACONING ATTACK IMPLICATION:
- Replay attack delays real signal by some amount
- Delay causes position error proportional to delay
- To move target 1 km, need ~3 microsecond delay
- Time comparison with NTP can reveal meaconing

DETECTION APPROACH:
- Compare GPS time with NTP (network time)
- NTP accuracy ~10-50 ms, GPS accuracy ~100 ns
- If GPS time differs from NTP by > 1 second = suspicious
- Large time jump correlates with position jump = attack signature
"""

internal const val GNSS_LLM_GALILEO_OSNMA_EXPLANATION = """
OSNMA (Open Service Navigation Message Authentication) is Galileo's anti-spoofing feature.

HOW IT WORKS:
- Cryptographic signatures on navigation messages
- Uses TESLA protocol for broadcast authentication
- Keys released with delay (loose time synchronization required)
- Receiver can verify message authenticity after key release

OPERATIONAL STATUS:
- Initial service started August 2023
- Full operational capability expected 2024-2025
- Requires OSNMA-capable receiver
- Software update may enable existing receivers

LIMITATIONS:
- Requires ~10-15 minutes of data for initial authentication
- Loose time synchronization required (from other GNSS or NTP)
- Currently only Galileo supports OSNMA
- Not real-time (delayed authentication)

SPOOFING DETECTION:
- Authentication failure = CONFIRMED spoofing of Galileo signals
- Even if GPS is spoofed, Galileo can provide integrity
- Combined GPS + authenticated Galileo = strong defense
"""

internal val GNSS_LLM_ATTACK_SCENARIO_DESCRIPTIONS = mapOf(
            "KREMLIN_CIRCLE" to """
Russian GPS Spoofing Pattern (documented since 2017):
- Location: Around Kremlin, Black Sea, Syria, Libya
- Effect: GPS shows wrong position (often at airport)
- Pattern: Circular spoofing zone centered on protected site
- Signature: GPS affected, GLONASS typically unaffected
- Purpose: Protect VIPs and sensitive facilities from GPS-guided threats
- Scale: Can affect ships, aircraft, phones within several km radius
""",
            "IRANIAN_MEACONING" to """
Iranian-Style GPS Capture (RQ-170 drone, 2011):
- Technique: Record real GPS signals, replay with modifications
- Effect: Gradual position drift toward desired location
- Signature: Steady drift in consistent direction
- Detection: Position drifting 5+ m/s consistently
- Purpose: Lead vehicle/aircraft to wrong destination
- Defense: INS cross-check, multi-constellation, velocity sanity check
""",
            "PERSONAL_JAMMER" to """
Personal Privacy Device (PPD) - Common illegal device:
- Purchase: Widely available online despite illegality
- Range: 5-50 meters typical, up to 500m for powerful units
- Effect: Complete GPS denial in affected area
- Users: Truckers avoiding tracking, criminals, privacy-concerned
- Detection: Sudden signal loss, recovery when source moves away
- Legality: Illegal in most countries (FCC fines up to $100K in US)
""",
            "POKEMON_SPOOFER" to """
Gaming/Location Spoofer (software-based):
- Technique: Mock location provider on device
- Effect: Fake location reported to apps
- Limitation: Does NOT affect raw GNSS measurements
- Detection: Raw measurements normal but Location API shows impossible position
- Purpose: Gaming (Pokemon GO), dating apps, employee tracking avoidance
- Note: This is LOCAL to the device, not a radio attack
"""
        )

/**
 * Get analysis prompt for a specific anomaly
 */
fun SatelliteDetectionHeuristics.LLMAnalysisContext.getAnalysisPrompt(
    anomalyType: String,
    anomalyDescription: String,
    technicalDetails: Map<String, Any>
): String {
    return """
        |# Satellite Anomaly Analysis Request
        |
        |## Anomaly Type
        |$anomalyType
        |
        |## Description
        |$anomalyDescription
        |
        |## Technical Details
        |${technicalDetails.entries.joinToString("\n") { "- ${it.key}: ${it.value}" }}
        |
        |## Context
        |$LEGITIMATE_USE_CASES
        |
        |$SUSPICIOUS_INDICATORS
        |
        |## Analysis Required
        |1. Is this anomaly consistent with legitimate satellite use or potential surveillance?
        |2. What is the confidence level of this assessment (LOW/MEDIUM/HIGH)?
        |3. What additional information would help clarify the situation?
        |4. What immediate actions should the user consider?
        |
        |Please provide a balanced analysis considering both benign and malicious explanations.
    """.trimMargin()
}
