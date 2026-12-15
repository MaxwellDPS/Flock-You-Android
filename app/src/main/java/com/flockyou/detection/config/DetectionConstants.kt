package com.flockyou.detection.config

/**
 * Centralized detection threshold and timing constants for all 7 detection protocols.
 *
 * All tunable numeric constants are collected here for easy review and adjustment.
 * Constants that are NOT centralized here (kept per-handler):
 *   - TAG strings
 *   - UUID values (runtime-allocated, not compile-time constants)
 *   - Cached sets/collections (runtime-allocated)
 *   - Multi-line documentation strings used for LLM prompts
 */
object DetectionConstants {

    // ==================== SHARED CONSTANTS ====================

    /** Constants used by multiple detection protocols. */
    object Common {
        /** Minimum RSSI for detection consideration (-100 dBm = very weak, -30 dBm = very strong) */
        const val DEFAULT_RSSI_THRESHOLD = -90

        /** Strong signal threshold for proximity alerts */
        const val STRONG_SIGNAL_RSSI = -50

        /** Very close proximity threshold */
        const val IMMEDIATE_PROXIMITY_RSSI = -40

        /** Rate limit between detections of the same device (milliseconds) */
        const val DETECTION_RATE_LIMIT_MS = 30000L
    }

    // ==================== BLE PROTOCOL ====================

    /** BLE-specific detection constants from BleDetectionHandler. */
    object Ble {
        // --- Advertising rate thresholds ---

        /** Advertising rate threshold for Signal trigger detection (packets per second) */
        const val ADVERTISING_RATE_SPIKE_THRESHOLD = 20f

        /** Normal advertising rate for most BLE devices (packets per second) */
        const val NORMAL_ADVERTISING_RATE = 1f

        /** Time window for rate calculation (milliseconds) */
        const val RATE_CALCULATION_WINDOW_MS = 5000L

        // --- Manufacturer IDs ---

        /** Apple manufacturer ID (used in AirTags and as BLE wrapper) */
        const val MANUFACTURER_ID_APPLE = 0x004C

        /** Nordic Semiconductor manufacturer ID (used in Axon devices) */
        const val MANUFACTURER_ID_NORDIC = 0x0059

        /** Samsung manufacturer ID */
        const val MANUFACTURER_ID_SAMSUNG = 0x0075

        /**
         * Tile manufacturer ID. Bluetooth SIG company identifier 0x067C = "Tile, Inc."
         * (bitbucket.org/bluetooth-SIG/public: assigned_numbers/company_identifiers/
         * company_identifiers.yaml, checked 2026-12-09). The value used before, 0x00C7, is
         * assigned to Quuppa Oy (indoor positioning tags), not Tile. Tile's member service
         * UUIDs in the same registry are 0xFEED, 0xFEEC, 0xFD84 and 0xFD83.
         */
        const val MANUFACTURER_ID_TILE = 0x067C

        /** Google manufacturer ID (used in Fast Pair) */
        const val MANUFACTURER_ID_GOOGLE = 0x00E0

        /**
         * XUNTONG: the company identifier in the manufacturer data of the Penguin external
         * battery pack that powers Flock Safety cameras. Bluetooth SIG company identifier
         * 0x09C8 = "XUNTONG" (bitbucket.org/bluetooth-SIG/public: assigned_numbers/
         * company_identifiers/company_identifiers.yaml, checked 2026-12-12). Use as a Flock
         * signature: github.com/colonelpanichacks/flock-you, main.cpp `FY_BLE_MFG_XUNTONG` and
         * datasets/firmware_derived_signatures.md (commit 1e814bc, read 2026-12-12).
         */
        const val MANUFACTURER_ID_XUNTONG = 0x09C8

        // --- Flipper Zero BLE spam detection ---
        // Thresholds tuned to reduce false positives in busy BLE environments
        // (malls, airports, conferences, etc.)

        /** Time window for BLE spam detection (milliseconds) - extended to reduce transient triggers */
        const val BLE_SPAM_DETECTION_WINDOW_MS = 20_000L

