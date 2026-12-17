package com.flockyou.service

import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Information-element parsing and the rules built on it ([WifiInformationElements],
 * [WifiIeCameraRules], [WifiIeTwinRules]). Element bytes are built here the way an access
 * point sends them; names and addresses are made up except the registry values under test.
 */
class WifiInformationElementsTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** One WPS attribute: 2-byte type, 2-byte length, value. */
    private fun attr(type: Int, value: ByteArray) =
        bytes(type shr 8, type and 0xFF, value.size shr 8, value.size and 0xFF) + value

    private fun attr(type: Int, value: String) = attr(type, value.toByteArray(Charsets.UTF_8))

    /** Vendor-specific element body: OUI, vendor type, payload. */
    private fun vendor(o1: Int, o2: Int, o3: Int, type: Int, payload: ByteArray = ByteArray(0)) =
        RawInformationElement(WifiInformationElements.EID_VENDOR_SPECIFIC, 0, bytes(o1, o2, o3, type) + payload)

    private fun wps(vararg attributes: ByteArray) =
        vendor(0x00, 0x50, 0xF2, WifiInformationElements.WPS_VENDOR_TYPE, attributes.fold(ByteArray(0)) { a, b -> a + b })

    /** Primary device type: category, WFA OUI + type, sub-category. */
    private fun deviceType(category: Int, sub: Int, wfa: Boolean = true) = attr(
        WifiInformationElements.ATTR_PRIMARY_DEVICE_TYPE,
        bytes(category shr 8, category and 0xFF, 0x00, 0x50, if (wfa) 0xF2 else 0x00, 0x04, sub shr 8, sub and 0xFF)
    )

    private val ht = RawInformationElement(WifiInformationElements.EID_HT_CAPABILITIES, 0, ByteArray(26))
    private val vht = RawInformationElement(WifiInformationElements.EID_VHT_CAPABILITIES, 0, ByteArray(12))
    private val he = RawInformationElement(
        WifiInformationElements.EID_EXTENSION, WifiInformationElements.EID_EXT_HE_CAPABILITIES, ByteArray(20)
    )

    // ==================== Parser ====================

    @Test
    fun `nothing readable gives no profile`() {
        assertNull(WifiInformationElements.profile(emptyList()))
        // SSID and supported-rates elements only
        assertNull(WifiInformationElements.profile(listOf(RawInformationElement(0, 0, ByteArray(4)), RawInformationElement(1, 0, ByteArray(8)))))
        // Vendor element too short to carry an OUI and type
        assertNull(WifiInformationElements.profile(listOf(RawInformationElement(221, 0, bytes(0x00, 0x50)))))
    }

    @Test
    fun `wps strings, device type, chipset and radio generations are read`() {
        val profile = WifiInformationElements.profile(
            listOf(
                ht, vht, he,
                vendor(0x00, 0x50, 0xF2, 2),                 // WMM: Microsoft OUI, not a chipset
                vendor(0x50, 0x6F, 0x9A, 9),                 // Wi-Fi Alliance P2P: not a chipset
                vendor(0x00, 0x10, 0x18, 2),                 // some chipset vendor element
                wps(
                    attr(WifiInformationElements.ATTR_MANUFACTURER, "Acme Networks"),
                    attr(WifiInformationElements.ATTR_MODEL_NAME, "AX-Router"),
                    attr(WifiInformationElements.ATTR_MODEL_NUMBER, "R7"),
                    attr(WifiInformationElements.ATTR_DEVICE_NAME, "Living room"),
                    deviceType(6, 1)
                )
            )
        )!!
        assertTrue(profile.ht && profile.vht && profile.he)
        assertEquals(setOf("00:10:18"), profile.chipsetOuis)
        assertEquals(setOf("00:50:F2/2", "50:6F:9A/9", "00:10:18/2", "00:50:F2/4"), profile.vendorElements)
        assertEquals(WpsInfo("Acme Networks", "AX-Router", "R7", "Living room", 6, 1), profile.wps)
    }

    @Test
    fun `an extension element that is not HE capabilities is not HE`() {
        val profile = WifiInformationElements.profile(listOf(ht, RawInformationElement(255, 36, ByteArray(8))))!!
        assertTrue(profile.ht)
        assertFalse(profile.he)
    }

    @Test
    fun `truncated or hostile wps content is cut, cleaned and never throws`() {
        // Length field runs past the end of the element: that attribute and the rest are dropped
        val truncated = WifiInformationElements.profile(
            listOf(wps(attr(WifiInformationElements.ATTR_MANUFACTURER, "Acme"), bytes(0x10, 0x23, 0x00, 0x40, 0x41)))
        )!!
        assertEquals(WpsInfo(manufacturer = "Acme"), truncated.wps)

        val hostile = WifiInformationElements.profile(
            listOf(
                wps(
                    attr(WifiInformationElements.ATTR_DEVICE_NAME, "a,b\u0007c" + "x".repeat(300)),
                    attr(WifiInformationElements.ATTR_MODEL_NAME, " "),
                    // Device type under a vendor's own OUI: category is not the WFA's
                    deviceType(WifiInformationElements.CATEGORY_CAMERA, 2, wfa = false)
                )
            )
        )!!
        val name = hostile.wps!!.deviceName!!
        assertTrue(name.length <= WifiInformationElements.MAX_STRING_CHARS)
        assertFalse(name.contains(','))
        assertFalse(name.any { it.isISOControl() })
        assertNull("a blank string is no string", hostile.wps!!.modelName)
        assertNull(hostile.wps!!.deviceCategory)

        // A WPS element with nothing readable is no WPS information
        assertNull(WifiInformationElements.profile(listOf(wps(attr(0x104A, bytes(0x10)))))!!.wps)
    }

    @Test
    fun `vendor elements of one frame are bounded`() {
        val many = (0 until 200).map { vendor(0x02, it, 0x01, 1) }
        val profile = WifiInformationElements.profile(many)!!
        assertEquals(WifiInformationElements.MAX_VENDOR_ELEMENTS, profile.vendorElements.size)
    }

    // ==================== Camera ====================

    private fun profileOf(vararg attributes: ByteArray) = WifiInformationElements.profile(listOf(wps(*attributes)))

    @Test
    fun `wps camera category is a declared camera, MEDIUM`() {
        val e = WifiIeCameraRules.evidence(profileOf(deviceType(WifiInformationElements.CATEGORY_CAMERA, 2)))!!
        assertTrue(e.declared)
        assertEquals(AnomalyConfidence.MEDIUM, e.confidence)
        assertEquals(WifiIeCameraRules.DECLARED_SCORE, e.threatScore)
        assertTrue(e.threatScore in 50..69)
        assertEquals("Access point identifies itself as a camera", WifiIeCameraRules.description(e))
    }

    @Test
    fun `camera word in a wps string is a declared camera, other words are not`() {
        for (text in listOf("IP Camera", "IPCAM", "ipc-365", "WebCam Pro", "Mini CCTV")) {
            val e = WifiIeCameraRules.evidence(profileOf(attr(WifiInformationElements.ATTR_MODEL_NAME, text)))
            assertNotNull(text, e)
            assertTrue(text, e!!.declared)
        }
        for (text in listOf("Cambridge Audio", "Wireless Router", "NVR-8", "Epic Campus AP", "Webcast Box")) {
            assertNull(text, WifiIeCameraRules.evidence(profileOf(attr(WifiInformationElements.ATTR_MODEL_NAME, text))))
        }
    }

    @Test
    fun `photo camera and maker-only evidence stay LOW`() {
        val still = WifiIeCameraRules.evidence(
            profileOf(deviceType(WifiInformationElements.CATEGORY_CAMERA, WifiInformationElements.SUBCATEGORY_DIGITAL_STILL_CAMERA))
        )!!
        assertFalse(still.declared)
        assertTrue(still.stillCamera)
        assertEquals(AnomalyConfidence.LOW, still.confidence)

        val maker = WifiIeCameraRules.evidence(profileOf(attr(WifiInformationElements.ATTR_MANUFACTURER, "Reolink Innovation")))!!
        assertFalse(maker.declared)
        assertEquals(AnomalyConfidence.LOW, maker.confidence)
        assertEquals(WifiIeCameraRules.WEAK_SCORE, maker.threatScore)
        assertTrue(maker.factors.any { it.contains("recorders and doorbells") })
        assertTrue(WifiIeCameraRules.technicalDetails(maker).contains("does not show that anyone is being recorded"))
    }

    @Test
    fun `vendor element registered to a camera maker is maker-only evidence`() {
        val oui = RogueWifiMonitor.HIDDEN_CAMERA_OUIS.first()
        val o = oui.split(":").map { it.toInt(16) }
        val e = WifiIeCameraRules.evidence(WifiInformationElements.profile(listOf(vendor(o[0], o[1], o[2], 1))))!!
        assertFalse(e.declared)
        assertEquals(oui, e.makerElementOui)
        // Chipset and alliance elements alone say nothing about cameras
        assertNull(WifiIeCameraRules.evidence(WifiInformationElements.profile(listOf(ht, vendor(0x00, 0x50, 0xF2, 2)))))
        assertNull(WifiIeCameraRules.evidence(null))
    }

    // ==================== Same-name comparison ====================

    private fun ap(manufacturer: String? = null, model: String? = null, chipset: Set<String> = emptySet(),
                   ht: Boolean = true, vht: Boolean = false, he: Boolean = false) = WifiIeProfile(
        chipsetOuis = chipset,
        wps = if (manufacturer == null && model == null) null else WpsInfo(manufacturer = manufacturer, modelName = model),
        ht = ht, vht = vht, he = he
    )

    @Test
    fun `nothing in common is not comparable and never a difference`() {
        assertFalse(WifiIeTwinRules.compare(null, ap("Acme")).comparable)
        val c = WifiIeTwinRules.compare(
            ap("Acme", ht = false), WifiIeProfile(chipsetOuis = setOf("00:10:18"))
        )
        assertFalse(c.comparable)
        assertFalse(c.differentHardware)
        assertFalse(c.sameHardware)
    }

    @Test
    fun `matching profiles are the same hardware`() {
        val c = WifiIeTwinRules.compare(
            ap("Acme", "AX-Router", setOf("00:10:18"), vht = true), ap("ACME", "ax-router", setOf("00:10:18", "00:90:4C"), vht = true)
        )
        assertTrue(c.sameHardware)
        assertFalse(c.manufacturerDiffers)
    }

    @Test
    fun `another manufacturer is the difference that counts, a newer model is only listed`() {
        val other = WifiIeTwinRules.compare(ap("Acme", "AX-Router"), ap("Pineapple Labs", "AX-Router"))
        assertTrue(other.differentHardware)
        assertTrue(other.manufacturerDiffers)
        assertTrue(other.differences.single().contains("Acme / Pineapple Labs"))

        val newer = WifiIeTwinRules.compare(
            ap("Acme", "N-Router", setOf("00:10:18")), ap("Acme", "AX-Router", setOf("00:03:7F"), vht = true, he = true)
        )
        assertTrue(newer.differentHardware)
        assertFalse(newer.manufacturerDiffers)
        assertEquals(3, newer.differences.size)
        assertTrue(newer.differences.any { it.contains("n / n+ac+ax") })
    }
}
