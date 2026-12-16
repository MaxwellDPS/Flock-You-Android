package com.flockyou.shannon.sdm

import java.util.concurrent.ConcurrentSkipListMap

/**
 * Counts modem records of one type by their first two bytes and keeps the start of the
 * first record of each kind. Used for a record type whose layout is not documented: 5G RRC
 * (SDM common item 0x08, SCAT `COMMON_NR_RRC_SIGNALING_INFO`), for which SCAT has no parser.
 * The statistics line then shows what the records look like on a real modem, which is what
 * a decoder has to be written from.
 *
 * Only [SAMPLE_BYTES] bytes of one record per kind are kept, plus [SHAPE_BYTES] bytes of each
 * distinct record shape, in memory and in the local log: enough for a record header and the
 * start of a message. Nothing is decoded and nothing leaves the device.
 */
class RecordSampler {
    @Volatile
    var seen = 0L
        private set

    private val tally = ConcurrentSkipListMap<String, Long>()
    private val sample = ConcurrentSkipListMap<String, String>()
    private val shapeTally = ConcurrentSkipListMap<String, Long>()

    fun note(payload: ByteArray) {
        seen++
        if (payload.size < 2) return
        // A shape is the record's first SHAPE_BYTES bytes plus its length: the header fields vary
        // between shapes, the message bodies mostly do not, so a few dozen shapes show the layout.
        val shape = payload.take(SHAPE_BYTES).joinToString("") { "%02x".format(it) } + " of ${payload.size}"
        if (shape in shapeTally || shapeTally.size < MAX_SHAPES) shapeTally[shape] = (shapeTally[shape] ?: 0L) + 1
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

    /**
     * Every distinct record shape with its count, e.g. "0101da0100082a00 of 15 x57", split
     * into lines short enough for one log entry each.
     */
    fun shapeLines(maxChars: Int = 900): List<String> {
        val lines = mutableListOf<String>()
        val current = StringBuilder()
        for ((shape, count) in shapeTally) {
            val item = "$shape x$count"
            if (current.isNotEmpty() && current.length + item.length + 2 > maxChars) {
                lines += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append("; ")
            current.append(item)
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines
    }

    companion object {
        /** Header plus a few message bytes; the shortest 5G RRC message is three bytes long */
        const val SHAPE_BYTES = 16
        private const val MAX_SHAPES = 64
        const val SAMPLE_BYTES = 6
        private const val MAX_KINDS = 16
    }
}
