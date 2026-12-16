package com.flockyou.shannon.sdm

import java.util.concurrent.ConcurrentSkipListMap

/**
 * Counts modem records of one type by their first two bytes and keeps the start of the
 * first record of each kind. Used for a record type whose layout is not documented: 5G RRC
 * (SDM common item 0x08, SCAT `COMMON_NR_RRC_SIGNALING_INFO`), for which SCAT has no parser.
 * The statistics line then shows what the records look like on a real modem, which is what
 * a decoder has to be written from.
 *
 * Only [SAMPLE_BYTES] bytes of one record per kind are kept, in memory and in the local log
 * line: enough for a record header and a message type, too little to hold an identity.
 * Nothing is decoded.
 */
class RecordSampler {
    @Volatile
    var seen = 0L
        private set

    private val tally = ConcurrentSkipListMap<String, Long>()
    private val sample = ConcurrentSkipListMap<String, String>()

    fun note(payload: ByteArray) {
        seen++
        if (payload.size < 2) return
        val key = "%02x%02x".format(payload[0], payload[1])
        if (key !in tally && tally.size >= MAX_KINDS) return
        tally[key] = (tally[key] ?: 0L) + 1
        if (key !in sample) {
            sample[key] = payload.take(SAMPLE_BYTES).joinToString("") { "%02x".format(it) } + " of ${payload.size}"
        }
    }

    /** "first two bytes:count" for every kind seen, e.g. "0400:12 0401:3" */
    fun kinds(): String = tally.entries.joinToString(" ") { "${it.key}:${it.value}" }

    /** Start of the first record of each kind, e.g. "04000900280a of 13; ..." */
    fun samples(): String = sample.values.joinToString("; ")

    companion object {
        const val SAMPLE_BYTES = 6
        private const val MAX_KINDS = 16
    }
}
