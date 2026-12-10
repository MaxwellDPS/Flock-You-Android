package com.flockyou.baseline

import com.flockyou.baseline.BaselineTestData.ble
import com.flockyou.baseline.BaselineTestData.other
import com.flockyou.baseline.BaselineTestData.wifi
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineIdentityTest {

    @Test
    fun `wifi identity is the BSSID, case and separator insensitive`() {
        val a = BaselineIdentity.of(wifi(bssid = "aa-bb-cc-dd-ee-ff"))!!
        val b = BaselineIdentity.of(wifi(bssid = "AA:BB:CC:DD:EE:FF", ssid = "Other name"))!!
        assertEquals(IdentityKind.WIFI, a.kind)
        assertEquals(a.keys, b.keys)
        assertEquals("Ring-Doorbell", a.label)
    }

    @Test
    fun `different BSSID with the same SSID is a different identity`() {
        val a = BaselineIdentity.of(wifi(bssid = "00:11:22:33:44:55"))!!
        val twin = BaselineIdentity.of(wifi(bssid = "00:11:22:33:44:56"))!!
        assertNotEquals(a.keys, twin.keys)
    }

    @Test
    fun `wifi without a BSSID has no identity, the SSID alone is never one`() {
        assertNull(BaselineIdentity.of(wifi(bssid = null, ssid = "xfinitywifi")))
    }

    @Test
    fun `an anomaly id stored in the MAC column is not an identity`() {
        assertNull(BaselineIdentity.of(wifi(bssid = "wifi-anomaly-1736900000-42")))
        assertNull(BaselineIdentity.validMac("0f3a9c2e-1111-2222-3333-444455556666"))
        assertEquals("AA:BB:CC:DD:EE:FF", BaselineIdentity.validMac(" aa:bb:cc:dd:ee:ff "))
    }

    @Test
    fun `keys do not contain the raw MAC address`() {
        val identity = BaselineIdentity.of(wifi(bssid = "AA:BB:CC:DD:EE:FF"))!!
        identity.keys.forEach {
            assertFalse(it.contains("AA:BB", ignoreCase = true))
            assertTrue(it.startsWith("W:"))
        }
    }

    @Test
    fun `BLE device with a public address is identified by it`() {
        val identity = BaselineIdentity.of(ble(mac = "00:1A:7D:DA:71:13"))!!
        assertEquals(IdentityKind.BLE, identity.kind)
        assertEquals(1, identity.keys.size)
        assertTrue(identity.keys[0].startsWith("B:"))
    }

    @Test
    fun `BLE device with a rotating address is identified by its name based id`() {
        // 0x7A has the locally-administered bit set
        val first = BaselineIdentity.of(ble(mac = "7A:00:00:00:00:01", name = "Kitchen Speaker"))!!
        val rotated = BaselineIdentity.of(ble(mac = "5E:11:11:11:11:02", name = "Kitchen Speaker"))!!
        assertEquals(first.keys, rotated.keys)
        assertTrue(first.keys[0].startsWith("S:"))
    }

    @Test
    fun `BLE device with a rotating address and no name has no identity`() {
        assertNull(BaselineIdentity.of(ble(mac = "7A:00:00:00:00:01", name = null)))
    }

    @Test
    fun `tracker with a rotating address never gets a name based identity`() {
        // The name is chosen by whoever planted the tracker
        assertNull(BaselineIdentity.of(ble(mac = "7A:00:00:00:00:01", name = "Keys", type = DeviceType.AIRTAG)))
        assertNull(BaselineIdentity.of(ble(mac = null, name = "Keys", type = DeviceType.GENERIC_BLE_TRACKER)))
    }

    @Test
    fun `tracker with a public address is identified by it`() {
        assertNotNull(BaselineIdentity.of(ble(mac = "00:1A:7D:DA:71:13", type = DeviceType.TILE_TRACKER)))
    }

    @Test
    fun `ultrasonic identity is method plus carrier rounded to 100 Hz`() {
        fun beacon(ssid: String?, method: DetectionMethod = DetectionMethod.ULTRASONIC_CONTINUOUS) =
            other(DetectionProtocol.AUDIO, DeviceType.ULTRASONIC_BEACON, method, ssid = ssid)

        val a = BaselineIdentity.of(beacon("19480Hz"))!!
        val b = BaselineIdentity.of(beacon("19530Hz"))!!
        val c = BaselineIdentity.of(beacon("20100Hz"))!!
        val d = BaselineIdentity.of(beacon("19480Hz", DetectionMethod.ULTRASONIC_TRACKING_BEACON))!!
        assertEquals(IdentityKind.ULTRASONIC, a.kind)
        assertEquals(a.keys, b.keys)
        assertNotEquals(a.keys, c.keys)
        assertNotEquals(a.keys, d.keys)
        assertTrue(a.label.contains("19.5 kHz"))
        assertNull(BaselineIdentity.of(beacon(null)))
        assertNull(BaselineIdentity.of(beacon("not a frequency")))
    }

    @Test
    fun `cellular, GNSS, satellite and RF detections have no identity`() {
        assertNull(BaselineIdentity.of(other(DetectionProtocol.CELLULAR, DeviceType.STINGRAY_IMSI, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, mac = "00:11:22:33:44:55")))
        assertNull(BaselineIdentity.of(other(DetectionProtocol.GNSS, DeviceType.GNSS_SPOOFER, DetectionMethod.GNSS_SPOOFING)))
        assertNull(BaselineIdentity.of(other(DetectionProtocol.SATELLITE, DeviceType.SATELLITE_NTN, DetectionMethod.SAT_FORCED_HANDOFF)))
        assertNull(BaselineIdentity.of(other(DetectionProtocol.RF, DeviceType.RF_JAMMER, DetectionMethod.RF_JAMMER, mac = "00:11:22:33:44:55")))
    }

    @Test
    fun `test mode detections have no identity`() {
        assertNull(BaselineIdentity.of(wifi(matchedPatterns = "[TEST_MODE]")))
    }

    @Test
    fun `serving cell identity needs a complete cell id`() {
        val cell = BaselineIdentity.ofCell("262", "01", 4711, "123456", "5G Telekom")!!
        assertEquals(IdentityKind.CELL, cell.kind)
        assertEquals("Cell 123456 (5G Telekom)", cell.label)
        assertNotEquals(cell.keys, BaselineIdentity.ofCell("262", "01", 4711, "123457", null)!!.keys)
        assertNotEquals(cell.keys, BaselineIdentity.ofCell("262", "02", 4711, "123456", null)!!.keys)
        assertNull(BaselineIdentity.ofCell(null, "01", 1, "1", null))
        assertNull(BaselineIdentity.ofCell("262", "01", 1, "", null))
        assertNull(BaselineIdentity.ofCell("262", "01", 1, "0", null))
        assertNull(BaselineIdentity.ofCell("262", "01", 1, "Unknown", null))
    }
}
