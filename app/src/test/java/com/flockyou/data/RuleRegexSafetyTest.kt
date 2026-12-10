package com.flockyou.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleRegexSafetyTest {

    @Test
    fun `ordinary patterns are accepted`() {
        assertNull(RuleRegexSafety.validateRegex("(?i)^flock[_-]?.*"))
        assertNull(RuleRegexSafety.validateRegex("^(axon|motorola)[0-9]+$"))
        assertNull(RuleRegexSafety.validateRegex("(ab)?c"))
    }

    @Test
    fun `nested quantifiers and backreferences are rejected`() {
        assertNotNull(RuleRegexSafety.validateRegex("(a+)+$"))
        assertNotNull(RuleRegexSafety.validateRegex("(a|aa)*b"))
        assertNotNull(RuleRegexSafety.validateRegex("(.*a){20}"))
        assertNotNull(RuleRegexSafety.validateRegex("(a)\\1"))
    }

    @Test
    fun `invalid and overlong patterns are rejected`() {
        assertNotNull(RuleRegexSafety.validateRegex("([unclosed"))
        assertNotNull(RuleRegexSafety.validateRegex("a".repeat(RuleRegexSafety.MAX_PATTERN_LENGTH + 1)))
    }

    @Test
    fun `step budget stops a catastrophic match`() {
        // Bypass validation on purpose: a stored rule from an older version
        val evil = Regex("(a+)+$")
        val start = System.nanoTime()
        assertFalse(RuleRegexSafety.containsMatch(evil, "a".repeat(40) + "!"))
        assertTrue("match must be abandoned quickly", System.nanoTime() - start < 5_000_000_000L)
    }

    @Test
    fun `bounded match still finds ordinary matches`() {
        assertTrue(RuleRegexSafety.containsMatch(Regex("(?i)flock"), "My-FLOCK-cam"))
        assertFalse(RuleRegexSafety.containsMatch(Regex("(?i)flock"), "home wifi"))
    }

    @Test
    fun `rule formats are validated per type`() {
        assertNull(RuleRegexSafety.validateRule(RuleType.MAC_PREFIX, "AA:BB:CC"))
        assertNotNull(RuleRegexSafety.validateRule(RuleType.MAC_PREFIX, "ZZ:BB"))
        assertNull(RuleRegexSafety.validateRule(RuleType.BLE_SERVICE_UUID, "fd5a"))
        assertNull(RuleRegexSafety.validateRule(RuleType.BLE_SERVICE_UUID, "0000fd5a-0000-1000-8000-00805f9b34fb"))
        assertNotNull(RuleRegexSafety.validateRule(RuleType.BLE_SERVICE_UUID, "--"))
        assertNotNull(RuleRegexSafety.validateRule(RuleType.RF_FREQUENCY_RANGE, "500-100"))
        assertNotNull(RuleRegexSafety.validateRule(RuleType.SSID_REGEX, ""))
    }
}
