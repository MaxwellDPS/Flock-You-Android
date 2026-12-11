// These constants are compile-time ints/strings that are only compared or passed on; inlining them is safe below their API level.
@file:SuppressLint("InlinedApi")

package com.flockyou.service

import android.annotation.SuppressLint
import android.os.Build
import android.telephony.*
import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.data.repository.*
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellStatus
import com.flockyou.service.CellularMonitor.CellularEventType
import com.flockyou.service.CellularMonitor.Companion.TAG
import com.flockyou.service.CellularMonitor.Companion.TRUSTED_CELL_THRESHOLD
import com.flockyou.service.CellularMonitor.Companion.UNAVAILABLE_INT
import com.flockyou.service.CellularMonitor.SeenCellTower
import kotlinx.coroutines.*

// Cell snapshot extraction and cell status / seen-tower tracking of CellularMonitor.

internal fun CellularMonitor.takeCellSnapshot(): CellSnapshot? {
    if (!hasPermissions()) return null
    
    try {
        @Suppress("MissingPermission")
        val cellInfoList = telephonyManager.allCellInfo ?: return null
        return extractCellSnapshot(cellInfoList)
    } catch (e: Exception) {
        Log.e(TAG, "Error taking cell snapshot", e)
        return null
    }
}

internal fun CellularMonitor.extractCellSnapshot(cellInfoList: List<CellInfo>): CellSnapshot? {
    // In 5G NSA (Non-Standalone) mode, phones connect to both LTE (anchor) and NR (5G)
    // simultaneously. Prioritize NR cells to correctly show 5G when active.
    val registeredCells = cellInfoList.filter { it.isRegistered }
    if (registeredCells.isEmpty()) return null

    // On dual-SIM devices allCellInfo lists the serving cell of every SIM. Stick to the
    // cells of the default subscription's operator, otherwise the "serving cell" flips
    // between SIMs and produces phantom cell and operator changes.
    val defaultPlmn = try { telephonyManager.networkOperator } catch (e: Exception) { null }
    val candidates = if (!defaultPlmn.isNullOrEmpty()) {
        registeredCells.filter { cellPlmn(it) == defaultPlmn }.ifEmpty { registeredCells }
    } else registeredCells

    // Check for 5G NR first (prioritize over LTE in NSA mode)
    val registeredCell = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        candidates.firstOrNull { it is CellInfoNr } ?: candidates.first()
    } else {
        candidates.first()
    }

    var cellId: Long? = null  // Changed to Long for 5G NCI support
    var lac: Int? = null
    var tac: Int? = null
    var mcc: String? = null
    var mnc: String? = null
    var signalDbm = -100
    var networkType = TelephonyManager.NETWORK_TYPE_UNKNOWN

    when (registeredCell) {
        is CellInfoLte -> {
            cellId = registeredCell.cellIdentity.ci.toLong()
            tac = registeredCell.cellIdentity.tac
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mcc = registeredCell.cellIdentity.mccString
                mnc = registeredCell.cellIdentity.mncString
            }
            signalDbm = registeredCell.cellSignalStrength.dbm
            networkType = TelephonyManager.NETWORK_TYPE_LTE
        }
        is CellInfoGsm -> {
            cellId = registeredCell.cellIdentity.cid.toLong()
            lac = registeredCell.cellIdentity.lac
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mcc = registeredCell.cellIdentity.mccString
                mnc = registeredCell.cellIdentity.mncString
            }
            signalDbm = registeredCell.cellSignalStrength.dbm
            networkType = TelephonyManager.NETWORK_TYPE_GSM
        }
        is CellInfoWcdma -> {
            cellId = registeredCell.cellIdentity.cid.toLong()
            lac = registeredCell.cellIdentity.lac
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mcc = registeredCell.cellIdentity.mccString
                mnc = registeredCell.cellIdentity.mncString
            }
            signalDbm = registeredCell.cellSignalStrength.dbm
            networkType = TelephonyManager.NETWORK_TYPE_UMTS
        }
        is CellInfoCdma -> {
            cellId = registeredCell.cellIdentity.basestationId.toLong()
            signalDbm = registeredCell.cellSignalStrength.dbm
            networkType = TelephonyManager.NETWORK_TYPE_CDMA
        }
    }

    // Handle NR (5G) for API 29+
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        if (registeredCell is CellInfoNr) {
            val nrIdentity = registeredCell.cellIdentity as? CellIdentityNr
            cellId = nrIdentity?.nci  // NCI is already Long, no truncation
            tac = nrIdentity?.tac
            mcc = nrIdentity?.mccString
            mnc = nrIdentity?.mncString
            signalDbm = (registeredCell.cellSignalStrength as? CellSignalStrengthNr)?.dbm ?: -100
            networkType = TelephonyManager.NETWORK_TYPE_NR
        }
    }
    
    // The modem reports CellInfo.UNAVAILABLE (Int.MAX_VALUE / Long.MAX_VALUE) for fields
    // it does not know. Treated as real values they look like a new cell and a
    // "suspiciously strong" signal of 2147483647 dBm.
    if (cellId == UNAVAILABLE_INT.toLong() || cellId == Long.MAX_VALUE) cellId = null
    if (lac == UNAVAILABLE_INT) lac = null
    if (tac == UNAVAILABLE_INT) tac = null
    if (signalDbm == UNAVAILABLE_INT || signalDbm > 0) {
        signalDbm = lastKnownCell?.signalStrength ?: -100
    }

    // PCI / ARFCN / band / RSRP etc. of the same cell, for the status, tower and event records
    servingRadio = extractServingRadio(registeredCell, cellId)
    val radio = readRadioInputs(
        cellInfoList, registeredCell,
        servingPlmn = if (mcc != null && mnc != null) mcc + mnc else null
    )

    return CellSnapshot(
        timestamp = elapsedClock(), // interval math only (speed, switching rate); never displayed
        cellId = cellId,
        lac = lac,
        tac = tac,
        mcc = mcc,
        mnc = mnc,
        signalStrength = signalDbm,
        networkType = networkType,
        latitude = currentLatitude,
        longitude = currentLongitude,
        neighbourCount = radio.neighbourCount,
        timingAdvance = radio.timingAdvance,
        cellInfoAgeMs = radio.infoAgeMs
    )
}

