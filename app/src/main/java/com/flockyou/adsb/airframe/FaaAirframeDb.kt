package com.flockyou.adsb.airframe

import android.content.Context
import android.util.Log
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * One aircraft of the bundled US registry: what the FAA publishes about the airframe that was
 * assigned this Mode S address. Codes are kept as the FAA writes them; [FaaCodes] has the words.
 */
data class FaaAirframe(
    /** 24-bit aircraft address as six upper-case hex digits. */
    val icaoHex: String,
    /** Registration mark, "N883SD". */
    val registration: String,
    /** Registrant as registered; null when the owner had the name withheld from the public file. */
    val registrant: String?,
    /** Other names of the registration: co-owners, partners or the unit of an agency. */
    val otherNames: List<String> = emptyList(),
    /** TYPE REGISTRANT digit (1 individual .. 9), 0 when not stated. */
    val registrantType: Int = 0,
    val city: String? = null,
    val state: String? = null,
    /** Country code of the registrant's address, "US". */
    val country: String? = null,
    val serialNumber: String? = null,
    val yearBuilt: Int? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    /** TYPE AIRCRAFT code ('1'..'9', 'H', 'O'), '?' when not stated. */
    val aircraftTypeCode: Char = '?',
    /** TYPE ENGINE code (0..11), null when not stated. */
    val engineTypeCode: Int? = null,
    val engineCount: Int? = null,
    val seats: Int? = null,
    /** Weight class digit of the model (1..4), null when not stated. */
    val weightClass: Int? = null,
    /** Average cruising speed of the model in miles per hour; not present for most models. */
    val cruiseMph: Int? = null,
    val engineManufacturer: String? = null,
    val engineModel: String? = null,
    val engineHorsepower: Int? = null,
    val engineThrustLb: Int? = null,
    /** Airworthiness class digit (1 standard .. 9 light sport), 0 when none is recorded. */
    val airworthinessClass: Int = 0,
    /** Month the current certificate of registration was issued, "2016-07". */
    val certificateIssued: String? = null,
    val fractionalOwnership: Boolean = false,
    /** STATUS CODE as in the file ("V", "25", ...); empty when not stated. */
    val statusCode: String = "",
) {
    /** "AIRBUS HELICOPTERS INC AS350B3"; null when the registry has no model. */
    val makeModel: String?
        get() = listOfNotNull(manufacturer, model).joinToString(" ").takeIf { it.isNotBlank() }

    /** "Rotorcraft", as [com.flockyou.adsb.live.AircraftShape.of] expects it. */
    val aircraftType: String? get() = FaaCodes.aircraftType(aircraftTypeCode)
}

/** Where the bundled registry comes from, read from the file's meta text. */
data class FaaAirframeInfo(
    val sourceUrl: String? = null,
    /** Download date of the FAA file, "2026-12-18". */
    val downloaded: String? = null,
    val sha256: String? = null,
    val entries: Int = 0,
) {
    /** "FAA registry, 2026-12-18". */
    val sourceText: String get() = SOURCE + (downloaded?.let { ", $it" } ?: "")

    companion object {
        const val SOURCE = "FAA registry"
    }
}

/**
 * The bundled US aircraft registry (`assets/faa_airframes.bin`, written by
 * `scripts/faa_airframes.py` from the FAA Releasable Aircraft Database, which is public-domain
 * US government data). About 320,000 aircraft, looked up by the address an aircraft broadcasts.
 * Read in place from a memory-mapped buffer: nothing is loaded up front, nothing is looked up
 * online. The file format is described in the script.
 *
 * Limits, shown to the user: US registrations only; the file is as old as its download date;
 * an owner can have the name withheld; and the broadcast address can be faked, so a match says
 * which airframe the address belongs to, not that this is the aircraft.
 */
class FaaAirframeDb private constructor(private val data: ByteBuffer?, val info: FaaAirframeInfo) {

