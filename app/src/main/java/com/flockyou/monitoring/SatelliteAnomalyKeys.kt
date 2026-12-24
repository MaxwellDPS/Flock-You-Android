package com.flockyou.monitoring

import com.flockyou.monitoring.SatelliteMonitor.Companion.NTNBands
import com.flockyou.monitoring.SatelliteMonitor.Companion.SKYLO_NETWORK_NAMES
import com.flockyou.monitoring.SatelliteMonitor.Companion.STARLINK_NETWORK_NAMES
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider

/**
 * Keys of [SatelliteMonitor.SatelliteAnomaly.technicalDetails] that the
 * SatelliteDetectionHandler reads back. Defined once so the writer (monitor) and the reader
 * (handler) cannot drift apart.
 */
object SatelliteAnomalyKeys {
    /** NR-ARFCN of the registered NR cell (Int). */
    const val NRARFCN = "nrarfcn"

    /**
     * Boolean: Android itself says a satellite link exists (NetworkRegistrationInfo NTN flag,
     * SatelliteManager modem link, a satellite network transport, or the satellite radio
     * switched on), as opposed to an operator name alone. The last three are device-level and
     * do not confirm which network it is; see [NETWORK_CONFIRMED].
     */
    const val PLATFORM_CONFIRMED = "platformConfirmed"

    /** Last usable terrestrial signal before the switch, dBm (Int). */
    const val LAST_TERRESTRIAL_SIGNAL = "lastTerrestrialSignal"

    /** Age of that terrestrial sample when the satellite connection was seen, ms (Long). */
    const val TIME_SINCE_TERRESTRIAL_MS = "timeSinceSwitch"

    /** Satellite connections counted inside the rapid-switching window (Int). */
    const val EVENT_COUNT = "eventCount"

    /** Boolean: the name-only network is on the SIM's own carrier (see [SatelliteClassification.unknownNetworkVerdict]). */
    const val HOME_CARRIER = "homeCarrier"

    /** Boolean: the link is the user's own expected satellite service (see [SatelliteExpectation]). */
    const val EXPECTED_SERVICE = "expectedService"

    /** Forced-to-satellite: how many of the four evidence sources agree (Int, 1-4). */
    const val FORCED_SIGNS = "forcedSigns"

    /** Forced-to-satellite: name of the cellular anomaly seen shortly before (String). */
    const val FORCED_CELLULAR = "cellularAnomalyBefore"

    /** Forced-to-satellite: name of the GNSS / RF jamming report (String). */
    const val FORCED_JAMMING = "jammingReported"

    /** Forced-to-satellite: trusted terrestrial cells near the place, seen shortly before the attach (Int). */
    const val FORCED_TRUSTED_CELLS = "trustedCellsNearby"

    /** Forced-to-satellite: the usable terrestrial signal was lost abruptly before the attach (String, the sign in words). */
    const val FORCED_ABRUPT_LOSS = "terrestrialLostAbruptly"

    /**
     * How the terrestrial service ended before the switch (String): [LOSS_ABRUPT] when a usable
     * signal was followed directly by no usable signal. Absent otherwise.
     */
    const val TERRESTRIAL_LOSS = "terrestrialLoss"
    const val LOSS_ABRUPT = "abrupt"

    /**
     * Boolean: the satellite network's identity is confirmed (its own registration flag, or no
     * network name is being relied on). Device-level signals (modem state, satellite network
     * transport, satellite radio switched on) confirm that a satellite link exists, not which
     * network it is, and do not set this.
     */
    const val NETWORK_CONFIRMED = "networkConfirmed"
}

/**
 * Pure classification of "is this registration a satellite (NTN) link, and whose". Shared by
 * every detection path of [SatelliteMonitor]; no Android types, so it is unit tested directly.
 *
 * What Android gives an app, and nothing more, is used:
 *  - operator / SIM operator names (whole-token matching, see [SatelliteNameMatcher]),
 *  - the registered PLMN,
 *  - NetworkRegistrationInfo's non-terrestrial flag (API 35; string fallback from API 30).
 */