/** MCC+MNC of a cell (e.g. "310260"), or null if unknown. */
private fun CellularMonitor.cellPlmn(cell: CellInfo): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    val (mcc, mnc) = when {
        cell is CellInfoLte -> cell.cellIdentity.mccString to cell.cellIdentity.mncString
        cell is CellInfoGsm -> cell.cellIdentity.mccString to cell.cellIdentity.mncString
        cell is CellInfoWcdma -> cell.cellIdentity.mccString to cell.cellIdentity.mncString
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cell is CellInfoNr ->
            (cell.cellIdentity as? CellIdentityNr)?.let { it.mccString to it.mncString } ?: (null to null)
        else -> null to null
    }
    return if (mcc != null && mnc != null) mcc + mnc else null
}

internal fun CellularMonitor.updateCellStatus(snapshot: CellSnapshot) {
    val cellIdStr = snapshot.cellId?.toString() ?: "Unknown"
    var networkGen = getNetworkGeneration(snapshot.networkType)

    // Check for 5G NSA: In NSA mode, CellInfo shows LTE but TelephonyDisplayInfo shows 5G
    // Override the network generation if we're actually on 5G NSA
    var effectiveNetworkType = snapshot.networkType
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        @Suppress("DEPRECATION") // NR_NSA_MMWAVE is still reported by older Android versions
        val is5gNsa = displayInfoOverrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
            displayInfoOverrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE ||
            displayInfoOverrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED
        if (is5gNsa && networkGen < 5) {
            networkGen = 5
            effectiveNetworkType = TelephonyManager.NETWORK_TYPE_NR
            Log.d(TAG, "5G NSA detected via DisplayInfo override, upgrading display from ${getNetworkTypeName(snapshot.networkType)} to 5G")
        }
    }

    val genName = when (networkGen) {
        5 -> "5G"
        4 -> "4G"
        3 -> "3G"
        2 -> "2G"
        else -> "Unknown"
    }
    
    val signalBars = when {
        snapshot.signalStrength >= -70 -> 4
        snapshot.signalStrength >= -85 -> 3
        snapshot.signalStrength >= -100 -> 2
        snapshot.signalStrength >= -110 -> 1
        else -> 0
    }
    
    val trusted = trustedCells[cellIdStr]
    val trustScore = CellTrust.score(trusted?.seenCount)
    val radio = radioFor(snapshot)
    
    _cellStatus.value = CellStatus(
        cellId = cellIdStr,
        lac = snapshot.lac,
        tac = snapshot.tac,
        mcc = snapshot.mcc,
        mnc = snapshot.mnc,
        operator = telephonyManager.networkOperatorName,
        networkType = getNetworkTypeName(effectiveNetworkType),
        networkGeneration = genName,
        signalStrength = snapshot.signalStrength,
        signalBars = signalBars,
        isTrustedCell = trustScore >= CellTrust.TRUSTED_SCORE,
        trustScore = trustScore,
        isRoaming = telephonyManager.isNetworkRoaming,
        latitude = snapshot.latitude,
        longitude = snapshot.longitude,
        pci = radio?.pci ?: radio?.psc,
        arfcn = radio?.arfcn,
        arfcnKind = radio?.arfcnKind,
        bands = radio?.bands,
        bandwidthKhz = radio?.bandwidthKhz,
        rsrp = radio?.rsrp,
        rsrq = radio?.rsrq,
        sinr = radio?.sinr,
        timingAdvance = radio?.timingAdvance,
        asu = radio?.asu,
        encryption = encryptionLabel(networkGen, snapshot.cellId),
        simSlot = radio?.simSlot
    )
}

