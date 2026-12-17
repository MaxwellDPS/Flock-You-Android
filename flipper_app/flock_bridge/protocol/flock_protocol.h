#pragma once

#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>

// ============================================================================
// Protocol Version
// ============================================================================

#define FLOCK_PROTOCOL_VERSION 1

// ============================================================================
// Message Size Limits
// ============================================================================

// Maximum payload size we accept (limited by Flipper's RAM constraints)
// Must be less than UINT16_MAX (65535) since payload_length is uint16_t
#define FLOCK_MAX_PAYLOAD_SIZE 500

// Maximum total message size (header + payload)
#define FLOCK_MAX_MESSAGE_SIZE (4 + FLOCK_MAX_PAYLOAD_SIZE)

// Header size in bytes
#define FLOCK_HEADER_SIZE 4

// ============================================================================
// Message Types
// ============================================================================

typedef enum {
    FlockMsgTypeHeartbeat = 0x00,
    FlockMsgTypeWifiScanRequest = 0x01,
    FlockMsgTypeWifiScanResult = 0x02,
    FlockMsgTypeSubGhzScanRequest = 0x03,
    FlockMsgTypeSubGhzScanResult = 0x04,
    FlockMsgTypeStatusRequest = 0x05,
    FlockMsgTypeStatusResponse = 0x06,
    FlockMsgTypeWipsAlert = 0x07,
    FlockMsgTypeBleScanRequest = 0x08,
    FlockMsgTypeBleScanResult = 0x09,
    FlockMsgTypeIrScanRequest = 0x0A,
    FlockMsgTypeIrScanResult = 0x0B,
    FlockMsgTypeNfcScanRequest = 0x0C,
    FlockMsgTypeNfcScanResult = 0x0D,

    // Active Probe TX Commands - Public Safety & Fleet
    FlockMsgTypeLfProbeTx = 0x0E,        // Tire Kicker - 125kHz TPMS wake
    FlockMsgTypeIrStrobeTx = 0x0F,       // Opticom Verifier - Traffic preemption
    FlockMsgTypeWifiProbeTx = 0x10,      // Honey-Potter - Fleet SSID probing
    FlockMsgTypeBleActiveScan = 0x11,    // BlueForce Handshake - Force SCAN_RSP

    // Active Probe TX Commands - Infrastructure
    FlockMsgTypeZigbeeBeaconTx = 0x12,   // Zigbee Knocker - Mesh mapping
    FlockMsgTypeGpioPulseTx = 0x13,      // Ghost Car - Inductive loop spoof

    // Active Probe TX Commands - Physical Access
    FlockMsgTypeSubGhzReplayTx = 0x14,   // Sleep Denial - Alarm fatigue
    FlockMsgTypeWiegandReplayTx = 0x15,  // Replay Injector - Card bypass
    FlockMsgTypeMagSpoofTx = 0x16,       // MagSpoof - Magstripe emulation
    FlockMsgTypeIButtonEmulate = 0x17,   // Master Key - 1-Wire emulation

    // Active Probe TX Commands - Digital
    FlockMsgTypeNrf24InjectTx = 0x18,    // MouseJacker - Keystroke injection

    // Passive Scan Configuration
    FlockMsgTypeSubGhzConfig = 0x20,     // Configure Sub-GHz listener params
    FlockMsgTypeIrConfig = 0x21,         // Configure IR listener
    FlockMsgTypeNrf24Config = 0x22,      // Configure NRF24 scanner
    // (0x23-0x25 are the probe envelope below, not passive configs)
    FlockMsgTypeGpioLoopMeasure = 0x26,  // Inductive-loop frequency measurement on/off
    FlockMsgTypeNfcVConfig = 0x27,       // ISO 15693 (NFC-V) UID reporting on/off

    // Correlated active-probe envelope requests (outer protocol version is still 1)
    FlockMsgTypeProbeRequest = 0x23,
    FlockMsgTypeProbeChunk = 0x24,
    FlockMsgTypeProbeCancel = 0x25,

    // Scanner Status/Metadata Messages
    FlockMsgTypeSubGhzScanStatus = 0x40, // Sub-GHz scanner status/metadata
    FlockMsgTypeSubGhzDecoded = 0x41,    // Decoded Sub-GHz frame: decoder name + decoder text

    // Active probe result (Flipper -> phone)
    FlockMsgTypeProbeDone = 0x42,        // A probe command completed: payload = [probe message type u8]
    FlockMsgTypeProbeResult = 0x43,      // Correlated active-probe lifecycle/result
    FlockMsgTypeProbeObservation = 0x44, // Correlated optional observation

    // Passive listener results (Flipper -> phone)
    FlockMsgTypeLoopMeasurement = 0x45,  // Inductive-loop measurement (FlockLoopMeasurement)
    FlockMsgTypePassiveStatus = 0x46,    // Reply to every passive config (FlockPassiveStatus)
    FlockMsgTypeSubGhzActivity = 0x47,   // Sub-GHz activity window (FlockSubGhzActivity)
    FlockMsgTypeNrf24Device = 0x48,      // Sniffed nRF24 device (FlockNrf24Device)
    // There is no IR strobe message: Opticom hits are sent as FlockMsgTypeIrScanResult,
    // protocol_name "OPTICOM", command = strobe rate in Hz x 10.

    FlockMsgTypeError = 0xFF,
} FlockMessageType;

// ============================================================================
// Error Codes
// ============================================================================

