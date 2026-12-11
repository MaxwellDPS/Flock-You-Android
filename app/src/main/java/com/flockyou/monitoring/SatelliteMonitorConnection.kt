package com.flockyou.monitoring

import android.annotation.SuppressLint
import android.os.Build
import android.telephony.NetworkRegistrationInfo
import android.telephony.ServiceState
import android.telephony.SignalStrength as TelephonySignalStrength
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import com.flockyou.monitoring.SatelliteMonitor.Companion.MIN_SIGNAL_FOR_TERRESTRIAL_DBM
import com.flockyou.monitoring.SatelliteMonitor.Companion.NTRadioTechnology
import com.flockyou.monitoring.SatelliteMonitor.Companion.SKYLO_NETWORK_NAMES
import com.flockyou.monitoring.SatelliteMonitor.Companion.STARLINK_NETWORK_NAMES
import com.flockyou.monitoring.SatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.SatelliteMonitor.Companion.UNEXPECTED_SATELLITE_THRESHOLD_MS
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCapabilities
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Telephony event handling and satellite connection determination of SatelliteMonitor.

/**
 * Handle display info changes - primary satellite detection
 */
@RequiresApi(Build.VERSION_CODES.R)
internal fun SatelliteMonitor.handleDisplayInfoChange(displayInfo: TelephonyDisplayInfo) {
    coroutineScope.launch {
        val networkType = displayInfo.networkType

        // Check for satellite indicators
        val operatorName = telephonyManager.networkOperatorName ?: ""
        val simOperator = telephonyManager.simOperatorName ?: ""
        
        val plmn = try { telephonyManager.networkOperator ?: "" } catch (_: Exception) { "" }
        val connectionType = detectSatelliteConnectionType(operatorName, simOperator, plmn)

        applySatelliteDetermination(
            connectionType = connectionType,
            networkName = operatorName,
            simOperatorName = simOperator,
            plmn = plmn,
            radioTechnology = mapNetworkTypeToNTN(networkType)
        )
    }
}

/**
 * Handle service state changes
 */
@SuppressLint("MissingPermission")
internal fun SatelliteMonitor.handleServiceStateChange(serviceState: ServiceState) {
    coroutineScope.launch {
        val operatorName = serviceState.operatorAlphaLong ?: ""
        val operatorNumeric = serviceState.operatorNumeric ?: ""

        // Refresh the shared NTN determination from the registration info
        updateRegInfoNtn(serviceState)

        val simOperator = try { telephonyManager.simOperatorName ?: "" } catch (_: Exception) { "" }

        // Same determination as the DisplayInfo and periodic paths
        val connectionType = detectSatelliteConnectionType(operatorName, simOperator, operatorNumeric)

        if (connectionType != SatelliteConnectionType.NONE) {
            Log.i(TAG, "Satellite detected via ServiceState: $operatorName (PLMN=$operatorNumeric, regInfoNtn=$lastRegInfoNtn)")
        }

        applySatelliteDetermination(
            connectionType = connectionType,
            networkName = operatorName,
            simOperatorName = simOperator,
            plmn = operatorNumeric,
            radioTechnology = null
        )
    }
}

/**
 * Handle signal strength changes
 */
internal fun SatelliteMonitor.handleSignalStrengthChange(signalStrength: TelephonySignalStrength) {
    coroutineScope.launch {
        val level = signalStrength.level
        
        // If connected to satellite, update signal
        var connected = false
        _satelliteState.update { cur ->
            connected = cur.isConnected
            if (cur.isConnected) {
                cur.copy(signalStrength = level, lastUpdate = System.currentTimeMillis())
            } else {
                cur
            }
        }
        if (!connected) {
            // Track terrestrial signal for anomaly detection
            val currentDbm = getBestSignalDbm(signalStrength)
            if (currentDbm != null && currentDbm > MIN_SIGNAL_FOR_TERRESTRIAL_DBM) {
                lastTerrestrialSignal = currentDbm
                lastTerrestrialTimestamp = System.currentTimeMillis()
            }
        }
    }
}

