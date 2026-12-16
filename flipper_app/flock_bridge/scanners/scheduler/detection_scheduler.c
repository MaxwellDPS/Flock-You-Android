/**
 * Detection Scheduler
 *
 * Public API for the multi-scanner detection scheduler.
 * Coordinates Sub-GHz, BLE, WiFi, IR, and NFC scanning.
 */

#include "sched_internal.h"
#include "../../helpers/external_radio.h"
#include <string.h>
#include <stdlib.h>

#define TAG "DetectionScheduler"

// ============================================================================
// Allocation and Configuration
// ============================================================================

DetectionScheduler* detection_scheduler_alloc(void) {
    DetectionScheduler* scheduler = malloc(sizeof(DetectionScheduler));
    if (!scheduler) return NULL;

    memset(scheduler, 0, sizeof(DetectionScheduler));

    scheduler->mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    scheduler->radio_ctl_mutex = furi_mutex_alloc(FuriMutexTypeNormal);

    // Default configuration - all scanners disabled by default
    // The app must explicitly enable scanners via detection_scheduler_configure()
    scheduler->config.enable_subghz = false;
    scheduler->config.enable_ble = false;
    scheduler->config.enable_wifi = false;
    scheduler->config.enable_ir = false;
    scheduler->config.enable_nfc = false;
    scheduler->config.subghz_hop_interval_ms = SUBGHZ_HOP_INTERVAL_MS;
    scheduler->config.subghz_continuous = true;
    scheduler->config.ble_scan_duration_ms = BLE_SCAN_DURATION_MS;
    scheduler->config.ble_scan_interval_ms = BLE_SCAN_INTERVAL_MS;
    scheduler->config.ble_detect_trackers = true;
    scheduler->config.wifi_scan_interval_ms = 10000;
    scheduler->config.wifi_channel = 0;
    scheduler->config.wifi_monitor_probes = true;
    scheduler->config.wifi_detect_deauths = true;

    // Default radio sources: Auto (Sub-GHz: internal, plus external when
    // available; BLE: external, the only source there is)
    scheduler->config.radio_sources.subghz_source = RadioSourceAuto;
    scheduler->config.radio_sources.ble_source = RadioSourceAuto;
    scheduler->config.radio_sources.wifi_source = RadioSourceExternal;

    FURI_LOG_I(TAG, "Detection scheduler allocated (scanners deferred)");
    return scheduler;
}

void detection_scheduler_free(DetectionScheduler* scheduler) {
    if (!scheduler) return;

    detection_scheduler_stop(scheduler);

    if (scheduler->subghz_internal) subghz_scanner_free(scheduler->subghz_internal);
    if (scheduler->ble_internal) ble_scanner_free(scheduler->ble_internal);
    if (scheduler->ir) ir_scanner_free(scheduler->ir);
    if (scheduler->nfc) flock_nfc_scanner_free(scheduler->nfc);
    if (scheduler->wifi) wifi_scanner_free(scheduler->wifi);
    // After the Sub-GHz scanner: its worker held a pointer to the detector
    if (scheduler->subghz_activity) subghz_activity_free(scheduler->subghz_activity);
    if (scheduler->mutex) furi_mutex_free(scheduler->mutex);
    if (scheduler->radio_ctl_mutex) furi_mutex_free(scheduler->radio_ctl_mutex);

    free(scheduler);
    FURI_LOG_I(TAG, "Detection scheduler freed");
}

void detection_scheduler_configure(
    DetectionScheduler* scheduler,
    const SchedulerConfig* config) {

    if (!scheduler || !config) return;

    FURI_LOG_I(TAG, "Configure: enable_subghz=%d (before=%d)",
        config->enable_subghz, scheduler->config.enable_subghz);

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    memcpy(&scheduler->config, config, sizeof(SchedulerConfig));
    furi_mutex_release(scheduler->mutex);

    FURI_LOG_I(TAG, "Configure complete: enable_subghz=%d", scheduler->config.enable_subghz);
}

// ============================================================================
// External Radio Management
// ============================================================================

