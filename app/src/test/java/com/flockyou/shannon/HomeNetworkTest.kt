package com.flockyou.shannon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Network codes are the test ranges 001 and 999, and 901 (international). */
class HomeNetworkTest {

    @Test
    fun `a tower of the SIM's own or an equivalent home network matches`() {
        assertEquals(true, HomeNetwork.matches(setOf("00101"), listOf(setOf("00101"))))
        // MVNO or merged carrier: the host network is among the SIM's networks
        assertEquals(true, HomeNetwork.matches(setOf("99970"), listOf(setOf("00101", "99970"))))
        // a shared cell names several networks
        assertEquals(true, HomeNetwork.matches(setOf("99970", "00101"), listOf(setOf("00101"))))
    }

    @Test
    fun `a foreign tower does not match`() {
        assertEquals(false, HomeNetwork.matches(setOf("99970"), listOf(setOf("00101"))))
    }

    @Test
    fun `with two SIMs a tower of either is home, and one unread SIM leaves it unknown`() {
        assertEquals(true, HomeNetwork.matches(setOf("99970"), listOf(setOf("00101"), setOf("99970"))))
        assertEquals(false, HomeNetwork.matches(setOf("90170"), listOf(setOf("00101"), setOf("99970"))))
        assertNull(HomeNetwork.matches(setOf("90170"), listOf(setOf("00101"), emptySet())))
        assertEquals(true, HomeNetwork.matches(setOf("00101"), listOf(setOf("00101"), emptySet())))
    }

    @Test
    fun `nothing known gives no answer`() {
        assertNull(HomeNetwork.matches(emptySet(), listOf(setOf("00101"))))
        assertNull(HomeNetwork.matches(setOf("00101"), emptyList()))
    }

    @Test
    fun `an MNC read with two digits matches the same one with three`() {
        assertEquals(true, HomeNetwork.matches(setOf("001010"), listOf(setOf("00101"))))
        assertEquals(false, HomeNetwork.matches(setOf("001020"), listOf(setOf("00101"))))
    }

    @Test
    fun `only five or six digits are a network code`() {
        assertTrue(HomeNetwork.isPlmn("00101"))
        assertTrue(HomeNetwork.isPlmn("001010"))
        for (bad in listOf(null, "", "0010", "0010100", "00a01")) assertFalse("$bad", HomeNetwork.isPlmn(bad))
    }
}
