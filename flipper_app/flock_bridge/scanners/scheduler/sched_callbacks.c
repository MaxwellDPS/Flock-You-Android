/**
 * Scheduler Callbacks
 *
 * Internal callbacks that forward scanner detections to user-provided callbacks.
 */

#include "sched_internal.h"
#include "../../helpers/external_radio.h"
#include <string.h>

#define TAG "SchedCallbacks"

// These callbacks are internal - forward to user-provided callbacks
//
// NOTE (verdicts are not forwarded yet): the scanners classify what they see,
// but the wire structs (FlockSubGhzDetection, FlockBleDevice, FlockIrDetection)
// have no field for it, so the user callbacks below only receive the base
// record. Available here and currently dropped:
//   Sub-GHz: signal_type (SubGhzSignalType: replay, jamming, ...)
//   BLE:     device->tracker_type, device->spam_type, device->is_following
//   IR:      signal_type (IrSignalType: repeat, brute force, replay)
// Forwarding them needs protocol fields (protocol/flock_protocol.h) and wider
// callback signatures in detection_scheduler.h.

void scheduler_subghz_callback_impl(
    const FlockSubGhzDetection* detection,
    SubGhzSignalType signal_type,
    void* context) {

    DetectionScheduler* scheduler = context;
    if (!scheduler || !scheduler->running) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->stats.subghz_detections++;
    furi_mutex_release(scheduler->mutex);

    if (scheduler->config.subghz_callback) {
        scheduler->config.subghz_callback(detection, scheduler->config.callback_context);
    }

    FURI_LOG_I(TAG, "Sub-GHz detection: %s @ %lu Hz (type: %d)",
        detection->protocol_name, detection->frequency, signal_type);
}

void scheduler_subghz_decoded_callback_impl(
    const FlockSubGhzDetection* detection,
    const char* decoded_text,
    void* context) {

    DetectionScheduler* scheduler = context;
    if (!scheduler || !scheduler->running) return;

    if (scheduler->config.subghz_decoded_callback) {
        scheduler->config.subghz_decoded_callback(
            detection, decoded_text, scheduler->config.callback_context);
    }
}

void scheduler_ble_callback_impl(
    const BleDeviceExtended* device,
    void* context) {

    DetectionScheduler* scheduler = context;
    if (!scheduler || !scheduler->running) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->stats.ble_devices_found++;
    furi_mutex_release(scheduler->mutex);

    if (scheduler->config.ble_callback) {
        scheduler->config.ble_callback(&device->base, scheduler->config.callback_context);
    }

    if (device->tracker_type != BleTrackerNone) {
        FURI_LOG_I(TAG, "BLE tracker: %s (RSSI: %d)",
            ble_scanner_get_tracker_name(device->tracker_type), device->base.rssi);
    }
}

bool scheduler_wifi_callback_impl(
    const WifiNetworkExtended* network,
    void* context) {

    DetectionScheduler* scheduler = context;
    if (!scheduler || !scheduler->running) return true;  // nothing to deliver to

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->stats.wifi_networks_found++;
    furi_mutex_release(scheduler->mutex);

    bool delivered = true;
    if (scheduler->config.wifi_callback) {
        delivered = scheduler->config.wifi_callback(&network->base, scheduler->config.callback_context);
    }

    FURI_LOG_I(TAG, "WiFi: %s (%d dBm, ch %d)",
        network->base.ssid[0] ? network->base.ssid : "<hidden>",
        network->base.rssi, network->base.channel);
    return delivered;
}

void scheduler_wifi_deauth_callback_impl(
    const WifiDeauthDetection* deauth,
    void* context) {

    DetectionScheduler* scheduler = context;
    if (!scheduler || !scheduler->running) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->stats.wifi_deauths_detected++;
    furi_mutex_release(scheduler->mutex);

    if (scheduler->config.wifi_deauth_callback) {
        scheduler->config.wifi_deauth_callback(
            deauth->bssid,
            deauth->target_mac,
            deauth->reason_code,
            deauth->count,
            scheduler->config.callback_context);
    }

    FURI_LOG_W(TAG, "WiFi deauth detected! BSSID: %02X:%02X:%02X, count: %lu",
        deauth->bssid[3], deauth->bssid[4], deauth->bssid[5], deauth->count);
}

void scheduler_ir_callback_impl(
    const FlockIrDetection* detection,
    IrSignalType signal_type,
    void* context) {

    DetectionScheduler* scheduler = context;
    if (!scheduler || !scheduler->running) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->stats.ir_signals_captured++;
    furi_mutex_release(scheduler->mutex);

    if (scheduler->config.ir_callback) {
        scheduler->config.ir_callback(detection, scheduler->config.callback_context);
    }

    FURI_LOG_D(TAG, "IR: %s (type: %d)", detection->protocol_name, signal_type);
}

void scheduler_nfc_callback_impl(
    const FlockNfcDetectionExtended* detection,
    void* context) {

    DetectionScheduler* scheduler = context;
    if (!scheduler || !scheduler->running) return;

    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    scheduler->stats.nfc_tags_detected++;
    furi_mutex_release(scheduler->mutex);

    if (scheduler->config.nfc_callback) {
        scheduler->config.nfc_callback(&detection->base, scheduler->config.callback_context);
    }

    FURI_LOG_I(TAG, "NFC: %s (UID len: %d)",
        detection->base.type_name, detection->base.uid_len);
}

