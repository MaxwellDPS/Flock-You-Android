#pragma once

#include "../../protocol/flock_protocol.h"
#include <furi.h>
#include <furi_hal.h>

// ============================================================================
// Sub-GHz Scanner
// ============================================================================
// Handles Sub-GHz radio scanning with:
// - Frequency hopping across common bands
// - Signal detection and characterization
// - Protocol identification for known protocols
// - Replay attack detection
// - Jamming detection

typedef struct SubGhzScanner SubGhzScanner;

// ============================================================================
// Detection Types
// ============================================================================

typedef enum {
    SubGhzSignalUnknown,
    SubGhzSignalRemote,       // Car/garage remote
    SubGhzSignalSensor,       // Weather sensor, TPMS
    SubGhzSignalPager,        // Pager signal
    SubGhzSignalReplay,       // Detected replay attack
    SubGhzSignalJamming,      // Detected jamming
} SubGhzSignalType;

// ============================================================================
// Known Protocol IDs
// ============================================================================
// Sent to the phone as protocol_id (the app's SubGhzProtocols table has the
// same numbers): never renumber. A decoder without an entry is reported with
// id 0 and its name. The SDK registry has no tyre-pressure and no weather
// decoders; those ids are given to the decoders in protocols/.

typedef enum {
    SubGhzProtoUnknown = 0,
    SubGhzProtoKeeloq,
    SubGhzProtoPrinceton,
    SubGhzProtoNiceFlo,
    SubGhzProtoNiceFlorS,
    SubGhzProtoCame,
    SubGhzProtoCameTwee,
    SubGhzProtoFaacSlh,
    SubGhzProtoGateTx,
    SubGhzProtoHormann,
    SubGhzProtoLinear,
    SubGhzProtoMegacode,
    SubGhzProtoSecuritPlus,
    SubGhzProtoHoltek,
    SubGhzProtoChamberlain,
    SubGhzProtoTPMS,          // protocols/flock_tpms.c ("TPMS-...")
    SubGhzProtoOregon,        // Reserved: no decoder (the number is on the wire)
    SubGhzProtoAcurite,       // protocols/flock_weather.c
    SubGhzProtoLaCrosse,      // protocols/flock_weather.c
} SubGhzProtocolId;

// ============================================================================
// Modulation Presets
// ============================================================================

typedef enum {
    SubGhzPresetOok650 = 0,   // OOK, 650kHz bandwidth - most common
    SubGhzPresetOok270,       // OOK, 270kHz bandwidth - narrowband
    SubGhzPreset2FSKDev238,   // 2-FSK, 2.38kHz deviation - sensors
    SubGhzPreset2FSKDev476,   // 2-FSK, 4.76kHz deviation - keyfobs
    SubGhzPresetTypeCount
} SubGhzPresetType;

typedef enum {
    SubGhzTpmsCoverageUnknown,
    SubGhzTpmsCoverageNone,
    SubGhzTpmsCoverageAvailable,
} SubGhzTpmsCoverage;

// ============================================================================
// Callback
// ============================================================================

// identity: stable identity of the decoded transmitter (subghz_identity.h),
// or NULL when nothing was decoded or the frame has no stable part. Only valid
// during the call.
typedef void (*SubGhzScanCallback)(
    const FlockSubGhzDetection* detection,
    SubGhzSignalType signal_type,
    const FlockSubGhzIdentity* identity,
    void* context);

/**
 * Optional: called after SubGhzScanCallback for a decoded frame that is not a
 * remote-control protocol, with the text the protocol decoder printed for it
 * (key / ID / sensor values). decoded_text is only valid during the call.
 */
typedef void (*SubGhzDecodedCallback)(
    const FlockSubGhzDetection* detection,
    const char* decoded_text,
    void* context);

// ============================================================================
// Configuration
// ============================================================================

typedef struct {
    bool detect_replays;
    bool detect_jamming;
    int8_t rssi_threshold;        // Minimum RSSI to report (default: -90 dBm)
    uint32_t min_signal_duration; // Minimum signal duration in us
    SubGhzScanCallback callback;
    SubGhzDecodedCallback decoded_callback; // Optional (NULL = not reported)
    void* callback_context;
} SubGhzScannerConfig;

// ============================================================================
// API
// ============================================================================

/**
 * Allocate Sub-GHz scanner.
 */
SubGhzScanner* subghz_scanner_alloc(void);

/**
 * Free Sub-GHz scanner.
 */
void subghz_scanner_free(SubGhzScanner* scanner);

/**
 * Configure the scanner.
 */
void subghz_scanner_configure(
    SubGhzScanner* scanner,
    const SubGhzScannerConfig* config);

/**
 * Start scanning at a specific frequency.
 */
bool subghz_scanner_start(SubGhzScanner* scanner, uint32_t frequency);

/**
 * Stop scanning.
 */
void subghz_scanner_stop(SubGhzScanner* scanner);

/**
 * Switch to a different frequency (while running).
 * Returns true only if the radio was retuned. Returns false if the scanner is
 * not running, the frequency is not allowed, or the change was deferred
 * because a frame is being received (subghz_decoder_is_active()); retry later.
 */
bool subghz_scanner_set_frequency(SubGhzScanner* scanner, uint32_t frequency);

/**
 * Retune now, without waiting for a frame in progress (listener profiles:
 * profile switch, fixed-length activity windows). Returns false if the scanner
 * is not running or the frequency is not allowed.
 */
bool subghz_scanner_retune(SubGhzScanner* scanner, uint32_t frequency);

/**
 * True if the radio can tune to `frequency` (no region or TX check).
 */
