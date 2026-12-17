package com.flockyou.adsb.source

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.xmlpull.v1.XmlPullParser
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The receiver opens only the sticks in res/xml/adsb_device_filter.xml, and that list must be
 * the cited source: the known_devices[] table of the vendored librtlsdr. Paths are relative to
 * the app module, Gradle's working directory for unit tests.
 */
class RtlSdrDeviceFilterTest {

    private val filterXml = File("src/main/res/xml/adsb_device_filter.xml")
    private val librtlsdr = File("src/main/cpp/third_party/rtl-sdr/src/librtlsdr.c")

    private fun idsInFilterXml(): List<UsbId> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(filterXml)
        val nodes = doc.getElementsByTagName("usb-device")
        return (0 until nodes.length).map { i ->
            val e = nodes.item(i) as Element
            UsbId(
                RtlSdrDeviceFilter.parseId(e.getAttribute("vendor-id"))!!,
                RtlSdrDeviceFilter.parseId(e.getAttribute("product-id"))!!
            )
        }
    }

    private fun idsInLibrtlsdr(): Set<UsbId> {
        val text = librtlsdr.readText()
        val table = text.substringAfter("static rtlsdr_dongle_t known_devices[] = {").substringBefore("};")
        return Regex("""\{\s*0x([0-9a-fA-F]{4}),\s*0x([0-9a-fA-F]{4}),\s*"""")
            .findAll(table)
            .map { UsbId(it.groupValues[1].toInt(16), it.groupValues[2].toInt(16)) }
            .toSet()
    }

    @Test
    fun `the filter is exactly librtlsdr's table of known sticks`() {
        val fromLibrary = idsInLibrtlsdr()
        assertTrue("table not found in ${librtlsdr.path}", fromLibrary.size > 30)
        val fromFilter = idsInFilterXml()
        assertEquals("duplicate entries in the filter", fromFilter.size, fromFilter.toSet().size)
        assertEquals(fromLibrary, fromFilter.toSet())
    }

    @Test
    fun `the common RTL2832U sticks match, other USB devices do not`() {
        val filter = RtlSdrDeviceFilter(idsInFilterXml().toSet())
        assertTrue(filter.matches(0x0bda, 0x2838)) // most RTL-SDR sticks (and RTL-SDR Blog V3 / V4)
        assertTrue(filter.matches(0x0bda, 0x2832))
        assertFalse(filter.matches(0x0483, 0x5740)) // Flipper Zero
        assertFalse(filter.matches(0x303a, 0x1001)) // ESP32 USB Serial/JTAG
        assertFalse(filter.matches(0x0bda, 0x8153)) // Realtek USB Ethernet: same vendor, not a stick
        assertFalse(filter.matches(0x1d50, 0x6089)) // HackRF One
    }

    @Test
    fun `ids parse as hex with 0x or decimal, nothing else`() {
        assertEquals(0x0bda, RtlSdrDeviceFilter.parseId("0x0bda"))
        assertEquals(0x0bda, RtlSdrDeviceFilter.parseId(" 0X0BDA "))
        assertEquals(3034, RtlSdrDeviceFilter.parseId("3034"))
        assertNull(RtlSdrDeviceFilter.parseId(null))
        assertNull(RtlSdrDeviceFilter.parseId(""))
        assertNull(RtlSdrDeviceFilter.parseId("bda"))
        assertNull(RtlSdrDeviceFilter.parseId("0x10000"))
        assertNull(RtlSdrDeviceFilter.parseId("-1"))
    }

    @Test
    fun `parse reads usb-device entries from the resource parser`() {
        val parser = mockk<XmlPullParser>()
        every { parser.eventType } returns XmlPullParser.START_DOCUMENT
        every { parser.next() } returnsMany listOf(
            XmlPullParser.START_TAG, // resources
            XmlPullParser.START_TAG, XmlPullParser.END_TAG, // 0bda:2838
            XmlPullParser.START_TAG, XmlPullParser.END_TAG, // product id missing: skipped
            XmlPullParser.START_TAG, XmlPullParser.END_TAG, // decimal ids
            XmlPullParser.END_TAG,
            XmlPullParser.END_DOCUMENT
        )
        every { parser.name } returnsMany listOf("resources", "usb-device", "usb-device", "usb-device")
        every { parser.getAttributeValue(null, "vendor-id") } returnsMany listOf("0x0bda", "0x0bda", "3034")
        every { parser.getAttributeValue(null, "product-id") } returnsMany listOf("0x2838", null, "10290")
        val filter = RtlSdrDeviceFilter.parse(parser)
        assertEquals(setOf(UsbId(0x0bda, 0x2838), UsbId(0x0bda, 0x2832)), filter.ids)
        assertEquals("0bda:2838", UsbId(0x0bda, 0x2838).toString())
    }
}
