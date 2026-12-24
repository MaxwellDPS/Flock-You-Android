package com.flockyou.monitoring

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.CellIdentityNr
import android.telephony.CellInfoNr
import android.telephony.CellSignalStrengthNr
import android.telephony.NetworkRegistrationInfo
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.flockyou.monitoring.SatelliteMonitor.Companion.NTNBands
import com.flockyou.monitoring.SatelliteMonitor.Companion.NTRadioTechnology
import com.flockyou.monitoring.SatelliteMonitor.Companion.TAG
import com.flockyou.monitoring.SatelliteMonitor.NtnSignalStrength
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType

// Telephony reads of SatelliteMonitor: one snapshot per active subscription.

/** Key used when the subscription id is not known (no permission, single default SIM). */
internal const val DEFAULT_SUBSCRIPTION = -1

/** Everything one evaluation reads about one subscription. */
internal class SubscriptionSnapshot(
    val subscriptionId: Int,
    /** Null only in tests; the monitor then reads the default TelephonyManager. */
    val telephony: TelephonyManager?,
    val operatorName: String,
    val simOperatorName: String,
    /** Registered PLMN (MCC+MNC), blank when not registered. */
    val plmn: String,
    /** The SIM's home PLMN. */
    val simPlmn: String,
    /** NetworkRegistrationInfo NTN flag: true / false / unknown. */
    val ntnFlag: Boolean?,
    /**
     * The registration text carried a non-terrestrial value (true or false, or an NTN
     * access value). Merely readable text does not count: stock Android 11-13 text has no such
     * value. (The Android 15 accessor is tracked by the monitor itself.)
     */
    val registrationFlagInText: Boolean,
    val connectionType: SatelliteConnectionType,
    /** One of [NTRadioTechnology]. */
    val radioTechnology: Int,
    /** Registered on 2G, where the network name is not authenticated. */
    val legacyRadio: Boolean,
    val signalDbm: Int?,
    val signalLevel: Int?,
    val signalReadable: Boolean,
    /** Neither the data nor the voice network type is known (limited service, no permission). */
    val radioUnknown: Boolean = false,
    /** ServiceState says the cellular radio is off (airplane mode). */
    val radioOff: Boolean = false,
    /** ServiceState says there is no normal service (out of service or emergency calls only). */
    val outOfService: Boolean = false
) {
    /** Nothing at all is known about a serving network. */
    val noServingEvidence: Boolean
        get() = connectionType == SatelliteConnectionType.NONE &&
            operatorName.isBlank() && plmn.isBlank() && ntnFlag != false

    /**
     * The network name may not be authenticated: 2G, or a radio type Android does not report.
     * Limited service reports NETWORK_TYPE_UNKNOWN, and a 2G registration cannot be ruled out
     * then, so such a link is not eligible for the home-carrier lowerings
     * ([SatelliteExpectation.linkExpected], [SatelliteClassification.unknownNetworkVerdict]).
     */
    val nameUnauthenticated: Boolean get() = legacyRadio || radioUnknown
}

/**
 * Read every active subscription. A phone with two SIMs can be on satellite with the SIM
 * that is not the default one; the default TelephonyManager alone would miss that.
 */
