package com.flockyou.data.cameras

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.IOException
import java.io.StringReader
import java.io.StringWriter

/**
 * Dataset metadata as JSON in the store header. Written and read with the streaming API
 * (no reflection, so nothing here depends on ProGuard keep rules).
 */
internal object KnownCameraMetaCodec {

    fun encode(info: KnownCameraDatasetInfo): String {
        val text = StringWriter()
        JsonWriter(text).use { json ->
            json.beginObject()
            json.name("alprCount").value(info.alprCount.toLong())
            json.name("updatedAt").value(info.updatedAt)
            json.name("sources").beginArray()
            for (source in info.sources) {
                json.beginObject()
                json.name("name").value(source.name)
                json.name("importedAt").value(source.importedAt)
                json.name("format").value(source.format)
                json.name("pointCount").value(source.pointCount.toLong())
                json.endObject()
            }
            json.endArray()
            json.endObject()
        }
        return text.toString()
    }

    /** [KnownCameraDatasetInfo.totalCount] is not part of the JSON; the caller fills it in. */
    @Throws(IOException::class)
    fun decode(text: String): KnownCameraDatasetInfo {
        var alprCount = 0
        var updatedAt = 0L
        val sources = ArrayList<KnownCameraSource>()
        try {
            JsonReader(StringReader(text)).use { json ->
                json.beginObject()
                while (json.hasNext()) {
                    when (json.nextName()) {
                        "alprCount" -> alprCount = json.nextInt()
                        "updatedAt" -> updatedAt = json.nextLong()
                        "sources" -> {
                            json.beginArray()
                            while (json.hasNext()) sources.add(readSource(json))
                            json.endArray()
                        }
                        else -> json.skipValue()
                    }
                }
                json.endObject()
            }
        } catch (e: IllegalStateException) {
            throw IOException("Bad dataset metadata", e)
        } catch (e: NumberFormatException) {
            throw IOException("Bad dataset metadata", e)
        }
        return KnownCameraDatasetInfo(0, alprCount, updatedAt, sources)
    }

    private fun readSource(json: JsonReader): KnownCameraSource {
        var name = ""
        var importedAt = 0L
        var format = ""
        var pointCount = 0
        json.beginObject()
        while (json.hasNext()) {
            val key = json.nextName()
            if (json.peek() == JsonToken.NULL) {
                json.nextNull()
                continue
            }
            when (key) {
                "name" -> name = json.nextString()
                "importedAt" -> importedAt = json.nextLong()
                "format" -> format = json.nextString()
                "pointCount" -> pointCount = json.nextInt()
                else -> json.skipValue()
            }
        }
        json.endObject()
        return KnownCameraSource(name, importedAt, format, pointCount)
    }
}
