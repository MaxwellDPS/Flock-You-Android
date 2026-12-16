package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.CellularPattern
import com.flockyou.data.CellularThresholds
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.service.CellularMonitor
import com.flockyou.service.telephony.isOemTelephonyType
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Detection Handler for Cellular Network Anomalies
 *
 * Handles detection and analysis of cellular network anomalies that may indicate
 * IMSI catchers (StingRay), cell site simulators, or other cellular surveillance devices.
 *
 * Detection Methods (Implemented - feasible on stock Android):
 * - CELL_ENCRYPTION_DOWNGRADE: 5G/4G to 2G downgrade (weak/no encryption)
 * - CELL_SUSPICIOUS_NETWORK: Invalid or test MCC-MNC codes
 * - CELL_TOWER_CHANGE: Unexpected cell tower changes while stationary
 * - CELL_RAPID_SWITCHING: Abnormal tower switching patterns
 * - CELL_SIGNAL_ANOMALY: Sudden signal strength changes
 * - CELL_LAC_TAC_ANOMALY: Location area code changes without cell change
 *
 * Pattern-to-AnomalyType Mapping:
 * - ENCRYPTION_DOWNGRADE       -> AnomalyType.ENCRYPTION_DOWNGRADE
 * - SUSPICIOUS_NETWORK_ID      -> AnomalyType.SUSPICIOUS_NETWORK
 * - CELL_ID_CHANGE             -> AnomalyType.CELL_TOWER_CHANGE, STATIONARY_CELL_CHANGE
 * - RAPID_CELL_SWITCHING       -> AnomalyType.RAPID_CELL_SWITCHING
 * - SIGNAL_SPIKE               -> AnomalyType.SIGNAL_SPIKE
 * - LAC_TAC_ANOMALY            -> AnomalyType.LAC_TAC_ANOMALY
 * - UNKNOWN_CELL_TOWER         -> AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA
 * - NEIGHBOUR_LIST_COLLAPSE    -> AnomalyType.NEIGHBOUR_LIST_COLLAPSE (also switches the rule off at the monitor)
 * - TIMING_ADVANCE_NEAR_ZERO   -> AnomalyType.TIMING_ADVANCE_NEAR_ZERO (also switches the rule off at the monitor)
 * (There is no roaming pattern: roaming state is recorded in CellularAnomalyAnalysis.isRoaming
 *  but no anomaly is raised for a roaming change, so the former ROAMING_ANOMALY toggle was removed.)
 *
 * INFEASIBLE DETECTIONS (not implemented, documented for reference):
 *
 * - SILENT_SMS: Detecting silent/Type 0 SMS requires intercepting the baseband modem's
 *   SMS PDU processing. On stock Android, the Telephony framework does not expose
 *   Type 0 SMS to applications -- they are handled entirely in the radio layer (RIL).
 *   Root access and a modified RIL or baseband debug interface would be required.
 *   The CellularAnomalyType.SILENT_SMS enum exists in ScannerInterfaces.kt for
 *   potential future use with rooted/custom ROM builds but is NOT wired to any
 *   detection pipeline on stock Android.
 *
 * - BASEBAND_ANOMALY: Baseband processor diagnostics (e.g., detecting unusual AT
 *   commands, firmware anomalies, or radio layer manipulation) require direct access
 *   to the baseband modem via /dev/smd or vendor-specific diagnostic interfaces
 *   (e.g., Qualcomm DIAG/QXDM, Samsung Shannon). These interfaces are not exposed
 *   to user-space applications on stock Android and require root + vendor-specific
 *   tools. No detection code exists for this.
 *
 * - CELL_BROADCAST_DISABLED: Android 14 (API 34) moved Cell Broadcast handling into
 *   a privileged system app (CellBroadcastReceiver) and removed the ability for
 *   third-party apps to directly query cell broadcast channel configuration.
 *   The CellularAnomalyType.CELL_BROADCAST_DISABLED enum exists in ScannerInterfaces.kt
 *   but is NOT implemented. On Android 14+, detecting whether cell broadcasts have
 *   been disabled by a fake base station would require MODIFY_CELL_BROADCASTS
 *   permission (signature|privileged) or reading the system cell broadcast database
 *   directly, neither of which is available to sideloaded apps.
 *
 * Rate Limiting:
 * - Rate limiting is keyed by DetectionMethod, so different anomaly types are
 *   independently throttled. However, STATIONARY_CELL_CHANGE, CELL_TOWER_CHANGE,
 *   and UNKNOWN_CELL_FAMILIAR_AREA all map to DetectionMethod.CELL_TOWER_CHANGE,
 *   so they share the same rate-limit window.
 * - The minAnomalyIntervalMs (default 60s) applies uniformly across all build
 *   variants (sideload/system/OEM). Encryption downgrades, suspicious network IDs,
 *   privileged modem/telephony events and anything more severe than the last report
 *   of the same method are never held back (see CellularReportRateLimiter).
 *
 * Primarily targets STINGRAY_IMSI device type detections.
 */
