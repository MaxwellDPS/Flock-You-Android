package com.flockyou.service.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellInfoCdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellIdentityNr
import android.telephony.NetworkScan
import android.telephony.NetworkScanRequest
import android.telephony.RadioAccessSpecifier
import android.telephony.TelephonyManager
import android.telephony.TelephonyScanManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellularAnomaly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** One cell from a network scan, reduced to what the analysis needs. */
data class ScannedCell(
    /** "2G", "3G", "4G" or "5G". */
    val generation: String,
    /** MCC+MNC digits, e.g. "310260"; null when the modem did not decode it. */
    val plmn: String?,
    /**
     * CellSignalStrength.getDbm(): RSSI for GSM, RSCP for WCDMA, RSRP for LTE, SS-RSRP for NR.
     * These are different quantities; compare across technologies only via
     * [NetworkScanAnalysis.rssiEquivalentDbm].
     */
    val dbm: Int?,
    val registered: Boolean,
    val cellId: Long? = null,
    val channel: Int? = null,
    /** Wideband RSSI where the platform reports it (LTE, API 29+); null otherwise. */
    val rssiDbm: Int? = null
)

/**
 * Pure interpretation of a network scan. A scan is only ever run after a high-severity
 * anomaly, so everything here is corroboration for that anomaly, never a detection on its own.
 */
object NetworkScanAnalysis {

    data class Finding(
        /** Null when the scan adds nothing. */
        val severity: ThreatLevel?,
        val factors: List<String>,
        val summary: String
    )

    /** PLMNs reserved for test equipment (ITU-T E.212: MCC 001 test, 999 internal/private use). */
    fun isTestPlmn(plmn: String?): Boolean {
        if (plmn == null || plmn.length < 5) return false
        val mcc = plmn.substring(0, 3)
        return mcc == "001" || mcc == "999" || mcc == "000"
    }

    const val STRONG_SIGNAL_DBM = -70
    const val DOMINANCE_MARGIN_DB = 10

    /**
     * RSRP is the power of one resource element; RSSI is the total over the carrier.
     * RSSI ~= RSRP + 10*log10(12 * N_RB) at full load: about 25 dB for 5 MHz (25 RB), 28 dB
     * for 10 MHz, 31 dB for 20 MHz. 24 dB (the low end) is used so that a 2G cell has to be
     * genuinely louder to count, without hiding a real one behind a wide-carrier estimate.
     */
    const val RSRP_TO_RSSI_OFFSET_DB = 24

    /**
     * A power figure comparable with GSM RSSI: the reported RSSI for LTE when available,
     * otherwise RSRP plus [RSRP_TO_RSSI_OFFSET_DB] for LTE/NR; GSM getDbm() already is RSSI.
     */
    fun rssiEquivalentDbm(cell: ScannedCell): Int? = when (cell.generation) {
        "4G", "5G" -> cell.rssiDbm ?: cell.dbm?.plus(RSRP_TO_RSSI_OFFSET_DB)
        else -> cell.dbm
    }

