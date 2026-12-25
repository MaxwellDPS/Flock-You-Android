package com.flockyou.service

import android.telephony.TelephonyManager
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis
import com.flockyou.service.CellularMonitor.Companion.SUSPICIOUS_LAC_VALUES
import com.flockyou.service.CellularMonitor.Companion.SUSPICIOUS_TAC_VALUES
import com.flockyou.service.CellularMonitor.Companion.isSuspiciousCellIdPattern
import com.flockyou.service.CellularMonitor.EncryptionStrength
import com.flockyou.service.CellularMonitor.MovementType

/**
 * The side-effect-free rules of the cellular (IMSI catcher) heuristics: radio generation,
 * downgrade, signal comparison, the IMSI score and the severity floors. CellularMonitor holds
 * the state and calls in here; the unit tests exercise these functions directly.
 *
 * What the app can measure on a stock phone is the radio technology (2G/3G/4G/5G), the cell
 * identity and a signal level. It can NOT read the cipher in use, so nothing here claims one:
 * a "downgrade" is a change of radio generation.
 */
internal object CellularScoring {

    /** Score floor of a reported downgrade to 2G: never below MEDIUM. See [downgradeScore]. */
    const val DOWNGRADE_SCORE_FLOOR = DetectionConstants.Cellular.IMSI_MEDIUM_THRESHOLD

    /** Radio generation (2-5) of a TelephonyManager network type; 0 when it is not known. */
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

    fun generationName(generation: Int): String = when (generation) {
        5 -> "5G"
        4 -> "4G"
        3 -> "3G"
        2 -> "2G"
        else -> "Unknown"
    }

    /**
     * What the radio generation says about link security. An unknown radio type is UNKNOWN,
     * not "no encryption": it used to be read as the weakest class, so a cell the modem did
     * not classify looked like a downgrade.
     */
    fun radioSecurity(networkType: Int): EncryptionStrength = when (generation(networkType)) {
        5, 4 -> EncryptionStrength.STRONG
        3 -> EncryptionStrength.MODERATE
        2 -> EncryptionStrength.WEAK
        else -> EncryptionStrength.UNKNOWN
    }

    /** A step from 3G/4G/5G down to 2G. Unknown generations never count. */
    fun isDowngradeTo2g(previousNetworkType: Int, currentNetworkType: Int): Boolean =
        generation(previousNetworkType) >= 3 && generation(currentNetworkType) == 2

    /**
     * The radio type to compare the current snapshot's generation against. A snapshot whose
     * radio type the modem did not report (generation 0) between LTE and GSM used to hide the
     * downgrade: LTE -> unknown -> GSM compared GSM with "unknown". The last snapshot with a
     * known generation stands in for it. Generations only: signal levels are never compared
     * across this substitution.
     */
    fun generationReference(previousNetworkType: Int, lastKnownNetworkType: Int?): Int =
        if (generation(previousNetworkType) == 0 && lastKnownNetworkType != null) lastKnownNetworkType
        else previousNetworkType

    /**
     * MCC and MNC from TelephonyManager.getNetworkOperator() ("MCC+MNC", 5 or 6 digits; the
     * MCC is always 3). Used where CellIdentity*.getMccString()/getMncString() is not
     * available (API 26/27) or returns null. Null for anything that is not 5-6 digits.
     */
    fun splitPlmn(networkOperator: String?): Pair<String, String>? {
        val op = networkOperator?.trim() ?: return null
        if (op.length !in 5..6 || !op.all { it.isDigit() }) return null
        return op.substring(0, 3) to op.substring(3)
    }

    /**
     * MCC 901 is the shared international range of ITU-T E.212: real satellite, maritime,
     * in-flight and global IoT operators use it. It is not a test code, so it is not treated as
     * definitive; which operator holds which 901 code is deliberately not listed here (it would
     * be written from memory). A land cell announcing it is unusual, and counts as one
     * corroborating indicator (CellFact.UNUSUAL_NETWORK).
     */
    fun isSharedInternationalMcc(mcc: String?): Boolean = mcc == "901"

