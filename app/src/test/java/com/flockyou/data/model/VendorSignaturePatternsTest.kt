package com.flockyou.data.model

import com.flockyou.data.BlePattern
import com.flockyou.data.ProtectionPreset
import com.flockyou.detection.ImpactFactors
import com.flockyou.service.DetectionSettingsGate
import com.flockyou.testmode.TestModeClassifier
import com.flockyou.testmode.TestScenarioProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Smart glasses, non-Flock ALPR, enterprise camera and Amazon Sidewalk signatures.
 */
class VendorSignaturePatternsTest {

    // ==================== Helpers ====================

    private fun ssidType(ssid: String): DeviceType? = DetectionPatterns.matchSsidPattern(ssid)?.deviceType
    private fun bleNameType(name: String): DeviceType? = DetectionPatterns.matchBleNamePattern(name)?.deviceType
    private fun u16(v: Int): UUID = VendorBleSignatures.fromShort(v)
    private fun sig(uuids: List<UUID> = emptyList(), data: Map<Int, String> = emptyMap()) =
        VendorBleSignatures.match(uuids, data)

    // ==================== IEEE OUIs ====================

    private fun loadIeeeRegistry(): Map<String, String> {
        val file = listOf("src/main/assets/oui.csv", "app/src/main/assets/oui.csv").map(::File).first { it.exists() }
        val rx = Regex("^MA-L,([0-9A-F]{6}),(\"[^\"]*\"|[^,]*),")
        return file.readLines().mapNotNull { line ->
            rx.find(line)?.let { m -> m.groupValues[1] to m.groupValues[2].trim('"') }
        }.toMap()
    }

    @Test
    fun `every vendor OUI is an IEEE MA-L assignment of the named vendor`() {
        val registry = loadIeeeRegistry()
        // Registry organization-name fragment expected for each manufacturer label
        val expected = mapOf(
            "Hikvision" to "Hikvision", "EZVIZ (Hikvision)" to "Ezviz", "Dahua" to "Dahua",
            "Axis Communications" to "Axis Communications", "Verkada" to "Verkada",
            "Avigilon Alta (Motorola Solutions)" to "Avigilon", "Hanwha Vision (Wisenet)" to "(Hanwha Vision|SAMSUNG TECHWIN)",
            "Uniview" to "Uniview", "Tiandy" to "Tiandy", "Mobotix" to "Mobotix", "Vivotek" to "Vivotek",
            "Bosch Security Systems" to "Bosch Security", "Tattile" to "Tattile",
            "Adaptive Recognition (Carmen ANPR)" to "Adaptive Recognition", "Genetec (AutoVu)" to "Genetec Inc",
            "Neology" to "Neology", "Ubicquia" to "Ubicquia", "Motorola Solutions" to "MOTOROLA SOLUTIONS",
            "EssilorLuxottica (Ray-Ban / Oakley Meta)" to "Luxottica", "Meta Platforms" to "Meta Platforms",
            "Ring (Amazon)" to "Ring LLC", "Blink (Amazon)" to "Blink by Amazon",
            "FLIR" to "^\\W*FLIR Systems", "IRay (InfiRay)" to "IRay Technology Co\\., Ltd", "Avonic" to "Avonic", "Vaddio" to "Vaddio",
            "Lumens" to "Lumens Digital Optics", "ValueHD" to "ValueHD", "Minrray" to "Minrray",
            "Suprema" to "Suprema", "IDEMIA" to "IDEMIA", "Anviz" to "Anviz", "CloudWalk" to "CLOUDWALK", "Cognitec" to "Cognitec",
            "TrafficCast (BlueTOAD)" to "TrafficCast", "BLIP Systems (BlipTrack)" to "BLIP Systems", "Miovision" to "Miovision",
            "Wavetronix" to "Wavetronix", "NoTraffic" to "NoTraffic", "Image Sensing Systems (Autoscope)" to "Image Sensing Systems",
            "Iteris" to "Iteris", "Econolite" to "Econolite", "Carmanah Signs" to "Carmanah Signs"
        )
        for (p in detectionPatternsVendorMacPrefixes) {
            val org = registry[p.prefix.replace(":", "")]
            assertNotNull("${p.prefix} (${p.manufacturer}) is not in assets/oui.csv", org)
            val fragment = expected[p.manufacturer]
            assertNotNull("No expected registry name for ${p.manufacturer}", fragment)
            assertTrue(
                "${p.prefix}: registry says '$org', entry says ${p.manufacturer}",
                Regex(fragment!!, RegexOption.IGNORE_CASE).containsMatchIn(org!!)
            )
        }
    }

    @Test
    fun `no MAC prefix is listed twice`() {
        val dupes = DetectionPatterns.macPrefixes.groupBy { it.prefix.uppercase() }.filterValues { it.size > 1 }.keys
        assertTrue("Duplicate prefixes: $dupes", dupes.isEmpty())
    }

