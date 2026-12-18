package com.flockyou.adsb.detect

import java.io.BufferedReader

/**
 * Why an aircraft is on the built-in list, strongest first. Everything but [GOVERNMENT] counts
 * as a law-enforcement aircraft for the detection rules; [GOVERNMENT] is shown on the map only.
 */
enum class LeBasis {
    /** The FAA registrant's name is a law-enforcement agency's ("CITY OF SAN DIEGO POLICE AIR SUPPORT UNIT"). */
    AGENCY,
    /** Listed as police or federal law enforcement by the community database (plane-alert-db). */
    COMMUNITY,
    /**
     * A government registrant at the registered address of an [AGENCY] aircraft ("CITY OF SAN
     * DIEGO" at the address of its police air support unit). An inference from the registry.
     */
    SAME_ADDRESS,
    /** Any other government registrant: forestry, fire, a university, a transport department. Not evidence. */
    GOVERNMENT;

    val isLawEnforcement: Boolean get() = this != GOVERNMENT

    companion object {
        /** From the last column of the assets (scripts/le_aircraft.py, scripts/le_aircraft_community.py). */
        fun ofRule(rule: String): LeBasis = when {
            rule == "GOVERNMENT" -> GOVERNMENT
            rule == "SAME_ADDRESS" -> SAME_ADDRESS
            rule.startsWith("COMMUNITY") -> COMMUNITY
            else -> AGENCY
        }
    }
}

/** An aircraft of the built-in list: public FAA registry data or community data, bundled with the app. */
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
    /**
     * Which name rule of scripts/le_aircraft.py matched ("STATE_POLICE", "SHERIFF", ...), or
     * "SAME_ADDRESS", "GOVERNMENT", "COMMUNITY_POLICE", "COMMUNITY_FEDERAL".
     */
    val rule: String,
) {
    val basis: LeBasis get() = LeBasis.ofRule(rule)
}

/** Where the built-in list comes from, read from the asset's header. */
data class LeRegistryInfo(
    val sourceUrl: String?,
    /** Download date of the FAA file, "2026-12-17". */
    val downloaded: String?,
    /** SHA-256 of the downloaded zip. */
    val sha256: String?,
    val entries: Int,
    /** Entries that count as law-enforcement aircraft (the header's `law_enforcement`); [entries] when not stated. */
    val lawEnforcement: Int = entries,
    /** "FAA registry" or "plane-alert-db". */
    val sourceName: String = FAA_SOURCE,
) {
    /** "FAA registry, 2026-12-17". */
    val sourceText: String get() = sourceName + (downloaded?.let { ", $it" } ?: "")

    companion object {
        const val FAA_SOURCE = "FAA registry"
        const val COMMUNITY_SOURCE = "plane-alert-db"
    }
}

/** An aircraft found on the built-in law-enforcement list. */
data class LeRegistryHit(val entry: LeRegistryEntry, val info: LeRegistryInfo) {
    /** "Registered to a law-enforcement agency: NEW YORK STATE POLICE (N1SP, FAA registry, 2026-12-17)". */
    val text: String
        get() = "${headline(entry.basis)}: ${entry.registrant} (" +
            listOfNotNull(entry.registration.takeIf { it.isNotBlank() }, info.sourceText).joinToString(", ") + ")"

    companion object {
        const val HEADLINE = "Registered to a law-enforcement agency"
        const val HEADLINE_SAME_ADDRESS = "Registered to a government body at the address of its law-enforcement aircraft"
        const val HEADLINE_COMMUNITY = "Listed as a law-enforcement aircraft"
        const val HEADLINE_GOVERNMENT = "Registered to a government body"

        fun headline(basis: LeBasis): String = when (basis) {
            LeBasis.AGENCY -> HEADLINE
            LeBasis.SAME_ADDRESS -> HEADLINE_SAME_ADDRESS
            LeBasis.COMMUNITY -> HEADLINE_COMMUNITY
            LeBasis.GOVERNMENT -> HEADLINE_GOVERNMENT
        }

        /** The few words next to a registrant on the map sheet. */
        fun basisNote(basis: LeBasis): String = when (basis) {
            LeBasis.AGENCY -> "law-enforcement agency"
            LeBasis.SAME_ADDRESS -> "same address as its law-enforcement aircraft"
            LeBasis.COMMUNITY -> "listed as law enforcement"
            LeBasis.GOVERNMENT -> "government aircraft, agency not known"
        }
    }
}

