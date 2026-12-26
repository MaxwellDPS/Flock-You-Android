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

        // --- Manufacturer IDs ---

        /**
         * Apple manufacturer ID (used in AirTags and as BLE wrapper). Bluetooth SIG assigned
         * numbers, company identifiers: 0x004C = Apple, Inc. (as cited in ui/screens/NearbyRows.kt).
         */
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
         * UUIDs in the same registry are 0xFEED, 0xFEEC and 0xFD84 (0xFD83 is another company's).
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

    // GNSS: thresholds live next to the checks that use them, in detection/gnss/
    // (GnssCn0Flatness, GnssSignalLossClassifier, GnssSpoofingScorer, ...) and in
    // GnssSatelliteMonitor's companion.

    // ==================== RF PROTOCOL ====================
    // No constants here: the ones that were belonged to the removed RfDetectionHandler. The
    // live RF thresholds are in service/RfSignalAnalyzer.kt and ThresholdMapping.rf.

    // ==================== ULTRASONIC PROTOCOL ====================

    /**
     * Constants of the ultrasonic detector (service/UltrasonicDetector*.kt,
     * service/UltrasonicFrameAnalysis.kt, service/UltrasonicCapture.kt).
     *
     * There is no table of "brand" frequencies: no source cited in this repository gives an
     * emission frequency for any vendor, so a carrier is described by what is measured
     * (frequency, duration, duty cycle, tones) and never attributed to a company.
     */
    object Ultrasonic {
        // --- Spectrum ---

        /** Frame length in samples (85 ms at 48 kHz, 93 ms at 44.1 kHz). */
        const val FFT_SIZE = 4096

        /** Width of one analysis bucket (Hz). A carrier is keyed by its bucket centre. */
        const val BUCKET_HZ = 100

        /**
         * A bucket peak this far above its own bucket's median bin is a tone, not noise (dB).
         * The strongest bin of plain noise stands about 9 dB above that median; a tone that
         * clears the 20 dB detection threshold stands 20 dB or more above it.
         */
        const val TONAL_PROMINENCE_DB = 15.0

        // --- Confirmation ---

        /** Frames a signal must be present in within one scan to count as heard in it. */
        const val MIN_FRAMES_PER_SCAN = 3

        /**
         * Measured on-time inside one scan that confirms a carrier (ms). Short bursts of a
         * few seconds are confirmed on this, without waiting for further scans.
         */
        const val MIN_ACTIVE_MS_TO_CONFIRM = 1_000L

        /** Alternative for weak, intermittent carriers: heard in this many separate scans. */
        const val MIN_SCANS_TO_CONFIRM = 5

        // --- Signal shape (frame level) ---

        /** Share of a scan's frames a carrier must be on in to be called steady. */
        const val STEADY_MIN_DUTY = 0.9f

        /** A burst that ended inside the scan and lasted at most this long is a short burst (ms). */
        const val SHORT_BURST_MAX_MS = 10_000L

        /** On/off runs inside one scan from which a carrier is called pulsed. */
        const val PULSED_MIN_BURSTS = 3

        /** Spread of the measured tone frequency up to which it is called stable (Hz). */
        const val FREQUENCY_STABILITY_TOLERANCE_HZ = 10

        /** Spread of the per-frame level above which the level is called irregular (dB). */
        const val ERRATIC_LEVEL_STD_DB = 6.0

        /** dB above the noise floor from which a carrier is called strong / below which weak. */
        const val STRONG_SNR_DB = 30.0
        const val WEAK_SNR_DB = 25.0

        // --- Persistence and following ---

        /** A steady carrier present this long is reported as continuous (ms). */
        const val CONTINUOUS_MIN_MS = 5 * 60_000L

        /** Separate places a carrier must be heard at to be reported as following. */
        const val FOLLOWING_MIN_LOCATIONS = 3

        /** Fixes closer than this are the same place (m). */
        const val FOLLOWING_LOCATION_RADIUS_M = 100.0

        /** A carrier not heard for this long is dropped from the live list (ms). */
        const val BEACON_EXPIRY_MS = 120_000L

        /** Minimum time between two reports of the same kind for the same carrier (ms). */
        const val ANOMALY_COOLDOWN_MS = 60_000L

        /**
         * A stored carrier heard again after this long without being heard alerts again
         * (ms); within it the stored row only has its last-seen time and count updated.
         */
        const val RECURRENCE_ALERT_GAP_MS = 30 * 60_000L

        // --- Capture guards ---

        /** |sample| at or above this is at full scale (16-bit PCM). */
        const val CLIP_SAMPLE_LEVEL = 32_760

        /** Share of a frame's samples at full scale from which the frame is discarded. */
        const val CLIPPED_FRAME_FRACTION = 0.001f

        /** Share of a scan's frames that are digital silence from which capture is reported silent. */
        const val SILENT_SCAN_FRACTION = 0.9f

        /** Share of a scan's frames that clip from which the scan is flagged as clipping. */
        const val CLIPPING_SCAN_FRACTION = 0.5f

        /** Failed AudioRecord.read() calls in one scan after which the scan is abandoned. */
        const val MAX_READ_ERRORS = 3

        // --- Coded-signal fingerprint (service/UltrasonicFingerprint.kt) ---

        /** Frames a multi-tone signal must be on in within one scan before its coding is measured. */
        const val FINGERPRINT_MIN_FRAMES = 6

        /** Tones are rounded to this step for the fingerprint (Hz); half a bucket. */
        const val FINGERPRINT_TONE_STEP_HZ = 50

        /** Two measured tones this close are the same tone when two fingerprints are compared (Hz). */
        const val FINGERPRINT_TONE_TOLERANCE_HZ = 35

        /** Symbol durations are rounded to this step for the fingerprint (ms); about half a frame. */
        const val FINGERPRINT_SYMBOL_STEP_MS = 50L

        /** Symbol durations this close are the same when two fingerprints are compared (ms); about one frame. */
        const val FINGERPRINT_SYMBOL_TOLERANCE_MS = 90L

        /** Symbols a burst must hold before its sequence is looked at. */
        const val FINGERPRINT_MIN_SEQUENCE_SYMBOLS = 4

        /** Longest sequence kept (symbols); longer bursts are cut to this. */
        const val FINGERPRINT_MAX_SEQUENCE_SYMBOLS = 64

        /**
         * How long the places a fingerprinted signal was heard at are remembered, in memory
         * only, after it stopped being heard (ms). Plain carriers have no such memory: a
         * frequency bucket alone does not say that two sightings are the same emitter.
         */
        const val FINGERPRINT_MEMORY_MS = 24 * 60 * 60_000L

        /** Fingerprints remembered at most. */
        const val FINGERPRINT_MEMORY_MAX = 64

        // --- Per-device microphone response (service/UltrasonicMicResponse.kt) ---

        /** Share of a frame's reading that moves a bucket's learnt floor offset. */
        const val RESPONSE_LEARN_RATE = 0.02

        /**
         * Furthest a bucket's floor may be learnt away from the band's median floor (dB).
         * Bounded so that a persistent signal that is mistaken for floor can lose at most
         * this much of its margin: a carrier more than threshold + this above the band
         * floor is always seen.
         */
        const val RESPONSE_MAX_OFFSET_DB = 12.0

        /**
         * Buckets this close to a tone in the same frame are not learnt from (Hz). At 4096
         * points the Hann skirt of a strong tone stays above the noise for about 20 bins
         * (~250 Hz at 48 kHz) and would otherwise teach its neighbours a raised floor.
         */
        const val RESPONSE_TONE_GUARD_HZ = 300

        // --- Microphone-jammer signature (service/UltrasonicJammerLogic.kt) ---

        /** Lowest capture rate at which the band above 22 kHz exists at all (Hz). */
        const val JAMMER_MIN_SAMPLE_RATE = 48_000

        /** Top band: from here to just under the Nyquist limit (Hz). */
        const val JAMMER_TOP_LOW_HZ = 22_000
        const val JAMMER_TOP_NYQUIST_MARGIN_HZ = 200

        /** Reference band the top band is compared with (Hz). */
        const val JAMMER_REFERENCE_LOW_HZ = 18_000
        const val JAMMER_REFERENCE_HIGH_HZ = 21_000

        /** Audible band sampled for intermodulation noise (Hz). */
        const val JAMMER_AUDIBLE_LOW_HZ = 1_000
        const val JAMMER_AUDIBLE_HIGH_HZ = 8_000

        /** Spectrum bins evaluated per band and frame (evenly spaced). */
        const val JAMMER_BINS_PER_BAND = 48

        /**
         * Rise of the top band's median level over the reference band's, beyond this
         * device's own learnt tilt, from which a frame carries the signature (dB).
         */
        const val JAMMER_TOP_RISE_DB = 20.0

        /** The learnt tilt is never taken to be more than this (dB), so learning cannot hide a jammer. */
        const val JAMMER_MAX_LEARNT_TILT_DB = 10.0

        /** Share of a scan's analysed frames that must carry the signature. */
        const val JAMMER_MIN_FRAME_SHARE = 0.8f

        /** Analysed frames a scan needs before it is judged at all. */
        const val JAMMER_MIN_FRAMES = 20

        /** Scans with the signature, within one episode, before it is reported. */
        const val JAMMER_MIN_SCANS = 2

        /** Rise of the audible band's level over its level before the signature appeared that counts as corroboration (dB). */
        const val JAMMER_AUDIBLE_RISE_DB = 10.0

        /** Frame-to-frame spread of the audible level up to which it is steady noise, not speech or music (dB). */
        const val JAMMER_AUDIBLE_MAX_STD_DB = 4.0

        /** Share of a quiet scan's reading that moves the learnt tilt and audible baseline. */
        const val JAMMER_BASELINE_LEARN_RATE = 0.2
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

        /**
         * A drone with a broadcast ID that was lost while in the air and is received again
         * within this time continues its flight instead of starting a new one. 45 minutes is
         * about the longest a battery multirotor stays up; reception of a drone flying a
         * route drops out for much longer than [FLIGHT_GAP_MS] behind buildings and terrain.
         */
        const val FLIGHT_RESUME_MS = 45 * 60_000L

        /** At or below this height and [FLIGHT_LANDED_MAX_SPEED_MPS], a drone that sends no "on the ground" status counts as landed. */
        const val FLIGHT_LANDED_MAX_HEIGHT_M = 2.0
        const val FLIGHT_LANDED_MAX_SPEED_MPS = 0.5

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
    /**
     * Surveillance-aircraft rules of the ADS-B receiver (adsb/detect/, docs/ADSB_RECEIVER.md
     * phase 4). None of these values has been checked against real traffic yet: they are
     * first estimates from how surveillance aircraft are described to fly (orbits of roughly
     * 0.5 to 3 km radius around their target, helicopters tighter) and need real-world tuning.
     */
    object Adsb {
        // --- Scores (ThreatScoring.scoreToSeverity bands: HIGH 70-89, MEDIUM 50-69, INFO 0-29) ---

        /** On a list the publisher marked as surveillance aircraft: HIGH. */
        const val SCORE_WATCH_LIST_SURVEILLANCE = 78

        /** On any other imported list: MEDIUM. */
        const val SCORE_WATCH_LIST_OTHER = 58

        /** Circling over the user on its own: MEDIUM. Survey, training and news flights circle too. */
        const val SCORE_ORBIT = 62

        /**
         * On a list and circling: HIGH, never CRITICAL. Both signals come from an
         * unauthenticated broadcast (any transmitter can send a listed address and an orbit),
         * so two of them together are still not confirmation.
         */
        const val SCORE_WATCH_LIST_AND_ORBIT = 85

        /** Emergency squawk on its own: INFO. Information only, never an alert by itself. */
        const val SCORE_EMERGENCY_SQUAWK = 20

        /**
         * Registered to a law-enforcement agency (built-in FAA list, LeAircraftRegistry) on its
         * own: MEDIUM. Who owns an aircraft says nothing about what it is doing right now
         * (transport, training, search and rescue), and the address can be faked.
         */
        const val SCORE_LE_REGISTRY = 60

        /** Law-enforcement registration and circling over the phone: HIGH, never CRITICAL (same broadcast). */
        const val SCORE_LE_REGISTRY_AND_ORBIT = 80

        /** Law-enforcement registration and the speed-enforcement pattern: HIGH, never CRITICAL. */
        const val SCORE_LE_REGISTRY_AND_SPEED_ENFORCEMENT = 80

        /**
         * Speed-enforcement pattern on its own: MEDIUM. Pipeline and power-line patrols, survey
         * flights and banner towers also fly back and forth along a line.
         */
        const val SCORE_SPEED_ENFORCEMENT = 64

        /** On a watch list and flying the speed-enforcement pattern: HIGH, like list and orbit. */
        const val SCORE_WATCH_LIST_AND_SPEED_ENFORCEMENT = 85

        // --- Orbit analysis (AircraftOrbitAnalyzer) ---

        /** Track kept per aircraft for the orbit analysis. */
        const val ORBIT_WINDOW_MS = 20 * 60_000L

        /** One stored position per aircraft at most this often (the live trail uses the same 5 s). */
        const val ORBIT_SAMPLE_INTERVAL_MS = 5_000L

        /** A position older than this when the rules run is not sampled. */
        const val ORBIT_MAX_POSITION_AGE_MS = 10_000L

        /** A phone fix older than this is not used: the orbit is never judged without a current fix. */
        const val ORBIT_MAX_PHONE_FIX_AGE_MS = 2 * 60_000L

        /** A gap between two samples longer than this ends the run of samples analysed. */
        const val ORBIT_MAX_SAMPLE_GAP_MS = 60_000L

        /** At least this many samples (one minute at 5 s) and this long a span. */
        const val ORBIT_MIN_SAMPLES = 12
        const val ORBIT_MIN_SPAN_MS = 2 * 60_000L

        /**
         * Net turn of the aircraft's course, relative to the phone, needed to call it an orbit:
         * one and a half full circles ("repeated circles", not one turn onto a new heading).
         */
        const val ORBIT_MIN_TURN_DEG = 540.0

        /** Turn steps larger than this between two samples are ignored (position noise or a gap). */
        const val ORBIT_MAX_TURN_STEP_DEG = 120.0

        /** Steps shorter than this carry no usable course and are skipped. */
        const val ORBIT_MIN_STEP_M = 30.0

        /** Radius band of an orbit: a tight helicopter orbit up to a wide fixed-wing loiter. */
        const val ORBIT_MIN_RADIUS_M = 150.0
        const val ORBIT_MAX_RADIUS_M = 6_000.0

        /**
         * Default for how far the centre of the fitted circle may be from the phone. Orbits are
         * flown around their target, so a centre within 2 km puts the phone well inside a
         * typical surveillance orbit; a circle centred further away is someone else's.
         */
        const val ORBIT_MAX_CENTRE_DISTANCE_M = 2_000.0

        /** RMS distance of the samples from the fitted circle, as a share of its radius (racetracks pass). */
        const val ORBIT_MAX_FIT_ERROR_FRACTION = 0.35

        /** The aircraft itself must have moved around the circle (not the phone around the aircraft). */
        const val ORBIT_MIN_EXTENT_FRACTION = 0.5

        // --- Speed-enforcement pattern (AircraftSpeedEnforcementAnalyzer) ---
        // First estimates, not tuned on real traffic. Some US state patrols time vehicles from
        // the air between marks on the road, flying back and forth along the highway.

        /** Track looked at: at 100 kt a 3 km pass and its turn take about 1.5 minutes, so this holds ~10 passes. */
        const val SPEED_WINDOW_MS = 15 * 60_000L

        /** Steps shorter than this carry no usable course (position noise is tens of metres). */
        const val SPEED_MIN_STEP_M = 30.0

        /**
         * A pass is a straight leg: every step's course within this of the leg's first step. A
         * circle of 1.9 km radius or less never has a 30° stretch as long as [SPEED_MIN_LEG_M],
         * so an orbit gives no legs.
         */
        const val SPEED_LEG_COURSE_TOLERANCE_DEG = 15.0

        /** A pass covers most of the stretch: at least this long (a timed stretch is ¼ to 1 mile plus the run-up). */
        const val SPEED_MIN_LEG_M = 1_000.0

        /** Back and forth: consecutive passes whose courses differ by 180° give or take this. */
        const val SPEED_REVERSAL_TOLERANCE_DEG = 30.0

        /**
         * Longest turn between two passes. A light aircraft turning at 3 to 9°/s needs 20 to 60
         * s for 180°; twice that allows a wider teardrop turn. A longer gap is not the same pattern.
         */
        const val SPEED_MAX_TURN_MS = 120_000L

        /**
         * Two passes are over the same line when the second is within this of the first's line.
         * A turn radius is v²/(g·tan bank): 100 kt at 30° bank is about 470 m, so a racetrack
         * flown in steady turns is up to about 1 km wide. Parallel survey lines further apart
         * than this do not count.
         */
        const val SPEED_MAX_LEG_SPACING_M = 1_500.0

        /** Consecutive passes overlap along the line by at least this share of the shorter one. */
        const val SPEED_MIN_LEG_OVERLAP_FRACTION = 0.5

        /**
         * Passes needed: there, back, there, back (three reversals). One turn-around is any
         * aircraft that changed its mind; two can be a single out-and-back with a detour.
         */
        const val SPEED_MIN_PASSES = 4

        /** The stretch flown: "a few km". Shorter is a hover or a tight orbit, longer a transit. */
        const val SPEED_MIN_SEGMENT_M = 1_500.0
        const val SPEED_MAX_SEGMENT_M = 15_000.0

        /**
         * Low: median height at most this. Above the phone when the phone has an altitude
         * (Location altitude, metres above the WGS84 ellipsoid; within about 100 ft of sea level
         * height in the US), else barometric altitude above sea level, which misses aircraft over
         * high ground. Low enough to watch individual vehicles.
         */
        const val SPEED_MAX_HEIGHT_FT = 3_000

        /**
         * Holds its altitude: highest and lowest altitude over the passes at most this far apart.
         * Circuits with touch-and-goes along a runway go from the ground to circuit height
         * (about 1,000 ft) every lap.
         */
        const val SPEED_MAX_ALTITUDE_SPREAD_FT = 600

        /** Slow: median ground speed at most this (light single and twin aircraft; not jets). */
        const val SPEED_MAX_GROUND_SPEED_KT = 160.0

        /** The phone is near the stretch: its current fix within this of the line flown. */
        const val SPEED_MAX_PHONE_DISTANCE_M = 3_000.0

        /** The phone's direction of travel is taken over this long. */
        const val SPEED_PHONE_MOTION_WINDOW_MS = 2 * 60_000L

        /** The phone counts as moving when it covered at least this in that time (beyond GPS noise and walking). */
        const val SPEED_PHONE_MOVING_MIN_M = 200.0

        /** A moving phone must travel along the line flown: course within this of it (a road bends). */
        const val SPEED_MAX_ROAD_ANGLE_DEG = 30.0

        // --- Detections ---

        /** An aircraft that keeps its verdict is re-reported at most this often (last seen, location). */
        const val DETECTION_REFRESH_MS = 60_000L

        /** Aircraft state kept for the rules after the aircraft was last heard. */
        const val STATE_MAX_IDLE_MS = ORBIT_WINDOW_MS

        /** Watch-list entries matched across all active lists; verified lists first. */
        const val MAX_ACTIVE_WATCH_LIST_ENTRIES = 20_000
    }
}