#define FLOCK_ERR_NONE             0x00
#define FLOCK_ERR_INVALID_MSG      0x01
#define FLOCK_ERR_NOT_IMPLEMENTED  0x02
#define FLOCK_ERR_HARDWARE_FAIL    0x03
#define FLOCK_ERR_BUSY             0x04
#define FLOCK_ERR_TIMEOUT          0x05
#define FLOCK_ERR_INVALID_PARAM    0x06

#define FLOCK_PROBE_SCHEMA_VERSION_MIN 1
#define FLOCK_PROBE_SCHEMA_VERSION 2
#define FLOCK_PROBE_MAX_PARAM_SIZE 2048
#define FLOCK_PROBE_MAX_CHUNKS 16
#define FLOCK_PROBE_RESULT_DETAIL_MAX 64
#define FLOCK_PROBE_OBSERVATION_DATA_MAX 256
#define FLOCK_PROBE_MAX_OBSERVATIONS 32
#define FLOCK_PROBE_MAX_OBSERVATION_BYTES 4096

/** Bit n is inner_type - 0x0e. iButton (bit 9) is still NOT_IMPLEMENTED. */
#define FLOCK_PROBE_IMPLEMENTED_MASK UINT64_C(0x5ff)

typedef enum {
    FlockProbeResultAccepted = 0,
    FlockProbeResultCompleted = 1,
    FlockProbeResultRefused = 2,
    FlockProbeResultCancelled = 3,
    FlockProbeResultTimeout = 4,
    FlockProbeResultInterrupted = 5,
} FlockProbeResult;

typedef enum {
    FlockProbeObservationRunLogText = 0,
    FlockProbeObservationWifiManagement = 1,
    FlockProbeObservationBleScanResponse = 2,
    FlockProbeObservationSubGhzDecoderText = 3,
    FlockProbeObservationRfOutputEvent = 4,
    FlockProbeObservationTpmsListenWindow = 5,
} FlockProbeObservationType;

#define FLOCK_PROBE_OBSERVATION_FLAG_OPERATION_TAGGED (1U << 0)
#define FLOCK_PROBE_OBSERVATION_FLAG_TIME_WINDOW (1U << 1)

typedef enum {
    FlockProbeRfOutputStart = 1,
    FlockProbeRfOutputStop = 2,
} FlockProbeRfOutputEvent;

typedef enum {
    FlockProbeRfStopNormal = 0,
    FlockProbeRfStopCancelled = 1,
    FlockProbeRfStopDisarmed = 2,
    FlockProbeRfStopDeadline = 3,
    FlockProbeRfStopHardwareError = 4,
} FlockProbeRfStopReason;

typedef enum {
    FlockProbeTpmsPhasePre = 1,
    FlockProbeTpmsPhasePost = 2,
} FlockProbeTpmsPhase;

typedef enum {
    FlockProbeTpmsWindowComplete = 1,
    FlockProbeTpmsWindowCancelled = 2,
    FlockProbeTpmsWindowRadioError = 3,
    FlockProbeTpmsWindowNoDecoder = 4,
    FlockProbeTpmsWindowCoverageUnknown = 5,
} FlockProbeTpmsWindowStatus;

// ============================================================================
// WiFi Security Types
// ============================================================================

typedef enum {
    WifiSecurityOpen = 0,
    WifiSecurityWEP = 1,
    WifiSecurityWPA = 2,
    WifiSecurityWPA2 = 3,
    WifiSecurityWPA3 = 4,
    WifiSecurityWPA2Enterprise = 5,
    WifiSecurityWPA3Enterprise = 6,
    WifiSecurityUnknown = 255,
} WifiSecurityType;

// ============================================================================
// Sub-GHz Modulation Types
// ============================================================================

typedef enum {
    ModulationAM = 0,
    ModulationFM = 1,
    ModulationASK = 2,
    ModulationFSK = 3,
    ModulationPSK = 4,
    ModulationOOK = 5,
    ModulationGFSK = 6,
    ModulationUnknown = 255,
} SubGhzModulation;

// ============================================================================
// WIPS Alert Types
// ============================================================================

typedef enum {
    WipsAlertEvilTwin = 0,
    WipsAlertDeauthAttack = 1,
    WipsAlertKarmaAttack = 2,
    WipsAlertHiddenNetworkStrong = 3,
    WipsAlertSuspiciousOpenNetwork = 4,
    WipsAlertWeakEncryption = 5,
    WipsAlertChannelInterference = 6,
    WipsAlertMacSpoofing = 7,
    WipsAlertRogueAp = 8,
    WipsAlertSignalAnomaly = 9,
    WipsAlertBeaconFlood = 10,
} WipsAlertType;

typedef enum {
    WipsSeverityCritical = 0,
    WipsSeverityHigh = 1,
    WipsSeverityMedium = 2,
    WipsSeverityLow = 3,
    WipsSeverityInfo = 4,
} WipsSeverity;

// ============================================================================
// Data Structures
// ============================================================================

// Message header (4 bytes)
typedef struct __attribute__((packed)) {
    uint8_t version;
    uint8_t type;
    uint16_t payload_length;
} FlockMessageHeader;

// WiFi network structure (43 bytes per entry)
typedef struct __attribute__((packed)) {
    char ssid[33];           // 32 chars + null
    uint8_t bssid[6];        // MAC address
    int8_t rssi;             // Signal strength dBm
    uint8_t channel;         // WiFi channel (1-14)
    uint8_t security;        // WifiSecurityType
    uint8_t hidden;          // 0 = visible, 1 = hidden
} FlockWifiNetwork;

