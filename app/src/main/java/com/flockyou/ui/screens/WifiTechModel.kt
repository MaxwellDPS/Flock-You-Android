package com.flockyou.ui.screens

import com.flockyou.service.RogueWifiMonitor
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBar
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/*
 * Advanced-mode Technical details of the Wi-Fi sensor screen as visual groups, one per question (how is scanning
 * going, is Android throttling it, what is around you, which channels are crowded, what does the rogue-WiFi
 * monitor hold), plus the per-network and per-event panels. Pure; WifiTechGroupsTest checks that every row the
 * former key/value lists showed is in here.
 */

/** Congestion tone of a channel, as the simple-mode bars: busy above 10 networks, moderate above 5. */
private fun channelTone(count: Int): TechTone = when {
    count > 10 -> TechTone.HIGH
    count > 5 -> TechTone.MEDIUM
    else -> TechTone.GOOD
}

/** Text of the most congested channel, as the simple-mode line. */
internal fun wifiMostCongestedText(channelsByCount: List<Pair<Int, Int>>): String {
    val most = channelsByCount.firstOrNull()
    return if (most != null) "Most congested: Channel ${most.first} (${most.second} networks)" else "No channel data yet"
}

/**
 * Groups of the Wi-Fi Technical details in advanced mode.
 *
 * @param monitorModeOn null when unknown; only shown when [monitorModeAvailable]
 * @param wifiDetectionsTotal Wi-Fi detections of the last 24 hours
 */
internal fun wifiTechnicalGroups(
    model: WifiScreenModel,
    monitorModeAvailable: Boolean,
    monitorModeOn: Boolean?,
    wifiDetectionsTotal: Int
): List<TechGroup> {
    val state = model.state
    val stats = state.scanStats
    val env = state.rogueWifiStatus
    val deauthThreats = model.anomalies.count { it.type == RogueWifiMonitor.WifiAnomalyType.DEAUTH_ATTACK }
    val channelList = model.channelsByCount.map { it.first }.sorted()

    val scanning = TechGroup(
        "How is scanning going?",
        buildList {
            add(
                TechBlock.Stats(
                    buildList {
                        add(TechStat("Scan path", wifiScanPathLabel(stats)))
                        add(TechStat("Idle policy", wifiIdlePolicyLabel(stats)))
                        if (monitorModeAvailable) {
                            add(
                                TechStat(
                                    "Monitor mode",
                                    when (monitorModeOn) {
                                        true -> "On"
                                        false -> "Off"
                                        null -> radioTechValue(null)
                                    }
                                )
                            )
                        }
                        add(TechStat("Subsystem status", state.wifiStatus.toIpcString()))
                    }
                )
            )
            add(
                TechBlock.Distribution(
                    "Scans",
                    listOf(
                        TechBar("Requested", stats.totalWifiScans.toFloat(), stats.totalWifiScans.toString()),
                        TechBar("OK", stats.successfulWifiScans.toFloat(), stats.successfulWifiScans.toString()),
                        TechBar("Failed", stats.failedWifiScans.toFloat(), stats.failedWifiScans.toString()),
                        TechBar("Throttled", stats.throttledWifiScans.toFloat(), stats.throttledWifiScans.toString())
                    ),
                    "${stats.totalWifiScans} requested · ${stats.successfulWifiScans} ok · " +
                        "${stats.failedWifiScans} failed · ${stats.throttledWifiScans} throttled"
                )
            )
            add(
                TechBlock.Stats(
                    listOf(
                        TechStat("Successful scans", stats.successfulWifiScans.toString()),
                        // Same counter as "Networks seen (all scans)"; kept under its debug-export name.
                        TechStat("Networks seen", stats.wifiNetworksSeen.toString())
                    )
                )
            )
            add(
                TechBlock.Flags(
                    listOf(
                        TechFlag("Scanning", state.isScanning, TechTone.GOOD),
                        TechFlag("Idle scans privileged", stats.wifiIdlePrivilegedScan, TechTone.GOOD),
                        TechFlag("Last idle paused scanning", stats.wifiLastIdlePaused, TechTone.MEDIUM)
                    )
                )
            )
            add(
                TechBlock.Stats(
                    listOf(
                        TechStat(
                            "Last successful scan",
                            stats.lastWifiSuccessTime?.let { UiTimeFormat.format(it, WIFI_DATE_TIME_PATTERN) } ?: "never"
                        ),
                        TechStat(
                            "Device idle since",
                            radioTechValue(stats.wifiDeviceIdleSinceMs?.let { UiTimeFormat.format(it, WIFI_DATE_TIME_PATTERN) })
                        ),
                        TechStat(
                            "Last idle end",
                            radioTechValue(stats.wifiLastIdleEndMs?.let { UiTimeFormat.format(it, WIFI_DATE_TIME_PATTERN) })
                        ),
                        TechStat("Last idle duration", "${stats.wifiLastIdleDurationMs / 1000} s")
                    )
                )
            )
        }
    )

    val around = TechGroup(
        "What is around you?",
        buildList {
            env?.strongestSignal?.let { rssi ->
                add(TechBlock.Gauge("Strongest signal", rssi.toFloat(), TechBands.rssi.first().from, TechBands.rssi.last().to, "$rssi dBm", TechBands.rssi))
            }
            add(
                TechBlock.Stats(
                    buildList {
                        if (env?.strongestSignal == null) add(TechStat("Strongest signal", radioTechValue(null)))
                        add(TechStat("Networks seen", radioTechValue(env?.let { "${it.totalNetworks} · ${it.hiddenNetworks} hidden SSIDs" })))
                        add(TechStat("Networks seen (all scans)", stats.wifiNetworksSeen.toString()))
                        add(radioTechCount("Deauth threats", deauthThreats, TechTone.HIGH))
                        add(radioTechCount("Wi-Fi detections (24 h)", wifiDetectionsTotal, TechTone.MEDIUM))
                    }
                )
            )
            if (env != null) {
                add(
                    TechBlock.Stats(
                        listOf(
                            TechStat("Total networks", env.totalNetworks.toString()),
                            radioTechCount("Open networks", env.openNetworks, TechTone.MEDIUM),
                            TechStat("Hidden networks", env.hiddenNetworks.toString()),
                            radioTechCount("Potential evil twins", env.potentialEvilTwins, TechTone.HIGH),
                            radioTechCount("Suspicious networks", env.suspiciousNetworks, TechTone.HIGH),
                            TechStat("Last scan", UiTimeFormat.format(env.lastScanTime, WIFI_TIME_PATTERN))
                        )
                    )
                )
            }
        }
    )

    val channels = TechGroup(
        "Which channels are crowded?",
        listOf(
            TechBlock.Chips(
                "Channels",
                channelList.map { TechChip(it.toString()) },
                mono = true,
                entryText = channelList.joinToString(" ").ifEmpty { radioTechValue(null) }
            ),
            TechBlock.Distribution(
                "Channel congestion",
                model.channelsByCount.map { (channel, count) -> TechBar("Ch $channel", count.toFloat(), count.toString()) },
                wifiMostCongestedText(model.channelsByCount)
            ),
            TechBlock.Chips(
                "Crowded channels",
                model.channelsByCount.filter { it.second > 5 }.map { (channel, count) ->
                    TechChip("Ch $channel: $count, ${if (count > 10) "busy" else "moderate"}", channelTone(count))
                }
            )
        )
    )

    val rogue = TechGroup(
        "What the rogue Wi-Fi monitor holds",
        buildList {
            add(
                TechBlock.Stats(
                    listOf(
                        radioTechCount("Threats (shown)", state.anomalies.size, TechTone.HIGH),
                        radioTechCount("Suspicious networks (reported)", state.suspiciousNetworks.size, TechTone.MEDIUM),
                        radioTechCount("Suspicious networks (unique BSSID)", model.networks.size, TechTone.MEDIUM),
                        TechStat("Timeline events (retained)", model.eventsAll.size.toString()),
                        TechStat("History buckets", state.history24h.size.toString()),
                        TechStat("Tracked networks (history)", state.networkHistory.size.toString()),
                        TechStat("Following candidates (sightings)", state.networkSightings.size.toString())
                    )
                )
            )
            if (env == null) add(TechBlock.Note("Rogue Wi-Fi status", "No rogue WiFi status available"))
        }
    )

    return listOf(scanning, wifiThrottleGroup(stats), around, channels, rogue)
}

