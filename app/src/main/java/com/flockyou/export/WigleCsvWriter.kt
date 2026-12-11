package com.flockyou.export

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.export.ExportEscaping.csvRfc4180

/**
 * Writes observations in the WiGLE CSV format, version 1.6, so the user can upload the file to
 * wigle.net themselves. The app never contacts WiGLE: this is a file writer only. Pure Kotlin.
 *
 * Format source: https://api.wigle.net/csvFormat.html ("WiGLE CSV Format v1.6", read 2026-12).
 * It specifies UTF-8, RFC 4180 escaping, a pre-header row
 *
 *   WigleWifi-1.6,appRelease=..,model=..,release=..,device=..,display=..,board=..,brand=..,star=Sol,body=3,subBody=0
 *
 * then the fixed header [HEADER], then one row per observation. Timestamps are UTC in
 * `YYYY-MM-DD hh:mm:ss`. Only the 1.6 layout is written: that page documents no other version,
 * so the older 1.4 column set could not be verified and is deliberately not produced.
 *
 * What this app can fill in:
 *  - WiFi: BSSID, SSID, RSSI, position. Channel/frequency/capabilities only for detections whose
 *    raw data carries them (Flipper WiFi); otherwise blank, because detection rows do not store them.
 *  - Bluetooth LE: address, name, RSSI, position, and the manufacturer ID when the raw
 *    advertisement lists one. Channel is 0 as the format requires.
 *  - Cell: rows from the seen-cell-tower table, when operator, area code and cell ID are all known.
 *  - Altitude and accuracy are not stored by the app and are left blank.
 *
 * Each row is one observation: the time is the device's last sighting, which is the moment the
 * stored RSSI and position were recorded. Rows without a position are skipped (WiGLE cannot
 * place them), and so are rows whose macAddress is not a hardware address (see [wigleAddress]). Text is not rewritten to defuse spreadsheet formulas, since WiGLE needs the
 * exact SSID; open the file in a spreadsheet with that in mind.
 */
object WigleCsvWriter {

    const val FORMAT_VERSION = "WigleWifi-1.6"
    const val HEADER =
        "MAC,SSID,AuthMode,FirstSeen,Channel,Frequency,RSSI,CurrentLatitude,CurrentLongitude," +
            "AltitudeMeters,AccuracyMeters,RCOIs,MfgrId,Type"

    /** Values for the pre-header row. Empty strings are allowed. */
    data class DeviceInfo(
        val appRelease: String,
        val model: String,
        val release: String,
        val device: String,
        val display: String,
        val board: String,
        val brand: String
    )

    /** A cell tower observation, mapped from the app's seen-cell-tower table by the caller. */
    data class CellObservation(
        val mcc: String?,
        val mnc: String?,
        /** LAC (2G/3G) or TAC (4G/5G). */
        val areaCode: Int?,
        val cellId: String?,
        /** The app's network type label, e.g. "LTE (4G)". */
        val networkType: String?,
        val operatorName: String?,
        val timeMs: Long,
        val signalDbm: Int,
        val latitude: Double?,
        val longitude: Double?
    )

    data class Result(val csv: String, val wifiRows: Int, val bleRows: Int, val cellRows: Int, val skipped: Int) {
        val rowCount: Int get() = wifiRows + bleRows + cellRows
    }

    /**
     * WiGLE rows are keyed by a real BSSID / Bluetooth address. The detection macAddress column
     * also holds row keys that are not addresses (raw-frame "rts-cts-flood:..." / "probe-for:...",
     * sniffer-board "esp-rf-...", anomaly UUIDs, peer tokens; see [DetectionAddress]); WiGLE would
     * reject those, so such rows are skipped and counted in [Result.skipped]. Addresses written
     * with "-" separators are normalised to ":".
     */
    internal fun wigleAddress(d: Detection): String? =
        DetectionAddress.deviceAddressOrNull(d.macAddress)?.replace('-', ':')?.lowercase()
    private val CHANNEL_REGEX = Regex("(?:^|[,\\s])channel:(\\d{1,3})(?:[,\\s]|$)")
    private val SECURITY_REGEX = Regex("(?:^|[,\\s])security:([A-Za-z0-9_]+)(?:[,\\s]|$)")
    // Line written by BleDetectionHandler.formatRawBleData: "  0x004C: <hex>"
    private val BLE_MFGR_REGEX = Regex("(?m)^\\s*0x([0-9A-Fa-f]{4}):")

    fun write(detections: List<Detection>, cells: List<CellObservation>, device: DeviceInfo): Result {
        val sb = StringBuilder()
        sb.append(preHeader(device)).append('\n').append(HEADER).append('\n')
        var wifi = 0
        var ble = 0
        var cell = 0
        var skipped = 0

        detections.sortedBy { it.lastSeenTimestamp }.forEach { d ->
            val row = when (d.protocol) {
                DetectionProtocol.WIFI -> wifiRow(d)
                DetectionProtocol.BLUETOOTH_LE -> bleRow(d)
                else -> return@forEach // not a WiGLE record type; cell rows come from [cells]
            }
            if (row == null) {
                skipped++
            } else {
                sb.append(row).append('\n')
                if (d.protocol == DetectionProtocol.WIFI) wifi++ else ble++
            }
        }
        cells.sortedBy { it.timeMs }.forEach { c ->
            val row = cellRow(c)
            if (row == null) skipped++ else {
                sb.append(row).append('\n')
                cell++
            }
        }
        return Result(sb.toString(), wifi, ble, cell, skipped)
    }