// Sub-GHz detection structure (29 bytes per entry)
typedef struct __attribute__((packed)) {
    uint32_t frequency;      // Frequency in Hz
    int8_t rssi;             // Signal strength dBm
    uint8_t modulation;      // SubGhzModulation
    uint16_t duration_ms;    // Signal duration
    uint32_t bandwidth;      // Bandwidth in Hz
    uint8_t protocol_id;     // Known protocol ID (0 = unknown)
    char protocol_name[16];  // Protocol name if known
} FlockSubGhzDetection;

// WIPS alert structure
typedef struct __attribute__((packed)) {
    uint32_t timestamp;      // Unix timestamp
    uint8_t alert_type;      // WipsAlertType
    uint8_t severity;        // WipsSeverity
    char ssid[33];           // Affected SSID
    uint8_t bssid_count;     // Number of BSSIDs involved
    uint8_t bssids[4][6];    // Up to 4 BSSIDs (6 bytes each)
    char description[64];    // Human-readable description
} FlockWipsAlert;

// WiFi scan result message
#define MAX_WIFI_NETWORKS 32
typedef struct {
    uint32_t timestamp;
    uint8_t network_count;
    FlockWifiNetwork networks[MAX_WIFI_NETWORKS];
} FlockWifiScanResult;

// Sub-GHz scan result message
#define MAX_SUBGHZ_DETECTIONS 16
typedef struct {
    uint32_t timestamp;
    uint32_t frequency_start;
    uint32_t frequency_end;
    uint8_t detection_count;
    FlockSubGhzDetection detections[MAX_SUBGHZ_DETECTIONS];
} FlockSubGhzScanResult;

// Decoded Sub-GHz frame message (FlockMsgTypeSubGhzDecoded).
// Sent in addition to the FlockSubGhzScanResult for a decoded frame. It carries
// what the firmware's protocol decoder printed for the frame (the output of
// subghz_protocol_decoder_base_get_string(): key / ID / sensor values, in the
// decoder's own text format), so the phone can read identifiers such as a tyre
// pressure sensor ID. The text is passed through untouched; the phone parses it.
// Wire layout: this 27-byte header followed by text_length bytes of text
// (no terminator).
#define FLOCK_SUBGHZ_DECODED_TEXT_MAX 160
typedef struct __attribute__((packed)) {
    uint32_t timestamp;      // Uptime in seconds
    uint32_t frequency;      // Frequency in Hz
    int8_t rssi;             // Signal strength dBm
    uint8_t protocol_id;     // SubGhzProtocolId (0 = not in the name table)
    uint8_t text_length;     // Bytes of decoder text following this header
    char protocol_name[16];  // Decoder name, same as FlockSubGhzDetection
} FlockSubGhzDecodedHeader;

// Sub-GHz scan status/metadata message (28 bytes packed)
// Sent periodically to provide real-time scanner state to the app
typedef struct __attribute__((packed)) {
    uint32_t timestamp;           // Uptime in seconds
    uint32_t current_frequency;   // Current frequency in Hz
    uint8_t current_preset;       // Current modulation preset (SubGhzPresetType)
    uint8_t frequency_index;      // Index in frequency hop list (0-255)
    uint8_t total_frequencies;    // Total frequencies in hop list
    uint8_t scan_active;          // 1 = scanning, 0 = stopped
    uint8_t decode_in_progress;   // 1 = actively decoding signal
    uint8_t jamming_detected;     // 1 = jamming detected at current freq
    int8_t current_rssi;          // Current RSSI reading (dBm)
    uint8_t reserved;             // Padding for alignment
    uint32_t hop_count;           // Total frequency hops since start
    uint32_t detection_count;     // Total detections since start
    uint32_t dwell_time_ms;       // Current dwell time per frequency
} FlockSubGhzScanStatus;

// Noise floor of one finished visit to a hop frequency. Not a wire struct: it
// is sent as the floor tail of the scan status (see
// flock_protocol_serialize_subghz_status_with_floor).
typedef struct {
    uint32_t frequency;  // Hz, the frequency that was just left
    int8_t floor_dbm;    // Lowest RSSI sampled during the visit
    uint8_t samples;     // RSSI samples behind it (saturates at 255)
    uint8_t decodes;     // Frames decoded during the visit (saturates at 255)
    uint8_t preset;      // SubGhzPresetType the receiver ran with
} FlockSubGhzFloor;

// Stable identity of a decoded transmitter (scanners/subghz/subghz_identity.h).
// Not a wire struct: sent as the identity tail of the scan result.
typedef struct {
    uint8_t flags;   // SUBGHZ_IDENTITY_FLAG_*; 0 = no identity
    uint64_t hash;   // FNV-1a 64 of decoder name + stable frame part
} FlockSubGhzIdentity;

// BLE device detection structure
typedef struct __attribute__((packed)) {
    uint8_t mac_address[6];    // MAC address
    char name[32];             // Device name (31 chars + null)
    int8_t rssi;               // Signal strength dBm
    uint8_t address_type;      // 0=public, 1=random
    uint8_t is_connectable;    // 0=no, 1=yes
    uint8_t service_uuid_count;
    uint8_t service_uuids[4][16]; // Up to 4 128-bit UUIDs
    uint8_t manufacturer_id[2];   // Manufacturer ID
    uint8_t manufacturer_data_len;
    uint8_t manufacturer_data[32];
} FlockBleDevice;

