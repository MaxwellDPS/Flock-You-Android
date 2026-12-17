/**
 * Scheduler Thread
 *
 * Main scheduler thread loop that orchestrates all RF scanning.
 */

#include "sched_internal.h"
#include "../../helpers/external_radio.h"
#include "../../helpers/probe_wifi_policy.h"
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

    // Sub-GHz: the internal scanner decodes protocols, detects replays and
    // jamming; the external CC1101 only delivers undecoded captures. So the
    // internal scanner keeps running unless the user explicitly chose
    // "External" - in Auto the external radio is used in addition, never
    // instead (losing the decoder silently is the dangerous direction).
    src->use_internal_subghz = (sources.subghz_source != RadioSourceExternal);
    src->use_external_subghz = ext_subghz_available &&
                               (sources.subghz_source != RadioSourceInternal);

    // BLE: the Flipper's own radio cannot receive advertisements (see
    // ble_scanner.c), so there is no internal source whatever the setting.
    src->use_internal_ble = ble_scanner_internal_supported() &&
                            should_use_internal(sources.ble_source, ext_ble_available);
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
static WifiScanMode sched_wifi_mode(DetectionScheduler* scheduler) {
    FlockBridgeApp* app = scheduler->config.callback_context;
    if (app && flock_probe_background_wifi_active_allowed(
            app->radio_settings.background_wifi_active_policy, flock_bridge_probes_armed(app))) {
        return WifiScanModeActive;
    }
    return WifiScanModePassive;
}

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
            .scan_mode = sched_wifi_mode(scheduler),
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
    } else if (running) {
        wifi_scanner_set_scan_mode(scheduler->wifi, sched_wifi_mode(scheduler));
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);
}

// ============================================================================
// External Sub-GHz (ESP32 + CC1101) receive control
// ============================================================================

static void sched_ext_subghz_send_freq(DetectionScheduler* scheduler, uint32_t freq) {
    uint8_t freq_cmd[4];
    freq_cmd[0] = (freq >> 24) & 0xFF;
    freq_cmd[1] = (freq >> 16) & 0xFF;
    freq_cmd[2] = (freq >> 8) & 0xFF;
    freq_cmd[3] = freq & 0xFF;
    external_radio_send_command(
        scheduler->external_radio, ExtRadioCmdSubGhzSetFreq, freq_cmd, 4);
}

// Start RX on the external CC1101 when the external source comes into use
// (scheduler start, source switch, reconnect, resume after pause) and stop it
// when it goes out of use. RX start/stop is only ever sent to the ESP32 for
// the external source. Called from the scheduler thread only.
static void sched_update_ext_subghz(DetectionScheduler* scheduler, const SchedSources* src) {
    if (!scheduler->external_radio) return;

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    bool paused = scheduler->subghz_paused || scheduler->user_disabled_subghz;
    furi_mutex_release(scheduler->mutex);

    bool selected = scheduler->config.enable_subghz && src->use_external_subghz;
    scheduler->ext_subghz_selected = selected;

    if (!src->ext_available) {
        // Link down: whatever the ESP32 was doing is unknown now. Forget the
        // RX state so RX is started again once it reconnects.
        scheduler->ext_subghz_rx_active = false;
    } else if (selected && !paused) {
        uint32_t now = furi_get_tick();
        bool reassert = scheduler->ext_subghz_rx_active &&
            (now - scheduler->ext_subghz_rx_started_at) >=
                furi_ms_to_ticks(EXT_SUBGHZ_RX_REASSERT_MS);

        if (!scheduler->ext_subghz_rx_active || reassert) {
            uint32_t freq = sched_subghz_freq_at(scheduler, scheduler->subghz_frequency_index);
            if (!scheduler->ext_subghz_rx_active) {
                FURI_LOG_I(TAG, "Starting external Sub-GHz RX at %lu Hz", freq);
            }
            // Set-frequency leaves the CC1101 idle; RX start follows it
            sched_ext_subghz_send_freq(scheduler, freq);
            if (external_radio_send_command(
                    scheduler->external_radio, ExtRadioCmdSubGhzRxStart, NULL, 0)) {
                scheduler->ext_subghz_rx_active = true;
                scheduler->ext_subghz_rx_started_at = now;
            }
        }
    } else if (scheduler->ext_subghz_rx_active) {
        FURI_LOG_I(TAG, "Stopping external Sub-GHz RX (source no longer in use)");
        external_radio_send_command(
            scheduler->external_radio, ExtRadioCmdSubGhzRxStop, NULL, 0);
        scheduler->ext_subghz_rx_active = false;
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);
}

