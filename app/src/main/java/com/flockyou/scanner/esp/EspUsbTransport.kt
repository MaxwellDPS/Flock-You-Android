package com.flockyou.scanner.esp

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.IOException

/**
 * USB serial pipe to a sniffer board: the chip's own USB Serial/JTAG port (CDC ACM) or a
 * UART bridge chip. Which USB devices are worth asking is decided by [isCandidate]; whether
 * one really is a sniffer is only known after HELLO ([EspSnifferSession.handshake]).
 */
class EspUsbTransport private constructor(
    private val connection: UsbDeviceConnection,
    private val port: UsbSerialPort
) : EspTransport {

    companion object {
        /** UART bridge speed set by the firmware; ignored by a native USB port. */
        const val BAUD_RATE = 921_600
        private const val WRITE_TIMEOUT_MS = 1_000

        // The Flipper Zero is a CDC device too and has its own client (FlipperUsbClient).
        private const val FLIPPER_VENDOR_ID = 0x0483
        private const val FLIPPER_PRODUCT_ID = 0x5740

        /** A USB serial device that is not the Flipper. */
        fun isCandidate(device: UsbDevice): Boolean {
            if (device.vendorId == FLIPPER_VENDOR_ID && device.productId == FLIPPER_PRODUCT_ID) return false
            return findDriver(device) != null
        }

        private fun findDriver(device: UsbDevice): UsbSerialDriver? = try {
            UsbSerialProber.getDefaultProber().probeDevice(device)
                ?: if (hasCdcDataInterface(device)) CdcAcmSerialDriver(device) else null
        } catch (e: Exception) {
            null
        }

        private fun hasCdcDataInterface(device: UsbDevice): Boolean =
            (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }

        @Throws(IOException::class)
        fun open(manager: UsbManager, device: UsbDevice): EspUsbTransport {
            val driver = findDriver(device) ?: throw IOException("no serial driver")
            val port = driver.ports.firstOrNull() ?: throw IOException("no serial port")
            val connection = manager.openDevice(device) ?: throw IOException("could not open the USB device")
            try {
                port.open(connection)
                port.setParameters(BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                // On dev boards DTR and RTS drive the reset and boot-mode pins. DTR is needed by
                // CDC devices to start sending; RTS is left low so the chip is not held in reset.
                try { port.rts = false } catch (_: Exception) {}
                try { port.dtr = true } catch (_: Exception) {}
            } catch (e: Exception) {
                try { port.close() } catch (_: Exception) {}
                connection.close()
                throw IOException(e.message ?: "could not open the serial port", e)
            }
            return EspUsbTransport(connection, port)
        }
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int = port.read(buffer, timeoutMs)

    override fun write(data: ByteArray) = port.write(data, WRITE_TIMEOUT_MS)

    override fun close() {
        try { port.close() } catch (_: Exception) {}
        try { connection.close() } catch (_: Exception) {}
    }
}
