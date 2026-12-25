package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.VendorBleSignatures
import com.flockyou.detection.config.DetectionConstants
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** Ordinary words in Bluetooth names, through the handler ([BleNameOnlyRules]). Addresses are made up. */
class BleNameOnlyRulesTest {

    private lateinit var handler: BleDetectionHandler

    private var nextAddress = 0

    /** A new address per advert: many names from one address would be reported as BLE spam. */
    private fun random() = "D8:00:00:00:09:%02X".format(++nextAddress)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
        handler.updateConfig(BleDetectionHandler.BleHandlerConfig(rateLimitMs = 0))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun detect(
        name: String,
        mac: String = random(),
        uuids: List<UUID> = emptyList(),
        manufacturerData: Map<Int, String> = emptyMap(),
        serviceData16: Map<Int, String> = emptyMap()
    ): Detection = handler.handleDetection(
        BleDetectionContext(
            macAddress = mac,
            deviceName = name,
            rssi = -60,
            serviceUuids = uuids,
            manufacturerData = manufacturerData,
            advertisingRate = 1f,
            serviceData16 = serviceData16
        )
    )!!.detection

    @Test
    fun `every rule still names a pattern of the table`() {
        val table = DetectionPatterns.bleNamePatterns.map { it.pattern }.toSet()
        for (pattern in BleNameOnlyRules.rulePatterns) assertTrue(pattern, pattern in table)
    }

    @Test
    fun `ordinary product names are MEDIUM and name no maker`() {
        val names = listOf(
            "Falcon X3", "Signal", "Signal 22", "Fleetwood Audio", "Harrison", "L300", "XG27", "Penguin Speaker",
            "Flex 2", "Body 3", "AB3 Pro", "Valor", "Integrity Scale", "Chameleon LED", "Code_39", "DA-1234"
        )
        for (name in names) {
            val d = detect(name)
            assertEquals(name, DetectionMethod.BLE_DEVICE_NAME, d.detectionMethod)
            assertEquals(name, ThreatLevel.MEDIUM, d.threatLevel)
            assertEquals(name, BleNameOnlyRules.NAME_ONLY_SCORE, d.threatScore)
            assertNull(name, d.manufacturer)
            assertTrue(name, d.matchedPatterns!!.contains("Name only"))
        }
    }

    @Test
    fun `the maker's address keeps the table score`() {
        val expected = listOf(
            Triple("Falcon-0042", "B4:1E:52:00:11:22", 90),
            Triple("Signal 22", "00:25:DF:00:11:22", 90),
            Triple("Body 3", "D8:1F:65:00:11:22", 80),
            Triple("Harris-7", "00:17:F3:00:11:22", 80),
            Triple("DA-1234", "00:23:BD:00:11:22", 75)
        )
        for ((name, mac, score) in expected) {
            val d = detect(name, mac)
            assertEquals(name, score, d.threatScore)
            assertTrue(name, d.manufacturer != null)
        }
    }

    @Test
    fun `the maker's company ID, service UUID or service data keeps HIGH or CRITICAL`() {
        val xuntong = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG to "0102")
        assertEquals(85, detect("Penguin Pack", manufacturerData = xuntong).threatScore)
        assertEquals(90, detect("Signal 22", manufacturerData = mapOf(AxonBleSignatures.COMPANY_TASER to "FF")).threatScore)
        val listed = listOf(VendorBleSignatures.fromShort(AxonBleSignatures.SERVICE_FE6B))
        assertEquals(85, detect("Fleet 3", uuids = listed).threatScore)
        // Service data is matched by the Axon check, which runs before the names
        val data = detect("Fleet 3", serviceData16 = mapOf(AxonBleSignatures.SERVICE_FE6B to "01"))
        assertEquals(ThreatLevel.HIGH, data.threatLevel)
        assertEquals("Axon Enterprise", data.manufacturer)
    }

    @Test
    fun `names only the product uses keep the table score`() {
        val expected = mapOf(
            "Signal Sidearm" to 90, "L3Harris Unit" to 80, "FirstVu HD" to 75, "Digital Ally 7" to 75,
            "ChameleonUltra" to 75, "Chameleon Mini" to 75, "Penguin-2302200077" to 90, "Axon Body 3" to 80,
            "Raven-12345" to 80
        )
        for ((name, score) in expected) assertEquals(name, score, detect(name).threatScore)
    }

    @Test
    fun `a lowered name does not hide a stronger later match`() {
        val axon = detect("Falcon X3", mac = "00:25:DF:00:11:22")
        assertEquals(DeviceType.AXON_POLICE_TECH, axon.deviceType)
        assertEquals(85, axon.threatScore)
        assertEquals(DetectionMethod.MAC_PREFIX, axon.detectionMethod)
        val sensor = detect("Valor", mac = "D4:11:D6:00:11:22")
        assertEquals(DeviceType.SHOTSPOTTER, sensor.deviceType)
        assertEquals(ThreatLevel.HIGH, sensor.threatLevel)
    }

    @Test
    fun `a weaker later match does not lower the name further`() {
        // Motorola Solutions company ID: 45 on its own
        val d = detect("Falcon X3", manufacturerData = mapOf(VendorBleSignatures.COMPANY_MOTOROLA_SOLUTIONS to "01"))
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, d.deviceType)
        assertEquals(BleNameOnlyRules.NAME_ONLY_SCORE, d.threatScore)
    }
}