/**
 * Detect satellite connection type from network name and/or PLMN.
 *
 * This is the single determination used by every detection path (DisplayInfo,
 * ServiceState and the periodic check), so they cannot disagree and flap.
 *
 * - Names are matched as whole tokens (see [SatelliteNameMatcher]); substring matching
 *   flagged terrestrial operators such as "INDOSAT".
 * - Known provider names (Starlink / Skylo) always count.
 * - Generic indicators (SAT / NTN / D2D) count unless the platform explicitly reports the
 *   registration as terrestrial (isNonTerrestrialNetwork() == false on API 35+).
 * - An explicit NTN registration counts even when the operator name is an ordinary one.
 * - NR-ARFCN is never used here: every NTN band overlaps a terrestrial band.
 */
internal fun SatelliteMonitor.detectSatelliteConnectionType(
    operatorName: String,
    simOperator: String,
    plmn: String? = null
): SatelliteConnectionType {
    val names = listOf(operatorName, simOperator)

    // Out of service: no serving network to classify (see hasServingNetworkEvidence)
    val effectivePlmnForEvidence = plmn ?: try { telephonyManager.networkOperator ?: "" } catch (_: Exception) { "" }
    if (!SatelliteClassification.hasServingNetworkEvidence(operatorName, effectivePlmnForEvidence, lastRegInfoNtn)) {
        return SatelliteConnectionType.NONE
    }

    // T-Mobile Starlink - check by name
    if (SatelliteNameMatcher.matchesAny(names, STARLINK_NETWORK_NAMES)) {
        return SatelliteConnectionType.T_MOBILE_STARLINK
    }

    // Skylo NTN (Pixel)
    if (SatelliteNameMatcher.matchesAny(names, SKYLO_NETWORK_NAMES)) {
        return SatelliteConnectionType.SKYLO_NTN
    }

    val ntnFlag = lastRegInfoNtn
    val genericIndicator = SatelliteNameMatcher.hasGenericIndicator(names)

    if (ntnFlag == true || (genericIndicator && ntnFlag != false)) {
        val effectivePlmn = plmn ?: try {
            telephonyManager.networkOperator ?: ""
        } catch (_: Exception) { "" }

        return when (effectivePlmn) {
            // T-Mobile satellite uses the same PLMNs as its terrestrial network
            "310260", "311490", "310120" -> SatelliteConnectionType.T_MOBILE_STARLINK
            else -> SatelliteConnectionType.GENERIC_NTN // incl. 310410 AT&T/AST SpaceMobile
        }
    }

    return SatelliteConnectionType.NONE
}

/**
 * Detect satellite provider. Derived from the detected connection type first, so the
 * provider cannot disagree with it (e.g. "Satellite SOS" is Skylo), then from names.
 */
internal fun SatelliteMonitor.detectProvider(
    connectionType: SatelliteConnectionType,
    networkName: String,
    simOperatorName: String = "",
    plmn: String? = null
): SatelliteProvider {
    when (connectionType) {
        SatelliteConnectionType.T_MOBILE_STARLINK -> return SatelliteProvider.STARLINK
        SatelliteConnectionType.SKYLO_NTN -> return SatelliteProvider.SKYLO
        else -> {}
    }
    val byName = SatelliteNameMatcher.detectProvider(listOf(networkName, simOperatorName))
    if (byName != SatelliteProvider.UNKNOWN) return byName
    return if (plmn == "310410") SatelliteProvider.AST_SPACEMOBILE else SatelliteProvider.UNKNOWN
}

/**
 * Refresh [lastRegInfoNtn] from a ServiceState.
 */
internal fun SatelliteMonitor.updateRegInfoNtn(serviceState: ServiceState) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    var anyNtn = false
    var anyExplicitTerrestrial = false
    serviceState.networkRegistrationInfoList.forEach { regInfo ->
        when (checkNetworkRegistrationForSatellite(regInfo)) {
            true -> anyNtn = true
            false -> anyExplicitTerrestrial = true
            null -> {}
        }
    }
    lastRegInfoNtn = when {
        anyNtn -> true
        anyExplicitTerrestrial -> false
        else -> null
    }
}

/**
 * Apply a satellite determination to the shared state. Every detection path ends here.
 *
 * Connection events and connection anomalies are raised only on a real
 * disconnected -> connected transition, and the state is cleared as soon as the
 * determination says we are no longer on satellite.
 */
