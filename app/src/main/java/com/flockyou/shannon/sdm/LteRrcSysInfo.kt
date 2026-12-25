package com.flockyou.shannon.sdm

/**
 * The LTE cell a radio last read SIB1 from: its cell identity and the networks it names (empty
 * when they could not be read).
 */
data class LteServingCell(val identity: String, val plmns: Set<String>) {
    /** A cell can copy an identity and name another network: that is another cell too. */
    fun differsFrom(other: LteServingCell): Boolean =
        identity != other.identity || (plmns.isNotEmpty() && other.plmns.isNotEmpty() && plmns != other.plmns)
}

/**
 * What the LTE RRC messages that need the full ASN.1 schema ([UperDecoder]) say about a
 * downgrade. [LteRrcParser] hands it the messages; the two it reads by hand (release, security
 * mode command) do not come here.
 *
 * **System information (BCCH-DL-SCH).** An LTE cell tells idle phones which other
 * frequencies to prefer, each with a priority 0 to 7 (TS 36.304 5.2.4.1; higher wins): its
 * own in SIB3, other LTE frequencies in SIB5, 3G in SIB6, 2G in SIB7. A real network puts
 * LTE above 3G and 2G. A cell that gives 2G or 3G a priority at or above its own makes
 * phones leave for the old technology with no message addressed to them. It is how an IMSI
 * catcher hands phones to a 2G interceptor (EFF Rayhunter: "LTE SIB 6/7 downgrade").
 * Priorities may not be equal across technologies (TS 36.304 5.2.4.1), so "equal" is
 * already wrong.
 *
 *  - Reported: 2G or 3G priority >= the highest priority the cell gives any LTE frequency
 *    (its own in SIB3, others in SIB5), once per cell and technology. The legacy SIB waits for
 *    SIB3 of the same cell, and for SIB5 when SIB1 schedules one.
 *  - Not reported (lowered 2026-12-24): 2G or 3G at or above the cell's own frequency but
 *    below another LTE frequency. An operator that wants phones off one LTE layer ranks that
 *    layer low and another LTE layer high; an idle phone then goes to the LTE layer, not to
 *    3G. EFF Rayhunter (GPL-3.0, `priority_2g_downgrade.rs`) compares the same way. It asks
 *    for strictly higher; equal stays reported here, for the reason above. What this can
 *    hide: a cell that also lists an LTE frequency at a high priority on which nothing is
 *    received. A phone that then lands on 2G is still seen by
 *    [com.flockyou.service.CellularMonitor], and a redirect, handover, identity request or
 *    null cipher keeps its own rating.
 *  - SIB5 scheduled but not received within [SIB5_WAIT_MS], or before the phone changes cell:
 *    decided on SIB3 alone, so announcing a SIB5 and never sending it silences nothing. With
 *    no SIB1 seen the schedule is unknown and nothing is waited for. LTE frequencies in the
 *    release 12 extension list of SIB5 are not read; missing one can only add a report.
 *  - Not reported: a 2G / 3G priority below the serving one (ordinary fallback layers), and
 *    frequencies listed without a priority.
 *  - Reported: SIB1 that schedules no SIB3. A cell always broadcasts its reselection
 *    settings; a transmitter built only to catch phones may not (Rayhunter: "incomplete
 *    SIB").
 *
 * The cell is told apart by the cell identity in SIB1; a SIB1 with another identity starts
 * over. Identities are kept in memory only, for that comparison and to report each cell once.
 *
 * **Dedicated messages (DL-DCCH).**
 *  - RRCConnectionReconfiguration with `securityConfigHO`: a handover names the algorithms
 *    for the target cell. `eea0` / `eia0` there is a null cipher without a security mode
 *    command. Two later fields name algorithms too: `cipheringAlgorithmSCG-r12` (the second
 *    base station of dual connectivity; it has no integrity algorithm) and
 *    `securityConfigHO-v1530` (handover within, to or from a 5G core). Both sit in the
 *    release extensions of the message and are decoded in a second pass, so an extension
 *    that does not decode costs nothing of the first. Fields after EFF Rayhunter
 *    (GPL-3.0, `null_cipher.rs`); paths from the bundled TS 36.331 schema. Not seen on a
 *    device yet: the tests use messages encoded by pycrate.
 *  - MobilityFromEUTRACommand to GERAN: a handover or cell change order to 2G, the
 *    connected-mode form of the redirect.
 */
