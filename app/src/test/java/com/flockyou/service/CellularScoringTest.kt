package com.flockyou.service

import android.telephony.TelephonyManager
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis
import com.flockyou.service.CellularMonitor.EncryptionStrength
import com.flockyou.service.CellularMonitor.MovementType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure cellular rules ([CellularScoring]) as the monitor runs them. All identifiers are
 * made up.
 */
class CellularScoringTest {

    private val gsm = TelephonyManager.NETWORK_TYPE_GSM
    private val edge = TelephonyManager.NETWORK_TYPE_EDGE
    private val umts = TelephonyManager.NETWORK_TYPE_UMTS
    private val hspa = TelephonyManager.NETWORK_TYPE_HSPA
    private val tdScdma = TelephonyManager.NETWORK_TYPE_TD_SCDMA
    private val lte = TelephonyManager.NETWORK_TYPE_LTE
    private val nr = TelephonyManager.NETWORK_TYPE_NR
    private val unknown = TelephonyManager.NETWORK_TYPE_UNKNOWN

    private fun cell(
        cellId: Long? = 7_001_001L,
        mcc: String? = "734",
        mnc: String? = "56",
        tac: Int? = 4100,
        lac: Int? = null,
        networkType: Int = lte,
        signal: Int = -95,
        timestamp: Long = 0L
    ) = CellSnapshot(
        timestamp = timestamp, cellId = cellId, lac = lac, tac = tac, mcc = mcc, mnc = mnc,
        signalStrength = signal, networkType = networkType, latitude = null, longitude = null
    )

    private fun analysis(
        chain: List<String> = listOf("4G"),
        current: EncryptionStrength = EncryptionStrength.STRONG,
        downgradeWithSpike: Boolean = false,
        downgradeWithNewTower: Boolean = false,
        trust: Int = 60,
        movement: MovementType = MovementType.STATIONARY,
        movementKnown: Boolean = false,
        impossibleSpeed: Boolean = false,
        generationChange: String? = null,
        lacTacChanged: Boolean = false,
        operatorChanged: Boolean = false,
        signal: Int = -95
    ) = CellularAnomalyAnalysis(
        encryptionDowngradeChain = chain,
        downgradeWithSignalSpike = downgradeWithSpike,
        downgradeWithNewTower = downgradeWithNewTower,
        imsiCatcherScore = 0,
        distanceMeters = 0.0,
        speedKmh = 0.0,
        movementType = movement,
        impossibleSpeed = impossibleSpeed,
        timeBetweenSamplesMs = 5_000L,
        cellTrustScore = trust,
        cellSeenCount = 1,
        isInFamiliarArea = false,
        nearbyTrustedCells = 0,
        cellAgeSeconds = 0L,
        currentEncryption = current,
        previousEncryption = null,
        encryptionDowngraded = downgradeWithNewTower || downgradeWithSpike,
        vulnerabilityNote = null,
        networkGenerationChange = generationChange,
        lacTacChanged = lacTacChanged,
        operatorChanged = operatorChanged,
        isRoaming = false,
        signalDeltaDbm = 0,
        signalSpikeDetected = false,
        currentSignalDbm = signal,
        signalQuality = "Fair",
        movementKnown = movementKnown
    )

    // ==================== Radio generation ====================

    @Test
    fun `generation of each radio type`() {
        assertEquals(2, CellularScoring.generation(gsm))
        assertEquals(2, CellularScoring.generation(edge))
        assertEquals(3, CellularScoring.generation(umts))
        assertEquals(3, CellularScoring.generation(hspa))
        assertEquals(3, CellularScoring.generation(tdScdma))
        assertEquals(4, CellularScoring.generation(lte))
        assertEquals(5, CellularScoring.generation(nr))
        assertEquals(0, CellularScoring.generation(unknown))
        assertEquals(0, CellularScoring.generation(9_999))
        assertEquals("Unknown", CellularScoring.generationName(0))
        assertEquals("2G", CellularScoring.generationName(2))
    }

