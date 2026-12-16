package com.flockyou.ui.screens

import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.model.Detection
import com.flockyou.export.ExportEscaping
import com.flockyou.export.ExportManager
import com.flockyou.export.ExportRedaction
import com.flockyou.export.GeoJsonWriter
import com.flockyou.export.GpxWriter
import com.flockyou.export.LocationPrecision
import com.flockyou.export.WigleCsvWriter
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.export.sweep.RouteSweepReport
import com.flockyou.export.sweep.SweepReportRenderer
import com.flockyou.export.sweep.SweepWindow
import com.flockyou.export.sweep.TripWindows
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class SweepWindowChoice(val label: String) {
    TODAY("Today"),
    LAST_TRIP("Last trip"),
    LAST_24H("Last 24 hours"),
    CUSTOM("Custom")
}

enum class SweepExportFormat(val label: String, val description: String, val mimeType: String, val extension: String) {
    HTML("HTML report", "Self-contained page, opens in any browser", "text/html", "html"),
    MARKDOWN("Markdown report", "Plain text with tables", "text/markdown", "md"),
    GPX("GPX", "Waypoint per detection and a track through them", "application/gpx+xml", "gpx"),
    GEOJSON("GeoJSON", "FeatureCollection for GIS tools", "application/geo+json", "geojson"),
    WIGLE_CSV("WiGLE CSV", "WiFi, Bluetooth and cell observations (WigleWifi-1.6)", "text/csv", "csv")
}

data class RouteSweepUiState(
    val loading: Boolean = true,
    val choice: SweepWindowChoice = SweepWindowChoice.TODAY,
    val report: RouteSweepReport? = null,
    val lastTripFound: Boolean = true,
    val ephemeralMode: Boolean = false,
    val storeLocation: Boolean = true,
    val locationPrecision: LocationPrecision = LocationPrecision.EXACT,
    val exporting: Boolean = false
)

