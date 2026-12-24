package com.flockyou.monitoring

import com.flockyou.monitoring.SatelliteClassification.UnknownNetworkVerdict
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Name matching and the pure "is this satellite, whose, and is it worth reporting" decisions. */
class SatelliteClassificationTest {

    // ---------- SatelliteNameMatcher ----------

    @Test
    fun `indicators match whole tokens only`() {
        assertFalse(SatelliteNameMatcher.hasGenericIndicator(listOf("Indosat Ooredoo")))
        assertFalse(SatelliteNameMatcher.hasGenericIndicator(listOf("Comcast", "Eastlink", null, "")))
        assertTrue(SatelliteNameMatcher.hasGenericIndicator(listOf("Acme SAT")))
        assertTrue(SatelliteNameMatcher.hasGenericIndicator(listOf("carrier-ntn")))
        assertTrue(SatelliteNameMatcher.hasGenericIndicator(listOf(null, "Rogers Satellite")))
        assertFalse(SatelliteNameMatcher.matchesAny(listOf("INDOSAT"), listOf("SAT")))
        assertTrue(SatelliteNameMatcher.matchesAny(listOf("my t-mobile spacex net"), listOf("T-Mobile SpaceX")))
        assertFalse(SatelliteNameMatcher.matchesAny(listOf("SpaceX T-Mobile"), listOf("T-Mobile SpaceX")))
    }

    @Test
    fun `provider is found by token, not substring`() {
        assertEquals(SatelliteProvider.UNKNOWN, SatelliteNameMatcher.detectProvider(listOf("Eastlink")))
        assertEquals(SatelliteProvider.UNKNOWN, SatelliteNameMatcher.detectProvider(listOf("Comcast")))
        assertEquals(SatelliteProvider.AST_SPACEMOBILE, SatelliteNameMatcher.detectProvider(listOf("AST SpaceMobile")))
        assertEquals(SatelliteProvider.STARLINK, SatelliteNameMatcher.detectProvider(listOf("T-Mobile SpaceX")))
        assertEquals(SatelliteProvider.SKYLO, SatelliteNameMatcher.detectProvider(listOf(null, "Satellite SOS")))
        assertEquals(SatelliteProvider.INMARSAT, SatelliteNameMatcher.detectProvider(listOf("Inmarsat")))
    }

    @Test
    fun `brand token needs a distinctive shared word`() {
        assertTrue(SatelliteNameMatcher.sharesBrandToken("Rogers Satellite", "ROGERS"))
        assertTrue(SatelliteNameMatcher.sharesBrandToken("Verizon SAT", "Verizon Wireless"))
        // "Mobile" and "Satellite" identify nobody; "T" is too short
        assertFalse(SatelliteNameMatcher.sharesBrandToken("Mobile Satellite", "T-Mobile"))
        assertFalse(SatelliteNameMatcher.sharesBrandToken("Acme Satellite", "Rogers"))
        assertFalse(SatelliteNameMatcher.sharesBrandToken("Acme Satellite", ""))
        assertFalse(SatelliteNameMatcher.sharesBrandToken(null, "Rogers"))
    }

    // ---------- classifyConnection ----------

    @Test
    fun `known satellite names classify without a platform flag`() {
        assertEquals(
            SatelliteConnectionType.T_MOBILE_STARLINK,
            SatelliteClassification.classifyConnection("T-Mobile SpaceX", "T-Mobile", "310260", null)
        )
        assertEquals(
            SatelliteConnectionType.SKYLO_NTN,
            SatelliteClassification.classifyConnection("Satellite SOS", "", "", null)
        )
    }

    @Test
    fun `terrestrial operators are not satellite`() {
        for (name in listOf("Indosat", "Comcast", "Eastlink", "T-Mobile", "Verizon")) {
            assertEquals(
                name, SatelliteConnectionType.NONE,
                SatelliteClassification.classifyConnection(name, name, "51001", null)
            )
        }
    }

    @Test
    fun `generic indicator counts unless Android says terrestrial`() {
        assertEquals(
            SatelliteConnectionType.GENERIC_NTN,
            SatelliteClassification.classifyConnection("Acme SAT", "Acme", "00101", null)
        )
        assertEquals(
            SatelliteConnectionType.NONE,
            SatelliteClassification.classifyConnection("Acme SAT", "Acme", "00101", false)
        )
    }

    @Test
    fun `the platform flag alone makes an ordinary name satellite`() {
        assertEquals(
            SatelliteConnectionType.GENERIC_NTN,
            SatelliteClassification.classifyConnection("Verizon", "Verizon", "311480", true)
        )
        // T-Mobile uses its terrestrial PLMN for its Starlink service
        assertEquals(
            SatelliteConnectionType.T_MOBILE_STARLINK,
            SatelliteClassification.classifyConnection("T-Mobile", "T-Mobile", "310260", true)
        )
    }

    @Test
    fun `no serving network is never satellite by SIM name alone`() {
        assertEquals(SatelliteConnectionType.NONE, SatelliteClassification.classifyConnection("", "Skylo", "", null))
        assertEquals(SatelliteConnectionType.NONE, SatelliteClassification.classifyConnection(" ", "My SAT sim", "", false))
    }