    @Test
    fun `unknown radio type is unknown security, not the weakest class`() {
        assertEquals(EncryptionStrength.UNKNOWN, CellularScoring.radioSecurity(unknown))
        assertEquals(EncryptionStrength.WEAK, CellularScoring.radioSecurity(gsm))
        assertEquals(EncryptionStrength.MODERATE, CellularScoring.radioSecurity(tdScdma))
        assertEquals(EncryptionStrength.STRONG, CellularScoring.radioSecurity(lte))
        assertEquals(EncryptionStrength.STRONG, CellularScoring.radioSecurity(nr))
    }

    // ==================== Downgrade ====================

    @Test
    fun `step from 3G 4G or 5G to 2G is a downgrade to 2G`() {
        assertTrue(CellularScoring.isDowngradeTo2g(lte, gsm))
        assertTrue(CellularScoring.isDowngradeTo2g(nr, edge))
        assertTrue(CellularScoring.isDowngradeTo2g(umts, gsm))
        assertTrue(CellularScoring.isDowngradeTo2g(tdScdma, gsm))
    }

    @Test
    fun `no downgrade to 2G within 2G, upwards, to 3G or with an unknown side`() {
        assertFalse(CellularScoring.isDowngradeTo2g(gsm, edge))
        assertFalse(CellularScoring.isDowngradeTo2g(gsm, lte))
        assertFalse(CellularScoring.isDowngradeTo2g(lte, umts))
        assertFalse(CellularScoring.isDowngradeTo2g(lte, lte))
        // A cell the modem did not classify used to be read as "no encryption"
        assertFalse(CellularScoring.isDowngradeTo2g(lte, unknown))
        assertFalse(CellularScoring.isDowngradeTo2g(unknown, gsm))
    }

    @Test
    fun `generation downgrade needs two known generations`() {
        assertTrue(CellularScoring.isGenerationDowngrade(lte, umts))
        assertTrue(CellularScoring.isGenerationDowngrade(nr, lte))
        assertFalse(CellularScoring.isGenerationDowngrade(umts, lte))
        assertFalse(CellularScoring.isGenerationDowngrade(lte, unknown))
        assertFalse(CellularScoring.isGenerationDowngrade(unknown, gsm))
    }

    @Test
    fun `chain that bounced before falling to 2G still ends in a downgrade`() {
        assertTrue(CellularScoring.chainEndsInDowngradeTo2g(listOf("4G", "5G", "4G", "2G")))
        assertTrue(CellularScoring.chainEndsInDowngradeTo2g(listOf("5G", "4G", "3G", "2G")))
        assertTrue(CellularScoring.chainEndsInDowngradeTo2g(listOf("2G", "4G", "2G")))
        assertFalse(CellularScoring.chainEndsInDowngradeTo2g(listOf("2G")))
        assertFalse(CellularScoring.chainEndsInDowngradeTo2g(listOf("2G", "2G")))
        assertFalse(CellularScoring.chainEndsInDowngradeTo2g(listOf("4G", "2G", "4G")))
        assertFalse(CellularScoring.chainEndsInDowngradeTo2g(listOf("Unknown", "2G")))
        assertFalse(CellularScoring.chainEndsInDowngradeTo2g(emptyList()))
    }

    @Test
    fun `reported downgrade is never scored below MEDIUM`() {
        assertEquals(50, CellularScoring.downgradeScore(0))
        assertEquals(50, CellularScoring.downgradeScore(30))
        assertEquals(85, CellularScoring.downgradeScore(85))
        assertEquals(100, CellularScoring.downgradeScore(140))
        assertEquals(ThreatLevel.MEDIUM, CellularScoring.severityForScore(CellularScoring.downgradeScore(0)))
    }

    // ==================== Signal ====================

    @Test
    fun `signal levels of different radio technologies are not compared`() {
        // LTE RSRP against GSM RSSI: a 50 dB "jump" that is only the change of unit
        assertNull(CellularScoring.comparableSignalDelta(lte, -110, gsm, -60))
        assertNull(CellularScoring.comparableSignalDelta(umts, -100, lte, -70))
        assertNull(CellularScoring.comparableSignalDelta(unknown, -100, unknown, -70))
        assertEquals(30, CellularScoring.comparableSignalDelta(lte, -100, lte, -70))
        assertEquals(30, CellularScoring.comparableSignalDelta(lte, -100, nr, -70))
        assertEquals(-12, CellularScoring.comparableSignalDelta(gsm, -70, edge, -82))
    }

