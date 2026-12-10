package com.flockyou.monitoring

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoNr
import android.telephony.CellSignalStrengthNr
import android.telephony.ServiceState
import android.telephony.SignalStrength as TelephonySignalStrength
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.Companion.MIN_SIGNAL_FOR_TERRESTRIAL_DBM
import com.flockyou.monitoring.SatelliteMonitor.Companion.NTNBands
import com.flockyou.monitoring.SatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.SatelliteMonitor.Companion.UNEXPECTED_SATELLITE_THRESHOLD_MS
import com.flockyou.monitoring.SatelliteMonitor.NtnSignalStrength
import com.flockyou.monitoring.SatelliteMonitor.OrbitType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Connection anomaly checks and cell / timing inspection of SatelliteMonitor.

/**
 * Check for connection anomalies
 */
internal suspend fun SatelliteMonitor.checkForConnectionAnomaly(state: SatelliteConnectionState) {
    // Informational: Always emit switchover alert on any new satellite connection
    _anomalies.emit(SatelliteAnomaly(
        type = SatelliteAnomalyType.SATELLITE_SWITCHOVER,
        severity = AnomalySeverity.INFO,
        description = "Device switched to satellite connection (${state.networkName ?: state.connectionType.name})",
        technicalDetails = mapOf(
            "satelliteNetwork" to (state.networkName ?: "Unknown"),
            "connectionType" to state.connectionType.name,
            "provider" to state.provider.name
        ),
        recommendations = listOf(
            "Your device is now using a satellite connection instead of terrestrial cellular",
            "This is normal in areas with poor cellular coverage",
            "Monitor for additional anomalies that may indicate suspicious activity"
        )
    ))

    // Anomaly 1: Unexpected satellite when terrestrial available
    if (lastTerrestrialSignal != null && 
        lastTerrestrialSignal!! > MIN_SIGNAL_FOR_TERRESTRIAL_DBM &&
        System.currentTimeMillis() - lastTerrestrialTimestamp < UNEXPECTED_SATELLITE_THRESHOLD_MS) {
        
        _anomalies.emit(SatelliteAnomaly(
            type = SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
            severity = AnomalySeverity.MEDIUM,
            description = "Device switched to satellite (${state.networkName}) despite good terrestrial signal (${lastTerrestrialSignal} dBm)",
            technicalDetails = mapOf(
                "lastTerrestrialSignal" to (lastTerrestrialSignal ?: Int.MIN_VALUE),
                "timeSinceSwitch" to (System.currentTimeMillis() - lastTerrestrialTimestamp),
                "satelliteNetwork" to (state.networkName ?: "Unknown"),
                "connectionType" to state.connectionType.name
            ),
            recommendations = listOf(
                "This could indicate a cell site simulator forcing satellite fallback",
                "Monitor for other cellular anomalies",
                "Consider moving to a different location",
                "Check if satellite mode was manually enabled"
            )
        ))
    }
    
    // Anomaly 2: Unknown satellite network. Only for a connection known solely by its
    // name: a platform-confirmed session (explicit NTN flag or modem-reported link) is the
    // handset's own satellite feature even when we cannot name the provider (e.g. a
    // carrier roaming NTN session showing the carrier's name), and a blank name claims
    // nothing.
    val platformConfirmed = lastRegInfoNtn == true || modemReportsSatelliteLink == true
    if (SatelliteClassification.shouldFlagUnknownSatelliteNetwork(
            state.provider, state.networkName, platformConfirmed
        )) {
        _anomalies.emit(SatelliteAnomaly(
            type = SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
            severity = AnomalySeverity.HIGH,
            description = "Connected to unrecognized satellite network: ${state.networkName}",
            technicalDetails = buildMap<String, Any> {
                put("networkName", state.networkName.orEmpty())
                put("radioTechnology", state.radioTechnology)
                put(SatelliteAnomalyKeys.PLATFORM_CONFIRMED, false)
                state.nrarfcn?.let { put(SatelliteAnomalyKeys.NRARFCN, it) }
            },
            recommendations = listOf(
                "Unknown satellite networks could be spoofed",
                "Legitimate satellites should identify as known providers",
                "Consider disabling cellular and using WiFi only",
                "Report this network to security researchers"
            )
        ))
    }
    
    // Anomaly 3: Rapid switching pattern
    checkRapidSwitchingPattern()
}

/**
 * Check for rapid switching anomaly
 */