void detection_scheduler_set_external_radio(
    DetectionScheduler* scheduler,
    ExternalRadioManager* radio_manager) {

    if (!scheduler) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);

    scheduler->external_radio = radio_manager;

    // The radio is normally still connecting at this point (it is started after
    // this call), so the WiFi scanner is created lazily by the scheduler thread
    // once the radio reports EXT_RADIO_CAP_WIFI_SCAN.

    furi_mutex_release(scheduler->mutex);

    // Route asynchronous frames (BLE devices, WiFi networks...) to our scanners.
    if (radio_manager) {
        external_radio_set_data_callback(
            radio_manager, scheduler_external_radio_callback, scheduler);
    }
}

bool detection_scheduler_has_external_radio(DetectionScheduler* scheduler) {
    if (!scheduler || !scheduler->external_radio) return false;
    return external_radio_is_connected(scheduler->external_radio);
}

uint32_t detection_scheduler_get_external_capabilities(DetectionScheduler* scheduler) {
    if (!scheduler || !scheduler->external_radio) return 0;
    return external_radio_get_capabilities(scheduler->external_radio);
}

// ============================================================================
// Scanner Allocation (on-demand)
// ============================================================================

static void allocate_scanners_on_demand(DetectionScheduler* scheduler) {
    // SubGHz scanner
    if (scheduler->config.enable_subghz && !scheduler->subghz_internal) {
        scheduler->subghz_internal = subghz_scanner_alloc();
        if (scheduler->subghz_internal) {
            SubGhzScannerConfig subghz_config = {
                .detect_replays = true,
                .detect_jamming = true,
                .rssi_threshold = -90,
                .callback = scheduler_subghz_callback_impl,
                .decoded_callback = scheduler_subghz_decoded_callback_impl,
                .callback_context = scheduler,
            };
            subghz_scanner_configure(scheduler->subghz_internal, &subghz_config);
            FURI_LOG_I(TAG, "SubGHz scanner allocated (on-demand)");
        } else {
            FURI_LOG_E(TAG, "Failed to allocate SubGHz scanner");
        }
    }

    // BLE scanner
    if (scheduler->config.enable_ble && !scheduler->ble_internal) {
        scheduler->ble_internal = ble_scanner_alloc();
        if (scheduler->ble_internal) {
            BleScannerConfig ble_config = {
                .detect_trackers = true,
                .detect_spam = true,
                .detect_following = true,
                .rssi_threshold = -85,
                .scan_duration_ms = BLE_SCAN_DURATION_MS,
                .callback = scheduler_ble_callback_impl,
                .callback_context = scheduler,
            };
            ble_scanner_configure(scheduler->ble_internal, &ble_config);
            FURI_LOG_I(TAG, "BLE advertisement analyser allocated (fed by the external radio)");
        } else {
            FURI_LOG_E(TAG, "Failed to allocate BLE scanner");
        }
    }

    // IR scanner
    if (scheduler->config.enable_ir && !scheduler->ir) {
        scheduler->ir = ir_scanner_alloc();
        if (scheduler->ir) {
            IrScannerConfig ir_config = {
                .detect_brute_force = true,
                .detect_replay = true,
                .brute_force_threshold = 20,
                .replay_window_ms = 5000,
                .callback = scheduler_ir_callback_impl,
                .callback_context = scheduler,
            };
            ir_scanner_configure(scheduler->ir, &ir_config);
            FURI_LOG_I(TAG, "IR scanner allocated (on-demand)");
        } else {
            FURI_LOG_E(TAG, "Failed to allocate IR scanner");
        }
    }

    // NFC scanner
    if (scheduler->config.enable_nfc && !scheduler->nfc) {
        scheduler->nfc = flock_nfc_scanner_alloc();
        if (scheduler->nfc) {
            FlockNfcScannerConfig nfc_config = {
                .detect_cards = true,
                .detect_tags = true,
                .detect_phones = true,
                .continuous_poll = true,
                .callback = scheduler_nfc_callback_impl,
                .callback_context = scheduler,
            };
            flock_nfc_scanner_configure(scheduler->nfc, &nfc_config);
            FURI_LOG_I(TAG, "NFC scanner allocated (on-demand)");
        } else {
            FURI_LOG_E(TAG, "Failed to allocate NFC scanner");
        }
    }
}

