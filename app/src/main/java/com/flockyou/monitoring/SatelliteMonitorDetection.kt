package com.flockyou.monitoring

import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.Companion.DetectionThresholds
import com.flockyou.monitoring.SatelliteMonitor.Companion.KNOWN_NTN_PLMNS
import com.flockyou.monitoring.SatelliteMonitor.Companion.ProviderLaunchDates
import com.flockyou.monitoring.SatelliteMonitor.Companion.ProviderOrbitalData
import com.flockyou.monitoring.SatelliteMonitor.Companion.SKYLO_CAPABLE_MODEMS
import com.flockyou.monitoring.SatelliteMonitor.ComprehensiveDetectionContext
import com.flockyou.monitoring.SatelliteMonitor.OrbitType
import com.flockyou.monitoring.SatelliteMonitor.Polarization
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import com.flockyou.monitoring.SatelliteMonitor.UrbanDensity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Comprehensive detection heuristics of SatelliteMonitor (timing, orbital, signal, protocol, security, coverage, correlation, behavioural, hardware, provider, message, emergency).

internal fun SatelliteMonitor.detectTimingAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val signal = ctx.signalCharacteristics ?: return anomalies
    val state = ctx.connectionState

    // TIMING_ADVANCE_TOO_SMALL: TA suggests ground-based not satellite
    signal.estimatedDistance?.let { distKm ->
        if (distKm < DetectionThresholds.TIMING_ADVANCE_MIN_SATELLITE_KM && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.TIMING_ADVANCE_TOO_SMALL,
                AnomalySeverity.CRITICAL,
                "Timing advance indicates ${distKm.toInt()}km - too close for satellite",
                mapOf("estimated_distance_km" to distKm, "min_expected_km" to DetectionThresholds.TIMING_ADVANCE_MIN_SATELLITE_KM)
            ))
        }
    }

    // DOPPLER_SHIFT_MISMATCH: LEO should have significant Doppler
    if (getExpectedOrbit(state.provider) == OrbitType.LEO) {
        signal.dopplerMeasured?.let { measured ->
            signal.dopplerExpected?.let { expected ->
                val tolerance = expected * DetectionThresholds.DOPPLER_TOLERANCE_PERCENT / 100
                if (kotlin.math.abs(measured - expected) > tolerance) {
                    anomalies.add(createAnomaly(
                        SatelliteAnomalyType.DOPPLER_SHIFT_MISMATCH,
                        AnomalySeverity.HIGH,
                        "Measured Doppler ${measured.toInt()}Hz doesn't match expected ${expected.toInt()}Hz for LEO",
                        mapOf("measured_hz" to measured, "expected_hz" to expected, "tolerance_percent" to DetectionThresholds.DOPPLER_TOLERANCE_PERCENT)
                    ))
                }
            }
        }
        // Also check if LEO but no Doppler detected
        if (signal.dopplerMeasured == null || signal.dopplerMeasured < DetectionThresholds.LEO_DOPPLER_SHIFT_MIN_HZ) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.DOPPLER_SHIFT_MISMATCH,
                AnomalySeverity.HIGH,
                "LEO satellite claimed but Doppler shift too low or missing",
                mapOf("measured_hz" to (signal.dopplerMeasured ?: 0), "min_expected_hz" to DetectionThresholds.LEO_DOPPLER_SHIFT_MIN_HZ)
            ))
        }
    }

    // HARQ_RETRANSMISSION_TIMING_WRONG: NTN uses extended HARQ
    ctx.protocolParameters?.harqRttMs?.let { harqRtt ->
        if (harqRtt < DetectionThresholds.MAX_TERRESTRIAL_HARQ_RTT_MS && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.HARQ_RETRANSMISSION_TIMING_WRONG,
                AnomalySeverity.MEDIUM,
                "HARQ RTT ${harqRtt}ms is terrestrial-like, not NTN-extended",
                mapOf("harq_rtt_ms" to harqRtt, "max_terrestrial_ms" to DetectionThresholds.MAX_TERRESTRIAL_HARQ_RTT_MS)
            ))
        }
    }

    return anomalies
}