class LteRrcSysInfo(private val decoder: UperDecoder? = UperDecoder.lteRrc) {

    /** False when the bundled schema could not be read: nothing here works then. */
    val available: Boolean get() = decoder != null

    /** Messages given to the schema decoder / of those, not decodable (diagnostics). */
    @Volatile var decoded = 0L
        private set
    @Volatile var undecodable = 0L
        private set

    private var cellIdentity: String? = null
    /** Networks the current cell says it belongs to (SIB1), MCC and MNC digits; empty before a SIB1. */
    @Volatile var towerPlmns: Set<String> = emptySet()
        private set
    /** The current cell; null before a SIB1 and after one that could not be read. */
    val servingCell: LteServingCell? get() = cellIdentity?.let { LteServingCell(it, towerPlmns) }
    private var servingPriority: Int? = null
    private val legacyPriority = HashMap<String, Int>()
    /** Highest priority SIB5 gives another LTE frequency; null when it gives none */
    private var otherLtePriority: Int? = null
    /** SIB1 schedules a SIB5 that has not arrived */
    private var awaitingSib5 = false
    /** When a finding began to wait for SIB5: (modem time stamp, arrival time) */
    private var heldSince: Pair<Long, Long>? = null
    /** (cell identity, finding) already reported; kept over cell changes, oldest dropped first */
    private val reported = LinkedHashSet<Pair<String?, String>>()
    /** Messages of the current cell already looked at */
    private val recent = ArrayDeque<Int>()
    /** The last SIB1 looked at: the one of the current cell */
    private var lastSib1: Int? = null

    fun reset() {
        endSession()
        reported.clear()
    }

    /**
     * The modem's message stream ended (scanning off, node lost, retry): the next message may
     * come from another cell, hours and kilometres later. Forget the cell read last, but not
     * what was reported, so that a cell is not reported again after every retry.
     *
     * Without this the networks and priorities of the old cell stood for the new one until its
     * SIB1 arrived: an identity request could be rated against a tower that was no longer there.
     */
    fun endSession() {
        newCell(null)
        lastSib1 = null
    }

    private fun newCell(identity: String?) {
        cellIdentity = identity
        towerPlmns = emptySet()
        servingPriority = null
        legacyPriority.clear()
        otherLtePriority = null
        awaitingSib5 = false
        heldSince = null
        // Neighbouring cells often send byte-identical SIBs: this cell's must be looked at again
        recent.clear()
    }

    /** True the first time the current cell gives this finding. */
    private fun firstReport(finding: String): Boolean {
        if (!reported.add(cellIdentity to finding)) return false
        if (reported.size > MAX_REPORTED) reported.remove(reported.first())
        return true
    }

