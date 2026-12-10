/**
 * Scheduler Thread
 *
 * Main scheduler thread loop that orchestrates all RF scanning.
 */

#include "sched_internal.h"
#include "../../helpers/external_radio.h"
#include <string.h>

#define TAG "SchedThread"

// ============================================================================
// Radio Source Selection Helpers
// ============================================================================

bool should_use_internal(RadioSourceMode mode, bool external_available) {
    switch (mode) {
    case RadioSourceAuto:
        return !external_available;
    case RadioSourceInternal:
        return true;
    case RadioSourceExternal:
        return false;
    case RadioSourceBoth:
        return true;
    default:
        return true;
    }
}

bool should_use_external(RadioSourceMode mode, bool external_available) {
    if (!external_available) return false;

    switch (mode) {
    case RadioSourceAuto:
        return true;
    case RadioSourceInternal:
        return false;
    case RadioSourceExternal:
        return true;
    case RadioSourceBoth:
        return true;
    default:
        return false;
    }
}

// ============================================================================
// Radio source evaluation
// ============================================================================
// The external radio is still connecting when the scheduler thread starts, and
// it can connect, disconnect or reconnect at any time, so the sources are
// re-evaluated periodically from the loop rather than once at thread start.

typedef struct {
    bool ext_available;
    uint32_t ext_caps;
    bool use_internal_subghz;
    bool use_external_subghz;
    bool use_internal_ble;
    bool use_external_ble;
    bool use_wifi;
} SchedSources;

#define SCHED_SOURCE_CHECK_INTERVAL_MS 1000

static void sched_eval_sources(DetectionScheduler* scheduler, SchedSources* src) {
    src->ext_available = scheduler->external_radio &&
                         external_radio_is_connected(scheduler->external_radio);
    src->ext_caps = src->ext_available ?
        external_radio_get_capabilities(scheduler->external_radio) : 0;

    bool ext_subghz_available = (src->ext_caps & EXT_RADIO_CAP_SUBGHZ_RX) != 0;
    bool ext_ble_available = (src->ext_caps & EXT_RADIO_CAP_BLE_SCAN) != 0;
    bool ext_wifi_available = (src->ext_caps & EXT_RADIO_CAP_WIFI_SCAN) != 0;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    RadioSourceSettings sources = scheduler->config.radio_sources;
    furi_mutex_release(scheduler->mutex);

    src->use_internal_subghz = should_use_internal(sources.subghz_source, ext_subghz_available);
    src->use_external_subghz = should_use_external(sources.subghz_source, ext_subghz_available);
    src->use_internal_ble = should_use_internal(sources.ble_source, ext_ble_available);
    src->use_external_ble = should_use_external(sources.ble_source, ext_ble_available);
    src->use_wifi = ext_wifi_available && (sources.wifi_source != RadioSourceInternal);

    // Update stats with active sources
    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->stats.using_internal_subghz = src->use_internal_subghz;
    scheduler->stats.using_external_subghz = src->use_external_subghz;
    scheduler->stats.using_internal_ble = src->use_internal_ble;
    scheduler->stats.using_external_ble = src->use_external_ble;
    scheduler->stats.using_external_wifi = src->use_wifi;
    furi_mutex_release(scheduler->mutex);
}

