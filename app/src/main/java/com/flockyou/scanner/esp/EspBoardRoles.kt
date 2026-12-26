package com.flockyou.scanner.esp

/** What the user switched on for the sniffer boards. */
data class EspSnifferWants(
    val wifi: Boolean = true,
    val ble: Boolean = true,
    val ieee154: Boolean = true,
    /** 802.15.4 may go to the WiFi board when no other board has the radio (opt-in). */
    val ieee154OnSharedBoard: Boolean = false,
    val subGhz: Boolean = true,
    val nrf24: Boolean = true
)

/**
 * Decides what each plugged-in board captures. Pure Kotlin, unit tested.
 *
 * A board has one 2.4 GHz radio (the C5 adds 5 GHz on the same radio), so everything it is
 * asked to do at once costs capture time for the rest:
 * - One board: WiFi and BLE share it. 802.15.4 stays off, a third sharer would take capture
 *   time from both, unless the user opted in ([EspSnifferWants.ieee154OnSharedBoard]): then it
 *   joins them, on the airtime the firmware's coexistence arbiter gives it.
 * - Two or more: the board with the most WiFi bands does WiFi alone; the next does BLE and
 *   802.15.4. Further boards idle.
 * The CC1101 and nRF24 modules are separate radios and run on whichever board has them.
 */
object EspBoardRoles {
    /** Sub-GHz ISM frequencies watched for a continuous carrier, as in docs/dev/detection-reference.md "RF". */
    val SUBGHZ_FREQUENCIES_HZ = listOf(315_000_000L, 433_920_000L, 868_350_000L, 915_000_000L)

    /** Share of the radio BLE gets when it has to share a board with WiFi. */
    const val SHARED_BLE_WINDOW_PERCENT = 30

    /**
     * Share BLE gets on a board that also listens to 802.15.4. Must be set: without WiFi the
     * firmware's default is 100, which would leave 802.15.4 no airtime.
     */
    const val BLE_WITH_IEEE154_WINDOW_PERCENT = 70

    /**
     * Channels for a dual-band board that also has to serve BLE: hopping over every 2.4 and
     * 5 GHz channel takes about ten seconds a round, so only the three non-overlapping
     * 2.4 GHz channels and the 5 GHz channels without radar sharing are visited. A board
     * that does WiFi alone hops over everything (empty list).
     */
    val SHARED_DUAL_BAND_CHANNELS_MHZ = listOf(2412, 2437, 2462, 5180, 5200, 5220, 5240, 5745, 5765, 5785, 5805, 5825)

    const val SHARED_DWELL_MS = 250
    const val WIFI_ONLY_DWELL_MS = 200

    fun <K> assign(boards: Map<K, EspBoardInfo>, wants: EspSnifferWants): Map<K, EspCaptureConfig> {
        if (boards.isEmpty()) return emptyMap()
        val keys = boards.keys.toList()
        fun info(k: K) = boards.getValue(k)

        val wifiBoard = if (!wants.wifi) null else keys.filter { info(it).wifi }
            .maxWithOrNull(compareBy<K> { info(it).bands.size }.thenBy { if (info(it).ble) 0 else 1 })
        // BLE prefers a board that is not doing WiFi, and one that hears extended advertising
        val bleBoard = if (!wants.ble) null else keys.filter { info(it).ble }
            .maxWithOrNull(compareBy<K> { if (it != wifiBoard) 1 else 0 }.thenBy { if (info(it).bleExtended) 1 else 0 })
        val ieeeBoard = if (!wants.ieee154) null else keys.firstOrNull { info(it).ieee154 && it != wifiBoard }
            ?: if (wants.ieee154OnSharedBoard) keys.firstOrNull { info(it).ieee154 } else null
        val subGhzBoard = if (!wants.subGhz) null else keys.firstOrNull { info(it).subGhz }
        val nrfBoard = if (!wants.nrf24) null else keys.firstOrNull { info(it).nrf24 }

        return keys.associateWith { k ->
            val wifi = k == wifiBoard
            val ble = k == bleBoard
            val ieee = k == ieeeBoard
            EspCaptureConfig(
                wifi = wifi,
                frequenciesMhz = if (wifi && ble && info(k).fiveGhz) SHARED_DUAL_BAND_CHANNELS_MHZ else emptyList(),
                dwellMs = if (wifi && !ble) WIFI_ONLY_DWELL_MS else SHARED_DWELL_MS,
                ble = ble,
                bleExtended = info(k).bleExtended,
                bleWindowPercent = when {
                    wifi && ble -> SHARED_BLE_WINDOW_PERCENT
                    ble && ieee -> BLE_WITH_IEEE154_WINDOW_PERCENT
                    else -> null
                },
                ieee154 = ieee,
                subGhzHz = if (k == subGhzBoard) SUBGHZ_FREQUENCIES_HZ else emptyList(),
                nrf24 = k == nrfBoard
            )
        }
    }

    /** Plain words for what one board is doing, for the status screen. */
    fun describe(config: EspCaptureConfig, info: EspBoardInfo): String {
        val parts = buildList {
            if (config.wifi) add(if (info.fiveGhz) "WiFi 2.4 and 5 GHz" else "WiFi 2.4 GHz")
            if (config.ble) add("Bluetooth LE")
            if (config.ieee154) add("Zigbee/Thread")
            if (config.subGhzHz.isNotEmpty()) add("sub-GHz levels")
            if (config.nrf24) add("2.4 GHz channel energy")
        }
        return if (parts.isEmpty()) "Standing by" else parts.joinToString(", ")
    }
}