// ============================================================================
// Start/Stop
// ============================================================================

bool detection_scheduler_start(DetectionScheduler* scheduler) {
    if (!scheduler || scheduler->running) return false;

    FURI_LOG_I(TAG, "Starting detection scheduler");

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);

    allocate_scanners_on_demand(scheduler);

    scheduler->running = true;
    scheduler->should_stop = false;
    scheduler->start_time = furi_get_tick();
    scheduler->subghz_frequency_index = 0;

    scheduler->scheduler_thread = furi_thread_alloc_ex(
        "DetectionScheduler", 3072, scheduler_thread_func, scheduler);  // NFC card reads and their report chain run on this thread
    furi_thread_start(scheduler->scheduler_thread);

    furi_mutex_release(scheduler->mutex);

    FURI_LOG_I(TAG, "Detection scheduler started");
    return true;
}

void detection_scheduler_stop(DetectionScheduler* scheduler) {
    if (!scheduler || !scheduler->running) return;

    FURI_LOG_I(TAG, "Stopping detection scheduler");

    scheduler->should_stop = true;

    if (scheduler->scheduler_thread) {
        furi_thread_join(scheduler->scheduler_thread);
        furi_thread_free(scheduler->scheduler_thread);
        scheduler->scheduler_thread = NULL;
    }

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->running = false;
    furi_mutex_release(scheduler->mutex);

    FURI_LOG_I(TAG, "Detection scheduler stopped");
}

bool detection_scheduler_is_running(DetectionScheduler* scheduler) {
    if (!scheduler) return false;
    return scheduler->running;
}

// ============================================================================
// Statistics
// ============================================================================

void detection_scheduler_get_stats(
    DetectionScheduler* scheduler,
    SchedulerStats* stats) {

    if (!scheduler || !stats) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    memcpy(stats, &scheduler->stats, sizeof(SchedulerStats));
    furi_mutex_release(scheduler->mutex);
}

ScanSlotType detection_scheduler_get_current_slot(DetectionScheduler* scheduler) {
    if (!scheduler) return ScanSlotSubGhz;
    return scheduler->current_slot;
}

// ============================================================================
// Frequency Control
// ============================================================================

uint32_t detection_scheduler_get_current_frequency(DetectionScheduler* scheduler) {
    if (!scheduler) return 0;

    if (scheduler->subghz_internal) {
        return subghz_scanner_get_frequency(scheduler->subghz_internal);
    }

    return sched_subghz_freq_at(scheduler, scheduler->subghz_frequency_index);
}

void detection_scheduler_set_frequency(
    DetectionScheduler* scheduler,
    uint32_t frequency) {

    if (!scheduler) return;

    if (scheduler->subghz_internal) {
        subghz_scanner_set_frequency(scheduler->subghz_internal, frequency);
    }

    if (scheduler->external_radio && external_radio_is_connected(scheduler->external_radio)) {
        uint8_t freq_cmd[4];
        freq_cmd[0] = (frequency >> 24) & 0xFF;
        freq_cmd[1] = (frequency >> 16) & 0xFF;
        freq_cmd[2] = (frequency >> 8) & 0xFF;
        freq_cmd[3] = frequency & 0xFF;
        external_radio_send_command(
            scheduler->external_radio,
            ExtRadioCmdSubGhzSetFreq,
            freq_cmd, 4);
    }

    for (size_t i = 0; i < SUBGHZ_FREQUENCY_COUNT; i++) {
        if (SUBGHZ_FREQUENCIES[i] == frequency) {
            scheduler->subghz_frequency_index = i;
            break;
        }
    }
}

// ============================================================================
// Pause/Resume
// ============================================================================

// Locking: the paused flag is updated under scheduler->mutex, but scanners are
// started/stopped OUTSIDE it (under radio_ctl_mutex only). A scanner's worker
// thread reports detections through callbacks that take scheduler->mutex, so
// stopping (joining) it while holding scheduler->mutex would deadlock.

