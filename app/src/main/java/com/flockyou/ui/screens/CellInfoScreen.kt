package com.flockyou.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.BuildConfig
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.service.SubsystemStatus
import com.flockyou.service.cellinfo.CellInfoReport
import com.flockyou.shannon.ShannonAnomaly
import com.flockyou.shannon.ShannonDiagStatistics
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.SubsystemStatusPresentation
import com.flockyou.ui.components.excludingKeys
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.sensor.SensorScreen
import com.flockyou.ui.components.toColor
import com.flockyou.ui.navigation.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

// The Cell info page of the Cellular sensor: serving cell(s) per SIM, every neighbour cell, and the Shannon modem
// diagnostics. The UI model is built off the main thread (CellInfoFormat.kt); CellInfoSections.kt draws it.

/** The part of [CellularUiState] this page shows; the page recomposes only when one of these changes. */
@Immutable
internal data class CellInfoSlice(
    val report: CellInfoReport?,
    val cellularStatus: SubsystemStatus,
    val shannonDiagStatus: SubsystemStatus,
    val shannonStatistics: ShannonDiagStatistics?,
    val shannonAnomalies: List<ShannonAnomaly>
)

/** One cell: simple rows, advanced-only rows, and every other property of the source object (advanced). */
@Immutable
internal data class CellCardModel(
    val key: String,
    val label: String,
    val summary: String,
    val simple: List<CellField>,
    val extras: List<CellField>,
    val otherRaw: List<RawField>
)

@Immutable
internal data class SimSectionModel(
    val key: String,
    val title: String,
    val headerSimple: List<CellField>,
    val headerAdvanced: List<CellField>,
    val serving: List<CellCardModel>,
    val otherRaw: List<RawField>
)

@Immutable
internal data class NeighbourGroupModel(val key: String, val title: String, val cells: List<CellCardModel>)

@Immutable
internal data class ShannonSectionModel(
    val status: SubsystemStatusPresentation,
    val statistics: ShannonDiagStatistics?,
    val anomalies: List<ShannonAnomaly>
)

@Immutable
internal data class CellInfoUiModel(
    val hasReport: Boolean,
    val permissionMissing: Boolean,
    val updatedText: String?,
    val sims: List<SimSectionModel>,
    val neighbourGroups: List<NeighbourGroupModel>,
    val neighbourCount: Int,
    val reportTimestampText: String,
    val error: String?,
    val reportRaw: List<RawField>,
    val shannon: ShannonSectionModel
)

private val REPORT_LIST_KEYS: Set<String> =
    (REPORT_SIM_KEYS.toList() + SIM_SERVING_KEYS.toList() + SIM_NEIGHBOUR_KEYS.toList()).toSet()

private fun cellCard(key: String, label: String, obj: Any, sim: CellProps): CellCardModel {
    val props = cellPropsOf(obj)
    val simple = simpleCellFields(props, sim)
    val extras = advancedCellExtras(props)
    val covered = (simple + extras).map { it.key }.toSet()
    return CellCardModel(
        key = key,
        label = label,
        summary = neighbourSummary(props),
        simple = simple,
        extras = extras,
        otherRaw = flattenRawFields(obj).excludingKeys(covered)
    )
}

