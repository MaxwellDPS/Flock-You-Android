package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ServiceFlagsCodec]: the Home flags carried in MSG_SERVICE_FLAGS. */
class ServiceFlagsTest {

    private fun roundTrip(flags: ServiceFlags): ServiceFlags =
        ServiceFlagsCodec.decode(ServiceFlagsCodec.encode(flags))

    @Test
    fun `defaults round trip`() {
        assertEquals(ServiceFlags(), roundTrip(ServiceFlags()))
    }

    @Test
    fun `all fields round trip`() {
        val flags = ServiceFlags(
            microphoneForegroundRefused = true,
            databaseAvailable = false,
            highActivityDevices = listOf("AA:BB:CC:DD:EE:FF", "11:22:33:44:55:66"),
            shannonDiagStatus = SubsystemStatus.Active
        )
        assertEquals(flags, roundTrip(flags))
    }

    @Test
    fun `paused shannon status keeps its reason`() {
        val flags = ServiceFlags(shannonDiagStatus = SubsystemStatus.Paused("modem: diag port busy"))
        assertEquals(SubsystemStatus.Paused("modem: diag port busy"), roundTrip(flags).shannonDiagStatus)
    }

    @Test
    fun `error shannon status keeps code and message`() {
        val flags = ServiceFlags(shannonDiagStatus = SubsystemStatus.Error(13, "open failed: EACCES: denied"))
        assertEquals(SubsystemStatus.Error(13, "open failed: EACCES: denied"), roundTrip(flags).shannonDiagStatus)
    }

    @Test
    fun `permission denied shannon status keeps the permission`() {
        val flags = ServiceFlags(shannonDiagStatus = SubsystemStatus.PermissionDenied("android.permission.X"))
        assertEquals(SubsystemStatus.PermissionDenied("android.permission.X"), roundTrip(flags).shannonDiagStatus)
    }

    @Test
    fun `null and empty input give the defaults`() {
        assertEquals(ServiceFlags(), ServiceFlagsCodec.decode(null as Map<String, Any?>?))
        assertEquals(ServiceFlags(), ServiceFlagsCodec.decode(emptyMap<String, Any?>()))
    }

    @Test
    fun `wrongly typed values give the defaults`() {
        val garbage = mapOf<String, Any?>(
            ServiceFlagsCodec.KEY_MIC_FOREGROUND_REFUSED to "yes",
            ServiceFlagsCodec.KEY_DATABASE_AVAILABLE to 0,
            ServiceFlagsCodec.KEY_HIGH_ACTIVITY_DEVICES to 42,
            ServiceFlagsCodec.KEY_SHANNON_DIAG_STATUS to listOf("Active")
        )
        assertEquals(ServiceFlags(), ServiceFlagsCodec.decode(garbage))
    }

    @Test
    fun `unknown status string decodes to idle and mixed list keeps strings`() {
        val decoded = ServiceFlagsCodec.decode(mapOf<String, Any?>(
            ServiceFlagsCodec.KEY_SHANNON_DIAG_STATUS to "%%garbage%%",
            ServiceFlagsCodec.KEY_HIGH_ACTIVITY_DEVICES to listOf("AA:BB:CC:DD:EE:FF", 7, null)
        ))
        assertEquals(SubsystemStatus.Idle, decoded.shannonDiagStatus)
        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), decoded.highActivityDevices)
    }

    @Test
    fun `throwing lookup gives the defaults`() {
        assertEquals(ServiceFlags(), ServiceFlagsCodec.decode { throw IllegalStateException("boom") })
    }

    @Test
    fun `high activity list is bounded`() {
        val many = (0 until 1000).map { "dev$it" }
        val decoded = roundTrip(ServiceFlags(highActivityDevices = many))
        assertEquals(ServiceFlagsCodec.MAX_HIGH_ACTIVITY_DEVICES, decoded.highActivityDevices.size)
        assertTrue(decoded.highActivityDevices.last() == "dev999") // newest kept
    }

    @Test
    fun `devices learned in ephemeral mode survive the trip and are kept from Home`() {
        val learned = com.flockyou.detection.handler.LearnedSignature(
            "00:11:22:33:44:55", "Van", com.flockyou.data.model.DetectionProtocol.WIFI, "00:11:22", ssid = "Van"
        )
        val flags = ServiceFlags(sessionLearnedDevices = listOf(learned))
        val back = ServiceFlagsCodec.decode(ServiceFlagsCodec.encode(flags))
        assertEquals(flags, back)
        assertEquals(ServiceFlags(), back.withoutHardwareStatus())
        assertEquals(emptyList<Any>(), ServiceFlagsCodec.decode(mapOf("svc_flags_session_learned_json" to 5)).sessionLearnedDevices)
    }
}
