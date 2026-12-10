package com.flockyou.monitoring

/**
 * Keys of [SatelliteMonitor.SatelliteAnomaly.technicalDetails] that the
 * SatelliteDetectionHandler reads back. Defined once so the writer (monitor) and the reader
 * (handler) cannot drift apart; they did, and the RTT / band score boosts never fired.
 */
object SatelliteAnomalyKeys {
    /** Measured radio round-trip time, milliseconds (Long). */
    const val MEASURED_RTT_MS = "measured_rtt_ms"

    /** [SatelliteMonitor.OrbitType.name] estimated from the measured RTT. */
    const val ESTIMATED_ORBIT_TYPE = "estimated_orbit_type"

    /** NR-ARFCN of the serving cell (Int). */
    const val NRARFCN = "nrarfcn"

    /** Carrier frequency in MHz (Int), when a source reports it directly. */
    const val FREQUENCY_MHZ = "frequencyMHz"

    /**
     * Boolean: the platform itself confirmed the satellite session (explicit
     * NetworkRegistrationInfo NTN flag or a SatelliteManager modem link), as opposed to an
     * operator name alone.
     */
    const val PLATFORM_CONFIRMED = "platformConfirmed"
}

/**
 * Pure classification helpers shared by [SatelliteMonitor] and the detection handler, kept
 * out of the (already very large) monitor so they can be unit tested.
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

    /**
     * Whether a new satellite connection should raise UNKNOWN_SATELLITE_NETWORK.
     *
     * Only a connection that is known solely by its operator name (a generic SAT / NTN / D2D
     * token) and whose provider we cannot identify is suspicious. A session the platform
     * confirmed (explicit NTN registration flag or a modem-reported satellite link) is the
     * handset's own satellite feature - typically a carrier roaming NTN session whose
     * operator name is the carrier's - and a blank name carries no claim at all.
     */
    fun shouldFlagUnknownSatelliteNetwork(
        provider: SatelliteMonitor.SatelliteProvider,
        networkName: String?,
        platformConfirmed: Boolean
    ): Boolean =
        provider == SatelliteMonitor.SatelliteProvider.UNKNOWN &&
            !networkName.isNullOrBlank() &&
            !platformConfirmed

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
