package com.flockyou.ui

import com.flockyou.DeepLink
import com.flockyou.scanner.flipper.FlipperAlertManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyAlertDeepLinkTest {

    @Test
    fun `valid id maps to the deep link detection id extra`() {
        val id = "3f2b9c1e-7a4d-4e2b-9c11-0d5e6f7a8b9c"
        val extras = buildViewDetailsExtras(id)
        assertEquals(mapOf(FlipperAlertManager.EXTRA_DETECTION_ID to id), extras)
    }

    @Test
    fun `null id adds nothing`() {
        assertTrue(buildViewDetailsExtras(null).isEmpty())
    }

    @Test
    fun `blank and empty ids add nothing`() {
        assertTrue(buildViewDetailsExtras("").isEmpty())
        assertTrue(buildViewDetailsExtras("   ").isEmpty())
    }

    @Test
    fun `invalid ids add nothing`() {
        assertTrue(buildViewDetailsExtras("../../etc/passwd").isEmpty())
        assertTrue(buildViewDetailsExtras("id with spaces").isEmpty())
        assertTrue(buildViewDetailsExtras("a".repeat(129)).isEmpty())
    }

    @Test
    fun `produced extras parse to a detection deep link`() {
        val id = "detection_42"
        val extras = buildViewDetailsExtras(id)
        assertEquals(DeepLink.Detection(id), DeepLink.parse { key -> extras[key] })
    }

    @Test
    fun `no extras parse to no deep link`() {
        val extras = buildViewDetailsExtras(null)
        assertNull(DeepLink.parse { key -> extras[key] })
    }
}