        /** Threshold for Apple device advertisements in spam window to trigger spam detection */
        const val APPLE_SPAM_THRESHOLD = 30

        /** Threshold for Fast Pair advertisements in spam window to trigger spam detection */
        const val FAST_PAIR_SPAM_THRESHOLD = 25

        /** Threshold for unique device names in spam window (rapid name changing) */
        const val DEVICE_NAME_CHANGE_THRESHOLD = 12

        /** Minimum threat score to trigger spam detection */
        const val SPAM_THREAT_SCORE_THRESHOLD = 70
    }

    // ==================== WIFI PROTOCOL ====================

    /** WiFi-specific detection constants from WifiDetectionHandler. */
    object Wifi {
        // The platform-scan WiFi handler uses only Common constants (DEFAULT_RSSI_THRESHOLD,
        // STRONG_SIGNAL_RSSI, IMMEDIATE_PROXIMITY_RSSI, DETECTION_RATE_LIMIT_MS).

        // ---- Raw-frame detectors (scanner/monitor/, fed by monitor-mode capture) ----
        // Capture hops over about 38 channels with a 250 ms dwell and hands over one batch
        // every 10 s, so each channel is heard for roughly a quarter of a second per batch.
        // Every number below is chosen with that duty cycle in mind.

        /**
         * Karma / rogue responder (`KarmaResponderDetector`). An access point answers probe
         * requests for its own network name only, and each virtual network of a multi-SSID
         * access point has its own BSSID, so one BSSID answering for one name is the rule and
         * two is a rename. Three different names from one BSSID inside a minute has no
         * ordinary explanation; eight is a responder working through a list of names.
         */
        const val KARMA_WINDOW_MS = 60_000L
        const val KARMA_MIN_SSIDS = 3
        const val KARMA_HIGH_SSIDS = 8

        /**
         * Beacon inconsistency (`BeaconInconsistencyDetector`). Two conflicting values for
         * one BSSID only count when each was heard again after the other had first appeared
         * (their sightings overlap in time across batches). A rename, a security change or a
         * channel switch happens once and never overlaps. Sightings older than this are forgotten.
         */
        const val BEACON_CONFLICT_WINDOW_MS = 120_000L

        /**
         * RTS/CTS channel reservation flood (`ChannelReservationFloodDetector`). The Duration
         * field of an RTS or CTS tells every station that hears it to stay silent for that
         * long; it cannot exceed 32767 microseconds (802.11-2020 9.2.4.2). A real exchange
         * reserves the few milliseconds its data frame and acknowledgement need. Frames that
         * ask for 30 ms or more are counted, nothing else: busy networks legitimately send
         * hundreds of RTS/CTS frames a second, so the rate alone says nothing.
         *
         * Twenty such frames on one channel inside ten seconds is the floor: a device
         * protecting an occasional long transmission produces a handful. A batch does not say
         * how long capture sat on the channel, so the count cannot be turned into a share of
         * airtime: under hopping (a quarter of a second per channel) twenty frames means a
         * flood of about 80 a second, but a source parked on one channel reaches twenty at
         * 6 % of the airtime. The floor is therefore reported as what was measured ("long
         * channel reservations", MEDIUM); only one hundred frames or more, at least 3 seconds
         * of every 10 reserved even for a parked source, is called jamming (HIGH).
         */
        const val RESERVATION_LONG_DURATION_MICROS = 30_000
        const val RESERVATION_WINDOW_MS = 10_000L
        const val RESERVATION_MIN_FRAMES = 20
        const val RESERVATION_HIGH_FRAMES = 100