private suspend fun SatelliteMonitor.checkRapidSwitchingPattern() {
    // Create a snapshot for thread-safe iteration
    val historySnapshot = connectionHistory.toList()
    val recentEvents = historySnapshot
        .filter { System.currentTimeMillis() - it.timestamp < 60000 } // Last minute

    if (recentEvents.size >= 3) {
        // Multiple satellite connections in short time
        _anomalies.emit(SatelliteAnomaly(
            type = SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING,
            severity = AnomalySeverity.MEDIUM,
            description = "Detected ${recentEvents.size} satellite connection changes in the last minute",
            technicalDetails = mapOf(
                "eventCount" to recentEvents.size,
                "events" to recentEvents.map { "${it.connectionType}@${it.timestamp}" }
            ),
            recommendations = listOf(
                "Rapid switching could indicate interference or jamming",
                "May be caused by moving through coverage boundary",
                "Consider staying in one location to observe pattern"
            )
        ))
    }
}

/**
 * Update terrestrial baseline
 */
@SuppressLint("MissingPermission")
internal fun SatelliteMonitor.updateTerrestrialBaseline() {
    coroutineScope.launch {
        try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {

                val signalStrength = telephonyManager.signalStrength
                signalStrength?.let {
                    val dbm = getBestSignalDbm(it)
                    if (dbm != null && dbm > MIN_SIGNAL_FOR_TERRESTRIAL_DBM) {
                        lastTerrestrialSignal = dbm
                        lastTerrestrialTimestamp = System.currentTimeMillis()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating terrestrial baseline", e)
        }
    }
}

/**
 * Get best signal strength in dBm
 */
internal fun SatelliteMonitor.getBestSignalDbm(signalStrength: TelephonySignalStrength): Int? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        signalStrength.cellSignalStrengths
            .mapNotNull { it.dbm.takeIf { dbm -> dbm != Int.MAX_VALUE && dbm != Int.MIN_VALUE } }
            .maxOrNull()
    } else {
        null
    }
}

/**
 * Check current satellite state
 */
@RequiresPermission(Manifest.permission.READ_PHONE_STATE)
internal suspend fun SatelliteMonitor.checkCurrentState() {
    val operatorName = telephonyManager.networkOperatorName ?: ""
    val plmn = telephonyManager.networkOperator ?: ""
    val simOperator = telephonyManager.simOperatorName ?: ""

    // Refresh the shared NTN determination; callbacks may not have fired yet (or at all
    // below API 31). Needs location permission on some releases, so failure is expected.
    try {
        telephonyManager.serviceState?.let { updateRegInfoNtn(it) }
    } catch (e: SecurityException) {
        Log.d(TAG, "ServiceState unavailable for periodic check: ${e.message}")
    }

    val connectionType = detectSatelliteConnectionType(operatorName, simOperator, plmn)

    // Same path as the callbacks: records the connection event, runs the connection
    // anomaly checks on a new connection, and clears the state once we have left satellite.
    applySatelliteDetermination(
        connectionType = connectionType,
        networkName = operatorName,
        simOperatorName = simOperator,
        plmn = plmn,
        radioTechnology = null
    )

    // Report successful check for health monitoring
    errorCallback?.onScanSuccess(com.flockyou.service.DetectorHealthStatus.DETECTOR_SATELLITE)
}

/**
 * Perform periodic NTN parameter analysis while connected.
 *
 * No network RTT probe is made here (see the class comment): the old probe contacted
 * third-party hosts every cycle and did not measure the satellite link.
 */
internal suspend fun SatelliteMonitor.performTimingAnalysis() {
    // Extract NRARFCN from current cell info
    val nrarfcn = extractNrArfcn() ?: return
    lastNrarfcn = nrarfcn

    var connected = false
    _satelliteState.update { cur ->
        connected = cur.isConnected
        if (cur.isConnected) cur.copy(nrarfcn = nrarfcn) else cur
    }

    // Validate NRARFCN against NTN bands. Report once per ARFCN per connection rather
    // than on every tick.
    if (connected && !NTNBands.isValidNtnArfcn(nrarfcn) && lastReportedInvalidNrarfcn != nrarfcn) {
        lastReportedInvalidNrarfcn = nrarfcn
        emitNrarfcnAnomaly(nrarfcn)
    }
}

/**
 * Extract NR ARFCN from CellInfoNr when on 5G NR
 */
