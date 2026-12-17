package com.flockyou.adsb.detect

import java.io.BufferedReader

/** An aircraft of the built-in law-enforcement list: public FAA registry data, bundled with the app. */
data class LeRegistryEntry(
    /** 24-bit aircraft address as six upper-case hex digits. */
    val icaoHex: String,
    /** US registration mark, "N123AB". */
    val registration: String,
    /** Registrant as registered, with the agency in brackets when it is one of the other names. */
    val registrant: String,
    /** "BELL TEXTRON CANADA 407"; empty when the registry has no model for it. */
    val makeModel: String,
    /** "Rotorcraft", "Fixed wing single engine", ... (FAA TYPE AIRCRAFT). */
    val aircraftType: String,
    /** Which name rule of scripts/le_aircraft.py matched ("STATE_POLICE", "SHERIFF", ...). */
    val rule: String,
)

/** Where the built-in list comes from, read from the asset's header. */
data class LeRegistryInfo(
    val sourceUrl: String?,
    /** Download date of the FAA file, "2026-12-17". */
    val downloaded: String?,
    /** SHA-256 of the downloaded zip. */
    val sha256: String?,
    val entries: Int,
) {
    /** "FAA registry, 2026-12-17". */
    val sourceText: String get() = "FAA registry" + (downloaded?.let { ", $it" } ?: "")
}

/** An aircraft found on the built-in law-enforcement list. */
data class LeRegistryHit(val entry: LeRegistryEntry, val info: LeRegistryInfo) {
    /** "Registered to a law-enforcement agency: NEW YORK STATE POLICE (N1SP, FAA registry, 2026-12-17)". */
    val text: String
        get() = "$HEADLINE: ${entry.registrant} (${entry.registration}, ${info.sourceText})"

    companion object {
        const val HEADLINE = "Registered to a law-enforcement agency"
    }
}

/**
 * The built-in list of aircraft registered to US law-enforcement agencies
 * (`assets/le_aircraft.csv`, written by `scripts/le_aircraft.py` from the FAA Releasable
 * Aircraft Database; `./gradlew updateLeAircraftDatabase` rebuilds it). Separate from the
 * watch lists the user imports. Matched by aircraft address only; nothing is looked up online.
 *
 * Limits, shown to the user: US registrations only, matched on the registrant's name, so
 * aircraft registered to a city or state in general or to a front company are not on it, and
 * the broadcast address can be faked.
 */
class LeAircraftRegistry(private val byIcao: Map<Int, LeRegistryEntry>, val info: LeRegistryInfo) {

    val size: Int get() = byIcao.size
    val isEmpty: Boolean get() = byIcao.isEmpty()

    fun lookup(icao: Int): LeRegistryHit? = byIcao[icao and 0xFFFFFF]?.let { LeRegistryHit(it, info) }

    fun lookup(icaoHex: String): LeRegistryHit? = icaoHex.toIntOrNull(16)?.let(::lookup)

    /** [snapshot] with the registrant filled in for the aircraft on this list, for the map sheet. */
    fun annotate(snapshot: com.flockyou.adsb.live.AdsbLiveSnapshot): com.flockyou.adsb.live.AdsbLiveSnapshot {
        if (isEmpty || snapshot.aircraft.isEmpty()) return snapshot
        return snapshot.copy(aircraft = snapshot.aircraft.map { aircraft ->
            val hit = lookup(aircraft.icaoHex) ?: return@map aircraft
            aircraft.copy(leRegistrant = hit.entry.registrant, leRegistration = hit.entry.registration)
        })
    }

    companion object {
        const val ASSET = "le_aircraft.csv"
        private const val COLUMNS = 6

        val EMPTY = LeAircraftRegistry(emptyMap(), LeRegistryInfo(null, null, null, 0))

        /**
         * Reads the asset: `#` header lines (`# source: ...`, `# downloaded: ...`, `# sha256: ...`),
         * a column line, then `icao,n_number,registrant,make_model,aircraft_type,rule`. The
         * generator strips commas and quotes from every field, so a plain split is enough. Lines
         * that do not parse are skipped.
         */
        fun parse(reader: BufferedReader): LeAircraftRegistry {
            val header = HashMap<String, String>()
            val entries = HashMap<Int, LeRegistryEntry>()
            reader.forEachLine { raw ->
                val line = raw.trim()
                when {
                    line.isEmpty() -> Unit
                    line.startsWith("#") -> headerField(line)?.let { (key, value) -> header.putIfAbsent(key, value) }
                    else -> parseEntry(line)?.let { entry -> entries.putIfAbsent(entry.icaoHex.toInt(16), entry) }
                }
            }
            return LeAircraftRegistry(entries, infoOf(header, entries.size))
        }

        /** Only the header, for the settings pages (stops at the first data line). */
        fun readInfo(reader: BufferedReader): LeRegistryInfo {
            val header = HashMap<String, String>()
            var declared: Int? = null
            for (raw in reader.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                if (!line.startsWith("#")) break
                headerField(line)?.let { (key, value) ->
                    header.putIfAbsent(key, value)
                    if (key == "entries") declared = value.toIntOrNull()
                }
            }
            return infoOf(header, declared ?: 0)
        }

        private fun infoOf(header: Map<String, String>, entries: Int) =
            LeRegistryInfo(header["source"], header["downloaded"], header["sha256"], entries)

        private fun headerField(line: String): Pair<String, String>? {
            val body = line.removePrefix("#").trim()
            val colon = body.indexOf(':')
            if (colon <= 0) return null
            val key = body.substring(0, colon).trim().lowercase()
            if (key.contains(' ')) return null
            return key to body.substring(colon + 1).trim()
        }

        private val HEX = Regex("[0-9A-Fa-f]{6}")

        private fun parseEntry(line: String): LeRegistryEntry? {
            val fields = line.split(',')
            if (fields.size != COLUMNS) return null
            val icao = fields[0].trim()
            if (!HEX.matches(icao)) return null // also the column line
            val registrant = fields[2].trim().takeIf { it.isNotEmpty() } ?: return null
            return LeRegistryEntry(
                icaoHex = icao.uppercase(),
                registration = fields[1].trim(),
                registrant = registrant,
                makeModel = fields[3].trim(),
                aircraftType = fields[4].trim(),
                rule = fields[5].trim(),
            )
        }
    }
}