    // ==================== Network change ====================

    @Test
    fun `network change needs two known and different PLMNs`() {
        assertTrue(CellularScoring.plmnChanged(cell(), cell(mnc = "57")))
        assertTrue(CellularScoring.plmnChanged(cell(), cell(mcc = "735")))
        assertFalse(CellularScoring.plmnChanged(cell(), cell()))
        assertFalse(CellularScoring.plmnChanged(null, cell()))
        // Registering: the PLMN is briefly blank. Not a change of network
        assertFalse(CellularScoring.plmnChanged(cell(mcc = null, mnc = null), cell()))
        assertFalse(CellularScoring.plmnChanged(cell(), cell(mcc = "", mnc = "")))
    }

    @Test
    fun `area code change on the same cell`() {
        assertTrue(CellularScoring.isLacTacAnomaly(cell(tac = 4100), cell(tac = 4101)))
        assertTrue(CellularScoring.isLacTacAnomaly(cell(tac = null, lac = 12), cell(tac = null, lac = 13)))
        assertFalse(CellularScoring.isLacTacAnomaly(cell(tac = 4100), cell(cellId = 7_001_002L, tac = 4101)))
        assertFalse(CellularScoring.isLacTacAnomaly(cell(tac = 0), cell(tac = 4101)))
        assertFalse(CellularScoring.isLacTacAnomaly(cell(tac = 4100), cell(tac = null)))
        assertFalse(CellularScoring.isLacTacAnomaly(cell(cellId = null, tac = 4100), cell(cellId = null, tac = 4101)))
    }

    @Test
    fun `cell changes are counted inside the window only`() {
        val history = listOf(
            cell(cellId = 1L, timestamp = 1_000L),
            cell(cellId = 2L, timestamp = 50_000L),
            cell(cellId = 2L, timestamp = 60_000L),
            cell(cellId = 3L, timestamp = 70_000L),
            cell(cellId = 2L, timestamp = 80_000L)
        )
        assertEquals(2, CellularScoring.countCellChanges(history, cutoff = 40_000L))
        assertEquals(3, CellularScoring.countCellChanges(history, cutoff = 0L))
        assertEquals(0, CellularScoring.countCellChanges(history, cutoff = 80_000L))
        assertEquals(0, CellularScoring.countCellChanges(emptyList(), cutoff = 0L))
    }

    @Test
    fun `a snapshot without a cell ID is not a cell change`() {
        val ids = listOf(1L, null, 1L, null, 1L, null, 1L)
        val sameCell = ids.mapIndexed { i, id -> cell(cellId = id, timestamp = 1_000L * (i + 1)) }
        assertEquals(0, CellularScoring.countCellChanges(sameCell, cutoff = 0L))
        // A real change across such a gap still counts, once
        val moved = listOf(1L, null, 2L).mapIndexed { i, id -> cell(cellId = id, timestamp = 1_000L * (i + 1)) }
        assertEquals(1, CellularScoring.countCellChanges(moved, cutoff = 0L))
    }

    // ==================== IMSI score ====================

    @Test
    fun `quiet trusted LTE cell scores nothing`() {
        assertEquals(0, CellularScoring.imsiScore(analysis(), cell()))
    }

    @Test
    fun `downgrade to 2G alone is MEDIUM`() {
        val a = analysis(chain = listOf("4G", "2G"), current = EncryptionStrength.WEAK, generationChange = "4G -> 2G")
        val score = CellularScoring.imsiScore(a, cell(networkType = gsm, tac = null, lac = 4100))
        assertEquals(60, score)
        assertEquals(ThreatLevel.MEDIUM, CellularScoring.severityForScore(score))
    }