    /** One BCCH-DL-SCH-Message: SIB1 or a system information message carrying other SIBs. */
    fun onBcchDlSch(pdu: ByteArray, timestamp: Long, nowMs: Long = System.currentTimeMillis()): List<NasSignalingEvent> {
        // Cells repeat their system information; the modem may deliver it again and again
        val hash = pdu.contentHashCode()
        // SIB1 says which cell this is, so it is only compared with the last one: a cell that
        // comes back (A, B, A) is a cell change although its SIB1 was seen before
        val isSib1 = pdu.isNotEmpty() && (pdu[0].toInt() and 0xC0) == SIB1_PREFIX
        val seen = if (isSib1) hash == lastSib1 else hash in recent
        if (seen) return emptyList()
        if (isSib1) {
            lastSib1 = hash
        } else {
            recent.addLast(hash)
            if (recent.size > RECENT_PDUS) recent.removeFirst()
        }

        val message = decode(ROOT_BCCH, pdu)?.uperPath("message", "c1")
        val events = ArrayList<NasSignalingEvent>()
        if (isSib1) sib1(message.uperPath("systemInformationBlockType1"), timestamp, nowMs, events)
        if (message == null) return events
        val blocks = message.uperPath("systemInformation", "criticalExtensions", "systemInformation-r8", "sib-TypeAndInfo")
        for (block in blocks as? List<*> ?: emptyList<Any?>()) {
            when ((block as? UperChoice)?.name) {
                "sib3" -> servingPriority = block.value.uperPath("cellReselectionServingFreqInfo", "cellReselectionPriority").int()
                "sib5" -> {
                    val list = block.value.uperPath("interFreqCarrierFreqList") as? List<*> ?: emptyList<Any?>()
                    otherLtePriority = list.mapNotNull { it.uperPath("cellReselectionPriority").int() }.maxOrNull()
                    awaitingSib5 = false
                }
                "sib6" -> {
                    val fdd = block.value.uperPath("carrierFreqListUTRA-FDD") as? List<*> ?: emptyList<Any?>()
                    val tdd = block.value.uperPath("carrierFreqListUTRA-TDD") as? List<*> ?: emptyList<Any?>()
                    note(RAT_3G, (fdd + tdd).mapNotNull { it.uperPath("cellReselectionPriority").int() })
                }
                "sib7" -> {
                    val list = block.value.uperPath("carrierFreqsInfoList") as? List<*> ?: emptyList<Any?>()
                    note(RAT_2G, list.mapNotNull { it.uperPath("commonInfo", "cellReselectionPriority").int() })
                }
            }
        }
        compare(timestamp, nowMs, events)
        return events
    }

    /** Call regularly: decides on what was received once SIB5 is overdue. */
    fun flush(nowMs: Long): List<NasSignalingEvent> {
        val (timestamp, since) = heldSince ?: return emptyList()
        if (nowMs - since in 0..SIB5_WAIT_MS) return emptyList()
        return ArrayList<NasSignalingEvent>().also { decideWithoutSib5(timestamp, nowMs, it) }
    }

    private fun decideWithoutSib5(timestamp: Long, nowMs: Long, events: MutableList<NasSignalingEvent>) {
        awaitingSib5 = false
        compare(timestamp, nowMs, events)
    }

    private fun note(rat: String, priorities: List<Int>) {
        val highest = priorities.maxOrNull() ?: return
        legacyPriority[rat] = maxOf(highest, legacyPriority[rat] ?: -1)
    }

    /** [sib1] is null when it could not be decoded. */
    private fun sib1(sib1: Any?, timestamp: Long, nowMs: Long, events: MutableList<NasSignalingEvent>) {
        val identity = (sib1.uperPath("cellAccessRelatedInfo", "cellIdentity") as? UperBits)?.bits
        if (identity == null || sib1 == null) {
            // Not the SIB1 read last, and which cell it belongs to is not known: the networks and
            // priorities held may be another cell's. Not known is the honest state, and rates an
            // identity request at its full level (ShannonAnomalyRules).
            heldSince?.let { decideWithoutSib5(it.first, nowMs, events) }
            newCell(null)
            return
        }
        if (identity != cellIdentity) {
            // The phone left before the old cell's SIB5 came: decide on what there is
            heldSince?.let { decideWithoutSib5(it.first, nowMs, events) }
            newCell(identity)
            awaitingSib5 = "sibType5" in scheduledSibs(sib1)
        }
        // Read every time: a transmitter can copy a cell identity and name another network
        towerPlmns = plmns(sib1)
        if (sib1.uperPath("schedulingInfoList") !is List<*>) return
        val scheduled = scheduledSibs(sib1)
        if ("sibType3" !in scheduled && firstReport(KEY_NO_SIB3)) {
            events += NasSignalingEvent.NoReselectionInfo(timestamp, System.currentTimeMillis(), isDownlink = true)
        }
    }

