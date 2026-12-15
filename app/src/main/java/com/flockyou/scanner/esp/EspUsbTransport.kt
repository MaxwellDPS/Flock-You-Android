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

        /**
         * Espressif's USB vendor id: the chip's own USB Serial/JTAG port and Espressif's USB
         * stack use it (ESP-IDF, `examples/peripherals/usb/host/usb_host_lib/README.md`:
         * "idVendor 0x303a"; listed for Espressif in the USB-IF vendor id list).
         */
        const val ESPRESSIF_VENDOR_ID = 0x303A

        /** "vid:pid" in lower-case hex, how the user's chosen devices are remembered. */
        fun deviceKey(device: UsbDevice): String = "%04x:%04x".format(device.vendorId, device.productId)

        /** A USB serial device that is not the Flipper: something the user could choose. */
        fun isSerialDevice(device: UsbDevice): Boolean {
            if (device.vendorId == FLIPPER_VENDOR_ID && device.productId == FLIPPER_PRODUCT_ID) return false
            return findDriver(device) != null
        }

        /**
         * Whether the app may open this device and ask it whether it is a sniffer.
         *
         * Asking is not harmless: opening the port can reset a microcontroller board, and
         * bytes written to a modem, GPS receiver, radio or instrument are commands to it. So
         * only a device with Espressif's own vendor id is asked without the user's say-so. A
         * board behind a generic UART bridge (CP210x, CH34x, FTDI: chips found in thousands
         * of unrelated products) is asked only after the user has picked it in the settings.
         */
        fun mayProbe(device: UsbDevice, chosenByUser: Set<String>): Boolean {
            if (!isSerialDevice(device)) return false
            return mayProbe(device.vendorId, deviceKey(device), chosenByUser)
        }

        fun mayProbe(vendorId: Int, key: String, chosenByUser: Set<String>): Boolean =
            vendorId == ESPRESSIF_VENDOR_ID || key in chosenByUser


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
                // On dev boards DTR and RTS drive the reset and boot-mode pins. The chip's own
                // USB port (CDC ACM) needs DTR to start sending. Behind a UART bridge the usual
                // auto-reset circuit pulls GPIO0 (boot mode) low while DTR is asserted and RTS
                // is not: held that way, any reset of the chip (watchdog, brownout) would boot
                // it into the ROM download mode instead of the firmware. So a bridge gets both
                // lines deasserted, as `idf.py monitor` leaves them; a UART needs neither.
                val nativeUsb = driver is CdcAcmSerialDriver
                try { port.rts = false } catch (_: Exception) {}
                try { port.dtr = nativeUsb } catch (_: Exception) {}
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