object SatelliteClassification {

    /** Pre-API-35 fallback: NTN keywords as field *values* (after '='), not field names. */
    private val NTN_VALUE_PATTERN = Regex("=\\s*(NTN|NON[_-]TERRESTRIAL|SATELLITE)\\b")

    /**
     * Boolean form of the NTN flag in NetworkRegistrationInfo.toString(), e.g.
     * "isNonTerrestrialNetwork=true" (vendor builds and API 34 backports print it this way).
     * Only the value `true` matches, so the always-present field name does not.
     */
    private val NTN_BOOLEAN_PATTERN =
        Regex("NON[_-]?TERRESTRIAL(?:[_-]?NETWORK)?\\s*[=:]\\s*TRUE\\b")

    /**
     * T-Mobile US: its satellite service uses the same PLMNs as its terrestrial network. 310830
     * and 310210 are reported for the Starlink cells (crowdsourced, not confirmed by the
     * carrier; docs/aosp-satellite-connectivity.md). A PLMN only names the provider of a link
     * already found to be satellite; it never makes one.
     */
    private val T_MOBILE_PLMNS = setOf("310260", "311490", "310120", "310830", "310210")

    /** AT&T (AST SpaceMobile partner). */
    private const val ATT_PLMN = "310410"

    /**
     * Providers whose service is "direct to cell": the satellite is a base station in the
     * carrier's own terrestrial spectrum, so the serving cell is NOT in the 3GPP NTN bands.
     */
    val DIRECT_TO_CELL_PROVIDERS = setOf(
        SatelliteProvider.STARLINK, SatelliteProvider.AST_SPACEMOBILE, SatelliteProvider.LYNK
    )

    /**
     * Whether the operator-name heuristics may run at all. With no serving network (blank
     * operator name and PLMN: out of service / emergency only) the only name left is the
     * SIM's own brand (simOperatorName), which says nothing about the radio link; a brand that
     * happens to contain a satellite token, or a satellite provider name, must not turn
     * "no service" into "switched to satellite". Only the platform's explicit NTN flag counts
     * then. (The SatelliteManager modem link is handled separately, before this.)
     */
    fun hasServingNetworkEvidence(operatorName: String, plmn: String?, ntnFlag: Boolean?): Boolean =
        ntnFlag == true || operatorName.isNotBlank() || !plmn.isNullOrBlank()

    /** True when a NetworkRegistrationInfo string representation reports an NTN registration. */
    fun regInfoStringIndicatesNtn(regInfoString: String): Boolean {
        val s = regInfoString.uppercase()
        return NTN_VALUE_PATTERN.containsMatchIn(s) || NTN_BOOLEAN_PATTERN.containsMatchIn(s)
    }

    /** The NTN flag as a value, true or false, in the registration text. */
    private val NTN_BOOLEAN_ANY_PATTERN =
        Regex("NON[_-]?TERRESTRIAL(?:[_-]?NETWORK)?\\s*[=:]\\s*(TRUE|FALSE)\\b")

    /**
     * True when the registration text actually carries a non-terrestrial value (true or
     * false, or an NTN / satellite access value). Stock Android 11-13 text has none, so the
     * text is not a source of the flag there even though it can be read.
     */
    fun regInfoStringHasNtnValue(regInfoString: String): Boolean {
        val s = regInfoString.uppercase()
        return NTN_VALUE_PATTERN.containsMatchIn(s) || NTN_BOOLEAN_ANY_PATTERN.containsMatchIn(s)
    }

    /** Combine the per-registration NTN answers of one ServiceState. */
    fun combineRegistrationFlags(flags: Iterable<Boolean?>): Boolean? {
        var anyTerrestrial = false
        for (flag in flags) {
            when (flag) {
                true -> return true
                false -> anyTerrestrial = true
                null -> {}
            }
        }
        return if (anyTerrestrial) false else null
    }