        /**
         * Probe-request matches (`ProbeRequestMatcher`). Probe requests are trivially forged,
         * so what they can create is bounded at the source: one row per kind of equipment
         * (not per network name), an existing row refreshed at most once per
         * [PROBE_MATCH_REPEAT_MS], and at most [PROBE_MATCH_NEW_ROWS_MAX] kinds reported for
         * the first time within [PROBE_MATCH_NEW_ROWS_WINDOW_MS].
         */
        const val PROBE_MATCH_REPEAT_MS = 60_000L
        const val PROBE_MATCH_NEW_ROWS_MAX = 4
        const val PROBE_MATCH_NEW_ROWS_WINDOW_MS = 600_000L
    }

    // ==================== CELLULAR PROTOCOL ====================

    /** Cellular-specific detection constants from CellularDetectionHandler. */
    object Cellular {
        // IMSI catcher score thresholds - aligned with severity levels
        // Score 90-100 = CRITICAL (immediate threat)
        // Score 70-89 = HIGH (confirmed surveillance indicators)
        // Score 50-69 = MEDIUM (likely surveillance equipment)
        // Score 30-49 = LOW (possible, continue monitoring)
        // Score 0-29 = INFO (notable but not threatening)

        /** IMSI catcher score threshold for CRITICAL severity */
        const val IMSI_CRITICAL_THRESHOLD = 90

        /** IMSI catcher score threshold for HIGH severity */
        const val IMSI_HIGH_THRESHOLD = 70

        /** IMSI catcher score threshold for MEDIUM severity */
        const val IMSI_MEDIUM_THRESHOLD = 50

        /** IMSI catcher score threshold for LOW severity */
        const val IMSI_LOW_THRESHOLD = 30

        // ---- Neighbour list collapse and timing advance (service/CellularNeighbourWatch.kt) ----
        // Two weak, public-API heuristics. Every value below errs towards staying quiet on
        // phones and places where the observation is normal; none replaces or loosens an
        // existing cellular threshold.

        /**
         * Oldest CellInfo that still counts as a fresh observation. Cell info is delivered
         * from a cache that is not guaranteed to be current (TelephonyManager.getAllCellInfo:
         * "latest cached results, which may not be current"); its age comes from
         * CellInfo.getTimestampMillis(). 30 s matches the location staleness limit.
         */
        const val RADIO_SAMPLE_MAX_AGE_MS = 30_000L

        /** A pause this long between fresh samples (screen off, doze) restarts a streak. */
        const val RADIO_SAMPLE_MAX_GAP_MS = 5 * 60_000L

        /**
         * Serving-cell floor for the neighbour rule (dBm). Losing neighbours together with
         * signal (edge of coverage, tunnel, lift, garage) is normal, so only a strong serving
         * cell counts. The same floor applies to learning: a phone may stop measuring
         * neighbours while the serving cell is strong (3GPP TS 36.304 measurement rules), so
         * the expectation has to be learned at comparable strength. -95 is the value of the
         * fork that proposed the rule.
         */
        const val NEIGHBOUR_STRONG_SIGNAL_DBM = -95

        /** A sample "has neighbours" from this count; one lone neighbour flickers too much. */
        const val NEIGHBOUR_USUAL_MIN_COUNT = 2

        /**
         * Rolling record of strong-signal samples used to learn whether THIS phone reports
         * neighbours at all. Many modems never do, or only with the screen on. 20 samples is
         * a few minutes of callbacks; 10 are needed before anything is expected.
         */
        const val NEIGHBOUR_LEARN_WINDOW = 20
        const val NEIGHBOUR_LEARN_MIN_SAMPLES = 10

        /**
         * Share of the record that must show neighbours (percent). 70 is a clear majority: a
         * list that flickers between full and empty sits near 50 and never qualifies.
         */
        const val NEIGHBOUR_LEARN_MAJORITY_PERCENT = 70

        /** Consecutive fresh empty-list samples, and the time they must span, for a collapse. */
        const val NEIGHBOUR_COLLAPSE_MIN_SAMPLES = 3
        const val NEIGHBOUR_COLLAPSE_MIN_DURATION_MS = 30_000L

        /**
         * After a change of serving cell the list is legitimately empty until the modem has
         * measured the new surroundings. Empty lists are not judged (or learned) for this long.
         */
        const val NEIGHBOUR_HANDOVER_SETTLE_MS = 60_000L

