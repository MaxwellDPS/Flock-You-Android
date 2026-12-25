package com.flockyou.ui.screens

import com.flockyou.testmode.TestModeConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TestModeBannerTest {

    @Test
    fun `the Home banner needs test mode and its own switch on`() {
        assertTrue(showsTestModeBanner(TestModeConfig(enabled = true, showTestModeBanner = true)))
        assertFalse(showsTestModeBanner(TestModeConfig(enabled = true, showTestModeBanner = false)))
        assertFalse(showsTestModeBanner(TestModeConfig(enabled = false, showTestModeBanner = true)))
    }
}