    /**
     * The single satellite determination used by every detection path.
     *
     * - Names are matched as whole tokens; substring matching flagged terrestrial operators
     *   such as "INDOSAT".
     * - Known provider names (Starlink / Skylo) always count.
     * - Generic indicators (SAT / NTN / D2D) count unless the platform explicitly reports the
     *   registration as terrestrial ([ntnFlag] == false, API 35+).
     * - An explicit NTN registration counts even when the operator name is an ordinary one.
     * - NR-ARFCN is never used: every NTN band overlaps a terrestrial band.
     *
     * @param ntnFlag true = registered on NTN, false = platform says terrestrial, null = unknown
     */
    fun classifyConnection(
        operatorName: String,
        simOperatorName: String,
        plmn: String,
        ntnFlag: Boolean?
    ): SatelliteConnectionType {
        if (!hasServingNetworkEvidence(operatorName, plmn, ntnFlag)) return SatelliteConnectionType.NONE

        val names = listOf(operatorName, simOperatorName)
        if (SatelliteNameMatcher.matchesAny(names, STARLINK_NETWORK_NAMES)) {
            return SatelliteConnectionType.T_MOBILE_STARLINK
        }
        if (SatelliteNameMatcher.matchesAny(names, SKYLO_NETWORK_NAMES)) {
            return SatelliteConnectionType.SKYLO_NTN
        }

        val genericIndicator = SatelliteNameMatcher.hasGenericIndicator(names)
        if (ntnFlag == true || (genericIndicator && ntnFlag != false)) {
            return if (plmn in T_MOBILE_PLMNS) {
                SatelliteConnectionType.T_MOBILE_STARLINK
            } else {
                SatelliteConnectionType.GENERIC_NTN
            }
        }
        return SatelliteConnectionType.NONE
    }

    /**
     * Provider of a satellite connection. Derived from the connection type first, so the two
     * cannot disagree ("Satellite SOS" is Skylo), then from names, then from the PLMN.
     */
    fun classifyProvider(
        connectionType: SatelliteConnectionType,
        networkName: String,
        simOperatorName: String,
        plmn: String
    ): SatelliteProvider {
        when (connectionType) {
            SatelliteConnectionType.T_MOBILE_STARLINK -> return SatelliteProvider.STARLINK
            SatelliteConnectionType.SKYLO_NTN -> return SatelliteProvider.SKYLO
            else -> {}
        }
        val byName = SatelliteNameMatcher.detectProvider(listOf(networkName, simOperatorName))
        if (byName != SatelliteProvider.UNKNOWN) return byName
        return if (plmn == ATT_PLMN) SatelliteProvider.AST_SPACEMOBILE else SatelliteProvider.UNKNOWN
    }

    /** What to report about a satellite network whose provider cannot be named. */
    enum class UnknownNetworkVerdict {
        /** Nothing to report. */
        NONE,

        /** The name comes from the subscriber's own carrier but the platform cannot confirm NTN. */
        UNVERIFIED_HOME_CARRIER,

        /** A satellite-looking name with no identifiable provider and no platform confirmation. */
        UNKNOWN
    }

