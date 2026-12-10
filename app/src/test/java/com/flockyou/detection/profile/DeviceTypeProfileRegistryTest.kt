package com.flockyou.detection.profile

import com.flockyou.data.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTypeProfileRegistryTest {

    @Test
    fun `every DeviceType has an explicit profile`() {
        val covered = DeviceTypeProfileRegistry.getAllProfiles().map { it.deviceType }.toSet()
        val missing = DeviceType.entries.filter { it !in covered }

        assertTrue(
            "DeviceType values missing a DeviceTypeProfile: ${missing.joinToString { it.name }}. " +
                "Add them so analysis does not fall back to the generic default profile.",
            missing.isEmpty()
        )
    }

    @Test
    fun `each profile is registered under its own device type`() {
        for (type in DeviceType.entries) {
            assertEquals(type, DeviceTypeProfileRegistry.getProfile(type).deviceType)
        }
    }

    @Test
    fun `threat score bases are within valid range`() {
        for (profile in DeviceTypeProfileRegistry.getAllProfiles()) {
            assertTrue(
                "${profile.deviceType.name} has threatScoreBase ${profile.threatScoreBase} outside 0-100",
                profile.threatScoreBase in 0..100
            )
        }
    }
}