    /**
     * An entry without an MCC has the MCC of the entry before it (TS 36.331, `PLMN-Identity`).
     * Empty (not known) when any entry cannot be read: it could be the home network's.
     */
    private fun plmns(sib1: Any): Set<String> {
        fun digits(value: Any?) = (value as? List<*>)?.joinToString("") { it.toString() }
        var mcc: String? = null
        return (sib1.uperPath("cellAccessRelatedInfo", "plmn-IdentityList") as? List<*>).orEmpty().map { entry ->
            mcc = digits(entry.uperPath("plmn-Identity", "mcc")) ?: mcc
            val mnc = digits(entry.uperPath("plmn-Identity", "mnc"))
            if (mcc != null && mnc != null) mcc + mnc else return emptySet()
        }.toSet()
    }

    private fun scheduledSibs(sib1: Any): List<Any?> =
        (sib1.uperPath("schedulingInfoList") as? List<*>).orEmpty()
            .flatMap { it.uperPath("sib-MappingInfo") as? List<*> ?: emptyList<Any?>() }

    private fun compare(timestamp: Long, nowMs: Long, events: MutableList<NasSignalingEvent>) {
        val serving = servingPriority ?: return
        val highestLte = maxOf(serving, otherLtePriority ?: serving)
        val found = legacyPriority.filter { (rat, priority) -> priority >= highestLte && (cellIdentity to rat) !in reported }
        if (found.isEmpty()) {
            heldSince = null
            return
        }
        if (awaitingSib5) {
            if (heldSince == null) heldSince = timestamp to nowMs
            return
        }
        heldSince = null
        for ((rat, priority) in found) {
            if (firstReport(rat)) {
                events += NasSignalingEvent.LegacyReselectionPriority(
                    timestamp, System.currentTimeMillis(), isDownlink = true,
                    targetRat = rat, legacyPriority = priority, servingPriority = serving,
                    otherLtePriority = otherLtePriority
                )
            }
        }
    }

    /**
     * One DL-DCCH-Message that is an RRCConnectionReconfiguration or a
     * MobilityFromEUTRACommand; anything else gives no event.
     */
    fun onDlDcch(pdu: ByteArray, timestamp: Long): NasSignalingEvent? {
        val whole = decodeResult(ROOT_DCCH, pdu) ?: return null
        val message = whole.value.uperPath("message", "c1") ?: return null
        val now = System.currentTimeMillis()

        if ((message as? UperChoice)?.name == "rrcConnectionReconfiguration") {
            val choices = ArrayList<NasSignalingEvent.SecurityModeCommand>()
            algorithms(reconfiguration(message), "securityConfigHO", "handoverType", "securityAlgorithmConfig")
                ?.let { choices += securityChoice(it, timestamp, now) }
            // Cut at the release extensions: there are some
            if (!whole.complete) extensionChoices(pdu, timestamp, now, choices)
            // One event per message: the one that takes protection away, if any
            return choices.firstOrNull { it.cipherAlgorithm.isNullCipher }
                ?: choices.firstOrNull { it.integrityAlgorithm == IntegrityAlgorithm.EIA0 }
                ?: choices.firstOrNull()
        }

        val mobility = (message.uperPath("mobilityFromEUTRACommand", "criticalExtensions", "c1") as? UperChoice)?.value
        val purpose = mobility.uperPath("purpose") as? UperChoice ?: return null
        val to2g = when (purpose.name) {
            "handover" -> purpose.value.uperPath("targetRAT-Type") == "geran"
            "cellChangeOrder" -> (purpose.value.uperPath("targetRAT-Type") as? UperChoice)?.name == "geran"
            else -> false
        }
        if (!to2g) return null
        return NasSignalingEvent.Forced2gRedirect(
            timestamp, now, sourceRat = AuthType.LTE.displayName, isDownlink = true,
            releaseCause = if (mobility.uperPath("cs-FallbackIndicator") == true) LteRrcParser.RELEASE_CAUSE_CS_FALLBACK else purpose.name,
            csFallbackIndicated = mobility.uperPath("cs-FallbackIndicator") == true
        )
    }

    private fun reconfiguration(c1: Any?): Any? =
        c1.uperPath("rrcConnectionReconfiguration", "criticalExtensions", "c1", "rrcConnectionReconfiguration-r8")

