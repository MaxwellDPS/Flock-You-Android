package com.flockyou.service

import com.flockyou.data.CustomRule
import com.flockyou.data.RuleType
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class CustomRuleMatcherTest {

    private fun rule(type: RuleType, pattern: String, enabled: Boolean = true, score: Int = 80) = CustomRule(
        id = UUID.randomUUID().toString(), name = "r", pattern = pattern, type = type,
        deviceType = DeviceType.POLICE_VEHICLE, threatScore = score, enabled = enabled
    )

    @Test
    fun `ssid regex rule matches and builds a detection`() {
        val m = CustomRuleMatcher(listOf(rule(RuleType.SSID_REGEX, "(?i)^unit[0-9]+")))
        val d = m.matchWifi("UNIT42", "aa:bb:cc:dd:ee:ff", -55, null, null)
        assertNotNull(d)
        assertEquals(DetectionProtocol.WIFI, d!!.protocol)
        assertEquals(DetectionMethod.SSID_PATTERN, d.detectionMethod)
        assertEquals(DeviceType.POLICE_VEHICLE, d.deviceType)
        assertEquals(80, d.threatScore)
        assertEquals(ThreatLevel.HIGH, d.threatLevel)
        assertTrue(d.matchedPatterns!!.contains(DetectionSettingsGate.CUSTOM_RULE_MARKER))
        assertNull(m.matchWifi("home", "aa:bb:cc:dd:ee:ff", -55, null, null))
    }

    @Test
    fun `mac prefix rule matches wifi and ble regardless of case or separator`() {
        val m = CustomRuleMatcher(listOf(rule(RuleType.MAC_PREFIX, "aa:bb:cc")))
        assertNotNull(m.matchWifi("", "AA-BB-CC-00-11-22", -60, null, null))
        assertNotNull(m.matchBle("aa:bb:cc:00:11:22", null, -60, emptyList(), null, null))
        assertNull(m.matchBle("aa:bb:cd:00:11:22", null, -60, emptyList(), null, null))
    }

    @Test
    fun `ble name and short service uuid rules match`() {
        val m = CustomRuleMatcher(listOf(
            rule(RuleType.BLE_NAME_REGEX, "^Cam-"),
            rule(RuleType.BLE_SERVICE_UUID, "FD5A")
        ))
        assertEquals(DetectionMethod.BLE_DEVICE_NAME,
            m.matchBle("00:00:00:00:00:01", "Cam-7", -60, emptyList(), null, null)!!.detectionMethod)
        val uuid = UUID.fromString("0000fd5a-0000-1000-8000-00805f9b34fb")
        assertEquals(DetectionMethod.BLE_SERVICE_UUID,
            m.matchBle("00:00:00:00:00:01", null, -60, listOf(uuid), null, null)!!.detectionMethod)
    }

    @Test
    fun `disabled, unsafe and unevaluated rules are skipped`() {
        val m = CustomRuleMatcher(listOf(
            rule(RuleType.SSID_REGEX, "x", enabled = false),
            rule(RuleType.SSID_REGEX, "(a+)+$"),
            rule(RuleType.CELLULAR_MCC_MNC, "310-*")
        ))
        assertTrue(m.isEmpty)
        assertNull(m.matchWifi("x", "00:00:00:00:00:00", -50, null, null))
    }
}