    private val count: Int = data?.getInt(OFFSET_COUNT) ?: 0
    private val records: Int = data?.getInt(OFFSET_RECORDS) ?: 0
    private val names: Int = data?.getInt(OFFSET_NAMES) ?: 0
    private val serials: Int = data?.getInt(OFFSET_SERIALS) ?: 0
    private val models: Int = data?.getInt(OFFSET_MODELS) ?: 0
    private val engines: Int = data?.getInt(OFFSET_ENGINES) ?: 0
    private val places: Int = data?.getInt(OFFSET_PLACES) ?: 0

    val size: Int get() = count
    val isEmpty: Boolean get() = count == 0

    fun lookup(icaoHex: String): FaaAirframe? = icaoHex.trim().toIntOrNull(16)?.let(::lookup)

    /** The airframe registered with this address, or null. Never throws on a damaged file. */
    fun lookup(icao: Int): FaaAirframe? {
        val buffer = data ?: return null
        val wanted = icao and 0xFFFFFF
        return try {
            var low = 0
            var high = count - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val found = u24(buffer, records + mid * RECORD_SIZE)
                when {
                    found < wanted -> low = mid + 1
                    found > wanted -> high = mid - 1
                    else -> return read(buffer, records + mid * RECORD_SIZE, wanted)
                }
            }
            null
        } catch (e: RuntimeException) {
            // An offset outside the file: a damaged asset. Same as "not in the registry".
            null
        }
    }

    private fun read(buffer: ByteBuffer, at: Int, icao: Int): FaaAirframe {
        val nNumber = ascii(buffer, at + 3, 5)
        val nameAt = u24(buffer, at + 8)
        val serialAt = u24(buffer, at + 11)
        val allNames = if (nameAt == NONE_24) emptyList() else {
            val length = buffer.getShort(names + nameAt).toInt() and 0xFFFF
            utf8(buffer, names + nameAt + 2, length).split(SEPARATOR)
        }
        val serial = if (serialAt == NONE_24) null else {
            val length = buffer.get(serials + serialAt).toInt() and 0xFF
            utf8(buffer, serials + serialAt + 1, length).takeIf { it.isNotBlank() }
        }
        val model = tableEntry(buffer, models, buffer.getShort(at + 14).toInt() and 0xFFFF)
        val engine = tableEntry(buffer, engines, buffer.getShort(at + 16).toInt() and 0xFFFF)
        val place = tableEntry(buffer, places, buffer.getShort(at + 18).toInt() and 0xFFFF)
        val year = buffer.get(at + 20).toInt() and 0xFF
        val kinds = buffer.get(at + 21).toInt() and 0xFF
        val engineType = buffer.get(at + 22).toInt() and 0xFF
        val certMonth = buffer.getShort(at + 23).toInt() and 0xFFFF
        val flags = buffer.get(at + 25).toInt() and 0xFF
        return FaaAirframe(
            icaoHex = "%06X".format(icao),
            registration = "N$nNumber",
            registrant = allNames.firstOrNull()?.takeIf { it.isNotBlank() },
            otherNames = allNames.drop(1).filter { it.isNotBlank() },
            registrantType = kinds and 0xF,
            city = place.field(0),
            state = place.field(1),
            country = place.field(2),
            serialNumber = serial,
            yearBuilt = if (year == 0) null else 1900 + year,
            manufacturer = model.field(0),
            model = model.field(1),
            aircraftTypeCode = TYPE_AIRCRAFT_CODES.getOrElse(kinds ushr 4) { '?' },
            engineTypeCode = engineType.takeIf { it != 0xFF },
            engineCount = model.field(2)?.toIntOrNull(),
            seats = model.field(3)?.toIntOrNull(),
            weightClass = model.field(4)?.toIntOrNull(),
            cruiseMph = model.field(5)?.toIntOrNull(),
            engineManufacturer = engine.field(0),
            engineModel = engine.field(1),
            engineHorsepower = engine.field(2)?.toIntOrNull(),
            engineThrustLb = engine.field(3)?.toIntOrNull(),
            airworthinessClass = flags ushr 4,
            certificateIssued = if (certMonth == 0) null else
                "%04d-%02d".format(1900 + (certMonth - 1) / 12, (certMonth - 1) % 12 + 1),
            fractionalOwnership = flags and 1 != 0,
            statusCode = ascii(buffer, at + 26, 2),
        )
    }

    private fun List<String>.field(index: Int): String? = getOrNull(index)?.takeIf { it.isNotBlank() }

    private fun tableEntry(buffer: ByteBuffer, table: Int, index: Int): List<String> {
        if (index == NONE_16) return emptyList()
        val entries = buffer.getInt(table)
        if (index >= entries) return emptyList()
        val start = buffer.getInt(table + 4 + 4 * index)
        val end = buffer.getInt(table + 4 + 4 * (index + 1))
        val base = table + 4 + 4 * (entries + 1)
        return utf8(buffer, base + start, end - start).split(SEPARATOR)
    }

    companion object {
        const val ASSET = "faa_airframes.bin"
        private const val TAG = "FaaAirframeDb"

        private const val MAGIC = 0x46594146 // "FYAF"
        private const val VERSION = 1
        private const val RECORD_SIZE = 28
        private const val HEADER_SIZE = 48
        private const val OFFSET_COUNT = 8
        private const val OFFSET_RECORDS = 12
        private const val OFFSET_NAMES = 16
        private const val OFFSET_SERIALS = 20
        private const val OFFSET_MODELS = 24
        private const val OFFSET_ENGINES = 28
        private const val OFFSET_PLACES = 32
        private const val OFFSET_META = 36
        private const val OFFSET_META_LENGTH = 40
        private const val OFFSET_FILE_LENGTH = 44
        private const val NONE_24 = 0xFFFFFF
        private const val NONE_16 = 0xFFFF
        private const val SEPARATOR = '\u001F'
        private const val MAX_STRING = 4096

        /** Index of the record's type-aircraft nibble into the FAA's codes; '?' is "not stated". */
        private const val TYPE_AIRCRAFT_CODES = "?123456789HO"

        val EMPTY = FaaAirframeDb(null, FaaAirframeInfo())

        @Volatile
        private var shared: FaaAirframeDb? = null

        /**
         * The registry of this process, opened on first use. The asset is stored uncompressed in
         * the APK and mapped; if it cannot be mapped it is read into memory, and if it cannot be
         * read at all the registry is empty (the app works without it).
         */
        fun get(context: Context): FaaAirframeDb {
            shared?.let { return it }
            return synchronized(this) {
                shared ?: open(context.applicationContext).also { shared = it }
            }
        }

        private fun open(context: Context): FaaAirframeDb {
            val mapped = try {
                context.assets.openFd(ASSET).use { fd ->
                    FileInputStream(fd.fileDescriptor).channel.use { channel ->
                        channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                    }
                }
            } catch (e: Exception) {
                null
            }
            val buffer = mapped ?: try {
                ByteBuffer.wrap(context.assets.open(ASSET).use { it.readBytes() })
            } catch (e: Exception) {
                Log.w(TAG, "Aircraft registry not loaded: ${e.javaClass.simpleName}")
                return EMPTY
            }
            return of(buffer).also {
                if (it.isEmpty) Log.w(TAG, "Aircraft registry not usable") else Log.i(TAG, "Aircraft registry: ${it.size} aircraft")
            }
        }

        /** A registry over [buffer]; [EMPTY] when it is not a complete version 1 file. */
        fun of(buffer: ByteBuffer): FaaAirframeDb {
            val data = buffer.duplicate().order(ByteOrder.BIG_ENDIAN)
            return try {
                val length = data.limit()
                if (length < HEADER_SIZE || data.getInt(0) != MAGIC) return EMPTY
                if ((data.getShort(4).toInt() and 0xFFFF) != VERSION) return EMPTY
                if ((data.getShort(6).toInt() and 0xFFFF) != RECORD_SIZE) return EMPTY
                if (data.getInt(OFFSET_FILE_LENGTH) != length) return EMPTY
                val count = data.getInt(OFFSET_COUNT)
                val records = data.getInt(OFFSET_RECORDS)
                if (count < 0 || records < HEADER_SIZE || records.toLong() + count.toLong() * RECORD_SIZE > length) return EMPTY
                val sections = listOf(OFFSET_NAMES, OFFSET_SERIALS, OFFSET_MODELS, OFFSET_ENGINES, OFFSET_PLACES, OFFSET_META)
                if (sections.any { data.getInt(it) !in HEADER_SIZE..length }) return EMPTY
                val metaAt = data.getInt(OFFSET_META)
                val metaLength = data.getInt(OFFSET_META_LENGTH)
                if (metaLength !in 0..MAX_STRING || metaAt + metaLength > length) return EMPTY
                val meta = utf8(data, metaAt, metaLength).lineSequence().mapNotNull { line ->
                    val colon = line.indexOf(':')
                    if (colon <= 0) null else line.substring(0, colon).trim() to line.substring(colon + 1).trim()
                }.toMap()
                FaaAirframeDb(
                    data,
                    FaaAirframeInfo(
                        sourceUrl = meta["source"],
                        downloaded = meta["downloaded"],
                        sha256 = meta["sha256"],
                        entries = count,
                    )
                )
            } catch (e: RuntimeException) {
                EMPTY
            }
        }

        private fun u24(buffer: ByteBuffer, at: Int): Int =
            ((buffer.get(at).toInt() and 0xFF) shl 16) or ((buffer.get(at + 1).toInt() and 0xFF) shl 8) or
                (buffer.get(at + 2).toInt() and 0xFF)

        private fun ascii(buffer: ByteBuffer, at: Int, length: Int): String {
            val chars = CharArray(length) { (buffer.get(at + it).toInt() and 0x7F).toChar() }
            return String(chars).trim()
        }

        private fun utf8(buffer: ByteBuffer, at: Int, length: Int): String {
            if (length <= 0) return ""
            require(length <= MAX_STRING) { "string too long" }
            val bytes = ByteArray(length)
            // Absolute reads only: the buffer is shared between threads and has no position of its own here
            for (i in 0 until length) bytes[i] = buffer.get(at + i)
            return String(bytes, Charsets.UTF_8)
        }
    }
}

