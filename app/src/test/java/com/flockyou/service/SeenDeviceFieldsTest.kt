package com.flockyou.service

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Raw SeenDevice fields for advanced-mode Nearby, and the BLE address-type helpers. */
class SeenDeviceFieldsTest {

    private val gson = Gson()

    @Test
    fun `old JSON without the new fields parses with nulls`() {
        val oldJson = """
            {"id":"AA:BB:CC:DD:EE:FF","name":"Thing","type":"BLE","rssi":-60,
             "firstSeen":1,"lastSeen":2,"seenCount":3,"manufacturer":"Acme",
             "serviceUuids":["0000180a-0000-1000-8000-00805f9b34fb"],
             "manufacturerData":{"76":"0215"},"advertisingRate":1.5}
        """.trimIndent()
        val device = gson.fromJson(oldJson, SeenDevice::class.java)
        assertEquals("AA:BB:CC:DD:EE:FF", device.id)
        assertEquals(-60, device.rssi)
        assertNull(device.txPowerLevel)
        assertNull(device.isConnectable)
        assertNull(device.addressType)
        assertNull(device.frequencyMhz)
        assertNull(device.capabilities)
        assertNull(device.channelWidth)
    }

    @Test
    fun `new fields survive a Gson round trip`() {
        val device = SeenDevice(
            id = "C1:22:33:44:55:66", name = null, type = "BLE", rssi = -70,
            txPowerLevel = -8, isConnectable = true, addressType = BLE_ADDRESS_RANDOM_STATIC,
            frequencyMhz = 5180, capabilities = "[WPA2-PSK-CCMP][ESS]", channelWidth = 80
        )
        assertEquals(device, gson.fromJson(gson.toJson(device), SeenDevice::class.java))
    }

    @Test
    fun `address type from the top two bits`() {
        assertEquals(BLE_ADDRESS_RANDOM_STATIC, bleAddressTypeOf("C1:22:33:44:55:66"))
        assertEquals(BLE_ADDRESS_RANDOM_STATIC, bleAddressTypeOf("ff:ff:ff:ff:ff:ff"))
        assertEquals(BLE_ADDRESS_RANDOM_RESOLVABLE, bleAddressTypeOf("4A:00:00:00:00:00"))
        assertEquals(BLE_ADDRESS_RANDOM_RESOLVABLE, bleAddressTypeOf("7F:00:00:00:00:00"))
        assertEquals(BLE_ADDRESS_RANDOM_NON_RESOLVABLE, bleAddressTypeOf("00:11:22:33:44:55"))
        assertEquals(BLE_ADDRESS_RANDOM_NON_RESOLVABLE, bleAddressTypeOf("3F-11-22-33-44-55"))
    }

    @Test
    fun `reserved pattern and garbage are undeterminable`() {
        assertEquals(BLE_ADDRESS_PUBLIC_OR_RANDOM, bleAddressTypeOf("80:00:00:00:00:00"))
        assertEquals(BLE_ADDRESS_PUBLIC_OR_RANDOM, bleAddressTypeOf("BF:00:00:00:00:00"))
        assertEquals(BLE_ADDRESS_PUBLIC_OR_RANDOM, bleAddressTypeOf(""))
        assertEquals(BLE_ADDRESS_PUBLIC_OR_RANDOM, bleAddressTypeOf("zz:00:00:00:00:00"))
        assertEquals(BLE_ADDRESS_PUBLIC_OR_RANDOM, bleAddressTypeOf("C"))
    }

    @Test
    fun `address type from the API 35 value`() {
        assertEquals(BLE_ADDRESS_PUBLIC, bleAddressTypeFromApi(0, "00:11:22:33:44:55"))
        assertEquals(BLE_ADDRESS_RANDOM_RESOLVABLE, bleAddressTypeFromApi(1, "4A:00:00:00:00:00"))
        assertEquals(BLE_ADDRESS_RANDOM, bleAddressTypeFromApi(1, "80:00:00:00:00:00"))
        assertNull(bleAddressTypeFromApi(0xFF, "00:11:22:33:44:55"))
        assertNull(bleAddressTypeFromApi(0xFFFF, "00:11:22:33:44:55"))
    }

    @Test
    fun `tx power sentinels and channel widths`() {
        assertNull(bleTxPowerOrNull(127))
        assertNull(bleTxPowerOrNull(Int.MIN_VALUE))
        assertNull(bleTxPowerOrNull(null))
        assertEquals(-12, bleTxPowerOrNull(-12))
        assertEquals(20, wifiChannelWidthMhz(0))
        assertEquals(160, wifiChannelWidthMhz(4))
        assertEquals(320, wifiChannelWidthMhz(5))
        assertNull(wifiChannelWidthMhz(-1))
    }
}
