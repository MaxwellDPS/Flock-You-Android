package com.flockyou.shannon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Version strings and code names below are invented apart from the documented prefixes. */
class ShannonModemIdentityTest {

    @Test
    fun `g5400 baseband is an Exynos Modem 5400`() {
        assertEquals("5400", ShannonModemIdentity.modelFromBaseband("g5400x-000000-000000-B-0000000"))
        assertEquals("Exynos Modem 5400", ShannonModemIdentity.modemName("g5400x-000000-000000-B-0000000", null))
    }

    @Test
    fun `g5300 baseband is an Exynos Modem 5300`() {
        assertEquals("Exynos Modem 5300", ShannonModemIdentity.modemName("g5300y-111111-111111-B-1111111", null))
    }

    @Test
    fun `prefix match ignores case and surrounding space`() {
        assertEquals("5400", ShannonModemIdentity.modelFromBaseband("  G5400x-000000  "))
    }

    @Test
    fun `one version per SIM slot uses the first that names a modem`() {
        assertEquals("5400", ShannonModemIdentity.modelFromBaseband("g5400x-000000,g5400x-000000"))
        assertEquals("5300", ShannonModemIdentity.modelFromBaseband(" ,g5300y-111111"))
    }

    @Test
    fun `other basebands and empty values name no Shannon modem`() {
        assertNull(ShannonModemIdentity.modelFromBaseband(null))
        assertNull(ShannonModemIdentity.modelFromBaseband(""))
        assertNull(ShannonModemIdentity.modelFromBaseband("unknown"))
        assertNull(ShannonModemIdentity.modelFromBaseband("MPSS.XX.0.0-00000-INVENTED"))
        // The model number must directly follow the leading g
        assertNull(ShannonModemIdentity.modelFromBaseband("xg5400x-000000"))
        assertNull(ShannonModemIdentity.modelFromBaseband("g540"))
        assertNull(ShannonModemIdentity.modelFromBaseband("g6000x-000000"))
    }

    @Test
    fun `the driver or chip style names are not modem names`() {
        assertNull(ShannonModemIdentity.modelFromBaseband("s5400"))
        assertNull(ShannonModemIdentity.modelFromBaseband("s6000"))
    }

    @Test
    fun `device table is the fallback when the radio reports nothing`() {
        assertEquals("Exynos Modem 5300", ShannonModemIdentity.modemName(null, "husky"))
        assertEquals("Exynos Modem 5300", ShannonModemIdentity.modemName("", "shiba"))
        for (device in listOf("tokay", "caiman", "komodo", "comet")) {
            assertEquals(device, "Exynos Modem 5400", ShannonModemIdentity.modemName(null, device))
        }
        assertEquals("Exynos Modem 5400", ShannonModemIdentity.modemName(null, " Komodo "))
    }

    @Test
    fun `baseband version wins over the device table`() {
        assertEquals("Exynos Modem 5400", ShannonModemIdentity.modemName("g5400x-000000", "husky"))
    }

    @Test
    fun `unknown device and no baseband give no name`() {
        assertNull(ShannonModemIdentity.modemName(null, null))
        assertNull(ShannonModemIdentity.modemName("unknown", "inventedphone"))
    }
}
