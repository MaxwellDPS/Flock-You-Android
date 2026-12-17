#pragma once

/**
 * Internal header for Sub-GHz scanner module.
 * Contains shared structures and declarations between subghz_scanner.c and subghz_decoder.c.
 * NOT part of the public API - do not include in external code.
 */

#include "subghz_scanner.h"
#include "subghz_activity.h"
#include "protocols/flock_subghz_protocols.h"
#include <lib/subghz/subghz_tx_rx_worker.h>
#include <lib/subghz/receiver.h>
#include <lib/subghz/transmitter.h>
#include <lib/subghz/subghz_setting.h>
#include <lib/subghz/subghz_protocol_registry.h>
#include <lib/subghz/devices/devices.h>
#include <string.h>
#include <stdlib.h>

#define TAG "SubGhzScanner"
#define SUBGHZ_DEVICE_CC1101_INT_NAME "cc1101_int"

// ============================================================================
// Timing Constants
// ============================================================================

// Minimum time to stay on a frequency before hopping (allows complete decoding)
// Most protocols need 100-500ms to decode, give 2500ms margin for repeated transmissions
#define SUBGHZ_MIN_DECODE_TIME_MS 2500

// Time after the last sign of a signal (pulses with RSSI above the reporting
// threshold) to consider the frame over. Protects against mid-frame hops.
#define SUBGHZ_DECODE_COOLDOWN_MS 300

// Longest a frequency hop may be deferred for a frame in progress, counted
// from the first signal of the current visit to a frequency. Once used up the
// deferral is not granted again until the next hop.
#define SUBGHZ_DECODE_MAX_DEFER_MS 1500

// ============================================================================
// Jamming Detection Constants
// ============================================================================

// RSSI above this is a "very strong" carrier (unchanged threshold)
#define SUBGHZ_JAM_RSSI_DBM (-50)
// A strong carrier must persist this long, without a valid decode, to be
// reported as jamming (unchanged requirement)
#define SUBGHZ_JAM_CONFIRM_MS 1000
// While a strong-carrier streak is unconfirmed the scheduler is asked not to
// hop, at most this long after the carrier first appeared on this visit.
// Must exceed SUBGHZ_JAM_CONFIRM_MS plus the 50 ms sampling period.
#define SUBGHZ_JAM_HOLD_MAX_MS 2500

// ============================================================================
// Replay Detection Constants
// ============================================================================

#define MAX_SIGNAL_HISTORY 32
#define REPLAY_WINDOW_MS   60000  // 1 minute window for replay detection
// Decodes of the same code closer together than this are treated as repeats of
// one transmission (remotes repeat each frame several times per press).
#define REPLAY_SAME_TX_MS  1500

// ============================================================================
// ISR -> worker pulse stream
// ============================================================================
// The async-RX capture callback runs in the timer capture ISR. It only pushes
// encoded (level, duration) words into this stream buffer; all decoding,
// logging and callbacks happen in the scanner worker thread.
// Encoding: bit 31 = level, bits 0..30 = duration in us. 0 = overrun marker.
#define SUBGHZ_PULSE_STREAM_ENTRIES 1024
#define SUBGHZ_PULSE_LEVEL_BIT      0x80000000UL
#define SUBGHZ_PULSE_DURATION_MASK  0x7FFFFFFFUL
#define SUBGHZ_PULSE_OVERRUN        0UL
#define SUBGHZ_WORKER_STACK_SIZE    2048

// ============================================================================
// Signal History Entry
// ============================================================================

typedef struct {
    uint32_t frequency;
    uint32_t hash;           // Simple hash of signal characteristics
    uint32_t timestamp;
    uint8_t count;           // Times seen
    bool valid;
} SignalHistoryEntry;

// ============================================================================
// Scanner Structure
// ============================================================================
// Note: SubGhzPresetType enum is defined in subghz_scanner.h (public header)

struct SubGhzScanner {
    SubGhzScannerConfig config;

    // Hardware
    const SubGhzDevice* device;
    SubGhzEnvironment* environment;
    SubGhzReceiver* receiver;
    SubGhzSetting* setting;

    // State
    bool running;
    bool device_begun;           // Track if we've attempted device access
    bool device_begin_succeeded; // Track if begin() actually succeeded (for cleanup)
    uint32_t current_frequency;
    uint32_t detection_count;

    // Preset cycling
    SubGhzPresetType current_preset;
    bool multi_preset_mode;           // Cycle through presets automatically
    // Custom CC1101 register table of a listener profile (NULL = the stock
    // preset of current_preset). Points at static data owned by the profile.
    const uint8_t* custom_preset_data;

    // Listener profile options (subghz_scanner_set_listener). Written under
    // `mutex`, read by the worker.
    SubGhzProtocolFlag decoder_filter;   // Receiver filter (default: Decodable)
    volatile bool listener_active;       // A listener profile is set
    volatile bool forward_all_text;      // Forward remote-protocol text too

    // Registry given to the environment: the SDK registry, or a merge with
    // the extra decoders (protocols/flock_subghz_protocols.h). Released after
    // the environment is freed.
    const SubGhzProtocolRegistry* registry;

