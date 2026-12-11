// These constants are compile-time ints/strings that are only compared or passed on; inlining them is safe below their API level.
@file:SuppressLint("InlinedApi")

package com.flockyou.service

import android.annotation.SuppressLint
import android.os.Build
import android.telephony.*
import android.util.Log
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellularEvent
import com.flockyou.service.CellularMonitor.CellularEventType
import com.flockyou.service.CellularMonitor.Companion.TAG
import com.flockyou.service.CellularMonitor.Companion.UNAVAILABLE_INT
import kotlinx.coroutines.launch

// Serving-cell radio details, event context, generation / location-area transition events and
// the per-cell sighting history of CellularMonitor. Nothing here changes anomaly scoring.

/**
 * Radio details of the serving cell, read from the registered CellInfo the snapshot was taken
 * from. Every field the modem does not report is null (CellInfo.UNAVAILABLE is mapped to null).
 */
data class ServingRadio(
    val cellId: Long?,
    /** Radio access technology: "NR", "LTE", "WCDMA", "GSM", "CDMA" or "Unknown". */
    val rat: String,
    /** Physical cell id (LTE / NR). */
    val pci: Int? = null,
    /** Primary scrambling code (WCDMA). */
    val psc: Int? = null,
    val arfcn: Int? = null,
    /** Which channel numbering [arfcn] uses: "NR-ARFCN", "EARFCN", "UARFCN" or "ARFCN". */
    val arfcnKind: String? = null,
    /** Bands the cell reports, e.g. "B2,B66" or "n71" (Android 11+). */
    val bands: String? = null,
    val bandwidthKhz: Int? = null,
    val rsrp: Int? = null,
    val rsrq: Int? = null,
    /** LTE RSSNR or NR SS-SINR, dB. */
    val sinr: Int? = null,
    val timingAdvance: Int? = null,
    val asu: Int? = null,
    /** SIM slot (0-based) of the default data subscription, when known (Android 10+). */
    val simSlot: Int? = null,
    val subscriptionId: Int? = null
)

/** A row of the cell sighting history: where the user was when the cell served them. */
data class CellSighting(
    val cellId: String,
    /** Wall-clock time of the observation. */
    val timestamp: Long,
    /** The user's position (never a tower position). */
    val latitude: Double?,
    val longitude: Double?,
    val accuracyM: Float?,
    val dbm: Int,
    val rsrp: Int?,
    val rsrq: Int?,
    val sinr: Int?,
    val timingAdvance: Int?,
    val networkType: String,
    val networkGeneration: String,
    val simSlot: Int?,
    val pci: Int?,
    val arfcn: Int?
)

private fun Int.reported(): Int? = takeIf { it != UNAVAILABLE_INT && it != Int.MIN_VALUE }

private fun Int.asuOrNull(): Int? = takeIf { it in 0..98 }

private fun IntArray.bandList(prefix: String): String? =
    takeIf { it.isNotEmpty() }?.joinToString(",") { "$prefix$it" }

/** Radio details of [cell], the registered cell the serving snapshot was taken from. */
internal fun CellularMonitor.extractServingRadio(cell: CellInfo, cellId: Long?): ServingRadio? = try {
    val (simSlot, subId) = defaultDataSim()
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cell is CellInfoNr -> {
            val id = cell.cellIdentity as? CellIdentityNr
            val ss = cell.cellSignalStrength as? CellSignalStrengthNr
            ServingRadio(
                cellId = cellId, rat = "NR",
                pci = id?.pci?.reported(),
                arfcn = id?.nrarfcn?.reported(), arfcnKind = "NR-ARFCN",
                bands = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) id?.bands?.bandList("n") else null,
                rsrp = ss?.ssRsrp?.reported(), rsrq = ss?.ssRsrq?.reported(), sinr = ss?.ssSinr?.reported(),
                asu = ss?.asuLevel?.asuOrNull(),
                simSlot = simSlot, subscriptionId = subId
            )
        }
        cell is CellInfoLte -> {
            val id = cell.cellIdentity
            val ss = cell.cellSignalStrength
            ServingRadio(
                cellId = cellId, rat = "LTE",
                pci = id.pci.reported(),
                arfcn = id.earfcn.reported(), arfcnKind = "EARFCN",
                bands = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) id.bands.bandList("B") else null,
                bandwidthKhz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.bandwidth.reported() else null,
                rsrp = ss.rsrp.reported(), rsrq = ss.rsrq.reported(), sinr = ss.rssnr.reported(),
                timingAdvance = ss.timingAdvance.reported(), asu = ss.asuLevel.asuOrNull(),
                simSlot = simSlot, subscriptionId = subId
            )
        }
        cell is CellInfoWcdma -> {
            val id = cell.cellIdentity
            ServingRadio(
                cellId = cellId, rat = "WCDMA",
                psc = id.psc.reported(),
                arfcn = id.uarfcn.reported(), arfcnKind = "UARFCN",
                asu = cell.cellSignalStrength.asuLevel.asuOrNull(),
                simSlot = simSlot, subscriptionId = subId
            )
        }
        cell is CellInfoGsm -> {
            val id = cell.cellIdentity
            ServingRadio(
                cellId = cellId, rat = "GSM",
                arfcn = id.arfcn.reported(), arfcnKind = "ARFCN",
                timingAdvance = cell.cellSignalStrength.timingAdvance.reported(),
                asu = cell.cellSignalStrength.asuLevel.asuOrNull(),
                simSlot = simSlot, subscriptionId = subId
            )
        }
        cell is CellInfoCdma -> ServingRadio(
            cellId = cellId, rat = "CDMA",
            asu = cell.cellSignalStrength.asuLevel.asuOrNull(),
            simSlot = simSlot, subscriptionId = subId
        )
        else -> ServingRadio(cellId = cellId, rat = "Unknown", simSlot = simSlot, subscriptionId = subId)
    }
} catch (e: Exception) {
    Log.w(TAG, "Could not read serving cell radio details", e)
    null
}

