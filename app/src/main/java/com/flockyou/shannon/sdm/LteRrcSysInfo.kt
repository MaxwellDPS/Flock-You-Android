package com.flockyou.shannon.sdm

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
 *    command.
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
        newCell(null)
        reported.clear()
        lastSib1 = null
    }

    private fun newCell(identity: String?) {
        cellIdentity = identity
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

        val message = decode(ROOT_BCCH, pdu)?.uperPath("message", "c1") ?: return emptyList()
        val events = ArrayList<NasSignalingEvent>()
        message.uperPath("systemInformationBlockType1")?.let { sib1(it, timestamp, nowMs, events) }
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

    private fun sib1(sib1: Any, timestamp: Long, nowMs: Long, events: MutableList<NasSignalingEvent>) {
        val identity = (sib1.uperPath("cellAccessRelatedInfo", "cellIdentity") as? UperBits)?.bits ?: return
        if (identity != cellIdentity) {
            // The phone left before the old cell's SIB5 came: decide on what there is
            heldSince?.let { decideWithoutSib5(it.first, nowMs, events) }
            newCell(identity)
            awaitingSib5 = "sibType5" in scheduledSibs(sib1)
        }
        if (sib1.uperPath("schedulingInfoList") !is List<*>) return
        val scheduled = scheduledSibs(sib1)
        if ("sibType3" !in scheduled && firstReport(KEY_NO_SIB3)) {
            events += NasSignalingEvent.NoReselectionInfo(timestamp, System.currentTimeMillis(), isDownlink = true)
        }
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
        val message = decode(ROOT_DCCH, pdu)?.uperPath("message", "c1") ?: return null
        val now = System.currentTimeMillis()

        val handover = message.uperPath(
            "rrcConnectionReconfiguration", "criticalExtensions", "c1", "rrcConnectionReconfiguration-r8",
            "securityConfigHO", "handoverType"
        ) as? UperChoice
        val algorithms = (handover?.value as? Map<*, *>)?.get("securityAlgorithmConfig")
        if (algorithms != null) {
            return NasSignalingEvent.SecurityModeCommand(
                timestamp, now,
                cipherAlgorithm = algorithm(algorithms.uperPath("cipheringAlgorithm"))?.let { CipherAlgorithm.fromLteId(it) }
                    ?: CipherAlgorithm.UNKNOWN,
                integrityAlgorithm = algorithm(algorithms.uperPath("integrityProtAlgorithm"))?.let { IntegrityAlgorithm.fromLteId(it) }
                    ?: IntegrityAlgorithm.UNKNOWN,
                authType = AuthType.LTE,
                isDownlink = true,
                layer = SecurityLayer.RRC_HANDOVER
            )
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

    private fun decode(root: String, pdu: ByteArray): Any? {
        val schema = decoder ?: return null
        decoded++
        val result = schema.decode(root, pdu)
        if (result == null) undecodable++
        return result?.value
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