/**
 * [snapshot] with the registration and the FAA type of aircraft filled in where the
 * law-enforcement list left them empty: the type picks the map symbol of an aircraft that sent
 * no emitter category, the registration goes to the history and the lookup links. The
 * registrant is not put here: on a live aircraft that field means "on the law-enforcement list".
 * Demo traffic is made up and stays as it is.
 */
fun FaaAirframeDb.annotate(snapshot: com.flockyou.adsb.live.AdsbLiveSnapshot): com.flockyou.adsb.live.AdsbLiveSnapshot {
    if (isEmpty || snapshot.isDemo || snapshot.aircraft.isEmpty()) return snapshot
    return snapshot.copy(aircraft = snapshot.aircraft.map { aircraft ->
        if (aircraft.leRegistration != null && aircraft.leAircraftType != null) return@map aircraft
        val airframe = lookup(aircraft.icaoHex) ?: return@map aircraft
        aircraft.copy(
            leRegistration = aircraft.leRegistration ?: airframe.registration,
            leAircraftType = aircraft.leAircraftType ?: airframe.aircraftType,
        )
    })
}

/**
 * [record] with the registry's owner, registration and type where the sighting has none. An
 * aircraft of the law-enforcement list keeps what that list said (it has a registrant already).
 */
fun FaaAirframeDb.fill(record: com.flockyou.adsb.history.AircraftSightingRecord): com.flockyou.adsb.history.AircraftSightingRecord {
    if (isEmpty || record.registrant != null) return record
    val airframe = lookup(record.icaoHex) ?: return record
    return record.copy(
        registration = record.registration ?: airframe.registration,
        aircraftType = record.aircraftType ?: airframe.aircraftType,
        registrant = airframe.registrant,
        registrantSource = if (airframe.registrant != null) info.sourceText else record.registrantSource,
    )
}