void detection_scheduler_pause_subghz(DetectionScheduler* scheduler, bool pause) {
    if (!scheduler) return;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    bool was_paused = scheduler->subghz_paused;
    scheduler->subghz_paused = pause;
    furi_mutex_release(scheduler->mutex);

    if (pause) {
        if (!was_paused) {
            scheduler->subghz_stopped_by_pause = false;
            // Decide from the scanner's real running state, not from settings
            if (scheduler->subghz_internal && subghz_scanner_is_running(scheduler->subghz_internal)) {
                subghz_scanner_stop(scheduler->subghz_internal);
                scheduler->subghz_stopped_by_pause = true;
            }
        }
        // Park the external CC1101 only if the scheduler put it into RX
        if (scheduler->ext_subghz_rx_active) {
            if (scheduler->external_radio && external_radio_is_connected(scheduler->external_radio)) {
                external_radio_send_command(scheduler->external_radio, ExtRadioCmdSubGhzRxStop, NULL, 0);
            }
            scheduler->ext_subghz_rx_active = false;
        }
    } else if (was_paused && !scheduler->should_stop) {
        furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
        bool user_disabled = scheduler->user_disabled_subghz;
        furi_mutex_release(scheduler->mutex);

        if (scheduler->subghz_stopped_by_pause && !user_disabled && scheduler->subghz_internal &&
            !subghz_scanner_is_running(scheduler->subghz_internal)) {
            uint32_t freq = sched_subghz_freq_at(scheduler, scheduler->subghz_frequency_index);
            subghz_scanner_start(scheduler->subghz_internal, freq);
            // A listener profile reopens its activity window on the scheduler thread
            if (scheduler->subghz_profile) scheduler->subghz_profile_dirty = true;
        }
        scheduler->subghz_stopped_by_pause = false;

        // Resume external RX only when the external source is in use (never
        // when the source is Internal). The scheduler thread would do this
        // within a second anyway; doing it here avoids the gap.
        if (scheduler->ext_subghz_selected && !user_disabled && !scheduler->ext_subghz_rx_active &&
            scheduler->external_radio && external_radio_is_connected(scheduler->external_radio)) {
            uint32_t freq = sched_subghz_freq_at(scheduler, scheduler->subghz_frequency_index);
            uint8_t freq_cmd[4] = {
                (freq >> 24) & 0xFF, (freq >> 16) & 0xFF, (freq >> 8) & 0xFF, freq & 0xFF};
            external_radio_send_command(
                scheduler->external_radio, ExtRadioCmdSubGhzSetFreq, freq_cmd, 4);
            if (external_radio_send_command(
                    scheduler->external_radio, ExtRadioCmdSubGhzRxStart, NULL, 0)) {
                scheduler->ext_subghz_rx_active = true;
                scheduler->ext_subghz_rx_started_at = furi_get_tick();
            }
        }
    } else if (was_paused) {
        // Scheduler is shutting down: nothing is restarted
        scheduler->subghz_stopped_by_pause = false;
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);
}

void detection_scheduler_pause_ble(DetectionScheduler* scheduler, bool pause) {
    if (!scheduler) return;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->ble_paused = pause;
    furi_mutex_release(scheduler->mutex);

    // There is no internal BLE scan to stop (see ble_scanner.c)
    if (pause) {
        if (scheduler->external_radio && external_radio_is_connected(scheduler->external_radio)) {
            external_radio_send_command(scheduler->external_radio, ExtRadioCmdBleScanStop, NULL, 0);
        }
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);
}

void detection_scheduler_pause_wifi(DetectionScheduler* scheduler, bool pause) {
    if (!scheduler) return;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->wifi_paused = pause;
    furi_mutex_release(scheduler->mutex);

    // On resume the scheduler thread restarts the WiFi scanner when the
    // external radio is available (see sched_update_wifi in sched_thread.c).
    if (pause && scheduler->wifi && wifi_scanner_is_running(scheduler->wifi)) {
        wifi_scanner_stop(scheduler->wifi);
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);
}