    fun analyse(
        cells: List<ScannedCell>,
        servingPlmn: String?,
        servingGeneration: String?,
        servingDbm: Int?
    ): Finding {
        if (cells.isEmpty()) {
            return Finding(null, emptyList(), "Network scan returned no cells.")
        }
        val factors = mutableListOf<String>()
        var strong = false

        // 1. Test / reserved network identifiers on the air.
        val testPlmns = cells.mapNotNull { it.plmn }.filter { isTestPlmn(it) }.distinct()
        if (testPlmns.isNotEmpty()) {
            strong = true
            factors += "Test network identifier on air: ${testPlmns.joinToString(", ")}"
        }

        // 2. A strong serving cell with no same-network neighbours at all. Real networks are
        //    planned with overlap; a lone transmitter that is also very strong is unusual.
        if (servingPlmn != null && servingGeneration != null) {
            val sameNetworkSameGen = cells.count { it.plmn == servingPlmn && it.generation == servingGeneration }
            val sameNetworkAny = cells.count { it.plmn == servingPlmn }
            if (sameNetworkSameGen <= 1 && sameNetworkAny <= 1 &&
                servingDbm != null && servingDbm >= STRONG_SIGNAL_DBM
            ) {
                factors += "Serving cell is strong ($servingDbm dBm) but has no neighbours from the same network"
            }

            // 3. The network the phone is on does not appear in the scan at all while others do.
            val decoded = cells.filter { it.plmn != null }
            if (decoded.size >= 2 && decoded.none { it.plmn == servingPlmn }) {
                factors += "Serving network $servingPlmn not found among ${decoded.size} scanned cells"
            }
        }

        // 4. A 2G cell louder than every LTE/5G cell: what a downgrade attack needs.
        //    GSM reports RSSI and LTE/NR report RSRP, which reads 20-30 dB lower for the same
        //    coverage, so both sides are compared as RSSI.
        val best2g = cells.filter { it.generation == "2G" }.mapNotNull { rssiEquivalentDbm(it) }.maxOrNull()
        val bestModern = cells.filter { it.generation == "4G" || it.generation == "5G" }
            .mapNotNull { rssiEquivalentDbm(it) }.maxOrNull()
        if (best2g != null && bestModern != null && best2g >= bestModern + DOMINANCE_MARGIN_DB) {
            factors += "Strongest 2G cell ($best2g dBm RSSI) is ${best2g - bestModern} dB louder than the " +
                "best 4G/5G cell ($bestModern dBm RSSI-equivalent)"
        }

        val severity = when {
            strong -> ThreatLevel.HIGH
            factors.size >= 2 -> ThreatLevel.MEDIUM
            factors.size == 1 -> ThreatLevel.LOW
            else -> null
        }
        val byGen = cells.groupingBy { it.generation }.eachCount().toSortedMap()
            .entries.joinToString(", ") { "${it.value}x${it.key}" }
        val summary = if (factors.isEmpty()) {
            "Network scan found ${cells.size} cells ($byGen); nothing that supports the anomaly."
        } else {
            "Network scan found ${cells.size} cells ($byGen). ${factors.joinToString("; ")}."
        }
        return Finding(severity, factors, summary)
    }

    /** Compact neighbour listing for the timeline / technical details. */
    fun describe(cells: List<ScannedCell>, limit: Int = 12): String =
        cells.sortedByDescending { it.dbm ?: Int.MIN_VALUE }.take(limit).joinToString("\n") { c ->
            "${c.generation} ${c.plmn ?: "?"} cell=${c.cellId ?: "?"} ch=${c.channel ?: "?"} " +
                "${c.dbm?.let { "$it dBm" } ?: "? dBm"}${if (c.registered) " (serving)" else ""}"
        } + if (cells.size > limit) "\n… ${cells.size - limit} more" else ""
}

/**
 * Runs a one-shot `TelephonyManager.requestNetworkScan` after a high-severity anomaly and
 * records what else is on the air.
 *
 * API: `requestNetworkScan(NetworkScanRequest, Executor, NetworkScanCallback)`, public since
 * API 28 (confirmed in the android-34 stubs). Needs MODIFY_PHONE_STATE (or carrier
 * privileges) plus ACCESS_FINE_LOCATION, so in practice privileged builds only.
 *
 * A scan makes the modem leave the serving cell briefly and can stall data for a few seconds,
 * so it is rate limited hard and never runs speculatively.
 */