    /**
     * Level from which the serving cell counts as "unusually strong", per quantity reported by
     * CellSignalStrength*.getDbm(); null where no level is meaningful. The quantities differ,
     * so one threshold for all (it was -55 dBm) does not work:
     *  - LTE RSRP and NR SS-RSRP (signal family 4): power of one 15 kHz (SSB: one) reference
     *    resource element. -55 dBm is within tens of metres of a macro antenna; ordinary
     *    "excellent" coverage is -80 dBm and up. Kept at -55.
     *  - UMTS / TD-SCDMA RSCP (family 3): power of the pilot channel over the whole 3.84 MHz
     *    carrier, which reads roughly 10 dB above an RSRP at the same distance (rating tables
     *    put "excellent" at RSCP -70 vs RSRP -80). -45 dBm.
     *  - GSM RSSI (family 1): CellSignalStrengthGsm reports -113..-51 dBm (RXLEV / ASU 0..31,
     *    31 = "-51 dBm or more"), whole-carrier power. Any phone within a few hundred metres of
     *    a mast sits at the top of that scale, so a level near it says nothing about a fake
     *    cell: null. (A rural 2G fallback next to a mast used to score CRITICAL from this.)
     *  - CDMA RSSI (family 2): whole-carrier power of networks shut down in most markets; no
     *    level could be justified: null.
     */
    fun unusuallyStrongThresholdDbm(networkType: Int): Int? = when (signalFamily(networkType)) {
        4 -> -55
        3 -> -45
        else -> null
    }

    fun isUnusuallyStrong(networkType: Int, dbm: Int): Boolean =
        unusuallyStrongThresholdDbm(networkType)?.let { dbm >= it } ?: false

    /**
     * Score floor of a cell this phone trusts whose identity is unchanged (a full-key clone of
     * it cannot be told apart by identity) when the only available evidence of a copy appears
     * while the user stands still: its timing advance jumps away from a long record at this spot
     * ([TimingAdvanceHistory] solid history: SOLID_MIN_READINGS readings over SOLID_MIN_SPAN_MS)
     * or its neighbour list collapses (the phone has learned it normally reports neighbours at
     * strong signal). One of them: MEDIUM (stored). Both: HIGH. 0 when the conditions are not met.
     */
    fun trustedCellCloneFloor(
        trusted: Boolean,
        stationary: Boolean,
        solidTimingAdvanceMismatch: Boolean,
        neighbourCollapse: Boolean
    ): Int {
        if (!trusted || !stationary) return 0
        return when {
            solidTimingAdvanceMismatch && neighbourCollapse -> DetectionConstants.Cellular.IMSI_HIGH_THRESHOLD
            solidTimingAdvanceMismatch || neighbourCollapse -> DetectionConstants.Cellular.IMSI_MEDIUM_THRESHOLD
            else -> 0
        }
    }

    /** A step to a lower known generation (4G to 3G counts; anything to or from unknown does not). */
    fun isGenerationDowngrade(previousNetworkType: Int, currentNetworkType: Int): Boolean {
        val prev = generation(previousNetworkType)
        val cur = generation(currentNetworkType)
        return prev >= 2 && cur >= 2 && cur < prev
    }

    /**
     * True when the recent generation chain (oldest first, e.g. ["4G", "5G", "4G", "2G"]) ends
     * on 2G after a higher generation. The chain does not have to fall monotonically: a phone
     * that bounced 4G -> 5G -> 4G before being pushed to 2G was downgraded all the same, and
     * requiring a monotonic chain let exactly that case score too low to be stored.
     */
    fun chainEndsInDowngradeTo2g(chain: List<String>): Boolean =
        chain.size >= 2 && chain.last() == "2G" &&
            chain.dropLast(1).any { it == "3G" || it == "4G" || it == "5G" }

    /**
     * Which quantity `CellSignalStrength.getDbm()` reports for a network type: 1 = GSM RSSI,
     * 2 = CDMA RSSI, 3 = UMTS RSCP, 4 = LTE / NR reference signal power (RSRP); 0 = unknown.
     */
    @Suppress("DEPRECATION")
    fun signalFamily(networkType: Int): Int = when (networkType) {
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_GSM -> 1
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_EHRPD -> 2
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_TD_SCDMA -> 3
        TelephonyManager.NETWORK_TYPE_LTE,
        TelephonyManager.NETWORK_TYPE_NR -> 4
        else -> 0
    }

    /**
     * Change in signal level between two snapshots, or null when the two levels are not the
     * same quantity. LTE reports RSRP (power of one reference-signal resource element), GSM
     * reports RSSI (power of the whole carrier): for the same link RSRP reads some 20-30 dB
     * lower, so subtracting one from the other made nearly every 4G -> 2G change a "spike".
     */
    fun comparableSignalDelta(previousNetworkType: Int, previousDbm: Int, currentNetworkType: Int, currentDbm: Int): Int? {
        val family = signalFamily(currentNetworkType)
        if (family == 0 || family != signalFamily(previousNetworkType)) return null
        return currentDbm - previousDbm
    }

    /**
     * True when both snapshots name a network (MCC+MNC) and the two differ. The operator NAME
     * is not used: it goes "" <-> name while the phone registers and switches between an MVNO
     * and its host network, which is not a change of network.
     */
    fun plmnChanged(previous: CellSnapshot?, current: CellSnapshot): Boolean {
        if (previous == null) return false
        val before = plmn(previous) ?: return false
        val now = plmn(current) ?: return false
        return before != now
    }