internal fun SatelliteMonitor.detectOrbitalAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val state = ctx.connectionState
    val location = ctx.locationContext

    // SATELLITE_BELOW_HORIZON: Check satellite elevation
    ctx.calculatedSatellitePosition?.let { satPos ->
        if (!satPos.isVisible || satPos.elevation < 0) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.SATELLITE_BELOW_HORIZON,
                AnomalySeverity.CRITICAL,
                "Claimed satellite ${satPos.satelliteId} is below horizon (elevation: ${satPos.elevation.toInt()}°)",
                mapOf("satellite_id" to satPos.satelliteId, "elevation" to satPos.elevation, "azimuth" to satPos.azimuth)
            ))
        }
    }

    // PASS_DURATION_EXCEEDED: LEO pass can't last forever
    ctx.behavioralContext?.currentConnectionDuration?.let { duration ->
        val provider = state.provider
        val maxDurationFromProvider = ProviderOrbitalData.getForProvider(provider)?.maxPassDurationMin?.let { (it * 60 * 1000).toLong() }
        val maxDuration: Long = maxDurationFromProvider ?: DetectionThresholds.MAX_LEO_PASS_DURATION_MS

        if (duration > maxDuration && getExpectedOrbit(provider) == OrbitType.LEO) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.PASS_DURATION_EXCEEDED,
                AnomalySeverity.HIGH,
                "Connection duration ${duration / 60000}min exceeds max LEO pass time",
                mapOf("duration_ms" to duration, "max_pass_ms" to maxDuration, "provider" to provider.name)
            ))
        }
    }

    // TLE_POSITION_MISMATCH: Compare claimed vs calculated position
    if (ctx.claimedSatellitePosition != null && ctx.calculatedSatellitePosition != null) {
        val claimed = ctx.claimedSatellitePosition
        val calculated = ctx.calculatedSatellitePosition

        val positionDiff = calculateDistance(
            claimed.latitude, claimed.longitude,
            calculated.latitude, calculated.longitude
        )

        if (positionDiff > 500) { // More than 500km difference
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.TLE_POSITION_MISMATCH,
                AnomalySeverity.HIGH,
                "Claimed satellite position differs from TLE-calculated by ${positionDiff.toInt()}km",
                mapOf(
                    "claimed_lat" to claimed.latitude, "claimed_lon" to claimed.longitude,
                    "calculated_lat" to calculated.latitude, "calculated_lon" to calculated.longitude,
                    "difference_km" to positionDiff
                )
            ))
        }
    }

    // STARLINK_ORBITAL_PARAMS_WRONG: Provider-specific orbital validation
    ProviderOrbitalData.getForProvider(state.provider)?.let { params ->
        ctx.calculatedSatellitePosition?.let { pos ->
            if (pos.altitude !in params.altitudeKm.first..params.altitudeKm.second) {
                anomalies.add(createAnomaly(
                    SatelliteAnomalyType.STARLINK_ORBITAL_PARAMS_WRONG,
                    AnomalySeverity.HIGH,
                    "${state.provider.name} altitude ${pos.altitude.toInt()}km outside expected ${params.altitudeKm}",
                    mapOf("altitude_km" to pos.altitude, "expected_range" to params.altitudeKm)
                ))
            }
        }
    }

    return anomalies
}

internal fun SatelliteMonitor.detectSignalAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val signal = ctx.signalCharacteristics ?: return anomalies
    val state = ctx.connectionState

    // SIGNAL_TOO_STRONG: Satellite signals should be weak
    signal.rsrp?.let { rsrp ->
        if (rsrp > DetectionThresholds.NTN_SIGNAL_MAX_DBM && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.SIGNAL_TOO_STRONG,
                AnomalySeverity.HIGH,
                "Signal strength ${rsrp}dBm too strong for satellite (max expected: ${DetectionThresholds.NTN_SIGNAL_MAX_DBM}dBm)",
                mapOf("rsrp_dbm" to rsrp, "max_expected_dbm" to DetectionThresholds.NTN_SIGNAL_MAX_DBM)
            ))
        }
    }

    // WRONG_POLARIZATION: Satellites use circular polarization
    signal.polarization?.let { pol ->
        if (pol == Polarization.LINEAR_HORIZONTAL || pol == Polarization.LINEAR_VERTICAL) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.WRONG_POLARIZATION,
                AnomalySeverity.MEDIUM,
                "Linear polarization detected - satellites use circular polarization",
                mapOf("detected_polarization" to pol.name)
            ))
        }
    }

    // BANDWIDTH_MISMATCH: NTN channels are narrow
    signal.channelBandwidth?.let { bw ->
        if (bw > DetectionThresholds.MAX_NTN_BANDWIDTH_MHZ) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.BANDWIDTH_MISMATCH,
                AnomalySeverity.MEDIUM,
                "Channel bandwidth ${bw}MHz exceeds NTN limit of ${DetectionThresholds.MAX_NTN_BANDWIDTH_MHZ}MHz",
                mapOf("bandwidth_mhz" to bw, "max_ntn_mhz" to DetectionThresholds.MAX_NTN_BANDWIDTH_MHZ)
            ))
        }
    }

    // SUBCARRIER_SPACING_WRONG: NTN uses 15 or 30 kHz SCS
    signal.subcarrierSpacing?.let { scs ->
        if (scs !in DetectionThresholds.VALID_SCS_NTN) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.SUBCARRIER_SPACING_WRONG,
                AnomalySeverity.HIGH,
                "Subcarrier spacing ${scs}kHz invalid for NTN (must be 15 or 30)",
                mapOf("scs_khz" to scs, "valid_values" to DetectionThresholds.VALID_SCS_NTN)
            ))
        }
    }

    // MULTIPATH_IN_CLEAR_SKY: Satellite should be LOS
    ctx.locationContext?.let { loc ->
        if ((loc.skyViewFactor ?: 1.0) > 0.8 && (signal.multipathIndicator ?: 0.0) > 0.5) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.MULTIPATH_IN_CLEAR_SKY,
                AnomalySeverity.MEDIUM,
                "Significant multipath detected despite clear sky view",
                mapOf("sky_view" to (loc.skyViewFactor ?: 0), "multipath" to (signal.multipathIndicator ?: 0))
            ))
        }
    }

    return anomalies
}

