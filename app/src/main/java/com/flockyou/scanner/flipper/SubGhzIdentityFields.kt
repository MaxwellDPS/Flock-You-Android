package com.flockyou.scanner.flipper

/**
 * How a decoded transmitter's identity travels in a sub-GHz detection's raw data
 * (`key:value,...`, written by [FlipperDetectionAdapter]). The Flipper link runs in the main
 * process and the recurrence ledger in the scanning service; the stored detection is what
 * crosses between them. Pure.
 */
object SubGhzIdentityFields {
    const val KEY_IDENTITY = "identity"
    const val KEY_FLAGS = "identity_flags"

    private val IDENTITY = Regex("(?:^|,)$KEY_IDENTITY:([0-9a-f]{16})(?:,|$)")
    private val FLAGS = Regex("(?:^|,)$KEY_FLAGS:(\\d{1,3})(?:,|$)")
    private val FREQUENCY = Regex("(?:^|,)frequency:(\\d{1,10})(?:,|$)")
    private val PROTOCOL_NAME = Regex("(?:^|,)protocol_name:([^,]*)(?:,|$)")

    /** The identity in [rawData], or null when there is none (or it is not well formed). */
    fun identityOf(rawData: String?): SubGhzIdentity? {
        if (rawData.isNullOrEmpty()) return null
        val hex = IDENTITY.find(rawData)?.groupValues?.get(1) ?: return null
        val hash = try {
            java.lang.Long.parseUnsignedLong(hex, 16)
        } catch (e: NumberFormatException) {
            return null
        }
        if (hash == 0L) return null
        val flags = FLAGS.find(rawData)?.groupValues?.get(1)?.toIntOrNull() ?: SubGhzIdentity.FLAG_PRESENT
        return SubGhzIdentity(hash, flags)
    }

    fun frequencyOf(rawData: String?): Long? =
        rawData?.let { FREQUENCY.find(it)?.groupValues?.get(1)?.toLongOrNull() }

    fun protocolNameOf(rawData: String?): String? =
        rawData?.let { PROTOCOL_NAME.find(it)?.groupValues?.get(1)?.takeIf { name -> name.isNotBlank() } }
}