// BLE scan result
#define MAX_BLE_DEVICES 32
typedef struct {
    uint32_t timestamp;
    uint8_t device_count;
    FlockBleDevice devices[MAX_BLE_DEVICES];
} FlockBleScanResult;

// IR detection structure
typedef struct __attribute__((packed)) {
    uint32_t timestamp;
    uint8_t protocol_id;       // NEC, Samsung, Sony, RC5, RC6, etc.
    char protocol_name[16];    // Protocol name
    uint32_t address;          // Device address
    uint32_t command;          // Command code
    uint8_t repeat;            // Is repeat signal
    int8_t signal_strength;    // Relative signal strength
} FlockIrDetection;

// IR scan result
#define MAX_IR_DETECTIONS 16
typedef struct {
    uint32_t timestamp;
    uint8_t detection_count;
    FlockIrDetection detections[MAX_IR_DETECTIONS];
} FlockIrScanResult;

// NFC detection structure
typedef struct __attribute__((packed)) {
    uint8_t uid[10];           // UID (up to 10 bytes)
    uint8_t uid_len;           // Actual UID length (4, 7, or 10)
    uint8_t type;              // NFC type (A, B, F, V)
    uint8_t sak;               // SAK byte (for Type A)
    uint8_t atqa[2];           // ATQA bytes (for Type A)
    char type_name[16];        // Human-readable type
} FlockNfcDetection;

// NFC scan result
#define MAX_NFC_DETECTIONS 8
typedef struct {
    uint32_t timestamp;
    uint8_t detection_count;
    FlockNfcDetection detections[MAX_NFC_DETECTIONS];
} FlockNfcScanResult;

// Status response
typedef struct __attribute__((packed)) {
    uint8_t protocol_version;
    uint8_t wifi_board_connected;
    uint8_t subghz_ready;
    uint8_t ble_ready;
    uint8_t ir_ready;
    uint8_t nfc_ready;
    uint8_t battery_percent;
    uint32_t uptime_seconds;
    uint16_t wifi_scan_count;
    uint16_t subghz_detection_count;
    uint16_t ble_scan_count;
    uint16_t ir_detection_count;
    uint16_t nfc_detection_count;
    uint16_t wips_alert_count;
} FlockStatusResponse;

// Appended capability/arm status; the legacy 23-byte prefix never moves.
typedef struct __attribute__((packed)) {
    uint8_t probe_schema_version;
    uint64_t implemented_probes;
    uint8_t external_protocol_version;
    uint32_t external_capabilities;
    uint8_t probes_armed;
    uint32_t arm_remaining_ms;
} FlockProbeStatusTail;
// ============================================================================

// LF Probe (Tire Kicker) - 125kHz TPMS wake
typedef struct __attribute__((packed)) {
    uint16_t duration_ms;    // Duration to hold 125kHz carrier (100-5000ms)
} FlockLfProbePayload;

#define FLOCK_TIRE_FREQUENCY_315 (1U << 0)
#define FLOCK_TIRE_FREQUENCY_433_92 (1U << 1)
#define FLOCK_TIRE_WAKE_CONTINUOUS_UNMODULATED_125KHZ 0

/** Correlated schema-2 LF body: exactly eight bytes, with no struct padding on the wire. */
typedef struct __attribute__((packed)) {
    uint16_t duration_ms;
    uint16_t pre_listen_ms_per_frequency;
    uint16_t post_listen_ms_per_frequency;
    uint8_t frequency_mask;
    uint8_t wake_profile;
} FlockLfProbeV2Payload;

// IR Strobe (Opticom Verifier) - Traffic preemption test
typedef struct __attribute__((packed)) {
    uint16_t frequency_hz;   // Strobe frequency (14=High Prio, 10=Low Prio)
    uint8_t duty_cycle;      // PWM duty cycle 1-100
    uint16_t duration_ms;    // How long to strobe (100-5000ms)
} FlockIrStrobePayload;

// Wi-Fi Probe (Honey-Potter) - Fleet SSID probing
typedef struct __attribute__((packed)) {
    uint8_t ssid_len;        // Length of target SSID (1-32)
    char ssid[32];           // Target SSID (not null terminated, use ssid_len)
} FlockWifiProbePayload;

// BLE Active Scan (BlueForce Handshake) - Force SCAN_RSP
typedef struct __attribute__((packed)) {
    uint8_t active_mode;     // 1=active (send SCAN_REQ), 0=passive
} FlockBleActiveScanPayload;

// Zigbee Beacon (Zigbee Knocker) - Mesh mapping
typedef struct __attribute__((packed)) {
    uint8_t channel;         // Zigbee channel 11-26, 0=hop
} FlockZigbeeBeaconPayload;

// GPIO Pulse (Ghost Car) - Inductive loop spoof
typedef struct __attribute__((packed)) {
    uint32_t frequency_hz;   // Resonant frequency (20000-150000 Hz typical)
    uint16_t duration_ms;    // Pulse duration (10-5000ms)
    uint16_t pulse_count;    // Number of pulses (1-20)
} FlockGpioPulsePayload;

// Sub-GHz Replay (Sleep Denial) - Alarm fatigue
#define MAX_REPLAY_DATA_SIZE 256
typedef struct __attribute__((packed)) {
    uint32_t frequency;      // Target frequency in Hz
    uint16_t data_len;       // Length of raw signal data
    uint8_t repeat_count;    // Number of replays (1-10)
    uint8_t data[MAX_REPLAY_DATA_SIZE]; // Pulse durations in us: u16 pairs, HIGH byte first
} FlockSubGhzReplayPayload;