/** (slot index, subscription id) of the default data SIM; nulls when unknown. No permission needed. */
private fun defaultDataSim(): Pair<Int?, Int?> {
    val subId = SubscriptionManager.getDefaultDataSubscriptionId()
        .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
    val slot = if (subId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        SubscriptionManager.getSlotIndex(subId).takeIf { it >= 0 }
    } else null
    return slot to subId
}

/** Radio details of [snapshot]'s cell, or null if the latest CellInfo described another cell. */
internal fun CellularMonitor.radioFor(snapshot: CellSnapshot?): ServingRadio? {
    val radio = servingRadio ?: return null
    return radio.takeIf { snapshot != null && it.cellId == snapshot.cellId }
}

internal fun generationName(generation: Int): String = when (generation) {
    5 -> "5G"
    4 -> "4G"
    3 -> "3G"
    2 -> "2G"
    else -> "Unknown"
}

/**
 * Encryption the radio technology provides. Without a modem report this is what the RAT is
 * expected to use, not a verified cipher; a modem report (MODEM_NULL_CIPHER, system / OEM
 * builds) for this cell takes precedence.
 */
internal fun CellularMonitor.encryptionLabel(networkGeneration: Int, cellId: Long?): String? {
    lastModemCipherReport?.let { (reportCell, text) ->
        if (reportCell != null && reportCell == cellId) return "Modem reported: $text"
    }
    return when (networkGeneration) {
        5 -> "5G NR, 128-bit NEA (expected)"
        4 -> "LTE, 128-bit EEA (expected)"
        3 -> "UMTS, KASUMI / SNOW 3G (expected)"
        2 -> "2G, A5/x - weak or none"
        else -> null
    }
}

/**
 * Fill the serving-cell columns of a timeline event. The cell is the snapshot being processed
 * (or the last known one). Previous cell / generation default to the last known cell while a
 * new snapshot is processed and differs from it. Location stays the user's, set by the caller.
 */
internal fun CellularMonitor.withServingCellContext(
    event: CellularEvent,
    previousCellId: String?,
    previousNetworkGeneration: String?
): CellularEvent {
    val processing = processingCell
    val cell = processing ?: lastKnownCell
    // An event about another cell (e.g. a modem report) keeps only what the caller gave
    val describesCell = cell != null && (event.cellId == null || event.cellId == cell.cellId?.toString())
    val radio = if (describesCell) radioFor(cell) else null
    val generation = cell?.let { getNetworkGeneration(it.networkType) }
    val previous = if (processing != null) lastKnownCell else null
    val prevCellId = previousCellId
        ?: previous?.cellId?.takeIf { it != processing?.cellId }?.toString()
    val prevGeneration = previousNetworkGeneration
        ?: previous?.let { getNetworkGeneration(it.networkType) }
            ?.takeIf { it != generation }?.let { generationName(it) }
    val operatorName = try { telephonyManager.networkOperatorName?.takeIf { it.isNotBlank() } } catch (e: Exception) { null }
    return event.copy(
        mcc = if (describesCell) cell?.mcc else null,
        mnc = if (describesCell) cell?.mnc else null,
        lac = if (describesCell) cell?.lac else null,
        tac = if (describesCell) cell?.tac else null,
        pci = radio?.pci ?: radio?.psc,
        arfcn = radio?.arfcn,
        band = radio?.bands,
        operatorName = operatorName,
        networkGeneration = if (describesCell) generation?.let { generationName(it) } else null,
        previousCellId = prevCellId,
        previousNetworkGeneration = prevGeneration,
        simSlot = radio?.simSlot
    )
}

/**
 * Timeline events for a network generation change and for a LAC/TAC change between two
 * consecutive serving-cell snapshots. Informational: the anomaly analysis scores these
 * transitions separately and is not affected.
 */
