package com.flockyou.monitoring

/**
 * "My carrier or phone has satellite service": whether a satellite link is the user's own,
 * expected service. Pure; the monitor only collects the inputs.
 *
 * Two questions, kept apart:
 *  1. Does the user have satellite service at all ([serviceExpected])? The user's own answer
 *     (Detection settings > Satellite), pre-filled from the phone declaring the
 *     `android.hardware.telephony.satellite` system feature until the user chooses.
 *  2. Is THIS link that service ([linkExpected])? Only when Android confirmed the network
 *     itself (its registration flag, or a session known only from the modem state, satellite
 *     network transport or satellite radio with no network name relied on) or the network is
 *     the SIM's own carrier on an authenticated (4G/5G) registration. A device-level signal
 *     beside a NAMED network does not vouch for that network.
 *
 * Detection-lowering (a suppression, see [SatelliteAnomalyRules.onConnection] for what it
 * changes): an expected link reports UNEXPECTED_SATELLITE_CONNECTION at LOW instead of MEDIUM
 * and does not report the "carrier name not confirmed by Android" form of
 * UNKNOWN_SATELLITE_NETWORK. Why real threats are not masked:
 *  - A link is never expected on the user's word alone. A network that is neither confirmed
 *    by the platform nor on the SIM's own carrier stays fully reportable (unknown network at
 *    HIGH, band mismatch, unexpected connection at MEDIUM), whatever the setting says.
 *  - The platform confirmations cannot be produced by a rogue terrestrial cell: the
 *    registration flag and the satellite transport come from the carrier configuration's
 *    satellite PLMN list and the modem, and the home-carrier name on 4G/5G is only accepted
 *    after mutual authentication. On 2G the name is not authenticated, so [legacyRadio] is
 *    never expected.
 *  - The one attack on a phone that really has satellite service is forcing it off
 *    terrestrial service. That is what SATELLITE_IN_COVERED_AREA, RAPID_SATELLITE_SWITCHING
 *    and FORCED_TO_SATELLITE report, and none of them is changed by the expectation.
 */
internal object SatelliteExpectation {

    /**
     * @param userChoice the stored setting; null until the user has chosen
     * @param deviceDeclaresSatellite the phone has the satellite telephony system feature
     */
    fun serviceExpected(userChoice: Boolean?, deviceDeclaresSatellite: Boolean): Boolean =
        userChoice ?: deviceDeclaresSatellite

    /**
     * @param platformConfirmed the network itself was confirmed by Android
     *   ([SatelliteMonitor.SatelliteConnectionState.networkConfirmed]), not by a name alone
     * @param homeCarrier the serving network is the SIM's own carrier
     *   ([SatelliteClassification.isHomeCarrier])
     * @param legacyRadio registered on 2G, or on an unknown radio type, where network names may
     *   not be authenticated
     */
    fun linkExpected(
        serviceExpected: Boolean,
        platformConfirmed: Boolean,
        homeCarrier: Boolean,
        legacyRadio: Boolean
    ): Boolean = serviceExpected && !legacyRadio && (platformConfirmed || homeCarrier)
}