@SuppressLint("MissingPermission")
private fun SatelliteMonitor.extractNrArfcn(): Int? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null

    return try {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED) {
            return null
        }

        @Suppress("DEPRECATION")
        val cellInfoList = telephonyManager.allCellInfo ?: return null

        cellInfoList
            .filterIsInstance<CellInfoNr>()
            .firstOrNull { it.isRegistered }
            ?.let { cellInfoNr ->
                val cellIdentity = cellInfoNr.cellIdentity as? CellIdentityNr
                cellIdentity?.nrarfcn?.takeIf { it != Int.MAX_VALUE && it > 0 }
            }
    } catch (e: Exception) {
        Log.e(TAG, "Error extracting NRARFCN", e)
        null
    }
}

/**
 * Extract comprehensive satellite cell info from CellInfoNr
 */
@SuppressLint("MissingPermission")
internal fun SatelliteMonitor.extractSatelliteCellInfo(): SatelliteCellInfo? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null

    return try {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED) {
            return null
        }

        @Suppress("DEPRECATION")
        val cellInfoList = telephonyManager.allCellInfo ?: return null

        val nrCell = cellInfoList
            .filterIsInstance<CellInfoNr>()
            .firstOrNull { it.isRegistered }
            ?: return null

        val identity = nrCell.cellIdentity as? CellIdentityNr ?: return null
        val signal = nrCell.cellSignalStrength as? CellSignalStrengthNr

        val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            identity.mccString
        } else null
        val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            identity.mncString
        } else null
        val nrarfcn = identity.nrarfcn.takeIf { it != Int.MAX_VALUE && it > 0 }
        val pci = identity.pci.takeIf { it != Int.MAX_VALUE && it >= 0 }
        val tac = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            identity.tac.takeIf { it != Int.MAX_VALUE && it >= 0 }
        } else null
        val nci = identity.nci.takeIf { it != Long.MAX_VALUE && it >= 0 }

        val ssRsrp = signal?.ssRsrp?.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }
        val ssRsrq = signal?.ssRsrq?.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }
        val ssSinr = signal?.ssSinr?.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }
        val csiRsrp = signal?.csiRsrp?.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }
        val csiRsrq = signal?.csiRsrq?.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }
        val csiSinr = signal?.csiSinr?.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }
        val level = signal?.level ?: 0
        val dbm = signal?.dbm?.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }

        val isNtnBand = nrarfcn != null && NTNBands.isValidNtnArfcn(nrarfcn)
        val bandName = nrarfcn?.let { NTNBands.getNtnBandFromArfcn(it) }

        Log.d(TAG, "Satellite CellInfo: MCC=$mcc MNC=$mnc NCI=$nci TAC=$tac PCI=$pci NRARFCN=$nrarfcn ssRSRP=$ssRsrp NTN=$isNtnBand")

        SatelliteCellInfo(
            mcc = mcc,
            mnc = mnc,
            plmn = if (mcc != null && mnc != null) "$mcc$mnc" else null,
            nci = nci,
            tac = tac,
            pci = pci,
            nrarfcn = nrarfcn,
            rsrp = ssRsrp,
            rsrq = ssRsrq,
            sinr = ssSinr,
            csiRsrp = csiRsrp,
            csiRsrq = csiRsrq,
            csiSinr = csiSinr,
            ssRsrp = ssRsrp,
            ssRsrq = ssRsrq,
            ssSinr = ssSinr,
            signalStrength = NtnSignalStrength(level = level, dbm = dbm),
            isNtnBand = isNtnBand,
            bandName = bandName
        )
    } catch (e: Exception) {
        Log.e(TAG, "Error extracting satellite cell info", e)
        null
    }
}

/**
 * Estimate orbit type from measured RTT
 */
private fun SatelliteMonitor.estimateOrbitFromRtt(rttMs: Long): OrbitType {
    return when {
        rttMs < 15 -> OrbitType.SPOOFED   // Too fast for any satellite
        rttMs < 100 -> OrbitType.LEO      // Starlink, OneWeb (20-80ms typical)
        rttMs < 200 -> OrbitType.MEO      // O3b and similar
        rttMs < 700 -> OrbitType.GEO      // Traditional GEO satellites
        else -> OrbitType.UNKNOWN
    }
}

/**
 * Get expected orbit type for a satellite provider
 */
