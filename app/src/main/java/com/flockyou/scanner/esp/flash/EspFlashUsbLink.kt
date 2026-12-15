package com.flockyou.scanner.esp.flash

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import com.flockyou.scanner.esp.EspTransport
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.IOException

/**
 * USB serial port to a board for flashing: the byte pipe plus the two control lines. Opened
 * at 115200 baud, the speed the ROM bootloader is addressed at (`ESP_ROM_BAUD`; a chip's own
 * USB port ignores the baud rate).
 */
class EspFlashUsbLink private constructor(
    private val connection: UsbDeviceConnection,
    private val port: UsbSerialPort
) : EspTransport, EspControlLines {

    companion object {
        const val ROM_BAUD_RATE = 115_200
        private const val WRITE_TIMEOUT_MS = 2_000
        /**
         * Shortest read timeout handed to the USB layer: a bulk read whose timeout expires
         * just as data arrives can lose that data, and a lost answer costs a 3 s retry. The
         * sniffer session reads with 200 ms too.
         */
        private const val MIN_READ_TIMEOUT_MS = 200

        fun findDriver(device: UsbDevice): UsbSerialDriver? = try {
            UsbSerialProber.getDefaultProber().probeDevice(device)
                ?: if (hasCdcDataInterface(device)) CdcAcmSerialDriver(device) else null
        } catch (e: Exception) {
            null
        }

        private fun hasCdcDataInterface(device: UsbDevice): Boolean =
            (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }

        @Throws(IOException::class)
        fun open(manager: UsbManager, device: UsbDevice): EspFlashUsbLink {
            val driver = findDriver(device) ?: throw IOException("This USB device has no serial port")
            val port = driver.ports.firstOrNull() ?: throw IOException("This USB device has no serial port")
            val connection = manager.openDevice(device) ?: throw IOException("Could not open the USB device")
            try {
                port.open(connection)
                port.setParameters(ROM_BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                // Both lines released: the chip is neither in reset nor forced into download mode
                port.dtr = false
                port.rts = false
            } catch (e: Exception) {
                try { port.close() } catch (_: Exception) {}
                connection.close()
                throw IOException(e.message ?: "Could not open the serial port", e)
            }
            return EspFlashUsbLink(connection, port)
        }
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int = port.read(buffer, maxOf(timeoutMs, MIN_READ_TIMEOUT_MS))
    override fun write(data: ByteArray) = port.write(data, WRITE_TIMEOUT_MS)
    override fun setDtr(asserted: Boolean) { port.dtr = asserted }
    override fun setRts(asserted: Boolean) { port.rts = asserted }

    override fun close() {
        try { port.close() } catch (_: Exception) {}
        try { connection.close() } catch (_: Exception) {}
    }
}
