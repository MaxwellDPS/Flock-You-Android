package com.flockyou.capture

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * Line codec of the scan capture format: one JSON object per line, header first.
 *
 * Written by hand over Gson's tree model instead of reflection so the wire names are fixed
 * here (R8 renaming cannot change them) and a line with a wrong field type is rejected as
 * malformed instead of producing a half-filled object.
 *
 * Reading is defensive because captures are imported from user-picked files: a malformed or
 * oversized line, or an event type this build does not know, is skipped and counted, never
 * thrown. Only a missing/foreign header or a newer format version rejects the whole file.
 */
object CaptureCodec {

    // ==================== Encoding ====================

    fun encodeHeader(header: CaptureHeader): String {
        val o = JsonObject()
        o.addProperty("type", CaptureFormat.TYPE_HEADER)
        o.addProperty("format", CaptureFormat.FORMAT_ID)
        o.addProperty("version", header.version)
        o.addProperty("createdAtMs", header.createdAtMs)
        o.addProperty("appVersion", header.appVersion)
        o.addProperty("appVersionCode", header.appVersionCode)
        o.addProperty("deviceModel", header.deviceModel)
        o.addProperty("sdkInt", header.sdkInt)
        o.addProperty("privilegeMode", header.privilegeMode)
        val options = JsonObject()
        options.addProperty("redacted", header.options.redacted)
        options.addProperty("location", header.options.locationMode.wireName)
        options.addProperty("maxBytes", header.options.maxBytes)
        options.addProperty("maxDurationMs", header.options.maxDurationMs)
        o.add("options", options)
        o.add("sources", JsonArray().also { a -> header.sources.forEach { a.add(it) } })
        return o.toString()
    }

    fun encodeEnd(end: CaptureEnd): String {
        val o = JsonObject()
        o.addProperty("type", CaptureFormat.TYPE_END)
        o.addProperty("t", end.t)
        o.addProperty("events", end.events)
        o.addProperty("reason", end.reason)
        return o.toString()
    }

    fun encodeEvent(event: CaptureEvent): String {
        val o = JsonObject()
        o.addProperty("t", event.t)
        o.addProperty("type", event.type)
        when (event) {
            is CaptureEvent.Ble -> {
                o.addProperty("addr", event.address)
                o.addProperty("rssi", event.rssi)
                event.name?.let { o.addProperty("name", it) }
                if (event.serviceUuids.isNotEmpty()) {
                    o.add("uuids", JsonArray().also { a -> event.serviceUuids.forEach { a.add(it) } })
                }
                if (event.manufacturerData.isNotEmpty()) {
                    val mfr = JsonObject()
                    event.manufacturerData.toSortedMap().forEach { (id, hex) ->
                        mfr.addProperty("%04X".format(id and 0xFFFF), hex)
                    }
                    o.add("mfr", mfr)
                }
                event.fastPairServiceData?.let { o.addProperty("fp", it) }
                event.rawHex?.let { o.addProperty("raw", it) }
                event.connectable?.let { o.addProperty("conn", it) }
                event.txPower?.let { o.addProperty("tx", it) }
            }
            is CaptureEvent.Wifi -> {
                val aps = JsonArray()
                event.accessPoints.forEach { ap ->
                    val a = JsonObject()
                    a.addProperty("ssid", ap.ssid)
                    a.addProperty("bssid", ap.bssid)
                    a.addProperty("freq", ap.frequency)
                    a.addProperty("level", ap.level)
                    a.addProperty("caps", ap.capabilities)
                    a.addProperty("hidden", ap.hidden)
                    aps.add(a)
                }
                o.add("aps", aps)
            }
            is CaptureEvent.Cell -> {
                event.cellId?.let { o.addProperty("cid", it) }
                event.lac?.let { o.addProperty("lac", it) }
                event.tac?.let { o.addProperty("tac", it) }
                event.mcc?.let { o.addProperty("mcc", it) }
                event.mnc?.let { o.addProperty("mnc", it) }
                o.addProperty("dbm", event.signalDbm)
                o.addProperty("net", event.networkType)
            }
            is CaptureEvent.Location -> {
                o.addProperty("lat", event.latitude)
                o.addProperty("lon", event.longitude)
                event.accuracyM?.let { o.addProperty("acc", it) }
            }
            is CaptureEvent.Gnss -> {
                o.addProperty("sats", event.satellites)
                o.addProperty("used", event.usedInFix)
                event.cn0Mean?.let { o.addProperty("cn0Mean", it) }
                event.cn0Min?.let { o.addProperty("cn0Min", it) }
                event.cn0Max?.let { o.addProperty("cn0Max", it) }
                event.cn0Variance?.let { o.addProperty("cn0Var", it) }
                if (event.byConstellation.isNotEmpty()) {
                    val c = JsonObject()
                    event.byConstellation.toSortedMap().forEach { (name, count) -> c.addProperty(name, count) }
                    o.add("const", c)
                }
            }
            is CaptureEvent.Ultrasonic -> {
                event.medianDb?.let { o.addProperty("medianDb", it) }
                val peaks = JsonArray()
                event.peaks.forEach { p ->
                    val a = JsonObject()
                    a.addProperty("hz", p.frequencyHz)
                    a.addProperty("db", p.amplitudeDb)
                    peaks.add(a)
                }
                o.add("peaks", peaks)
            }
        }
        return o.toString()
    }

