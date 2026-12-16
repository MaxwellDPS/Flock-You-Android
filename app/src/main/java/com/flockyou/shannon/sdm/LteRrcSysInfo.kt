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
 *  - Reported: 2G or 3G priority >= the serving frequency's priority, once per cell and
 *    technology. Both SIBs are needed: the legacy SIB waits for SIB3 of the same cell.
 *  - Not reported: a 2G / 3G priority below the serving one (ordinary fallback layers), and
 *    frequencies listed without a priority.
 *  - Reported: SIB1 that schedules no SIB3. A cell always broadcasts its reselection
 *    settings; a transmitter built only to catch phones may not (Rayhunter: "incomplete
 *    SIB").
 *
 * The cell is told apart by the cell identity in SIB1; a SIB1 with another identity starts
 * over. The identity is kept in memory for that comparison only.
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
    private val reported = HashSet<String>()
    private val recent = ArrayDeque<Int>()

    fun reset() {
        newCell(null)
        recent.clear()
    }

    private fun newCell(identity: String?) {
        cellIdentity = identity
        servingPriority = null
        legacyPriority.clear()
        reported.clear()
    }

    /** One BCCH-DL-SCH-Message: SIB1 or a system information message carrying other SIBs. */
    fun onBcchDlSch(pdu: ByteArray, timestamp: Long): List<NasSignalingEvent> {
        // Cells repeat their system information; the modem may deliver it again and again
        val hash = pdu.contentHashCode()
        if (hash in recent) return emptyList()
        recent.addLast(hash)
        if (recent.size > RECENT_PDUS) recent.removeFirst()

        val message = decode(ROOT_BCCH, pdu)?.uperPath("message", "c1") ?: return emptyList()
        val events = ArrayList<NasSignalingEvent>()
        message.uperPath("systemInformationBlockType1")?.let { sib1(it, timestamp, events) }
        val blocks = message.uperPath("systemInformation", "criticalExtensions", "systemInformation-r8", "sib-TypeAndInfo")
        for (block in blocks as? List<*> ?: emptyList<Any?>()) {
            when ((block as? UperChoice)?.name) {
                "sib3" -> servingPriority = block.value.uperPath("cellReselectionServingFreqInfo", "cellReselectionPriority").int()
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
        compare(timestamp, events)
        return events
    }

    private fun note(rat: String, priorities: List<Int>) {
        val highest = priorities.maxOrNull() ?: return
        legacyPriority[rat] = maxOf(highest, legacyPriority[rat] ?: -1)
    }

    private fun sib1(sib1: Any, timestamp: Long, events: MutableList<NasSignalingEvent>) {
        val identity = (sib1.uperPath("cellAccessRelatedInfo", "cellIdentity") as? UperBits)?.bits ?: return
        if (identity != cellIdentity) newCell(identity)
        val schedule = sib1.uperPath("schedulingInfoList") as? List<*> ?: return
        val scheduled = schedule.flatMap { it.uperPath("sib-MappingInfo") as? List<*> ?: emptyList<Any?>() }
        if ("sibType3" !in scheduled && reported.add(KEY_NO_SIB3)) {
            events += NasSignalingEvent.NoReselectionInfo(timestamp, System.currentTimeMillis(), isDownlink = true)
        }
    }

    private fun compare(timestamp: Long, events: MutableList<NasSignalingEvent>) {
        val serving = servingPriority ?: return
        for ((rat, priority) in legacyPriority) {
            if (priority >= serving && reported.add(rat)) {
                events += NasSignalingEvent.LegacyReselectionPriority(
                    timestamp, System.currentTimeMillis(), isDownlink = true,
                    targetRat = rat, legacyPriority = priority, servingPriority = serving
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
            releaseCause = if (mobility.uperPath("cs-FallbackIndicator") == true) LteRrcParser.RELEASE_CAUSE_CS_FALLBACK else purpose.name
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
        private const val RECENT_PDUS = 32
    }
}