// Create the WiFi scanner once the ESP32 reports WiFi capability, and start or
// stop it as the radio comes and goes. Called from the scheduler thread only.
static void sched_update_wifi(DetectionScheduler* scheduler, const SchedSources* src) {
    if (!scheduler->config.enable_wifi || !scheduler->external_radio) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    bool user_disabled = scheduler->user_disabled_wifi;
    furi_mutex_release(scheduler->mutex);

    if (!scheduler->wifi && !user_disabled && (src->ext_caps & EXT_RADIO_CAP_WIFI_SCAN)) {
        WifiScanner* wifi = wifi_scanner_alloc(scheduler->external_radio);
        if (wifi) {
            furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
            scheduler->wifi = wifi;
            furi_mutex_release(scheduler->mutex);
            FURI_LOG_I(TAG, "WiFi scanner created (external ESP32 detected)");
        }
    }
    if (!scheduler->wifi) return;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    bool wifi_paused = scheduler->wifi_paused || scheduler->user_disabled_wifi;
    furi_mutex_release(scheduler->mutex);

    bool running = wifi_scanner_is_running(scheduler->wifi);
    if (src->use_wifi && !wifi_paused && !running) {
        WifiScannerConfig wifi_config = {
            .scan_mode = WifiScanModeActive,
            .detect_hidden = true,
            .monitor_probes = scheduler->config.wifi_monitor_probes,
            .detect_deauths = scheduler->config.wifi_detect_deauths,
            .channel = scheduler->config.wifi_channel,
            .dwell_time_ms = 100,
            .rssi_threshold = -90,
            .network_callback = scheduler_wifi_callback_impl,
            .deauth_callback = scheduler_wifi_deauth_callback_impl,
            .callback_context = scheduler,
        };
        wifi_scanner_configure(scheduler->wifi, &wifi_config);
        if (wifi_scanner_start(scheduler->wifi)) {
            FURI_LOG_I(TAG, "WiFi scanner started (external ESP32)");
        }
    } else if (running && (!src->use_wifi || wifi_paused)) {
        FURI_LOG_I(TAG, "External WiFi unavailable or disabled - stopping WiFi scanner");
        wifi_scanner_stop(scheduler->wifi);
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);
}

// ============================================================================
// Scheduler Thread - Main Loop
// ============================================================================