/** Builds the whole page model. Pure apart from reflection over the report; call it off the main thread. */
internal fun buildCellInfoUiModel(slice: CellInfoSlice, isOemBuild: Boolean): CellInfoUiModel {
    val report = slice.report
    val reportProps = cellPropsOf(report)
    // A report without a per-SIM list is read as a single SIM holding the serving / neighbour lists itself.
    val simObjects: List<Any> = reportProps.list(*REPORT_SIM_KEYS).ifEmpty {
        if (report != null && (reportProps.list(*SIM_SERVING_KEYS).isNotEmpty() ||
                reportProps.list(*SIM_NEIGHBOUR_KEYS).isNotEmpty())
        ) listOf(report) else emptyList()
    }

    val sims = ArrayList<SimSectionModel>()
    val groups = ArrayList<NeighbourGroupModel>()
    var neighbourCount = 0
    simObjects.forEachIndexed { position, simObj ->
        val sim = cellPropsOf(simObj)
        val simIndex = simIndexOf(sim, position)
        val simKey = "$simIndex-$position"
        val title = simTitleOf(sim)
        val servingProps = sim.list(*SIM_SERVING_KEYS)
        val servingAsProps = servingProps.map { cellPropsOf(it) }
        val serving = servingProps.mapIndexed { i, cell ->
            cellCard("serving-$simKey-$i", servingCellLabel(servingAsProps, i), cell, sim)
        }
        val headerAdvanced = simHeaderFields(sim, advanced = true)
        val simCovered = headerAdvanced.map { it.key }.toSet() + SIM_SERVING_KEYS + SIM_NEIGHBOUR_KEYS
        sims += SimSectionModel(
            key = simKey,
            title = title,
            headerSimple = simHeaderFields(sim, advanced = false),
            headerAdvanced = headerAdvanced,
            serving = serving,
            otherRaw = if (simObj === report) emptyList() else flattenRawFields(simObj).excludingKeys(simCovered)
        )

        val neighbours = sim.list(*SIM_NEIGHBOUR_KEYS)
        neighbourCount += neighbours.size
        val cards = neighbours.mapIndexed { i, cell ->
            val props = cellPropsOf(cell)
            cellRatOf(props) to cellCard(neighbourKey(simIndex, props, i), "Neighbour", cell, sim)
        }
        cards.groupBy({ it.first }, { it.second }).forEach { (rat, cells) ->
            val groupTitle = if (simObjects.size > 1) "$title · ${rat.label} (${cells.size})" else "${rat.label} (${cells.size})"
            groups += NeighbourGroupModel("nbg-$simKey-${rat.name}", groupTitle, cells)
        }
    }

    val timestamp = reportProps.long("timestamp", "timestampMs", "updatedAt", "capturedAt")
    val permissionMissing = slice.cellularStatus is SubsystemStatus.PermissionDenied ||
        reportProps.bool("permissionMissing", "missingPermission", "permissionDenied") == true
    val error = reportProps.text("error", "errorMessage")

    return CellInfoUiModel(
        hasReport = report != null,
        permissionMissing = permissionMissing,
        updatedText = cellInfoUpdatedText(timestamp),
        sims = sims,
        neighbourGroups = groups,
        neighbourCount = neighbourCount,
        reportTimestampText = timestamp?.let { cellInfoUpdatedText(it)?.removePrefix("Updated ") } ?: CELL_UNKNOWN,
        error = error,
        reportRaw = if (report == null) emptyList() else flattenRawFields(report).excludingKeys(REPORT_LIST_KEYS),
        shannon = ShannonSectionModel(
            status = shannonStatusPresentation(slice.shannonDiagStatus, isOemBuild),
            statistics = slice.shannonStatistics,
            anomalies = slice.shannonAnomalies
        )
    )
}

private val EmptyCellInfoUiModel = buildCellInfoUiModel(
    CellInfoSlice(null, SubsystemStatus.Idle, SubsystemStatus.Idle, null, emptyList()),
    isOemBuild = false
)

/**
 * Cell info: full details of the serving cell per SIM and of every neighbour cell, plus the Shannon modem
 * diagnostics. Collects only [MainViewModel.cellularState], narrowed to the fields shown.
 */
@Composable
fun CellInfoScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onNavigate: (Route) -> Unit = {}
) {
    val isOemBuild = BuildConfig.IS_OEM_BUILD
    val modelFlow = remember(viewModel) {
        viewModel.cellularState
            .map {
                CellInfoSlice(
                    report = it.cellInfoReport,
                    cellularStatus = it.cellularStatus,
                    shannonDiagStatus = it.shannonDiagStatus,
                    shannonStatistics = it.shannonStatistics,
                    shannonAnomalies = it.shannonAnomalies
                )
            }
            .distinctUntilChanged()
            .map { buildCellInfoUiModel(it, isOemBuild) }
            .flowOn(Dispatchers.Default)
    }
    val model by modelFlow.collectAsStateWithLifecycle(initialValue = EmptyCellInfoUiModel)
    val advanced = LocalAdvancedMode.current

    SensorScreen(
        title = "Cell info",
        onNavigateBack = onNavigateBack,
        hue = DetectionProtocol.CELLULAR.toColor()
    ) {
        cellInfoContent(model = model, advanced = advanced)
    }
}