@SuppressLint("MissingPermission")
internal fun SatelliteMonitor.readSubscriptions(hasPhoneState: Boolean): List<SubscriptionSnapshot> {
    val managers = mutableListOf<Pair<Int, TelephonyManager>>()
    if (hasPhoneState) {
        try {
            val subscriptionManager =
                context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            subscriptionManager?.activeSubscriptionInfoList?.forEach { info ->
                managers += info.subscriptionId to telephonyManager.createForSubscriptionId(info.subscriptionId)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Active subscriptions unavailable: ${e.message}")
        }
    }
    if (managers.isEmpty()) managers += DEFAULT_SUBSCRIPTION to telephonyManager
    return managers.map { (id, tm) -> readSubscription(id, tm, hasPhoneState) }
}

@SuppressLint("MissingPermission")
private fun SatelliteMonitor.readSubscription(
    subscriptionId: Int,
    tm: TelephonyManager,
    hasPhoneState: Boolean
): SubscriptionSnapshot {
    val operatorName = safe("") { tm.networkOperatorName.orEmpty() }
    val plmn = safe("") { tm.networkOperator.orEmpty() }
    val simOperatorName = safe("") { tm.simOperatorName.orEmpty() }
    val simPlmn = safe("") { tm.simOperator.orEmpty() }

    // ServiceState needs READ_PHONE_STATE and location permission; failure is expected
    val serviceState: ServiceState? = if (hasPhoneState) safe(null) { tm.serviceState } else null
    var flagInText = false
    var ntnFlag: Boolean? = null
    if (serviceState != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val registrations = safe(emptyList<NetworkRegistrationInfo>()) { serviceState.networkRegistrationInfoList }
        ntnFlag = SatelliteClassification.combineRegistrationFlags(
            registrations.map { checkNetworkRegistrationForSatellite(it) }
        )
        // Only text that really carries the value is a source of the flag (the string is
        // not logged: it contains the cell identity)
        flagInText = registrations.any {
            safe(false) { SatelliteClassification.regInfoStringHasNtnValue(it.toString()) }
        }
    }

    val unknownType = TelephonyManager.NETWORK_TYPE_UNKNOWN
    val dataType = if (hasPhoneState) safe(unknownType) { tm.dataNetworkType } else unknownType
    val voiceType = if (hasPhoneState) safe(unknownType) { tm.voiceNetworkType } else unknownType

    var dbm: Int? = null
    var level: Int? = null
    var signalReadable = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val signal: android.telephony.SignalStrength? = safe(null) { tm.signalStrength }
        if (signal != null) {
            level = signal.level
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                signalReadable = true
                dbm = signal.cellSignalStrengths
                    .mapNotNull { it.dbm.takeIf { value -> value != Int.MAX_VALUE && value != Int.MIN_VALUE } }
                    .maxOrNull()
            }
        }
    }

    return SubscriptionSnapshot(
        subscriptionId = subscriptionId,
        telephony = tm,
        operatorName = operatorName,
        simOperatorName = simOperatorName,
        plmn = plmn,
        simPlmn = simPlmn,
        ntnFlag = ntnFlag,
        registrationFlagInText = flagInText,
        connectionType = SatelliteClassification.classifyConnection(operatorName, simOperatorName, plmn, ntnFlag),
        radioTechnology = when (dataType) {
            TelephonyManager.NETWORK_TYPE_NR -> NTRadioTechnology.NR_NTN
            TelephonyManager.NETWORK_TYPE_LTE -> NTRadioTechnology.LTE
            else -> NTRadioTechnology.UNKNOWN
        },
        legacyRadio = isLegacyRadio(dataType) || isLegacyRadio(voiceType),
        signalDbm = dbm,
        signalLevel = level,
        signalReadable = signalReadable,
        radioUnknown = dataType == unknownType && voiceType == unknownType,
        radioOff = serviceState?.state == ServiceState.STATE_POWER_OFF,
        outOfService = serviceState?.state == ServiceState.STATE_OUT_OF_SERVICE ||
            serviceState?.state == ServiceState.STATE_EMERGENCY_ONLY
    )
}

private fun isLegacyRadio(networkType: Int): Boolean =
    networkType == TelephonyManager.NETWORK_TYPE_GSM ||
        networkType == TelephonyManager.NETWORK_TYPE_GPRS ||
        networkType == TelephonyManager.NETWORK_TYPE_EDGE

private inline fun <T> safe(fallback: T, block: () -> T): T =
    try {
        block()
    } catch (e: Exception) {
        fallback
    }

/**
 * The primary subscription: the one whose connection is published as the monitor's state and
 * that carries the device-level satellite signals (modem link, satellite transport, satellite
 * radio on). One that is on satellite (the one already tracked first, so two satellite SIMs do
 * not alternate), otherwise one that says something about its serving network, so a real
 * "back on terrestrial" clears the state. Every other subscription is still evaluated on its
 * own ([SatelliteTracker]).
 */
internal fun chooseSnapshot(snapshots: List<SubscriptionSnapshot>, trackedSubscriptionId: Int?): SubscriptionSnapshot? {
    val onSatellite = snapshots.filter { it.connectionType != SatelliteConnectionType.NONE }
    onSatellite.firstOrNull { it.subscriptionId == trackedSubscriptionId }?.let { return it }
    onSatellite.firstOrNull()?.let { return it }
    return snapshots.firstOrNull { it.subscriptionId == trackedSubscriptionId && it.hasServingEvidence() }
        ?: snapshots.firstOrNull { it.hasServingEvidence() }
        ?: snapshots.firstOrNull()
}

private fun SubscriptionSnapshot.hasServingEvidence(): Boolean =
    operatorName.isNotBlank() || plmn.isNotBlank() || ntnFlag == false

