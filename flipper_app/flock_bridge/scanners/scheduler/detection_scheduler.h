#pragma once

#include "../../flock_bridge_app.h"
#include "../../protocol/flock_protocol.h"
#include "../../helpers/external_radio.h"
#include "../subghz/subghz_profiles.h"

// ============================================================================
// Detection Scheduler
// ============================================================================
// Time-multiplexed scanner that cycles through:
// - Sub-GHz frequency hopping (continuous background)
// - BLE scanning (burst mode)
// - WiFi scanning (via external ESP32)
// - IR detection (passive, always on; no conflict with USB CDC)
// - NFC detection (passive, always on)
//
// Sub-GHz runs during all "downtime" between other scans.
//
// Supports both internal Flipper radios and external modules:
// - Internal: Sub-GHz (CC1101), BLE, IR, NFC
// - External: WiFi (ESP32), Sub-GHz (CC1101), BLE (nRF24)
//
// When both internal and external radios are available for the same type,
// user settings determine which to use. BLE has no internal source: the
// Flipper's own radio cannot receive advertisements.

typedef struct DetectionScheduler DetectionScheduler;

// ============================================================================
// Scan Slot Types
// ============================================================================

typedef enum {
    ScanSlotSubGhz,
    ScanSlotBle,
    ScanSlotWifi,
    ScanSlotIr,
    ScanSlotNfc,
    ScanSlotCount,
} ScanSlotType;

// ============================================================================
// Radio Source Selection
// ============================================================================
// Determines whether to use internal Flipper radio or external module

typedef enum {
    RadioSourceAuto,        // Sub-GHz: internal, plus external when available
                            // (the internal decoder is never dropped silently).
                            // Others: external if available, else internal.
    RadioSourceInternal,    // Force internal only (Flipper's built-in radios)
    RadioSourceExternal,    // Force external only (ESP32, CC1101 board, etc.)
    RadioSourceBoth,        // Use both simultaneously (where possible)
} RadioSourceMode;

// Per-radio source settings
typedef struct {
    RadioSourceMode subghz_source;  // Internal CC1101 vs external CC1101
    RadioSourceMode ble_source;     // Internal BLE vs external nRF24
    RadioSourceMode wifi_source;    // External ESP32 only (no internal WiFi)
} RadioSourceSettings;

// ============================================================================
// Sub-GHz Frequency Presets
// ============================================================================

typedef enum {
    SubGhzPreset315,    // 315 MHz - US garage doors, car remotes
    SubGhzPreset433,    // 433.92 MHz - EU remotes, sensors
    SubGhzPreset868,    // 868 MHz - EU devices
    SubGhzPreset915,    // 915 MHz - US ISM band
    SubGhzPresetCustom, // Custom frequency
    SubGhzPresetCount,
} SubGhzPreset;

// ============================================================================
// Configuration
// ============================================================================

// Sub-GHz hop interval - increased from 500ms to 2500ms to allow complete signal decoding
// Most RF protocols transmit in bursts of 100-500ms, with retransmissions taking longer
// 2500ms gives enough time to decode a signal including retransmissions
#define SUBGHZ_HOP_INTERVAL_MS      2500  // Time per frequency (was 500ms - too fast!)

#define BLE_SCAN_DURATION_MS        2000  // BLE burst scan duration
#define BLE_SCAN_INTERVAL_MS        5000  // Time between BLE scans
#define SCHEDULER_TICK_MS           100   // Main loop tick rate

// Sub-GHz frequency table (Hz)
static const uint32_t SUBGHZ_FREQUENCIES[] = {
    315000000,   // 315 MHz
    433920000,   // 433.92 MHz
    868350000,   // 868.35 MHz
    915000000,   // 915 MHz
    300000000,   // 300 MHz (low end)
    390000000,   // 390 MHz
    418000000,   // 418 MHz
    426000000,   // 426 MHz (TPMS)
    445000000,   // 445 MHz
    925000000,   // 925 MHz (high end)
};
#define SUBGHZ_FREQUENCY_COUNT (sizeof(SUBGHZ_FREQUENCIES) / sizeof(SUBGHZ_FREQUENCIES[0]))

// ============================================================================
// Callbacks
// ============================================================================

// signal_type is the scanner's SubGhzSignalType for the record (subghz_scanner.h).
// identity: stable identity of a decoded transmitter, or NULL (not decoded,
// or the frame has no stable part). Only valid during the call.
typedef void (*SubGhzDetectionCallback)(
    const FlockSubGhzDetection* detection,
    uint8_t signal_type,
    const FlockSubGhzIdentity* identity,
    void* context);