        /**
         * LTE timing advance at or below this is "practically next to the cell". One step is
         * 16 Ts of round trip, about 78 m of distance, so 1 means within roughly 150 m.
         * Range 0..1282 per CellSignalStrengthLte.getTimingAdvance().
         */
        const val TIMING_ADVANCE_NEAR_MAX = 1
        const val TIMING_ADVANCE_LTE_MAX = 1282

        /** Serving-cell floor for the timing advance rule (dBm); a cell that close is strong. */
        const val TIMING_ADVANCE_STRONG_SIGNAL_DBM = -90

        /**
         * Larger timing advance values that must have been seen in this session before a
         * near-zero one is believed: some modems report 0 for "not measured".
         */
        const val TIMING_ADVANCE_MIN_FAR_SAMPLES = 3

        /** Consecutive fresh near-zero samples on one cell, and the time they must span. */
        const val TIMING_ADVANCE_MIN_SAMPLES = 3
        const val TIMING_ADVANCE_MIN_DURATION_MS = 30_000L

        /**
         * Points added to the IMSI catcher score while a rule holds. Below the 20 of a
         * "suspiciously strong signal": each is a weak hint with ordinary explanations.
         */
        const val NEIGHBOUR_COLLAPSE_SCORE = 15
        const val TIMING_ADVANCE_NEAR_SCORE = 10

        /**
         * Highest score when these rules are the only reason for a report (top of MEDIUM).
         * Both together are still capped: standing next to a real cell gives timing advance
         * 0 and can empty the neighbour list at the same time.
         */
        const val RADIO_RULES_ALONE_MAX_SCORE = IMSI_HIGH_THRESHOLD - 1

        /** Fresh samples and session time before "this phone gives no data" is logged. */
        const val RADIO_NO_DATA_MIN_SAMPLES = 30
        const val RADIO_NO_DATA_MIN_SPAN_MS = 10 * 60_000L
    }

    // ==================== GNSS PROTOCOL ====================

    /** GNSS-specific detection constants from GnssDetectionHandler. */
    object Gnss {
        // --- Spoofing/jamming score thresholds ---

        /** Spoofing score threshold for HIGH severity */
        const val SPOOFING_HIGH_THRESHOLD = 85f

        /** Spoofing score threshold for MEDIUM severity */
        const val SPOOFING_MEDIUM_THRESHOLD = 75f

        /** Jamming score threshold for HIGH severity */
        const val JAMMING_HIGH_THRESHOLD = 85f

        /** Jamming score threshold for MEDIUM severity */
        const val JAMMING_MEDIUM_THRESHOLD = 75f

        // --- C/N0 thresholds ---
        // Calibrated based on real-world GNSS behavior.
        // Normal GNSS signals have variance of 0.5-5.0 due to different elevation angles,
        // atmospheric conditions, multipath, etc. Only extremely low variance is suspicious.

        /** C/N0 variance below which spoofing is indicated (dB-Hz) */
        const val CN0_VARIANCE_SUSPICIOUS = 0.15

        /** C/N0 variance warning level - flag only with other indicators (dB-Hz) */
        const val CN0_VARIANCE_WARNING = 0.5

        /** C/N0 deviation from baseline considered significant (standard deviations) */
        const val CN0_DEVIATION_SIGNIFICANT = 3.0

        // --- Geometry thresholds ---

        /** Geometry score below which geometry is considered poor */
        const val GEOMETRY_POOR_THRESHOLD = 0.4f

        /** Count of low-elevation high-signal satellites to flag geometry anomaly */
        const val LOW_ELEV_HIGH_SIGNAL_THRESHOLD = 2

        // --- Clock drift thresholds ---

        /** Number of clock drift jumps considered suspicious */
        const val DRIFT_JUMP_SUSPICIOUS = 3

        /** Cumulative clock drift considered suspicious (milliseconds) */
        const val DRIFT_CUMULATIVE_SUSPICIOUS_MS = 10