    @Test
    fun `first-time downgrade onto an unknown cell while standing still is HIGH, not CRITICAL`() {
        val a = analysis(
            chain = listOf("4G", "2G"), current = EncryptionStrength.WEAK, generationChange = "4G -> 2G",
            downgradeWithNewTower = true, trust = 10, movementKnown = true
        )
        val score = CellularScoring.imsiScore(a, cell(networkType = gsm, tac = null, lac = 4100))
        // 30 + 25 + 15 + 10 + 5; the unknown cell is counted once, not twice
        assertEquals(85, score)
        assertEquals(ThreatLevel.HIGH, CellularScoring.severityForScore(score))
    }

    @Test
    fun `same downgrade with one more indicator is CRITICAL`() {
        val base = analysis(
            chain = listOf("4G", "2G"), current = EncryptionStrength.WEAK, generationChange = "4G -> 2G",
            downgradeWithNewTower = true, trust = 10, movementKnown = true
        )
        val gsmCell = cell(networkType = gsm, tac = null, lac = 4100)
        assertTrue(CellularScoring.imsiScore(base.copy(downgradeWithSignalSpike = true), gsmCell) >= 90)
        assertTrue(CellularScoring.imsiScore(base.copy(operatorChanged = true), gsmCell) >= 90)
        assertTrue(CellularScoring.imsiScore(base.copy(impossibleSpeed = true), gsmCell) >= 90)
        assertTrue(CellularScoring.imsiScore(base, gsmCell.copy(lac = 1)) >= 90)
        // A 3G cell with an unusually strong pilot (RSCP) is the strong-signal indicator
        val umtsCell = cell(networkType = umts, tac = null, lac = 4100, signal = -40)
        assertTrue(CellularScoring.imsiScore(base.copy(currentSignalDbm = -40), umtsCell) >= 90)
    }

    @Test
    fun `stationary rural 2G fallback next to a mast stays HIGH, not CRITICAL`() {
        // GSM RSSI saturates at -51 dBm near any mast: no strong-signal term for GSM
        val a = analysis(
            chain = listOf("4G", "2G"), current = EncryptionStrength.WEAK, generationChange = "4G -> 2G",
            downgradeWithNewTower = true, trust = 10, movementKnown = true, signal = -50
        )
        val score = CellularScoring.imsiScore(a, cell(networkType = gsm, tac = null, lac = 4100, signal = -50))
        assertEquals(85, score)
        assertEquals(ThreatLevel.HIGH, CellularScoring.severityForScore(score))
        // Never below MEDIUM (the 2G floor stays)
        assertTrue(CellularScoring.downgradeScore(0) >= 50)
    }

    @Test
    fun `unusually strong is judged per radio technology`() {
        assertTrue(CellularScoring.isUnusuallyStrong(lte, -55))
        assertFalse(CellularScoring.isUnusuallyStrong(lte, -56))
        assertTrue(CellularScoring.isUnusuallyStrong(nr, -50))
        assertTrue(CellularScoring.isUnusuallyStrong(umts, -45))
        assertFalse(CellularScoring.isUnusuallyStrong(umts, -50))
        assertFalse(CellularScoring.isUnusuallyStrong(gsm, -51))
        assertFalse(CellularScoring.isUnusuallyStrong(unknown, -30))
    }

    @Test
    fun `network codes from the operator string, and the last known generation behind an unknown one`() {
        assertEquals("001" to "01", CellularScoring.splitPlmn("00101"))
        assertEquals("310" to "260", CellularScoring.splitPlmn("310260"))
        assertNull(CellularScoring.splitPlmn(""))
        assertNull(CellularScoring.splitPlmn("31026a"))
        assertNull(CellularScoring.splitPlmn(null))
        // LTE -> unknown -> GSM is still a downgrade
        val reference = CellularScoring.generationReference(unknown, lte)
        assertTrue(CellularScoring.isDowngradeTo2g(reference, gsm))
        assertEquals(umts, CellularScoring.generationReference(umts, lte))
        assertEquals(unknown, CellularScoring.generationReference(unknown, null))
    }