internal fun CellularMonitor.updateSeenCellTower(snapshot: CellSnapshot) {
    val cellId = snapshot.cellId?.toString() ?: return

    // Check for 5G NSA: apply same override logic as updateCellStatus()
    var effectiveNetworkType = snapshot.networkType
    var networkGen = getNetworkGeneration(snapshot.networkType)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        @Suppress("DEPRECATION") // NR_NSA_MMWAVE is still reported by older Android versions
        val is5gNsa = displayInfoOverrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
            displayInfoOverrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE ||
            displayInfoOverrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED
        if (is5gNsa && networkGen < 5) {
            networkGen = 5
            effectiveNetworkType = TelephonyManager.NETWORK_TYPE_NR
        }
    }

    val genName = when (networkGen) {
        5 -> "5G"
        4 -> "4G"
        3 -> "3G"
        2 -> "2G"
        else -> "Unknown"
    }
    
    val existing = seenCellTowerMap[cellId]
    val trusted = trustedCells[cellId]
    val radio = radioFor(snapshot)
    val encryption = encryptionLabel(networkGen, snapshot.cellId)
    
    if (existing != null) {
        val updatedTower = existing.copy(
            lastSeen = System.currentTimeMillis(),
            seenCount = existing.seenCount + 1,
            minSignal = minOf(existing.minSignal, snapshot.signalStrength),
            maxSignal = maxOf(existing.maxSignal, snapshot.signalStrength),
            lastSignal = snapshot.signalStrength,
            latitude = snapshot.latitude ?: existing.latitude,
            longitude = snapshot.longitude ?: existing.longitude,
            isTrusted = trusted?.seenCount ?: 0 >= TRUSTED_CELL_THRESHOLD,
            // Radio details of this sighting; kept from earlier ones when not reported now
            pci = radio?.pci ?: existing.pci,
            psc = radio?.psc ?: existing.psc,
            arfcn = radio?.arfcn ?: existing.arfcn,
            arfcnKind = radio?.arfcnKind ?: existing.arfcnKind,
            bands = radio?.bands ?: existing.bands,
            bandwidthKhz = radio?.bandwidthKhz ?: existing.bandwidthKhz,
            simSlot = radio?.simSlot ?: existing.simSlot,
            subscriptionId = radio?.subscriptionId ?: existing.subscriptionId,
            lastRsrp = radio?.rsrp ?: existing.lastRsrp,
            lastRsrq = radio?.rsrq ?: existing.lastRsrq,
            lastSinr = radio?.sinr ?: existing.lastSinr,
            lastTimingAdvance = radio?.timingAdvance ?: existing.lastTimingAdvance,
            encryption = encryption ?: existing.encryption,
            rat = radio?.rat ?: existing.rat
        )
        seenCellTowerMap[cellId] = updatedTower
        persistSeenCellTower(updatedTower)
    } else {
        // New cell discovered - add to timeline
        addTimelineEvent(
            type = CellularEventType.NEW_CELL_DISCOVERED,
            title = "New Cell Tower",
            description = "Cell $cellId (${getNetworkTypeName(effectiveNetworkType)}) - ${telephonyManager.networkOperatorName ?: "Unknown operator"}",
            cellId = cellId,
            networkType = getNetworkTypeName(effectiveNetworkType),
            signalStrength = snapshot.signalStrength
        )

        val newTower = SeenCellTower(
            cellId = cellId,
            lac = snapshot.lac,
            tac = snapshot.tac,
            mcc = snapshot.mcc,
            mnc = snapshot.mnc,
            operator = telephonyManager.networkOperatorName,
            networkType = getNetworkTypeName(effectiveNetworkType),
            networkGeneration = genName,
            firstSeen = System.currentTimeMillis(),
            lastSeen = System.currentTimeMillis(),
            seenCount = 1,
            minSignal = snapshot.signalStrength,
            maxSignal = snapshot.signalStrength,
            lastSignal = snapshot.signalStrength,
            latitude = snapshot.latitude,
            longitude = snapshot.longitude,
            isTrusted = false,
            pci = radio?.pci,
            psc = radio?.psc,
            arfcn = radio?.arfcn,
            arfcnKind = radio?.arfcnKind,
            bands = radio?.bands,
            bandwidthKhz = radio?.bandwidthKhz,
            simSlot = radio?.simSlot,
            subscriptionId = radio?.subscriptionId,
            lastRsrp = radio?.rsrp,
            lastRsrq = radio?.rsrq,
            lastSinr = radio?.sinr,
            lastTimingAdvance = radio?.timingAdvance,
            encryption = encryption,
            rat = radio?.rat
        )
        seenCellTowerMap[cellId] = newTower
        persistSeenCellTower(newTower)
    }

    _seenCellTowers.value = seenCellTowerMap.values
        .sortedByDescending { it.lastSeen }
        .toList()
}