        // --- Satellite count thresholds ---

        /** Minimum satellites for a good fix */
        const val GOOD_FIX_SATELLITES = 10

        /** Satellite count indicating a strong fix */
        const val STRONG_FIX_SATELLITES = 30

        /** Maximum satellites to plausibly claim jamming */
        const val JAMMING_MAX_SATELLITES = 8
    }

    // ==================== RF PROTOCOL ====================

    /** RF-specific detection constants from RfDetectionHandler. */
    object Rf {
        /** Minimum hidden network count to consider suspicious */
        const val HIDDEN_NETWORK_SUSPICIOUS_COUNT = 10

        /** Minimum hidden network ratio to consider suspicious */
        const val HIDDEN_NETWORK_SUSPICIOUS_RATIO = 0.35f

        /** Minimum surveillance camera count for area detection */
        const val SURVEILLANCE_CAMERA_MIN_COUNT = 5

        /** Strong signal threshold for RF detection (dBm) */
        const val STRONG_SIGNAL_THRESHOLD = -50

        /** Signal variance threshold below which variance is suspiciously low */
        const val SIGNAL_VARIANCE_LOW_THRESHOLD = 50f
    }

    // ==================== ULTRASONIC PROTOCOL ====================

    /** Ultrasonic-specific detection constants from UltrasonicDetectionHandler. */
    object Ultrasonic {
        // --- Frequency matching ---

        /** Frequency tolerance for beacon signature matching (Hz) */
        const val FREQUENCY_TOLERANCE_HZ = 100

        // --- Known beacon source frequencies (Hz) ---

        const val FREQ_SILVERPUSH = 18000
        const val FREQ_SILVERPUSH_ALT = 18200
        const val FREQ_ALPHONSO = 18500
        const val FREQ_ZAPR = 17500
        const val FREQ_SIGNAL360 = 19000
        const val FREQ_REALEYES = 19200
        const val FREQ_LISNR = 19500
        const val FREQ_TVISION = 19800
        const val FREQ_SHOPKICK = 20000
        const val FREQ_SAMBA_TV = 20200
        const val FREQ_RETAIL_BAND_1 = 20500
        const val FREQ_RETAIL_BAND_2 = 21000
        const val FREQ_INSCAPE = 21500
        const val FREQ_DATA_PLUS_MATH = 22000

        // --- Risk assessment thresholds ---

        /** Persistence score above which risk is elevated */
        const val HIGH_PERSISTENCE_THRESHOLD = 0.7f

        /** Number of detected locations above which following is indicated */
        const val FOLLOWING_LOCATION_THRESHOLD = 2

        /** SNR above which signal is considered strong (dB) */
        const val HIGH_SNR_THRESHOLD_DB = 20.0

        /** Amplitude above which signal is considered strong (dB) */
        const val STRONG_AMPLITUDE_THRESHOLD_DB = -35.0
    }

    // ==================== DRONE REMOTE ID: FLIGHT TRACK AND PATTERNS ====================

    /**
     * Flight track kept per Remote ID drone and the flight-pattern analysis run on it
     * (detection/remoteid/RemoteIdTrack.kt, DroneFlightPatternAnalyzer.kt, DroneFlightAlerts.kt).
     *
     * All patterns are judged on the drone's position RELATIVE TO THE PHONE, sample by sample,
     * so they need the phone's own fix. Drones broadcast position at 1 Hz or faster; the phone
     * hears them continuously on system/OEM builds and in BLE duty cycles (about 25 s on, 5 s
     * off) on sideload. A sideload phone that hears a drone on WiFi beacons only gets a position
     * about every 30 s, which is below the sample density required here: such a drone is shown
     * on the map but its pattern is reported as "not enough data", never guessed.
     */
    object RemoteIdFlight {
        // --- Track store ---

        /** Points kept per drone in memory. 300 points at the 1 s minimum spacing = the 5 min analysis window. */
        const val TRACK_MAX_POINTS = 300

