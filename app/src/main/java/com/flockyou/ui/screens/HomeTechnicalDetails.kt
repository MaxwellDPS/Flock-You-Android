package com.flockyou.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.flockyou.service.ScanError
import com.flockyou.service.ScanStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.DiagBands
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.asTechTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.percentOf
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/** Subsystem statuses shown in the Home technical details, in display order. */
internal fun homeSubsystemStatuses(state: HomeUiState): List<Pair<String, SubsystemStatus>> = listOf(
    "BLE" to state.bleStatus,
    "Wi-Fi" to state.wifiStatus,
    "Location (GPS)" to state.locationStatus,
    "Cellular" to state.cellularStatus,
    "Satellite" to state.satelliteStatus,
    "Shannon diag" to state.shannonDiagStatus
)

/**
 * Raw fallback over every HomeUiState field that has no bespoke row in [HomeTechnicalDetails]
 * (tile counts, connection state, sensor counts...). The needs-attention detections are left
 * out: each one already has its own row with a full technical section.
 */
internal fun homeStateRawFields(state: HomeUiState): List<RawField> = rawFieldsOf(
    "isScanning" to state.isScanning,
    "sensorsOn" to state.sensorsOn,
    "sensorsTotal" to state.sensorsTotal,
    "lastPassAt" to state.lastPassAt,
    "needsAttentionShown" to state.needsAttention.size,
    "needsAttentionIds" to state.needsAttention.map { it.model.id },
    "needsAttentionTotal" to state.needsAttentionTotal,
    "countsToday" to state.countsToday,
    "worstByProtocol" to state.worstByProtocol.mapKeys { it.key.name },
    "cellularAnomalyCount" to state.cellularAnomalyCount,
    "rogueWifiAnomalyCount" to state.rogueWifiAnomalyCount,
    "rfAnomalyCount" to state.rfAnomalyCount,
    "ultrasonicBeaconCount" to state.ultrasonicBeaconCount,
    "satelliteAnomalyCount" to state.satelliteAnomalyCount,
    "satelliteConnected" to state.satelliteConnected,
    "satelliteProvider" to state.satelliteProvider,
    "gnssAnomalyCount" to state.gnssAnomalyCount,
    "bleDeviceCount" to state.bleDeviceCount,
    "wifiNetworkCount" to state.wifiNetworkCount,
    "flipperConnectionState" to state.flipperConnectionState,
    "detectorIssueCount" to state.detectorIssueCount,
    "advancedMode" to state.advancedMode
)

private const val HOME_TECH_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"

private const val HOME_EM_DASH = "—"

/** "Paused · Paused · device idle": class name and the one-line presentation, as the old subsystem rows read. */
internal fun homeSubsystemText(status: SubsystemStatus): String =
    "${status.javaClass.simpleName} · ${status.presentation().oneLine()}"

/**
 * Home technical details as visual groups (manifest 1 + 15c): scan status, subsystems as status chips, recent errors,
 * battery on its bands, service flags, detection totals. Pure; the raw fallbacks are drawn by [HomeTechnicalDetails].
 */
