package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor.AnomalyConfidence
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellularAnomaly
import com.flockyou.service.CellularMonitor.CellularEvent
import com.flockyou.service.CellularMonitor.TrustedCellInfo
import java.util.UUID

// State that has to survive a restart of the :scanning process: the learned cell baseline
// must be in memory before the first serving cell is judged, and the anomaly list shown in
// the UI is rebuilt from the stored detections. Pure helpers, unit tested without Android.

/**
 * Holds back items until the persisted baseline is loaded.
 *
 * The baseline loads on an IO thread while the telephony callback delivers the serving cell
 * at once. Judging that first cell against an empty trusted-cell map showed a tower seen for
 * weeks as "new" and analysed it as an unknown cell. Items offered while the gate is closed
 * are kept (bounded, oldest dropped) and handed back by [open] in arrival order.
 */
internal class BaselineGate<T>(private val maxPending: Int = 50) {
    private val pending = ArrayDeque<T>()

    @Volatile
    var isOpen = false
        private set

    /** True: process [item] now. False: it is held until [open]. */
    @Synchronized
    fun offer(item: T): Boolean {
        if (isOpen) return true
        if (pending.size >= maxPending) pending.removeFirst()
        pending.addLast(item)
        return false
    }

    /** Open the gate; returns the held items, oldest first. Later calls return nothing. */
    @Synchronized
    fun open(): List<T> {
        isOpen = true
        val held = pending.toList()
        pending.clear()
        return held
    }
}

/** Trust of a cell from how often it has been seen (visits, see CellularMonitor.processSnapshot). */
internal object CellTrust {
    /** Score at and above which a cell counts as trusted (enough visits, 5 unless the user changed it). */
    const val TRUSTED_SCORE = 60

    /**
     * @param trustedThreshold visits before a cell is trusted: the user's "Trusted Cell
     *   Threshold" slider (CellularMonitor.trustedCellThreshold). A cell below it never
     *   scores as trusted, however the higher tiers fall; with the default of 5 the ladder
     *   is 2 / 5 / 10 / 20 visits as before.
     * @param ageMs time since the cell was first seen, or null when it is not known to the
     *   caller. A cell younger than [CellularMonitor.TRUSTED_CELL_MIN_AGE_MS] is "seen
     *   before" (30) at best, however often it was counted: enough visits AND spread over
     *   time. Counting alone let a fake cell that the phone was bounced onto a few times, or
     *   camped on for under an hour, become trusted for good.
     */
    fun score(
        seenCount: Int?,
        trustedThreshold: Int = CellularMonitor.TRUSTED_CELL_THRESHOLD,
        ageMs: Long? = null
    ): Int = when {
        seenCount == null -> 0
        seenCount < trustedThreshold -> if (seenCount >= 2) 30 else 10
        ageMs != null && ageMs < CellularMonitor.TRUSTED_CELL_MIN_AGE_MS -> 30
        seenCount >= 20 -> 100
        seenCount >= 10 -> 80
        else -> TRUSTED_SCORE
    }

    fun isTrusted(
        seenCount: Int?,
        trustedThreshold: Int = CellularMonitor.TRUSTED_CELL_THRESHOLD,
        ageMs: Long? = null
    ): Boolean = score(seenCount, trustedThreshold, ageMs) >= TRUSTED_SCORE

    /**
     * Whether a sighting of a cell counts toward its trust now. At most one sighting per
     * [intervalMs] counts, whether the phone arrived on the cell or stayed on it: counting
     * every arrival let five ping-pongs within minutes reach the threshold.
     *
     * @param lastCountedAtElapsed monotonic time of the last counted sighting in this
     *   process, 0 when none was counted in this process (new record, or loaded from disk).
     * @param lastSeenWall / [nowWall] wall-clock times, used only in that second case, so
     *   that every restart of the scanning process does not add a sighting of its own. A
     *   wall clock that ran backwards counts nothing.
     */
    fun sightingDue(
        seenCount: Int,
        lastCountedAtElapsed: Long,
        nowElapsed: Long,
        lastSeenWall: Long,
        nowWall: Long,
        intervalMs: Long = CellularMonitor.TRUSTED_CELL_RECOUNT_INTERVAL_MS
    ): Boolean = when {
        seenCount <= 0 -> true
        lastCountedAtElapsed != 0L -> nowElapsed - lastCountedAtElapsed >= intervalMs
        else -> nowWall - lastSeenWall >= intervalMs
    }

    /** Start of every key made by [key]. */
    const val KEY_PREFIX = "id3|"

    /** Start of the keys of the previous format (no PCI / channel number), see [legacyKey]. */
    const val LEGACY_KEY_PREFIX = "id2|"

    /** Common start of both; a stored key without it is a bare cell ID of an older build. */
    const val KEY_FAMILY_PREFIX = "id"

