package com.flockyou.monitoring

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Out of service (emergency only) is not a satellite connection: with no serving network the
 * operator-name heuristics have only the SIM's brand to look at.
 */
class SatelliteOutOfServiceTest {

    @Test
    fun `no serving network and no platform flag gives no name-based evidence`() {
        assertFalse(SatelliteClassification.hasServingNetworkEvidence(operatorName = "", plmn = "", ntnFlag = null))
        assertFalse(SatelliteClassification.hasServingNetworkEvidence(operatorName = "  ", plmn = null, ntnFlag = false))
    }

    @Test
    fun `a named or numbered serving network, or the platform NTN flag, still counts`() {
        assertTrue(SatelliteClassification.hasServingNetworkEvidence("T-Satellite", "", null))
        assertTrue(SatelliteClassification.hasServingNetworkEvidence("", "00101", null))
        assertTrue(SatelliteClassification.hasServingNetworkEvidence("", "", ntnFlag = true))
    }
}