internal fun SatelliteMonitor.detectProtocolAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val protocol = ctx.protocolParameters ?: return anomalies
    val state = ctx.connectionState

    // PLMN_NOT_NTN_REGISTERED: Check if PLMN is known NTN
    protocol.plmn?.let { plmn ->
        if (plmn.isNotEmpty() && plmn !in KNOWN_NTN_PLMNS && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.PLMN_NOT_NTN_REGISTERED,
                AnomalySeverity.MEDIUM,
                "PLMN $plmn not in known NTN operator list",
                mapOf("plmn" to plmn, "known_plmns" to KNOWN_NTN_PLMNS.take(5))
            ))
        }
    }

    // DRX_TOO_SHORT: NTN uses extended DRX
    protocol.drxCycle?.let { drx ->
        if (drx < DetectionThresholds.MIN_NTN_DRX_CYCLE_MS && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.DRX_TOO_SHORT,
                AnomalySeverity.LOW,
                "DRX cycle ${drx}ms too short for NTN (min: ${DetectionThresholds.MIN_NTN_DRX_CYCLE_MS}ms)",
                mapOf("drx_ms" to drx, "min_ntn_ms" to DetectionThresholds.MIN_NTN_DRX_CYCLE_MS)
            ))
        }
    }

    // PAGING_CYCLE_TERRESTRIAL: NTN uses extended paging
    protocol.pagingCycle?.let { paging ->
        if (paging < DetectionThresholds.MIN_NTN_PAGING_CYCLE_MS && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.PAGING_CYCLE_TERRESTRIAL,
                AnomalySeverity.LOW,
                "Paging cycle ${paging}ms is terrestrial-like",
                mapOf("paging_ms" to paging, "min_ntn_ms" to DetectionThresholds.MIN_NTN_PAGING_CYCLE_MS)
            ))
        }
    }

    // MEASUREMENT_GAP_MISSING: NTN needs measurement gaps
    if (protocol.measurementGapConfig == false && state.isConnected) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.MEASUREMENT_GAP_MISSING,
            AnomalySeverity.MEDIUM,
            "Measurement gaps not configured - required for NTN Doppler/delay tracking",
            mapOf("measurement_gaps" to false)
        ))
    }

    return anomalies
}

internal fun SatelliteMonitor.detectSecurityAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val protocol = ctx.protocolParameters ?: return anomalies
    val state = ctx.connectionState

    // NULL_CIPHER_OFFERED: Never acceptable
    if (protocol.encryptionAlgorithm == "NEA0" && state.isConnected) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.NULL_CIPHER_OFFERED,
            AnomalySeverity.CRITICAL,
            "Null cipher (NEA0) offered on satellite connection",
            mapOf("encryption" to "NEA0")
        ))
    }

    // ENCRYPTION_DOWNGRADE: Check for weak encryption
    val weakAlgorithms = setOf("NEA0", "NEA1")
    protocol.encryptionAlgorithm?.let { encryption ->
        if (encryption in weakAlgorithms && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.ENCRYPTION_DOWNGRADE,
                AnomalySeverity.HIGH,
                "Weak encryption $encryption on satellite connection",
                mapOf("encryption" to encryption)
            ))
        }
    }

    return anomalies
}