// ============================================================================
// Sub-GHz listener profile
// ============================================================================

static bool sched_profile_is_activity(const DetectionScheduler* scheduler) {
    return scheduler->subghz_profile &&
           scheduler->subghz_profile->mode == SubGhzProfileModeActivity &&
           scheduler->subghz_activity;
}

// Apply a profile change requested through detection_scheduler_set/clear_
// subghz_profile(): attach or detach the activity detector, load the preset,
// tune to the first frequency of the new hop list and open the first activity
// window. Scheduler thread only. Stays pending (retried next tick) only while
// a running scanner could not be retuned.
static void sched_apply_subghz_profile(DetectionScheduler* scheduler, uint32_t* last_frequency_hop) {
    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    if (!scheduler->subghz_profile_dirty) {
        furi_mutex_release(scheduler->radio_ctl_mutex);
        return;
    }

    const SubGhzProfile* profile = scheduler->subghz_profile;
    SubGhzScanner* scanner = scheduler->subghz_internal;
    uint32_t now = furi_get_tick();
    bool done = true;

    // A window of the previous profile is discarded, not reported
    if (scheduler->subghz_activity) {
        FlockSubGhzActivity discard;
        subghz_activity_end(scheduler->subghz_activity, now, &discard);
    }

    if (scanner) {
        bool activity = sched_profile_is_activity(scheduler);
        subghz_scanner_set_activity(scanner, activity ? scheduler->subghz_activity : NULL);

        // Which decoders are fed, replay classing off, text of remotes
        subghz_scanner_set_listener(
            scanner,
            profile != NULL,
            profile ? profile->decoder_filter : SUBGHZ_PROFILE_FILTER_ALL,
            profile ? profile->forward_all_text : false);

        // Forced: the user asked for another listener, a frame in progress
        // on the old one is of no interest
        subghz_scanner_set_preset_ex(
            scanner,
            profile ? profile->preset : SubGhzPresetOok650,
            profile ? profile->preset_data : NULL,
            true);

        if (subghz_scanner_is_running(scanner)) {
            // First tunable frequency of the list
            size_t count = sched_subghz_freq_count(scheduler);
            bool tuned = false;
            for (size_t i = 0; i < count && !tuned; i++) {
                size_t index = (scheduler->subghz_frequency_index + i) % count;
                uint32_t freq = sched_subghz_freq_at(scheduler, index);
                if (subghz_scanner_get_frequency(scanner) == freq ||
                    subghz_scanner_retune(scanner, freq)) {
                    scheduler->subghz_frequency_index = (uint8_t)index;
                    tuned = true;
                }
            }
            if (!tuned) {
                done = false;
            } else {
                uint32_t freq = subghz_scanner_get_frequency(scanner);
                if (activity) {
                    // Fresh tick: the window starts after the retune
                    subghz_activity_begin(
                        scheduler->subghz_activity, profile->probe_type, freq,
                        profile->activity_threshold_dbm, furi_get_tick());
                }
                if (scheduler->ext_subghz_rx_active && scheduler->external_radio) {
                    sched_ext_subghz_send_freq(scheduler, freq);
                }
                FURI_LOG_I(TAG, "Sub-GHz profile applied: %s at %lu Hz",
                    profile ? profile->name : "default hopping", freq);
            }
        }
        // Not running (a probe holds the radio, or it failed to start): the
        // preset is stored and loaded by the next start, the hop loop starts
        // the scanner on the new list and opens the window. Staying pending
        // here would keep that loop from ever running.
    }

    if (done) {
        scheduler->subghz_profile_dirty = false;
        *last_frequency_hop = now;
    }

    furi_mutex_release(scheduler->radio_ctl_mutex);
}

