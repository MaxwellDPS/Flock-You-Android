package com.flockyou.shannon.sdm

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * LTE RRC messages encoded by pycrate from the TS 36.331 ASN.1 module
 * (`tools/rrc_schema/gen_rrc_schema.py` writes the file). Nothing in it was encoded by hand.
 */
object RrcVectors {
    val json: JsonObject by lazy {
        RrcVectors::class.java.getResourceAsStream("lte_rrc_vectors.json")!!.use {
            JsonParser.parseReader(it.reader(Charsets.UTF_8)).asJsonObject
        }
    }

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** A message with chosen content, by its name in the generator's `named_cases`. */
    fun named(name: String): ByteArray = hex(json.getAsJsonObject("named").get(name).asString)
}
