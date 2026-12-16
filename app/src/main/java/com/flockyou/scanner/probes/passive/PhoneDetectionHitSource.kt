package com.flockyou.scanner.probes.passive

import android.content.Context
import android.os.Build
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.EspSnifferSettingsRepository
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.scanner.monitor.WifiMonitorCapability
import com.flockyou.service.ScanningServiceConnection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the phone scanner behind a [PassiveProbeBackend.PHONE_DETECTIONS] probe is running. */
sealed interface PhoneSourceStatus {
    /** The scanner that produces these detections is on. */
    data object ScannerOn : PhoneSourceStatus

    /** The scanner is off; [reason] tells the user what to switch on. */
    data class ScannerOff(val reason: String) : PhoneSourceStatus

    /** These detections cannot be made on this phone / build; [reason] says why. */
    data class Unavailable(val reason: String) : PhoneSourceStatus
}

/**
 * Supplies the hits of the [PassiveProbeBackend.PHONE_DETECTIONS] probes (`blue_canary`,
 * `mdt_profiler`, `drone_id`): detections the phone's own scanner already stored. These probes
 * start nothing; the engine only subscribes to the two flows while the probe is open.
 */
interface PhoneDetectionHitSource {
    /** State of the scanner that produces [probeId]'s detections. */
    fun status(probeId: String): Flow<PhoneSourceStatus>

    /** The matching detections as hits, newest first; the engine keeps the first 200. */
    fun hits(probeId: String): Flow<List<PassiveProbeHit>>
}

/**
 * The bound [PhoneDetectionHitSource] (see `PassiveProbeModule`).
 *
 * Runs in the UI process and reads only what that process already shares with the
 * `:scanning` service: the detection database, the multi-process settings stores and the
 * service connection's mirrored scan state. It never touches the service's own objects.
 * Which rows belong to a probe, how they are shown and what the state is are decided in
 * [PhoneDetectionMapping]; the queries here only narrow what is read.
 */
@Singleton
class DetectionRepositoryHitSource @Inject constructor(
    @ApplicationContext context: Context,
    private val detectionRepository: DetectionRepository,
    private val detectionSettingsRepository: DetectionSettingsRepository,
    private val serviceConnection: ScanningServiceConnection
) : PhoneDetectionHitSource {

    private val espSnifferSettings = EspSnifferSettingsRepository(context.applicationContext)

    override fun status(probeId: String): Flow<PhoneSourceStatus> = combine(
        serviceConnection.isScanning,
        detectionSettingsRepository.settings,
        espSnifferSettings.settings
    ) { scanning, settings, sniffer ->
        PhoneDetectionMapping.status(
            probeId,
            PhoneDetectionMapping.ScannerInputs(
                scanning = scanning,
                bleEnabled = settings.enableBleDetection,
                wifiEnabled = settings.enableWifiDetection,
                enabledBlePatterns = settings.enabledBlePatterns,
                enabledWifiPatterns = settings.enabledWifiPatterns,
                // A compile-time flag and one file check
                monitorModeAvailable = WifiMonitorCapability.detect() == WifiMonitorCapability.Status.AVAILABLE,
                monitorModeSwitchedOn = settings.enableWifiMonitorMode,
                snifferBoardSupported = OemFeatureFlags.ESP32_SNIFFER_ENABLED,
                snifferBoardWifiSwitchedOn = sniffer.enabled && sniffer.wifi,
                sdkInt = Build.VERSION.SDK_INT
            )
        )
    }.distinctUntilChanged()

    override fun hits(probeId: String): Flow<List<PassiveProbeHit>> {
        val rows = when (probeId) {
            PhoneDetectionMapping.BLUE_CANARY -> detectionRepository.observeByProtocolAndDeviceTypes(
                DetectionProtocol.BLUETOOTH_LE, PhoneDetectionMapping.BODY_CAMERA_TYPES, QUERY_LIMIT
            )
            PhoneDetectionMapping.MDT_PROFILER -> detectionRepository.observeByDetectionMethods(
                PhoneDetectionMapping.PROBE_MATCH_METHODS, QUERY_LIMIT
            )
            PhoneDetectionMapping.DRONE_ID -> detectionRepository.observeByDetectionMethods(
                PhoneDetectionMapping.REMOTE_ID_METHODS, QUERY_LIMIT
            )
            else -> return flowOf(emptyList())
        }
        return rows
            .map { PhoneDetectionMapping.toHits(probeId, it, PassiveProbeEngine.MAX_HITS_PER_PROBE) }
            .distinctUntilChanged()
    }

    companion object {
        /**
         * Rows read per probe, newest first. More than the engine keeps, because the
         * predicate of [PhoneDetectionMapping] is a little narrower than the query.
         */
        const val QUERY_LIMIT = 250
    }
}