// Wiegand Replay (Replay Injector) - Card bypass
typedef struct __attribute__((packed)) {
    uint32_t facility_code;  // Facility code from captured card
    uint32_t card_number;    // Card number from captured card
    uint8_t bit_length;      // Wiegand format (26, 34, 37, etc.)
} FlockWiegandReplayPayload;

// MagSpoof - Magstripe emulation
typedef struct __attribute__((packed)) {
    uint8_t track1_len;      // Length of track 1 data (0-79)
    char track1[80];         // Track 1 alphanumeric data
    uint8_t track2_len;      // Length of track 2 data (0-40)
    char track2[41];         // Track 2 numeric data
} FlockMagSpoofPayload;

// iButton Emulate (Master Key) - 1-Wire emulation
typedef struct __attribute__((packed)) {
    uint8_t key_id[8];       // DS1990A 8-byte key ID
} FlockIButtonPayload;

// NRF24 Inject (MouseJacker) - Keystroke injection
#define MAX_KEYSTROKE_SIZE 64
typedef struct __attribute__((packed)) {
    uint8_t address[5];      // NRF24 5-byte address
    uint8_t keystroke_len;   // Number of keycodes
    uint8_t keystrokes[MAX_KEYSTROKE_SIZE]; // HID keycodes
} FlockNrf24InjectPayload;

// Sub-GHz listener profile ids (probe_type of FlockSubGhzConfigPayload and of
// FlockSubGhzActivity / FlockPassiveStatus). Never renumber.
typedef enum {
    FlockSubGhzProbeTpms = 0,
    FlockSubGhzProbeP25 = 1,
    FlockSubGhzProbeLoJack = 2,       // 173.075 MHz: outside every CC1101 band, always refused
    FlockSubGhzProbePager = 3,
    FlockSubGhzProbePowerGrid = 4,
    FlockSubGhzProbeCrane = 5,
    FlockSubGhzProbeEsl = 6,
    FlockSubGhzProbeThermal = 7,
    FlockSubGhzProbeLoRaWan = 8,
    FlockSubGhzProbeBlindSpotter = 9,
    FlockSubGhzProbeMicCheck = 10,
    FlockSubGhzProbeCount,
    FlockSubGhzProbeStop = 0xFF,      // Stop the listener, back to default hopping
} FlockSubGhzProbeType;

// Sub-GHz Configuration - Passive scan params
typedef struct __attribute__((packed)) {
    uint8_t probe_type;      // FlockSubGhzProbeType
    uint32_t frequency;      // Target frequency (0=default for probe type)
    uint8_t modulation;      // 0=ASK, 1=FSK, 2=GFSK
} FlockSubGhzConfigPayload;

// IR Configuration - Passive detection params
typedef struct __attribute__((packed)) {
    uint8_t detect_opticom;  // 1=detect 14/10Hz emergency strobes
} FlockIrConfigPayload;

// NRF24 Configuration - Promiscuous scan params
typedef struct __attribute__((packed)) {
    uint8_t promiscuous;     // 1=scan all channels for vulnerable devices
} FlockNrf24ConfigPayload;

// GPIO loop measurement (Inductive Loop) - passive, input only
#define FLOCK_LOOP_WINDOW_MIN_MS     100
#define FLOCK_LOOP_WINDOW_MAX_MS     2000
#define FLOCK_LOOP_WINDOW_DEFAULT_MS 500
typedef struct __attribute__((packed)) {
    uint8_t enable;          // 1=measure continuously, 0=stop
    uint16_t window_ms;      // Measurement window, 100-2000 (0 = default 500)
} FlockGpioLoopMeasurePayload;

// NFC-V configuration (Vicinity Tracker)
typedef struct __attribute__((packed)) {
    uint8_t enable;          // 1=report ISO 15693 tags with their UID, 0=stop
} FlockNfcVConfigPayload;

// ============================================================================
// Passive Listener Results (Flipper -> phone)
// ============================================================================
// All multi-byte fields little-endian, like every other message.

// One measurement window on one frequency of an activity profile (16 bytes)
typedef struct __attribute__((packed)) {
    uint8_t probe_type;       // FlockSubGhzProbeType of the running profile
    uint32_t frequency;       // Hz
    int8_t rssi_avg;          // dBm, mean over the window
    int8_t rssi_peak;         // dBm, maximum in the window
    uint8_t duty_pct;         // 0-100: share of the window with signal above the threshold
    uint16_t burst_count;     // Bursts (signal above threshold) in the window
    uint16_t burst_mean_ms;   // Mean burst length
    uint16_t burst_period_ms; // Regular burst period, 0 = none found
    uint16_t window_ms;       // Length of the window
} FlockSubGhzActivity;

// nRF24 device types (device_type of FlockNrf24Device)
#define FLOCK_NRF24_DEVICE_UNKNOWN   0
#define FLOCK_NRF24_DEVICE_LOGITECH  1  // Logitech Unifying
#define FLOCK_NRF24_DEVICE_MICROSOFT 2
#define FLOCK_NRF24_DEVICE_OTHER_HID 3
// flags of FlockNrf24Device
#define FLOCK_NRF24_FLAG_UNENCRYPTED_KEYS 0x01  // unencrypted keystrokes seen

// A device seen by the ESP32's nRF24 sniffer (11 bytes)
typedef struct __attribute__((packed)) {
    uint8_t address[5];
    uint8_t address_len;      // 3-5
    uint8_t channel;          // 0-125
    uint16_t packet_count;
    uint8_t device_type;      // FLOCK_NRF24_DEVICE_*
    uint8_t flags;            // FLOCK_NRF24_FLAG_*
} FlockNrf24Device;