/** Technical details of a flagged network (advanced): signal, where and how it was seen, and its identity. */
internal fun wifiSuspiciousNetworkGroups(network: RogueWifiMonitor.SuspiciousNetwork): List<TechGroup> = listOf(
    TechGroup(
        "What is it?",
        listOf(
            TechBlock.Gauge(
                "Signal",
                network.rssi.toFloat(),
                TechBands.rssi.first().from,
                TechBands.rssi.last().to,
                "${network.rssi} dBm",
                TechBands.rssi
            ),
            TechBlock.Stats(
                listOf(
                    TechStat("Frequency", "${network.frequency} MHz"),
                    TechStat(
                        "Security",
                        if (network.isOpen) "Open (No encryption)" else "Encrypted",
                        if (network.isOpen) TechTone.MEDIUM else TechTone.GOOD
                    )
                )
            ),
            TechBlock.Fields(
                buildList {
                    add("BSSID" to network.bssid)
                    wifiLocation(network.latitude, network.longitude)?.let { add("Location" to it) }
                }
            )
        )
    ),
    TechGroup(
        "When was it seen?",
        listOf(
            TechBlock.Span(
                "First seen",
                UiTimeFormat.format(network.firstSeen, WIFI_TIME_PATTERN),
                "Last seen",
                UiTimeFormat.format(network.lastSeen, WIFI_TIME_PATTERN),
                sightingSpanText(network.firstSeen, network.lastSeen)
            ),
            TechBlock.Stats(listOf(TechStat("Times seen", network.seenCount.toString())))
        )
    )
)

/** Technical details of a rogue-WiFi timeline event (advanced): what, how strong, and where and when. */
internal fun wifiEventGroups(event: RogueWifiMonitor.WifiEvent): List<TechGroup> = listOf(
    TechGroup(
        "Event",
        buildList {
            add(
                TechBlock.Stats(
                    listOf(
                        TechStat("Type", event.type.displayName),
                        TechStat("Threat level", event.threatLevel.displayName, event.threatLevel.techTone())
                    )
                )
            )
            add(TechBlock.Flags(listOf(TechFlag("Anomaly", event.isAnomaly, event.threatLevel.techTone()))))
            event.rssi?.let { rssi ->
                add(TechBlock.Gauge("Signal", rssi.toFloat(), TechBands.rssi.first().from, TechBands.rssi.last().to, "$rssi dBm", TechBands.rssi))
            }
            add(
                TechBlock.Fields(
                    listOf(
                        "Time" to UiTimeFormat.format(event.timestamp, WIFI_DATE_TIME_PATTERN),
                        "Location" to wifiLocation(event.latitude, event.longitude),
                        "SSID" to event.ssid?.ifEmpty { "(Hidden)" },
                        "BSSID" to event.bssid
                    )
                )
            )
        }
    )
)