    internal fun preHeader(device: DeviceInfo): String = listOf(
        FORMAT_VERSION,
        "appRelease=${device.appRelease}",
        "model=${device.model}",
        "release=${device.release}",
        "device=${device.device}",
        "display=${device.display}",
        "board=${device.board}",
        "brand=${device.brand}",
        "star=Sol",
        "body=3",
        "subBody=0"
    ).joinToString(",") { csvRfc4180(oneLine(it)) }

    private fun wifiRow(d: Detection): String? {
        val mac = wigleAddress(d) ?: return null
        val lat = d.latitude ?: return null
        val lon = d.longitude ?: return null
        val channel = d.rawData?.let { CHANNEL_REGEX.find(it) }?.groupValues?.get(1)?.toIntOrNull()
        val security = d.rawData?.let { SECURITY_REGEX.find(it) }?.groupValues?.get(1)
        return row(
            key = mac,
            name = d.ssid.orEmpty(),
            capabilities = security?.let { "[$it]" }.orEmpty(),
            timeMs = d.lastSeenTimestamp,
            channel = channel?.toString().orEmpty(),
            frequency = channel?.let(::wifiChannelToFrequencyMhz)?.toString().orEmpty(),
            rssi = d.rssi,
            lat = lat,
            lon = lon,
            mfgrId = "",
            type = "WIFI"
        )
    }

    private fun bleRow(d: Detection): String? {
        val mac = wigleAddress(d) ?: return null
        val lat = d.latitude ?: return null
        val lon = d.longitude ?: return null
        val mfgr = d.rawData?.let { BLE_MFGR_REGEX.find(it) }?.groupValues?.get(1)?.toIntOrNull(16)
        return row(
            key = mac,
            name = d.deviceName.orEmpty(),
            capabilities = "[LE]",
            timeMs = d.lastSeenTimestamp,
            channel = "0",
            frequency = "",
            rssi = d.rssi,
            lat = lat,
            lon = lon,
            mfgrId = mfgr?.toString().orEmpty(),
            type = "BLE"
        )
    }

    private fun cellRow(c: CellObservation): String? {
        val type = wigleCellType(c.networkType) ?: return null
        val mcc = c.mcc?.trim()?.takeIf { it.length == 3 && it.all(Char::isDigit) } ?: return null
        val mnc = c.mnc?.trim()?.takeIf { it.length in 2..3 && it.all(Char::isDigit) } ?: return null
        val area = c.areaCode ?: return null
        val cellId = c.cellId?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
        val lat = c.latitude ?: return null
        val lon = c.longitude ?: return null
        val operator = mcc + mnc
        return row(
            key = "${operator}_${area}_$cellId",
            name = c.operatorName.orEmpty(),
            capabilities = "$type;$operator",
            timeMs = c.timeMs,
            channel = "",
            frequency = "",
            rssi = c.signalDbm,
            lat = lat,
            lon = lon,
            mfgrId = "",
            type = type
        )
    }

    @Suppress("LongParameterList")
    private fun row(
        key: String, name: String, capabilities: String, timeMs: Long, channel: String, frequency: String,
        rssi: Int, lat: Double, lon: Double, mfgrId: String, type: String
    ): String = listOf(
        csvRfc4180(key),
        csvRfc4180(oneLine(name)),
        csvRfc4180(capabilities),
        ExportEscaping.sqlUtc(timeMs),
        channel,
        frequency,
        rssi.toString(),
        ExportEscaping.coordinate(lat),
        ExportEscaping.coordinate(lon),
        "", // AltitudeMeters: not stored
        "", // AccuracyMeters: not stored
        "", // RCOIs
        mfgrId,
        type
    ).joinToString(",")

    /** Names may carry control characters; a row must stay on one line for line-based readers. */
    private fun oneLine(value: String): String =
        ExportEscaping.stripXmlIllegal(value).replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')

    /**
     * WiGLE cell row types are CDMA, WCDMA, GSM, LTE and NR. CDMA is keyed by
     * System_Network_BaseStation, which the app does not record, so CDMA cells are skipped.
     */
    internal fun wigleCellType(networkType: String?): String? {
        val name = networkType?.substringBefore(' ')?.uppercase() ?: return null
        return when (name) {
            "GSM", "GPRS", "EDGE" -> "GSM"
            "UMTS", "HSDPA", "HSUPA", "HSPA", "HSPA+", "TD-SCDMA" -> "WCDMA"
            "LTE" -> "LTE"
            "NR" -> "NR"
            else -> null
        }
    }

    /** IEEE 802.11 channel numbering: centre frequency in MHz for 2.4 GHz and 5 GHz channels. */
    internal fun wifiChannelToFrequencyMhz(channel: Int): Int? = when (channel) {
        in 1..13 -> 2407 + 5 * channel
        14 -> 2484
        in 32..177 -> 5000 + 5 * channel
        else -> null
    }
}