internal suspend fun SatelliteMonitor.applySatelliteDetermination(
    connectionType: SatelliteConnectionType,
    networkName: String,
    simOperatorName: String,
    plmn: String,
    radioTechnology: Int?,
    force: Boolean = false
) {
    if (connectionType == SatelliteConnectionType.NONE && modemReportsSatelliteLink == true) {
        // SatelliteManager modem state is authoritative when it reports a live link: the
        // name/registration heuristics saying "not satellite" must not clear the state
        // (and make it flap) while the platform says the modem is on a satellite.
        applySatelliteDetermination(
            modemSessionConnectionType(), networkName, simOperatorName, plmn, radioTechnology
        )
        return
    }
    if (connectionType == SatelliteConnectionType.NONE) {
        // No service / no operator info and no explicit terrestrial flag: nothing to conclude
        // (unless the platform modem state just told us the satellite link is gone)
        if (!force && networkName.isBlank() && plmn.isBlank() && lastRegInfoNtn != false) return

        var disconnected = false
        _satelliteState.update { cur ->
            disconnected = cur.isConnected
            if (cur.isConnected) {
                SatelliteConnectionState(
                    isConnected = false,
                    satelliteManagerSupported = cur.satelliteManagerSupported
                )
            } else {
                cur
            }
        }
        if (disconnected) {
            lastReportedInvalidNrarfcn = null
            updateTerrestrialBaseline()
        }
        return
    }

    val cellInfo = extractSatelliteCellInfo()
    val provider = detectProvider(connectionType, networkName, simOperatorName, plmn)
    var newlyConnected: SatelliteConnectionState? = null

    _satelliteState.update { cur ->
        val next = if (cur.isConnected) {
            cur.copy(
                connectionType = connectionType,
                networkName = networkName.ifEmpty { cur.networkName },
                operatorName = plmn.ifEmpty { cur.operatorName },
                radioTechnology = radioTechnology ?: cur.radioTechnology,
                provider = provider,
                capabilities = getCapabilitiesForProvider(connectionType),
                nrarfcn = cellInfo?.nrarfcn ?: cur.nrarfcn,
                ntnSignalStrength = cellInfo?.signalStrength ?: cur.ntnSignalStrength,
                cellInfo = cellInfo ?: cur.cellInfo,
                lastUpdate = System.currentTimeMillis()
            )
        } else {
            SatelliteConnectionState(
                isConnected = true,
                connectionType = connectionType,
                networkName = networkName,
                operatorName = plmn.ifEmpty { simOperatorName },
                radioTechnology = radioTechnology ?: NTRadioTechnology.UNKNOWN,
                provider = provider,
                capabilities = getCapabilitiesForProvider(connectionType),
                nrarfcn = cellInfo?.nrarfcn,
                ntnSignalStrength = cellInfo?.signalStrength,
                cellInfo = cellInfo,
                satelliteManagerSupported = cur.satelliteManagerSupported
            )
        }
        newlyConnected = if (cur.isConnected) null else next
        next
    }

    newlyConnected?.let { state ->
        lastReportedInvalidNrarfcn = null
        recordConnectionEvent(state, false)
        checkForConnectionAnomaly(state)
    }
}

/**
 * Map network type to NTN radio technology
 */
private fun SatelliteMonitor.mapNetworkTypeToNTN(networkType: Int): Int {
    // This is a heuristic since Android doesn't directly expose NTN type
    return when (networkType) {
        TelephonyManager.NETWORK_TYPE_NR -> NTRadioTechnology.NR_NTN
        TelephonyManager.NETWORK_TYPE_LTE -> NTRadioTechnology.EMTC_NTN
        else -> NTRadioTechnology.NB_IOT_NTN
    }
}

/**
 * Get capabilities based on provider
 */
private fun SatelliteMonitor.getCapabilitiesForProvider(type: SatelliteConnectionType): SatelliteCapabilities {
    return when (type) {
        SatelliteConnectionType.T_MOBILE_STARLINK -> SatelliteCapabilities(
            supportsSMS = true,
            supportsMMS = true,       // Added late 2025
            supportsVoice = false,    // Coming soon
            supportsData = false,     // Limited apps only
            supportsEmergency = true,
            supportsLocationSharing = true,
            maxMessageLength = 160
        )
        SatelliteConnectionType.SKYLO_NTN -> SatelliteCapabilities(
            supportsSMS = true,
            supportsMMS = false,
            supportsVoice = false,
            supportsData = false,
            supportsEmergency = true,
            supportsLocationSharing = true,
            maxMessageLength = 140
        )
        else -> SatelliteCapabilities(
            supportsSMS = true,
            supportsEmergency = true
        )
    }
}

