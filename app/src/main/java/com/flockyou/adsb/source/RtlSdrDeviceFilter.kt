package com.flockyou.adsb.source

import android.content.Context
import android.util.Log
import com.flockyou.R
import org.xmlpull.v1.XmlPullParser

/** A USB vendor / product ID pair. */
data class UsbId(val vendorId: Int, val productId: Int) {
    override fun toString(): String = "%04x:%04x".format(vendorId and 0xFFFF, productId and 0xFFFF)
}

/**
 * The RTL-SDR sticks the aircraft receiver may open: `res/xml/adsb_device_filter.xml`, whose
 * IDs are librtlsdr's own table of known sticks (cited in that file). A USB device that is not
 * in it is never opened, asked for permission or touched in any way by the receiver.
 */
class RtlSdrDeviceFilter(val ids: Set<UsbId>) {

    fun matches(vendorId: Int, productId: Int): Boolean = UsbId(vendorId and 0xFFFF, productId and 0xFFFF) in ids

    companion object {
        private const val TAG = "RtlSdrDeviceFilter"

        @Volatile private var cached: RtlSdrDeviceFilter? = null

        /** The filter from resources, read once per process. Empty (matches nothing) if unreadable. */
        fun load(context: Context): RtlSdrDeviceFilter = cached ?: synchronized(this) {
            cached ?: try {
                context.resources.getXml(R.xml.adsb_device_filter).use { parse(it) }
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the RTL-SDR device filter: ${e.message}")
                RtlSdrDeviceFilter(emptySet())
            }.also { cached = it }
        }

        /** `<usb-device vendor-id=".." product-id=".."/>` entries; entries missing either ID are skipped. */
        fun parse(parser: XmlPullParser): RtlSdrDeviceFilter {
            val ids = LinkedHashSet<UsbId>()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "usb-device") {
                    val vendor = parseId(parser.getAttributeValue(null, "vendor-id"))
                    val product = parseId(parser.getAttributeValue(null, "product-id"))
                    if (vendor != null && product != null) ids += UsbId(vendor, product)
                }
                event = parser.next()
            }
            return RtlSdrDeviceFilter(ids)
        }

        /** "0x0bda" or decimal "3034", as Android's own USB device filter accepts them. */
        fun parseId(value: String?): Int? {
            val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val number = if (text.startsWith("0x", ignoreCase = true)) text.substring(2).toIntOrNull(16) else text.toIntOrNull()
            return number?.takeIf { it in 0..0xFFFF }
        }
    }
}
