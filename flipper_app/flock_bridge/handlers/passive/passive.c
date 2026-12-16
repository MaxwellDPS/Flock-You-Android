/**
 * Passive listeners - config dispatch. See passive.h.
 */

#include "passive.h"
#include <furi.h>

#define TAG "FlockPassive"

// ============================================================================
// Hardware arbiter (handlers/hw_arbiter.h): probes on the worker thread and
// listener configs on the RX threads exclude each other per shared resource.
// The state is only touched inside a critical section that makes no call.
// ============================================================================

static FlockHwArbiter hw_arbiter = {.probe_resource = FlockHwNone};

static FlockHwResource probe_resource(uint8_t probe_msg_type) {
    switch (probe_msg_type) {
    case FlockMsgTypeWiegandReplayTx: return FlockHwPc0;   // D0 is PC0
    case FlockMsgTypeNrf24InjectTx:   return FlockHwNrf24;
    case FlockMsgTypeIrStrobeTx:      return FlockHwIr;
    case FlockMsgTypeSubGhzReplayTx:  return FlockHwSubGhz;
    default:                          return FlockHwNone;
    }
}

static FlockHwResource config_resource(uint8_t config_msg_type) {
    switch (config_msg_type) {
    case FlockMsgTypeGpioLoopMeasure: return FlockHwPc0;
    case FlockMsgTypeNrf24Config:     return FlockHwNrf24;
    case FlockMsgTypeIrConfig:        return FlockHwIr;
    case FlockMsgTypeSubGhzConfig:    return FlockHwSubGhz;
    default:                          return FlockHwNone; // NFC-V: no probe uses NFC
    }
}

bool flock_hw_probe_begin(uint8_t probe_msg_type, const char** refusal) {
    FlockHwResource resource = probe_resource(probe_msg_type);
    FURI_CRITICAL_ENTER();
    FlockHwVerdict verdict = flock_hw_arbiter_probe_begin(&hw_arbiter, resource);
    FURI_CRITICAL_EXIT();
    if (verdict == FlockHwGranted) return true;
    if (refusal) {
        switch (resource) {
        case FlockHwPc0:
            *refusal = "PC0 in use by the loop listener - stop it first";
            break;
        case FlockHwNrf24:
            *refusal = "nRF24 in use by the promiscuous sniffer - stop it first";
            break;
        case FlockHwIr:
            *refusal = "IR in use by the Opticom listener - stop it first";
            break;
        default:
            *refusal = "Sub-GHz in use by a listener profile - stop it first";
            break;
        }
    }
    return false;
}

void flock_hw_probe_end(void) {
    FURI_CRITICAL_ENTER();
    flock_hw_arbiter_probe_end(&hw_arbiter);
    FURI_CRITICAL_EXIT();
}

static bool listener_begin(FlockHwResource resource) {
    FURI_CRITICAL_ENTER();
    FlockHwVerdict verdict = flock_hw_arbiter_listener_begin(&hw_arbiter, resource);
    FURI_CRITICAL_EXIT();
    return verdict == FlockHwGranted;
}

static bool stop_all_begin(void) {
    FURI_CRITICAL_ENTER();
    FlockHwVerdict verdict = flock_hw_arbiter_stop_all_begin(&hw_arbiter);
    FURI_CRITICAL_EXIT();
    return verdict == FlockHwGranted;
}

static void stop_all_end(void) {
    FURI_CRITICAL_ENTER();
    flock_hw_arbiter_stop_all_end(&hw_arbiter);
    FURI_CRITICAL_EXIT();
}

// status: what the backend answered. A failed config leaves the listener as
// it was, so the claim state is left as it was too.
static void listener_end(FlockHwResource resource, uint8_t status) {
    int8_t state = -1;
    if (status == FlockPassiveListening) state = 1;
    if (status == FlockPassiveStopped) state = 0;
    FURI_CRITICAL_ENTER();
    flock_hw_arbiter_listener_end(&hw_arbiter, resource, state);
    FURI_CRITICAL_EXIT();
}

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

    // A probe that needs the same radio or pin may be running on the probe
    // worker: then the config, start or stop, is answered "busy" and the
    // backend is not called at all.
    FlockHwResource resource = config_resource(msg_type);
    bool granted = listener_begin(resource);

    switch (msg_type) {
    case FlockMsgTypeSubGhzConfig: {
        FlockSubGhzConfigPayload config;
        if (flock_protocol_parse_subghz_config(buffer, len, &config)) {
            probe_type = config.probe_type;
            status = granted ? flock_passive_subghz_config(app, &config) : FlockPassiveBusy;
        }
        break;
    }
    case FlockMsgTypeIrConfig: {
        FlockIrConfigPayload config;
        if (flock_protocol_parse_ir_config(buffer, len, &config)) {
            status = granted ? flock_passive_ir_config(app, config.detect_opticom != 0) :
                               FlockPassiveBusy;
        }
        break;
    }
    case FlockMsgTypeNrf24Config: {
        FlockNrf24ConfigPayload config;
        if (flock_protocol_parse_nrf24_config(buffer, len, &config)) {
            status = granted ? flock_passive_nrf24_config(app, config.promiscuous != 0) :
                               FlockPassiveBusy;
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
            status = granted ? flock_passive_gpio_config(app, config.enable != 0, window_ms) :
                               FlockPassiveBusy;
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

    // InvalidRequest and Busy changed nothing: the claim state stays as it was
    if (granted) listener_end(resource, status);

    FURI_LOG_I(TAG, "Passive config 0x%02X (probe %u) -> status %u", msg_type, probe_type, status);
    flock_passive_send_status(app, msg_type, probe_type, status);
}

bool flock_passive_stop_all(FlockBridgeApp* app) {
    if (!app) return true;

    // Not while a probe runs: it may be using the scheduler or the radio
    // board that the stops below go through. The caller tries again.
    if (!stop_all_begin()) return false;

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

    stop_all_end();
    return true;
}
