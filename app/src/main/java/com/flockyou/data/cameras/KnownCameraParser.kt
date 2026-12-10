package com.flockyou.data.cameras

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.FilterReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackReader
import java.io.Reader
import java.io.StringReader

/** The file cannot be imported; [message] is shown to the user. */
class KnownCameraImportException(message: String, cause: Throwable? = null) : IOException(message, cause)

data class KnownCameraParseStats(
    val format: String,
    val accepted: Int,
    /** Entries without usable coordinates, non-point geometries, non-surveillance objects. */
    val skipped: Int
)

/**
 * Streaming parsers for camera location files the user picked. Nothing is held in memory
 * beyond the entry being read, so a 100k+ point export costs no more than a small one.
 *
 * Formats (detected from the content, not the file name):
 * - GeoJSON `FeatureCollection` of `Point` features (tags in `properties`, optionally under
 *   `properties.tags`)
 * - OSM Overpass JSON (`elements` with `lat`/`lon`/`tags`; ways with `center`)
 * - a bare JSON array of either of the above entry shapes
 * - CSV with a header row containing latitude and longitude columns
 */
object KnownCameraParser {
    /** Larger files are refused. A 100k-point Overpass export is roughly 25 MB. */
    const val MAX_FILE_BYTES = 128L * 1024 * 1024
    const val MAX_POINTS = 500_000

    /** JSON nesting deeper than this is refused (a real export nests 5 levels). */
    const val MAX_JSON_DEPTH = 32

    private const val MAX_TAGS_PER_ENTRY = 64
    private const val MAX_KEY_LENGTH = 64
    private const val MAX_VALUE_LENGTH = 256
    private const val MAX_CSV_FIELDS = 64
    private const val MAX_CSV_FIELD_LENGTH = 512
    private const val MAX_CSV_HEADER_CHARS = 16 * 1024

    private val OSM_ELEMENT_TYPES = setOf("node", "way", "relation")
    private val LAT_COLUMNS = setOf("lat", "latitude", "y")
    private val LON_COLUMNS = setOf("lon", "lng", "long", "longitude", "x")

    /**
     * Parse [input] and hand every camera to [sink].
     *
     * @throws KnownCameraImportException for malformed, oversized or empty input
     */
    @Throws(KnownCameraImportException::class)
    fun parse(
        input: InputStream,
        maxBytes: Long = MAX_FILE_BYTES,
        maxPoints: Int = MAX_POINTS,
        sink: (KnownCamera) -> Unit
    ): KnownCameraParseStats {
        val counter = Counter(maxPoints, sink)
        val format = try {
            val reader = PushbackReader(
                BufferedReader(InputStreamReader(LimitedInputStream(input, maxBytes), Charsets.UTF_8), 64 * 1024),
                1
            )
            when (val first = firstSignificantChar(reader)) {
                -1 -> throw KnownCameraImportException("The file is empty")
                '{'.code, '['.code -> {
                    reader.unread(first)
                    parseJson(reader, counter)
                }
                else -> {
                    reader.unread(first)
                    parseCsv(reader, counter)
                }
            }
        } catch (e: KnownCameraImportException) {
            throw e
        } catch (e: IOException) {
            // Includes Gson's MalformedJsonException and EOFException
            throw KnownCameraImportException("The file could not be read: ${e.message ?: "malformed data"}", e)
        } catch (e: IllegalStateException) {
            throw KnownCameraImportException("Malformed JSON: ${e.message ?: "unexpected structure"}", e)
        } catch (e: NumberFormatException) {
            throw KnownCameraImportException("Malformed number in file", e)
        }
        if (counter.accepted == 0) {
            throw KnownCameraImportException(
                "No camera locations found (${counter.skipped} entries had no usable position)"
            )
        }
        return KnownCameraParseStats(format, counter.accepted, counter.skipped)
    }

    private class Counter(private val maxPoints: Int, private val sink: (KnownCamera) -> Unit) {
        var accepted = 0
        var skipped = 0