/**
 * NetworkRegistrationInfo.isNonTerrestrialNetwork() (public in API 35; present on some
 * API 34 builds that shipped the satellite stack). Called reflectively because compileSdk
 * is 34. Returns null below API 34, when the accessor is absent, or if the call fails.
 */
private fun SatelliteMonitor.nonTerrestrialFlag(regInfo: NetworkRegistrationInfo): Boolean? {
    if (Build.VERSION.SDK_INT < 34 || nonTerrestrialAccessorMissing) return null
    return try {
        val flag = regInfo.javaClass.getMethod("isNonTerrestrialNetwork").invoke(regInfo) as? Boolean
        if (flag != null) nonTerrestrialAccessorWorked = true
        flag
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
 * @return true if the registration is NTN, false if the platform explicitly reports it as
 *   terrestrial (accessor available), null if not registered or unknown (no accessor and
 *   no match in the string form).
 */
@RequiresApi(Build.VERSION_CODES.R)
private fun SatelliteMonitor.checkNetworkRegistrationForSatellite(regInfo: NetworkRegistrationInfo): Boolean? {
    @Suppress("DEPRECATION") // the replacement isNetworkRegistered needs a newer API level than minSdk
    val isRegistered = regInfo.isRegistered
    if (!isRegistered) return null

    // Android 15+ (API 35) reports NTN directly via isNonTerrestrialNetwork(). Its toString()
    // always contains the field names "isNonTerrestrialNetwork=" and "satelliteTechnology=",
    // so substring-matching the whole string flags every terrestrial network as satellite.
    val explicitFlag = nonTerrestrialFlag(regInfo)
    if (explicitFlag != null) return explicitFlag

    // No accessor: match values (including "isNonTerrestrialNetwork=true"), never field names.
    // The string is not logged: it contains the cell identity.
    if (SatelliteClassification.regInfoStringIndicatesNtn(regInfo.toString())) return true

    // NR-ARFCN is deliberately not consulted. The NTN bands overlap terrestrial bands
    // (n256 downlink 2170-2200 MHz sits inside n66), so "NR on a known NTN PLMN with an
    // ARFCN in an NTN range" also describes an ordinary T-Mobile / AT&T 5G cell.
    return null
}

/**
 * The registered NR cell. `allCellInfo` needs ACCESS_FINE_LOCATION; null without it, below
 * Android 10, or when the registration is not NR.
 */
@SuppressLint("MissingPermission")
internal fun SatelliteMonitor.extractSatelliteCellInfo(tm: TelephonyManager): SatelliteCellInfo? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        != PackageManager.PERMISSION_GRANTED
    ) return null

    return try {
        val nrCell = tm.allCellInfo
            ?.filterIsInstance<CellInfoNr>()
            ?.firstOrNull { it.isRegistered }
            ?: return null

        val identity = nrCell.cellIdentity as? CellIdentityNr ?: return null
        val signal = nrCell.cellSignalStrength as? CellSignalStrengthNr

        fun Int.valid(): Int? = takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }

        val mcc = identity.mccString
        val mnc = identity.mncString
        val nrarfcn = identity.nrarfcn.takeIf { it != Int.MAX_VALUE && it > 0 }

        SatelliteCellInfo(
            mcc = mcc,
            mnc = mnc,
            plmn = if (mcc != null && mnc != null) "$mcc$mnc" else null,
            nci = identity.nci.takeIf { it != Long.MAX_VALUE && it >= 0 },
            tac = identity.tac.takeIf { it != Int.MAX_VALUE && it >= 0 },
            pci = identity.pci.takeIf { it != Int.MAX_VALUE && it >= 0 },
            nrarfcn = nrarfcn,
            csiRsrp = signal?.csiRsrp?.valid(),
            csiRsrq = signal?.csiRsrq?.valid(),
            csiSinr = signal?.csiSinr?.valid(),
            ssRsrp = signal?.ssRsrp?.valid(),
            ssRsrq = signal?.ssRsrq?.valid(),
            ssSinr = signal?.ssSinr?.valid(),
            signalStrength = signal?.let { NtnSignalStrength(level = it.level, dbm = it.dbm.valid()) },
            isNtnBand = nrarfcn != null && NTNBands.isValidNtnArfcn(nrarfcn),
            bandName = nrarfcn?.let { NTNBands.getNtnBandFromArfcn(it) }
        )
    } catch (e: Exception) {
        Log.e(TAG, "Error reading the registered NR cell", e)
        null
    }
}