    @Test
    fun `the Starlink PLMNs name the provider of a flagged link and never make one`() {
        for (plmn in listOf("310830", "310210")) {
            assertEquals(
                SatelliteConnectionType.T_MOBILE_STARLINK,
                SatelliteClassification.classifyConnection("T-Mobile", "T-Mobile", plmn, true)
            )
            for (flag in listOf(null, false)) {
                assertEquals(
                    SatelliteConnectionType.NONE,
                    SatelliteClassification.classifyConnection("T-Mobile", "T-Mobile", plmn, flag)
                )
            }
        }
    }

    @Test
    fun `provider follows the connection type, then names, then the PLMN`() {
        assertEquals(
            SatelliteProvider.STARLINK,
            SatelliteClassification.classifyProvider(SatelliteConnectionType.T_MOBILE_STARLINK, "T-Mobile", "", "310260")
        )
        assertEquals(
            SatelliteProvider.SKYLO,
            SatelliteClassification.classifyProvider(SatelliteConnectionType.SKYLO_NTN, "Satellite SOS", "", "")
        )
        assertEquals(
            SatelliteProvider.GLOBALSTAR,
            SatelliteClassification.classifyProvider(SatelliteConnectionType.GENERIC_NTN, "Globalstar NTN", "", "")
        )
        assertEquals(
            SatelliteProvider.AST_SPACEMOBILE,
            SatelliteClassification.classifyProvider(SatelliteConnectionType.GENERIC_NTN, "AT&T", "", "310410")
        )
        assertEquals(
            SatelliteProvider.UNKNOWN,
            SatelliteClassification.classifyProvider(SatelliteConnectionType.GENERIC_NTN, "Acme SAT", "", "00101")
        )
    }

    @Test
    fun `registration flags combine to satellite when any registration is`() {
        assertEquals(true, SatelliteClassification.combineRegistrationFlags(listOf(false, null, true)))
        assertEquals(false, SatelliteClassification.combineRegistrationFlags(listOf(null, false)))
        assertNull(SatelliteClassification.combineRegistrationFlags(listOf(null, null)))
        assertNull(SatelliteClassification.combineRegistrationFlags(emptyList()))
    }

    @Test
    fun `registration string fallback matches the boolean NTN flag but not the field name`() {
        assertTrue(
            SatelliteClassification.regInfoStringIndicatesNtn(
                "NetworkRegistrationInfo{ domain=PS transportType=WWAN isNonTerrestrialNetwork=true }"
            )
        )
        assertTrue(SatelliteClassification.regInfoStringIndicatesNtn("accessNetworkTechnology=NTN"))
        assertFalse(
            SatelliteClassification.regInfoStringIndicatesNtn(
                "NetworkRegistrationInfo{ domain=PS isNonTerrestrialNetwork=false satelliteTechnology=0 }"
            )
        )
        assertFalse(SatelliteClassification.regInfoStringIndicatesNtn("registrationState=HOME accessNetworkTechnology=LTE"))
    }

    // ---------- unknownNetworkVerdict ----------

    @Test
    fun `name-only network with no provider is unknown`() {
        assertEquals(
            UnknownNetworkVerdict.UNKNOWN,
            SatelliteClassification.unknownNetworkVerdict(SatelliteProvider.UNKNOWN, "SAT", platformConfirmed = false)
        )
        assertEquals(
            UnknownNetworkVerdict.UNKNOWN,
            SatelliteClassification.unknownNetworkVerdict(
                SatelliteProvider.UNKNOWN, "Acme Satellite", false,
                servingPlmn = "00101", simPlmn = "310260", simOperatorName = "T-Mobile"
            )
        )
    }

    @Test
    fun `known provider, blank name and platform-confirmed sessions are not reported`() {
        assertEquals(
            UnknownNetworkVerdict.NONE,
            SatelliteClassification.unknownNetworkVerdict(SatelliteProvider.SKYLO, "SAT", false)
        )
        for (blank in listOf(null, "", "  ")) {
            assertEquals(
                UnknownNetworkVerdict.NONE,
                SatelliteClassification.unknownNetworkVerdict(SatelliteProvider.UNKNOWN, blank, false)
            )
        }
        assertEquals(
            UnknownNetworkVerdict.NONE,
            SatelliteClassification.unknownNetworkVerdict(SatelliteProvider.UNKNOWN, "SAT", platformConfirmed = true)
        )
    }