        fun offer(camera: KnownCamera?) {
            if (camera == null) {
                skipped++
                return
            }
            if (accepted >= maxPoints) {
                throw KnownCameraImportException("The file has more than $maxPoints camera locations")
            }
            accepted++
            sink(camera)
        }
    }

    /** Skips a UTF-8 byte order mark and whitespace; the returned char has been consumed. */
    private fun firstSignificantChar(reader: Reader): Int {
        while (true) {
            val c = reader.read()
            if (c == -1) return -1
            if (c == 0xFEFF || c.toChar().isWhitespace()) continue
            return c
        }
    }

    // ==================== JSON (GeoJSON, Overpass) ====================

    private class RawEntry {
        var lat: Double? = null
        var lon: Double? = null
        var id: String? = null
        var objectType: String? = null
        val tags = HashMap<String, String>()
    }

    private fun parseJson(source: Reader, counter: Counter): String {
        val json = JsonReader(DepthLimitedReader(source, MAX_JSON_DEPTH))
        var format: String? = null
        when (json.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                readEntries(json, counter)
                format = "JSON list"
            }
            JsonToken.BEGIN_OBJECT -> {
                json.beginObject()
                while (json.hasNext()) {
                    val name = json.nextName()
                    val isCollection = name == "features" || name == "elements"
                    if (isCollection && json.peek() == JsonToken.BEGIN_ARRAY) {
                        readEntries(json, counter)
                        format = format ?: if (name == "features") "GeoJSON" else "Overpass JSON"
                    } else {
                        json.skipValue()
                    }
                }
                json.endObject()
            }
            else -> Unit
        }
        return format ?: throw KnownCameraImportException(
            "Not a recognised format: the JSON has neither GeoJSON \"features\" nor Overpass \"elements\""
        )
    }

    private fun readEntries(json: JsonReader, counter: Counter) {
        json.beginArray()
        while (json.hasNext()) {
            if (json.peek() != JsonToken.BEGIN_OBJECT) {
                json.skipValue()
                counter.offer(null)
                continue
            }
            val entry = readEntry(json)
            val lat = entry.lat
            val lon = entry.lon
            if (lat == null || lon == null) {
                counter.offer(null)
                continue
            }
            counter.offer(
                KnownCameraTags.toCamera(
                    lat, lon, entry.tags, entryId(entry),
                    requireSurveillanceTag = entry.objectType in OSM_ELEMENT_TYPES
                )
            )
        }
        json.endArray()
    }

    /** Overpass: "node/123". GeoJSON: the feature id as written. */
    private fun entryId(entry: RawEntry): String? {
        val id = entry.id ?: return null
        val type = entry.objectType
        return if (type in OSM_ELEMENT_TYPES) "$type/$id" else id
    }

    /** One GeoJSON feature or one Overpass element. */
    private fun readEntry(json: JsonReader): RawEntry {
        val entry = RawEntry()
        json.beginObject()
        while (json.hasNext()) {
            when (json.nextName()) {
                "lat" -> entry.lat = scalar(json)?.toDoubleOrNull()
                "lon" -> entry.lon = scalar(json)?.toDoubleOrNull()
                "id" -> entry.id = scalar(json)
                "type" -> entry.objectType = scalar(json)
                "tags", "properties" -> readTags(json, entry.tags, allowNested = true)
                "geometry" -> readGeometry(json, entry)
                // Overpass "out center" for ways and relations
                "center" -> readCenter(json, entry)
                else -> json.skipValue()
            }
        }
        json.endObject()
        return entry
    }

    private fun readTags(json: JsonReader, tags: MutableMap<String, String>, allowNested: Boolean) {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return
        }
        json.beginObject()
        while (json.hasNext()) {
            val key = json.nextName()
            when (json.peek()) {
                JsonToken.STRING, JsonToken.NUMBER, JsonToken.BOOLEAN -> {
                    val value = scalar(json)
                    if (value != null && tags.size < MAX_TAGS_PER_ENTRY && key.length <= MAX_KEY_LENGTH) {
                        tags[key.lowercase()] = value.take(MAX_VALUE_LENGTH)
                    }
                }
                // osmtogeojson keeps the OSM tags under properties.tags
                JsonToken.BEGIN_OBJECT ->
                    if (allowNested && key == "tags") readTags(json, tags, allowNested = false) else json.skipValue()
                else -> json.skipValue()
            }
        }
        json.endObject()
    }

    private fun readGeometry(json: JsonReader, entry: RawEntry) {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return
        }
        json.beginObject()
        while (json.hasNext()) {
            if (json.nextName() == "coordinates" && json.peek() == JsonToken.BEGIN_ARRAY) {
                json.beginArray()
                // Only a Point has numbers directly inside "coordinates": [lon, lat(, alt)]
                if (json.hasNext() && json.peek() == JsonToken.NUMBER) {
                    entry.lon = scalar(json)?.toDoubleOrNull()
                    if (json.hasNext() && json.peek() == JsonToken.NUMBER) {
                        entry.lat = scalar(json)?.toDoubleOrNull()
                    }
                }
                while (json.hasNext()) json.skipValue()
                json.endArray()
            } else {
                json.skipValue()
            }
        }
        json.endObject()
    }

    private fun readCenter(json: JsonReader, entry: RawEntry) {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return
        }
        json.beginObject()
        while (json.hasNext()) {
            when (json.nextName()) {
                "lat" -> scalar(json)?.toDoubleOrNull().let { if (entry.lat == null) entry.lat = it }
                "lon" -> scalar(json)?.toDoubleOrNull().let { if (entry.lon == null) entry.lon = it }
                else -> json.skipValue()
            }
        }
        json.endObject()
    }

    /** A string, number or boolean as text; anything else is skipped and yields null. */
    private fun scalar(json: JsonReader): String? = when (json.peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> json.nextString()
        JsonToken.BOOLEAN -> json.nextBoolean().toString()
        else -> {
            json.skipValue()
            null
        }
    }

    // ==================== CSV ====================

    private fun parseCsv(reader: Reader, counter: Counter): String {
        val headerLine = readHeaderLine(reader)
            ?: throw KnownCameraImportException("The file is empty")
        val delimiter = charArrayOf(',', ';', '\t', '|').maxByOrNull { d -> headerLine.count { it == d } } ?: ','

        val header = ArrayList<String>()
        readCsvRecord(StringReader(headerLine), delimiter, header)
        val columns = header.map { it.trim().lowercase().take(MAX_KEY_LENGTH) }
        val latIndex = columns.indexOfFirst { it in LAT_COLUMNS }
        val lonIndex = columns.indexOfFirst { it in LON_COLUMNS }
        if (latIndex < 0 || lonIndex < 0) {
            throw KnownCameraImportException(
                "Not a recognised format: expected GeoJSON, Overpass JSON, or CSV with lat and lon columns"
            )
        }

        val fields = ArrayList<String>()
        val tags = HashMap<String, String>()
        while (readCsvRecord(reader, delimiter, fields)) {
            if (fields.size == 1 && fields[0].isBlank()) continue // blank line
            val lat = fields.getOrNull(latIndex)?.trim()?.toDoubleOrNull()
            val lon = fields.getOrNull(lonIndex)?.trim()?.toDoubleOrNull()
            if (lat == null || lon == null) {
                counter.offer(null)
                continue
            }
            tags.clear()
            for (i in fields.indices) {
                if (i == latIndex || i == lonIndex || i >= columns.size) continue
                val value = fields[i].trim()
                if (value.isNotEmpty() && columns[i].isNotEmpty()) tags[columns[i]] = value
            }
            counter.offer(KnownCameraTags.toCamera(lat, lon, tags, id = null))
        }
        return "CSV"
    }

    private fun readHeaderLine(reader: Reader): String? {
        val sb = StringBuilder()
        while (true) {
            val c = reader.read()
            if (c == -1) break
            if (c == '\n'.code) {
                if (sb.isBlank()) {
                    sb.setLength(0)
                    continue
                }
                break
            }
            if (c == '\r'.code) continue
            if (sb.length >= MAX_CSV_HEADER_CHARS) {
                throw KnownCameraImportException("Not a recognised format: the first line is too long for a CSV header")
            }
            sb.append(c.toChar())
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }

    /**
     * Reads one RFC 4180 record (quoted fields, doubled quotes, embedded newlines) into [out].
     * Over-long fields are truncated and surplus fields dropped rather than buffered.
     *
     * @return false at end of input when no record was read
     */
    internal fun readCsvRecord(reader: Reader, delimiter: Char, out: MutableList<String>): Boolean {
        out.clear()
        val field = StringBuilder()
        var inQuotes = false
        var sawAnything = false

        fun endField() {
            if (out.size < MAX_CSV_FIELDS) out.add(field.toString())
            field.setLength(0)
        }

        while (true) {
            val c = reader.read()
            if (c == -1) {
                if (!sawAnything) return false
                endField()
                return true
            }
            sawAnything = true
            val ch = c.toChar()
            if (inQuotes) {
                if (ch == '"') {
                    val next = reader.read()
                    if (next == '"'.code) {
                        if (field.length < MAX_CSV_FIELD_LENGTH) field.append('"')
                    } else {
                        inQuotes = false
                        when {
                            next == -1 -> {
                                endField()
                                return true
                            }
                            next == delimiter.code -> endField()
                            next == '\n'.code -> {
                                endField()
                                return true
                            }
                            next == '\r'.code -> Unit
                            else -> if (field.length < MAX_CSV_FIELD_LENGTH) field.append(next.toChar())
                        }
                    }
                } else if (field.length < MAX_CSV_FIELD_LENGTH) {
                    field.append(ch)
                }
                continue
            }
            when (ch) {
                '"' -> if (field.isBlank()) {
                    field.setLength(0)
                    inQuotes = true
                } else if (field.length < MAX_CSV_FIELD_LENGTH) {
                    field.append(ch)
                }
                delimiter -> endField()
                '\n' -> {
                    endField()
                    return true
                }
                '\r' -> Unit
                else -> if (field.length < MAX_CSV_FIELD_LENGTH) field.append(ch)
            }
        }
    }

    // ==================== Input guards ====================

    /** Fails once more than [limit] bytes have been read. */
    private class LimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L

        private fun counted(n: Int): Int {
            if (n > 0) {
                count += n
                if (count > limit) {
                    throw KnownCameraImportException("The file is larger than ${limit / (1024 * 1024)} MB")
                }
            }
            return n
        }

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) counted(1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int = counted(super.read(b, off, len))
    }

    /**
     * Refuses JSON nested deeper than [maxDepth]. The JSON reader keeps one stack slot per
     * open bracket, so a file of nothing but `[` would otherwise grow that stack until the
     * process runs out of memory.
     */
    internal class DepthLimitedReader(input: Reader, private val maxDepth: Int) : FilterReader(input) {
        private var depth = 0
        private var inString = false
        private var escaped = false

        private fun track(c: Char) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                return
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> if (++depth > maxDepth) {
                    throw KnownCameraImportException("The JSON is nested too deeply to be a camera export")
                }
                '}', ']' -> if (depth > 0) depth--
            }
        }

        override fun read(): Int {
            val c = super.read()
            if (c >= 0) track(c.toChar())
            return c
        }

        override fun read(cbuf: CharArray, off: Int, len: Int): Int {
            val n = super.read(cbuf, off, len)
            for (i in off until off + maxOf(n, 0)) track(cbuf[i])
            return n
        }
    }
}
