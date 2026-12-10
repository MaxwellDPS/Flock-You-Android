package com.flockyou.monitoring

import com.flockyou.data.model.DetectionMethod
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Anomaly-to-Detection mapping helpers of SatelliteMonitor.

internal fun SatelliteMonitor.formatProviderName(provider: SatelliteProvider): String {
    return when (provider) {
        SatelliteProvider.STARLINK -> "SpaceX Starlink"
        SatelliteProvider.SKYLO -> "Skylo NTN"
        SatelliteProvider.GLOBALSTAR -> "Globalstar"
        SatelliteProvider.AST_SPACEMOBILE -> "AST SpaceMobile"
        SatelliteProvider.LYNK -> "Lynk"
        SatelliteProvider.IRIDIUM -> "Iridium"
        SatelliteProvider.INMARSAT -> "Inmarsat"
        SatelliteProvider.UNKNOWN -> "Unknown Provider"
    }
}

/**
 * Map anomaly type to detection method - handles all anomaly types
 */
internal fun SatelliteMonitor.mapAnomalyToDetectionMethod(type: SatelliteAnomalyType): DetectionMethod {
    return when (type) {
        // Informational
        SatelliteAnomalyType.SATELLITE_SWITCHOVER -> DetectionMethod.SAT_UNEXPECTED_CONNECTION

        // Original anomalies
        SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION -> DetectionMethod.SAT_UNEXPECTED_CONNECTION
        SatelliteAnomalyType.FORCED_SATELLITE_HANDOFF -> DetectionMethod.SAT_FORCED_HANDOFF
        SatelliteAnomalyType.SUSPICIOUS_NTN_PARAMETERS -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> DetectionMethod.SAT_UNEXPECTED_CONNECTION
        SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> DetectionMethod.SAT_FORCED_HANDOFF
        SatelliteAnomalyType.NTN_BAND_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.TIMING_ADVANCE_ANOMALY -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.EPHEMERIS_MISMATCH -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.DOWNGRADE_TO_SATELLITE -> DetectionMethod.SAT_DOWNGRADE
        SatelliteAnomalyType.RTT_ORBIT_MISMATCH -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.UNEXPECTED_MODEM_STATE -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.CAPABILITY_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Timing & Latency
        SatelliteAnomalyType.DOPPLER_SHIFT_MISMATCH -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.HANDOVER_TIMING_IMPOSSIBLE -> DetectionMethod.SAT_FORCED_HANDOFF
        SatelliteAnomalyType.PROPAGATION_DELAY_VARIANCE_WRONG -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.HARQ_RETRANSMISSION_TIMING_WRONG -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.TIMING_ADVANCE_TOO_SMALL -> DetectionMethod.SAT_TIMING_ANOMALY

        // Orbital & Ephemeris
        SatelliteAnomalyType.SATELLITE_BELOW_HORIZON -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.WRONG_ORBITAL_PLANE -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.PASS_DURATION_EXCEEDED -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.ELEVATION_ANGLE_IMPOSSIBLE -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.TLE_POSITION_MISMATCH -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.SATELLITE_ID_REUSE -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Signal & RF
        SatelliteAnomalyType.SIGNAL_TOO_STRONG -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.WRONG_POLARIZATION -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.BANDWIDTH_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.CARRIER_FREQUENCY_DRIFT_WRONG -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.MULTIPATH_IN_CLEAR_SKY -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.SUBCARRIER_SPACING_WRONG -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Protocol & Network
        SatelliteAnomalyType.MIB_SIB_INCONSISTENT -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.PLMN_NOT_NTN_REGISTERED -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.CELL_ID_FORMAT_WRONG -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.PAGING_CYCLE_TERRESTRIAL -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.DRX_TOO_SHORT -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.RACH_PROCEDURE_WRONG -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.MEASUREMENT_GAP_MISSING -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.GNSS_ASSISTANCE_REJECTED -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Security (all map to SAT_SUSPICIOUS_NTN with high severity)
        SatelliteAnomalyType.ENCRYPTION_DOWNGRADE -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.IDENTITY_REQUEST_FLOOD -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.REPLAY_ATTACK_DETECTED -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.CERTIFICATE_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.NULL_CIPHER_OFFERED -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.AUTH_REJECT_LOOP -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.SUPI_CONCEALMENT_DISABLED -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Coverage & Location
        SatelliteAnomalyType.NTN_IN_FULL_TERRESTRIAL_COVERAGE -> DetectionMethod.SAT_UNEXPECTED_CONNECTION
        SatelliteAnomalyType.COVERAGE_HOLE_IMPOSSIBLE -> DetectionMethod.SAT_UNEXPECTED_CONNECTION
        SatelliteAnomalyType.GEOFENCE_VIOLATION -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.INDOOR_SATELLITE_CONNECTION -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.ALTITUDE_INCOMPATIBLE -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.URBAN_CANYON_SATELLITE -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Multi-System Correlation
        SatelliteAnomalyType.GNSS_NTN_TIME_CONFLICT -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.GNSS_POSITION_COVERAGE_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.SIMULTANEOUS_GNSS_JAMMING -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.CELLULAR_NTN_GEOMETRY_IMPOSSIBLE -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.WIFI_SATELLITE_CONFLICT -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Behavioral
        SatelliteAnomalyType.NTN_TRACKING_PATTERN -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.FORCED_NTN_AFTER_CALL -> DetectionMethod.SAT_FORCED_HANDOFF
        SatelliteAnomalyType.SELECTIVE_NTN_ROUTING -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.NTN_CAMPING_PERSISTENT -> DetectionMethod.SAT_UNEXPECTED_CONNECTION
        SatelliteAnomalyType.HANDOVER_BACK_BLOCKED -> DetectionMethod.SAT_FORCED_HANDOFF
        SatelliteAnomalyType.PEER_DEVICE_DIVERGENCE -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.TIME_OF_DAY_VISIBILITY_ANOMALY -> DetectionMethod.SAT_TIMING_ANOMALY

        // Hardware/Modem
        SatelliteAnomalyType.MODEM_STATE_TRANSITION_IMPOSSIBLE -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.CAPABILITY_ANNOUNCEMENT_WRONG -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.BASEBAND_FIRMWARE_TAMPERED -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.ANTENNA_CONFIGURATION_WRONG -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.POWER_CLASS_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.SIMULTANEOUS_BAND_CONFLICT -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Provider-Specific
        SatelliteAnomalyType.STARLINK_ORBITAL_PARAMS_WRONG -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.SKYLO_MODEM_MISSING -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.IRIDIUM_CONSTELLATION_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.GLOBALSTAR_BAND_WRONG -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.AST_SPACEMOBILE_PREMATURE -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.PROVIDER_CAPABILITY_MISMATCH -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Message/Data
        SatelliteAnomalyType.SMS_ROUTING_SUSPICIOUS -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.DATAGRAM_SIZE_EXCEEDED -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.MESSAGE_LATENCY_WRONG -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.ACK_TIMING_TERRESTRIAL -> DetectionMethod.SAT_TIMING_ANOMALY
        SatelliteAnomalyType.STORE_FORWARD_MISSING -> DetectionMethod.SAT_SUSPICIOUS_NTN

        // Emergency
        SatelliteAnomalyType.SOS_REDIRECT_SUSPICIOUS -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.E911_LOCATION_INJECTION -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.EMERGENCY_CALL_BLOCKED -> DetectionMethod.SAT_SUSPICIOUS_NTN
        SatelliteAnomalyType.FAKE_EMERGENCY_ALERT -> DetectionMethod.SAT_SUSPICIOUS_NTN
    }
}