internal fun SatelliteMonitor.detectCoverageAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val location = ctx.locationContext ?: return anomalies
    val state = ctx.connectionState

    // INDOOR_SATELLITE_CONNECTION: Can't get satellite indoors
    if (location.isIndoors == true && state.isConnected) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.INDOOR_SATELLITE_CONNECTION,
            AnomalySeverity.HIGH,
            "Satellite connection established while indoors - no sky view possible",
            mapOf("is_indoors" to true)
        ))
    }

    // URBAN_CANYON_SATELLITE: Limited sky view in dense urban
    if (location.urbanDensity == UrbanDensity.DENSE_URBAN &&
        (location.skyViewFactor ?: 0.0) < DetectionThresholds.MIN_SKY_VIEW_FACTOR &&
        state.isConnected) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.URBAN_CANYON_SATELLITE,
            AnomalySeverity.MEDIUM,
            "Satellite connection in dense urban with limited sky view (${((location.skyViewFactor ?: 0.0) * 100).toInt()}%)",
            mapOf("urban_density" to location.urbanDensity.name, "sky_view" to (location.skyViewFactor ?: 0))
        ))
    }

    // NTN_IN_FULL_TERRESTRIAL_COVERAGE: Why satellite if good terrestrial?
    location.terrestrialSignalDbm?.let { terrestrial ->
        if (terrestrial > DetectionThresholds.EXCELLENT_TERRESTRIAL_DBM && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.NTN_IN_FULL_TERRESTRIAL_COVERAGE,
                AnomalySeverity.MEDIUM,
                "On satellite despite excellent terrestrial coverage (${terrestrial}dBm)",
                mapOf("terrestrial_dbm" to terrestrial, "threshold_dbm" to DetectionThresholds.EXCELLENT_TERRESTRIAL_DBM)
            ))
        }
    }

    return anomalies
}

internal fun SatelliteMonitor.detectCorrelationAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val location = ctx.locationContext ?: return anomalies
    val state = ctx.connectionState

    // GNSS_NTN_TIME_CONFLICT: GNSS and NTN time should match
    location.timeDiscrepancyMs?.let { diff ->
        if (kotlin.math.abs(diff) > DetectionThresholds.MAX_GNSS_NTN_TIME_DIFF_MS) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.GNSS_NTN_TIME_CONFLICT,
                AnomalySeverity.HIGH,
                "GNSS and NTN time differ by ${diff}ms (max: ${DetectionThresholds.MAX_GNSS_NTN_TIME_DIFF_MS}ms)",
                mapOf("time_diff_ms" to diff, "max_diff_ms" to DetectionThresholds.MAX_GNSS_NTN_TIME_DIFF_MS)
            ))
        }
    }

    // SIMULTANEOUS_GNSS_JAMMING: Correlated attack indicator
    if (location.gnssFixAvailable == false && state.isConnected) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.SIMULTANEOUS_GNSS_JAMMING,
            AnomalySeverity.CRITICAL,
            "GNSS unavailable during satellite connection - possible coordinated attack",
            mapOf("gnss_available" to false, "ntn_connected" to true)
        ))
    }

    return anomalies
}

internal fun SatelliteMonitor.detectBehavioralAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val behavior = ctx.behavioralContext ?: return anomalies
    val state = ctx.connectionState

    // PEER_DEVICE_DIVERGENCE: Your device on NTN, others on terrestrial
    behavior.peerDeviceStates?.let { peers ->
        val peersOnTerrestrial = peers.count { !it.isOnNtn }
        val peersOnNtn = peers.count { it.isOnNtn }

        if (state.isConnected && peersOnTerrestrial > 0 && peersOnNtn == 0) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.PEER_DEVICE_DIVERGENCE,
                AnomalySeverity.HIGH,
                "Your device on satellite while $peersOnTerrestrial nearby devices on terrestrial - possible targeting",
                mapOf("peers_terrestrial" to peersOnTerrestrial, "peers_ntn" to peersOnNtn)
            ))
        }
    }

    // HANDOVER_BACK_BLOCKED: Network preventing return to terrestrial
    if ((behavior.handoverBlockedCount ?: 0) > 2) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.HANDOVER_BACK_BLOCKED,
            AnomalySeverity.HIGH,
            "Handover to terrestrial blocked ${behavior.handoverBlockedCount} times",
            mapOf("blocked_count" to (behavior.handoverBlockedCount ?: 0))
        ))
    }

    // FORCED_NTN_AFTER_CALL: NTN immediately after call
    val recentCall = behavior.recentCalls.maxByOrNull { it.timestamp }
    if (recentCall != null && state.isConnected) {
        val timeSinceCall = ctx.timestamp - recentCall.timestamp
        if (timeSinceCall < DetectionThresholds.SUSPICIOUS_NTN_AFTER_CALL_WINDOW_MS) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.FORCED_NTN_AFTER_CALL,
                AnomalySeverity.HIGH,
                "Forced to satellite ${timeSinceCall / 1000}s after call - possible interception setup",
                mapOf("time_since_call_ms" to timeSinceCall)
            ))
        }
    }

    return anomalies
}

