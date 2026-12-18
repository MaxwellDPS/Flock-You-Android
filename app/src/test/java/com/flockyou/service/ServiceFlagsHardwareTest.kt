package com.flockyou.service

import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ServiceFlagsCodec]: WiFi monitor status and USB sniffer status carried in MSG_SERVICE_FLAGS. */
class ServiceFlagsHardwareTest {

    private fun roundTrip(flags: ServiceFlags): ServiceFlags =
        ServiceFlagsCodec.decode(ServiceFlagsCodec.encode(flags))

    private fun board(i: Int, capturing: Boolean = true) = EspBoardStatus(
        port = "/dev/bus/usb/001/00$i",
        chip = "ESP32-C6",
        firmware = "flockyou-sniffer 1.$i",
        doing = "Capturing WiFi on channel $i",
        capturing = capturing,
        recordsReceived = 1000L * i,
        recordsDropped = i.toLong(),
        wifiFrames24 = 600L * i,
        wifiFrames5 = 300L * i,
        wifiFramesOtherBand = i.toLong(),
        bleAdverts = 99L * i,
        capturesWifi = i % 2 == 1
    )

    @Test
    fun `wifi monitor status round trips in every form`() {
        listOf(
            SubsystemStatus.Idle,
            SubsystemStatus.Active,
            SubsystemStatus.Error(-4, "daemon: reconnecting: socket closed"),
            SubsystemStatus.Paused("device idle")
        ).forEach { status ->
            assertEquals(status, roundTrip(ServiceFlags(wifiMonitorStatus = status)).wifiMonitorStatus)
        }
    }

    @Test
    fun `sniffer status with two boards and keys round trips`() {
        val status = EspSnifferStatus(
            running = true,
            boards = listOf(board(1), board(2, capturing = false)),
            waitingForPermission = true,
            zigbeeThreadDevices = 2,
            zigbeeThreadDeviceKeys = listOf("1A2B/0011223344556677", "FFFF/ABCD"),
            ieee154Listening = false,
            ieee154NeedsAnotherBoard = true
        )
        val decoded = roundTrip(ServiceFlags(espSnifferStatus = status)).espSnifferStatus
        assertEquals(status, decoded)
        assertTrue(decoded.capturing)
    }

    @Test
    fun `all fields together round trip`() {
        val flags = ServiceFlags(
            microphoneForegroundRefused = true,
            databaseAvailable = false,
            highActivityDevices = listOf("AA:BB:CC:DD:EE:FF"),
            shannonDiagStatus = SubsystemStatus.Active,
            wifiMonitorStatus = SubsystemStatus.Error(-1, "no daemon"),
            espSnifferStatus = EspSnifferStatus(running = true, boards = listOf(board(3)))
        )
        assertEquals(flags, roundTrip(flags))
    }

    @Test
    fun `boards and keys are bounded`() {
        val status = EspSnifferStatus(
            running = true,
            boards = (1..20).map { board(it) },
            zigbeeThreadDevices = 300,
            zigbeeThreadDeviceKeys = (0 until 300).map { "%04X/%04X".format(it, it) }
        )
        val decoded = roundTrip(ServiceFlags(espSnifferStatus = status)).espSnifferStatus
        assertEquals(ServiceFlagsCodec.MAX_ESP_BOARDS, decoded.boards.size)
        assertEquals(ServiceFlagsCodec.MAX_ZIGBEE_KEYS, decoded.zigbeeThreadDeviceKeys.size)
        assertEquals(board(1), decoded.boards.first())
        assertEquals("0000/0000", decoded.zigbeeThreadDeviceKeys.first())
        // The count is the true count, not the bounded list size
        assertEquals(300, decoded.zigbeeThreadDevices)
    }

    @Test
    fun `oversized json from elsewhere is bounded on decode too`() {
        val big = ServiceFlagsCodec.espStatusToJson(EspSnifferStatus()).replace(
            "\"zigbeeThreadDeviceKeys\":[]",
            "\"zigbeeThreadDeviceKeys\":[" + (0 until 300).joinToString(",") { "\"k$it\"" } + "]"
        )
        val decoded = ServiceFlagsCodec.espStatusFromJson(big)!!
        assertEquals(ServiceFlagsCodec.MAX_ZIGBEE_KEYS, decoded.zigbeeThreadDeviceKeys.size)
    }

    @Test
    fun `garbage values give the defaults`() {
        listOf("{not json", "", "[1,2,3]", "42", "null").forEach { json ->
            val decoded = ServiceFlagsCodec.decode(mapOf<String, Any?>(
                ServiceFlagsCodec.KEY_ESP_SNIFFER_STATUS_JSON to json,
                ServiceFlagsCodec.KEY_WIFI_MONITOR_STATUS to "%%garbage%%"
            ))
            assertEquals(EspSnifferStatus(), decoded.espSnifferStatus)
            assertEquals(SubsystemStatus.Idle, decoded.wifiMonitorStatus)
        }
        val wrongTypes = ServiceFlagsCodec.decode(mapOf<String, Any?>(
            ServiceFlagsCodec.KEY_ESP_SNIFFER_STATUS_JSON to 7,
            ServiceFlagsCodec.KEY_WIFI_MONITOR_STATUS to listOf("Active")
        ))
        assertEquals(ServiceFlags(), wrongTypes)
    }

    @Test
    fun `null or wrongly typed fields inside the json give field defaults`() {
        val json = """{"running":true,"boards":null,"waitingForPermission":"yes",""" +
            """"zigbeeThreadDevices":"x","zigbeeThreadDeviceKeys":null}"""
        assertEquals(EspSnifferStatus(running = true), ServiceFlagsCodec.espStatusFromJson(json))

        val partialBoard = """{"boards":[{"port":"p1"},7,null],"zigbeeThreadDeviceKeys":["a",null,3]}"""
        val decoded = ServiceFlagsCodec.espStatusFromJson(partialBoard)!!
        assertEquals(listOf(EspBoardStatus("p1", "", "", "", false)), decoded.boards)
        assertEquals(listOf("a"), decoded.zigbeeThreadDeviceKeys)
    }

    @Test
    fun `old payload without the new keys gives the defaults`() {
        val old = mapOf<String, Any?>(
            ServiceFlagsCodec.KEY_MIC_FOREGROUND_REFUSED to true,
            ServiceFlagsCodec.KEY_DATABASE_AVAILABLE to true,
            ServiceFlagsCodec.KEY_HIGH_ACTIVITY_DEVICES to arrayListOf("AA:BB:CC:DD:EE:FF"),
            ServiceFlagsCodec.KEY_SHANNON_DIAG_STATUS to "Active"
        )
        val decoded = ServiceFlagsCodec.decode(old)
        assertEquals(SubsystemStatus.Idle, decoded.wifiMonitorStatus)
        assertEquals(EspSnifferStatus(), decoded.espSnifferStatus)
        assertEquals(true, decoded.microphoneForegroundRefused)
        assertEquals(SubsystemStatus.Active, decoded.shannonDiagStatus)
    }
}