    /**
     * Key of a cell in the trusted-cell table: PLMN, TAC/LAC, cell ID and radio type.
     *
     * Trust used to be keyed by the cell ID alone, so a fake cell that copied the cell ID of a
     * known tower under another PLMN or tracking area was trusted at once. A field the modem
     * does not report is "?", which only ever matches another sighting without that field.
     * Null when there is no cell ID: such a cell has no trust record.
     *
     * [pci] (PCI, or PSC on WCDMA) and [arfcn] are the physical identity of the cell. A fake
     * cell can announce any PLMN / TAC / cell ID it likes, but to be trusted it now also has
     * to transmit on the real cell's channel with the real cell's physical ID. The cost: a
     * real cell whose operator re-plans its PCI or channel has to earn trust again.
     */
    fun key(
        mcc: String?, mnc: String?, lac: Int?, tac: Int?, cellId: Long?, networkType: Int,
        pci: Int? = null, arfcn: Int? = null
    ): String? {
        if (cellId == null) return null
        val plmn = if (mcc != null && mnc != null) "$mcc-$mnc" else "?"
        return "$KEY_PREFIX$plmn|${tac ?: lac ?: "?"}|$cellId|$networkType|${pci ?: "?"}|${arfcn ?: "?"}"
    }

    /**
     * Key the previous build stored the same cell under (PLMN, TAC/LAC, cell ID, radio type).
     * A row saved under it is adopted, once, by the first sighting of that cell: the cell
     * keeps its learned trust and is bound to the PCI / channel seen then.
     */
    fun legacyKey(mcc: String?, mnc: String?, lac: Int?, tac: Int?, cellId: Long?, networkType: Int): String? {
        if (cellId == null) return null
        val plmn = if (mcc != null && mnc != null) "$mcc-$mnc" else "?"
        return "$LEGACY_KEY_PREFIX$plmn|${tac ?: lac ?: "?"}|$cellId|$networkType"
    }

    fun isCurrentKey(storedKey: String): Boolean = storedKey.startsWith(KEY_PREFIX)

    fun isLegacyKey(storedKey: String): Boolean = storedKey.startsWith(LEGACY_KEY_PREFIX)

    /**
     * Keys to drop so that a table holds at most [maxSize] entries: the least recently seen
     * first. [entries] are (key, lastSeen) pairs.
     */
    fun <K> overflowKeys(entries: List<Pair<K, Long>>, maxSize: Int): List<K> =
        if (entries.size <= maxSize) emptyList()
        else entries.sortedBy { it.second }.take(entries.size - maxSize).map { it.first }

    /**
     * Note shown under the serving cell, or null for a trusted cell. Only a cell on its first
     * visit is "new"; one seen a few times is known but has not earned trust yet.
     */
    fun untrustedNote(trustScore: Int): String? = when {
        trustScore >= TRUSTED_SCORE -> null
        trustScore <= 10 -> "New cell tower - not previously seen"
        // No visit count: the threshold is a user setting the reader of this score may not know
        else -> "Cell tower seen before - not yet trusted (too few visits so far)"
    }

    /**
     * Combine the persisted record of a cell with sightings made in this process before the
     * load finished. Returns [persisted], updated: counts add up, nothing learned is lost.
     */
    fun merge(live: TrustedCellInfo, persisted: TrustedCellInfo): TrustedCellInfo {
        persisted.seenCount += live.seenCount
        persisted.firstSeen = minOf(persisted.firstSeen, live.firstSeen)
        persisted.lastSeen = maxOf(persisted.lastSeen, live.lastSeen)
        persisted.lastCountedAt = maxOf(persisted.lastCountedAt, live.lastCountedAt)
        live.locations.forEach { loc ->
            if (persisted.locations.size < 10 && loc !in persisted.locations) persisted.locations.add(loc)
        }
        persisted.operator = live.operator ?: persisted.operator
        persisted.networkType = live.networkType ?: persisted.networkType
        return persisted
    }
}

/**
 * Rebuilds the cellular anomaly list from stored detections after a process restart.
 *
 * The list lived only in memory, so the Home tab was empty after every restart although the
 * detections were still in History. A cellular detection carries its anomaly's id in
 * `macAddress` (see SubsystemManager), which keeps the UI's false-positive filter and the
 * "already stored" check working for restored entries. Nothing new is persisted: wiping the
 * detections (nuke, quick wipe, screen-lock purge, clear history) also empties this list at
 * the next start.
 */
internal object CellularAnomalyRestore {
    /** Detections older than this are history, not current anomalies. */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private const val EVENT_MATCH_WINDOW_MS = 5_000L

    fun fromDetections(detections: List<Detection>, events: List<CellularEvent>): List<CellularAnomaly> =
        detections.mapNotNull { fromDetection(it, events) }
            .distinctBy { it.id }
            .sortedBy { it.timestamp }