internal fun SatelliteMonitor.detectHardwareAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val hardware = ctx.hardwareContext ?: return anomalies
    val state = ctx.connectionState

    // MODEM_STATE_TRANSITION_IMPOSSIBLE: Invalid state transition
    val lastTransition = hardware.modemStateTransitions.lastOrNull()
    if (lastTransition != null && !lastTransition.wasValid) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.MODEM_STATE_TRANSITION_IMPOSSIBLE,
            AnomalySeverity.MEDIUM,
            "Invalid modem transition: ${lastTransition.fromState} -> ${lastTransition.toState}",
            mapOf("from" to lastTransition.fromState.name, "to" to lastTransition.toState.name)
        ))
    }

    // SKYLO_MODEM_MISSING: Skylo requires specific modem
    if (state.provider == SatelliteProvider.SKYLO) {
        val hasRequiredModem = hardware.basebandVersion?.let { version ->
            SKYLO_CAPABLE_MODEMS.any { version.contains(it, ignoreCase = true) }
        } ?: false

        if (!hasRequiredModem && state.isConnected) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.SKYLO_MODEM_MISSING,
                AnomalySeverity.HIGH,
                "Skylo NTN claimed but device lacks required modem (need: ${SKYLO_CAPABLE_MODEMS.joinToString()})",
                mapOf("baseband" to (hardware.basebandVersion ?: "unknown"), "required" to SKYLO_CAPABLE_MODEMS)
            ))
        }
    }

    return anomalies
}

internal fun SatelliteMonitor.detectProviderAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val state = ctx.connectionState

    // AST_SPACEMOBILE_PREMATURE: Not commercially launched yet
    if (state.provider == SatelliteProvider.AST_SPACEMOBILE &&
        System.currentTimeMillis() < ProviderLaunchDates.AST_SPACEMOBILE) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.AST_SPACEMOBILE_PREMATURE,
            AnomalySeverity.CRITICAL,
            "AST SpaceMobile connection claimed before commercial launch",
            mapOf("current_time" to System.currentTimeMillis(), "launch_date" to ProviderLaunchDates.AST_SPACEMOBILE)
        ))
    }

    // GLOBALSTAR_BAND_WRONG: Globalstar uses specific S-band
    if (state.provider == SatelliteProvider.GLOBALSTAR && state.frequency != null) {
        val freq = state.frequency
        if (freq !in 1610..1619) { // Globalstar S-band
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.GLOBALSTAR_BAND_WRONG,
                AnomalySeverity.HIGH,
                "Globalstar claimed but frequency ${freq}MHz not in S-band (1610-1619MHz)",
                mapOf("frequency_mhz" to freq, "expected_range" to "1610-1619")
            ))
        }
    }

    return anomalies
}

internal fun SatelliteMonitor.detectMessageAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val behavior = ctx.behavioralContext ?: return anomalies
    val state = ctx.connectionState

    // MESSAGE_LATENCY_WRONG: Check SMS latency against expected satellite latency
    val recentSms = behavior.recentSms.filter { it.wasOnNtn }
    val firstInvalidSms = recentSms.firstOrNull { sms ->
        sms.deliveryLatencyMs?.let { latency ->
            val expectedMin = ProviderOrbitalData.getForProvider(state.provider)?.expectedLatencyMs?.first ?: 20
            latency < expectedMin
        } ?: false
    }
    firstInvalidSms?.deliveryLatencyMs?.let { latency ->
        val expectedMin = ProviderOrbitalData.getForProvider(state.provider)?.expectedLatencyMs?.first ?: 20
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.MESSAGE_LATENCY_WRONG,
            AnomalySeverity.MEDIUM,
            "SMS delivery latency ${latency}ms too fast for satellite (min: ${expectedMin}ms)",
            mapOf("latency_ms" to latency, "min_expected_ms" to expectedMin)
        ))
    }

    return anomalies
}

