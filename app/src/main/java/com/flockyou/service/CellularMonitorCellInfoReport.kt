// These constants are compile-time ints/strings that are only compared or passed on; inlining them is safe below their API level.
@file:SuppressLint("InlinedApi")
@file:Suppress("DEPRECATION")

package com.flockyou.service

import android.annotation.SuppressLint
import android.os.Build
import android.telephony.*
import android.util.Log
import com.flockyou.service.CellularMonitor.Companion.TAG
import com.flockyou.service.CellularMonitor.Companion.UNAVAILABLE_INT
import com.flockyou.service.cellinfo.CellDetail
import com.flockyou.service.cellinfo.CellInfoReport
import com.flockyou.service.cellinfo.SimCellInfo

// Per-SIM CellInfoReport of the Cell info page, built from the CellInfo list the telephony callback delivers.
// Read-only: nothing here changes anomaly scoring, trust or the timeline.

private fun Int.ok(): Int? = takeIf { it != UNAVAILABLE_INT && it != Int.MIN_VALUE }
private fun Long.ok(): Long? = takeIf { it != Long.MAX_VALUE && it != UNAVAILABLE_INT.toLong() }
private fun IntArray.bands(prefix: String): String? = takeIf { it.isNotEmpty() }?.joinToString(",") { "$prefix$it" }

/** Builds the report for [cellInfoList] and publishes it on [CellularMonitor.cellInfoReport]. Never throws. */
internal fun CellularMonitor.publishCellInfoReport(cellInfoList: List<CellInfo>) {
    _cellInfoReport.value = try {
        buildCellInfoReport(cellInfoList)
    } catch (e: Exception) {
        Log.w(TAG, "Could not build cell info report", e)
        CellInfoReport(timestamp = System.currentTimeMillis(), sims = emptyList(), error = e.message ?: e.javaClass.simpleName)
    }
}

/** Report shown when the cell permissions are missing. */
internal fun CellularMonitor.publishPermissionMissingReport() {
    _cellInfoReport.value = CellInfoReport(timestamp = System.currentTimeMillis(), sims = emptyList(), permissionMissing = true)
}

private data class SimMeta(val slot: Int?, val subId: Int?, val carrier: String?, val plmn: String?, val roaming: Boolean?,
                           val dataType: String?, val voiceType: String?)

@SuppressLint("MissingPermission")
private fun CellularMonitor.activeSims(): List<SimMeta> {
    val subs: List<SubscriptionInfo> = try {
        val sm = context.getSystemService(SubscriptionManager::class.java)
        sm?.activeSubscriptionInfoList.orEmpty()
    } catch (e: SecurityException) {
        emptyList()
    } catch (e: Exception) {
        emptyList()
    }
    return subs.map { sub ->
        val tm = try { telephonyManager.createForSubscriptionId(sub.subscriptionId) } catch (e: Exception) { null }
        SimMeta(
            slot = sub.simSlotIndex.takeIf { it >= 0 },
            subId = sub.subscriptionId,
            carrier = sub.carrierName?.toString()?.takeIf { it.isNotBlank() } ?: sub.displayName?.toString(),
            plmn = try { tm?.networkOperator?.takeIf { it.isNotBlank() } } catch (e: Exception) { null },
            roaming = try { tm?.isNetworkRoaming } catch (e: Exception) { null },
            dataType = try { tm?.dataNetworkType?.let { getNetworkTypeName(it) } } catch (e: Exception) { null },
            voiceType = try { tm?.voiceNetworkType?.let { getNetworkTypeName(it) } } catch (e: Exception) { null }
        )
    }
}