// ============================================================================
// External Radio Data Callback
// ============================================================================
// This callback routes external radio responses to the appropriate scanner.
// It is registered with the ExternalRadioManager by
// detection_scheduler_set_external_radio() and is invoked from the external
// radio worker thread (never from the UART ISR), so taking mutexes is safe.

// External CC1101 capture (ExtRadioRespSubGhzSignal, 0x20).
// Payload = ExtSubGhzSignal (packed, little-endian, 10 bytes: frequency u32,
// rssi i8, modulation u8, duration_ms u16, data_len u16) followed by data_len
// raw FIFO bytes. The ESP32 does not decode protocols, so this becomes an
// undecoded detection ("EXT RAW", protocol_id 0) delivered through the same
// callback the internal scanner uses. The raw bytes are not forwarded (the
// wire struct has no room for them).
static void scheduler_handle_ext_subghz_signal(
    DetectionScheduler* scheduler,
    const uint8_t* data,
    size_t len) {

    if (!data || len < sizeof(ExtSubGhzSignal)) {
        FURI_LOG_W(TAG, "External Sub-GHz signal too short: %u bytes", (unsigned)len);
        return;
    }

    ExtSubGhzSignal sig;
    memcpy(&sig, data, sizeof(sig));

    if ((size_t)sig.data_len > len - sizeof(ExtSubGhzSignal)) {
        FURI_LOG_W(TAG, "External Sub-GHz signal truncated: data_len=%u, available=%u",
            sig.data_len, (unsigned)(len - sizeof(ExtSubGhzSignal)));
        // The header is intact; still a detection
    }

    // Frames that arrive while Sub-GHz is paused / switched off, or while the
    // source is Internal, are stale: the ESP32 was told to stop.
    furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
    bool off = scheduler->subghz_paused || scheduler->user_disabled_subghz ||
               scheduler->config.radio_sources.subghz_source == RadioSourceInternal;
    furi_mutex_release(scheduler->mutex);
    if (off || !scheduler->config.enable_subghz) return;

    // A busy channel refills the CC1101 FIFO continuously: forward at most one
    // capture per frequency every EXT_SUBGHZ_REPORT_MIN_INTERVAL_MS.
    // (Only this thread - the external radio worker - touches these fields.)
    uint32_t now = furi_get_tick();
    if (sig.frequency == scheduler->ext_subghz_last_report_freq &&
        scheduler->ext_subghz_last_report_time != 0 &&
        (now - scheduler->ext_subghz_last_report_time) <
            furi_ms_to_ticks(EXT_SUBGHZ_REPORT_MIN_INTERVAL_MS)) {
        return;
    }
    scheduler->ext_subghz_last_report_freq = sig.frequency;
    scheduler->ext_subghz_last_report_time = now ? now : 1;

    FlockSubGhzDetection detection = {
        .frequency = sig.frequency,
        .rssi = sig.rssi,
        // Passed through when it is a known SubGhzModulation value
        .modulation = (sig.modulation <= ModulationGFSK) ? sig.modulation : ModulationUnknown,
        .duration_ms = sig.duration_ms,
        .bandwidth = 0,
        .protocol_id = 0,  // not decoded
    };
    strncpy(detection.protocol_name, "EXT RAW", sizeof(detection.protocol_name) - 1);

    scheduler_subghz_callback_impl(&detection, SubGhzSignalUnknown, scheduler);
}

void scheduler_external_radio_callback(
    uint8_t cmd,
    const uint8_t* data,
    size_t len,
    void* context) {

    DetectionScheduler* scheduler = context;
    if (!scheduler || !scheduler->running) return;

    switch (cmd) {
    case ExtRadioRespBleDevice:
        // Route BLE device data to the BLE scanner
        if (scheduler->ble_internal) {
            ble_scanner_handle_external_device(scheduler->ble_internal, data, len);
        }
        break;

    case ExtRadioRespBleScanDone:
        // External BLE scan completed
        FURI_LOG_I(TAG, "External BLE scan completed");
        furi_mutex_acquire(scheduler->mutex, FuriWaitForever);
        scheduler->stats.ble_scans_completed++;
        furi_mutex_release(scheduler->mutex);
        scheduler->ext_ble_burst_running = false;
        break;

    case ExtRadioRespWifiNetwork:
    case ExtRadioRespWifiProbe:
    case ExtRadioRespWifiDeauth:
    case ExtRadioRespWifiScanDone: {
        // Route WiFi frames to the WiFi scanner (created lazily on connect)
        WifiScanner* wifi = scheduler->wifi;
        if (wifi) {
            wifi_scanner_handle_radio_data(wifi, cmd, data, len);
        }
        break;
    }

    case ExtRadioRespSubGhzSignal:
        scheduler_handle_ext_subghz_signal(scheduler, data, len);
        break;

    case ExtRadioRespNrf24Packet:
        // Sniffed nRF24 payloads have no consumer: there is no wire message
        // for them and no scanner analyses them. Logged, not forwarded.
        FURI_LOG_D(TAG, "nRF24 packet from external radio (%u bytes) - no consumer", (unsigned)len);
        break;

    case ExtRadioRespAck:
    case ExtRadioRespNack:
        // Replies to fire-and-forget commands (heartbeat, retune): nothing to do
        break;

    default:
        // Unknown or unhandled response - might be for another module
        FURI_LOG_D(TAG, "Unhandled external radio response: 0x%02X", cmd);
        break;
    }
}