        /** Points older than this are dropped: twice the longest analysis window, and what the map shows as the trail. */
        const val TRACK_MAX_AGE_MS = 10 * 60_000L

        /** Minimum spacing of stored points. Drones send up to several positions a second; 1 Hz is the mandated rate. */
        const val TRACK_MIN_INTERVAL_MS = 1_000L

        /** Points of the track written with the detection (delta encoded, about 1.5 KB) for the map trail. */
        const val STORED_TRACK_MAX_POINTS = 120

        // --- Recorded flights (Drones map replay) ---

        /** No position for this long ends a recorded flight; the next position starts a new one. Same as the live map's removal time. */
        const val FLIGHT_GAP_MS = 5 * 60_000L

        /** Points kept per recorded flight (about 30 KB encoded). A longer flight is thinned, not cut. */
        const val FLIGHT_MAX_POINTS = 2_000

        /** A flight being received is rewritten to the database at most this often. */
        const val FLIGHT_PERSIST_INTERVAL_MS = 15_000L

        /** A flight needs this many positions to be stored: one position is not a path. */
        const val FLIGHT_MIN_POINTS = 2

        /** Recorded flights kept in the database; the oldest are deleted beyond this. */
        const val FLIGHT_MAX_STORED = 500

        // --- Intercept / approach ---

        /** Window the approach is fitted over. Long enough to average GPS jitter, short enough to react within one pass. */
        const val INTERCEPT_WINDOW_MS = 30_000L

        /** A straight-line fit needs more than two points to say anything about jitter. */
        const val INTERCEPT_MIN_SAMPLES = 4

        /** The samples must span this long, so one burst of advertisements is not read as a course. */
        const val INTERCEPT_MIN_SPAN_MS = 8_000L

        /** The newest position must be this fresh for "is approaching" to be a statement about now. */
        const val INTERCEPT_MAX_SAMPLE_AGE_MS = 10_000L

        /**
         * Minimum closing speed (m/s). GPS jitter of a hovering drone (a few metres over 10 s) and
         * a person walking towards a stationary drone (about 1.5 m/s) stay below it.
         */
        const val INTERCEPT_MIN_CLOSING_SPEED_MPS = 3.0

        /** The relative course must point at the phone within this angle. Wider would catch drones merely passing by. */
        const val INTERCEPT_COURSE_TOLERANCE_DEG = 20.0

        /**
         * Closest point of approach (m) on the current course. 60 m is about the range at which a
         * small drone's camera resolves a person and its noise is clearly heard; consumer GPS error
         * on both ends (drone and phone) is about 10 m combined.
         */
        const val INTERCEPT_MAX_CPA_M = 60.0

        /** Closest approach must be due within this time, else a distant drone that happens to point this way alerts. */
        const val INTERCEPT_MAX_TIME_TO_CPA_S = 45.0

        /** The range must actually have shrunk by this much in the window (well above position noise). */
        const val INTERCEPT_MIN_RANGE_DROP_M = 30.0

        /** Share of sample-to-sample steps in which the range shrank: "steadily", allowing for jitter. */
        const val INTERCEPT_MIN_DECREASING_FRACTION = 0.7

        // --- Circling / orbit ---

        /** Longest look-back for an orbit. A 500 m radius orbit at 10 m/s takes about 5 min a lap. */
        const val CIRCLE_WINDOW_MS = 5 * 60_000L

        /** Samples needed in the orbit. Twelve samples over a turn keep bearing steps unambiguous (30 degrees each). */
        const val CIRCLE_MIN_SAMPLES = 12

        /** Minimum duration, so a single fast turn overhead (a fly-past with a hook) is not an orbit. */
        const val CIRCLE_MIN_SPAN_MS = 45_000L

        /**
         * Net bearing change around the phone (degrees). "Roughly a full turn": a fly-past sweeps at
         * most 180, a survey grid or an orbit around some other point swings back and forth and nets
         * about zero; 300 leaves room for the samples missed in a BLE duty-cycle pause.
         */
        const val CIRCLE_MIN_SWEEP_DEG = 300.0