int32_t scheduler_thread_func(void* context) {
    DetectionScheduler* scheduler = context;

    FURI_LOG_I(TAG, "Detection scheduler started");

    uint32_t last_frequency_hop = 0;
    uint32_t last_ble_scan = 0;
    uint32_t last_wifi_scan = 0;
    uint32_t last_ir_scan = 0;
    uint32_t last_memory_cleanup = 0;
    uint32_t last_status_log = 0;
    uint32_t last_scan_status_send = 0;
    uint32_t last_source_check = furi_get_tick();
    uint32_t hop_count = 0;

    // Determine which radios to use based on settings (re-evaluated in the loop)
    SchedSources src;
    sched_eval_sources(scheduler, &src);

    bool use_internal_subghz = src.use_internal_subghz;
    bool use_external_subghz = src.use_external_subghz;
    bool use_internal_ble = src.use_internal_ble;
    bool use_external_ble = src.use_external_ble;
    bool use_wifi = src.use_wifi;

    FURI_LOG_I(TAG, "Radio sources: SubGHz(int:%d,ext:%d) BLE(int:%d,ext:%d) WiFi(ext:%d)",
        use_internal_subghz, use_external_subghz,
        use_internal_ble, use_external_ble, use_wifi);

    // Debug: log the conditions for starting Sub-GHz scanner
    FURI_LOG_I(TAG, "SubGHz start check: enable=%d, use_internal=%d, scanner=%p",
        scheduler->config.enable_subghz, use_internal_subghz, (void*)scheduler->subghz_internal);

    // Start passive scanners
    if (scheduler->config.enable_nfc && scheduler->nfc) {
        flock_nfc_scanner_start(scheduler->nfc);
        FURI_LOG_I(TAG, "NFC scanner started (passive)");
    }

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    bool init_ir_paused = scheduler->ir_paused || scheduler->user_disabled_ir;
    bool init_subghz_paused = scheduler->subghz_paused || scheduler->user_disabled_subghz;
    furi_mutex_release(scheduler->mutex);

    // IR Scanner Initialization
    // IR scanning conflicts with USB CDC dual mode due to DMA/timer resource sharing.
    // If USB CDC is active, IR runs in time-multiplexed burst mode (pause USB, scan, resume).
    // If USB CDC is not active (or we're on BT only), IR can run continuously.
    if (scheduler->config.enable_ir && scheduler->ir && !init_ir_paused) {
        bool usb_active = scheduler->usb_cdc && flock_usb_cdc_is_running(scheduler->usb_cdc);

        if (!usb_active) {
            // No USB CDC conflict - start IR scanner continuously
            if (ir_scanner_start(scheduler->ir)) {
                FURI_LOG_I(TAG, "IR scanner started (continuous mode - no USB CDC conflict)");
            } else {
                FURI_LOG_E(TAG, "Failed to start IR scanner");
            }
        } else {
            // USB CDC is active - IR will run in time-multiplexed burst mode
            FURI_LOG_I(TAG, "IR scanner will use time-multiplexed mode (USB CDC active)");
            FURI_LOG_I(TAG, "IR burst scan every %d ms for %d ms",
                IR_SCAN_INTERVAL_MS, IR_SCAN_DURATION_MS);
        }
    }

    // Start internal Sub-GHz - find first valid frequency for this region
    if (scheduler->config.enable_subghz && use_internal_subghz && scheduler->subghz_internal &&
        !init_subghz_paused) {
        bool started = false;

        // Try frequencies in order until we find one that's valid for this region
        for (size_t i = 0; i < SUBGHZ_FREQUENCY_COUNT && !started; i++) {
            uint32_t freq = SUBGHZ_FREQUENCIES[i];
            started = subghz_scanner_start(scheduler->subghz_internal, freq);
            if (started) {
                scheduler->subghz_active = scheduler->subghz_internal;
                scheduler->subghz_frequency_index = i;
                FURI_LOG_I(TAG, "Internal Sub-GHz scanner started at %lu Hz (index %zu)", freq, i);
            } else {
                FURI_LOG_W(TAG, "Frequency %lu Hz not valid for region, trying next...", freq);
            }
        }

        if (!started) {
            FURI_LOG_E(TAG, "FAILED to start Sub-GHz scanner - no valid frequencies!");
        }
    } else {
        FURI_LOG_W(TAG, "SubGHz start SKIPPED: enable=%d, use_internal=%d, scanner=%p",
            scheduler->config.enable_subghz, use_internal_subghz, (void*)scheduler->subghz_internal);
    }
    furi_mutex_release(scheduler->radio_ctl_mutex);

    // Start WiFi scanner if available (normally the ESP32 is still connecting
    // here; sched_update_wifi runs again from the loop once it connects)
    sched_update_wifi(scheduler, &src);

    while (!scheduler->should_stop) {
        uint32_t now = furi_get_tick();

        // Re-evaluate external radio availability/capabilities
        if ((now - last_source_check) >= SCHED_SOURCE_CHECK_INTERVAL_MS) {
            last_source_check = now;
            sched_eval_sources(scheduler, &src);

            if (src.use_internal_subghz != use_internal_subghz ||
                src.use_external_subghz != use_external_subghz ||
                src.use_internal_ble != use_internal_ble ||
                src.use_external_ble != use_external_ble ||
                src.use_wifi != use_wifi) {
                FURI_LOG_I(TAG, "Radio sources changed: SubGHz(int:%d,ext:%d) BLE(int:%d,ext:%d) WiFi(ext:%d)",
                    src.use_internal_subghz, src.use_external_subghz,
                    src.use_internal_ble, src.use_external_ble, src.use_wifi);

                // Internal Sub-GHz no longer selected (e.g. Auto mode and the
                // external radio took over): release the CC1101.
                if (use_internal_subghz && !src.use_internal_subghz && scheduler->subghz_internal) {
                    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
                    if (subghz_scanner_is_running(scheduler->subghz_internal)) {
                        subghz_scanner_stop(scheduler->subghz_internal);
                    }
                    furi_mutex_release(scheduler->radio_ctl_mutex);
                }

                use_internal_subghz = src.use_internal_subghz;
                use_external_subghz = src.use_external_subghz;
                use_internal_ble = src.use_internal_ble;
                use_external_ble = src.use_external_ble;
                use_wifi = src.use_wifi;
            }

            sched_update_wifi(scheduler, &src);
        }

        // Snapshot pause flags under the mutex
        furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
        bool subghz_paused = scheduler->subghz_paused || scheduler->user_disabled_subghz;
        bool ble_paused = scheduler->ble_paused || scheduler->user_disabled_ble;
        bool wifi_paused = scheduler->wifi_paused || scheduler->user_disabled_wifi;
        bool ir_paused = scheduler->ir_paused || scheduler->user_disabled_ir;
        furi_mutex_release(scheduler->mutex);

        // Sub-GHz Frequency Hopping with Decode Protection
        // The hop interval is now 2500ms (was 500ms) to allow complete signal decoding.
        // We also check if a decode is in progress and defer hopping if so.
        if (scheduler->config.enable_subghz &&
            !subghz_paused &&
            scheduler->config.subghz_continuous &&
            (now - last_frequency_hop) >= scheduler->config.subghz_hop_interval_ms) {

            // radio_ctl_mutex: a probe may be parking the CC1101 right now.
            // Re-check the pause flag under it so we never restart RX mid-TX.
            furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
            furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
            subghz_paused = scheduler->subghz_paused || scheduler->user_disabled_subghz;
            furi_mutex_release(scheduler->mutex);

            bool hopped = false;
            uint32_t new_freq = 0;

            if (!subghz_paused) {
                bool can_hop = true;

                // Check if internal scanner is actively decoding - don't interrupt!
                if (use_internal_subghz && scheduler->subghz_internal) {
                    if (subghz_decoder_is_active(scheduler->subghz_internal)) {
                        // Active decode in progress - defer the hop
                        FURI_LOG_D(TAG, "Deferring frequency hop - decode in progress at %lu Hz",
                            subghz_scanner_get_frequency(scheduler->subghz_internal));
                        can_hop = false;
                    }
                }

                if (can_hop) {
                    // Find next valid frequency (skip invalid ones)
                    size_t start_index = scheduler->subghz_frequency_index;
                    size_t attempts = 0;
                    bool found_valid = false;

                    while (attempts < SUBGHZ_FREQUENCY_COUNT) {
                        scheduler->subghz_frequency_index =
                            (scheduler->subghz_frequency_index + 1) % SUBGHZ_FREQUENCY_COUNT;
                        new_freq = SUBGHZ_FREQUENCIES[scheduler->subghz_frequency_index];

                        if (use_internal_subghz && scheduler->subghz_internal) {
                            // When changing frequency, also cycle the preset every full frequency rotation
                            // This gives coverage of OOK and FSK modulations
                            if (scheduler->subghz_frequency_index == 0) {
                                subghz_scanner_cycle_preset(scheduler->subghz_internal);
                                FURI_LOG_I(TAG, "Sub-GHz preset cycled after full frequency rotation");
                            }

                            // Try to set the frequency - if scanner not running, restart it
                            if (!subghz_scanner_is_running(scheduler->subghz_internal)) {
                                // Scanner stopped - try to restart at this frequency
                                if (subghz_scanner_start(scheduler->subghz_internal, new_freq)) {
                                    scheduler->subghz_active = scheduler->subghz_internal;
                                    found_valid = true;
                                    FURI_LOG_I(TAG, "Sub-GHz scanner restarted at %lu Hz", new_freq);
                                    break;
                                }
                            } else if (subghz_scanner_set_frequency(scheduler->subghz_internal, new_freq)) {
                                found_valid = true;
                                break;
                            }
                        } else {
                            found_valid = true;
                            break;
                        }
                        attempts++;
                    }

                    if (!found_valid) {
                        FURI_LOG_E(TAG, "No valid frequencies found in hop cycle!");
                        scheduler->subghz_frequency_index = start_index;
                    }

                    if (use_external_subghz && scheduler->external_radio) {
                        uint8_t freq_cmd[4];
                        freq_cmd[0] = (new_freq >> 24) & 0xFF;
                        freq_cmd[1] = (new_freq >> 16) & 0xFF;
                        freq_cmd[2] = (new_freq >> 8) & 0xFF;
                        freq_cmd[3] = new_freq & 0xFF;
                        external_radio_send_command(
                            scheduler->external_radio,
                            ExtRadioCmdSubGhzSetFreq,
                            freq_cmd, 4);
                    }

                    hopped = true;
                }
            }
            furi_mutex_release(scheduler->radio_ctl_mutex);

            if (hopped) {
                furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
                scheduler->stats.subghz_frequencies_scanned++;
                furi_mutex_release(scheduler->mutex);

                last_frequency_hop = now;
                hop_count++;

                // Use INFO level so frequency hops are visible in normal logs
                FURI_LOG_I(TAG, "Sub-GHz hop to %lu Hz", new_freq);

                // Send scan status to app on every frequency hop
                if (scheduler->config.subghz_status_callback) {
                    FlockSubGhzScanStatus status = {
                        .timestamp = now / 1000,
                        .current_frequency = new_freq,
                        .current_preset = scheduler->subghz_internal ?
                            subghz_scanner_get_preset(scheduler->subghz_internal) : 0,
                        .frequency_index = scheduler->subghz_frequency_index,
                        .total_frequencies = SUBGHZ_FREQUENCY_COUNT,
                        .scan_active = 1,
                        .decode_in_progress = scheduler->subghz_internal ?
                            subghz_decoder_is_active(scheduler->subghz_internal) : 0,
                        .jamming_detected = 0,  // TODO: track from scanner
                        .current_rssi = scheduler->subghz_internal ?
                            subghz_scanner_get_rssi(scheduler->subghz_internal) : -127,
                        .reserved = 0,
                        .hop_count = hop_count,
                        .detection_count = scheduler->subghz_internal ?
                            subghz_scanner_get_detection_count(scheduler->subghz_internal) : 0,
                        .dwell_time_ms = scheduler->config.subghz_hop_interval_ms,
                    };
                    scheduler->config.subghz_status_callback(
                        &status, scheduler->config.callback_context);
                }
            }
        }

        // BLE Burst Scanning - Time-multiplexed with BT serial
        if (scheduler->config.enable_ble && !ble_paused) {
            if ((now - last_ble_scan) >= scheduler->config.ble_scan_interval_ms) {

                if (use_external_ble && scheduler->external_radio) {
                    FURI_LOG_I(TAG, "Starting external BLE burst scan");
                    external_radio_send_command(
                        scheduler->external_radio,
                        ExtRadioCmdBleScanStart,
                        NULL, 0);
                }

                if (use_internal_ble && scheduler->ble_internal &&
                    !ble_scanner_is_running(scheduler->ble_internal) &&
                    !scheduler->ble_scan_in_progress) {

                    bool can_scan = true;

                    // Not under radio_ctl_mutex: pausing BT serial waits on the BT
                    // service, whose thread may be running a probe handler that
                    // itself needs radio_ctl_mutex.
                    if (scheduler->bt_serial &&
                        flock_bt_serial_is_running(scheduler->bt_serial)) {

                        FURI_LOG_I(TAG, "Pausing BT serial for BLE scan");
                        if (!flock_bt_serial_pause(scheduler->bt_serial)) {
                            FURI_LOG_W(TAG, "Failed to pause BT serial, skipping BLE scan");
                            can_scan = false;
                        }
                    }

                    if (can_scan) {
                        bool started = false;

                        furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
                        furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
                        ble_paused = scheduler->ble_paused || scheduler->user_disabled_ble;
                        furi_mutex_release(scheduler->mutex);

                        if (!ble_paused) {
                            FURI_LOG_I(TAG, "Starting internal BLE burst scan (time-multiplexed)");
                            scheduler->ble_scan_in_progress = true;
                            started = ble_scanner_start(scheduler->ble_internal);
                            if (!started) {
                                FURI_LOG_E(TAG, "Failed to start BLE scan");
                                scheduler->ble_scan_in_progress = false;
                            }
                        }
                        furi_mutex_release(scheduler->radio_ctl_mutex);

                        if (!started && scheduler->bt_serial &&
                            flock_bt_serial_is_paused(scheduler->bt_serial)) {
                            flock_bt_serial_resume(scheduler->bt_serial);
                        }
                    }
                }

                last_ble_scan = now;
            }
        }

        // Resume BT serial as soon as the internal BLE burst has finished.
        // Checked on every iteration (not only when the next burst is due),
        // otherwise the phone link stays paused for most of each interval.
        if (scheduler->ble_scan_in_progress &&
            scheduler->ble_internal &&
            !ble_scanner_is_running(scheduler->ble_internal)) {

            scheduler->ble_scan_in_progress = false;

            if (scheduler->bt_serial &&
                flock_bt_serial_is_paused(scheduler->bt_serial)) {
                FURI_LOG_I(TAG, "Resuming BT serial after BLE scan");
                if (!flock_bt_serial_resume(scheduler->bt_serial)) {
                    FURI_LOG_E(TAG, "Failed to resume BT serial!");
                }
            }

            furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
            scheduler->stats.ble_scans_completed++;
            furi_mutex_release(scheduler->mutex);
        }

        // WiFi Scanning (via external ESP32)
        if (scheduler->config.enable_wifi &&
            use_wifi &&
            scheduler->wifi &&
            !wifi_paused) {

            if ((now - last_wifi_scan) >= scheduler->config.wifi_scan_interval_ms) {
                last_wifi_scan = now;

                furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
                scheduler->stats.wifi_scans_completed++;
                furi_mutex_release(scheduler->mutex);
            }
        }

        // IR Burst Scanning - Time-multiplexed with USB CDC
        // Only needed when USB CDC is active; if not, IR runs continuously
        // radio_ctl_mutex is held only around IR scanner start/stop, never
        // across USB CDC pause/resume: pausing USB joins the CDC RX thread, which
        // may be running a probe handler that needs radio_ctl_mutex.
        if (scheduler->config.enable_ir && scheduler->ir) {
            bool usb_active = scheduler->usb_cdc && flock_usb_cdc_is_running(scheduler->usb_cdc);
            bool usb_paused = scheduler->usb_cdc && flock_usb_cdc_is_paused(scheduler->usb_cdc);

            // Case 1: IR scan is in progress - check if it should complete
            if (scheduler->ir_scan_in_progress) {
                uint32_t scan_elapsed = now - scheduler->ir_scan_start_time;

                if (scan_elapsed >= IR_SCAN_DURATION_MS) {
                    // IR scan burst complete - stop IR and resume USB
                    FURI_LOG_I(TAG, "IR burst scan complete, stopping IR scanner");
                    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
                    ir_scanner_stop(scheduler->ir);
                    furi_mutex_release(scheduler->radio_ctl_mutex);
                    scheduler->ir_scan_in_progress = false;

                    // Resume USB CDC if we paused it
                    if (usb_paused) {
                        FURI_LOG_I(TAG, "Resuming USB CDC after IR scan");
                        if (!flock_usb_cdc_resume(scheduler->usb_cdc)) {
                            FURI_LOG_E(TAG, "Failed to resume USB CDC!");
                        }
                    }

                    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
                    scheduler->stats.ir_signals_captured++;  // Count scan bursts
                    furi_mutex_release(scheduler->mutex);
                }
            }
            // Case 2: USB CDC is active and we need to do time-multiplexed scanning
            else if (usb_active && !scheduler->ir_scan_in_progress && !ir_paused) {
                if ((now - last_ir_scan) >= IR_SCAN_INTERVAL_MS) {
                    last_ir_scan = now;

                    FURI_LOG_I(TAG, "Starting IR burst scan (time-multiplexed)");

                    // Pause USB CDC to free DMA/timer resources
                    if (flock_usb_cdc_pause(scheduler->usb_cdc)) {
                        bool started = false;
                        furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
                        furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
                        ir_paused = scheduler->ir_paused || scheduler->user_disabled_ir;
                        furi_mutex_release(scheduler->mutex);
                        if (!ir_paused) {
                            started = ir_scanner_start(scheduler->ir);
                        }
                        furi_mutex_release(scheduler->radio_ctl_mutex);

                        if (started) {
                            scheduler->ir_scan_in_progress = true;
                            scheduler->ir_scan_start_time = now;
                            FURI_LOG_I(TAG, "IR scanner started for burst scan");
                        } else {
                            FURI_LOG_E(TAG, "IR scanner not started, resuming USB");
                            flock_usb_cdc_resume(scheduler->usb_cdc);
                        }
                    } else {
                        FURI_LOG_W(TAG, "Failed to pause USB CDC, skipping IR scan");
                    }
                }
            }
            // Case 3: USB is paused by us and IR is done - shouldn't happen but handle it
            else if (usb_paused && !scheduler->ir_scan_in_progress && !ir_scanner_is_running(scheduler->ir)) {
                FURI_LOG_W(TAG, "USB paused but IR not running - resuming USB");
                flock_usb_cdc_resume(scheduler->usb_cdc);
            }
            // Case 4: No USB CDC active - IR should be running continuously (started at init)
            // If it stopped for some reason, restart it
            else if (!usb_active && !usb_paused && !ir_paused &&
                     !ir_scanner_is_running(scheduler->ir)) {
                furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
                furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
                ir_paused = scheduler->ir_paused || scheduler->user_disabled_ir;
                furi_mutex_release(scheduler->mutex);
                if (!ir_paused && !ir_scanner_is_running(scheduler->ir)) {
                    FURI_LOG_I(TAG, "Restarting continuous IR scanner (no USB conflict)");
                    ir_scanner_start(scheduler->ir);
                }
                furi_mutex_release(scheduler->radio_ctl_mutex);
            }
        }

        // Periodic Memory Cleanup (now every 60s instead of 10s)
        // This is less aggressive to avoid interrupting signal detection
        if ((now - last_memory_cleanup) >= MEMORY_CLEANUP_INTERVAL_MS) {
            // Only do cleanup if no active decoding is in progress
            bool can_cleanup = true;

            if (scheduler->subghz_internal &&
                subghz_decoder_is_active(scheduler->subghz_internal)) {
                FURI_LOG_D(TAG, "Deferring memory cleanup - Sub-GHz decode in progress");
                can_cleanup = false;
            }

            if (can_cleanup) {
                FURI_LOG_I(TAG, "Performing periodic memory cleanup (interval: %lu ms)",
                    (uint32_t)MEMORY_CLEANUP_INTERVAL_MS);

                // For Sub-GHz, prefer soft reset over full receiver recreation
                // Full recreation is too disruptive - only do it if soft reset fails
                if (scheduler->subghz_internal) {
                    subghz_scanner_reset_decoder(scheduler->subghz_internal);
                    FURI_LOG_D(TAG, "Sub-GHz decoder soft reset complete");
                }

                if (scheduler->nfc && flock_nfc_scanner_is_running(scheduler->nfc)) {
                    flock_nfc_scanner_stop(scheduler->nfc);
                    furi_delay_ms(50);
                    flock_nfc_scanner_start(scheduler->nfc);
                    FURI_LOG_D(TAG, "NFC scanner restarted for memory cleanup");
                }

                last_memory_cleanup = now;
            }
        }

        // NFC: re-arm after a detection once its cooldown has passed
        if (scheduler->nfc) {
            flock_nfc_scanner_tick(scheduler->nfc);
        }

        // Update Stats
        furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
        scheduler->stats.uptime_seconds = (now - scheduler->start_time) / 1000;
        furi_mutex_release(scheduler->mutex);

        // Periodic status log - shows scanner state every 10 seconds
        // This helps diagnose issues since USB reconnects after app start
        if ((now - last_status_log) >= 10000) {
            last_status_log = now;
            bool subghz_running = scheduler->subghz_internal ?
                subghz_scanner_is_running(scheduler->subghz_internal) : false;
            FURI_LOG_I(TAG, "STATUS: enable_subghz=%d, scanner=%p, running=%d, detections=%lu",
                scheduler->config.enable_subghz,
                (void*)scheduler->subghz_internal,
                subghz_running,
                scheduler->subghz_internal ? subghz_scanner_get_detection_count(scheduler->subghz_internal) : 0);
        }

        // Send scan status heartbeat every 5 seconds
        // This keeps the app informed even when no frequency hops occur
        if ((now - last_scan_status_send) >= 5000 &&
            scheduler->config.enable_subghz &&
            scheduler->config.subghz_status_callback) {

            last_scan_status_send = now;

            uint32_t current_freq = scheduler->subghz_internal ?
                subghz_scanner_get_frequency(scheduler->subghz_internal) : 0;

            FlockSubGhzScanStatus status = {
                .timestamp = now / 1000,
                .current_frequency = current_freq,
                .current_preset = scheduler->subghz_internal ?
                    subghz_scanner_get_preset(scheduler->subghz_internal) : 0,
                .frequency_index = scheduler->subghz_frequency_index,
                .total_frequencies = SUBGHZ_FREQUENCY_COUNT,
                .scan_active = scheduler->subghz_internal ?
                    subghz_scanner_is_running(scheduler->subghz_internal) : 0,
                .decode_in_progress = scheduler->subghz_internal ?
                    subghz_decoder_is_active(scheduler->subghz_internal) : 0,
                .jamming_detected = 0,
                .current_rssi = scheduler->subghz_internal ?
                    subghz_scanner_get_rssi(scheduler->subghz_internal) : -127,
                .reserved = 0,
                .hop_count = hop_count,
                .detection_count = scheduler->subghz_internal ?
                    subghz_scanner_get_detection_count(scheduler->subghz_internal) : 0,
                .dwell_time_ms = scheduler->config.subghz_hop_interval_ms,
            };
            scheduler->config.subghz_status_callback(
                &status, scheduler->config.callback_context);
        }

        furi_delay_ms(SCHEDULER_TICK_MS);
    }

    // Cleanup - Stop all scanners
    FURI_LOG_I(TAG, "Stopping all scanners");

    if (scheduler->subghz_internal && subghz_scanner_is_running(scheduler->subghz_internal)) {
        subghz_scanner_stop(scheduler->subghz_internal);
    }
    if (scheduler->ble_internal && ble_scanner_is_running(scheduler->ble_internal)) {
        ble_scanner_stop(scheduler->ble_internal);
    }
    if (scheduler->wifi && wifi_scanner_is_running(scheduler->wifi)) {
        wifi_scanner_stop(scheduler->wifi);
    }
    if (scheduler->ir && ir_scanner_is_running(scheduler->ir)) {
        ir_scanner_stop(scheduler->ir);
    }
    if (scheduler->nfc && flock_nfc_scanner_is_running(scheduler->nfc)) {
        flock_nfc_scanner_stop(scheduler->nfc);
    }

    // Resume USB CDC if we paused it for IR scanning
    if (scheduler->usb_cdc && flock_usb_cdc_is_paused(scheduler->usb_cdc)) {
        FURI_LOG_I(TAG, "Resuming USB CDC (was paused for IR)");
        flock_usb_cdc_resume(scheduler->usb_cdc);
    }

    // Resume BT serial if we paused it for BLE scanning
    if (scheduler->bt_serial && flock_bt_serial_is_paused(scheduler->bt_serial)) {
        FURI_LOG_I(TAG, "Resuming BT serial (was paused for BLE)");
        flock_bt_serial_resume(scheduler->bt_serial);
    }

    // Stop external radio scans
    if (scheduler->external_radio && external_radio_is_connected(scheduler->external_radio)) {
        external_radio_send_command(scheduler->external_radio, ExtRadioCmdSubGhzRxStop, NULL, 0);
        external_radio_send_command(scheduler->external_radio, ExtRadioCmdBleScanStop, NULL, 0);
        external_radio_send_command(scheduler->external_radio, ExtRadioCmdWifiScanStop, NULL, 0);
    }

    FURI_LOG_I(TAG, "Detection scheduler stopped");
    return 0;
}