    private fun plmn(cell: CellSnapshot): String? {
        val mcc = cell.mcc
        val mnc = cell.mnc
        return if (mcc.isNullOrBlank() || mnc.isNullOrBlank()) null else "$mcc-$mnc"
    }

    /** Worst fix accuracy (metres) with which a speed estimate can count as impossible movement. */
    const val IMPOSSIBLE_SPEED_MAX_ACCURACY_M = 100f

    /** Speed above which movement is impossible on the ground (MovementType.HIGH_SPEED_VEHICLE). */
    private const val IMPOSSIBLE_SPEED_KMH = 350.0

    /**
     * Impossible movement between two fixes [intervalMs] apart, judged only when both fixes
     * report an accuracy of at most [IMPOSSIBLE_SPEED_MAX_ACCURACY_M], and on the smallest
     * distance the two accuracy circles allow (distance minus both radii).
     */
    fun isImpossibleWithAccuracy(distanceMeters: Double, intervalMs: Long, accuracyA: Float?, accuracyB: Float?): Boolean {
        if (accuracyA == null || accuracyB == null || intervalMs <= 0) return false
        if (accuracyA > IMPOSSIBLE_SPEED_MAX_ACCURACY_M || accuracyB > IMPOSSIBLE_SPEED_MAX_ACCURACY_M) return false
        val minDistance = (distanceMeters - accuracyA - accuracyB).coerceAtLeast(0.0)
        val kmh = (minDistance / 1000.0) / (intervalMs / 3_600_000.0)
        return kmh >= IMPOSSIBLE_SPEED_KMH
    }

    /**
     * The time a distance between two snapshots was covered in. A snapshot carries the fix
     * held when it was taken, and fixes arrive up to half a minute apart, so two snapshots
     * 5 s apart can hold fixes 35 s apart: the distance of 35 s over the time of 5 s. Seen on
     * a ride, 2026-12-18 (Pixel 9 Pro XL): "Impossible movement: 395 km/h between accurate
     * fixes" in a car on a motorway, which with a signal jump made a HIGH "cell site
     * simulator" row. With both fix times known the interval is the one between the fixes
     * (0 for the same fix: no speed); otherwise the snapshot interval, as before.
     */
    fun speedIntervalMs(snapshotIntervalMs: Long, fixElapsedA: Long?, fixElapsedB: Long?): Long =
        if (fixElapsedA != null && fixElapsedB != null) (fixElapsedB - fixElapsedA).coerceAtLeast(0L)
        else snapshotIntervalMs

    /** LAC or TAC changed while the cell ID stayed the same (zero / unknown values ignored). */
    fun isLacTacAnomaly(previous: CellSnapshot, current: CellSnapshot): Boolean {
        val lacChanged = previous.lac != null && current.lac != null &&
            previous.lac != current.lac && previous.lac != 0 && current.lac != 0
        val tacChanged = previous.tac != null && current.tac != null &&
            previous.tac != current.tac && previous.tac != 0 && current.tac != 0
        val cellSame = previous.cellId == current.cellId && current.cellId != null
        return (lacChanged || tacChanged) && cellSame
    }

    /**
     * Cell ID changes between consecutive snapshots newer than [cutoff] (snapshot clock). A
     * snapshot without a cell ID (Android reported it as unavailable) says nothing about a
     * change and is skipped: counted as a cell of its own, each such gap on one and the same
     * cell was two changes towards rapid switching.
     */
    fun countCellChanges(history: List<CellSnapshot>, cutoff: Long): Int {
        val recent = history.filter { it.timestamp > cutoff && it.cellId != null }
        var changes = 0
        for (i in 1 until recent.size) {
            if (recent[i].cellId != recent[i - 1].cellId) changes++
        }
        return changes
    }

    /** Suspicious area code or cell ID of the kind test equipment is configured with. */
    fun hasSuspiciousIdentity(cell: CellSnapshot): Boolean =
        (cell.lac != null && cell.lac in SUSPICIOUS_LAC_VALUES) ||
            (cell.tac != null && cell.tac in SUSPICIOUS_TAC_VALUES) ||
            isSuspiciousCellIdPattern(cell.cellId)