// One inductive-loop measurement window (11 bytes)
typedef struct __attribute__((packed)) {
    uint32_t frequency_hz;    // edge_count scaled to one second
    uint32_t edge_count;      // Rising edges counted in the window
    uint16_t window_ms;
    uint8_t stable;           // 1 = same frequency as the previous window (within tolerance)
} FlockLoopMeasurement;

// status of FlockPassiveStatus
typedef enum {
    FlockPassiveListening = 0,
    FlockPassiveStopped = 1,
    FlockPassiveFreqUnsupported = 2,  // frequency not supported by the radio
    FlockPassiveHardwareMissing = 3,  // required radio / hardware missing
    FlockPassiveBusy = 4,
    FlockPassiveNotImplemented = 5,
    FlockPassiveInvalidRequest = 6,   // config frame could not be parsed
} FlockPassiveStatusCode;

// Reply to every passive config message (0x20-0x22, 0x26, 0x27) (3 bytes)
typedef struct __attribute__((packed)) {
    uint8_t config_msg_type;  // The config message answered
    uint8_t probe_type;       // 0x20: its probe_type; other configs: 0
    uint8_t status;           // FlockPassiveStatusCode
} FlockPassiveStatus;

// ============================================================================
// Function Prototypes - Serialization
// ============================================================================

/**
 * Serialize a WiFi scan result into a buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_wifi_result(
    const FlockWifiScanResult* result,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a Sub-GHz scan result into a buffer.
 * Returns the number of bytes written, or 0 on error.
 *
 * Not used by the firmware: every detection is sent as a single-record frame
 * by flock_protocol_serialize_single_subghz() (handlers/detection_callbacks.c),
 * which carries the signal-type and identity tails. FlockSubGhzScanResult has
 * no per-record signal type, so this frame has no signal-type tail and the
 * phone reads its records as type unknown. Kept for the host tests and the
 * golden frames (app/src/test/resources/flipper/subghz_golden_frames.txt).
 * Give the struct a type per record and write the tail before sending it.
 */