@HiltViewModel
class RouteSweepViewModel @Inject constructor(
    private val exportManager: ExportManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(RouteSweepUiState())
    val uiState: StateFlow<RouteSweepUiState> = _uiState.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val _shareIntents = Channel<Intent>(Channel.BUFFERED)
    val shareIntents = _shareIntents.receiveAsFlow()

    private var customWindow: SweepWindow? = null
    private var detections: List<Detection> = emptyList()
    private var isOwnDevice: (Detection) -> Boolean = { false }

    init {
        viewModelScope.launch { exportManager.wipeStaleShareFiles() }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true) }
            try {
                val snapshot = exportManager.loadDetections()
                detections = snapshot.detections
                isOwnDevice = exportManager.ownDeviceMatcher()
                _uiState.update {
                    it.copy(
                        ephemeralMode = snapshot.ephemeralMode,
                        storeLocation = snapshot.storeLocation,
                        locationPrecision = ExportRedaction.allowedLocation(it.locationPrecision, snapshot.storeLocation)
                    )
                }
                rebuild()
            } catch (e: Exception) {
                Log.e(TAG, "Could not load detections", e)
                _uiState.update { it.copy(loading = false) }
                _messages.send("Could not load detections")
            }
        }
    }

    fun selectWindow(choice: SweepWindowChoice) {
        _uiState.update { it.copy(choice = choice) }
        viewModelScope.launch { rebuild() }
    }

    fun setCustomRange(startMs: Long, endMs: Long) {
        customWindow = TripWindows.custom(startMs, endMs)
        selectWindow(SweepWindowChoice.CUSTOM)
    }

    fun setLocationPrecision(precision: LocationPrecision) {
        _uiState.update { it.copy(locationPrecision = ExportRedaction.allowedLocation(precision, it.storeLocation)) }
    }

    private fun windowFor(choice: SweepWindowChoice, now: Long): Pair<SweepWindow, Boolean> = when (choice) {
        SweepWindowChoice.TODAY -> TripWindows.today(now) to true
        SweepWindowChoice.LAST_24H -> TripWindows.lastHours(now, 24) to true
        SweepWindowChoice.CUSTOM -> (customWindow ?: TripWindows.today(now)) to true
        // No run of located detections shows movement: fall back to today and say so.
        SweepWindowChoice.LAST_TRIP -> TripWindows.lastTrip(detections, now)?.let { it to true }
            ?: (TripWindows.today(now) to false)
    }

    private suspend fun rebuild() {
        val choice = _uiState.value.choice
        val now = System.currentTimeMillis()
        val (report, tripFound) = withContext(Dispatchers.Default) {
            val (window, found) = windowFor(choice, now)
            RouteSweepGenerator.generate(detections, window, now, isOwnDevice = isOwnDevice) to found
        }
        _uiState.update { it.copy(loading = false, report = report, lastTripFound = tripFound) }
    }

    fun suggestedFileName(format: SweepExportFormat): String {
        val stamp = ExportEscaping.isoUtc(System.currentTimeMillis()).replace(":", "").replace("-", "")
        val kind = if (format == SweepExportFormat.WIGLE_CSV) "wigle" else "route-sweep"
        return "flockyou-$kind-$stamp.${format.extension}"
    }

    /** Save to the document the user just created with the system file picker. */
    fun exportTo(uri: Uri, format: SweepExportFormat) = runExport(
        format,
        // The picker has already created the document: without this an empty file stays
        onNothingToExport = { exportManager.discard(uri) }
    ) { bytes ->
        exportManager.writeTo(uri, bytes)
        _messages.send("${format.label} saved")
    }

    /** Hand the file to the share sheet. */
    fun share(format: SweepExportFormat) = runExport(format) { bytes ->
        _shareIntents.send(exportManager.shareIntent(suggestedFileName(format), format.mimeType, bytes))
    }

    private fun runExport(
        format: SweepExportFormat,
        onNothingToExport: suspend () -> Unit = {},
        deliver: suspend (ByteArray) -> Unit
    ) {
        val state = _uiState.value
        val shown = state.report ?: return
        if (state.exporting) return
        _uiState.update { it.copy(exporting = true) }
        viewModelScope.launch {
            try {
                val redaction = ExportRedaction(
                    location = ExportRedaction.allowedLocation(state.locationPrecision, state.storeLocation)
                )
                val bytes = withContext(Dispatchers.Default) { render(format, shown.window, redaction, state.ephemeralMode) }
                if (bytes == null) {
                    onNothingToExport()
                    _messages.send("Nothing to export: no observation in this window has both an address and a location")
                } else {
                    deliver(bytes)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Export failed", e)
                _messages.send("Export failed: ${e.message ?: "unknown error"}")
            } finally {
                _uiState.update { it.copy(exporting = false) }
            }
        }
    }

    /**
     * The export is generated from redacted rows, not from the report on screen, so a reduced
     * location precision applies to every derived value (trace, separation distances) as well.
     */
    private suspend fun render(
        format: SweepExportFormat,
        window: SweepWindow,
        redaction: ExportRedaction,
        ephemeralMode: Boolean
    ): ByteArray? {
        val now = System.currentTimeMillis()
        val report = RouteSweepGenerator.generate(redaction.apply(detections), window, now, isOwnDevice = isOwnDevice)
        val text = when (format) {
            SweepExportFormat.HTML -> SweepReportRenderer.toHtml(report, exportManager.appName, exportManager.appVersion)
            SweepExportFormat.MARKDOWN -> SweepReportRenderer.toMarkdown(report, exportManager.appName, exportManager.appVersion)
            SweepExportFormat.GPX -> GpxWriter.write(report, "${exportManager.appName} ${exportManager.appVersion}")
            SweepExportFormat.GEOJSON -> GeoJsonWriter.write(report)
            SweepExportFormat.WIGLE_CSV -> {
                val cells = exportManager.cellObservations(window.startMs, window.endMs, redaction, ephemeralMode)
                // A row's RSSI and position belong to its last sighting, so only rows last seen
                // inside the window are observations of this window.
                val rows = report.entries.filter { it.hasPoint }.map { it.detection }
                val result = WigleCsvWriter.write(rows, cells, exportManager.wigleDeviceInfo())
                if (result.rowCount == 0) return null
                result.csv
            }
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    private companion object {
        const val TAG = "RouteSweepViewModel"
    }
}
