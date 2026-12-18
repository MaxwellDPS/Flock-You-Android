package com.flockyou.scanner

import android.hardware.usb.UsbRequest
import com.hoho.android.usbserial.driver.CommonUsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialPort

// usb-serial-for-android 3.7.0 creates a UsbRequest in CommonUsbSerialPort.open() and, on
// close(), only cancel()s it: the request's native resources are never released, so every
// open leaks one and CloseGuard logs "A resource failed to call UsbRequest.close." The field
// survives R8 (proguard-rules.pro keeps com.hoho.android.usbserial.**).

private val usbRequestField by lazy {
    try {
        CommonUsbSerialPort::class.java.getDeclaredField("mUsbRequest").apply { isAccessible = true }
    } catch (_: Exception) {
        null
    }
}

/** [UsbSerialPort.close] plus the UsbRequest.close() the library leaves out. Never throws. */
fun UsbSerialPort.closeFully() {
    val request = try {
        (this as? CommonUsbSerialPort)?.let { usbRequestField?.get(it) as? UsbRequest }
    } catch (_: Exception) {
        null
    }
    try { close() } catch (_: Exception) {}
    try { request?.close() } catch (_: Exception) {}
}