private fun CellularMonitor.buildCellInfoReport(cellInfoList: List<CellInfo>): CellInfoReport {
    val defaultData = SubscriptionManager.getDefaultDataSubscriptionId()
    val defaultVoice = SubscriptionManager.getDefaultVoiceSubscriptionId()
    val sims = activeSims().ifEmpty {
        // No subscription access: one entry for the default modem view
        listOf(SimMeta(null, defaultData.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID },
            try { telephonyManager.networkOperatorName } catch (e: Exception) { null },
            try { telephonyManager.networkOperator } catch (e: Exception) { null }, null, null, null))
    }
    // The list is the per-SIM lists put together; a device that hands every SIM the
    // combined list would otherwise show each cell once per SIM.
    val details = cellInfoList.map { toCellDetail(it) }
        .distinctBy { listOf(it.rat, it.isRegistered, it.cellId, it.pci, it.psc, it.arfcn, it.mcc, it.mnc, it.lac, it.tac) }
    val serving = details.filter { it.isRegistered }
    val neighbours = details.filterNot { it.isRegistered }

    // A registered cell belongs to the SIM whose network PLMN matches; unmatched ones go to the first SIM.
    val servingBySim = HashMap<Int, MutableList<CellDetail>>()
    for (cell in serving) {
        val plmn = if (cell.mcc != null && cell.mnc != null) cell.mcc + cell.mnc else null
        val idx = sims.indexOfFirst { plmn != null && it.plmn == plmn }.let { if (it < 0) 0 else it }
        servingBySim.getOrPut(idx) { ArrayList() } += cell.copy(subscriptionId = sims[idx].subId)
    }
    val result = sims.mapIndexed { i, sim ->
        SimCellInfo(
            slotIndex = sim.slot,
            subscriptionId = sim.subId,
            carrierName = sim.carrier,
            isDefaultData = sim.subId?.let { it == defaultData },
            isDefaultVoice = sim.subId?.let { it == defaultVoice },
            isRoaming = sim.roaming,
            dataNetworkType = sim.dataType,
            voiceNetworkType = sim.voiceType,
            servingCells = servingBySim[i].orEmpty(),
            // The platform does not say which SIM a neighbour belongs to: list them under the first SIM
            neighbourCells = if (i == 0) neighbours else emptyList()
        )
    }
    return CellInfoReport(timestamp = System.currentTimeMillis(), sims = result)
}

private fun CellularMonitor.withHistory(detail: CellDetail): CellDetail {
    val tower = detail.cellId?.let { seenCellTowerMap[it.toString()] } ?: return detail
    return detail.copy(sightings = tower.seenCount, isTrusted = tower.isTrusted, firstSeen = tower.firstSeen, lastSeen = tower.lastSeen)
}

private fun CellularMonitor.withEncryption(detail: CellDetail, generation: Int): CellDetail {
    if (!detail.isRegistered) return detail
    val label = encryptionLabel(generation, detail.cellId) ?: return detail
    return detail.copy(encryption = label, encryptionSource = if (label.startsWith("Modem")) "Modem report" else "Expected for RAT")
}

private fun connectionStatusName(cell: CellInfo): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) when (cell.cellConnectionStatus) {
        CellInfo.CONNECTION_PRIMARY_SERVING -> "Primary serving"
        CellInfo.CONNECTION_SECONDARY_SERVING -> "Secondary serving"
        CellInfo.CONNECTION_NONE -> "None"
        else -> null
    } else null

private fun CellularMonitor.toCellDetail(cell: CellInfo): CellDetail {
    val base = CellDetail(
        rat = "Unknown",
        isRegistered = cell.isRegistered,
        connectionStatus = connectionStatusName(cell),
        timestampNanos = cell.timeStamp,
        dbm = cell.cellSignalStrength.dbm.ok(),
        asu = cell.cellSignalStrength.asuLevel.takeIf { it in 0..98 },
        level = cell.cellSignalStrength.level
    )
    val (detail, netType) = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cell is CellInfoNr -> nrDetail(base, cell) to TelephonyManager.NETWORK_TYPE_NR
        cell is CellInfoLte -> lteDetail(base, cell) to TelephonyManager.NETWORK_TYPE_LTE
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cell is CellInfoTdscdma -> tdDetail(base, cell) to TelephonyManager.NETWORK_TYPE_TD_SCDMA
        cell is CellInfoWcdma -> wcdmaDetail(base, cell) to TelephonyManager.NETWORK_TYPE_UMTS
        cell is CellInfoGsm -> gsmDetail(base, cell) to TelephonyManager.NETWORK_TYPE_GSM
        cell is CellInfoCdma -> cdmaDetail(base, cell) to TelephonyManager.NETWORK_TYPE_CDMA
        else -> base to TelephonyManager.NETWORK_TYPE_UNKNOWN
    }
    val gen = getNetworkGeneration(netType)
    val named = detail.copy(networkType = getNetworkTypeName(netType), generation = generationName(gen).takeIf { gen > 0 })
    return withHistory(withEncryption(named, gen))
}

private fun CellIdentity.operator(): String? =
    (operatorAlphaLong ?: operatorAlphaShort)?.toString()?.takeIf { it.isNotBlank() }

