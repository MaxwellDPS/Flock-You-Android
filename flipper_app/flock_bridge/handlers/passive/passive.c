/**
 * Passive listeners - config dispatch. See passive.h.
 */

#include "passive.h"
#include <furi.h>

#define TAG "FlockPassive"

bool flock_passive_is_config_message(uint8_t type) {
    switch (type) {
    case FlockMsgTypeSubGhzConfig:
    case FlockMsgTypeIrConfig:
    case FlockMsgTypeNrf24Config:
    case FlockMsgTypeGpioLoopMeasure:
    case FlockMsgTypeNfcVConfig:
        return true;
    default:
        return false;
    }
}

void flock_passive_send_status(
    FlockBridgeApp* app,
    uint8_t config_msg_type,
    uint8_t probe_type,
    uint8_t status) {

    if (!app) return;

    FlockPassiveStatus reply = {
        .config_msg_type = config_msg_type,
        .probe_type = probe_type,
        .status = status,
    };

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    size_t len = flock_protocol_serialize_passive_status(
        &reply, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }
    furi_mutex_release(app->mutex);
}

void flock_passive_handle_config(
    FlockBridgeApp* app,
    uint8_t msg_type,
    const uint8_t* buffer,
    size_t len) {

    if (!app || !buffer) return;

    // probe_type is only meaningful for the Sub-GHz config; 0 otherwise
    uint8_t probe_type = 0;
    uint8_t status = FlockPassiveInvalidRequest;

    switch (msg_type) {
    case FlockMsgTypeSubGhzConfig: {
        FlockSubGhzConfigPayload config;
        if (flock_protocol_parse_subghz_config(buffer, len, &config)) {
            probe_type = config.probe_type;
            status = flock_passive_subghz_config(app, &config);
        }
        break;
    }
    case FlockMsgTypeIrConfig: {
        FlockIrConfigPayload config;
        if (flock_protocol_parse_ir_config(buffer, len, &config)) {
            status = flock_passive_ir_config(app, config.detect_opticom != 0);
        }
        break;
    }
    case FlockMsgTypeNrf24Config: {
        FlockNrf24ConfigPayload config;
        if (flock_protocol_parse_nrf24_config(buffer, len, &config)) {
            status = flock_passive_nrf24_config(app, config.promiscuous != 0);
        }
        break;
    }
    case FlockMsgTypeGpioLoopMeasure: {
        FlockGpioLoopMeasurePayload config;
        if (flock_protocol_parse_gpio_loop_measure(buffer, len, &config)) {
            uint16_t window_ms = config.window_ms;
            if (window_ms == 0) window_ms = FLOCK_LOOP_WINDOW_DEFAULT_MS;
            if (window_ms < FLOCK_LOOP_WINDOW_MIN_MS) window_ms = FLOCK_LOOP_WINDOW_MIN_MS;
            if (window_ms > FLOCK_LOOP_WINDOW_MAX_MS) window_ms = FLOCK_LOOP_WINDOW_MAX_MS;
            status = flock_passive_gpio_config(app, config.enable != 0, window_ms);
        }
        break;
    }
    case FlockMsgTypeNfcVConfig: {
        FlockNfcVConfigPayload config;
        if (flock_protocol_parse_nfcv_config(buffer, len, &config)) {
            status = flock_passive_nfc_config(app, config.enable != 0);
        }
        break;
    }
    default:
        // Not a passive config: the dispatcher should not have called us
        FURI_LOG_W(TAG, "Not a passive config: 0x%02X", msg_type);
        break;
    }

    FURI_LOG_I(TAG, "Passive config 0x%02X (probe %u) -> status %u", msg_type, probe_type, status);
    flock_passive_send_status(app, msg_type, probe_type, status);
}

void flock_passive_stop_all(FlockBridgeApp* app) {
    if (!app) return;

    FlockSubGhzConfigPayload stop = {
        .probe_type = FlockSubGhzProbeStop,
        .frequency = 0,
        .modulation = 0,
    };
    flock_passive_subghz_config(app, &stop);
    flock_passive_ir_config(app, false);
    flock_passive_nrf24_config(app, false);
    flock_passive_gpio_config(app, false, FLOCK_LOOP_WINDOW_DEFAULT_MS);
    flock_passive_nfc_config(app, false);
}