@Singleton
class CellularDetectionHandler @Inject constructor(
    private val detectionSettingsRepository: DetectionSettingsRepository
) : CellularDetectionHandlerInterface<CellularDetectionContext> {

    companion object {
        private const val TAG = "CellularDetectionHandler"

        // Known suspicious test/invalid MCC-MNC codes
        private val SUSPICIOUS_MCC_MNC = setOf(
            "001-01", "001-00", "001-02", "001-001", // ITU test networks
            "999-99", "999-01", "999-00",            // Reserved test networks
            "000-00", "000-01",                       // Invalid
            "002-01", "002-02",                       // Additional test codes
            "901-01", "901-18"                        // International - shouldn't appear as primary
        )

        // ==================== KNOWN IMSI CATCHER DEVICE SIGNATURES ====================

        /**
         * Real-world IMSI catcher device characteristics for AI analysis context.
         * This information helps the LLM provide expert-level analysis.
         */
        private val IMSI_CATCHER_DEVICE_INFO = """
            |KNOWN IMSI CATCHER DEVICES AND SIGNATURES:
            |
            |1. HARRIS STINGRAY / STINGRAY II
            |   - Most common law enforcement IMSI catcher in US (FBI, local police)
            |   - Manufacturer: Harris Corporation (now L3Harris)
            |   - Characteristics:
            |     * Often uses LAC values 1-10 (LAC 1 is very common)
            |     * Forces 2G (GSM) downgrade for interception
            |     * May use sequential or round Cell IDs
            |     * Ground-based, vehicle-mounted, or portable
            |   - Capabilities: IMSI collection, location tracking, call/SMS interception
            |
            |2. HARRIS HAILSTORM
            |   - Upgraded StingRay with 4G/LTE capability
            |   - Can identify devices on LTE but often still forces 2G for content interception
            |   - Similar LAC patterns to StingRay
            |   - Higher cost, used by federal agencies
            |
            |3. DRT/DRTBOX (DIGITAL RECEIVER TECHNOLOGY "DIRTBOX")
            |   - AIRPLANE-MOUNTED IMSI catcher
            |   - Used by: US Marshals Service, FBI, DEA
            |   - Characteristics:
            |     * VERY strong signal from above (-50 dBm or stronger)
            |     * Covers large geographic area
            |     * Unusual signal patterns (strength from "above")
            |   - Can collect from thousands of phones simultaneously
            |
            |4. SEPTIER IMSI CATCHER
            |   - Israeli-manufactured
            |   - Common in Middle East, Europe, and exported globally
            |   - Similar characteristics to StingRay
            |
            |5. ABILITY UNLIMITED ULIN
            |   - Passive collection variant
            |   - May not force downgrades (harder to detect)
            |   - Collects IMSI/IMEI through passive monitoring
            |
            |6. GAMMA GROUP FINFISHER
            |   - Commercial spyware suite including IMSI catcher components
            |   - Sold to governments worldwide
            |   - May include malware injection capabilities
        """.trimMargin()

        /**
         * US carrier MCC-MNC codes for validation
         */
        private val US_CARRIER_INFO = """
            |LEGITIMATE US CARRIER CODES (MCC 310/311):
            |
            |T-MOBILE USA (MCC 310):
            |  MNC: 260, 200, 210, 220, 230, 240, 250, 270, 310, 490, 660, 800, 160
            |
            |AT&T USA (MCC 310):
            |  MNC: 410, 150, 170, 380, 560, 680, 980, 070
            |
            |VERIZON WIRELESS (MCC 311):
            |  MNC: 480, 481, 482, 483, 484, 485, 486, 487, 488, 489, 012, 110
            |
            |US CELLULAR (MCC 311):
            |  MNC: 580, 581, 582, 583, 584, 585, 586, 587, 588
            |
            |If you see a US MCC (310/311) with an MNC NOT in these lists,
            |it could be a test network or IMSI catcher.
        """.trimMargin()

        /**
         * Technical background on GSM/LTE vulnerabilities for AI context
         */
        private val CELLULAR_VULNERABILITY_INFO = """
            |CELLULAR NETWORK SECURITY VULNERABILITIES:
            |
            |== WHY 2G IS DANGEROUS ==
            |GSM (2G) has a fundamental vulnerability: ONE-WAY AUTHENTICATION.
            |
            |How legitimate authentication works:
            |1. Phone connects to tower
            |2. Tower challenges phone to prove identity (IMSI/TMSI)
            |3. Phone responds with authentication
            |4. PROBLEM: Phone NEVER verifies the tower's identity
            |
            |This means ANY device broadcasting as a cell tower will be trusted.
            |
            |== ENCRYPTION VULNERABILITIES ==
            |
            |2G (GSM):
            |  - A5/0: NO encryption (plaintext)
            |  - A5/1: Weak encryption, crackable in REAL-TIME with commodity hardware
            |  - A5/2: Export cipher, even weaker (deprecated)
            |  - A5/3 (KASUMI): Stronger but rarely deployed on 2G
            |
            |3G (UMTS):
            |  - KASUMI cipher - has known weaknesses but requires significant resources
            |  - Adds mutual authentication (tower must prove identity)
            |
            |4G (LTE):
            |  - AES-256 encryption - considered secure
            |  - Mutual authentication
            |  - BUT: Can be forced to fall back to 2G
            |
            |5G (NR):
            |  - SUPI encryption (subscriber identity protected)
            |  - Stronger mutual authentication
            |  - BEST protection, but still has some vulnerabilities
            |
            |== IMSI CATCHER ATTACK FLOW ==
            |
            |1. IMSI catcher broadcasts as legitimate tower with STRONG signal
            |2. Nearby phones connect (choose strongest signal)
            |3. IMSI catcher forces 2G downgrade (disables 4G/5G)
            |4. Captures IMSI (permanent identity)
            |5. Can now:
            |   - Track location
            |   - Intercept calls/SMS (A5/1 cracked in real-time)
            |   - Inject content (fake emergency alerts)
            |   - Denial of service
            |
            |== PASSIVE VS ACTIVE IMSI CATCHERS ==
            |
            |PASSIVE:
            |  - Just listens to existing traffic
            |  - Can collect IMSI from unencrypted channels
            |  - Harder to detect
            |
            |ACTIVE:
            |  - Actively impersonates cell tower
            |  - Forces connections
            |  - Can intercept content
            |  - Detectable through the anomalies we monitor
        """.trimMargin()

        /**
         * Legal context for IMSI catcher use by region
         */
        private val LEGAL_CONTEXT_INFO = """
            |LEGAL CONTEXT FOR IMSI CATCHER USE:
            |
            |== UNITED STATES ==
            |Federal:
            |  - Law enforcement generally needs a warrant (since 2015 DOJ policy)
            |  - FBI, DEA, US Marshals, Secret Service all use them
            |  - Often use "pen register" orders (lower standard than warrant)
            |
            |State laws vary significantly:
            |  - CALIFORNIA: Requires warrant, public reporting
            |  - WASHINGTON: Requires warrant
            |  - MARYLAND: Generally requires warrant
            |  - ILLINOIS: Electronic surveillance requires two-party consent
            |  - Many states have NO specific regulations
            |
            |CBP/ICE:
            |  - Border Patrol uses them at borders/airports
            |  - Lower warrant requirements at "border zones" (100 miles)
            |
            |Local police:
            |  - Many departments have StingRays
            |  - Often acquired with federal grants
            |  - Usage often kept secret (NDA with Harris Corp)
            |
            |== EUROPEAN UNION ==
            |Generally more restricted:
            |  - GDPR implications for mass surveillance
            |  - Most countries require judicial authorization
            |  - UK: Regulated under Investigatory Powers Act
            |  - Germany: BKA uses them with judicial oversight
            |
            |== IF YOU BELIEVE YOU'RE BEING SURVEILLED ==
            |1. Document time, location, and detection details
            |2. Note any pattern (same location, following you)
            |3. Consider filing FOIA requests with local police/FBI
            |4. Contact digital rights organizations (EFF, ACLU)
            |5. If immediate threat: enable airplane mode, use encrypted apps only
        """.trimMargin()

        // IMSI catcher score thresholds - centralized in DetectionConstants.Cellular
        private const val IMSI_CRITICAL_THRESHOLD = DetectionConstants.Cellular.IMSI_CRITICAL_THRESHOLD
        private const val IMSI_HIGH_THRESHOLD = DetectionConstants.Cellular.IMSI_HIGH_THRESHOLD
        private const val IMSI_MEDIUM_THRESHOLD = DetectionConstants.Cellular.IMSI_MEDIUM_THRESHOLD
        private const val IMSI_LOW_THRESHOLD = DetectionConstants.Cellular.IMSI_LOW_THRESHOLD
    }

    /**
     * Per-DetectionMethod rate limit on top of CellularMonitor's own per-type limits.
     * Downgrades, suspicious network IDs, privileged modem events and anything more severe
     * than the last report bypass it; see [CellularReportRateLimiter]. Uses elapsedRealtime.
     */
    internal var rateLimiter = CellularReportRateLimiter()

    /**
     * Check if this handler can process the given context.
     */
    override fun canHandle(context: CellularDetectionContext): Boolean {
        return context.anomalyType in listOf(
            CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE,
            CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK,
            CellularMonitor.AnomalyType.CELL_TOWER_CHANGE,
            CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE,
            CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING,
            CellularMonitor.AnomalyType.SIGNAL_SPIKE,
            CellularMonitor.AnomalyType.LAC_TAC_ANOMALY,
            CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA,
            CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE,
            CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO
        ) || context.anomalyType.isOemTelephonyType
    }

    /**
     * Process a CellularDetectionContext and return a Detection if warranted.
     */
    override suspend fun handle(context: CellularDetectionContext): Detection? =
        evaluate(context).detectionOrNull

    /**
     * Evaluate a context, telling a final rejection apart from a rate-limit deferral.
     */
    suspend fun evaluate(context: CellularDetectionContext): CellularEvaluation {
        val settings = detectionSettingsRepository.settings.first()

        // Check if cellular detection is enabled globally
        if (!settings.enableCellularDetection) {
            Log.d(TAG, "Cellular detection disabled globally")
            return CellularEvaluation.Rejected("cellular detection disabled")
        }

        val detectionMethod = mapAnomalyTypeToMethod(context.anomalyType)

        // Check if this detection pattern is enabled.
        // We map from anomaly type directly to pattern rather than going through
        // DetectionMethod, because multiple anomaly types share the same DetectionMethod
        // (e.g., UNKNOWN_CELL_FAMILIAR_AREA and CELL_TOWER_CHANGE both map to
        // CELL_TOWER_CHANGE method) but should be controlled by different pattern settings
        // (UNKNOWN_CELL_TOWER vs CELL_ID_CHANGE).
        val pattern = mapAnomalyToPattern(context.anomalyType)
        if (pattern != null && pattern !in settings.enabledCellularPatterns) {
            Log.d(TAG, "Detection pattern ${pattern.name} for anomaly ${context.anomalyType.name} is disabled, skipping")
            return CellularEvaluation.Rejected("pattern ${pattern.name} disabled")
        }

        val thresholds = settings.cellularThresholds

        // Check severity threshold - only HIGH and CRITICAL generate detections by default
        if (context.severity != null && context.severity !in listOf(ThreatLevel.HIGH, ThreatLevel.CRITICAL)) {
            if (context.severity == ThreatLevel.MEDIUM) {
                // Privileged-source anomalies (modem reports, reject causes, ...) have their
                // severity assigned per event in service/telephony/, not derived from the
                // IMSI heuristic score, so MEDIUM there is already a considered verdict.
                if (!context.anomalyType.isOemTelephonyType && !meetsThresholds(context, thresholds)) {
                    Log.d(TAG, "Anomaly doesn't meet thresholds: ${context.anomalyType}")
                    return CellularEvaluation.Rejected("below IMSI score threshold")
                }
            } else {
                Log.d(TAG, "Anomaly severity too low: ${context.severity}")
                return CellularEvaluation.Rejected("severity ${context.severity} too low")
            }
        }

        // Rate limiting, checked after the final filters so a dropped anomaly never starts
        // a window that would suppress a reportable one.
        if (!rateLimiter.isAllowed(detectionMethod, context.anomalyType, context.severity,
                thresholds.minAnomalyIntervalMs)) {
            Log.d(TAG, "Rate limiting detection ${detectionMethod.name}")
            return CellularEvaluation.Deferred("rate limited")
        }

        // Build the detection
        val detection = buildDetection(context, detectionMethod)
        rateLimiter.record(detectionMethod, detection.threatLevel)

        Log.i(TAG, "Created detection: ${detection.deviceName}, threat=${detection.threatLevel}, " +
            "IMSI score=${context.imsiCatcherScore}%")

        return CellularEvaluation.Reported(detection)
    }

    /**
     * Generate an enriched AI prompt for cellular anomaly analysis.
     *
     * This provides COMPREHENSIVE context for LLM analysis including:
     * - Real-world IMSI catcher device signatures and characteristics
     * - Technical background on GSM/LTE vulnerabilities
     * - Specific indicators detected and their significance
     * - Environmental context (movement, location, network history)
     * - User verification methods
     * - Legal context by region
     * - Actionable recommendations based on threat level
     *
     * The goal is to enable the AI to provide EXPERT-LEVEL analysis
     * comparable to a cellular security specialist.
     */
    override fun generateAiPrompt(context: CellularDetectionContext, detection: Detection): String {
        return buildString {
            appendLine("=" .repeat(70))
            appendLine("CELLULAR ANOMALY ANALYSIS - EXPERT AI CONTEXT")
            appendLine("=" .repeat(70))
            appendLine()

            // ==================== SECTION 1: EXECUTIVE SUMMARY ====================
            appendLine("== EXECUTIVE SUMMARY ==")
            appendLine()
            appendLine("IMSI Catcher Likelihood Score: ${context.imsiCatcherScore}%")
            appendLine("Threat Level: ${detection.threatLevel.displayName}")
            appendLine("Detection Type: ${mapAnomalyTypeToMethod(context.anomalyType).displayName}")
            appendLine("Assessment: ${getImsiAssessment(context.imsiCatcherScore)}")
            appendLine()

            // ==================== SECTION 2: WHAT WAS DETECTED ====================
            appendLine("== WHAT WAS DETECTED ==")
            appendLine()
            appendLine("Primary Anomaly: ${context.anomalyType.name}")
            appendLine("Confidence: ${context.confidence?.displayName ?: "Unknown"}")
            appendLine()
            appendLine(getAnomalyExplanation(context.anomalyType))
            appendLine()

            // Contributing factors
            if (context.contributingFactors.isNotEmpty()) {
                appendLine("Contributing Factors:")
                context.contributingFactors.forEachIndexed { index, factor ->
                    appendLine("  ${index + 1}. $factor")
                }
                appendLine()
            }

            // ==================== SECTION 3: NETWORK TECHNICAL DETAILS ====================
            appendLine("== NETWORK TECHNICAL DETAILS ==")
            appendLine()
            appendLine("Current Network Type: ${context.networkType}")
            appendLine("MCC-MNC: ${context.mcc}-${context.mnc}")
            appendLine("Cell ID: ${context.cellId ?: "Unknown"}")
            context.previousCellId?.let { appendLine("Previous Cell ID: $it") }
            context.lac?.let { lac ->
                appendLine("Location Area Code (LAC): $lac")
                if (lac in 0..10) {
                    appendLine("  WARNING: LAC $lac is in suspicious range (1-10)")
                    appendLine("  StingRay devices often use LAC 1 or very low LAC values")
                }
            }
            context.tac?.let { tac ->
                appendLine("Tracking Area Code (TAC): $tac")
                if (tac in 0..5) {
                    appendLine("  WARNING: TAC $tac is in suspicious range")
                }
            }
            appendLine("Roaming: ${if (context.isRoaming) "Yes" else "No"}")
            appendLine()

            // MCC-MNC Analysis
            val mccMnc = "${context.mcc}-${context.mnc}"
            if (mccMnc in SUSPICIOUS_MCC_MNC) {
                appendLine("CRITICAL: MCC-MNC $mccMnc is a KNOWN TEST/INVALID CODE")
                appendLine("This should NEVER appear on legitimate networks!")
                appendLine()
            }

            // ==================== SECTION 4: SIGNAL ANALYSIS ====================
            appendLine("== SIGNAL ANALYSIS ==")
            appendLine()
            appendLine("Current Signal: ${context.signalStrength} dBm (${getSignalQuality(context.signalStrength)})")

            // Check for suspiciously strong signal (DRTbox characteristic)
            if (context.signalStrength >= -55) {
                appendLine("  ALERT: Unusually strong signal!")
                appendLine("  Signals this strong may indicate:")
                appendLine("    - Very close proximity to tower (unusual)")
                appendLine("    - DRTbox/airplane-mounted IMSI catcher")
                appendLine("    - Close-proximity ground-based IMSI catcher")
            }

            context.previousSignalStrength?.let { prev ->
                val delta = context.signalStrength - prev
                appendLine("Signal Change: ${if (delta >= 0) "+" else ""}$delta dBm")
                if (delta > 20) {
                    appendLine("  WARNING: Large signal spike detected (+$delta dBm)")
                    appendLine("  IMSI catchers broadcast strong signals to attract phones")
                }
            }
            appendLine()

            // ==================== SECTION 5: ENCRYPTION ANALYSIS ====================
            appendLine("== ENCRYPTION STATUS ==")
            appendLine()
            appendLine("Current: ${context.encryptionType.displayName}")
            appendLine("Security: ${context.encryptionType.description}")

            context.previousNetworkType?.let { prevNet ->
                appendLine("Previous Network: $prevNet")
            }

            if (context.encryptionType == EncryptionType.WEAK_2G ||
                context.encryptionType == EncryptionType.NONE) {
                appendLine()
                appendLine("*** ENCRYPTION VULNERABILITY DETECTED ***")
                appendLine()
                appendLine("Current encryption: ${context.encryptionType.displayName}")
                appendLine("Vulnerability: ${getEncryptionVulnerability(context.encryptionType)}")
                appendLine()
                appendLine("WHY THIS MATTERS:")
                appendLine("- 2G uses one-way authentication (phone cannot verify tower)")
                appendLine("- A5/1 cipher can be cracked in REAL-TIME with $1000 hardware")
                appendLine("- Voice calls and SMS can be intercepted")
                appendLine("- This is the PRIMARY method IMSI catchers use for interception")
            }
            appendLine()

            // Downgrade chain
            context.encryptionDowngradeChain?.let { chain ->
                if (chain.size > 1) {
                    appendLine("Network Generation History: ${chain.joinToString(" -> ")}")
                    if (chain.last() == "2G") {
                        appendLine("  WARNING: Progressive downgrade to 2G")
                        appendLine("  This pattern is CLASSIC StingRay behavior")
                    }
                    appendLine()
                }
            }

            // ==================== SECTION 6: MOVEMENT CONTEXT ====================
            context.movementType?.let { movement ->
                appendLine("== MOVEMENT CONTEXT ==")
                appendLine()
                appendLine("Classification: ${movement.displayName}")
                context.speedKmh?.let { appendLine("Speed: ${String.format("%.1f", it)} km/h") }
                context.distanceMeters?.let { appendLine("Distance: ${String.format("%.1f", it)} meters") }
                appendLine()

                when (movement) {
                    MovementType.STATIONARY -> {
                        appendLine("Analysis: You appear stationary.")
                        appendLine("- Cell changes while stationary CAN be normal (load balancing)")
                        appendLine("- BUT: Multiple changes or changes to unknown towers are suspicious")
                        appendLine("- AND: Changes combined with encryption downgrade are very suspicious")
                    }
                    MovementType.IMPOSSIBLE -> {
                        appendLine("*** CRITICAL: IMPOSSIBLE MOVEMENT DETECTED ***")
                        appendLine("Calculated speed: ${String.format("%.0f", context.speedKmh)} km/h")
                        appendLine()
                        appendLine("This could indicate:")
                        appendLine("  1. Mobile IMSI catcher (vehicle/aircraft-mounted)")
                        appendLine("  2. Location data spoofing/GPS interference")
                        appendLine("  3. Time synchronization issue (less likely)")
                    }
                    MovementType.VEHICLE, MovementType.HIGH_SPEED_VEHICLE -> {
                        appendLine("Analysis: You appear to be traveling.")
                        appendLine("- Cell tower changes are EXPECTED when moving")
                        appendLine("- This reduces suspicion for simple handoffs")
                        appendLine("- BUT: Encryption downgrade while moving is still suspicious")
                    }
                    else -> {
                        appendLine("Movement appears normal for the detected speed.")
                    }
                }
                appendLine()
            }

            // ==================== SECTION 7: CELL TRUST ANALYSIS ====================
            context.cellTrustScore?.let { trust ->
                appendLine("== CELL TOWER FAMILIARITY ==")
                appendLine()
                appendLine("Trust Score: $trust%")
                appendLine("Status: ${getTrustStatus(trust)}")
                context.cellSeenCount?.let { appendLine("Times Seen: $it") }
                context.isInFamiliarArea?.let {
                    appendLine("In Familiar Area: ${if (it) "Yes" else "No"}")
                }

                if (trust < 30) {
                    appendLine()
                    appendLine("NOTE: This cell tower is UNFAMILIAR")
                    appendLine("- Never seen before or rarely seen")
                    appendLine("- New towers in familiar areas warrant attention")
                    appendLine("- Could be: new legitimate tower, or temporary surveillance")
                }
                appendLine()
            }

            // ==================== SECTION 8: REAL-WORLD CONTEXT ====================
            appendLine("== REAL-WORLD IMSI CATCHER KNOWLEDGE ==")
            appendLine()
            appendLine(IMSI_CATCHER_DEVICE_INFO)
            appendLine()

            // ==================== SECTION 9: TECHNICAL BACKGROUND ====================
            appendLine("== TECHNICAL BACKGROUND ==")
            appendLine()
            appendLine(CELLULAR_VULNERABILITY_INFO)
            appendLine()

            // ==================== SECTION 10: CARRIER VALIDATION ====================
            appendLine("== CARRIER INFORMATION ==")
            appendLine()
            appendLine(US_CARRIER_INFO)
            appendLine()

            // ==================== SECTION 11: USER VERIFICATION METHODS ====================
            appendLine("== HOW TO VERIFY THIS DETECTION ==")
            appendLine()
            appendLine("The user can perform these checks to validate the detection:")
            appendLine()
            appendLine("1. CHECK SERVING CELL INFO:")
            appendLine("   - Samsung: Dial *#0011# for ServiceMode")
            appendLine("   - Other Android: Use apps like 'Network Cell Info Lite'")
            appendLine("   - Look for: Cell ID, LAC/TAC, MCC-MNC, network type")
            appendLine()
            appendLine("2. VERIFY CELL EXISTS IN PUBLIC DATABASES:")
            appendLine("   - cellmapper.net - Community-mapped cell towers")
            appendLine("   - opencellid.org - Open database of cell locations")
            appendLine("   - If the Cell ID doesn't appear, it may be fake")
            appendLine()
            appendLine("3. CHECK IF CELL APPEARS IN MULTIPLE LOCATIONS:")
            appendLine("   - Real towers are FIXED - they don't move")
            appendLine("   - If same Cell ID appears in different locations = FAKE")
            appendLine()
            appendLine("4. MONITOR OVER TIME:")
            appendLine("   - Does this cell appear consistently or sporadically?")
            appendLine("   - Does it only appear during certain events?")
            appendLine()
            appendLine("5. CHECK TIMING ADVANCE (if available):")
            appendLine("   - TA indicates distance to tower")
            appendLine("   - IMSI catchers may have inconsistent TA values")
            appendLine()
            appendLine("6. DOCUMENT FOR RECORDS:")
            appendLine("   - Note time, location, cell details")
            appendLine("   - Useful for FOIA requests or legal action")
            appendLine()

            // ==================== SECTION 12: ENVIRONMENTAL CONTEXT ====================
            appendLine("== ENVIRONMENTAL CONTEXT CONSIDERATIONS ==")
            appendLine()
            appendLine("IMSI catchers are more commonly deployed:")
            appendLine()
            appendLine("HIGH LIKELIHOOD LOCATIONS:")
            appendLine("  - Protests, demonstrations, political gatherings")
            appendLine("  - Near government buildings (federal, state, local)")
            appendLine("  - Airports, border crossings (CBP deployment)")
            appendLine("  - Prisons/jails (contraband phone detection)")
            appendLine("  - High-profile events (conferences, summits)")
            appendLine()
            appendLine("MODERATE LIKELIHOOD:")
            appendLine("  - Major public events (concerts, sports)")
            appendLine("  - Tourist areas in major cities")
            appendLine("  - Near foreign embassies/consulates")
            appendLine()
            appendLine("LOWER LIKELIHOOD:")
            appendLine("  - Residential neighborhoods (unless targeted)")
            appendLine("  - Rural areas")
            appendLine("  - Late night in quiet areas (unless following someone)")
            appendLine()
            appendLine("Ask the user about their current location context.")
            appendLine()

            // ==================== SECTION 13: LEGAL CONTEXT ====================
            appendLine("== LEGAL CONTEXT ==")
            appendLine()
            appendLine(LEGAL_CONTEXT_INFO)
            appendLine()

            // ==================== SECTION 14: RECOMMENDATIONS ====================
            appendLine("== RECOMMENDED ACTIONS ==")
            appendLine()
            appendLine(getRecommendations(context))
            appendLine()

            // ==================== SECTION 15: AI ANALYSIS INSTRUCTIONS ====================
            appendLine("=" .repeat(70))
            appendLine("INSTRUCTIONS FOR AI ANALYSIS")
            appendLine("=" .repeat(70))
            appendLine()
            appendLine("Based on all the above information, provide the user with:")
            appendLine()
            appendLine("1. ASSESSMENT: Is this likely an IMSI catcher or normal network behavior?")
            appendLine("   Consider all factors: score, encryption, movement, cell familiarity")
            appendLine()
            appendLine("2. SPECIFIC ANALYSIS: What specific indicators are most concerning?")
            appendLine("   Reference the real-world device signatures if applicable")
            appendLine()
            appendLine("3. CONTEXT QUESTIONS: Ask about user's location/situation")
            appendLine("   - Are they near any high-risk locations?")
            appendLine("   - Is this part of a pattern they've noticed?")
            appendLine()
            appendLine("4. VERIFICATION STEPS: Guide them through verification")
            appendLine("   - Recommend specific checks from the verification section")
            appendLine()
            appendLine("5. ACTIONABLE ADVICE: What should they do RIGHT NOW?")
            appendLine("   - Based on threat level, give specific guidance")
            appendLine("   - For HIGH/CRITICAL: immediate protective actions")
            appendLine("   - For MEDIUM: monitoring and precautions")
            appendLine("   - For LOW: awareness and documentation")
            appendLine()
            appendLine("6. EDUCATION: Help them understand what's happening")
            appendLine("   - Explain the technical aspects in accessible terms")
            appendLine("   - Help them make informed decisions")
            appendLine()
            appendLine("Be direct, specific, and actionable. Avoid vague warnings.")
            appendLine("If this appears to be a false positive, explain why.")
        }
    }

    /**
     * Convert a CellularAnomaly directly to Detection.
     */
    suspend fun convertAnomalyToDetection(anomaly: CellularMonitor.CellularAnomaly): Detection? =
        evaluateAnomaly(anomaly).detectionOrNull

    /**
     * Evaluate a CellularAnomaly; see [CellularEvaluation] for the meaning of each outcome.
     */
    suspend fun evaluateAnomaly(anomaly: CellularMonitor.CellularAnomaly): CellularEvaluation {
        // Build context from anomaly
        val context = CellularDetectionContext(
            anomalyType = anomaly.type,
            mcc = anomaly.mccMnc?.split("-")?.getOrNull(0),
            mnc = anomaly.mccMnc?.split("-")?.getOrNull(1),
            cellId = anomaly.cellId,
            previousCellId = anomaly.previousCellId,
            lac = null, // Not available directly from anomaly
            tac = null,
            signalStrength = anomaly.signalStrength,
            previousSignalStrength = anomaly.previousSignalStrength,
            networkType = anomaly.networkType,
            previousNetworkType = anomaly.previousNetworkType,
            encryptionType = mapNetworkTypeToEncryption(anomaly.networkType),
            isRoaming = false, // Not available directly
            latitude = anomaly.latitude,
            longitude = anomaly.longitude,
            timestamp = anomaly.timestamp,
            imsiCatcherScore = if (anomaly.type.isOemTelephonyType) {
                // Keep the displayed score in step with the severity the source assigned.
                com.flockyou.service.telephony.OemTelephonyMonitor.scoreForSeverity(anomaly.severity)
            } else {
                // The monitor's composite score is what its severity was derived from; the
                // local formula is only a fallback for anomalies that carry no analysis.
                selectImsiScore(anomaly) { calculateImsiScoreFromAnomaly(anomaly) }
            },
            contributingFactors = anomaly.contributingFactors,
            confidence = anomaly.confidence,
            severity = anomaly.severity
        )

        return evaluate(context)
    }

    /**
     * Convert a Shannon SDM anomaly to a Detection.
     * Shannon anomalies come from modem-level NAS/RRC signaling and are
     * more definitive than API-based heuristics.
     *
     * Returns null if cellular detection or the corresponding SDM pattern is disabled; there
     * is no rate limit here, so null is always a final verdict.
     */
    suspend fun convertShannonAnomalyToDetection(
        anomaly: com.flockyou.shannon.ShannonAnomaly,
        latitude: Double?,
        longitude: Double?
    ): Detection? {
        val settings = detectionSettingsRepository.settings.first()
        if (!settings.enableCellularDetection) return null

        // Map ShannonAnomalyType to CellularPattern for settings check
        val pattern = when (anomaly.type) {
            com.flockyou.shannon.ShannonAnomalyType.NULL_CIPHER -> CellularPattern.SDM_NULL_CIPHER
            com.flockyou.shannon.ShannonAnomalyType.NULL_INTEGRITY -> CellularPattern.SDM_NULL_CIPHER
            com.flockyou.shannon.ShannonAnomalyType.IMSI_PAGING,
            com.flockyou.shannon.ShannonAnomalyType.DEVICE_IDENTITY_REQUEST -> CellularPattern.SDM_IMSI_PAGING
            com.flockyou.shannon.ShannonAnomalyType.SILENT_SMS -> CellularPattern.SDM_SILENT_SMS
            com.flockyou.shannon.ShannonAnomalyType.FORCED_2G,
            com.flockyou.shannon.ShannonAnomalyType.LEGACY_PRIORITY,
            com.flockyou.shannon.ShannonAnomalyType.NO_RESELECTION_INFO -> CellularPattern.SDM_FORCED_2G
            com.flockyou.shannon.ShannonAnomalyType.AUTH_ANOMALY -> CellularPattern.SDM_AUTH_ANOMALY
        }

        // Check if pattern is enabled
        if (pattern !in settings.enabledCellularPatterns) {
            Log.d(TAG, "SDM pattern ${pattern.name} is disabled, skipping")
            return null
        }

        // Map to DetectionMethod
        val method = when (anomaly.type) {
            com.flockyou.shannon.ShannonAnomalyType.NULL_CIPHER -> DetectionMethod.SDM_NULL_CIPHER_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.NULL_INTEGRITY -> DetectionMethod.SDM_NULL_CIPHER_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.IMSI_PAGING,
            com.flockyou.shannon.ShannonAnomalyType.DEVICE_IDENTITY_REQUEST -> DetectionMethod.SDM_IMSI_PAGING_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.SILENT_SMS -> DetectionMethod.SDM_SILENT_SMS_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.FORCED_2G,
            com.flockyou.shannon.ShannonAnomalyType.LEGACY_PRIORITY,
            com.flockyou.shannon.ShannonAnomalyType.NO_RESELECTION_INFO -> DetectionMethod.SDM_FORCED_2G_DETECTED
            com.flockyou.shannon.ShannonAnomalyType.AUTH_ANOMALY -> DetectionMethod.SDM_AUTHENTICATION_ANOMALY
        }

        // Calculate threat score: SDM detections have inherently high confidence
        val threatScore = when (anomaly.severity) {
            com.flockyou.shannon.ShannonSeverity.CRITICAL -> (95 * anomaly.confidence).toInt()
            com.flockyou.shannon.ShannonSeverity.HIGH -> (85 * anomaly.confidence).toInt()
            com.flockyou.shannon.ShannonSeverity.MEDIUM -> (65 * anomaly.confidence).toInt()
            com.flockyou.shannon.ShannonSeverity.LOW -> (45 * anomaly.confidence).toInt()
        }.coerceIn(0, 100)

        val threatLevel = com.flockyou.data.model.scoreToThreatLevel(threatScore)

        return Detection(
            id = UUID.randomUUID().toString(),
            timestamp = anomaly.timestamp,
            protocol = DetectionProtocol.CELLULAR,
            detectionMethod = method,
            deviceType = DeviceType.STINGRAY_IMSI,
            deviceName = "\u26a0\ufe0f SDM: ${anomaly.type.displayName}",
            macAddress = null,
            ssid = null,
            rssi = -50, // Not applicable for modem-level detection
            signalStrength = rssiToSignalStrength(-50),
            latitude = latitude,
            longitude = longitude,
            threatLevel = threatLevel,
            threatScore = threatScore,
            manufacturer = "Shannon Modem SDM",
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = "SDM:${anomaly.type.name}",
            rawData = buildShannonRawData(anomaly),
            isActive = true,
            seenCount = 1,
            lastSeenTimestamp = anomaly.timestamp,
            detectionSource = com.flockyou.data.model.DetectionSource.SHANNON_SDM
        )
    }

    /**
     * Calculate IMSI catcher likelihood score (0-100).
     */
    fun calculateImsiCatcherScore(context: CellularDetectionContext): Int {
        var score = 0

        // Base score from anomaly type
        score += getAnomalyBaseScore(context.anomalyType)

        // Encryption downgrade is highly suspicious
        if (context.encryptionType == EncryptionType.WEAK_2G ||
            context.encryptionType == EncryptionType.NONE) {
            score += 25
        }

        // Signal spike with tower change
        context.previousSignalStrength?.let { prev ->
            val delta = context.signalStrength - prev
            if (delta > 20) { // signalSpikeThreshold default
                score += 20
            }
        }

        // Unknown/untrusted cell
        if (context.cellTrustScore != null && context.cellTrustScore < 30) {
            score += 15
        }

        // Stationary but cell changed
        if (context.movementType == MovementType.STATIONARY &&
            context.cellId != context.previousCellId) {
            score += 15
        }

        // Impossible movement speed
        if (context.movementType == MovementType.IMPOSSIBLE) {
            score += 20
        }

        // Test network MCC-MNC
        val mccMnc = "${context.mcc}-${context.mnc}"
        if (mccMnc in SUSPICIOUS_MCC_MNC) {
            score += 30
        }

        return score.coerceIn(0, 100)
    }

    // ==================== Private Helper Methods ====================

    private fun meetsThresholds(context: CellularDetectionContext, thresholds: CellularThresholds): Boolean {
        // Only report if IMSI score reaches at least LOW concern level (30+)
        // This prevents noise from being reported as detections
        return context.imsiCatcherScore >= IMSI_LOW_THRESHOLD
    }

    private fun buildDetection(context: CellularDetectionContext, method: DetectionMethod): Detection {
        val anomalyEmoji = getAnomalyEmoji(context.anomalyType)
        val anomalyName = getAnomalyDisplayName(context.anomalyType)
        val deviceName = "$anomalyEmoji $anomalyName"

        val threatLevel = determineThreatLevel(context)
        // Stored score must sort with its threat level
        val threatScore = alignScoreWithThreatLevel(context.imsiCatcherScore, threatLevel)

        // Build matched patterns string from contributing factors
        val matchedPatterns = context.contributingFactors.joinToString(", ")

        return Detection(
            id = UUID.randomUUID().toString(),
            timestamp = context.timestamp,
            protocol = DetectionProtocol.CELLULAR,
            detectionMethod = method,
            deviceType = DeviceType.STINGRAY_IMSI,
            deviceName = deviceName,
            macAddress = null,
            ssid = null,
            rssi = context.signalStrength,
            // Cellular dBm scale (-50 excellent .. -110 very weak), not the WiFi/BLE one
            signalStrength = com.flockyou.data.model.cellularDbmToSignalStrength(context.signalStrength),
            latitude = context.latitude,
            longitude = context.longitude,
            threatLevel = threatLevel,
            threatScore = threatScore,
            manufacturer = "Cell: ${context.cellId ?: "Unknown"}",
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = matchedPatterns,
            rawData = buildRawDataString(context),
            isActive = true,
            seenCount = 1,
            lastSeenTimestamp = context.timestamp,
            detectionSource = com.flockyou.data.model.DetectionSource.CELLULAR
        )
    }

    private fun determineThreatLevel(context: CellularDetectionContext): ThreatLevel {
        // Use provided severity if available
        context.severity?.let { return it }

        // FIXED: Severity MUST match the IMSI likelihood score
        // This ensures consistency between what we report and the actual threat level
        return when {
            context.imsiCatcherScore >= IMSI_CRITICAL_THRESHOLD -> ThreatLevel.CRITICAL  // 90-100%
            context.imsiCatcherScore >= IMSI_HIGH_THRESHOLD -> ThreatLevel.HIGH          // 70-89%
            context.imsiCatcherScore >= IMSI_MEDIUM_THRESHOLD -> ThreatLevel.MEDIUM      // 50-69%
            context.imsiCatcherScore >= IMSI_LOW_THRESHOLD -> ThreatLevel.LOW            // 30-49%
            else -> ThreatLevel.INFO                                                      // 0-29%
        }
    }

    /**
     * Map directly from AnomalyType to CellularPattern for settings checks.
     *
     * This is more accurate than going through DetectionMethod because some anomaly types
     * share a DetectionMethod but are controlled by different pattern settings.
     * For example:
     * - UNKNOWN_CELL_FAMILIAR_AREA should check UNKNOWN_CELL_TOWER (enabled by default)
     * - CELL_TOWER_CHANGE should check CELL_ID_CHANGE (disabled by default)
     * Both map to DetectionMethod.CELL_TOWER_CHANGE, so using the method-based mapping
     * would incorrectly gate UNKNOWN_CELL_FAMILIAR_AREA behind the CELL_ID_CHANGE toggle.
     */
    internal fun mapAnomalyToPattern(type: CellularMonitor.AnomalyType): CellularPattern? {
        return when (type) {
            CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> CellularPattern.ENCRYPTION_DOWNGRADE
            CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK -> CellularPattern.SUSPICIOUS_NETWORK_ID
            CellularMonitor.AnomalyType.CELL_TOWER_CHANGE -> CellularPattern.CELL_ID_CHANGE
            CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> CellularPattern.CELL_ID_CHANGE
            CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> CellularPattern.RAPID_CELL_SWITCHING
            CellularMonitor.AnomalyType.SIGNAL_SPIKE -> CellularPattern.SIGNAL_SPIKE
            CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> CellularPattern.LAC_TAC_ANOMALY
            CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> CellularPattern.UNKNOWN_CELL_TOWER
            CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE -> CellularPattern.NEIGHBOUR_LIST_COLLAPSE
            CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO -> CellularPattern.TIMING_ADVANCE_NEAR_ZERO
            // Privileged-source anomalies are switched on/off in OemCellularSettings, at the
            // source, rather than by a CellularPattern toggle.
            CellularMonitor.AnomalyType.MODEM_NULL_CIPHER,
            CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE,
            CellularMonitor.AnomalyType.REGISTRATION_REJECT,
            CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY,
            CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING,
            CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> null
        }
    }

    /**
     * Generate a brief summary for notifications (shorter than full AI prompt).
     */
    fun generateNotificationSummary(context: CellularDetectionContext, detection: Detection): String {
        return buildString {
            append("IMSI Catcher Detection: ${context.imsiCatcherScore}% likelihood. ")

            when {
                context.imsiCatcherScore >= 90 -> {
                    append("CRITICAL - Enable airplane mode immediately. ")
                }
                context.imsiCatcherScore >= 70 -> {
                    append("HIGH - Avoid sensitive calls/SMS. Use encrypted apps. ")
                }
                context.imsiCatcherScore >= 50 -> {
                    append("MODERATE - Use caution with communications. ")
                }
                else -> {
                    append("LOW - Monitoring for patterns. ")
                }
            }

            // Add key indicator
            when (context.anomalyType) {
                CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE ->
                    append("Your connection was downgraded to weak encryption (2G).")
                CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK ->
                    append("Connected to test/invalid network ID.")
                CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE ->
                    append("Cell tower changed while you were stationary.")
                else ->
                    append("Anomaly: ${context.anomalyType.name}")
            }
        }
    }
}