    /** The algorithms in a handover security field, whichever kind of handover it is for. */
    private fun algorithms(from: Any?, field: String, type: String, config: String): Any? =
        ((from.uperPath(field, type) as? UperChoice)?.value as? Map<*, *>)?.get(config)

    private fun extensionChoices(
        pdu: ByteArray, timestamp: Long, now: Long, into: MutableList<NasSignalingEvent.SecurityModeCommand>
    ) {
        var extension = reconfiguration(decode(ROOT_DCCH_EXTENDED, pdu)?.uperPath("message", "c1"))
        // r8 > v890 > v920 > v1020 > v1130 > v1250 > v1310 > v1430 > v1510 > v1530
        while (true) {
            extension = extension.uperPath("nonCriticalExtension") ?: return
            extension.uperPath(
                "scg-Configuration-r12", "setup", "scg-ConfigPartSCG-r12", "mobilityControlInfoSCG-r12", "cipheringAlgorithmSCG-r12"
            )?.let { cipher ->
                into += NasSignalingEvent.SecurityModeCommand(
                    timestamp, now, cipherAlgorithm = cipher(cipher), integrityAlgorithm = null,
                    authType = AuthType.LTE, isDownlink = true, layer = SecurityLayer.RRC_SECONDARY
                )
            }
            algorithms(extension, "securityConfigHO-v1530", "handoverType-v1530", "securityAlgorithmConfig-r15")
                ?.let { into += securityChoice(it, timestamp, now) }
        }
    }

    private fun securityChoice(algorithms: Any, timestamp: Long, now: Long) = NasSignalingEvent.SecurityModeCommand(
        timestamp, now,
        cipherAlgorithm = cipher(algorithms.uperPath("cipheringAlgorithm")),
        integrityAlgorithm = algorithm(algorithms.uperPath("integrityProtAlgorithm"))?.let { IntegrityAlgorithm.fromLteId(it) }
            ?: IntegrityAlgorithm.UNKNOWN,
        authType = AuthType.LTE,
        isDownlink = true,
        layer = SecurityLayer.RRC_HANDOVER
    )

    private fun cipher(name: Any?): CipherAlgorithm =
        algorithm(name)?.let { CipherAlgorithm.fromLteId(it) } ?: CipherAlgorithm.UNKNOWN

    private fun decode(root: String, pdu: ByteArray): Any? = decodeResult(root, pdu)?.value

    private fun decodeResult(root: String, pdu: ByteArray): UperDecoder.Result? {
        val schema = decoder ?: return null
        decoded++
        val result = schema.decode(root, pdu)
        if (result == null) undecodable++
        return result
    }

    /** "eea2" / "eia0-v920" -> 2 / 0; null for a spare or unknown value */
    private fun algorithm(name: Any?): Int? =
        (name as? String)?.takeIf { it.startsWith("eea") || it.startsWith("eia") }?.getOrNull(3)?.digitToIntOrNull()

    private fun Any?.int(): Int? = (this as? Long)?.toInt()

    companion object {
        const val RAT_2G = "2G"
        const val RAT_3G = "3G"
        private const val ROOT_BCCH = "BCCH-DL-SCH-Message"
        private const val ROOT_DCCH = "DL-DCCH-Message"
        private const val ROOT_DCCH_EXTENDED = "DL-DCCH-Message-extended"
        private const val KEY_NO_SIB3 = "no-sib3"
        /**
         * How long a finding waits for a scheduled SIB5. System information repeats at least
         * every 5.12 s (rf512, TS 36.331 `si-Periodicity`), and the modem hands messages over
         * in bursts up to 10 s apart. In arrival time.
         */
        const val SIB5_WAIT_MS = 20_000L
        private const val RECENT_PDUS = 32
        private const val MAX_REPORTED = 64
        /** First two bits of a BCCH-DL-SCH-Message that is a SIB1: c1 (0), second alternative (1) */
        private const val SIB1_PREFIX = 0x40
    }
}
