package com.flockyou.adsb.detect

import com.flockyou.data.sigpack.InstalledPack
import com.flockyou.data.sigpack.PackEntryType
import com.flockyou.data.sigpack.SignaturePack
import com.flockyou.detection.config.DetectionConstants

/** An aircraft address found on an imported watch list. */
data class WatchListHit(
    val listId: String,
    /** The pack's name, as the publisher wrote it (untrusted text). */
    val listName: String,
    val listVersion: Int,
    /** The publisher marked the list as surveillance aircraft: a match is HIGH, else MEDIUM. */
    val surveillance: Boolean,
    /** Signed by a trusted key (docs/SIGNATURE_PACKS.md). */
    val verified: Boolean,
    /** The entry's name; null when the list gave none (untrusted text). */
    val entryName: String?,
) {
    /** "surveillance list, verified". */
    val kind: String
        get() = (if (surveillance) "surveillance list" else "other list") + ", " + (if (verified) "verified" else "unverified")

    /** "On watch list "Example" (surveillance list, verified): name": the line stored with the detection. */
    val text: String
        get() = "On watch list \"$listName\" ($kind)" + (entryName?.let { ": $it" } ?: "")
}

/**
 * The aircraft addresses of all active signature packs (entries of type `icao_address`), for
 * the ADS-B rules. Built from the same pack state as the scanner's [com.flockyou.service.SignaturePackMatcher],
 * so a list is used only when the pack is active: verified, or unverified with the user's
 * acknowledgement of exactly that file.
 *
 * When an address is on several lists the strongest hit wins: a surveillance list before
 * another list, a verified list before an unverified one. Entries beyond
 * [DetectionConstants.Adsb.MAX_ACTIVE_WATCH_LIST_ENTRIES] are left out, verified lists first.
 */
class AircraftWatchList(sources: List<Source>) {

    data class Source(val pack: SignaturePack, val verified: Boolean)

    private val hits = HashMap<Int, WatchListHit>()

    /** Entries left out by the cap. */
    val droppedEntries: Int

    /** Distinct addresses on the active lists. */
    val size: Int get() = hits.size

    val isEmpty: Boolean get() = hits.isEmpty()

    init {
        var dropped = 0
        var taken = 0
        val ordered = sources.sortedWith(
            compareByDescending<Source> { it.verified }.thenByDescending { it.pack.surveillance }.thenBy { it.pack.id }
        )
        for (source in ordered) {
            for (entry in source.pack.entries) {
                if (entry.type != PackEntryType.ICAO_ADDRESS) continue
                if (taken >= DetectionConstants.Adsb.MAX_ACTIVE_WATCH_LIST_ENTRIES) {
                    dropped++
                    continue
                }
                val icao = entry.pattern.toIntOrNull(16) ?: continue
                taken++
                val hit = WatchListHit(
                    listId = source.pack.id,
                    listName = source.pack.name,
                    listVersion = source.pack.version,
                    surveillance = source.pack.surveillance,
                    verified = source.verified,
                    entryName = entry.name.takeUnless { it.equals(entry.pattern, ignoreCase = true) || it.isBlank() },
                )
                val current = hits[icao]
                if (current == null || rank(hit) > rank(current)) hits[icao] = hit
            }
        }
        droppedEntries = dropped
    }

    fun lookup(icao: Int): WatchListHit? = hits[icao and 0xFFFFFF]

    private fun rank(hit: WatchListHit): Int = (if (hit.surveillance) 2 else 0) + (if (hit.verified) 1 else 0)

    companion object {
        val EMPTY = AircraftWatchList(emptyList())

        fun fromInstalled(packs: List<InstalledPack>): AircraftWatchList =
            AircraftWatchList(
                packs.filter { it.active && it.pack.aircraftEntries.isNotEmpty() }
                    .map { Source(it.pack, it.verification.isVerified) }
            )
    }
}
