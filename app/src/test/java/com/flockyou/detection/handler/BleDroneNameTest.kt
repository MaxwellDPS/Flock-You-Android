package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.ai.PlainWords
import com.flockyou.data.BlePattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.DetectionSettingsGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Drones recognised by their Bluetooth name, through the production handler. */
class BleDroneNameTest {

    private lateinit var handler: BleDetectionHandler
    private var nextAddress = 0

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
        handler.updateConfig(BleDetectionHandler.BleHandlerConfig(rateLimitMs = 0))
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun detect(name: String, mac: String = "D8:00:00:00:0A:%02X".format(++nextAddress)): Detection =
        handler.handleDetection(
            BleDetectionContext(
                macAddress = mac, deviceName = name, rssi = -60, serviceUuids = emptyList(),
                manufacturerData = emptyMap(), advertisingRate = 1f
            )
        )!!.detection

    @Test
    fun `drone names are MEDIUM drones of their maker`() {
        val expected = mapOf(
            "Mambo_612345" to "Parrot", "RS_B123456" to "Parrot", "Swing_012345" to "Parrot",
            "ANAFI" to "Parrot", "Anafi-22" to "Parrot", "Parrot ANAFI Ai" to "Parrot", "bebop2" to "Parrot",
            "Mavic-123" to "DJI", "MAVIC_AIR" to "DJI", "DJI Mavic 3" to "DJI", "DJI-Mini3" to "DJI",
            "DJI Avata 2" to "DJI", "DJI_M30T" to "DJI", "DJI-1A2B3C" to "DJI", "DJI" to "DJI", "DJI RC 2" to "DJI",
            "Autel-EVO" to "Autel Robotics", "Autel Robotics" to "Autel Robotics",
            "Skydio-X10" to "Skydio", "SkydioX2" to "Skydio"
        )
        for ((name, maker) in expected) {
            val d = detect(name)
            assertEquals(name, DeviceType.DRONE, d.deviceType)
            assertEquals(name, DetectionMethod.BLE_DEVICE_NAME, d.detectionMethod)
            assertEquals(name, ThreatLevel.MEDIUM, d.threatLevel)
            assertEquals(name, maker, d.manufacturer)
        }
    }

    @Test
    fun `names shared with other products are reported without a maker`() {
        for (name in listOf("Phantom 4", "phantom4", "EVO_II", "Evo Lite")) {
            val d = detect(name)
            assertEquals(name, DeviceType.DRONE, d.deviceType)
            assertEquals(name, BleNameOnlyRules.NAME_ONLY_SCORE, d.threatScore)
            assertNull(name, d.manufacturer)
        }
        // DJI's own address block (IEEE 60:60:1F) agrees with the name
        assertEquals("DJI", detect("Phantom 4", mac = "60:60:1F:00:11:22").manufacturer)
    }

    @Test
    fun `other products with similar names are not drones`() {
        val names = listOf(
            "Parrot", "Parrot MKi9200", "Parrot ZIK 3", "PARROT CK3100", "Autel MaxiSys", "Autel VCI",
            "Inspire 2", "Inspire 3", "Mavic", "Mavic Allroad", "Spark", "JBL Spark", "Mini", "Air Pro",
            "DJI Mic 2", "DJI MIC", "DJI-Osmo Pocket 3", "DJI OM 6", "DJI RS 3", "DJI Ronin", "DJI Power 1000",
            "Phantom", "Phantom 12", "Phantom Buds", "Evo", "Evolve 65", "EVO 4G", "bebop", "Bebop Radio",
            "RS_", "RS_12", "Mars_Rover", "Swing", "Blaze_1", "Mambo", "Anafila"
        )
        for (name in names) {
            assertNotEquals(name, DeviceType.DRONE, DetectionPatterns.matchBleNamePattern(name)?.deviceType)
        }
    }

    @Test
    fun `the drone name switch controls names and leaves Remote ID rows alone`() {
        val on = DetectionSettings()
        val off = on.copy(enabledBlePatterns = on.enabledBlePatterns - BlePattern.DRONE_NAME)
        val named = detect("DJI Mavic 3")
        assertTrue(DetectionSettingsGate.allows(named, on))
        assertFalse(DetectionSettingsGate.allows(named, off))
        assertTrue(DetectionSettingsGate.allows(named.copy(detectionMethod = DetectionMethod.DRONE_REMOTE_ID), off))
        assertTrue(DetectionSettingsGate.allows(named.copy(detectionMethod = DetectionMethod.DRONE_CIRCLING), off))
    }

    @Test
    fun `presets treat drone names like Bluetooth Remote ID`() {
        for (preset in ProtectionPreset.values()) {
            val enabled = preset.getEnabledBlePatterns()
            assertEquals("$preset", BlePattern.DRONE_REMOTE_ID in enabled, BlePattern.DRONE_NAME in enabled)
        }
    }

    @Test
    fun `the plain text does not claim a drone known by name is flying`() {
        assertFalse(PlainWords.meaning(detect("DJI Mavic 3")).contains("is flying"))
    }
}