    @Test
    fun `vendor OUIs resolve to the right device type`() {
        assertEquals(DeviceType.CCTV_CAMERA, DetectionPatterns.matchMacPrefix("BC:AD:28:12:34:56")?.deviceType) // Hikvision
        assertEquals(DeviceType.CCTV_CAMERA, DetectionPatterns.matchMacPrefix("e0-50-8b-00-11-22")?.deviceType) // Dahua
        assertEquals(DeviceType.CCTV_CAMERA, DetectionPatterns.matchMacPrefix("AC:CC:8E:01:02:03")?.deviceType) // Axis
        assertEquals(DeviceType.CCTV_CAMERA, DetectionPatterns.matchMacPrefix("E0:A7:00:01:02:03")?.deviceType) // Verkada
        assertEquals(DeviceType.LICENSE_PLATE_READER, DetectionPatterns.matchMacPrefix("00:1D:4D:01:02:03")?.deviceType)
        assertEquals(DeviceType.LICENSE_PLATE_READER, DetectionPatterns.matchMacPrefix("0C:BF:15:01:02:03")?.deviceType)
        assertEquals(DeviceType.MOTOROLA_POLICE_TECH, DetectionPatterns.matchMacPrefix("4C:CC:34:01:02:03")?.deviceType)
        assertEquals(DeviceType.SMART_GLASSES, DetectionPatterns.matchMacPrefix("98:59:49:01:02:03")?.deviceType)
        assertEquals(DeviceType.RING_DOORBELL, DetectionPatterns.matchMacPrefix("90:48:6C:01:02:03")?.deviceType)
        // Curated entries keep precedence and unrelated vendors do not match
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, DetectionPatterns.matchMacPrefix("B4:1E:52:01:02:03")?.deviceType)
        assertNull(DetectionPatterns.matchMacPrefix("F0:18:98:01:02:03")) // Apple
    }

    // ==================== ALPR SSIDs / BLE names ====================

    @Test
    fun `non-Flock ALPR SSIDs match LICENSE_PLATE_READER`() {
        listOf(
            "AutoVu-SharpV-1A2B", "SharpV", "sharpv_042", "Genetec AutoVu", "Rekor", "Rekor-Scout-01",
            "ELSAG", "ELSAG_MPH900", "Vigilant-L5-0042", "ALPR_cam_3", "LPR-CAM-12"
        ).forEach { assertEquals(it, DeviceType.LICENSE_PLATE_READER, ssidType(it)) }
    }

    @Test
    fun `ALPR SSID patterns reject consumer look-alikes`() {
        listOf("Rekordbox", "Elsagio", "SharpVision Home", "Sharp TV", "AutovuxNet", "Rekorder")
            .forEach { assertFalse(it, ssidType(it) == DeviceType.LICENSE_PLATE_READER) }
    }

    @Test
    fun `non-Flock ALPR BLE names match and look-alikes do not`() {
        listOf("Vigilant L5", "vigilant-alpr-7", "AutoVu", "SharpV 0042", "Rekor Edge", "ELSAG-EOC")
            .forEach { assertEquals(it, DeviceType.LICENSE_PLATE_READER, bleNameType(it)) }
        listOf("Vigilant Home", "Rekordbox", "Elsa's iPhone", "Sharp Aquos")
            .forEach { assertFalse(it, bleNameType(it) == DeviceType.LICENSE_PLATE_READER) }
    }

    // ==================== Smart glasses ====================

    @Test
    fun `smart glasses BLE names match`() {
        listOf(
            "Ray-Ban Meta 0A1B", "RayBan Meta", "Ray-Ban Stories", "Oakley Meta HSTN", "Meta Ray-Ban Display",
            "Spectacles", "Spectacles 1A2B", "Vuzix Blade", "Vuzix M400"
        ).forEach { assertEquals(it, DeviceType.SMART_GLASSES, bleNameType(it)) }
    }

    @Test
    fun `smart glasses BLE names reject consumer look-alikes`() {
        listOf(
            "Ray-Ban Store", "Metal Detector", "Meta Quest 3", "Spectacles Shop", "SpectaclesCase",
            "Vuzix Z100", "Oakley Headphones", "Galaxy Buds"
        ).forEach { assertFalse(it, bleNameType(it) == DeviceType.SMART_GLASSES) }
    }

    @Test
    fun `glasses SIG signatures rank combined and vendor-specific matches above Meta-only`() {
        val lux = VendorBleSignatures.COMPANY_LUXOTTICA
        val combo = sig(listOf(u16(VendorBleSignatures.UUID16_META_TECHNOLOGIES)), mapOf(lux to "0100"))
        assertEquals("rayban_meta_combo", combo?.id)
        assertEquals("luxottica", sig(data = mapOf(lux to "01"))?.id)
        assertEquals("snap_spectacles", sig(listOf(u16(VendorBleSignatures.UUID16_SNAPCHAT)))?.id)
        assertEquals("snap_spectacles", sig(data = mapOf(VendorBleSignatures.COMPANY_SNAPCHAT to ""))?.id)
        val metaOnly = sig(data = mapOf(VendorBleSignatures.COMPANY_META_PLATFORMS to "00"))
        assertEquals("meta_device", metaOnly?.id)
        assertEquals(DeviceType.SMART_GLASSES, metaOnly?.deviceType)
        assertTrue(metaOnly!!.threatScore < combo!!.threatScore)
    }

    @Test
    fun `Meta company ID with the Meta service is the stronger glasses sign, a Quest ID is INFO`() {
        val fd5f = listOf(u16(VendorBleSignatures.UUID16_META_TECHNOLOGIES))
        val glasses = sig(fd5f, mapOf(VendorBleSignatures.COMPANY_META_PLATFORMS to "80"))!!
        assertEquals("meta_glasses", glasses.id)
        assertEquals(70, glasses.threatScore)
        // Near misses: either half alone
        assertEquals(45, sig(fd5f)!!.threatScore)
        assertEquals(45, sig(data = mapOf(VendorBleSignatures.COMPANY_META_PLATFORMS to "80"))!!.threatScore)
        // False alarm behind the change: a headset typed as camera glasses
        val quest = sig(data = mapOf(VendorBleSignatures.COMPANY_META_TECHNOLOGIES to "3132"))!!
        assertEquals("meta_quest", quest.id)
        assertEquals(ThreatLevel.INFO, scoreToThreatLevel(quest.threatScore))
        // Luxottica alone names the frame maker only
        assertEquals(45, sig(data = mapOf(VendorBleSignatures.COMPANY_LUXOTTICA to "01"))!!.threatScore)
    }

    @Test
    fun `Verkada Pass phones and Motorola door readers are LOW, other IDs of the makers win`() {
        assertEquals(35, sig(listOf(u16(VendorBleSignatures.UUID16_VERKADA_A)))!!.threatScore)
        assertEquals(50, sig(listOf(u16(VendorBleSignatures.UUID16_VERKADA_B)))!!.threatScore)
        assertEquals(50, sig(listOf(u16(VendorBleSignatures.UUID16_VERKADA_A), u16(VendorBleSignatures.UUID16_VERKADA_C)))!!.threatScore)

        val reader = sig(listOf(u16(VendorBleSignatures.UUID16_MOTOROLA_SOLUTIONS_A)))!!
        assertEquals("motorola_access_control", reader.id)
        assertEquals(DeviceType.CCTV_CAMERA, reader.deviceType)
        assertEquals(35, reader.threatScore)
        val radio = sig(data = mapOf(VendorBleSignatures.COMPANY_MOTOROLA_SOLUTIONS to "01"))!!
        assertEquals(DeviceType.MOTOROLA_POLICE_TECH, radio.deviceType)
        assertEquals(45, radio.threatScore)
        assertEquals(45, DetectionPatterns.matchMacPrefix("4C:CC:34:01:02:03")!!.threatScore)
    }

    @Test
    fun `Quest headset names are recognised, glasses names are not`() {
        for (name in listOf("Quest 3", "Quest 3S", "Meta Quest Pro", "Oculus Quest 2", " quest ")) {
            assertTrue(name, VendorBleSignatures.isMetaQuestName(name))
        }
        for (name in listOf(null, "", "Ray-Ban Meta 0A1B", "Questar", "My Quest 3", "Oakley Meta HSTN")) {
            assertFalse("$name", VendorBleSignatures.isMetaQuestName(name))
        }
    }

    @Test
    fun `SIG signatures ignore common consumer advertisers`() {
        assertNull(sig(data = mapOf(0x004C to "1219AABB")))  // Apple
        assertNull(sig(data = mapOf(0x0075 to "0042")))      // Samsung
        assertNull(sig(listOf(u16(0xFEAA))))                 // Eddystone
        // Same 16 bits outside the Bluetooth base UUID is not the member UUID
        assertNull(sig(listOf(UUID.fromString("0000fd5f-1234-5678-9abc-def012345678"))))
        assertNull(sig())
    }

    // ==================== Amazon Sidewalk ====================

    @Test
    fun `Sidewalk endpoint needs AMA UUID plus an Amazon Sidewalk frame`() {
        val ama = listOf(u16(VendorBleSignatures.UUID16_AMAZON_AMA))
        val amazon = VendorBleSignatures.COMPANY_AMAZON
        // sdk-sidewalk doc example: 0x0171 | 21 13 80 A001020304
        assertEquals(DeviceType.AMAZON_SIDEWALK, sig(ama, mapOf(amazon to "211380A001020304"))?.deviceType)
        assertEquals(DeviceType.AMAZON_SIDEWALK, sig(ama, mapOf(amazon to "63"))?.deviceType)
        assertNull(sig(ama))                                      // Alexa accessory without Sidewalk frame
        assertNull(sig(data = mapOf(amazon to "211380")))         // Amazon data without AMA UUID
        assertNull(sig(ama, mapOf(amazon to "8013")))             // app ID out of range
        assertNull(sig(ama, mapOf(amazon to "")))
    }

    @Test
    fun `Sidewalk DeviceTypeInfo describes a neighbourhood sensing mesh`() {
        val info = DetectionPatterns.getDeviceTypeInfo(DeviceType.AMAZON_SIDEWALK)
        assertTrue(info.fullDescription.contains("neighbourhood", ignoreCase = true))
        assertTrue(info.fullDescription.contains("Echo") && info.fullDescription.contains("Ring"))
        assertTrue(info.recommendations.isNotEmpty())
    }

    // ==================== Enterprise cameras ====================

    @Test
    fun `enterprise camera SIG identifiers map to CCTV_CAMERA`() {
        assertEquals(DeviceType.CCTV_CAMERA, sig(listOf(u16(VendorBleSignatures.UUID16_VERKADA_A)))?.deviceType)
        assertEquals(DeviceType.CCTV_CAMERA, sig(data = mapOf(VendorBleSignatures.COMPANY_HIKVISION to "01"))?.deviceType)
        assertEquals(DeviceType.CCTV_CAMERA, sig(data = mapOf(VendorBleSignatures.COMPANY_AXIS to "01"))?.deviceType)
        assertEquals(
            DeviceType.MOTOROLA_POLICE_TECH,
            sig(listOf(u16(VendorBleSignatures.UUID16_MOTOROLA_SOLUTIONS_B)))?.deviceType
        )
    }

    // ==================== Scoring, info, settings ====================

    @Test
    fun `smart glasses impact factor is in the recording tier`() {
        val f = ImpactFactors.get(DeviceType.SMART_GLASSES)
        assertTrue(DeviceType.SMART_GLASSES in ImpactFactors.coveredTypes())
        assertTrue("factor $f", f in 1.2..1.3)
        assertEquals(1.2, ImpactFactors.get(DeviceType.LICENSE_PLATE_READER), 0.0)
    }

    @Test
    fun `smart glasses has device info`() {
        val info = DetectionPatterns.getDeviceTypeInfo(DeviceType.SMART_GLASSES)
        assertEquals("Camera Smart Glasses", info.name)
        assertTrue(info.capabilities.isNotEmpty() && info.privacyConcerns.isNotEmpty() && info.recommendations.isNotEmpty())
    }

    @Test
    fun `settings gate maps new types to their BLE pattern toggles`() {
        assertEquals(BlePattern.SMART_GLASSES, DetectionSettingsGate.blePattern(DeviceType.SMART_GLASSES))
        assertEquals(BlePattern.OTHER_ALPR, DetectionSettingsGate.blePattern(DeviceType.LICENSE_PLATE_READER))
        assertTrue(BlePattern.SMART_GLASSES.defaultEnabled && BlePattern.OTHER_ALPR.defaultEnabled)
    }

    @Test
    fun `presets include the new BLE patterns`() {
        val essential = ProtectionPreset.ESSENTIAL.getEnabledBlePatterns()
        assertTrue(BlePattern.OTHER_ALPR in essential)
        assertFalse(BlePattern.SMART_GLASSES in essential)
        for (preset in listOf(ProtectionPreset.BALANCED, ProtectionPreset.PARANOID, ProtectionPreset.CUSTOM)) {
            val enabled = preset.getEnabledBlePatterns()
            assertTrue("$preset", BlePattern.OTHER_ALPR in enabled && BlePattern.SMART_GLASSES in enabled)
        }
    }

    // ==================== Test mode scenario ====================

    @Test
    fun `camera glasses scenario mocks classify as their declared device types`() {
        val data = TestScenarioProvider().getScenarioDataById("camera_glasses_alpr")
        assertEquals(2, data.wifiNetworks.size)
        assertEquals(3, data.bleDevices.size)
        for (n in data.wifiNetworks) {
            assertEquals(n.ssid, n.deviceType, TestModeClassifier.classifyWifi(n.ssid, n.bssid)?.deviceType)
        }
        for (d in data.bleDevices) {
            val data2 = if (d.manufacturerId != null && d.manufacturerData != null) mapOf(d.manufacturerId to d.manufacturerData) else emptyMap()
            assertEquals(d.name, d.deviceType, TestModeClassifier.classifyBle(d.name, d.serviceUuids, data2, d.macAddress)?.deviceType)
        }
    }
}