    /**
     * Whether a new satellite connection should raise UNKNOWN_SATELLITE_NETWORK, and how.
     *
     * Only a connection known solely by its operator name (a generic SAT / NTN / D2D token)
     * with no identifiable provider is reported. [platformConfirmed] must be the NETWORK's
     * confirmation ([SatelliteMonitor.SatelliteConnectionState.networkConfirmed]: the
     * subscription's own NTN registration flag): device-level signals (modem state, satellite
     * network transport, satellite radio on) say a satellite link exists somewhere on the
     * phone, not that this named network is it, so they do not suppress this. A blank name
     * carries no claim at all.
     *
     * Detection-lowering (HIGH -> MEDIUM, API 34 and below in practice, where the flag is
     * missing): when the name is on the SIM's own carrier - the registered PLMN is the SIM's
     * home PLMN, or the network name carries the SIM operator's brand, e.g. "Rogers Satellite"
     * on a Rogers SIM - it is that carrier's satellite roaming name, not an unknown network.
     * It stays reported (MEDIUM) because it is unconfirmed. This cannot hide a fake cell on
     * 4G/5G: there the displayed name of the home PLMN comes from the SIM / carrier
     * configuration or from NITZ, which is only accepted after mutual authentication, so a
     * rogue cell cannot put a "satellite" word into it. On 2G the name can be set without
     * authentication, so [legacyRadio] keeps the HIGH verdict. The caller also passes true
     * when the radio type is unknown (limited service reports NETWORK_TYPE_UNKNOWN), since a
     * 2G registration cannot be ruled out then.
     */
    fun unknownNetworkVerdict(
        provider: SatelliteProvider,
        networkName: String?,
        platformConfirmed: Boolean,
        servingPlmn: String = "",
        simPlmn: String = "",
        simOperatorName: String = "",
        legacyRadio: Boolean = false
    ): UnknownNetworkVerdict {
        if (provider != SatelliteProvider.UNKNOWN || networkName.isNullOrBlank() || platformConfirmed) {
            return UnknownNetworkVerdict.NONE
        }
        if (legacyRadio) return UnknownNetworkVerdict.UNKNOWN
        return if (isHomeCarrier(networkName, servingPlmn, simPlmn, simOperatorName)) {
            UnknownNetworkVerdict.UNVERIFIED_HOME_CARRIER
        } else {
            UnknownNetworkVerdict.UNKNOWN
        }
    }

    /**
     * The serving network is the SIM's own carrier: the registered PLMN is the SIM's home
     * PLMN, or the network name carries the SIM operator's brand ("Rogers Satellite" on a
     * Rogers SIM).
     */
    fun isHomeCarrier(networkName: String, servingPlmn: String, simPlmn: String, simOperatorName: String): Boolean =
        (servingPlmn.isNotBlank() && servingPlmn == simPlmn) ||
            SatelliteNameMatcher.sharesBrandToken(networkName, simOperatorName)

    /**
     * Whether an NR cell outside the 3GPP NTN bands is worth reporting on a link classified
     * as satellite.
     *
     * Detection-lowering: this used to be reported for every satellite link and turned into an
     * "IMSI catcher" at HIGH. Direct-to-cell services (T-Mobile/Starlink, AST SpaceMobile,
     * Lynk) put the satellite in the carrier's terrestrial spectrum, so an out-of-band cell is
     * their normal state; and when the platform itself confirmed the session, a registered NR
     * cell outside the NTN bands is either that direct-to-cell cell (registration flag) or
     * terrestrial 5G still registered beside a device satellite session (modem link). Neither
     * says anything about a fake base station. [platformConfirmed] must be the network's own
     * confirmation (registration flag, see [unknownNetworkVerdict]); a device-level signal
     * does not vouch for the named network's cell. What is left, and still reported, is the case
     * with meaning: a link that claims by NAME ONLY to be a satellite service that operates
     * in dedicated satellite spectrum (or cannot be identified) while its cell is on a
     * terrestrial frequency.
     */
    fun shouldReportTerrestrialBand(
        nrarfcn: Int,
        provider: SatelliteProvider,
        connectionType: SatelliteConnectionType,
        platformConfirmed: Boolean
    ): Boolean =
        !NTNBands.isValidNtnArfcn(nrarfcn) &&
            !platformConfirmed &&
            connectionType != SatelliteConnectionType.T_MOBILE_STARLINK &&
            provider !in DIRECT_TO_CELL_PROVIDERS

    /**
     * NR-ARFCN to carrier frequency in MHz (3GPP TS 38.104 section 5.4.2.1, global raster).
     * Returns null for values outside the defined raster.
     */
    fun nrArfcnToMHz(nrarfcn: Int): Double? = when (nrarfcn) {
        in 0..599_999 -> nrarfcn * 0.005
        in 600_000..2_016_666 -> 3000.0 + (nrarfcn - 600_000) * 0.015
        in 2_016_667..3_279_165 -> 24250.08 + (nrarfcn - 2_016_667) * 0.06
        else -> null
    }
}
