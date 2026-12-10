package com.flockyou.detection.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonSerializationContext
import com.google.gson.JsonSerializer
import java.lang.reflect.Type

/**
 * Gson (de)serializer for [ProtocolConfigWrapper].
 *
 * [ProtocolConfig] is a sealed (abstract) class, so plain Gson cannot instantiate the
 * `config` field when reading: every load of a saved or imported [DetectionConfig] threw,
 * was caught, and silently fell back to the defaults - user changes were lost on restart.
 * The wrapper's `type` discriminator selects the concrete class instead.
 */
internal class ProtocolConfigWrapperAdapter :
    JsonSerializer<ProtocolConfigWrapper>,
    JsonDeserializer<ProtocolConfigWrapper> {

    override fun serialize(
        src: ProtocolConfigWrapper,
        typeOfSrc: Type,
        context: JsonSerializationContext
    ): JsonElement {
        val obj = JsonObject()
        obj.addProperty(FIELD_TYPE, src.type.name)
        // Serialize with the runtime class so all subclass fields are written
        obj.add(FIELD_CONFIG, context.serialize(src.config, src.config.javaClass))
        return obj
    }

    override fun deserialize(
        json: JsonElement,
        typeOfT: Type,
        context: JsonDeserializationContext
    ): ProtocolConfigWrapper {
        if (!json.isJsonObject) throw JsonParseException("ProtocolConfigWrapper must be an object")
        val obj = json.asJsonObject
        val typeName = obj.get(FIELD_TYPE)?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw JsonParseException("ProtocolConfigWrapper missing type")
        val type = try {
            ProtocolConfigType.valueOf(typeName)
        } catch (e: IllegalArgumentException) {
            throw JsonParseException("Unknown protocol config type: $typeName")
        }
        val configJson = obj.get(FIELD_CONFIG)
        val config: ProtocolConfig? = if (configJson != null && configJson.isJsonObject) {
            context.deserialize(configJson, concreteClass(type))
        } else {
            null
        }
        return ProtocolConfigWrapper(type, config ?: defaultFor(type))
    }

    private fun concreteClass(type: ProtocolConfigType): Class<out ProtocolConfig> = when (type) {
        ProtocolConfigType.BLE -> BleProtocolConfig::class.java
        ProtocolConfigType.WIFI -> WifiProtocolConfig::class.java
        ProtocolConfigType.CELLULAR -> CellularProtocolConfig::class.java
        ProtocolConfigType.SATELLITE -> SatelliteProtocolConfig::class.java
        ProtocolConfigType.ULTRASONIC -> UltrasonicProtocolConfig::class.java
        ProtocolConfigType.GNSS -> GnssProtocolConfig::class.java
        ProtocolConfigType.RF -> RfProtocolConfig::class.java
    }

    private fun defaultFor(type: ProtocolConfigType): ProtocolConfig = when (type) {
        ProtocolConfigType.BLE -> BleProtocolConfig()
        ProtocolConfigType.WIFI -> WifiProtocolConfig()
        ProtocolConfigType.CELLULAR -> CellularProtocolConfig()
        ProtocolConfigType.SATELLITE -> SatelliteProtocolConfig()
        ProtocolConfigType.ULTRASONIC -> UltrasonicProtocolConfig()
        ProtocolConfigType.GNSS -> GnssProtocolConfig()
        ProtocolConfigType.RF -> RfProtocolConfig()
    }

    private companion object {
        const val FIELD_TYPE = "type"
        const val FIELD_CONFIG = "config"
    }
}

/** Register the polymorphic [ProtocolConfigWrapper] adapter on a Gson builder. */
internal fun GsonBuilder.registerProtocolConfigAdapters(): GsonBuilder =
    registerTypeAdapter(ProtocolConfigWrapper::class.java, ProtocolConfigWrapperAdapter())