internal fun SatelliteMonitor.detectEmergencyAnomalies(ctx: ComprehensiveDetectionContext): List<SatelliteAnomaly> {
    val anomalies = mutableListOf<SatelliteAnomaly>()
    val emergency = ctx.emergencyContext ?: return anomalies

    // E911_LOCATION_INJECTION: Location mismatch in emergency call
    emergency.locationDiscrepancyMeters?.let { discrepancy ->
        if (discrepancy > 1000) { // More than 1km off
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.E911_LOCATION_INJECTION,
                AnomalySeverity.CRITICAL,
                "Emergency call location differs from GPS by ${(discrepancy / 1000).toInt()}km - possible injection",
                mapOf("discrepancy_meters" to discrepancy)
            ))
        }
    }

    // EMERGENCY_CALL_BLOCKED: Critical safety issue
    if (emergency.isEmergencyBlocked == true) {
        anomalies.add(createAnomaly(
            SatelliteAnomalyType.EMERGENCY_CALL_BLOCKED,
            AnomalySeverity.CRITICAL,
            "Emergency call blocked while claiming satellite connection",
            mapOf("blocked" to true)
        ))
    }

    // FAKE_EMERGENCY_ALERT: Unverified WEA/CMAS
    for (alert in emergency.recentAlerts) {
        if (!alert.isVerified) {
            anomalies.add(createAnomaly(
                SatelliteAnomalyType.FAKE_EMERGENCY_ALERT,
                AnomalySeverity.HIGH,
                "Unverified emergency alert (${alert.type}) from satellite source",
                mapOf("alert_type" to alert.type, "source" to alert.source)
            ))
        }
    }

    return anomalies
}

private fun SatelliteMonitor.createAnomaly(
    type: SatelliteAnomalyType,
    severity: AnomalySeverity,
    description: String,
    details: Map<String, Any>
): SatelliteAnomaly {
    return SatelliteAnomaly(
        type = type,
        severity = severity,
        description = description,
        technicalDetails = details,
        recommendations = getRecommendationsForAnomaly(type)
    )
}

private fun SatelliteMonitor.getRecommendationsForAnomaly(type: SatelliteAnomalyType): List<String> {
    return when (type) {
        // Critical security anomalies
        SatelliteAnomalyType.NULL_CIPHER_OFFERED,
        SatelliteAnomalyType.ENCRYPTION_DOWNGRADE,
        SatelliteAnomalyType.IDENTITY_REQUEST_FLOOD -> listOf(
            "Immediately disable cellular/satellite connection",
            "Enable airplane mode",
            "Move to a different location",
            "Report to carrier"
        )

        // Timing/orbital anomalies suggesting spoofing
        SatelliteAnomalyType.TIMING_ADVANCE_TOO_SMALL,
        SatelliteAnomalyType.SATELLITE_BELOW_HORIZON,
        SatelliteAnomalyType.RTT_ORBIT_MISMATCH -> listOf(
            "This may indicate ground-based spoofing",
            "Verify with alternative connectivity",
            "Check device settings for forced satellite mode"
        )

        // Emergency anomalies
        SatelliteAnomalyType.EMERGENCY_CALL_BLOCKED,
        SatelliteAnomalyType.E911_LOCATION_INJECTION -> listOf(
            "CRITICAL: Find alternative means to contact emergency services",
            "Use WiFi calling if available",
            "Move to area with terrestrial coverage"
        )

        // Behavioral targeting
        SatelliteAnomalyType.PEER_DEVICE_DIVERGENCE,
        SatelliteAnomalyType.FORCED_NTN_AFTER_CALL -> listOf(
            "You may be specifically targeted",
            "Consider device security audit",
            "Use encrypted communications"
        )

        else -> listOf(
            "Monitor for additional anomalies",
            "Document occurrences with timestamps",
            "Consider disabling satellite if not needed"
        )
    }
}

/**
 * Calculate distance between two points in km (Haversine formula)
 */
private fun SatelliteMonitor.calculateDistance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371.0 // Earth radius in km
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
    val c = 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
    return r * c
}