// ============================================================================
// Scheduler Thread - Main Loop
// ============================================================================

// Longest wait for RESP_BLE_SCAN_DONE before the next external BLE burst is
// started anyway (burst 8 s on the ESP32, plus margin).
#define EXT_BLE_BURST_GUARD_MS 20000

int32_t scheduler_thread_func(void* context) {
    DetectionScheduler* scheduler = context;

    FURI_LOG_I(TAG, "Detection scheduler started");

    uint32_t last_frequency_hop = 0;
    uint32_t last_ble_scan = 0;
    uint32_t last_wifi_scan = 0;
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
    // IR reception runs continuously. It does not conflict with USB CDC: the
    // IR receiver uses a TIM2 input-capture interrupt (no DMA), USB CDC uses
    // only the USB peripheral - the firmware's own "ir rx" CLI command runs
    // over USB CDC. (An earlier pause-USB/scan/resume-USB scheme was removed.)
    if (scheduler->config.enable_ir && scheduler->ir && !init_ir_paused) {
        if (ir_scanner_start(scheduler->ir)) {
            FURI_LOG_I(TAG, "IR scanner started (continuous)");
        } else {
            FURI_LOG_E(TAG, "Failed to start IR scanner");
        }
    }

    // Start internal Sub-GHz - find first valid frequency for this region
    if (scheduler->config.enable_subghz && use_internal_subghz && scheduler->subghz_internal &&
        !init_subghz_paused) {
        bool started = false;

        // Try frequencies in order until we find one that's valid for this region
        size_t start_count = sched_subghz_freq_count(scheduler);
        for (size_t i = 0; i < start_count && !started; i++) {
            uint32_t freq = sched_subghz_freq_at(scheduler, i);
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
    // A listener profile that survived a scheduler restart is applied again
    if (scheduler->subghz_profile) scheduler->subghz_profile_dirty = true;
    furi_mutex_release(scheduler->radio_ctl_mutex);

    // Start WiFi scanner / external Sub-GHz RX if available (normally the ESP32
    // is still connecting here; both run again from the loop once it connects)
    sched_update_wifi(scheduler, &src);
    sched_update_ext_subghz(scheduler, &src);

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

                // Internal Sub-GHz no longer selected (the user chose
                // "External"): release the CC1101.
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
            sched_update_ext_subghz(scheduler, &src);
        }

        // Snapshot pause flags under the mutex
        furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
        bool subghz_paused = scheduler->subghz_paused || scheduler->user_disabled_subghz;
        bool ble_paused = scheduler->ble_paused || scheduler->user_disabled_ble;
        bool wifi_paused = scheduler->wifi_paused || scheduler->user_disabled_wifi;
        bool ir_paused = scheduler->ir_paused || scheduler->user_disabled_ir;
        furi_mutex_release(scheduler->mutex);

        // Listener profile set or cleared since the last tick?
        if (scheduler->subghz_profile_dirty && !subghz_paused) {
            sched_apply_subghz_profile(scheduler, &last_frequency_hop);
        }

        // Dwell: the profile's while one is set (plain reads: the profile is
        // static data, and a change is picked up on the next tick)
        const SubGhzProfile* dwell_profile = scheduler->subghz_profile;
        uint32_t hop_interval_ms = (dwell_profile && dwell_profile->dwell_ms > 0) ?
            dwell_profile->dwell_ms : scheduler->config.subghz_hop_interval_ms;

        // Sub-GHz Frequency Hopping with Decode Protection
        // A hop is deferred (bounded) while the internal scanner is receiving
        // a frame or timing a strong carrier for jamming detection.
        if (scheduler->config.enable_subghz &&
            !subghz_paused &&
            scheduler->config.subghz_continuous &&
            (now - last_frequency_hop) >= hop_interval_ms) {

            // radio_ctl_mutex: a probe may be parking the CC1101 right now.
            // Re-check the pause flag under it so we never restart RX mid-TX.
            furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
            furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
            subghz_paused = scheduler->subghz_paused || scheduler->user_disabled_subghz;
            furi_mutex_release(scheduler->mutex);

            bool hopped = false;
            uint32_t new_freq = 0;
            bool activity_report = false;
            FlockSubGhzActivity activity_record = {0};
            // Noise floor of the visit that this hop ends (default hopping only)
            bool have_floor = false;
            FlockSubGhzFloor visit_floor = {0};

            // Pending profile change: sched_apply_subghz_profile retunes first
            if (scheduler->subghz_profile_dirty) subghz_paused = true;

            const SubGhzProfile* profile = scheduler->subghz_profile;
            bool activity_mode = sched_profile_is_activity(scheduler);
            size_t freq_count = sched_subghz_freq_count(scheduler);

            if (!subghz_paused) {
                bool can_hop = true;

                // Internal scanner busy on this frequency? Both conditions
                // are bounded by the scanner; on top of that the scheduler
                // never waits longer than SUBGHZ_MAX_HOP_DEFER_MS past the
                // hop interval.
                // An activity profile measures fixed windows: never deferred.
                if (!activity_mode && use_internal_subghz && scheduler->subghz_internal &&
                    subghz_scanner_is_running(scheduler->subghz_internal)) {
                    bool overdue = (now - last_frequency_hop) >=
                        (hop_interval_ms + SUBGHZ_MAX_HOP_DEFER_MS);
                    if (!overdue) {
                        if (subghz_decoder_is_active(scheduler->subghz_internal)) {
                            FURI_LOG_D(TAG, "Deferring frequency hop - frame in progress at %lu Hz",
                                subghz_scanner_get_frequency(scheduler->subghz_internal));
                            can_hop = false;
                        } else if (subghz_scanner_hop_hold_requested(scheduler->subghz_internal)) {
                            FURI_LOG_D(TAG, "Deferring frequency hop - timing strong carrier at %lu Hz",
                                subghz_scanner_get_frequency(scheduler->subghz_internal));
                            can_hop = false;
                        }
                    }
                }

                if (can_hop) {
                    // Activity profile: the dwell on the old frequency is one
                    // window. Close it before the radio is retuned; it is
                    // reported below, outside the lock.
                    if (activity_mode) {
                        // Fresh tick, not the loop's: the locks above may
                        // have been waited for
                        activity_report = subghz_activity_end(
                            scheduler->subghz_activity, furi_get_tick(), &activity_record);
                    }

                    // Noise floor of the visit about to end. Read before the
                    // preset cycle and the retune below clear it. Not with a
                    // listener profile: its dwell, preset and frequency list
                    // are its own, and an activity profile measures occupancy
                    // by itself.
                    if (!profile && !activity_mode && use_internal_subghz &&
                        scheduler->subghz_internal) {
                        have_floor = subghz_scanner_get_visit_floor(
                            scheduler->subghz_internal, &visit_floor);
                    }

                    // Find next valid frequency (skip invalid ones)
                    size_t start_index = scheduler->subghz_frequency_index;
                    size_t attempts = 0;
                    bool found_valid = false;

                    while (attempts < freq_count) {
                        scheduler->subghz_frequency_index =
                            (scheduler->subghz_frequency_index + 1) % freq_count;
                        new_freq = sched_subghz_freq_at(scheduler, scheduler->subghz_frequency_index);

                        if (use_internal_subghz && scheduler->subghz_internal) {
                            // When changing frequency, also cycle the preset every full frequency rotation
                            // This gives coverage of OOK and FSK modulations.
                            // A listener profile keeps its own preset.
                            if (!profile && scheduler->subghz_frequency_index == 0) {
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
                            } else if (profile &&
                                       subghz_scanner_get_frequency(scheduler->subghz_internal) == new_freq) {
                                // Single-frequency profile: stay, do not restart RX
                                found_valid = true;
                                break;
                            } else if (activity_mode ?
                                           subghz_scanner_retune(scheduler->subghz_internal, new_freq) :
                                           subghz_scanner_set_frequency(scheduler->subghz_internal, new_freq)) {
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
                        // Nothing was retuned (no allowed frequency, or the
                        // scanner deferred the change): not a hop. Retried on
                        // the next tick.
                        FURI_LOG_W(TAG, "Frequency hop not performed (no valid frequency or deferred)");
                        scheduler->subghz_frequency_index = start_index;
                    } else if (scheduler->ext_subghz_rx_active && scheduler->external_radio) {
                        // External CC1101 follows the same hop sequence
                        sched_ext_subghz_send_freq(scheduler, new_freq);
                    }

                    // Next activity window, on whatever frequency the radio
                    // is on now (the old one again if nothing was retuned)
                    if (activity_mode && scheduler->subghz_internal &&
                        subghz_scanner_is_running(scheduler->subghz_internal)) {
                        subghz_activity_begin(
                            scheduler->subghz_activity,
                            profile->probe_type,
                            subghz_scanner_get_frequency(scheduler->subghz_internal),
                            profile->activity_threshold_dbm,
                            furi_get_tick());
                    }

                    hopped = found_valid;
                }
            }
            furi_mutex_release(scheduler->radio_ctl_mutex);

            // Report the closed activity window (takes the app's lock: outside ours)
            if (activity_report && scheduler->config.subghz_activity_callback) {
                scheduler->config.subghz_activity_callback(
                    &activity_record, scheduler->config.callback_context);
            }
            if (activity_mode && !hopped) {
                // The window was restarted even though nothing was retuned
                last_frequency_hop = now;
            }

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
                        .total_frequencies = (uint8_t)freq_count,
                        .scan_active = 1,
                        .decode_in_progress = scheduler->subghz_internal ?
                            subghz_decoder_is_active(scheduler->subghz_internal) : 0,
                        .jamming_detected = scheduler->subghz_internal ?
                            subghz_scanner_is_jamming(scheduler->subghz_internal) : 0,
                        .current_rssi = scheduler->subghz_internal ?
                            subghz_scanner_get_rssi(scheduler->subghz_internal) : -127,
                        .reserved = 0,
                        .hop_count = hop_count,
                        .detection_count = scheduler->subghz_internal ?
                            subghz_scanner_get_detection_count(scheduler->subghz_internal) : 0,
                        .dwell_time_ms = hop_interval_ms,
                    };
                    scheduler->config.subghz_status_callback(
                        &status, have_floor ? &visit_floor : NULL,
                        scheduler->config.callback_context);
                }
            }
        }

        // BLE Burst Scanning (external radio only)
        // The Flipper's own radio cannot receive advertisements, so there is
        // no internal burst and the phone's BT Serial link is never paused
        // for scanning (it used to be dropped before every burst for a scan
        // that could not detect anything).
        // A burst lasts 8 s on the ESP32, longer than the default interval
        // (5 s): a start command during a burst restarts it, which resets the
        // controller's duplicate filter (every device reported again) and
        // keeps BLE on the shared radio all the time. So the next burst waits
        // for the previous one's SCAN_DONE, or EXT_BLE_BURST_GUARD_MS if that
        // was lost.
        if (scheduler->config.enable_ble && !ble_paused) {
            bool burst_over = !scheduler->ext_ble_burst_running ||
                              (now - last_ble_scan) >= EXT_BLE_BURST_GUARD_MS;
            if ((now - last_ble_scan) >= scheduler->config.ble_scan_interval_ms && burst_over) {
                if (use_external_ble && scheduler->external_radio) {
                    FURI_LOG_I(TAG, "Starting external BLE burst scan");
                    scheduler->ext_ble_burst_running = external_radio_send_command(
                        scheduler->external_radio,
                        ExtRadioCmdBleScanStart,
                        NULL, 0);
                }
                last_ble_scan = now;
            }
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

        // IR runs continuously (started above). Restart it here after a
        // probe's pause or a user re-enable.
        if (scheduler->config.enable_ir && scheduler->ir && !ir_paused &&
            !ir_scanner_is_running(scheduler->ir)) {
            furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);
            furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
            ir_paused = scheduler->ir_paused || scheduler->user_disabled_ir;
            furi_mutex_release(scheduler->mutex);
            if (!ir_paused && !ir_scanner_is_running(scheduler->ir)) {
                FURI_LOG_I(TAG, "Restarting IR scanner");
                ir_scanner_start(scheduler->ir);
            }
            furi_mutex_release(scheduler->radio_ctl_mutex);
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
                .total_frequencies = (uint8_t)sched_subghz_freq_count(scheduler),
                .scan_active = scheduler->subghz_internal ?
                    subghz_scanner_is_running(scheduler->subghz_internal) : 0,
                .decode_in_progress = scheduler->subghz_internal ?
                    subghz_decoder_is_active(scheduler->subghz_internal) : 0,
                .jamming_detected = scheduler->subghz_internal ?
                    subghz_scanner_is_jamming(scheduler->subghz_internal) : 0,
                .current_rssi = scheduler->subghz_internal ?
                    subghz_scanner_get_rssi(scheduler->subghz_internal) : -127,
                .reserved = 0,
                .hop_count = hop_count,
                .detection_count = scheduler->subghz_internal ?
                    subghz_scanner_get_detection_count(scheduler->subghz_internal) : 0,
                .dwell_time_ms = hop_interval_ms,
            };
            // Heartbeat: no visit ended, so no floor
            scheduler->config.subghz_status_callback(
                &status, NULL, scheduler->config.callback_context);
        }

        furi_delay_ms(SCHEDULER_TICK_MS);
    }

    // Cleanup - Stop all scanners
    // Under radio_ctl_mutex, like the pause_* API: a probe pausing a scanner at
    // the same moment would otherwise stop (join and free the worker of) the
    // same scanner concurrently. detection_scheduler_stop() has already set
    // should_stop, which keeps the pause API from restarting anything.
    FURI_LOG_I(TAG, "Stopping all scanners");

    furi_mutex_acquire(scheduler->radio_ctl_mutex, FuriWaitForever);

    if (scheduler->subghz_internal && subghz_scanner_is_running(scheduler->subghz_internal)) {
        subghz_scanner_stop(scheduler->subghz_internal);
    }
    scheduler->subghz_stopped_by_pause = false;
    if (scheduler->wifi && wifi_scanner_is_running(scheduler->wifi)) {
        wifi_scanner_stop(scheduler->wifi);
    }
    if (scheduler->ir && ir_scanner_is_running(scheduler->ir)) {
        ir_scanner_stop(scheduler->ir);
    }

    // Stop external radio scans
    if (scheduler->external_radio && external_radio_is_connected(scheduler->external_radio)) {
        if (scheduler->ext_subghz_rx_active) {
            external_radio_send_command(scheduler->external_radio, ExtRadioCmdSubGhzRxStop, NULL, 0);
        }
        if (use_external_ble) {
            external_radio_send_command(scheduler->external_radio, ExtRadioCmdBleScanStop, NULL, 0);
        }
        external_radio_send_command(scheduler->external_radio, ExtRadioCmdWifiScanStop, NULL, 0);
    }
    scheduler->ext_subghz_rx_active = false;
    scheduler->ext_subghz_selected = false;

    furi_mutex_release(scheduler->radio_ctl_mutex);

    // NFC is started/stopped by this thread only (no pause API)
    if (scheduler->nfc && flock_nfc_scanner_is_running(scheduler->nfc)) {
        flock_nfc_scanner_stop(scheduler->nfc);
    }

    FURI_LOG_I(TAG, "Detection scheduler stopped");
    return 0;
}