internal class OemNetworkScanner(
    private val context: Context,
    private val telephony: () -> TelephonyManager,
    private val host: OemTelephonyHost,
    private val executor: Executor,
    private val emit: (CellularAnomaly) -> Unit
) {
    private val limiter = KeyedRateLimiter(MIN_SCAN_INTERVAL_MS)
    private val scanning = AtomicBoolean(false)
    @Volatile private var activeScan: NetworkScan? = null
    @Volatile private var timeoutJob: Job? = null

    fun isAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            hasPermission(Manifest.permission.MODIFY_PHONE_STATE) &&
            hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)

    /** @return true if a scan was started. */
    @SuppressLint("MissingPermission", "NewApi") // API level and permissions checked in isAvailable()
    fun maybeScan(scope: CoroutineScope, trigger: CellularAnomaly): Boolean {
        if (trigger.severity.severity < ThreatLevel.HIGH.severity) return false
        if (trigger.type == AnomalyType.NETWORK_SCAN_FINDING) return false
        if (!isAvailable()) return false
        if (!scanning.compareAndSet(false, true)) return false
        if (!limiter.tryAcquire("scan")) {
            scanning.set(false)
            return false
        }

        val results = java.util.concurrent.CopyOnWriteArrayList<CellInfo>()
        val finished = AtomicBoolean(false)

        fun finish(reason: String) {
            if (!finished.compareAndSet(false, true)) return
            timeoutJob?.cancel()
            activeScan = null
            scanning.set(false)
            try {
                report(trigger, results.toList(), reason)
            } catch (t: Throwable) {
                Log.w(TAG, "Network scan analysis failed", t)
            }
        }

        val callback = object : TelephonyScanManager.NetworkScanCallback() {
            override fun onResults(cells: MutableList<CellInfo>?) {
                cells?.let { results.addAll(it) }
            }
            override fun onComplete() = finish("complete")
            override fun onError(error: Int) = finish("error $error")
        }

        return try {
            val scan = telephony().requestNetworkScan(buildRequest(), executor, callback)
            if (scan == null) {
                scanning.set(false)
                false
            } else {
                activeScan = scan
                timeoutJob = scope.launch {
                    delay(SCAN_TIMEOUT_MS) // cancellation propagates: finish() cancels this job
                    try {
                        scan.stopScan()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.d(TAG, "stopScan: ${t.message}")
                    }
                    finish("timeout")
                }
                host.addTimelineNote(
                    "🔎 Network scan started",
                    "Scanning nearby cells after: ${trigger.type.displayName}"
                )
                true
            }
        } catch (e: SecurityException) {
            Log.d(TAG, "Network scan not permitted: ${e.message}")
            scanning.set(false)
            false
        } catch (t: Throwable) {
            Log.w(TAG, "Network scan failed to start", t)
            scanning.set(false)
            false
        }
    }

    @SuppressLint("NewApi") // activeScan is only set by a scan started after isAvailable()
    fun stop() {
        timeoutJob?.cancel()
        timeoutJob = null
        try {
            activeScan?.stopScan()
        } catch (t: Throwable) {
            Log.d(TAG, "stopScan: ${t.message}")
        }
        activeScan = null
        scanning.set(false)
    }

    @SuppressLint("NewApi") // only reached after isAvailable()
    private fun buildRequest(): NetworkScanRequest {
        // AccessNetworkConstants.AccessNetworkType: GERAN=1, UTRAN=2, EUTRAN=3, NGRAN=6
        val rans = mutableListOf(1, 2, 3)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) rans += 6
        val specifiers = rans.map { RadioAccessSpecifier(it, null, null) }.toTypedArray()
        return NetworkScanRequest(
            NetworkScanRequest.SCAN_TYPE_ONE_SHOT,
            specifiers,
            /* searchPeriodicity (unused for one-shot, must be 5..300) */ 5,
            /* maxSearchTime seconds (60..3600) */ 60,
            /* incrementalResults */ true,
            /* incrementalResultsPeriodicity (1..10) */ 5,
            /* mccMncs: all networks */ null
        )
    }

    private fun report(trigger: CellularAnomaly, raw: List<CellInfo>, endReason: String) {
        // The modem reports the same cell in several incremental batches.
        val cells = raw.mapNotNull { toScannedCell(it) }
            .distinctBy { Triple(it.generation, it.plmn, it.cellId ?: it.channel) }
        val serving = host.servingCell()
        val finding = NetworkScanAnalysis.analyse(
            cells = cells,
            servingPlmn = serving?.plmn,
            servingGeneration = serving?.networkTypeName?.let { generationOf(it) },
            servingDbm = serving?.signalDbm
        )
        val listing = NetworkScanAnalysis.describe(cells)
        host.addTimelineNote("🔎 Network scan finished ($endReason)", finding.summary +
            if (listing.isNotEmpty()) "\n$listing" else "")

        val severity = finding.severity ?: return
        emit(
            host.buildOemAnomaly(
                type = AnomalyType.NETWORK_SCAN_FINDING,
                severity = severity,
                description = finding.summary,
                technicalDetails = "Triggered by: ${trigger.type.displayName}\n$listing",
                factors = finding.factors + "Follows ${trigger.type.displayName}"
            )
        )
    }

    private fun generationOf(networkTypeName: String): String? = when {
        networkTypeName.contains("5G") -> "5G"
        networkTypeName.contains("4G") || networkTypeName.contains("LTE") -> "4G"
        networkTypeName.contains("3G") -> "3G"
        networkTypeName.contains("2G") -> "2G"
        else -> null
    }

    @SuppressLint("NewApi") // only reached after isAvailable() (API 28+); NR branch checks API 29
    private fun toScannedCell(info: CellInfo): ScannedCell? = try {
        when {
            info is CellInfoGsm -> ScannedCell("2G", plmn(info.cellIdentity.mccString, info.cellIdentity.mncString),
                dbm(info.cellSignalStrength.dbm), info.isRegistered,
                valid(info.cellIdentity.cid)?.toLong(), valid(info.cellIdentity.arfcn))
            info is CellInfoCdma -> ScannedCell("2G", null, dbm(info.cellSignalStrength.dbm), info.isRegistered,
                valid(info.cellIdentity.basestationId)?.toLong(), null)
            info is CellInfoWcdma -> ScannedCell("3G", plmn(info.cellIdentity.mccString, info.cellIdentity.mncString),
                dbm(info.cellSignalStrength.dbm), info.isRegistered,
                valid(info.cellIdentity.cid)?.toLong(), valid(info.cellIdentity.uarfcn))
            info is CellInfoLte -> ScannedCell("4G", plmn(info.cellIdentity.mccString, info.cellIdentity.mncString),
                dbm(info.cellSignalStrength.dbm), info.isRegistered,
                valid(info.cellIdentity.ci)?.toLong(), valid(info.cellIdentity.earfcn),
                rssiDbm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dbm(info.cellSignalStrength.rssi)
                } else null)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info is CellInfoNr -> {
                val id = info.cellIdentity as CellIdentityNr
                ScannedCell("5G", plmn(id.mccString, id.mncString), dbm(info.cellSignalStrength.dbm),
                    info.isRegistered, id.nci.takeIf { it != Long.MAX_VALUE }, valid(id.nrarfcn))
            }
            else -> null
        }
    } catch (t: Throwable) {
        null
    }

    private fun plmn(mcc: String?, mnc: String?): String? =
        if (mcc.isNullOrEmpty() || mnc.isNullOrEmpty()) null else mcc + mnc

    @SuppressLint("InlinedApi") // compile-time constant, only compared
    private fun valid(value: Int): Int? = value.takeIf { it != CellInfo.UNAVAILABLE && it >= 0 }

    @SuppressLint("InlinedApi") // compile-time constant, only compared
    private fun dbm(value: Int): Int? = value.takeIf { it != CellInfo.UNAVAILABLE && it in -160..0 }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "OemNetworkScanner"
        const val MIN_SCAN_INTERVAL_MS = 10 * 60_000L
        const val SCAN_TIMEOUT_MS = 90_000L
    }
}