typedef void (*SubGhzDecodedFrameCallback)(
    const FlockSubGhzDetection* detection,
    const char* decoded_text,
    void* context);

// One closed measurement window of an activity listener profile
typedef void (*SubGhzActivityCallback)(
    const FlockSubGhzActivity* activity,
    void* context);

typedef void (*BleDetectionCallback)(
    const FlockBleDevice* device,
    void* context);

typedef void (*IrDetectionCallback)(
    const FlockIrDetection* detection,
    void* context);

typedef void (*NfcDetectionCallback)(
    const FlockNfcDetection* detection,
    void* context);

// Returns true if the network was queued for the phone (see WifiNetworkCallback).
typedef bool (*WifiDetectionCallback)(
    const FlockWifiNetwork* network,
    void* context);

typedef void (*WifiDeauthCallback)(
    const uint8_t* bssid,
    const uint8_t* target,
    uint8_t reason,
    uint32_t count,
    void* context);

// floor: noise floor of the visit that just ended (sent on a hop in default
// hopping), or NULL (heartbeat, listener profile, nothing sampled).
typedef void (*SubGhzScanStatusCallback)(
    const FlockSubGhzScanStatus* status,
    const FlockSubGhzFloor* floor,
    void* context);

// ============================================================================
// Scheduler Configuration
// ============================================================================

typedef struct {
    // Enable/disable scan types
    bool enable_subghz;
    bool enable_ble;
    bool enable_wifi;
    bool enable_ir;
    bool enable_nfc;

    // Radio source selection
    RadioSourceSettings radio_sources;

    // Sub-GHz settings
    uint32_t subghz_hop_interval_ms;
    bool subghz_continuous;          // Run during all downtime

    // BLE settings
    uint32_t ble_scan_duration_ms;
    uint32_t ble_scan_interval_ms;
    bool ble_detect_trackers;        // Detect AirTags, Tiles, etc.

    // WiFi settings (requires external ESP32)
    uint32_t wifi_scan_interval_ms;
    uint8_t wifi_channel;            // 0 = channel hop
    bool wifi_monitor_probes;
    bool wifi_detect_deauths;

    // Callbacks
    SubGhzDetectionCallback subghz_callback;
    SubGhzScanStatusCallback subghz_status_callback;  // Scanner status updates
    SubGhzDecodedFrameCallback subghz_decoded_callback; // Decoder text of decoded frames (optional)
    SubGhzActivityCallback subghz_activity_callback;    // Activity windows of a listener profile (optional)
    BleDetectionCallback ble_callback;
    WifiDetectionCallback wifi_callback;
    WifiDeauthCallback wifi_deauth_callback;
    IrDetectionCallback ir_callback;
    NfcDetectionCallback nfc_callback;
    void* callback_context;
} SchedulerConfig;

// ============================================================================
// Scheduler Statistics
// ============================================================================

typedef struct {
    uint32_t subghz_detections;
    uint32_t ble_devices_found;
    uint32_t wifi_networks_found;
    uint32_t wifi_deauths_detected;
    uint32_t ir_signals_captured;
    uint32_t nfc_tags_detected;
    uint32_t subghz_frequencies_scanned;
    uint32_t ble_scans_completed;
    uint32_t wifi_scans_completed;
    uint32_t uptime_seconds;

    // Active radio sources
    bool using_internal_subghz;
    bool using_external_subghz;
    bool using_internal_ble;
    bool using_external_ble;
    bool using_external_wifi;
} SchedulerStats;

// ============================================================================
// API
// ============================================================================

/**
 * Allocate detection scheduler.
 */
DetectionScheduler* detection_scheduler_alloc(void);

/**
 * Free detection scheduler.
 */
void detection_scheduler_free(DetectionScheduler* scheduler);

/**
 * Configure the scheduler.
 */
void detection_scheduler_configure(
    DetectionScheduler* scheduler,
    const SchedulerConfig* config);

/**
 * Start all scanning.
 */
bool detection_scheduler_start(DetectionScheduler* scheduler);

/**
 * Stop all scanning.
 */
void detection_scheduler_stop(DetectionScheduler* scheduler);

/**
 * Check if scheduler is running.
 */
bool detection_scheduler_is_running(DetectionScheduler* scheduler);

/**
 * Get scheduler statistics.
 */
void detection_scheduler_get_stats(
    DetectionScheduler* scheduler,
    SchedulerStats* stats);

/**
 * Get current scan slot.
 */
ScanSlotType detection_scheduler_get_current_slot(DetectionScheduler* scheduler);

/**
 * Get current Sub-GHz frequency.
 */
uint32_t detection_scheduler_get_current_frequency(DetectionScheduler* scheduler);

/**
 * Force switch to a specific Sub-GHz frequency.
 */