    // RSSI sink of an activity profile (NULL = none). Written under `mutex`,
    // read by the worker. Owned by the scheduler, which frees it only after
    // this scanner has been freed.
    SubGhzActivity* volatile activity;

    // Decode protection - prevent frequency hop during active decode.
    // Written by the worker thread, read (and cleared) by the scheduler.
    uint32_t last_pulse_time;         // Last time we received a pulse
    uint32_t pulses_since_check;      // Plausible pulses since the last 50 ms check (worker only)
    volatile uint32_t last_signal_time;     // Last check that saw pulses with RSSI above threshold
    volatile bool decode_in_progress;       // A frame appears to be on the air
    volatile uint32_t decode_start_time;    // First signal of this visit (0 = none); deferral budget start
    volatile bool decode_defer_exhausted;   // Budget used up; no more deferral until the next hop

    // Protocol registry status
    bool protocol_registry_loaded;
    bool settings_loaded;

    // Replay detection
    SignalHistoryEntry signal_history[MAX_SIGNAL_HISTORY];
    uint8_t history_head;

    // Jamming detection
    int8_t rssi_baseline;
    volatile uint32_t high_rssi_start;   // Start of the current strong-carrier streak (restarts on a valid decode)
    volatile uint32_t high_rssi_first;   // When the carrier first appeared on this visit (bounds the hop hold)
    volatile bool jamming_detected;

    // Noise floor of the current visit (subghz_scanner_get_visit_floor).
    // Written by the worker, read by the scheduler, both under `mutex`.
    int8_t visit_floor_dbm;      // Lowest RSSI sampled (valid when visit_samples > 0)
    uint8_t visit_samples;       // Samples behind it, saturating
    uint8_t visit_decodes;       // Frames decoded during the visit, saturating
    bool visit_settled;          // The first sample after a retune was skipped

    // Thread
    FuriThread* worker_thread;
    FuriMutex* mutex;
    volatile bool should_stop;

    // ISR -> worker pulse stream (see SUBGHZ_PULSE_* above)
    FuriStreamBuffer* pulse_stream;
    volatile bool pulse_overrun;
    // Set by other threads; the worker thread performs the receiver reset so
    // that subghz_receiver_reset() never runs concurrently with decoding.
    volatile bool reset_requested;
    uint32_t pulse_log_count;
};

// ============================================================================
// Decoder Functions (subghz_decoder.c)
// ============================================================================

/**
 * Get protocol name from ID.
 */
const char* subghz_decoder_get_protocol_name(SubGhzProtocolId proto_id);

/**
 * Identify protocol ID from protocol name string.
 */
SubGhzProtocolId subghz_decoder_identify_protocol(const char* name);

/**
 * Compute a hash for signal characteristics (for replay detection).
 */
uint32_t subghz_decoder_compute_signal_hash(uint32_t frequency, uint8_t modulation, uint16_t duration);

/**
 * Compute a replay-detection hash over the decoded protocol data string
 * (protocol, key, bit count...) and the frequency.
 */
uint32_t subghz_decoder_compute_data_hash(uint32_t frequency, const char* data);

/**
 * Worker-thread side of the pulse stream: drain pending pulses from the
 * ISR stream buffer and feed them to the receiver. Waits up to timeout_ms
 * for the first pulse. Must only be called from the scanner worker thread.
 */
void subghz_decoder_process_pulses(SubGhzScanner* scanner, uint32_t timeout_ms);

/**
 * Check if a signal appears to be a replay attack.
 * Returns true if replay detected.
 */
bool subghz_decoder_check_replay_attack(SubGhzScanner* scanner, uint32_t hash);

/**
 * Periodic signal check, worker thread only (~every 50 ms): samples the RSSI,
 * updates the mid-frame state and the jamming streak, and invokes the
 * callback (outside scanner->mutex) when jamming is confirmed.
 */
void subghz_decoder_check_jamming(SubGhzScanner* scanner);

/**
 * Clear the per-frequency signal state (jamming streak, mid-frame tracking,
 * hop-deferral budget). Call on every retune, with scanner->mutex held or
 * while the worker is not running.
 */
void subghz_decoder_reset_signal_state(SubGhzScanner* scanner);

/**
 * Receiver callback - called when protocol is decoded.
 */
void subghz_decoder_receiver_callback(
    SubGhzReceiver* receiver,
    SubGhzProtocolDecoderBase* decoder_base,
    void* context);

/**
 * Capture callback - receives raw pulse data from radio.
 * Runs in ISR context: only pushes into scanner->pulse_stream.
 */
void subghz_decoder_capture_callback(bool level, uint32_t duration, void* context);

/**
 * Mark decode as complete (called after successful decode callback).
 */
void subghz_decoder_mark_complete(SubGhzScanner* scanner);

/**
 * Get FuriHalSubGhzPreset enum value for our preset type.
 */
FuriHalSubGhzPreset subghz_get_furi_preset(SubGhzPresetType preset);