void detection_scheduler_pause_ir(DetectionScheduler* scheduler, bool pause) {
    if (!scheduler) return;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->ir_paused = pause;
    furi_mutex_release(scheduler->mutex);

    // On resume the scheduler thread restarts IR (continuous or burst mode).
    if (pause && scheduler->ir && ir_scanner_is_running(scheduler->ir)) {
        ir_scanner_stop(scheduler->ir);
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);
}

void detection_scheduler_set_user_enabled(
    DetectionScheduler* scheduler,
    bool subghz,
    bool ble,
    bool wifi,
    bool ir) {

    if (!scheduler) return;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->user_disabled_subghz = !subghz;
    scheduler->user_disabled_ble = !ble;
    scheduler->user_disabled_wifi = !wifi;
    scheduler->user_disabled_ir = !ir;
    furi_mutex_release(scheduler->mutex);

    // Stop disabled scanners now (outside scheduler->mutex, see pause_subghz)
    if (!subghz && scheduler->subghz_internal && subghz_scanner_is_running(scheduler->subghz_internal)) {
        subghz_scanner_stop(scheduler->subghz_internal);
    }
    if (!wifi && scheduler->wifi && wifi_scanner_is_running(scheduler->wifi)) {
        wifi_scanner_stop(scheduler->wifi);
    }
    if (!ir && scheduler->ir && ir_scanner_is_running(scheduler->ir)) {
        ir_scanner_stop(scheduler->ir);
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);

    FURI_LOG_I(TAG, "User enables applied: subghz=%d ble=%d wifi=%d ir=%d", subghz, ble, wifi, ir);
}

// ============================================================================
// Sub-GHz Listener Profile
// ============================================================================
// Only the request is recorded here (under radio_ctl_mutex); the scheduler
// thread applies it (sched_apply_subghz_profile in sched_thread.c), so every
// radio operation stays on that thread.

SubGhzProfileSetResult detection_scheduler_set_subghz_profile(
    DetectionScheduler* scheduler,
    const SubGhzProfile* profile,
    uint32_t frequency_override) {

    if (!scheduler || !profile) return SubGhzProfileSetNotReady;

    // A placeholder profile has no frequencies; an override supplies one
    if (frequency_override == 0 && !subghz_profile_is_ready(profile)) {
        return SubGhzProfileSetNotReady;
    }
    if (profile->mode == SubGhzProfileModeActivity && !subghz_activity_is_implemented()) {
        return SubGhzProfileSetNotReady;
    }

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    bool user_disabled = scheduler->user_disabled_subghz;
    bool internal_selected = scheduler->config.radio_sources.subghz_source != RadioSourceExternal;
    furi_mutex_release(scheduler->mutex);

    SubGhzScanner* scanner = scheduler->subghz_internal;
    if (!scheduler->running || !scheduler->config.enable_subghz || user_disabled ||
        !internal_selected || !scanner) {
        return SubGhzProfileSetNoRadio;
    }

    // At least one frequency must be tunable
    bool tunable = false;
    if (frequency_override != 0) {
        tunable = subghz_profile_frequency_supported(frequency_override) &&
                  subghz_scanner_frequency_allowed(scanner, frequency_override);
    } else {
        for (uint8_t i = 0; i < profile->frequency_count && !tunable; i++) {
            tunable = subghz_profile_frequency_supported(profile->frequencies[i]) &&
                      subghz_scanner_frequency_allowed(scanner, profile->frequencies[i]);
        }
    }
    if (!tunable) return SubGhzProfileSetBadFrequency;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    if (profile->mode == SubGhzProfileModeActivity && !scheduler->subghz_activity) {
        scheduler->subghz_activity = subghz_activity_alloc();
        if (!scheduler->subghz_activity) {
            furi_mutex_release(scheduler->radio_ctl_mutex);
            FURI_LOG_E(TAG, "No memory for the Sub-GHz activity detector");
            return SubGhzProfileSetNoRadio;
        }
    }

    if (frequency_override != 0) {
        // Own copy with a single-frequency list
        scheduler->subghz_profile_storage = *profile;
        scheduler->subghz_profile_override_freq = frequency_override;
        scheduler->subghz_profile_storage.frequencies = &scheduler->subghz_profile_override_freq;
        scheduler->subghz_profile_storage.frequency_count = 1;
        scheduler->subghz_profile = &scheduler->subghz_profile_storage;
    } else {
        scheduler->subghz_profile = profile;
    }
    scheduler->subghz_frequency_index = 0;
    scheduler->subghz_profile_dirty = true;

    furi_mutex_release(scheduler->radio_ctl_mutex);

    FURI_LOG_I(TAG, "Sub-GHz profile set: %s (type %u, %s, override %lu Hz)",
        profile->name ? profile->name : "?", profile->probe_type,
        profile->mode == SubGhzProfileModeActivity ? "activity" : "decode",
        frequency_override);
    return SubGhzProfileSetOk;
}