bool subghz_scanner_frequency_allowed(SubGhzScanner* scanner, uint32_t frequency);

/**
 * Get current frequency.
 */
uint32_t subghz_scanner_get_frequency(SubGhzScanner* scanner);

/**
 * Check if scanner is running.
 */
bool subghz_scanner_is_running(SubGhzScanner* scanner);

/**
 * Get current RSSI at the tuned frequency.
 */
int8_t subghz_scanner_get_rssi(SubGhzScanner* scanner);

/**
 * Get detection count.
 */
uint32_t subghz_scanner_get_detection_count(SubGhzScanner* scanner);

/**
 * Get protocol name from ID.
 */
const char* subghz_scanner_get_protocol_name(SubGhzProtocolId proto_id);

/**
 * Reset decoder state to clear accumulated buffers.
 * Call periodically to prevent memory growth from RF noise.
 */
void subghz_scanner_reset_decoder(SubGhzScanner* scanner);

/**
 * Recreate the receiver to completely free all internal memory.
 * This is more aggressive than reset - frees and reallocates the receiver.
 * Use for periodic memory cleanup during long-running sessions.
 */
void subghz_scanner_recreate_receiver(SubGhzScanner* scanner);

// ============================================================================
// Preset Management
// ============================================================================

/**
 * Set the modulation preset.
 * Different presets detect different signal types (OOK vs FSK).
 * Returns false if decode is in progress and preset change was deferred.
 */
bool subghz_scanner_set_preset(SubGhzScanner* scanner, SubGhzPresetType preset);

/**
 * Set the preset of a listener profile.
 * @param preset       stock preset, or the one reported when preset_data is set
 * @param preset_data  CC1101 register table for FuriHalSubGhzPresetCustom, or
 *                     NULL for the stock preset. Must stay valid (static data).
 * @param force        true: switch even while a frame is being received
 * Returns false if the change was deferred (only when !force).
 */
bool subghz_scanner_set_preset_ex(
    SubGhzScanner* scanner,
    SubGhzPresetType preset,
    const uint8_t* preset_data,
    bool force);

/**
 * Get current preset.
 */
SubGhzPresetType subghz_scanner_get_preset(SubGhzScanner* scanner);

/**
 * Cycle to the next preset (for automatic modulation coverage).
 */
void subghz_scanner_cycle_preset(SubGhzScanner* scanner);

/**
 * Enumerate the actual installed SubGhzEnvironment registry for TPMS/Schrader
 * decoders and frequency/modulation flags. No local protocol enum is treated as
 * proof a decoder exists. Call after a successful start (registry allocation
 * is deferred until then). The returned mask uses the four preset bits 0..3.
 */
SubGhzTpmsCoverage subghz_scanner_get_tpms_coverage(
    SubGhzScanner* scanner, uint32_t frequency_hz, uint16_t* preset_mask);

// ============================================================================
// Decode State
// ============================================================================

/**
 * Check if a frame appears to be on the air at the current frequency
 * (pulses arriving with RSSI above the reporting threshold, or within the
 * cooldown after them). Use this to defer frequency hopping. Bounded: after
 * 1.5 s per visit to a frequency it returns false until the next hop.
 */
bool subghz_decoder_is_active(SubGhzScanner* scanner);

/**
 * True while a strong carrier is being timed for jamming detection and the
 * scheduler should stay on this frequency so the measurement can complete.
 * Bounded (2.5 s after the carrier first appeared on this visit).
 */
bool subghz_scanner_hop_hold_requested(SubGhzScanner* scanner);

/**
 * True if jamming is currently detected at the tuned frequency.
 */
bool subghz_scanner_is_jamming(SubGhzScanner* scanner);

/**
 * Noise floor of the current visit to a frequency: the lowest RSSI sampled
 * since the last retune or preset change (the first sample after it is
 * skipped), with the number of samples and of frames decoded in that time.
 * A burst transmitter leaves the minimum at the noise level; only something
 * that is on the air for the whole visit raises it.
 *
 * @return false when nothing was sampled, or while a listener / activity
 *         profile is set (their receiver settings are not the hop presets)
 */
bool subghz_scanner_get_visit_floor(SubGhzScanner* scanner, FlockSubGhzFloor* out);

// ============================================================================
// Activity Measurement (listener profiles)
// ============================================================================

struct SubGhzActivity;

/**
 * Listener profile options (scheduler thread, when a profile is set or
 * cleared).
 *
 * active:           a listener profile is set. While it is, decoded frames
 *                   are never classed as replays: what a listener waits for
 *                   (sensors, meters, pagers) repeats the same frame by design.
 * decoder_filter:   SubGhzProtocolFlag bits of the decoders to feed; 0 (or
 *                   active == false) = every decodable protocol, the default.
 * forward_all_text: also report the decoder text of remote-control protocols
 *                   through SubGhzDecodedCallback (their serial number is
 *                   only in that text). Without it the text of remotes is
 *                   not reported, as when no profile is set.
 *
 * The filter is kept across a stop/start and a receiver re-creation.
 */
void subghz_scanner_set_listener(
    SubGhzScanner* scanner,
    bool active,
    uint16_t decoder_filter,
    bool forward_all_text);

/**
 * Attach (or with NULL detach) the RSSI sink of an activity profile. While one
 * is attached the worker feeds it a sample every SUBGHZ_ACTIVITY_SAMPLE_MS and
 * jamming detection is off (a continuous carrier is what such a profile
 * measures). The sink must outlive the scanner.
 */
void subghz_scanner_set_activity(SubGhzScanner* scanner, struct SubGhzActivity* activity);