    /**
     * IMSI catcher likelihood (0-100) of the serving cell.
     *
     * Balance (changed on purpose, see the notes in the code):
     *  - A downgrade to 2G scores 60 before anything else (30 for the step down, 25 for being
     *    on 2G, 5 for the generation change): MEDIUM at the least.
     *  - A first-time downgrade onto an unknown cell while standing still scores 85: HIGH. It
     *    used to score 95-100 (CRITICAL, "enable airplane mode") because the same fact was
     *    counted twice and a 4G -> 2G unit mismatch was read as a signal spike. That is the
     *    ordinary rural / roaming 2G fallback. CRITICAL now needs one more indicator: a very
     *    strong signal, a suspicious area code or cell ID, a real (same-technology) spike,
     *    impossible movement, or a network change.
     *  - "MNC not in a list of US carriers" is no longer scored: the lists were written from
     *    memory, are not sourced from anything in the repository and were missing real
     *    operators, so the term fired for legitimate networks and proved nothing.
     */
    fun imsiScore(analysis: CellularAnomalyAnalysis, current: CellSnapshot): Int {
        var score = 0

        // ---- Downgrade to 2G
        if (chainEndsInDowngradeTo2g(analysis.encryptionDowngradeChain)) score += 30
        if (analysis.currentEncryption == EncryptionStrength.WEAK ||
            analysis.currentEncryption == EncryptionStrength.NONE) score += 25
        // Per-technology "unusually strong" (see unusuallyStrongThresholdDbm)
        val strong = isUnusuallyStrong(current.networkType, current.signalStrength)
        // A downgrade onto a jump or an unusually strong cell. The strength itself is scored
        // just below; only a same-technology jump adds here, so one fact is not scored twice.
        if (analysis.downgradeWithSignalSpike && !strong) score += 20
        if (analysis.downgradeWithNewTower) score += 15

        // ---- Signal
        if (strong) score += 20
        if (strong && analysis.cellTrustScore < 30) score += 15

        // ---- Movement. Stationary only with a fresh location fix: no GPS is not "not moving"
        if (analysis.impossibleSpeed) score += 15
        if (analysis.movementType == MovementType.STATIONARY && analysis.movementKnown) score += 10

        // ---- Cell familiarity. Not added when downgradeWithNewTower already scored the same
        // fact (the cell is unknown); counting it twice is what pushed a plain fallback to CRITICAL.
        if (analysis.cellTrustScore < 30 && !analysis.downgradeWithNewTower) score += 10

        // ---- Network context
        if (analysis.networkGenerationChange != null) score += 5
        if (analysis.lacTacChanged) score += 10
        if (analysis.operatorChanged) score += 10

        // ---- Identity values typical of test equipment
        if (current.lac != null && current.lac in SUSPICIOUS_LAC_VALUES) score += 25
        if (current.tac != null && current.tac in SUSPICIOUS_TAC_VALUES) score += 20
        if (isSuspiciousCellIdPattern(current.cellId)) score += 15

        return score.coerceIn(0, 100)
    }

    /**
     * Score of a reported downgrade to 2G. A forced step to 2G is the one strong signal a
     * stock phone has, so the report is never rated below MEDIUM (stored and shown). Without
     * the floor a downgrade after a quiet spell (generation history aged out) scored 30, was
     * rated LOW and was dropped by the detection handler.
     */
    fun downgradeScore(heuristicScore: Int): Int = maxOf(heuristicScore, DOWNGRADE_SCORE_FLOOR).coerceAtMost(100)

    /**
     * Minimum score when several independent indicators agree on a cell that never left
     * 4G/5G. Each alone is weak (and scored low on purpose), but a catcher that keeps the
     * phone on LTE shows only these: a change to an unknown cell while standing still, an
     * unknown cell where the surrounding cells are known, a same-technology signal jump, a
     * very strong unknown cell, test-equipment identity values, impossible movement, rapid
     * switching while standing still, an area-code change on the same cell, a network change,
     * a neighbour list collapse / timing advance near zero. Summed through the old formula
     * three of them reached about 43 (LOW), which the handler never stores.
     *
     * Three agreeing indicators: MEDIUM (stored). Four or more: HIGH (alert).
     *
     * [indicatorCount] counts distinct facts about one serving cell, collected over the time
     * the phone stays on it (ServingCellEvidence, CellFact): restatements of one fact (a
     * stationary change and "unknown cell in a familiar area"; a signal jump and a strong
     * signal) count once.
     */
    fun corroborationFloor(indicatorCount: Int): Int = when {
        indicatorCount >= 4 -> DetectionConstants.Cellular.IMSI_HIGH_THRESHOLD
        indicatorCount >= 3 -> DetectionConstants.Cellular.IMSI_MEDIUM_THRESHOLD
        else -> 0
    }

    /** Severity of an anomaly with this IMSI score. */
    fun severityForScore(score: Int): ThreatLevel = when {
        score >= DetectionConstants.Cellular.IMSI_CRITICAL_THRESHOLD -> ThreatLevel.CRITICAL
        score >= DetectionConstants.Cellular.IMSI_HIGH_THRESHOLD -> ThreatLevel.HIGH
        score >= DetectionConstants.Cellular.IMSI_MEDIUM_THRESHOLD -> ThreatLevel.MEDIUM
        score >= DetectionConstants.Cellular.IMSI_LOW_THRESHOLD -> ThreatLevel.LOW
        else -> ThreatLevel.INFO
    }
}