private fun lteDetail(base: CellDetail, cell: CellInfoLte): CellDetail {
    val id = cell.cellIdentity
    val ss = cell.cellSignalStrength
    val p = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    val r = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    return base.copy(
        rat = "LTE",
        operatorName = if (p) id.operator() else null,
        mcc = if (p) id.mccString else id.mcc.ok()?.toString(),
        mnc = if (p) id.mncString else id.mnc.ok()?.toString(),
        additionalPlmns = if (r) id.additionalPlmns.toList().ifEmpty { null } else null,
        tac = id.tac.ok(), cellId = id.ci.ok()?.toLong(), pci = id.pci.ok(),
        arfcn = id.earfcn.ok(), arfcnKind = "EARFCN",
        bands = if (r) id.bands.bands("B") else null,
        bandwidthKhz = if (p) id.bandwidth.ok() else null,
        rsrp = ss.rsrp.ok(), rsrq = ss.rsrq.ok(), sinr = ss.rssnr.ok(), cqi = ss.cqi.ok(),
        rssi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ss.rssi.ok() else null,
        timingAdvance = ss.timingAdvance.ok()
    )
}

@SuppressLint("NewApi")
private fun nrDetail(base: CellDetail, cell: CellInfoNr): CellDetail {
    val id = cell.cellIdentity as? CellIdentityNr
    val ss = cell.cellSignalStrength as? CellSignalStrengthNr
    val r = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    return base.copy(
        rat = "NR",
        operatorName = id?.operator(),
        mcc = id?.mccString, mnc = id?.mncString,
        additionalPlmns = if (r) id?.additionalPlmns?.toList()?.ifEmpty { null } else null,
        tac = id?.tac?.ok(), cellId = id?.nci?.ok(), pci = id?.pci?.ok(),
        arfcn = id?.nrarfcn?.ok(), arfcnKind = "NR-ARFCN",
        bands = if (r) id?.bands?.bands("n") else null,
        rsrp = ss?.ssRsrp?.ok(), rsrq = ss?.ssRsrq?.ok(), sinr = ss?.ssSinr?.ok(),
        ssRsrp = ss?.ssRsrp?.ok(), ssRsrq = ss?.ssRsrq?.ok(), ssSinr = ss?.ssSinr?.ok(),
        csiRsrp = ss?.csiRsrp?.ok(), csiRsrq = ss?.csiRsrq?.ok(), csiSinr = ss?.csiSinr?.ok()
    )
}

private fun wcdmaDetail(base: CellDetail, cell: CellInfoWcdma): CellDetail {
    val id = cell.cellIdentity
    val p = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    return base.copy(
        rat = "WCDMA",
        operatorName = if (p) id.operator() else null,
        mcc = if (p) id.mccString else id.mcc.ok()?.toString(),
        mnc = if (p) id.mncString else id.mnc.ok()?.toString(),
        lac = id.lac.ok(), cellId = id.cid.ok()?.toLong(), psc = id.psc.ok(),
        arfcn = id.uarfcn.ok(), arfcnKind = "UARFCN",
        ecNo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) cell.cellSignalStrength.ecNo.ok() else null
    )
}

@SuppressLint("NewApi")
private fun tdDetail(base: CellDetail, cell: CellInfoTdscdma): CellDetail {
    val id = cell.cellIdentity
    return base.copy(
        rat = "TD-SCDMA",
        operatorName = id.operator(),
        mcc = id.mccString, mnc = id.mncString,
        lac = id.lac.ok(), cellId = id.cid.ok()?.toLong(), psc = id.cpid.ok(),
        arfcn = id.uarfcn.ok(), arfcnKind = "UARFCN",
        rscp = cell.cellSignalStrength.rscp.ok()
    )
}

private fun gsmDetail(base: CellDetail, cell: CellInfoGsm): CellDetail {
    val id = cell.cellIdentity
    val ss = cell.cellSignalStrength
    val p = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    return base.copy(
        rat = "GSM",
        operatorName = if (p) id.operator() else null,
        mcc = if (p) id.mccString else id.mcc.ok()?.toString(),
        mnc = if (p) id.mncString else id.mnc.ok()?.toString(),
        lac = id.lac.ok(), cellId = id.cid.ok()?.toLong(),
        arfcn = id.arfcn.ok(), arfcnKind = "ARFCN", bsic = id.bsic.ok(),
        timingAdvance = ss.timingAdvance.ok(),
        rssi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ss.rssi.ok() else null,
        ber = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ss.bitErrorRate.ok() else null
    )
}

private fun cdmaDetail(base: CellDetail, cell: CellInfoCdma): CellDetail {
    val id = cell.cellIdentity
    val ss = cell.cellSignalStrength
    return base.copy(
        rat = "CDMA",
        operatorName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.operator() else null,
        networkId = id.networkId.ok(), systemId = id.systemId.ok(), basestationId = id.basestationId.ok(),
        cellId = id.basestationId.ok()?.toLong(),
        cdmaDbm = ss.cdmaDbm.ok(), cdmaEcio = ss.cdmaEcio.ok(),
        evdoDbm = ss.evdoDbm.ok(), evdoEcio = ss.evdoEcio.ok(), evdoSnr = ss.evdoSnr.ok()
    )
}
