package com.flockyou.ui.screens

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.integrity.AppVerdict
import com.flockyou.integrity.IntegrityEvent
import com.flockyou.integrity.IntegrityFinding
import com.flockyou.integrity.IntegritySettings
import com.flockyou.integrity.IntegritySettingsRepository
import com.flockyou.integrity.MicCameraMonitor
import com.flockyou.integrity.StalkerwareAuditor
import com.flockyou.integrity.StalkerwareScorer
import com.flockyou.integrity.TwoGExposureChecker
import com.flockyou.integrity.TwoGExposureClassifier
import com.flockyou.integrity.TwoGStatus
import com.flockyou.integrity.UsbThreatClassifier
import com.flockyou.integrity.UsbThreatInspector
import com.flockyou.integrity.sortedBySeverity
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Result of one scan, before dismissals are applied. */
internal data class IntegrityScanResult(
    /** Scored findings from all four checks. */
    val findings: List<IntegrityFinding> = emptyList(),
    /** Preinstalled apps holding special access: listed, not scored. */
    val preinstalled: List<IntegrityFinding> = emptyList(),
    val fullPackageVisibility: Boolean = true,
    val scannedPackages: Int = 0,
    val twoGStatus: TwoGStatus? = null,
    val completedAtMs: Long? = null
)

data class DeviceIntegrityUiState(
    val scanning: Boolean = false,
    val lastScanMs: Long? = null,
    /** Findings to act on, most severe first. */
    val findings: List<IntegrityFinding> = emptyList(),
    val dismissed: List<IntegrityFinding> = emptyList(),
    val preinstalled: List<IntegrityFinding> = emptyList(),
    val events: List<IntegrityEvent> = emptyList(),
    val settings: IntegritySettings = IntegritySettings(),
    val fullPackageVisibility: Boolean = true,
    val scannedPackages: Int = 0,
    val twoGStatus: TwoGStatus? = null,
    /** This install can name the app using the microphone / camera (system / OEM). */
    val micCameraAttribution: Boolean = false
)

/** Split a scan into active and dismissed findings. Pure, for tests. */
internal fun partitionFindings(
    findings: List<IntegrityFinding>,
    dismissedIds: Set<String>
): Pair<List<IntegrityFinding>, List<IntegrityFinding>> {
    val (dismissed, active) = findings.partition { it.id in dismissedIds }
    return Pair(active.sortedBySeverity(), dismissed.sortedBySeverity())
}

@HiltViewModel
class DeviceIntegrityViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    private val repository = IntegritySettingsRepository(appContext)
    private val scan = MutableStateFlow(IntegrityScanResult())
    private val scanning = MutableStateFlow(false)
    private var scanJob: Job? = null

    val uiState: StateFlow<DeviceIntegrityUiState> =
        combine(scan, scanning, repository.settings, repository.events) { result, busy, settings, events ->
            val (active, dismissed) = partitionFindings(result.findings, settings.dismissedFindingIds)
            DeviceIntegrityUiState(
                scanning = busy,
                lastScanMs = result.completedAtMs,
                findings = active,
                dismissed = dismissed,
                preinstalled = result.preinstalled,
                events = events,
                settings = settings,
                fullPackageVisibility = result.fullPackageVisibility,
                scannedPackages = result.scannedPackages,
                twoGStatus = result.twoGStatus,
                micCameraAttribution = MicCameraMonitor.hasAttribution(appContext)
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceIntegrityUiState(scanning = true))

    /** Run all four checks. Called when the screen opens, on return from system settings and on demand. */
    fun scan() {
        if (scanJob?.isActive == true) return
        scanJob = viewModelScope.launch {
            scanning.value = true
            try {
                val result = withContext(Dispatchers.Default) { runScan() }
                scan.value = result
                // Forget dismissals of app findings that no longer exist (app removed or changed)
                repository.pruneDismissed(result.findings.mapTo(HashSet()) { it.id }, prefix = "app:")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Integrity scan failed", e)
            } finally {
                scanning.value = false
            }
        }
    }

    private fun runScan(): IntegrityScanResult {
        val audit = StalkerwareAuditor(appContext).audit()
        val appFindings = audit.assessments
            .filter { it.verdict == AppVerdict.FLAGGED }
            .mapNotNull { StalkerwareScorer.toFinding(it) }
        val preinstalled = audit.assessments
            .filter { it.verdict == AppVerdict.PREINSTALLED_NOT_SCORED }
            .mapNotNull { StalkerwareScorer.toFinding(it) }
            .sortedBy { it.title }

        val usbFindings = UsbThreatClassifier.classify(UsbThreatInspector.snapshot(appContext))
        val twoG = TwoGExposureClassifier.assess(TwoGExposureChecker.state(appContext))

        return IntegrityScanResult(
            // Two identical peripherals produce the same finding id; ids must be unique
            findings = (appFindings + usbFindings + twoG.findings).distinctBy { it.id },
            preinstalled = preinstalled,
            fullPackageVisibility = audit.fullPackageVisibility,
            scannedPackages = audit.scannedPackages,
            twoGStatus = twoG.status,
            completedAtMs = System.currentTimeMillis()
        )
    }

    fun dismiss(finding: IntegrityFinding) {
        viewModelScope.launch { repository.dismiss(finding.id) }
    }

    fun restore(finding: IntegrityFinding) {
        viewModelScope.launch { repository.restore(finding.id) }
    }

    fun setMicCameraMonitorEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setMicCameraMonitorEnabled(enabled) }
    }

    fun setUsbAlertsEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setUsbAlertsEnabled(enabled) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setNotificationsEnabled(enabled) }
    }

    fun clearEvents() {
        viewModelScope.launch { repository.clearEvents() }
    }

    private companion object {
        const val TAG = "DeviceIntegrityVM"
    }
}