/**
 * NetworkRegistrationInfo.isNonTerrestrialNetwork() (public in API 35; present on some
 * API 34 builds that shipped the satellite stack). Called reflectively because compileSdk
 * is 34. Returns null below API 34, when the accessor is absent, or if the call fails.
 */
private fun SatelliteMonitor.nonTerrestrialFlag(regInfo: NetworkRegistrationInfo): Boolean? {
    if (Build.VERSION.SDK_INT < 34 || nonTerrestrialAccessorMissing) return null
    return try {
        regInfo.javaClass.getMethod("isNonTerrestrialNetwork").invoke(regInfo) as? Boolean
    } catch (e: NoSuchMethodException) {
        nonTerrestrialAccessorMissing = true
        Log.d(TAG, "isNonTerrestrialNetwork() not present on this build")
        null
    } catch (e: Exception) {
        Log.w(TAG, "isNonTerrestrialNetwork() unavailable: ${e.message}")
        null
    }
}

/**
 * Check network registration for satellite indicators.
 *
 * @return true if the registration is NTN, false if the platform explicitly reports it as
 *   terrestrial (accessor available), null if not registered or unknown (no accessor and
 *   no match in the string form).
 */
@RequiresApi(Build.VERSION_CODES.R)
private fun SatelliteMonitor.checkNetworkRegistrationForSatellite(regInfo: NetworkRegistrationInfo): Boolean? {
    val accessNetworkTech = regInfo.accessNetworkTechnology
    val domain = regInfo.domain
    val availableServices = regInfo.availableServices
    @Suppress("DEPRECATION") // the replacement isNetworkRegistered needs a newer API level than minSdk
    val isRegistered = regInfo.isRegistered

    Log.d(TAG, "Network Registration: tech=$accessNetworkTech, domain=$domain, services=$availableServices, registered=$isRegistered")

    if (!isRegistered) return null

    // Android 15+ (API 35) reports NTN directly via isNonTerrestrialNetwork(). Its toString()
    // always contains the field names "isNonTerrestrialNetwork=" and "satelliteTechnology=",
    // so substring-matching the whole string flags every terrestrial network as satellite.
    val explicitFlag = nonTerrestrialFlag(regInfo)
    if (explicitFlag != null) {
        if (explicitFlag) Log.i(TAG, "NTN reported by NetworkRegistrationInfo.isNonTerrestrialNetwork()")
        return explicitFlag
    }

    // No accessor: match values (including "isNonTerrestrialNetwork=true"), never field names
    val regInfoStr = regInfo.toString()
    if (SatelliteClassification.regInfoStringIndicatesNtn(regInfoStr)) {
        // Not the string itself: it contains the cell identity
        Log.i(TAG, "NTN detected in NetworkRegistrationInfo string")
        return true
    }

    // NR-ARFCN is deliberately not consulted. The NTN bands overlap terrestrial bands
    // (n256 downlink 2170-2200 MHz sits inside n66), so "NR on a known NTN PLMN with an
    // ARFCN in an NTN range" also describes an ordinary T-Mobile / AT&T 5G cell.
    return null
}

/**
 * Record connection event for pattern analysis
 */
@Suppress("UNUSED_PARAMETER")
private fun SatelliteMonitor.recordConnectionEvent(state: SatelliteConnectionState, wasConnectedBefore: Boolean) {
    val event = SatelliteConnectionEvent(
        timestamp = System.currentTimeMillis(),
        connectionType = state.connectionType,
        networkName = state.networkName,
        wasExpected = isExpectedConnection(),
        terrestrialSignalAtSwitch = lastTerrestrialSignal
    )
    
    // Thread-safe list handles synchronization internally
    connectionHistory.add(event)
    if (connectionHistory.size > maxHistorySize) {
        connectionHistory.removeAt(0)
    }
}

/**
 * Check if satellite connection was expected
 */
private fun SatelliteMonitor.isExpectedConnection(): Boolean {
    // Connection is unexpected if:
    // 1. We had good terrestrial signal recently
    // 2. We're in a typically covered area
    // 3. No user-initiated satellite action
    
    val timeSinceGoodTerrestrial = System.currentTimeMillis() - lastTerrestrialTimestamp
    val hadRecentGoodSignal = lastTerrestrialSignal?.let { 
        it > MIN_SIGNAL_FOR_TERRESTRIAL_DBM && timeSinceGoodTerrestrial < UNEXPECTED_SATELLITE_THRESHOLD_MS
    } ?: false
    
    return !hadRecentGoodSignal
}