void detection_scheduler_set_frequency(
    DetectionScheduler* scheduler,
    uint32_t frequency);

/**
 * Sub-GHz listener profile.
 *
 * While a profile is set the scheduler hops only the profile's frequency list,
 * with the profile's preset (no preset cycling) and dwell time; an
 * activity-mode profile also gets its RSSI windows measured and reported
 * through SchedulerConfig.subghz_activity_callback. Clearing the profile
 * returns to the default table and preset cycling. One profile at a time:
 * setting another replaces the current one.
 *
 * The call only records the request; the scheduler thread retunes within one
 * tick (SCHEDULER_TICK_MS). Listening only - nothing here transmits. Call
 * without app->mutex held (it takes the scheduler's radio control lock).
 */
typedef enum {
    SubGhzProfileSetOk,           // Accepted: the scheduler switches to it
    SubGhzProfileSetNoRadio,      // No internal Sub-GHz scanner (disabled, or source = External)
    SubGhzProfileSetBadFrequency, // No frequency of the request can be tuned by the radio
    SubGhzProfileSetNotReady,     // Profile is a placeholder / its mode is not implemented
} SubGhzProfileSetResult;

/**
 * @param profile             from subghz_profile_get(); must be static data
 * @param frequency_override  0 = the profile's own list; otherwise listen on
 *                            this single frequency with the profile's settings
 */
SubGhzProfileSetResult detection_scheduler_set_subghz_profile(
    DetectionScheduler* scheduler,
    const SubGhzProfile* profile,
    uint32_t frequency_override);

/** Back to default hopping. Safe to call when no profile is set. */
void detection_scheduler_clear_subghz_profile(DetectionScheduler* scheduler);

/** probe_type of the profile that is set, or FlockSubGhzProbeStop (0xFF) for none. */
uint8_t detection_scheduler_get_subghz_profile_type(DetectionScheduler* scheduler);

/**
 * Pause/resume specific scan types.
 * Pausing stops the scanner (if it is running) and keeps the scheduler thread
 * from restarting it until resumed. Resuming Sub-GHz restarts the internal
 * scanner only if the matching pause stopped it. Do not call these while
 * holding a lock that a scanner's detection callback takes (e.g. app->mutex).
 */
void detection_scheduler_pause_subghz(DetectionScheduler* scheduler, bool pause);
void detection_scheduler_pause_ble(DetectionScheduler* scheduler, bool pause);
void detection_scheduler_pause_wifi(DetectionScheduler* scheduler, bool pause);
void detection_scheduler_pause_ir(DetectionScheduler* scheduler, bool pause);

/**
 * Apply the user's per-scanner enable toggles at runtime. Disabling stops the
 * scanner; enabling lets the scheduler thread restart it. A scanner that was
 * disabled when the scheduler started is not allocated, so enabling it takes
 * effect after the app restarts. Same locking rules as the pause API.
 */
void detection_scheduler_set_user_enabled(
    DetectionScheduler* scheduler,
    bool subghz,
    bool ble,
    bool wifi,
    bool ir);

/**
 * Set external radio manager (for WiFi/external Sub-GHz/external BLE).
 * Must be called before start() if using external radios.
 */
void detection_scheduler_set_external_radio(
    DetectionScheduler* scheduler,
    ExternalRadioManager* radio_manager);

/**
 * Check if external radio is available.
 */
bool detection_scheduler_has_external_radio(DetectionScheduler* scheduler);

/**
 * Get external radio capabilities.
 */
uint32_t detection_scheduler_get_external_capabilities(DetectionScheduler* scheduler);

/**
 * Update radio source settings at runtime.
 */
void detection_scheduler_set_radio_sources(
    DetectionScheduler* scheduler,
    const RadioSourceSettings* settings);

/**
 * Get current radio source settings.
 */
void detection_scheduler_get_radio_sources(
    DetectionScheduler* scheduler,
    RadioSourceSettings* settings);

/**
 * Get radio source mode name.
 */
const char* detection_scheduler_get_source_name(RadioSourceMode mode);

/**
 * Deprecated no-op, kept so existing callers build. The scheduler no longer
 * pauses BT Serial: the internal BLE scan it was paused for cannot receive
 * advertisements (see scanners/ble/ble_scanner.c).
 */
void detection_scheduler_set_bt_serial(
    DetectionScheduler* scheduler,
    struct FlockBtSerial* bt_serial);

/**
 * Check if BLE scanning is available: true only when a connected external
 * radio reports EXT_RADIO_CAP_BLE_SCAN. The Flipper's own radio cannot scan.
 */
bool detection_scheduler_can_ble_scan(DetectionScheduler* scheduler);