internal fun SatelliteMonitor.getExpectedOrbit(provider: SatelliteProvider): OrbitType {
    return when (provider) {
        SatelliteProvider.STARLINK -> OrbitType.LEO
        SatelliteProvider.SKYLO -> OrbitType.LEO
        SatelliteProvider.GLOBALSTAR -> OrbitType.LEO
        SatelliteProvider.AST_SPACEMOBILE -> OrbitType.LEO
        SatelliteProvider.LYNK -> OrbitType.LEO
        SatelliteProvider.IRIDIUM -> OrbitType.LEO
        SatelliteProvider.INMARSAT -> OrbitType.GEO
        SatelliteProvider.UNKNOWN -> OrbitType.UNKNOWN
    }
}

/**
 * Check for RTT/orbit mismatch anomaly
 */
// Not called at present: there is no on-device RTT source (see class comment). Kept so a
// future radio-level measurement can be validated against the claimed provider's orbit.
@Suppress("unused")
private suspend fun SatelliteMonitor.checkRttOrbitMismatch(measuredRtt: Long, claimedProvider: SatelliteProvider) {
    val estimatedOrbit = estimateOrbitFromRtt(measuredRtt)
    val expectedOrbit = getExpectedOrbit(claimedProvider)

    // Check for potential spoofing or mismatch
    val isAnomaly = when {
        // RTT too fast for any satellite - likely spoofing
        estimatedOrbit == OrbitType.SPOOFED -> true
        // LEO provider but GEO-like timing
        expectedOrbit == OrbitType.LEO && estimatedOrbit == OrbitType.GEO -> true
        // GEO provider but LEO-like timing (unusual but less suspicious)
        expectedOrbit == OrbitType.GEO && estimatedOrbit == OrbitType.LEO -> false
        else -> false
    }

    if (isAnomaly) {
        val severity = if (estimatedOrbit == OrbitType.SPOOFED) {
            AnomalySeverity.HIGH
        } else {
            AnomalySeverity.MEDIUM
        }

        _anomalies.emit(SatelliteAnomaly(
            type = SatelliteAnomalyType.RTT_ORBIT_MISMATCH,
            severity = severity,
            description = "Network timing (${measuredRtt}ms) inconsistent with claimed ${claimedProvider.name} orbit",
            technicalDetails = mapOf(
                SatelliteAnomalyKeys.MEASURED_RTT_MS to measuredRtt,
                SatelliteAnomalyKeys.ESTIMATED_ORBIT_TYPE to estimatedOrbit.name,
                "estimated_orbit" to estimatedOrbit.displayName,
                "expected_orbit" to expectedOrbit.displayName,
                "provider" to claimedProvider.name
            ),
            recommendations = listOf(
                "RTT of ${measuredRtt}ms suggests ${estimatedOrbit.displayName}",
                if (estimatedOrbit == OrbitType.SPOOFED) {
                    "Timing too fast for satellite - possible ground-based spoofing"
                } else {
                    "Verify you are actually connected to satellite"
                },
                "Consider disabling cellular temporarily",
                "Check satellite connection status in device settings"
            )
        ))
    }
}

/**
 * Emit NRARFCN band mismatch anomaly
 */
private suspend fun SatelliteMonitor.emitNrarfcnAnomaly(nrarfcn: Int) {
    _anomalies.emit(SatelliteAnomaly(
        type = SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID,
        severity = AnomalySeverity.MEDIUM,
        description = "Connected satellite network using non-NTN frequency band (ARFCN: $nrarfcn)",
        technicalDetails = mapOf(
            SatelliteAnomalyKeys.NRARFCN to nrarfcn,
            "expected_l_band_range" to "${NTNBands.NRARFCN_NTN_L_BAND_LOW}-${NTNBands.NRARFCN_NTN_L_BAND_HIGH}",
            "expected_s_band_range" to "${NTNBands.NRARFCN_NTN_S_BAND_LOW}-${NTNBands.NRARFCN_NTN_S_BAND_HIGH}",
            "expected_n254_range" to "${NTNBands.NRARFCN_NTN_N254_LOW}-${NTNBands.NRARFCN_NTN_N254_HIGH}"
        ),
        recommendations = listOf(
            "Legitimate NR-NTN uses L-band (n253/n255) or S-band (n254/n256)",
            "This could indicate a misconfigured or spoofed connection",
            "Monitor other network indicators for anomalies"
        )
    ))
}
