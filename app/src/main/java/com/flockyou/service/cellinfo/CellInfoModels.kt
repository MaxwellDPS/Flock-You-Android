package com.flockyou.service.cellinfo

/*
 * Per-SIM cell report of the Cell info page. Plain data classes with concrete field types only, so the
 * report travels over the Messenger IPC as Gson JSON (ScanningServiceBroadcaster / ScanningServiceConnection).
 * Every value the modem or platform does not report is null. Built by CellInfoCollector in the :scanning
 * process from the CellInfo list the telephony callback delivers; nothing is sent off-device.
 */

/** One snapshot of every SIM's serving and neighbour cells. */
data class CellInfoReport(
    /** Wall-clock time the report was built. */
    val timestamp: Long,
    val sims: List<SimCellInfo>,
    /** True when phone state / fine location is not granted, so the platform returned no cells. */
    val permissionMissing: Boolean = false,
    /** Error text when reading the cells failed; null otherwise. */
    val error: String? = null
)

/** One SIM (subscription) and the cells it sees. */
data class SimCellInfo(
    /** 0-based SIM slot; null when the platform does not say. */
    val slotIndex: Int?,
    val subscriptionId: Int?,
    val carrierName: String?,
    val isDefaultData: Boolean?,
    val isDefaultVoice: Boolean?,
    val isRoaming: Boolean?,
    val dataNetworkType: String?,
    val voiceNetworkType: String?,
    val overrideNetworkType: String? = null,
    val servingCells: List<CellDetail> = emptyList(),
    val neighbourCells: List<CellDetail> = emptyList()
)

/** Every field Android exposes for one cell (serving or neighbour). */
data class CellDetail(
    /** "NR", "LTE", "WCDMA", "TD-SCDMA", "GSM", "CDMA" or "Unknown". */
    val rat: String,
    val networkType: String? = null,
    /** "5G", "4G", "3G", "2G" or null. */
    val generation: String? = null,
    val operatorName: String? = null,
    val mcc: String? = null,
    val mnc: String? = null,
    val additionalPlmns: List<String>? = null,
    val lac: Int? = null,
    val tac: Int? = null,
    val cellId: Long? = null,
    val pci: Int? = null,
    val psc: Int? = null,
    val arfcn: Int? = null,
    /** "NR-ARFCN", "EARFCN", "UARFCN" or "ARFCN". */
    val arfcnKind: String? = null,
    /** e.g. "B2,B66" or "n71". */
    val bands: String? = null,
    val bandwidthKhz: Int? = null,
    val rsrp: Int? = null,
    val rsrq: Int? = null,
    val sinr: Int? = null,
    val rssi: Int? = null,
    val dbm: Int? = null,
    val asu: Int? = null,
    val level: Int? = null,
    val cqi: Int? = null,
    val timingAdvance: Int? = null,
    val ssRsrp: Int? = null,
    val ssRsrq: Int? = null,
    val ssSinr: Int? = null,
    val csiRsrp: Int? = null,
    val csiRsrq: Int? = null,
    val csiSinr: Int? = null,
    val rscp: Int? = null,
    val ecNo: Int? = null,
    val ber: Int? = null,
    val bsic: Int? = null,
    val networkId: Int? = null,
    val systemId: Int? = null,
    val basestationId: Int? = null,
    val cdmaDbm: Int? = null,
    val cdmaEcio: Int? = null,
    val evdoDbm: Int? = null,
    val evdoEcio: Int? = null,
    val evdoSnr: Int? = null,
    /** "Primary serving", "Secondary serving", "None" or null. */
    val connectionStatus: String? = null,
    val isRegistered: Boolean = false,
    val encryption: String? = null,
    /** Where [encryption] comes from: "Modem report" or "Expected for RAT". */
    val encryptionSource: String? = null,
    /** Times the app has seen this cell; null when it is not in the tower history. */
    val sightings: Int? = null,
    val isTrusted: Boolean? = null,
    val firstSeen: Long? = null,
    val lastSeen: Long? = null,
    /** CellInfo timestamp (elapsed realtime, ns). */
    val timestampNanos: Long? = null,
    val subscriptionId: Int? = null
)
