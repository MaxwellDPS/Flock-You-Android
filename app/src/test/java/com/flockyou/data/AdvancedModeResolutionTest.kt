package com.flockyou.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvancedModeResolutionTest {

    private val values = listOf(null, false, true)

    @Test
    fun `unified value wins over legacy keys in both directions`() {
        for (legacyAdvanced in values) {
            for (legacyShow in values) {
                assertTrue(resolveAdvancedMode(true, legacyAdvanced, legacyShow))
                assertFalse(resolveAdvancedMode(false, legacyAdvanced, legacyShow))
            }
        }
    }

    @Test
    fun `legacy advanced mode alone migrates to advanced`() {
        assertTrue(resolveAdvancedMode(null, true, null))
        assertTrue(resolveAdvancedMode(null, true, false))
    }

    @Test
    fun `legacy show advanced alone migrates to advanced`() {
        assertTrue(resolveAdvancedMode(null, null, true))
        assertTrue(resolveAdvancedMode(null, false, true))
    }

    @Test
    fun `both legacy keys on gives advanced`() {
        assertTrue(resolveAdvancedMode(null, true, true))
    }

    @Test
    fun `nothing set or legacy off gives simple mode`() {
        assertFalse(resolveAdvancedMode(null, null, null))
        assertFalse(resolveAdvancedMode(null, false, null))
        assertFalse(resolveAdvancedMode(null, null, false))
        assertFalse(resolveAdvancedMode(null, false, false))
    }
}