    // ==================== Decoding ====================

    /** A decoded line. */
    sealed class Line {
        data class Header(val header: CaptureHeader) : Line()
        data class Event(val event: CaptureEvent) : Line()
        data class End(val end: CaptureEnd) : Line()

        /** Well-formed JSON object of a type this build does not know (newer minor addition). */
        data class Unknown(val type: String) : Line()

        /** Not a usable line; the caller skips it. */
        object Malformed : Line()

        /** Blank line. */
        object Blank : Line()
    }

    /**
     * Decode one line. Never throws for bad input, with one exception: a header that names
     * another format or a newer version throws [CaptureFormatException], because nothing
     * after it can be trusted.
     */
    fun decodeLine(line: String): Line {
        if (line.isBlank()) return Line.Blank
        if (line.length > CaptureFormat.MAX_LINE_CHARS) return Line.Malformed
        val obj = try {
            JsonParser.parseString(line).takeIf { it.isJsonObject }?.asJsonObject
        } catch (e: Exception) {
            null
        } ?: return Line.Malformed
        val type = obj.string("type") ?: return Line.Malformed
        if (type == CaptureFormat.TYPE_HEADER) return Line.Header(decodeHeader(obj))
        return try {
            when (type) {
                CaptureFormat.TYPE_END -> Line.End(
                    CaptureEnd(
                        t = obj.long("t") ?: 0L,
                        events = obj.long("events") ?: 0L,
                        reason = obj.string("reason") ?: "unknown"
                    )
                )
                CaptureFormat.TYPE_BLE -> decodeBle(obj)
                CaptureFormat.TYPE_WIFI -> decodeWifi(obj)
                CaptureFormat.TYPE_CELL -> decodeCell(obj)
                CaptureFormat.TYPE_LOCATION -> decodeLocation(obj)
                CaptureFormat.TYPE_GNSS -> decodeGnss(obj)
                CaptureFormat.TYPE_ULTRASONIC -> decodeUltrasonic(obj)
                else -> Line.Unknown(type)
            }
        } catch (e: Exception) {
            // Wrong field type (e.g. a string where a number belongs)
            Line.Malformed
        }
    }

    private fun decodeHeader(obj: JsonObject): CaptureHeader {
        val format = obj.string("format")
        if (format != CaptureFormat.FORMAT_ID) {
            throw CaptureFormatException("Not a Flock-You scan capture (format=${format ?: "missing"})")
        }
        val version = try { obj.int("version") } catch (e: Exception) { null }
            ?: throw CaptureFormatException("Capture header has no version")
        if (version < 1 || version > CaptureFormat.VERSION) {
            throw CaptureFormatException(
                "Capture format version $version is not supported (this build reads up to ${CaptureFormat.VERSION})"
            )
        }
        return try {
            val options = obj.get("options")?.takeIf { it.isJsonObject }?.asJsonObject
            CaptureHeader(
                version = version,
                createdAtMs = obj.long("createdAtMs") ?: 0L,
                appVersion = obj.string("appVersion") ?: "",
                appVersionCode = obj.long("appVersionCode") ?: 0L,
                deviceModel = obj.string("deviceModel") ?: "",
                sdkInt = obj.int("sdkInt") ?: 0,
                privilegeMode = obj.string("privilegeMode") ?: "",
                options = CaptureOptions(
                    redacted = options?.bool("redacted") ?: false,
                    locationMode = CaptureLocationMode.fromWire(options?.string("location")),
                    maxBytes = options?.long("maxBytes") ?: 0L,
                    maxDurationMs = options?.long("maxDurationMs") ?: 0L
                ),
                sources = obj.array("sources")?.mapNotNull { it.asStringOrNull() } ?: emptyList()
            )
        } catch (e: CaptureFormatException) {
            throw e
        } catch (e: Exception) {
            throw CaptureFormatException("Capture header is malformed")
        }
    }