internal fun homeTechGroups(state: HomeUiState, privilegeModeText: String): List<TechGroup> = buildList {
    add(
        TechGroup(
            "Is it scanning?",
            listOf(
                TechBlock.Flags(listOf(TechFlag("Scanning", state.isScanning, TechTone.GOOD))),
                TechBlock.Gauge(
                    label = "Sensors on",
                    value = percentOf(state.sensorsOn, state.sensorsTotal),
                    min = 0f,
                    max = 100f,
                    valueText = "${state.sensorsOn} / ${state.sensorsTotal}",
                    bands = SENSORS_ON_BANDS
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat(
                            "Scan status class",
                            state.scanStatus.javaClass.simpleName,
                            if (state.scanStatus is ScanStatus.Error) TechTone.HIGH else TechTone.NEUTRAL
                        ),
                        TechStat("Privilege mode", privilegeModeText)
                    )
                ),
                TechBlock.Fields(
                    listOf(
                        "Scan status" to state.scanStatus.toString(),
                        "Last pass" to state.lastPassAt?.let { "${UiTimeFormat.format(it, HOME_TECH_TIME_PATTERN)} ($it)" }
                    )
                )
            )
        )
    )

    add(
        TechGroup(
            "Subsystems",
            homeSubsystemStatuses(state).map { (name, status) ->
                val p = status.presentation()
                TechBlock.Chips(
                    label = name,
                    items = listOfNotNull(
                        TechChip(p.label, p.tone.asTechTone()),
                        p.detail?.takeIf { it.isNotBlank() }?.let { TechChip(it) },
                        status.javaClass.simpleName.takeIf { it != p.label }?.let { TechChip(it) }
                    ),
                    entryText = homeSubsystemText(status)
                )
            }
        )
    )

    add(
        TechGroup(
            "Recent errors (${state.recentErrors.size})",
            if (state.recentErrors.isEmpty()) {
                listOf(TechBlock.Stats(listOf(TechStat("Errors", "none", TechTone.GOOD))))
            } else {
                state.recentErrors.flatMapIndexed { index, error -> scanErrorBlocks(index, error) }
            }
        )
    )

    val battery = state.batteryState
    add(
        TechGroup(
            "Battery",
            if (battery == null) {
                listOf(TechBlock.Fields(listOf("Battery state" to null)))
            } else {
                listOf(
                    TechBlock.Gauge(
                        label = "Battery",
                        value = battery.batteryPercent.toFloat(),
                        min = 0f,
                        max = 100f,
                        valueText = "${battery.batteryPercent}%",
                        bands = DiagBands.battery
                    ),
                    TechBlock.Flags(listOf(TechFlag("Charging", battery.isCharging, TechTone.GOOD))),
                    TechBlock.Stats(listOf(TechStat("Mode name", battery.modeName))),
                    TechBlock.Fields(listOf("Mode id" to battery.modeId))
                )
            }
        )
    )

    val flags = state.serviceFlags
    add(
        TechGroup(
            "Service flags",
            listOf(
                TechBlock.Flags(
                    listOf(
                        TechFlag("Database available", flags.databaseAvailable, TechTone.GOOD),
                        TechFlag("Microphone foreground refused", flags.microphoneForegroundRefused, TechTone.HIGH)
                    )
                ),
                TechBlock.Chips(
                    label = "High-activity devices (${flags.highActivityDevices.size})",
                    items = flags.highActivityDevices.map { TechChip(it, TechTone.MEDIUM) },
                    mono = true
                ),
                TechBlock.Fields(listOf("Shannon diag status" to flags.shannonDiagStatus.toString()))
            )
        )
    )

    val last = state.lastDetection
    add(
        TechGroup(
            "Detections",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Total count", state.totalCount.toString()),
                        TechStat("High threat count", state.highThreatCount.toString(), if (state.highThreatCount > 0) TechTone.HIGH else TechTone.NEUTRAL),
                        TechStat("Needs attention", "${state.needsAttentionTotal}", if (state.needsAttentionTotal > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                        TechStat("Last detection type", last?.deviceType?.let { "${it.displayName} (${it.name})" } ?: HOME_EM_DASH),
                        TechStat("Last detection name", last?.deviceName ?: HOME_EM_DASH)
                    )
                ),
                TechBlock.Fields(listOf("Last detection id" to last?.id))
            )
        )
    )
}

/** Share of the build's sensors that are on: none is a problem, under half is worth a look. */
private val SENSORS_ON_BANDS = listOf(
    TechBand(0f, 1f, TechTone.HIGH, "None"),
    TechBand(1f, 50f, TechTone.MEDIUM, "Few"),
    TechBand(50f, 100f, TechTone.GOOD, "Most")
)

private fun scanErrorBlocks(index: Int, error: ScanError): List<TechBlock> {
    val prefix = "#${index + 1}"
    return listOf(
        TechBlock.Note("$prefix message", error.message, if (error.recoverable) TechTone.MEDIUM else TechTone.HIGH),
        TechBlock.Stats(
            listOf(
                TechStat("$prefix subsystem", error.subsystem),
                TechStat("$prefix code", error.code.toString())
            )
        ),
        TechBlock.Flags(listOf(TechFlag("$prefix recoverable", error.recoverable, TechTone.GOOD))),
        TechBlock.Fields(listOf("$prefix time" to "${UiTimeFormat.format(error.timestamp, HOME_TECH_TIME_PATTERN)} (${error.timestamp})"))
    )
}

/**
 * Home "Technical details" (manifest 1 + 15c): hidden in simple mode, collapsed by default in
 * advanced mode. The groups of [homeTechGroups], then each subsystem status object and a raw fallback over the
 * remaining HomeUiState fields, folded.
 */
@Composable
fun HomeTechnicalDetails(
    state: HomeUiState,
    privilegeModeText: String,
    modifier: Modifier = Modifier
) {
    TechnicalDetailsSection(modifier = modifier, visibleInSimpleMode = false) { _ ->
        val groups = remember(state, privilegeModeText) { homeTechGroups(state, privilegeModeText) }
        TechGroups(groups)

        homeSubsystemStatuses(state).forEach { (name, status) ->
            RawFieldsSection(obj = status, title = "$name status fields", initiallyExpanded = false)
        }
        val raw = remember(state) { homeStateRawFields(state) }
        RawFieldsSection(fields = raw, title = "Home state fields", initiallyExpanded = false)
    }
}