    @Test
    fun `the SIM's own carrier is unverified, not unknown, except on 2G`() {
        // Same PLMN as the SIM
        assertEquals(
            UnknownNetworkVerdict.UNVERIFIED_HOME_CARRIER,
            SatelliteClassification.unknownNetworkVerdict(
                SatelliteProvider.UNKNOWN, "Carrier Satellite", false, servingPlmn = "302720", simPlmn = "302720"
            )
        )
        // Different PLMN but the carrier's brand in the name
        assertEquals(
            UnknownNetworkVerdict.UNVERIFIED_HOME_CARRIER,
            SatelliteClassification.unknownNetworkVerdict(
                SatelliteProvider.UNKNOWN, "Rogers Satellite", false,
                servingPlmn = "302721", simPlmn = "302720", simOperatorName = "ROGERS"
            )
        )
        // On 2G a network name needs no authentication
        assertEquals(
            UnknownNetworkVerdict.UNKNOWN,
            SatelliteClassification.unknownNetworkVerdict(
                SatelliteProvider.UNKNOWN, "Rogers Satellite", false,
                servingPlmn = "302720", simPlmn = "302720", simOperatorName = "ROGERS", legacyRadio = true
            )
        )
        // A blank serving PLMN never equals "home"
        assertEquals(
            UnknownNetworkVerdict.UNKNOWN,
            SatelliteClassification.unknownNetworkVerdict(SatelliteProvider.UNKNOWN, "SAT", false, servingPlmn = "", simPlmn = "")
        )
    }

    // ---------- Band check ----------

    private val terrestrialArfcn = 630_000 // about 3450 MHz (n78)
    private val lBandArfcn = 305_000

    @Test
    fun `terrestrial band is reported only for a name-only link in dedicated satellite spectrum`() {
        assertTrue(
            SatelliteClassification.shouldReportTerrestrialBand(
                terrestrialArfcn, SatelliteProvider.UNKNOWN, SatelliteConnectionType.GENERIC_NTN, false
            )
        )
        assertTrue(
            SatelliteClassification.shouldReportTerrestrialBand(
                terrestrialArfcn, SatelliteProvider.SKYLO, SatelliteConnectionType.SKYLO_NTN, false
            )
        )
    }

    @Test
    fun `direct-to-cell providers are on terrestrial spectrum by design`() {
        for (provider in SatelliteClassification.DIRECT_TO_CELL_PROVIDERS) {
            assertFalse(
                provider.name,
                SatelliteClassification.shouldReportTerrestrialBand(
                    terrestrialArfcn, provider, SatelliteConnectionType.GENERIC_NTN, false
                )
            )
        }
        assertFalse(
            SatelliteClassification.shouldReportTerrestrialBand(
                terrestrialArfcn, SatelliteProvider.UNKNOWN, SatelliteConnectionType.T_MOBILE_STARLINK, false
            )
        )
    }

    @Test
    fun `platform-confirmed sessions and NTN-band cells are not reported`() {
        assertFalse(
            SatelliteClassification.shouldReportTerrestrialBand(
                terrestrialArfcn, SatelliteProvider.UNKNOWN, SatelliteConnectionType.GENERIC_NTN, true
            )
        )
        assertFalse(
            SatelliteClassification.shouldReportTerrestrialBand(
                lBandArfcn, SatelliteProvider.UNKNOWN, SatelliteConnectionType.GENERIC_NTN, false
            )
        )
    }

    @Test
    fun `NTN ranges and the NR-ARFCN raster`() {
        val bands = SatelliteMonitor.Companion.NTNBands
        assertTrue(bands.isValidNtnArfcn(303_600))
        assertTrue(bands.isValidNtnArfcn(434_000))
        assertTrue(bands.isValidNtnArfcn(497_000))
        assertFalse(bands.isValidNtnArfcn(terrestrialArfcn))
        assertFalse(bands.isValidNtnArfcn(303_599))
        assertEquals("L-band (n253/n255)", bands.getNtnBandFromArfcn(lBandArfcn))
        assertNull(bands.getNtnBandFromArfcn(terrestrialArfcn))

        assertEquals(2170.0, SatelliteClassification.nrArfcnToMHz(434_000)!!, 1e-6)
        assertEquals(1518.0, SatelliteClassification.nrArfcnToMHz(303_600)!!, 1e-6)
        assertEquals(3000.0, SatelliteClassification.nrArfcnToMHz(600_000)!!, 1e-6)
        assertEquals(3500.01, SatelliteClassification.nrArfcnToMHz(633_334)!!, 1e-6)
        assertNull(SatelliteClassification.nrArfcnToMHz(-1))
    }

    @Test
    fun `the registration text is a flag source only when it carries the value`() {
        // Stock Android 11-13: readable, but no non-terrestrial value in it
        assertFalse(
            SatelliteClassification.regInfoStringHasNtnValue(
                "NetworkRegistrationInfo{ domain=PS transportType=WWAN registrationState=HOME accessNetworkTechnology=LTE }"
            )
        )
        assertTrue(SatelliteClassification.regInfoStringHasNtnValue("NetworkRegistrationInfo{ isNonTerrestrialNetwork=false }"))
        assertTrue(SatelliteClassification.regInfoStringHasNtnValue("NetworkRegistrationInfo{ isNonTerrestrialNetwork=true }"))
        assertTrue(SatelliteClassification.regInfoStringHasNtnValue("NetworkRegistrationInfo{ accessNetworkTechnology=NTN }"))
        // An explicit false is still not used to suppress names (detection only reads "true")
        assertFalse(SatelliteClassification.regInfoStringIndicatesNtn("isNonTerrestrialNetwork=false"))
    }
}
