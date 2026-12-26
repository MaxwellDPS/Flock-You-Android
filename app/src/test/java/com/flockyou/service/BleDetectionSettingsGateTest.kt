package com.flockyou.service

import com.flockyou.data.BlePattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.detection.handler.BleDetectionHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every Bluetooth pattern switch controls detections, and every detection family of the BLE
 * handler has a switch. Also the rule for storing tracker sightings.
 */
class BleDetectionSettingsGateTest {

    private fun ble(type: DeviceType, method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE, detectionMethod = method, deviceType = type,
        rssi = -60, signalStrength = rssiToSignalStrength(-60), threatLevel = ThreatLevel.HIGH
    )

    private val allOn = DetectionSettings().copy(enabledBlePatterns = BlePattern.values().toSet())

    /** Device types the handler and its tables can report, by the switch that controls them. */
    private val expected: Map<BlePattern, Set<DeviceType>> = mapOf(
        BlePattern.FLOCK_SAFETY_ALPR to setOf(
            DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.PENGUIN_SURVEILLANCE, DeviceType.PIGVISION_SYSTEM
        ),
        BlePattern.OTHER_ALPR to setOf(DeviceType.LICENSE_PLATE_READER),
        BlePattern.FLOCK_RAVEN to setOf(DeviceType.RAVEN_GUNSHOT_DETECTOR),
        BlePattern.SHOTSPOTTER to setOf(DeviceType.SHOTSPOTTER),
        BlePattern.AXON_DEVICES to setOf(DeviceType.AXON_POLICE_TECH),
        BlePattern.MOTOROLA_POLICE to setOf(DeviceType.MOTOROLA_POLICE_TECH),
        BlePattern.L3HARRIS to setOf(DeviceType.L3HARRIS_SURVEILLANCE),
        BlePattern.CELLEBRITE to setOf(DeviceType.CELLEBRITE_FORENSICS),
        BlePattern.GRAYKEY to setOf(DeviceType.GRAYKEY_DEVICE),
        BlePattern.SMART_GLASSES to setOf(DeviceType.SMART_GLASSES),
        BlePattern.DRONE_NAME to setOf(DeviceType.DRONE),
        BlePattern.THERMAL_NIGHT_VISION to setOf(DeviceType.THERMAL_CAMERA, DeviceType.NIGHT_VISION),
        BlePattern.GENERIC_SURVEILLANCE to setOf(
            DeviceType.UNKNOWN_SURVEILLANCE, DeviceType.FACIAL_RECOGNITION, DeviceType.PTZ_CAMERA
        ),
        BlePattern.TRAFFIC_SENSOR to setOf(DeviceType.TRAFFIC_SENSOR),
        BlePattern.CONSUMER_TRACKERS to BleDetectionHandler.CONSUMER_TRACKER_TYPES,
        BlePattern.BLE_SPAM to setOf(DeviceType.FLIPPER_ZERO_SPAM),
        BlePattern.HACKING_TOOLS to BleDetectionHandler.HACKING_TOOL_TYPES,
        BlePattern.POLICE_EQUIPMENT to setOf(
            DeviceType.BODY_CAMERA, DeviceType.POLICE_RADIO, DeviceType.POLICE_VEHICLE, DeviceType.FLEET_VEHICLE
        ),
        BlePattern.SMART_HOME_CAMERAS to BleDetectionHandler.SMART_HOME_DEVICE_TYPES,
        BlePattern.BEACONS to BleDetectionHandler.BEACON_DEVICE_TYPES
    )

    /** Gated where the Remote ID frame is received (RemoteIdScanHooks), not by device type. */
    private val gatedElsewhere = setOf(
        BlePattern.DRONE_REMOTE_ID, BlePattern.DRONE_APPROACH, BlePattern.DRONE_CIRCLING, BlePattern.DRONE_FOLLOWING
    )

    @Test
    fun `every device type maps to its switch`() {
        for ((pattern, types) in expected) {
            for (type in types) assertEquals("$type", pattern, DetectionSettingsGate.blePattern(type))
        }
    }

    @Test
    fun `every switch controls at least one detection`() {
        val mapped = DeviceType.values().mapNotNull { DetectionSettingsGate.blePattern(it) }.toSet()
        assertEquals(BlePattern.values().toSet() - gatedElsewhere, mapped)
        assertEquals(mapped, expected.keys)
    }

    @Test
    fun `turning a switch off suppresses its detections and only those`() {
        for ((pattern, types) in expected) {
            val off = allOn.copy(enabledBlePatterns = allOn.enabledBlePatterns - pattern)
            for (type in types) {
                assertFalse("$pattern off, $type", DetectionSettingsGate.allows(ble(type), off))
                assertTrue("all on, $type", DetectionSettingsGate.allows(ble(type), allOn))
            }
            val others = expected.filterKeys { it != pattern }.values.flatten()
            for (type in others) assertTrue("$pattern off, $type", DetectionSettingsGate.allows(ble(type), off))
        }
    }

    @Test
    fun `a following tracker is gated by the tracker switch`() {
        val following = ble(DeviceType.AIRTAG, DetectionMethod.TRACKER_FOLLOWING)
        assertTrue(DetectionSettingsGate.allows(following, allOn))
        assertFalse(
            DetectionSettingsGate.allows(
                following, allOn.copy(enabledBlePatterns = allOn.enabledBlePatterns - BlePattern.CONSUMER_TRACKERS)
            )
        )
    }

    @Test
    fun `the new switches are on in every preset so no preset reports less than before`() {
        val added = setOf(
            BlePattern.CONSUMER_TRACKERS, BlePattern.BLE_SPAM, BlePattern.HACKING_TOOLS,
            BlePattern.POLICE_EQUIPMENT, BlePattern.SMART_HOME_CAMERAS, BlePattern.BEACONS
        )
        assertTrue(added.all { it.defaultEnabled })
        for (preset in ProtectionPreset.values()) {
            assertTrue("$preset", preset.getEnabledBlePatterns().containsAll(added))
        }
    }

    @Test
    fun `the Axon burst stays under the police tech rule switch`() {
        val burst = ble(DeviceType.AXON_POLICE_TECH, DetectionMethod.AXON_SIGNAL_ACTIVATION)
        assertTrue(DetectionSettingsGate.categoryAllows(burst, RuleSettingsRepository.RuleSettings()))
        assertFalse(
            DetectionSettingsGate.categoryAllows(burst, RuleSettingsRepository.RuleSettings(policeTechEnabled = false))
        )
        // The behavioural tracker methods are not signature matches: no category applies
        assertTrue(
            DetectionSettingsGate.categoryAllows(
                ble(DeviceType.TILE_TRACKER, DetectionMethod.TRACKER_FOLLOWING),
                RuleSettingsRepository.RuleSettings(policeTechEnabled = false)
            )
        )
    }

    @Test
    fun `tracker sightings are stored only outside ephemeral mode replay and unknown settings`() {
        assertTrue(mayStoreTrackerSighting(ephemeral = false, storageSettingKnown = true, databaseAvailable = true, replayActive = false))
        assertFalse(mayStoreTrackerSighting(ephemeral = true, storageSettingKnown = true, databaseAvailable = true, replayActive = false))
        assertFalse(mayStoreTrackerSighting(ephemeral = false, storageSettingKnown = false, databaseAvailable = true, replayActive = false))
        assertFalse(mayStoreTrackerSighting(ephemeral = false, storageSettingKnown = true, databaseAvailable = false, replayActive = false))
        assertFalse(mayStoreTrackerSighting(ephemeral = false, storageSettingKnown = true, databaseAvailable = true, replayActive = true))
    }
}