    @Test
    fun `clone floor needs a trusted cell and a user standing still`() {
        assertEquals(0, CellularScoring.trustedCellCloneFloor(false, true, true, true))
        assertEquals(0, CellularScoring.trustedCellCloneFloor(true, false, true, true))
        assertEquals(ThreatLevel.MEDIUM, CellularScoring.severityForScore(CellularScoring.trustedCellCloneFloor(true, true, true, false)))
        assertEquals(ThreatLevel.MEDIUM, CellularScoring.severityForScore(CellularScoring.trustedCellCloneFloor(true, true, false, true)))
        assertEquals(ThreatLevel.HIGH, CellularScoring.severityForScore(CellularScoring.trustedCellCloneFloor(true, true, true, true)))
    }

    @Test
    fun `no location fix is not read as standing still`() {
        val moving = analysis(trust = 60, movementKnown = false)
        val still = analysis(trust = 60, movementKnown = true)
        assertEquals(0, CellularScoring.imsiScore(moving, cell()))
        assertEquals(10, CellularScoring.imsiScore(still, cell()))
    }

    @Test
    fun `no score term depends on the MNC`() {
        val a = analysis()
        val scores = listOf("260", "999", "56", "7").map { CellularScoring.imsiScore(a, cell(mcc = "310", mnc = it)) }
        assertEquals(listOf(0, 0, 0, 0), scores)
    }

    @Test
    fun `test-equipment identity values add to the score`() {
        assertTrue(CellularScoring.hasSuspiciousIdentity(cell(tac = 1)))
        assertTrue(CellularScoring.hasSuspiciousIdentity(cell(tac = null, lac = 3)))
        assertFalse(CellularScoring.hasSuspiciousIdentity(cell()))
        assertEquals(20, CellularScoring.imsiScore(analysis(), cell(tac = 1)))
    }

    // ==================== Floors and severity ====================

    @Test
    fun `agreeing weak indicators are rated MEDIUM from three and HIGH from four`() {
        assertEquals(0, CellularScoring.corroborationFloor(0))
        assertEquals(0, CellularScoring.corroborationFloor(2))
        assertEquals(ThreatLevel.MEDIUM, CellularScoring.severityForScore(CellularScoring.corroborationFloor(3)))
        assertEquals(ThreatLevel.HIGH, CellularScoring.severityForScore(CellularScoring.corroborationFloor(4)))
        assertEquals(ThreatLevel.HIGH, CellularScoring.severityForScore(CellularScoring.corroborationFloor(9)))
    }

    @Test
    fun `severity bands`() {
        assertEquals(ThreatLevel.INFO, CellularScoring.severityForScore(29))
        assertEquals(ThreatLevel.LOW, CellularScoring.severityForScore(30))
        assertEquals(ThreatLevel.MEDIUM, CellularScoring.severityForScore(50))
        assertEquals(ThreatLevel.HIGH, CellularScoring.severityForScore(70))
        assertEquals(ThreatLevel.HIGH, CellularScoring.severityForScore(89))
        assertEquals(ThreatLevel.CRITICAL, CellularScoring.severityForScore(90))
    }

    // ==================== Trust ====================

    @Test
    fun `enough sightings are not enough while the cell is younger than a day`() {
        val day = CellularMonitor.TRUSTED_CELL_MIN_AGE_MS
        assertEquals(30, CellTrust.score(5, 5, ageMs = day - 1))
        assertEquals(30, CellTrust.score(40, 5, ageMs = 60_000L))
        assertFalse(CellTrust.isTrusted(40, 5, ageMs = 60_000L))
        assertEquals(60, CellTrust.score(5, 5, ageMs = day))
        assertEquals(100, CellTrust.score(40, 5, ageMs = day))
        // Too few sightings stay untrusted however old the record is
        assertEquals(30, CellTrust.score(4, 5, ageMs = 30 * day))
        assertEquals(10, CellTrust.score(1, 5, ageMs = 30 * day))
    }

