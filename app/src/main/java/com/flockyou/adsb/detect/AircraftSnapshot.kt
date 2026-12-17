package com.flockyou.adsb.detect

import com.google.gson.Gson

/**
 * What a surveillance-aircraft detection keeps about the aircraft, stored in `Detection.rawData`
 * as [RAW_DATA_PREFIX] + JSON (like the Remote ID snapshot), so the detail screen can show it
 * after the aircraft is gone.
 *
 * Positions: the aircraft's last position and the orbit's distances are kept only when
 * location storage is on. With it off they are null: next to each other they would place the
 * phone. ExportRedaction rounds or drops them in an export that withholds locations.
 */
data class AircraftSnapshot(
    val icaoHex: String,
    val callsign: String? = null,
    val category: String? = null,
    val listName: String? = null,
    val listEntryName: String? = null,
    val listSurveillance: Boolean? = null,
    val listVerified: Boolean? = null,
    val orbitLaps: Int? = null,
    val orbitRadiusM: Double? = null,
    val orbitCentreDistanceM: Double? = null,
    /** Built-in law-enforcement list (public FAA registry data): registrant, mark, model, type, source. */
    val leRegistrant: String? = null,
    val leRegistration: String? = null,
    val leMakeModel: String? = null,
    val leAircraftType: String? = null,
    /** "FAA registry, 2026-12-17". */
    val leSource: String? = null,
    /** Speed-enforcement pattern: passes, length of the stretch, whether the phone was moving along it. */
    val speedPasses: Int? = null,
    val speedSegmentM: Double? = null,
    val speedPhoneMoving: Boolean? = null,
    val squawk: String? = null,
    val altitudeFt: Int? = null,
    val aircraftLatitude: Double? = null,
    val aircraftLongitude: Double? = null,
    /** Phone clock (ms) of the data above. */
    val atWallMs: Long = 0L,
) {
    fun toRawData(): String = RAW_DATA_PREFIX + gson.toJson(this)

    val onWatchList: Boolean get() = listName != null
    val emergency: EmergencySquawk? get() = EmergencySquawk.of(squawk)

    companion object {
        const val RAW_DATA_PREFIX = "AIRCRAFT:"
        private val gson = Gson()

        fun isAircraftRawData(rawData: String?): Boolean = rawData?.startsWith(RAW_DATA_PREFIX) == true

        /** Null when [rawData] is not an aircraft snapshot or cannot be read. */
        fun fromRawData(rawData: String?): AircraftSnapshot? {
            if (rawData == null || !rawData.startsWith(RAW_DATA_PREFIX)) return null
            return try {
                gson.fromJson(rawData.substring(RAW_DATA_PREFIX.length), AircraftSnapshot::class.java)
                    ?.takeIf { !it.icaoHex.isNullOrBlank() }
            } catch (e: Exception) {
                null
            }
        }
    }
}