        /**
         * Radius band (m). Below 20 m the bearing from the phone is dominated by GPS error (a drone
         * hovering overhead would appear to spin around the phone); beyond 500 m a compliant drone
         * is at the edge of Remote ID radio range and of visual line of sight rules.
         */
        const val CIRCLE_MIN_RADIUS_M = 20.0
        const val CIRCLE_MAX_RADIUS_M = 500.0

        /** Largest / smallest radius within the orbit. Allows an off-centre or oval orbit, not an approach spiral or a pass. */
        const val CIRCLE_MAX_RADIUS_RATIO = 2.0

        /** A bearing step larger than this between two samples is ambiguous (which way round?): the orbit is cut there. */
        const val CIRCLE_MAX_BEARING_STEP_DEG = 90.0

        /** A reception gap longer than this cuts the orbit: the drone could have done anything in between. */
        const val CIRCLE_MAX_SAMPLE_GAP_MS = 20_000L

        /**
         * The drone itself must have moved at least this share of the orbit radius away from the
         * centre of its own positions. Without it a person walking around a hovering drone would
         * be told the drone circles them.
         */
        const val CIRCLE_MIN_DRONE_EXTENT_FRACTION = 0.5

        // --- Following (the phone moves, the drone keeps station) ---

        const val FOLLOW_WINDOW_MS = 5 * 60_000L

        /** Long enough that a drone crossing the user's path is not "following". */
        const val FOLLOW_MIN_SPAN_MS = 90_000L
        const val FOLLOW_MIN_SAMPLES = 10

        /** Net distance the phone must have moved: beyond GPS drift and beyond pacing around a garden. */
        const val FOLLOW_MIN_PHONE_TRAVEL_M = 200.0

        /** The drone must stay within this range of the phone at every sample. */
        const val FOLLOW_MAX_RANGE_M = 200.0

        /** The drone's own movement along the phone's direction of travel, as a share of the phone's travel. */
        const val FOLLOW_MIN_ALONG_FRACTION = 0.6

        const val FOLLOW_MAX_SAMPLE_GAP_MS = 30_000L

        // --- Alert episodes ---

        /** A pattern must be absent this long before its episode is over: a flickering pattern is one episode. */
        const val EPISODE_END_GRACE_MS = 30_000L

        /** Minimum time between two alerts for the same drone and pattern, whatever the episodes do. */
        const val ALERT_COOLDOWN_MS = 5 * 60_000L

        // --- Threat scores (all in the HIGH band, 70-89) ---
        //
        // A Remote ID drone is scored on proximity alone up to 75 (within 100 m). A flight pattern
        // is behaviour directed at the user, so every pattern scores above any merely nearby drone:
        // approaching (may still turn away) < circling (sustained attention on one spot) < following
        // (sustained attention on the person as they move). None is CRITICAL: Remote ID is an
        // unauthenticated broadcast from an aircraft that is complying with the rules, and CRITICAL
        // raises the full-screen emergency alert reserved for interception-class threats.
        const val SCORE_INTERCEPT = 80
        const val SCORE_CIRCLING = 85
        const val SCORE_FOLLOWING = 88

        // --- Live map ---

        /** A drone not heard for this long is drawn as stale (sideload WiFi results arrive about every 30 s). */
        const val MAP_STALE_AFTER_MS = 45_000L

        /** A drone not heard for this long is removed from the live map. */
        const val MAP_REMOVE_AFTER_MS = 5 * 60_000L
    }

    // ==================== SATELLITE PROTOCOL ====================

    /** Satellite-specific detection constants from SatelliteDetectionHandler. */
    object Satellite {
        // SatelliteDetectionHandler currently has no numeric threshold constants
        // beyond TAG. Timing/threshold values are configured via SatelliteThresholds
        // in DetectionSettings. This object is reserved for future satellite-specific
        // constants.
    }
}