    @Test
    fun `sightings count at most once per interval, and a restart adds none`() {
        val interval = 600_000L
        // New record
        assertTrue(CellTrust.sightingDue(0, 0L, 5_000L, 0L, 0L, interval))
        // Counted in this process: the monotonic clock decides
        assertFalse(CellTrust.sightingDue(1, 5_000L, 5_000L + interval - 1, 0L, 0L, interval))
        assertTrue(CellTrust.sightingDue(1, 5_000L, 5_000L + interval, 0L, 0L, interval))
        // Loaded from disk (not counted in this process): the wall clock decides
        assertFalse(CellTrust.sightingDue(3, 0L, 9_000L, lastSeenWall = 1_000_000L, nowWall = 1_060_000L, intervalMs = interval))
        assertTrue(CellTrust.sightingDue(3, 0L, 9_000L, lastSeenWall = 1_000_000L, nowWall = 1_000_000L + interval, intervalMs = interval))
        // Wall clock ran backwards
        assertFalse(CellTrust.sightingDue(3, 0L, 9_000L, lastSeenWall = 1_000_000L, nowWall = 500_000L, intervalMs = interval))
    }

    @Test
    fun `physical cell identity is part of the trust key`() {
        val key = CellTrust.key("734", "56", null, 4100, 7_001_001L, lte, pci = 101, arfcn = 1850)!!
        assertTrue(CellTrust.isCurrentKey(key))
        assertFalse(CellTrust.isLegacyKey(key))
        assertFalse(key == CellTrust.key("734", "56", null, 4100, 7_001_001L, lte, pci = 102, arfcn = 1850))
        assertFalse(key == CellTrust.key("734", "56", null, 4100, 7_001_001L, lte, pci = 101, arfcn = 2850))
        assertFalse(key == CellTrust.key("734", "56", null, 4100, 7_001_001L, lte))
        val legacy = CellTrust.legacyKey("734", "56", null, 4100, 7_001_001L, lte)!!
        assertTrue(CellTrust.isLegacyKey(legacy))
        assertFalse(CellTrust.isCurrentKey(legacy))
        assertTrue(legacy.startsWith(CellTrust.KEY_FAMILY_PREFIX) && key.startsWith(CellTrust.KEY_FAMILY_PREFIX))
        assertNull(CellTrust.legacyKey("734", "56", null, 4100, null, lte))
    }

    @Test
    fun `table overflow drops the least recently seen`() {
        val entries = listOf("a" to 30L, "b" to 10L, "c" to 20L, "d" to 40L)
        assertEquals(listOf("b", "c"), CellTrust.overflowKeys(entries, 2))
        assertEquals(emptyList<String>(), CellTrust.overflowKeys(entries, 4))
        assertEquals(emptyList<String>(), CellTrust.overflowKeys(entries, 9))
    }

    @Test
    fun `impossible speed needs two accurate fixes and allows for their error`() {
        // 5 km in 30 s = 600 km/h
        assertTrue(CellularScoring.isImpossibleWithAccuracy(5_000.0, 30_000L, 10f, 10f))
        // A fix without accuracy, or a coarse (cell / WiFi) fix, cannot show it
        assertFalse(CellularScoring.isImpossibleWithAccuracy(5_000.0, 30_000L, null, 10f))
        assertFalse(CellularScoring.isImpossibleWithAccuracy(5_000.0, 30_000L, 10f, 1_500f))
        // 3 km in 30 s (360 km/h) is within reach once 100 m of error on each side is allowed for
        assertFalse(CellularScoring.isImpossibleWithAccuracy(3_000.0, 30_000L, 100f, 100f))
    }

    @Test
    fun `speed is taken over the time between the fixes, not the snapshots`() {
        // Snapshots 5 s apart holding fixes 35 s apart: 550 m is 57 km/h, not 396 km/h
        val interval = CellularScoring.speedIntervalMs(5_000L, 100_000L, 135_000L)
        assertEquals(35_000L, interval)
        assertFalse(CellularScoring.isImpossibleWithAccuracy(550.0, interval, 5f, 5f))
        assertTrue(CellularScoring.isImpossibleWithAccuracy(550.0, 5_000L, 5f, 5f))
        // The same fix in both snapshots: no interval, no speed
        assertEquals(0L, CellularScoring.speedIntervalMs(5_000L, 100_000L, 100_000L))
        // Fix time not known: the snapshot interval, as before
        assertEquals(5_000L, CellularScoring.speedIntervalMs(5_000L, null, 135_000L))
    }
}