size_t flock_protocol_serialize_subghz_result(
    const FlockSubGhzScanResult* result,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a Sub-GHz scan status into a buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_subghz_status(
    const FlockSubGhzScanStatus* status,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Scan status with the floor tail: the unchanged 28-byte status followed by
 *   [tail_version u8 = 1][frequency u32 LE][floor_dbm i8][samples u8]
 *   [decodes u8][preset u8]                                  (9 bytes)
 * A reader that predates the tail reads the first 28 bytes and ignores the
 * rest; a reader that knows it treats a 28-byte payload as "no floor", and a
 * tail with another version as absent. A later version may only append.
 * With floor == NULL this is flock_protocol_serialize_subghz_status().
 */
#define FLOCK_SUBGHZ_FLOOR_TAIL_VERSION 1
#define FLOCK_SUBGHZ_FLOOR_TAIL_SIZE 9
size_t flock_protocol_serialize_subghz_status_with_floor(
    const FlockSubGhzScanStatus* status,
    const FlockSubGhzFloor* floor,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a status response into a buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_status(
    const FlockStatusResponse* status,
    uint8_t* buffer,
    size_t buffer_size);

/** Serialize the unchanged 23-byte prefix plus the appended 19-byte probe tail. */
size_t flock_protocol_serialize_status_with_probe_tail(
    const FlockStatusResponse* status,
    const FlockProbeStatusTail* tail,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a WIPS alert into a buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_wips_alert(
    const FlockWipsAlert* alert,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a BLE scan result into a buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_ble_result(
    const FlockBleScanResult* result,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize an IR scan result into a buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_ir_result(
    const FlockIrScanResult* result,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize an NFC scan result into a buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_nfc_result(
    const FlockNfcScanResult* result,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Create a heartbeat response.
 * Returns the number of bytes written.
 */
size_t flock_protocol_create_heartbeat(uint8_t* buffer, size_t buffer_size);

/**
 * Positive reply to an active probe command (FlockMsgTypeProbeDone). The payload
 * is the message type of the probe that completed, so the phone can tell it
 * from an ordinary heartbeat and from the reply to another probe.
 */
size_t flock_protocol_create_probe_done(uint8_t probe_type, uint8_t* buffer, size_t buffer_size);

typedef struct __attribute__((packed)) {
    uint32_t op_id;
    uint8_t schema;
    uint8_t inner_type;
    uint16_t total_param_len;
    uint16_t chunk_count;
} FlockProbeRequest;

typedef struct __attribute__((packed)) {
    uint32_t op_id;
    uint16_t chunk_index;
} FlockProbeChunk;

bool flock_protocol_parse_probe_request(
    const uint8_t* buffer, size_t length, FlockProbeRequest* request);
bool flock_protocol_parse_probe_chunk(
    const uint8_t* buffer, size_t length, FlockProbeChunk* chunk);
bool flock_protocol_parse_probe_cancel(const uint8_t* buffer, size_t length, uint32_t* op_id);

static inline bool flock_protocol_probe_schema_supported(uint8_t schema) {
    return schema >= FLOCK_PROBE_SCHEMA_VERSION_MIN && schema <= FLOCK_PROBE_SCHEMA_VERSION;
}

/** Accept one additional observation without crossing the 32-event/4096-byte bounds. */
bool flock_protocol_probe_observation_fits(
    uint16_t emitted_count, uint32_t aggregate_bytes, uint16_t data_len);

size_t flock_protocol_create_probe_result(
    uint32_t op_id, uint8_t schema, uint8_t inner_type, FlockProbeResult result,
    uint8_t error_code, uint32_t firmware_uptime_ms, const char* detail,
    uint8_t* buffer, size_t buffer_size);

size_t flock_protocol_create_probe_observation(
    uint32_t op_id, uint8_t schema, uint8_t inner_type, FlockProbeObservationType observation_type,
    uint8_t flags, uint32_t observed_uptime_ms, const uint8_t* data, uint16_t data_len,
    uint8_t* buffer, size_t buffer_size);

/** Exact payload-body serializers for observation types 4 and 5 (no outer frame). */
size_t flock_protocol_create_rf_output_event_data(
    uint8_t event, uint32_t frequency_hz, uint16_t planned_duration_ms, uint8_t stop_reason,
    uint8_t* data, size_t data_size);
bool flock_protocol_parse_rf_output_event_data(
    const uint8_t* data, size_t data_size, uint8_t* event, uint32_t* frequency_hz,
    uint16_t* planned_duration_ms, uint8_t* stop_reason);

size_t flock_protocol_create_tpms_listen_window_data(
    uint8_t phase, uint8_t window_status, uint32_t frequency_hz, uint16_t actual_duration_ms,
    uint8_t emitted_decoder_frames, uint16_t preset_mask, uint8_t* data, size_t data_size);
bool flock_protocol_parse_tpms_listen_window_data(
    const uint8_t* data, size_t data_size, uint8_t* phase, uint8_t* window_status,
    uint32_t* frequency_hz, uint16_t* actual_duration_ms, uint8_t* emitted_decoder_frames,
    uint16_t* preset_mask);

// ============================================================================
// Lightweight Single-Detection Serializers (stack-friendly)
// These avoid allocating large result structs on the stack.
// ============================================================================

/**
 * Serialize a single Sub-GHz detection directly to buffer.
 * Returns the number of bytes written, or 0 on error.
 *
 * Signal-type tail: after the detection records the payload carries one byte
 * per record, the scanner's SubGhzSignalType for it (0 unknown, 1 remote,
 * 2 sensor, 3 pager, 4 replay, 5 jamming). A reader that predates the tail
 * takes its record count from the payload length in whole records and never
 * reads the extra byte; a reader that knows the tail treats a payload without
 * it as "type unknown". The 29-byte record itself is unchanged.
 */
#define FLOCK_SUBGHZ_SIGNAL_TYPE_TAIL 1
/*
 * Identity tail: when `identity` is given and has any flag set, the type
 * tail is followed by
 *   [tail_version u8 = 1][flags u8][hash u64 LE]             (10 bytes)
 * for the single record. It is shorter than a record, so a reader that
 * predates it still counts one record and never reads it; a reader that knows
 * it treats a payload without it (or with another version) as "no identity".
 * flags without SUBGHZ_IDENTITY_FLAG_PRESENT (hash 0) carry only the code
 * kind: SUBGHZ_IDENTITY_FLAG_ROLLING for a rolling-code frame with no stable
 * part to hash (e.g. a dynamic decoder that prints no serial or Fix field),
 * so the phone can rate a repeated code of it. Readers ignore the hash then.
 * With no flag at all the frame is byte-identical to the one before the tail
 * existed.
 */
#define FLOCK_SUBGHZ_IDENTITY_TAIL_VERSION 1
#define FLOCK_SUBGHZ_IDENTITY_TAIL_SIZE 10
size_t flock_protocol_serialize_single_subghz(
    uint32_t timestamp,
    const FlockSubGhzDetection* detection,
    uint8_t signal_type,
    const FlockSubGhzIdentity* identity,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a decoded Sub-GHz frame (FlockMsgTypeSubGhzDecoded): the detection's
 * frequency / RSSI / protocol plus the decoder's text, truncated to
 * FLOCK_SUBGHZ_DECODED_TEXT_MAX bytes.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_subghz_decoded(
    uint32_t timestamp,
    const FlockSubGhzDetection* detection,
    const char* decoded_text,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a single BLE device directly to buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_single_ble(
    uint32_t timestamp,
    const FlockBleDevice* device,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a single WiFi network directly to buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_single_wifi(
    uint32_t timestamp,
    const FlockWifiNetwork* network,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a single IR detection directly to buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_single_ir(
    uint32_t timestamp,
    const FlockIrDetection* detection,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Serialize a single NFC detection directly to buffer.
 * Returns the number of bytes written, or 0 on error.
 */
size_t flock_protocol_serialize_single_nfc(
    uint32_t timestamp,
    const FlockNfcDetection* detection,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Passive listener messages (0x45-0x48). Each returns the number of bytes
 * written, or 0 on error.
 */
size_t flock_protocol_serialize_subghz_activity(
    const FlockSubGhzActivity* activity,
    uint8_t* buffer,
    size_t buffer_size);

size_t flock_protocol_serialize_nrf24_device(
    const FlockNrf24Device* device,
    uint8_t* buffer,
    size_t buffer_size);

size_t flock_protocol_serialize_loop_measurement(
    const FlockLoopMeasurement* measurement,
    uint8_t* buffer,
    size_t buffer_size);

size_t flock_protocol_serialize_passive_status(
    const FlockPassiveStatus* status,
    uint8_t* buffer,
    size_t buffer_size);

/**
 * Create an error response.
 * Returns the number of bytes written.
 */
size_t flock_protocol_create_error(
    uint8_t error_code,
    const char* message,
    uint8_t* buffer,
    size_t buffer_size);

// ============================================================================
// Function Prototypes - Parsing
// ============================================================================

/**
 * Usable bytes of a frame: min(buffer length, header + header->payload_length).
 * Parsers use this so declared inner lengths cannot reach past the frame into
 * whatever follows it in the buffer.
 */
static inline size_t flock_protocol_frame_length(const FlockMessageHeader* header, size_t length) {
    size_t frame = (size_t)FLOCK_HEADER_SIZE + header->payload_length;
    return (length < frame) ? length : frame;
}

/**
 * Parse a message header from buffer.
 * Returns true if successful, false if buffer too small or invalid.
 */
bool flock_protocol_parse_header(
    const uint8_t* buffer,
    size_t length,
    FlockMessageHeader* header);

/**
 * Get the message type from a received buffer.
 * Returns the message type, or 0xFF on error.
 */
FlockMessageType flock_protocol_get_message_type(
    const uint8_t* buffer,
    size_t length);

/**
 * Parse a WiFi scan request.
 * Currently no payload, just validates header.
 */
bool flock_protocol_parse_wifi_scan_request(
    const uint8_t* buffer,
    size_t length);

/**
 * Parse a Sub-GHz scan request.
 * Extracts frequency range if provided.
 */
bool flock_protocol_parse_subghz_scan_request(
    const uint8_t* buffer,
    size_t length,
    uint32_t* frequency_start,
    uint32_t* frequency_end);

// ============================================================================
// Active Probe Parsing Functions
// ============================================================================

/**
 * Parse LF probe (Tire Kicker) request.
 * Returns true if valid, false otherwise.
 */
bool flock_protocol_parse_lf_probe(
    const uint8_t* buffer,
    size_t length,
    FlockLfProbePayload* payload);

/** Parse and validate the exact eight-byte schema-2 LF frame and its 8000 ms schedule budget. */
bool flock_protocol_parse_lf_probe_v2(
    const uint8_t* buffer,
    size_t length,
    FlockLfProbeV2Payload* payload);

/**
 * Parse IR strobe (Opticom Verifier) request.
 */
bool flock_protocol_parse_ir_strobe(
    const uint8_t* buffer,
    size_t length,
    FlockIrStrobePayload* payload);

/**
 * Parse Wi-Fi probe (Honey-Potter) request.
 */
bool flock_protocol_parse_wifi_probe(
    const uint8_t* buffer,
    size_t length,
    FlockWifiProbePayload* payload);

/**
 * Parse BLE active scan (BlueForce Handshake) request.
 */
bool flock_protocol_parse_ble_active_scan(
    const uint8_t* buffer,
    size_t length,
    FlockBleActiveScanPayload* payload);

/**
 * Parse GPIO pulse (Ghost Car) request.
 */
bool flock_protocol_parse_gpio_pulse(
    const uint8_t* buffer,
    size_t length,
    FlockGpioPulsePayload* payload);

/**
 * Parse Zigbee beacon (Zigbee Knocker) request.
 */
bool flock_protocol_parse_zigbee_beacon(
    const uint8_t* buffer,
    size_t length,
    FlockZigbeeBeaconPayload* payload);

/**
 * Parse Sub-GHz replay (Sleep Denial) request.
 */
bool flock_protocol_parse_subghz_replay(
    const uint8_t* buffer,
    size_t length,
    FlockSubGhzReplayPayload* payload);

/**
 * Parse Wiegand replay (Replay Injector) request.
 */
bool flock_protocol_parse_wiegand_replay(
    const uint8_t* buffer,
    size_t length,
    FlockWiegandReplayPayload* payload);

/**
 * Parse MagSpoof request.
 */
bool flock_protocol_parse_magspoof(
    const uint8_t* buffer,
    size_t length,
    FlockMagSpoofPayload* payload);

/**
 * Parse iButton emulate (Master Key) request.
 */
bool flock_protocol_parse_ibutton(
    const uint8_t* buffer,
    size_t length,
    FlockIButtonPayload* payload);

/**
 * Parse NRF24 inject (MouseJacker) request.
 */
bool flock_protocol_parse_nrf24_inject(
    const uint8_t* buffer,
    size_t length,
    FlockNrf24InjectPayload* payload);

/**
 * Parse Sub-GHz configuration request.
 */
bool flock_protocol_parse_subghz_config(
    const uint8_t* buffer,
    size_t length,
    FlockSubGhzConfigPayload* payload);

/**
 * Parse IR configuration request (0x21).
 */
bool flock_protocol_parse_ir_config(
    const uint8_t* buffer,
    size_t length,
    FlockIrConfigPayload* payload);

/**
 * Parse NRF24 configuration request (0x22).
 */
bool flock_protocol_parse_nrf24_config(
    const uint8_t* buffer,
    size_t length,
    FlockNrf24ConfigPayload* payload);

/**
 * Parse GPIO loop measurement request (0x26). window_ms is returned as sent
 * (0 = default); the handler applies the default and the 100-2000 limits.
 */
bool flock_protocol_parse_gpio_loop_measure(
    const uint8_t* buffer,
    size_t length,
    FlockGpioLoopMeasurePayload* payload);

/**
 * Parse NFC-V configuration request (0x27).
 */
bool flock_protocol_parse_nfcv_config(
    const uint8_t* buffer,
    size_t length,
    FlockNfcVConfigPayload* payload);
