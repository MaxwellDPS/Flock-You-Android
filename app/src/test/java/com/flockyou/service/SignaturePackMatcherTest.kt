package com.flockyou.service

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.sigpack.InstalledPack
import com.flockyou.data.sigpack.PackParseResult
import com.flockyou.data.sigpack.PackVerification
import com.flockyou.data.sigpack.SignaturePack
import com.flockyou.data.sigpack.SignaturePackCodec
import com.flockyou.data.sigpack.SignaturePackLimits
import com.flockyou.data.sigpack.SignaturePackPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SignaturePackMatcherTest {

    private fun pack(id: String, name: String, entries: String): SignaturePack {
        val json = """{"id":"$id","name":"$name","version":7,"author":"T","created":"2026-12-10","entries":[$entries]}"""
        val result = SignaturePackCodec.parse(json.toByteArray(), 1)
        assertTrue((result as? PackParseResult.Error)?.message ?: "", result is PackParseResult.Ok)
        return (result as PackParseResult.Ok).parsed.pack
    }

    private val demo = pack("org.test.demo", "Demo", listOf(
        """{"type":"ssid_regex","pattern":"(?i)^unit[0-9]+$","name":"Unit hotspot","deviceType":"POLICE_VEHICLE","threatScore":95}""",
        """{"type":"ble_name_regex","pattern":"(?i)^tag-[0-9a-f]{4}$","name":"Tag","deviceType":"GENERIC_BLE_TRACKER","threatLevel":"HIGH"}""",
        """{"type":"mac_oui","pattern":"02:53:50","name":"Prefix","deviceType":"UNKNOWN_SURVEILLANCE","threatScore":40}""",
        """{"type":"ble_service_uuid","pattern":"b54e3fd3-b983-4c96-8608-3e74a2d7df72","name":"Service","deviceType":"DRONE"}""",
        """{"type":"ble_company_id","pattern":"0xFFF0","name":"Maker","deviceType":"BODY_CAMERA","threatScore":60}"""
    ).joinToString(","))

    private fun matcher(verified: Boolean = true, vararg packs: SignaturePack = arrayOf(demo)) =
        SignaturePackMatcher(packs.map { SignaturePackMatcher.Source(it, verified) })

    @Test
    fun `ssid entry matches and cites the pack`() {
        val d = matcher().matchWifi("UNIT42", "aa:bb:cc:dd:ee:ff", -55, 1.0, 2.0)
        assertNotNull(d)
        assertEquals(DetectionProtocol.WIFI, d!!.protocol)
        assertEquals(DetectionMethod.SSID_PATTERN, d.detectionMethod)
        assertEquals(DeviceType.POLICE_VEHICLE, d.deviceType)
        assertEquals(95, d.threatScore)
        assertEquals(ThreatLevel.CRITICAL, d.threatLevel)
        assertEquals(1.0, d.latitude!!, 0.0)
        val cited = d.matchedPatterns!!
        assertTrue(cited, cited.contains(SignaturePackMatcher.PACK_MARKER))
        assertTrue(cited, cited.contains("Demo v7 (verified): Unit hotspot"))
        // A pack detection is not a user custom rule: the user's pattern toggles still apply to it
        assertFalse(cited.contains(DetectionSettingsGate.CUSTOM_RULE_MARKER))
        assertNull(matcher().matchWifi("home", "aa:bb:cc:dd:ee:ff", -55, null, null))
    }

    @Test
    fun `mac prefix entry matches wifi and ble`() {
        assertEquals(DetectionMethod.MAC_PREFIX, matcher().matchWifi("", "02-53-50-00-11-22", -60, null, null)!!.detectionMethod)
        assertEquals(DetectionProtocol.BLUETOOTH_LE,
            matcher().matchBle("02:53:50:AA:BB:CC", null, -60, emptyList(), emptyList(), null, null)!!.protocol)
        assertNull(matcher().matchBle("02:53:51:AA:BB:CC", null, -60, emptyList(), emptyList(), null, null))
    }

    @Test
    fun `ble name, service uuid and company id entries match`() {
        val m = matcher()
        val byName = m.matchBle("11:22:33:44:55:66", "TAG-00ff", -70, emptyList(), emptyList(), null, null)!!
        assertEquals(DetectionMethod.BLE_DEVICE_NAME, byName.detectionMethod)
        assertEquals(80, byName.threatScore)

        val uuid = UUID.fromString("b54e3fd3-b983-4c96-8608-3e74a2d7df72")
        val byUuid = m.matchBle("11:22:33:44:55:66", null, -70, listOf(uuid), emptyList(), null, null)!!
        assertEquals(DetectionMethod.BLE_SERVICE_UUID, byUuid.detectionMethod)
        assertEquals(DeviceType.DRONE, byUuid.deviceType)

        val byCompany = m.matchBle("11:22:33:44:55:66", "whatever", -70, emptyList(), listOf(0x0001, 0xFFF0), null, null)!!
        assertEquals(DeviceType.BODY_CAMERA, byCompany.deviceType)
        assertEquals(60, byCompany.threatScore)
        assertTrue(byCompany.matchedPatterns!!.contains("company ID 0xFFF0"))

        assertNull(m.matchBle("11:22:33:44:55:66", "phone", -70, listOf(UUID.randomUUID()), listOf(0x0001), null, null))
    }

    @Test
    fun `unverified pack is labelled and capped below critical`() {
        val d = matcher(verified = false).matchWifi("unit1", "aa:bb:cc:dd:ee:ff", -55, null, null)!!
        assertEquals(SignaturePackLimits.MAX_UNVERIFIED_SCORE, d.threatScore)
        assertEquals(ThreatLevel.HIGH, d.threatLevel)
        assertTrue(d.matchedPatterns!!.contains("(unverified)"))
        // Scores under the cap are untouched
        assertEquals(40, matcher(verified = false).matchWifi("", "02:53:50:00:00:01", -55, null, null)!!.threatScore)
    }

    @Test
    fun `verified packs are consulted before unverified ones`() {
        val unverified = pack("aaa.first-by-id", "Loose", """{"type":"ssid_regex","pattern":"^unit","deviceType":"DRONE","threatScore":10}""")
        val m = SignaturePackMatcher(listOf(
            SignaturePackMatcher.Source(unverified, verified = false),
            SignaturePackMatcher.Source(demo, verified = true)
        ))
        assertEquals(DeviceType.POLICE_VEHICLE, m.matchWifi("unit9", "aa:bb:cc:dd:ee:ff", -55, null, null)!!.deviceType)
    }

    @Test
    fun `only active packs are compiled`() {
        fun installed(verification: PackVerification, enabled: Boolean, acknowledged: Boolean) =
            InstalledPack(demo, verification, emptyList(), "hash", enabled, acknowledged)
        val verified = PackVerification.Verified("K", "f")

        assertFalse(SignaturePackMatcher.fromInstalled(listOf(installed(verified, enabled = true, acknowledged = false))).isEmpty)
        assertTrue(SignaturePackMatcher.fromInstalled(listOf(installed(verified, enabled = false, acknowledged = false))).isEmpty)
        // Unverified: only after the explicit acknowledgement
        assertTrue(SignaturePackMatcher.fromInstalled(listOf(installed(PackVerification.Unsigned, true, acknowledged = false))).isEmpty)
        assertFalse(SignaturePackMatcher.fromInstalled(listOf(installed(PackVerification.Unsigned, true, acknowledged = true))).isEmpty)
        assertTrue(SignaturePackMatcher.fromInstalled(listOf(installed(PackVerification.UntrustedKey("k"), true, acknowledged = false))).isEmpty)
        // A bad signature is never active, whatever the flags say
        assertTrue(SignaturePackMatcher.fromInstalled(listOf(installed(PackVerification.Invalid("x"), true, acknowledged = true))).isEmpty)
        assertFalse(SignaturePackPolicy.isActive(true, verified, acknowledged = true, compatible = false))
    }

    @Test
    fun `entries over the global caps are left out`() {
        val packs = (0 until 3).map { p ->
            pack("org.test.big$p", "Big$p", (0 until SignaturePackLimits.MAX_REGEX_ENTRIES).joinToString(",") {
                """{"type":"ssid_regex","pattern":"^big$p-$it-","deviceType":"DRONE"}"""
            })
        }
        val m = matcher(true, *packs.toTypedArray())
        assertEquals(SignaturePackLimits.MAX_ACTIVE_REGEX_ENTRIES, m.entryCount)
        assertEquals(3 * SignaturePackLimits.MAX_REGEX_ENTRIES - SignaturePackLimits.MAX_ACTIVE_REGEX_ENTRIES, m.droppedEntries)
        assertNotNull(m.matchWifi("big0-0-x", "aa:bb:cc:dd:ee:ff", -50, null, null))
        assertNull(m.matchWifi("big2-199-x", "aa:bb:cc:dd:ee:ff", -50, null, null))
    }

    @Test
    fun `empty matcher matches nothing`() {
        val m = SignaturePackMatcher(emptyList())
        assertTrue(m.isEmpty)
        assertNull(m.matchWifi("unit1", "aa:bb:cc:dd:ee:ff", -50, null, null))
        assertNull(m.matchBle("aa:bb:cc:dd:ee:ff", "tag-0000", -50, emptyList(), listOf(0xFFF0), null, null))
    }
}