    fun fromDetection(detection: Detection, events: List<CellularEvent>): CellularAnomaly? {
        if (detection.protocol != DetectionProtocol.CELLULAR) return null
        val id = detection.macAddress?.takeIf { isUuid(it) } ?: return null
        if (detection.matchedPatterns?.contains("[TEST_MODE") == true) return null
        val type = typeOf(detection) ?: return null

        // The timeline event written with the anomaly holds its original wording
        val event = events.firstOrNull {
            it.isAnomaly && it.title.endsWith(type.displayName) &&
                kotlin.math.abs(it.timestamp - detection.timestamp) <= EVENT_MATCH_WINDOW_MS
        }
        return CellularAnomaly(
            id = id,
            timestamp = detection.timestamp,
            type = type,
            severity = detection.threatLevel,
            confidence = when (detection.threatLevel) {
                ThreatLevel.CRITICAL -> AnomalyConfidence.CRITICAL
                ThreatLevel.HIGH -> AnomalyConfidence.HIGH
                ThreatLevel.MEDIUM -> AnomalyConfidence.MEDIUM
                else -> AnomalyConfidence.LOW
            },
            description = event?.description ?: type.userFriendlyExplanation,
            technicalDetails = detection.rawData ?: "Restored from the stored detection",
            cellId = detection.manufacturer?.removePrefix("Cell: ")?.trim()?.toLongOrNull(),
            previousCellId = null,
            signalStrength = detection.rssi,
            previousSignalStrength = null,
            networkType = event?.networkType ?: "Unknown",
            previousNetworkType = null,
            mccMnc = null,
            latitude = detection.latitude,
            longitude = detection.longitude,
            contributingFactors = factorsOf(detection.matchedPatterns)
        )
    }

    private fun typeOf(detection: Detection): AnomalyType? {
        // deviceName is "<emoji> <display name>"; several types share one detection method
        detection.deviceName?.let { name ->
            AnomalyType.entries.firstOrNull { name.endsWith(it.displayName) }?.let { return it }
        }
        return when (detection.detectionMethod) {
            DetectionMethod.CELL_ENCRYPTION_DOWNGRADE -> AnomalyType.ENCRYPTION_DOWNGRADE
            DetectionMethod.CELL_SUSPICIOUS_NETWORK -> AnomalyType.SUSPICIOUS_NETWORK
            DetectionMethod.CELL_TOWER_CHANGE -> AnomalyType.CELL_TOWER_CHANGE
            DetectionMethod.CELL_RAPID_SWITCHING -> AnomalyType.RAPID_CELL_SWITCHING
            DetectionMethod.CELL_SIGNAL_ANOMALY -> AnomalyType.SIGNAL_SPIKE
            DetectionMethod.CELL_LAC_TAC_ANOMALY -> AnomalyType.LAC_TAC_ANOMALY
            DetectionMethod.CELL_NEIGHBOUR_COLLAPSE -> AnomalyType.NEIGHBOUR_LIST_COLLAPSE
            DetectionMethod.CELL_TIMING_ADVANCE_NEAR_ZERO -> AnomalyType.TIMING_ADVANCE_NEAR_ZERO
            DetectionMethod.CELL_NEIGHBOURHOOD_ANOMALY -> AnomalyType.NEIGHBOURHOOD_ANOMALY
            DetectionMethod.CELL_TIMING_ADVANCE_MISMATCH -> AnomalyType.TIMING_ADVANCE_MISMATCH
            DetectionMethod.CELL_MODEM_NULL_CIPHER -> AnomalyType.MODEM_NULL_CIPHER
            DetectionMethod.CELL_IDENTIFIER_DISCLOSURE -> AnomalyType.IDENTIFIER_DISCLOSURE
            DetectionMethod.CELL_REGISTRATION_REJECT -> AnomalyType.REGISTRATION_REJECT
            DetectionMethod.CELL_BARRING_ANOMALY -> AnomalyType.CELL_BARRING_ANOMALY
            DetectionMethod.CELL_NETWORK_SCAN_FINDING -> AnomalyType.NETWORK_SCAN_FINDING
            DetectionMethod.CELL_FAKE_EMERGENCY_ALERT -> AnomalyType.SUSPICIOUS_EMERGENCY_ALERT
            else -> null
        }
    }

    private fun factorsOf(matchedPatterns: String?): List<String> {
        val text = matchedPatterns?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        if (text.startsWith("[")) {
            try {
                return com.google.gson.Gson().fromJson(text, Array<String>::class.java).toList()
            } catch (e: Exception) {
                // not JSON after all: fall through to the plain list
            }
        }
        return text.split(", ").filter { it.isNotBlank() }
    }

    private fun isUuid(value: String): Boolean = try {
        UUID.fromString(value)
        true
    } catch (e: IllegalArgumentException) {
        false
    }
}