void detection_scheduler_clear_subghz_profile(DetectionScheduler* scheduler) {
    if (!scheduler) return;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
    if (scheduler->subghz_profile) {
        scheduler->subghz_profile = NULL;
        scheduler->subghz_frequency_index = 0;
        scheduler->subghz_profile_dirty = true;
        FURI_LOG_I(TAG, "Sub-GHz profile cleared: default hopping");
    }
    furi_mutex_release(scheduler->radio_ctl_mutex);
}

uint8_t detection_scheduler_get_subghz_profile_type(DetectionScheduler* scheduler) {
    if (!scheduler) return FlockSubGhzProbeStop;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
    uint8_t type = scheduler->subghz_profile ?
        scheduler->subghz_profile->probe_type : (uint8_t)FlockSubGhzProbeStop;
    furi_mutex_release(scheduler->radio_ctl_mutex);
    return type;
}

// ============================================================================
// Radio Source Settings
// ============================================================================

void detection_scheduler_set_radio_sources(
    DetectionScheduler* scheduler,
    const RadioSourceSettings* settings) {

    if (!scheduler || !settings) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    memcpy(&scheduler->config.radio_sources, settings, sizeof(RadioSourceSettings));
    furi_mutex_release(scheduler->mutex);

    FURI_LOG_I(TAG, "Radio sources updated: SubGHz=%d, BLE=%d, WiFi=%d",
        settings->subghz_source, settings->ble_source, settings->wifi_source);
}

void detection_scheduler_get_radio_sources(
    DetectionScheduler* scheduler,
    RadioSourceSettings* settings) {

    if (!scheduler || !settings) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    memcpy(settings, &scheduler->config.radio_sources, sizeof(RadioSourceSettings));
    furi_mutex_release(scheduler->mutex);
}

const char* detection_scheduler_get_source_name(RadioSourceMode mode) {
    switch (mode) {
    case RadioSourceAuto: return "Auto";
    case RadioSourceInternal: return "Internal";
    case RadioSourceExternal: return "External";
    case RadioSourceBoth: return "Both";
    default: return "Unknown";
    }
}

// ============================================================================
// BT Serial Integration
// ============================================================================

void detection_scheduler_set_bt_serial(
    DetectionScheduler* scheduler,
    FlockBtSerial* bt_serial) {

    // Kept for callers; intentionally does nothing. The scheduler used to
    // pause BT Serial (dropping the phone link) around an internal BLE scan.
    // That scan cannot receive advertisements (see ble_scanner.c), so the
    // scheduler never touches the phone link any more.
    UNUSED(scheduler);
    UNUSED(bt_serial);
}

bool detection_scheduler_can_ble_scan(DetectionScheduler* scheduler) {
    if (!scheduler) return false;

    // BLE advertisements can only come from an external radio that reports
    // EXT_RADIO_CAP_BLE_SCAN; the Flipper's own radio cannot scan.
    bool ext_available = scheduler->external_radio &&
                         external_radio_is_connected(scheduler->external_radio);
    uint32_t ext_caps = ext_available ?
        external_radio_get_capabilities(scheduler->external_radio) : 0;

    return (ext_caps & EXT_RADIO_CAP_BLE_SCAN) != 0;
}