    private fun decodeBle(obj: JsonObject): Line {
        val t = obj.long("t") ?: return Line.Malformed
        val address = obj.string("addr") ?: return Line.Malformed
        val rssi = obj.int("rssi") ?: return Line.Malformed
        val mfr = LinkedHashMap<Int, String>()
        obj.get("mfr")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (key, value) ->
            val id = key.toIntOrNull(16) ?: return Line.Malformed
            val hex = value.asStringOrNull() ?: return Line.Malformed
            if (!isHex(hex)) return Line.Malformed
            mfr[id] = hex.uppercase()
        }
        val fp = obj.string("fp")
        val raw = obj.string("raw")
        if ((fp != null && !isHex(fp)) || (raw != null && !isHex(raw))) return Line.Malformed
        return Line.Event(
            CaptureEvent.Ble(
                t = t,
                address = address,
                rssi = rssi,
                name = obj.string("name"),
                serviceUuids = obj.array("uuids")?.mapNotNull { it.asStringOrNull() } ?: emptyList(),
                manufacturerData = mfr,
                fastPairServiceData = fp?.uppercase(),
                rawHex = raw?.uppercase(),
                connectable = obj.bool("conn"),
                txPower = obj.int("tx")
            )
        )
    }

    private fun decodeWifi(obj: JsonObject): Line {
        val t = obj.long("t") ?: return Line.Malformed
        val aps = obj.array("aps") ?: return Line.Malformed
        val list = ArrayList<CaptureWifiAp>(aps.size())
        for (element in aps) {
            val a = element.takeIf { it.isJsonObject }?.asJsonObject ?: return Line.Malformed
            val ssid = a.string("ssid") ?: ""
            list.add(
                CaptureWifiAp(
                    ssid = ssid,
                    bssid = a.string("bssid") ?: return Line.Malformed,
                    frequency = a.int("freq") ?: 0,
                    level = a.int("level") ?: return Line.Malformed,
                    capabilities = a.string("caps") ?: "",
                    hidden = a.bool("hidden") ?: ssid.isEmpty()
                )
            )
        }
        return Line.Event(CaptureEvent.Wifi(t, list))
    }

    private fun decodeCell(obj: JsonObject): Line {
        return Line.Event(
            CaptureEvent.Cell(
                t = obj.long("t") ?: return Line.Malformed,
                cellId = obj.long("cid"),
                lac = obj.int("lac"),
                tac = obj.int("tac"),
                mcc = obj.string("mcc"),
                mnc = obj.string("mnc"),
                signalDbm = obj.int("dbm") ?: return Line.Malformed,
                networkType = obj.int("net") ?: 0
            )
        )
    }

    private fun decodeLocation(obj: JsonObject): Line {
        val lat = obj.double("lat") ?: return Line.Malformed
        val lon = obj.double("lon") ?: return Line.Malformed
        if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return Line.Malformed
        return Line.Event(
            CaptureEvent.Location(
                t = obj.long("t") ?: return Line.Malformed,
                latitude = lat,
                longitude = lon,
                accuracyM = obj.double("acc")?.toFloat()
            )
        )
    }

    private fun decodeGnss(obj: JsonObject): Line {
        val byConstellation = LinkedHashMap<String, Int>()
        obj.get("const")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (name, count) ->
            byConstellation[name] = count.asInt
        }
        return Line.Event(
            CaptureEvent.Gnss(
                t = obj.long("t") ?: return Line.Malformed,
                satellites = obj.int("sats") ?: return Line.Malformed,
                usedInFix = obj.int("used") ?: 0,
                cn0Mean = obj.double("cn0Mean"),
                cn0Min = obj.double("cn0Min"),
                cn0Max = obj.double("cn0Max"),
                cn0Variance = obj.double("cn0Var"),
                byConstellation = byConstellation
            )
        )
    }

    private fun decodeUltrasonic(obj: JsonObject): Line {
        val peaks = obj.array("peaks")?.map { element ->
            val p = element.asJsonObject
            CaptureUltrasonicPeak(
                frequencyHz = p.int("hz") ?: return Line.Malformed,
                amplitudeDb = p.double("db") ?: return Line.Malformed
            )
        } ?: emptyList()
        return Line.Event(
            CaptureEvent.Ultrasonic(
                t = obj.long("t") ?: return Line.Malformed,
                medianDb = obj.double("medianDb"),
                peaks = peaks
            )
        )
    }

    // ==================== Whole-file reading ====================

    /** Result of reading a capture. */
    data class Capture(
        val header: CaptureHeader,
        /** Events in file order with non-decreasing, non-negative [CaptureEvent.t]. */
        val events: List<CaptureEvent>,
        /** Present when the recording was finished cleanly. */
        val end: CaptureEnd?,
        val malformedLines: Int,
        val unknownTypeLines: Int,
        /** True when reading stopped at [maxEvents] or the stream ended abruptly (truncated gzip). */
        val truncated: Boolean
    ) {
        val durationMs: Long get() = events.lastOrNull()?.t ?: 0L
        fun countOf(type: String): Int = events.count { it.type == type }
    }

    /**
     * Read a capture from [input], which may be gzip-compressed or plain JSONL (detected from
     * the gzip magic bytes). The stream is closed.
     *
     * @throws CaptureFormatException if the first non-blank line is not a supported header
     */
    fun read(input: InputStream, maxEvents: Int = DEFAULT_MAX_EVENTS): Capture {
        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        val isGzip = b0 == 0x1F && b1 == 0x8B
        val stream: InputStream = try {
            if (isGzip) GZIPInputStream(buffered) else buffered
        } catch (e: java.io.IOException) {
            buffered.close()
            throw CaptureFormatException("Capture is unreadable: ${e.message}")
        }

        var header: CaptureHeader? = null
        var end: CaptureEnd? = null
        val events = ArrayList<CaptureEvent>()
        var malformed = 0
        var unknown = 0
        var truncated = false
        var lastT = 0L

        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            try {
                while (true) {
                    val line = readBoundedLine(reader) ?: break
                    val decoded = if (line === OVERSIZED) Line.Malformed else decodeLine(line)
                    if (header == null) {
                        when (decoded) {
                            is Line.Blank -> continue
                            is Line.Header -> { header = decoded.header; continue }
                            else -> throw CaptureFormatException("Capture does not start with a header line")
                        }
                    }
                    when (decoded) {
                        is Line.Event -> {
                            if (events.size >= maxEvents) { truncated = true; break }
                            // Keep time monotonic: a negative or backwards time would make
                            // the replayer wait a negative (or enormous) interval.
                            val t = decoded.event.t.coerceAtLeast(lastT)
                            lastT = t
                            events.add(if (t == decoded.event.t) decoded.event else decoded.event.withTime(t))
                        }
                        is Line.End -> end = decoded.end
                        is Line.Unknown -> unknown++
                        is Line.Malformed -> malformed++
                        is Line.Header -> malformed++ // a second header is not valid
                        is Line.Blank -> Unit
                    }
                }
            } catch (e: CaptureFormatException) {
                throw e
            } catch (e: java.io.IOException) {
                // A recording that was cut off (process killed) ends in an incomplete gzip
                // stream. Everything read so far is still good.
                if (header == null) throw CaptureFormatException("Capture is unreadable: ${e.message}")
                truncated = true
            }
        }
        val h = header ?: throw CaptureFormatException("Capture is empty")
        return Capture(h, events, end, malformed, unknown, truncated)
    }

    const val DEFAULT_MAX_EVENTS = 500_000

    private val OVERSIZED = String(charArrayOf('!'))

    /**
     * Like BufferedReader.readLine() but never buffers more than [CaptureFormat.MAX_LINE_CHARS]
     * of one line: the rest of an oversized line is discarded and [OVERSIZED] returned, so a
     * hostile file with one endless line cannot exhaust memory.
     */
    private fun readBoundedLine(reader: BufferedReader): String? {
        val sb = StringBuilder()
        var oversized = false
        var sawAny = false
        while (true) {
            val c = reader.read()
            if (c < 0) break
            sawAny = true
            if (c == '\n'.code) return if (oversized) OVERSIZED else sb.toString()
            if (c == '\r'.code) continue
            if (sb.length < CaptureFormat.MAX_LINE_CHARS) sb.append(c.toChar()) else oversized = true
        }
        if (!sawAny) return null
        return if (oversized) OVERSIZED else sb.toString()
    }

    private fun CaptureEvent.withTime(t: Long): CaptureEvent = when (this) {
        is CaptureEvent.Ble -> copy(t = t)
        is CaptureEvent.Wifi -> copy(t = t)
        is CaptureEvent.Cell -> copy(t = t)
        is CaptureEvent.Location -> copy(t = t)
        is CaptureEvent.Gnss -> copy(t = t)
        is CaptureEvent.Ultrasonic -> copy(t = t)
    }

    // ==================== JSON helpers ====================

    private fun isHex(s: String): Boolean =
        s.length % 2 == 0 && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun JsonElement.asStringOrNull(): String? =
        if (isJsonPrimitive && asJsonPrimitive.isString) asString else null

    private fun JsonObject.primitive(name: String) =
        get(name)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive

    private fun JsonObject.string(name: String): String? = primitive(name)?.takeIf { it.isString }?.asString
    private fun JsonObject.long(name: String): Long? = primitive(name)?.takeIf { it.isNumber }?.asLong
    private fun JsonObject.int(name: String): Int? = primitive(name)?.takeIf { it.isNumber }?.asInt
    private fun JsonObject.double(name: String): Double? = primitive(name)?.takeIf { it.isNumber }?.asDouble
    private fun JsonObject.bool(name: String): Boolean? = primitive(name)?.takeIf { it.isBoolean }?.asBoolean
    private fun JsonObject.array(name: String): JsonArray? = get(name)?.takeIf { it.isJsonArray }?.asJsonArray
}