internal fun CellularMonitor.recordTransitionEvents(previous: CellSnapshot, current: CellSnapshot) {
    val previousCellId = previous.cellId?.takeIf { it != current.cellId }?.toString()

    val prevGen = getNetworkGeneration(previous.networkType)
    val curGen = getNetworkGeneration(current.networkType)
    if (prevGen != curGen) {
        val upgrade = prevGen > 0 && curGen > prevGen
        val prevName = generationName(prevGen)
        val curName = generationName(curGen)
        addTimelineEvent(
            // Downgrades and unknown directions stay NETWORK_CHANGE, as before
            type = if (upgrade) CellularEventType.NETWORK_UPGRADE else CellularEventType.NETWORK_CHANGE,
            title = if (upgrade) "Network upgrade: $prevName → $curName" else "Network change: $prevName → $curName",
            description = "${getNetworkTypeName(previous.networkType)} → ${getNetworkTypeName(current.networkType)}",
            cellId = current.cellId?.toString(),
            networkType = getNetworkTypeName(current.networkType),
            signalStrength = current.signalStrength,
            threatLevel = if (curGen == 2 && prevGen > 2) ThreatLevel.LOW else ThreatLevel.INFO,
            previousCellId = previousCellId,
            previousNetworkGeneration = prevName
        )
    }

    val lacChanged = previous.lac != null && current.lac != null && previous.lac != current.lac
    val tacChanged = previous.tac != null && current.tac != null && previous.tac != current.tac
    if (lacChanged || tacChanged) {
        val sameCell = current.cellId != null && current.cellId == previous.cellId
        val changes = buildList {
            if (lacChanged) add("LAC ${previous.lac} → ${current.lac}")
            if (tacChanged) add("TAC ${previous.tac} → ${current.tac}")
        }.joinToString(", ")
        val cellNote = if (sameCell) "cell ${current.cellId} unchanged"
        else "cell ${previous.cellId ?: "?"} → ${current.cellId ?: "?"}"
        addTimelineEvent(
            type = CellularEventType.LAC_TAC_CHANGE,
            title = if (sameCell) "Location area changed on the same cell" else "Location area changed",
            description = "$changes ($cellNote)",
            cellId = current.cellId?.toString(),
            networkType = getNetworkTypeName(current.networkType),
            signalStrength = current.signalStrength,
            threatLevel = if (sameCell) ThreatLevel.LOW else ThreatLevel.INFO,
            previousCellId = previousCellId
        )
    }
}

/**
 * Record a sighting of the serving cell when [shouldRecordSighting] says so (cell changed,
 * 15 min on the same cell, or the user moved 200 m). Interval math uses the monotonic clock;
 * the stored timestamp is wall-clock time. Ephemeral mode keeps nothing on disk.
 */
internal fun CellularMonitor.recordSightingIfDue(snapshot: CellSnapshot) {
    val cellId = snapshot.cellId?.toString() ?: return
    val now = elapsedClock()
    val lat = snapshot.latitude
    val lon = snapshot.longitude
    val last = lastSightings[cellId]
    val due = shouldRecordSighting(lastSightingCellId, last, cellId, now, lat, lon)
    lastSightingCellId = cellId
    if (!due) return

    // Without a fix now, keep the last known position so the 200 m rule still has a reference
    lastSightings[cellId] = LastSighting(now, lat ?: last?.latitude, lon ?: last?.longitude)
    // Ephemeral mode, or the stored privacy settings not read yet: the sighting is not even
    // built, so there is nothing that could be written later. Leaving the mode must never
    // flush sightings observed during it.
    if (!persistenceAllowed) return

    val radio = radioFor(snapshot)
    val generation = getNetworkGeneration(snapshot.networkType)
    persistCellSighting(
        CellSighting(
            cellId = cellId,
            timestamp = System.currentTimeMillis(),
            latitude = lat,
            longitude = lon,
            accuracyM = if (lat != null) currentLocationAccuracyM else null,
            dbm = snapshot.signalStrength,
            rsrp = radio?.rsrp,
            rsrq = radio?.rsrq,
            sinr = radio?.sinr,
            timingAdvance = radio?.timingAdvance,
            networkType = getNetworkTypeName(snapshot.networkType),
            networkGeneration = generationName(generation),
            simSlot = radio?.simSlot,
            pci = radio?.pci ?: radio?.psc,
            arfcn = radio?.arfcn
        )
    )
}

/**
 * Store a sighting in the `cell_sightings` table (bounded per cell and overall by
 * CellSightingRepository). Nothing is written in ephemeral mode, and a sighting observed
 * before the history was cleared is dropped (CellSightingWriter). The user's position is stored
 * only while [CellularMonitor.storeSightingLocation] is set. The cell is not logged.
 */
internal fun CellularMonitor.persistCellSighting(sighting: CellSighting) {
    if (!persistenceAllowed) return
    val ticket = sightingWriter.ticket()
    persistenceScope.launch {
        try {
            // Both conditions are read again when the row is written
            sightingWriter.write(sighting, ticket, { !persistenceAllowed }, { storeSightingLocation })
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist cell sighting", e)
        }
    }
}

/** Delete every stored sighting (clear history, clear persisted data). See [persistCellSighting]. */
internal suspend fun CellularMonitor.deletePersistedSightings() {
    sightingWriter.deleteAll()
}