/**
 * The built-in list of law-enforcement and government aircraft. Two bundled files:
 * - `assets/le_aircraft.csv`, written by `scripts/le_aircraft.py` from the FAA Releasable
 *   Aircraft Database: US agencies by registrant name ([LeBasis.AGENCY]), the rest of their
 *   fleet by registered address ([LeBasis.SAME_ADDRESS]) and every other government
 *   registrant ([LeBasis.GOVERNMENT], shown only);
 * - `assets/le_aircraft_community.csv`, written by `scripts/le_aircraft_community.py` from
 *   plane-alert-db (ODbL): police aircraft of other countries and US aircraft the FAA names
 *   do not give away, such as documented front companies ([LeBasis.COMMUNITY]).
 * `./gradlew updateLeAircraftDatabase` rebuilds both. Separate from the watch lists the user
 * imports. Matched by aircraft address only; nothing is looked up online.
 *
 * Limits, shown to the user: an aircraft registered to a front company nobody has documented
 * is on neither list, community data can be out of date, and the broadcast address can be faked.
 */
class LeAircraftRegistry(
    private val byIcao: Map<Int, LeRegistryEntry>,
    val info: LeRegistryInfo,
    /** Source of the [LeBasis.COMMUNITY] entries; null when that file is not loaded. */
    val communityInfo: LeRegistryInfo? = null,
) {

    val size: Int get() = byIcao.size
    val isEmpty: Boolean get() = byIcao.isEmpty()

    /** Entries the detection rules use (everything but [LeBasis.GOVERNMENT]). */
    val lawEnforcementSize: Int get() = byIcao.values.count { it.basis.isLawEnforcement }

    private fun hit(entry: LeRegistryEntry) =
        LeRegistryHit(entry, if (entry.basis == LeBasis.COMMUNITY) communityInfo ?: info else info)

    /** The aircraft when it is on the list as a law-enforcement aircraft; null for a merely government-owned one. */
    fun lookup(icao: Int): LeRegistryHit? = byIcao[icao and 0xFFFFFF]?.takeIf { it.basis.isLawEnforcement }?.let(::hit)

    fun lookup(icaoHex: String): LeRegistryHit? = icaoHex.toIntOrNull(16)?.let(::lookup)

    /** Any entry, also a government aircraft that is no evidence of law enforcement (for the map). */
    fun lookupAny(icaoHex: String): LeRegistryHit? = icaoHex.toIntOrNull(16)?.let { byIcao[it and 0xFFFFFF] }?.let(::hit)

    /**
     * This list with the community entries of [community] added. Where both have an aircraft
     * the stronger basis wins ([LeBasis] order); the FAA entry's model and type fill what the
     * community entry lacks.
     */
    fun plus(community: LeAircraftRegistry): LeAircraftRegistry {
        if (community.isEmpty) return this
        val merged = HashMap(byIcao)
        for ((icao, added) in community.byIcao) {
            val existing = merged[icao]
            merged[icao] = when {
                existing == null -> added
                existing.basis <= added.basis -> existing
                else -> added.copy(
                    registration = added.registration.ifBlank { existing.registration },
                    makeModel = added.makeModel.ifBlank { existing.makeModel },
                    aircraftType = added.aircraftType.ifBlank { existing.aircraftType },
                )
            }
        }
        return LeAircraftRegistry(merged, info, community.info)
    }

    /** [snapshot] with the registrant filled in for the aircraft on this list, for the map sheet. */
    fun annotate(snapshot: com.flockyou.adsb.live.AdsbLiveSnapshot): com.flockyou.adsb.live.AdsbLiveSnapshot {
        if (isEmpty || snapshot.aircraft.isEmpty()) return snapshot
        return snapshot.copy(aircraft = snapshot.aircraft.map { aircraft ->
            val hit = lookupAny(aircraft.icaoHex) ?: return@map aircraft
            aircraft.copy(
                leRegistrant = hit.entry.registrant,
                leRegistration = hit.entry.registration.takeIf { it.isNotBlank() },
                leBasis = hit.entry.basis.name,
                leSource = hit.info.sourceText,
                leAircraftType = hit.entry.aircraftType.takeIf { it.isNotBlank() },
            )
        })
    }

    companion object {
        const val ASSET = "le_aircraft.csv"
        const val COMMUNITY_ASSET = "le_aircraft_community.csv"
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

        private fun infoOf(header: Map<String, String>, entries: Int) = LeRegistryInfo(
            sourceUrl = header["source"],
            downloaded = header["downloaded"],
            sha256 = header["sha256"],
            entries = entries,
            lawEnforcement = header["law_enforcement"]?.toIntOrNull() ?: entries,
            // The community file names its license; the FAA file is public-domain data
            sourceName = if (header.containsKey("license")) LeRegistryInfo.COMMUNITY_SOURCE else LeRegistryInfo.FAA_SOURCE,
        )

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
