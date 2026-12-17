/**
 * Scheduler Internal Header
 *
 * Internal structures and declarations for the detection scheduler.
 * Not part of the public API.
 */

#pragma once

#include "detection_scheduler.h"
#include "../subghz/subghz_scanner.h"
#include "../subghz/subghz_profiles.h"
#include "../subghz/subghz_activity.h"
#include "../ble/ble_scanner.h"
#include "../ir/ir_scanner.h"
#include "../nfc/nfc_scanner.h"
#include "../wifi/wifi_scanner.h"
#include <furi.h>

// A Sub-GHz hop may be deferred while a frame is being received or a strong
// carrier is being timed for jamming detection (both bounded by the scanner).
// Independent of those, the scheduler never stays longer than the hop interval
// plus this on one frequency.
#define SUBGHZ_MAX_HOP_DEFER_MS 3000

// The external CC1101 is told to (re)enter RX when the scheduler starts using
// it and after a reconnect. An ESP32 that reboots faster than the link
// supervision notices comes back with RX off, so RX start is also repeated at
// this interval.
#define EXT_SUBGHZ_RX_REASSERT_MS 30000

// Undecoded captures from the external CC1101 on one frequency are forwarded
// at most once per this interval (a busy channel fills the FIFO continuously).
#define EXT_SUBGHZ_REPORT_MIN_INTERVAL_MS 250

// Memory cleanup interval - increased from 10s to 60s
// 10s was too aggressive and interrupted active signal reception by recreating the receiver
// 60s provides periodic cleanup without significantly impacting detection rates
#define MEMORY_CLEANUP_INTERVAL_MS 60000

// ============================================================================
// Scheduler Structure (internal definition)
// ============================================================================

struct DetectionScheduler {
    SchedulerConfig config;
    SchedulerStats stats;

    // Internal scanners (Flipper's built-in radios)
    SubGhzScanner* subghz_internal;
    BleScanner* ble_internal;
    IrScanner* ir;
    FlockNfcScanner* nfc;

    // External radio manager
    ExternalRadioManager* external_radio;

    // External scanners (via ESP32/CC1101/nRF24)
    WifiScanner* wifi;

    // Active scanner pointers (point to whichever is in use)
    SubGhzScanner* subghz_active;
    BleScanner* ble_active;

    // State
    bool running;
    ScanSlotType current_slot;
    uint8_t subghz_frequency_index;
    uint32_t last_ble_scan;
    uint32_t last_wifi_scan;
    uint32_t start_time;
    // An external BLE burst (8 s on the ESP32) is running: set when the start
    // command is sent, cleared by RESP_BLE_SCAN_DONE (sched_callbacks.c).
    volatile bool ext_ble_burst_running;

    // Thread
    FuriThread* scheduler_thread;
    FuriMutex* mutex;
    volatile bool should_stop;

    // Pause flags (read/written under mutex)
    bool subghz_paused;
    bool ble_paused;
    bool wifi_paused;
    bool ir_paused;

    // User enable toggles from the Flipper Settings scene (under mutex).
    // Kept separate from the pause flags so a probe's park/unpark cannot
    // re-enable a scanner the user switched off.
    bool user_disabled_subghz;
    bool user_disabled_ble;
    bool user_disabled_wifi;
    bool user_disabled_ir;

    // Serialises scanner start/stop between the scheduler thread and the
    // pause_* API (e.g. a probe parking the CC1101). Never take this while
    // holding `mutex`; scanner worker callbacks take `mutex`, so `mutex` must
    // not be held across a scanner stop (which joins the worker).
    FuriMutex* radio_ctl_mutex;
    bool subghz_stopped_by_pause;  // radio_ctl_mutex

    // External CC1101 (ESP32) Sub-GHz receive state (radio_ctl_mutex)
    bool ext_subghz_selected;      // Sub-GHz enabled and the external source is in use
    bool ext_subghz_rx_active;     // RX start was sent and not stopped since
    uint32_t ext_subghz_rx_started_at;

    // Sub-GHz listener profile (radio_ctl_mutex). NULL = default hopping.
    // Points at the static profile table, or at subghz_profile_storage when
    // the phone asked for one specific frequency.
    const SubGhzProfile* subghz_profile;
    SubGhzProfile subghz_profile_storage;
    uint32_t subghz_profile_override_freq;
    // Set when the profile changed; the scheduler thread then loads the preset,
    // retunes and (activity mode) opens the first window.
    bool subghz_profile_dirty;
    // Activity detector, allocated with the first activity profile and kept
    // until the scheduler is freed (the scanner worker holds a pointer to it).
    SubGhzActivity* subghz_activity;

    // Throttle for external raw captures (external radio worker thread only)
    uint32_t ext_subghz_last_report_time;
    uint32_t ext_subghz_last_report_freq;
};

// ============================================================================
// Sub-GHz hop list
// ============================================================================
// The list the scheduler hops: the profile's while one is set, otherwise the
// default table. Callers hold radio_ctl_mutex, or only read for status.

static inline size_t sched_subghz_freq_count(const DetectionScheduler* scheduler) {
    const SubGhzProfile* profile = scheduler->subghz_profile;
    return (profile && profile->frequency_count > 0) ?
        profile->frequency_count : SUBGHZ_FREQUENCY_COUNT;
}

static inline uint32_t sched_subghz_freq_at(const DetectionScheduler* scheduler, size_t index) {
    const SubGhzProfile* profile = scheduler->subghz_profile;
    if (profile && profile->frequency_count > 0) {
        return profile->frequencies[index % profile->frequency_count];
    }
    return SUBGHZ_FREQUENCIES[index % SUBGHZ_FREQUENCY_COUNT];
}

// ============================================================================
// Internal Callback Declarations
// ============================================================================

void scheduler_subghz_callback_impl(
    const FlockSubGhzDetection* detection,
    SubGhzSignalType signal_type,
    const FlockSubGhzIdentity* identity,
    void* context);

void scheduler_subghz_decoded_callback_impl(
    const FlockSubGhzDetection* detection,
    const char* decoded_text,
    void* context);

void scheduler_ble_callback_impl(
    const BleDeviceExtended* device,
    void* context);

bool scheduler_wifi_callback_impl(
    const WifiNetworkExtended* network,
    void* context);

void scheduler_wifi_deauth_callback_impl(
    const WifiDeauthDetection* deauth,
    void* context);

void scheduler_ir_callback_impl(
    const FlockIrDetection* detection,
    IrSignalType signal_type,
    void* context);

void scheduler_nfc_callback_impl(
    const FlockNfcDetectionExtended* detection,
    void* context);

// ============================================================================
// Internal Helper Declarations
// ============================================================================

bool should_use_internal(RadioSourceMode mode, bool external_available);
bool should_use_external(RadioSourceMode mode, bool external_available);

// Scheduler thread function
int32_t scheduler_thread_func(void* context);

// ============================================================================
// External Radio Data Callback
// ============================================================================
// Routes external radio responses to the appropriate scanner

void scheduler_external_radio_callback(
    uint8_t cmd,
    const uint8_t* data,
    size_t len,
    void* context);
