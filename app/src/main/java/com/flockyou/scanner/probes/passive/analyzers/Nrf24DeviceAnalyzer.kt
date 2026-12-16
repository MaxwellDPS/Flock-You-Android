package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperNrf24Device
import com.flockyou.scanner.flipper.Nrf24DeviceType
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * `promiscuous_scan`: devices the nRF24 sniffer on the ESP32 board reports (0x44).
 *
 * One hit per address when it is first heard. The same address is reported again only when
 * something new is known about it (another channel, its device type, unencrypted
 * keystrokes), or after [REFRESH_INTERVAL_MS] with a changed packet count. Device type and
 * the keystroke flag are shown exactly as the board reports them: "unencrypted keystrokes"
 * appears only when the flag bit is set, and its absence is not a statement that the device
 * encrypts.
 *
 * At most [MAX_DEVICES] addresses are remembered; the one not heard for longest goes first.
 */
class Nrf24DeviceAnalyzer : PassiveProbeAnalyzer {

    private class Device(var lastSeenMs: Long) {
        val channels = sortedSetOf<Int>()
        var packetCount = 0
        var type = Nrf24DeviceType.UNKNOWN
        var unencryptedKeystrokes = false
        var lastHitMs = 0L
        var packetCountAtHit = 0
    }

    private val devices = HashMap<String, Device>()

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.Nrf24Device) return emptyList()
        return listOfNotNull(onDevice(message.device, timestampMs))
    }

    private fun onDevice(seen: FlipperNrf24Device, now: Long): PassiveProbeHit? {
        if (seen.address.isEmpty() || seen.addressLength <= 0) return null
        val address = seen.addressString

        var device = devices[address]
        val isNew = device == null
        if (device == null) {
            if (devices.size >= MAX_DEVICES) {
                devices.entries.minByOrNull { it.value.lastSeenMs }?.let { devices.remove(it.key) }
            }
            device = Device(now).also { devices[address] = it }
        }
        device.lastSeenMs = now

        var changed = isNew
        if (device.channels.add(seen.channel)) changed = true
        if (seen.deviceType != Nrf24DeviceType.UNKNOWN && seen.deviceType != device.type) {
            device.type = seen.deviceType
            changed = true
        }
        if (seen.unencryptedKeystrokes && !device.unencryptedKeystrokes) {
            device.unencryptedKeystrokes = true
            changed = true
        }
        // The board's counter is 16 bits and may start over; keep what it last said
        device.packetCount = seen.packetCount

        val refresh = now - device.lastHitMs >= REFRESH_INTERVAL_MS && device.packetCount != device.packetCountAtHit
        if (!changed && !refresh) return null
        device.lastHitMs = now
        device.packetCountAtHit = device.packetCount

        val typeName = typeName(device.type)
        val channels = device.channels.joinToString(", ")
        val detail = buildString {
            append(if (device.channels.size == 1) "Channel $channels" else "Channels $channels")
            append(". Packets reported by the board: ${device.packetCount}. ")
            append(if (typeName != null) "Device type: $typeName." else "Device type not identified by the board.")
            if (device.unencryptedKeystrokes) append(" Unencrypted keystrokes were seen from this device.")
        }
        return PassiveProbeHit(
            probeId = PROBE_ID,
            timestampMs = now,
            title = "${typeName ?: "nRF24 device"} $address",
            detail = detail,
            identifier = address
        )
    }

    override fun reset() {
        devices.clear()
    }

    companion object {
        const val PROBE_ID = "promiscuous_scan"

        /** A device already listed is listed again this often while its packet count moves. */
        const val REFRESH_INTERVAL_MS = 60_000L

        const val MAX_DEVICES = 256

        /** Names of the device types of the 0x44 message (Flock Bridge protocol). */
        fun typeName(type: Nrf24DeviceType): String? = when (type) {
            Nrf24DeviceType.LOGITECH_UNIFYING -> "Logitech Unifying device"
            Nrf24DeviceType.MICROSOFT -> "Microsoft wireless device"
            Nrf24DeviceType.OTHER_HID -> "Wireless keyboard / mouse (other vendor)"
            Nrf24DeviceType.UNKNOWN -> null
        }
    }
}
