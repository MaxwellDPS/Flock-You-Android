/**
 * Protocol Serialization
 *
 * Serializes scan results and responses into wire format.
 */

#include "flock_protocol.h"
#include <string.h>

#define HEADER_SIZE FLOCK_HEADER_SIZE

// ============================================================================
// Helper Functions
// ============================================================================

static void write_header(uint8_t* buffer, uint8_t type, uint16_t payload_length) {
    buffer[0] = FLOCK_PROTOCOL_VERSION;
    buffer[1] = type;
    buffer[2] = (uint8_t)(payload_length & 0xFF);
    buffer[3] = (uint8_t)((payload_length >> 8) & 0xFF);
}

// ============================================================================
// WiFi Serialization
// ============================================================================

size_t flock_protocol_serialize_wifi_result(
    const FlockWifiScanResult* result,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!result || !buffer) return 0;

    uint8_t count_for_size = result->network_count;
    if (count_for_size > MAX_WIFI_NETWORKS) {
        count_for_size = MAX_WIFI_NETWORKS;
    }
    size_t payload_size = 5 + (count_for_size * sizeof(FlockWifiNetwork));
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeWifiScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    *p++ = (uint8_t)(result->timestamp & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 24) & 0xFF);

    uint8_t safe_count = result->network_count;
    if (safe_count > MAX_WIFI_NETWORKS) {
        safe_count = MAX_WIFI_NETWORKS;
    }
    *p++ = safe_count;

    for (uint8_t i = 0; i < safe_count; i++) {
        memcpy(p, &result->networks[i], sizeof(FlockWifiNetwork));
        p += sizeof(FlockWifiNetwork);
    }

    return total_size;
}

// ============================================================================
// Sub-GHz Serialization
// ============================================================================

// Never sent by the firmware, and without a signal-type tail: see flock_protocol.h.
size_t flock_protocol_serialize_subghz_result(
    const FlockSubGhzScanResult* result,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!result || !buffer) return 0;

    uint8_t count_for_size = result->detection_count;
    if (count_for_size > MAX_SUBGHZ_DETECTIONS) {
        count_for_size = MAX_SUBGHZ_DETECTIONS;
    }
    size_t payload_size = 13 + (count_for_size * sizeof(FlockSubGhzDetection));
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeSubGhzScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    *p++ = (uint8_t)(result->timestamp & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 24) & 0xFF);

    *p++ = (uint8_t)(result->frequency_start & 0xFF);
    *p++ = (uint8_t)((result->frequency_start >> 8) & 0xFF);
    *p++ = (uint8_t)((result->frequency_start >> 16) & 0xFF);
    *p++ = (uint8_t)((result->frequency_start >> 24) & 0xFF);

    *p++ = (uint8_t)(result->frequency_end & 0xFF);
    *p++ = (uint8_t)((result->frequency_end >> 8) & 0xFF);
    *p++ = (uint8_t)((result->frequency_end >> 16) & 0xFF);
    *p++ = (uint8_t)((result->frequency_end >> 24) & 0xFF);

    uint8_t safe_count = result->detection_count;
    if (safe_count > MAX_SUBGHZ_DETECTIONS) {
        safe_count = MAX_SUBGHZ_DETECTIONS;
    }
    *p++ = safe_count;

    for (uint8_t i = 0; i < safe_count; i++) {
        memcpy(p, &result->detections[i], sizeof(FlockSubGhzDetection));
        p += sizeof(FlockSubGhzDetection);
    }

    return total_size;
}

// ============================================================================
// Sub-GHz Scan Status Serialization
// ============================================================================

size_t flock_protocol_serialize_subghz_status(
    const FlockSubGhzScanStatus* status,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!status || !buffer) return 0;

    size_t payload_size = sizeof(FlockSubGhzScanStatus);
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeSubGhzScanStatus, payload_size);
    memcpy(buffer + HEADER_SIZE, status, payload_size);

    return total_size;
}

size_t flock_protocol_serialize_subghz_status_with_floor(
    const FlockSubGhzScanStatus* status,
    const FlockSubGhzFloor* floor,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!floor) return flock_protocol_serialize_subghz_status(status, buffer, buffer_size);
    if (!status || !buffer) return 0;

    size_t payload_size = sizeof(FlockSubGhzScanStatus) + FLOCK_SUBGHZ_FLOOR_TAIL_SIZE;
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeSubGhzScanStatus, (uint16_t)payload_size);
    memcpy(buffer + HEADER_SIZE, status, sizeof(FlockSubGhzScanStatus));

    uint8_t* p = buffer + HEADER_SIZE + sizeof(FlockSubGhzScanStatus);
    *p++ = FLOCK_SUBGHZ_FLOOR_TAIL_VERSION;
    *p++ = (uint8_t)(floor->frequency & 0xFF);
    *p++ = (uint8_t)((floor->frequency >> 8) & 0xFF);
    *p++ = (uint8_t)((floor->frequency >> 16) & 0xFF);
    *p++ = (uint8_t)((floor->frequency >> 24) & 0xFF);
    *p++ = (uint8_t)floor->floor_dbm;
    *p++ = floor->samples;
    *p++ = floor->decodes;
    *p++ = floor->preset;

    return total_size;
}

// ============================================================================
// Status Serialization
// ============================================================================

size_t flock_protocol_serialize_status(
    const FlockStatusResponse* status,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!status || !buffer) return 0;

    size_t payload_size = sizeof(FlockStatusResponse);
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeStatusResponse, payload_size);
    memcpy(buffer + HEADER_SIZE, status, payload_size);

    return total_size;
}

size_t flock_protocol_serialize_status_with_probe_tail(
    const FlockStatusResponse* status,
    const FlockProbeStatusTail* tail,
    uint8_t* buffer,
    size_t buffer_size) {
    if (!tail || buffer_size < HEADER_SIZE + sizeof(FlockStatusResponse) + sizeof(FlockProbeStatusTail)) {
        return 0;
    }
    size_t prefix = flock_protocol_serialize_status(status, buffer, buffer_size);
    if (prefix != HEADER_SIZE + sizeof(FlockStatusResponse)) return 0;
    memcpy(buffer + prefix, tail, sizeof(FlockProbeStatusTail));
    buffer[2] = (sizeof(FlockStatusResponse) + sizeof(FlockProbeStatusTail)) & 0xff;
    buffer[3] = (sizeof(FlockStatusResponse) + sizeof(FlockProbeStatusTail)) >> 8;
    return prefix + sizeof(FlockProbeStatusTail);
}

// ============================================================================
// WIPS Alert Serialization
// ============================================================================

size_t flock_protocol_serialize_wips_alert(
    const FlockWipsAlert* alert,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!alert || !buffer) return 0;

    size_t payload_size = sizeof(FlockWipsAlert);
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeWipsAlert, payload_size);
    memcpy(buffer + HEADER_SIZE, alert, payload_size);

    return total_size;
}

// ============================================================================
// BLE Serialization
// ============================================================================

size_t flock_protocol_serialize_ble_result(
    const FlockBleScanResult* result,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!result || !buffer) return 0;

    uint8_t count_for_size = result->device_count;
    if (count_for_size > MAX_BLE_DEVICES) {
        count_for_size = MAX_BLE_DEVICES;
    }
    size_t payload_size = 5 + (count_for_size * sizeof(FlockBleDevice));
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeBleScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    *p++ = (uint8_t)(result->timestamp & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 24) & 0xFF);

    uint8_t safe_count = result->device_count;
    if (safe_count > MAX_BLE_DEVICES) {
        safe_count = MAX_BLE_DEVICES;
    }
    *p++ = safe_count;

    for (uint8_t i = 0; i < safe_count; i++) {
        memcpy(p, &result->devices[i], sizeof(FlockBleDevice));
        p += sizeof(FlockBleDevice);
    }

    return total_size;
}

// ============================================================================
// IR Serialization
// ============================================================================

size_t flock_protocol_serialize_ir_result(
    const FlockIrScanResult* result,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!result || !buffer) return 0;

    uint8_t count_for_size = result->detection_count;
    if (count_for_size > MAX_IR_DETECTIONS) {
        count_for_size = MAX_IR_DETECTIONS;
    }
    size_t payload_size = 5 + (count_for_size * sizeof(FlockIrDetection));
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeIrScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    *p++ = (uint8_t)(result->timestamp & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 24) & 0xFF);

    uint8_t safe_count = result->detection_count;
    if (safe_count > MAX_IR_DETECTIONS) {
        safe_count = MAX_IR_DETECTIONS;
    }
    *p++ = safe_count;

    for (uint8_t i = 0; i < safe_count; i++) {
        memcpy(p, &result->detections[i], sizeof(FlockIrDetection));
        p += sizeof(FlockIrDetection);
    }

    return total_size;
}

// ============================================================================
// NFC Serialization
// ============================================================================

size_t flock_protocol_serialize_nfc_result(
    const FlockNfcScanResult* result,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!result || !buffer) return 0;

    uint8_t count_for_size = result->detection_count;
    if (count_for_size > MAX_NFC_DETECTIONS) {
        count_for_size = MAX_NFC_DETECTIONS;
    }
    size_t payload_size = 5 + (count_for_size * sizeof(FlockNfcDetection));
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeNfcScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    *p++ = (uint8_t)(result->timestamp & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((result->timestamp >> 24) & 0xFF);

    uint8_t safe_count = result->detection_count;
    if (safe_count > MAX_NFC_DETECTIONS) {
        safe_count = MAX_NFC_DETECTIONS;
    }
    *p++ = safe_count;

    for (uint8_t i = 0; i < safe_count; i++) {
        memcpy(p, &result->detections[i], sizeof(FlockNfcDetection));
        p += sizeof(FlockNfcDetection);
    }

    return total_size;
}

// ============================================================================
// Heartbeat & Error
// ============================================================================

size_t flock_protocol_create_heartbeat(uint8_t* buffer, size_t buffer_size) {
    if (!buffer || buffer_size < HEADER_SIZE) return 0;

    write_header(buffer, FlockMsgTypeHeartbeat, 0);
    return HEADER_SIZE;
}

size_t flock_protocol_create_probe_done(uint8_t probe_type, uint8_t* buffer, size_t buffer_size) {
    if (!buffer || buffer_size < HEADER_SIZE + 1) return 0;

    write_header(buffer, FlockMsgTypeProbeDone, 1);
    buffer[HEADER_SIZE] = probe_type;
    return HEADER_SIZE + 1;
}

size_t flock_protocol_create_error(
    uint8_t error_code,
    const char* message,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!buffer) return 0;

    size_t msg_len = message ? strlen(message) : 0;
    if (msg_len > 64) msg_len = 64;

    size_t payload_size = 1 + msg_len;
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeError, payload_size);

    buffer[HEADER_SIZE] = error_code;
    if (msg_len > 0) {
        memcpy(buffer + HEADER_SIZE + 1, message, msg_len);
    }

    return total_size;
}

// ============================================================================
// Lightweight Single-Detection Serializers (stack-friendly)
// ============================================================================

size_t flock_protocol_serialize_single_subghz(
    uint32_t timestamp,
    const FlockSubGhzDetection* detection,
    uint8_t signal_type,
    const FlockSubGhzIdentity* identity,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!detection || !buffer) return 0;

    // Identity tail when any flag is set: an identity (flag bit 0 = present),
    // or only the rolling-code flag of a frame with no stable part
    bool with_identity = identity && identity->flags != 0;

    // Payload: timestamp(4) + freq_start(4) + freq_end(4) + count(1) + detection
    //          + signal-type tail (1 byte per detection, see flock_protocol.h)
    //          + identity tail (optional)
    size_t payload_size = 13 + sizeof(FlockSubGhzDetection) + 1 +
                          (with_identity ? FLOCK_SUBGHZ_IDENTITY_TAIL_SIZE : 0);
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeSubGhzScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    // Timestamp
    *p++ = (uint8_t)(timestamp & 0xFF);
    *p++ = (uint8_t)((timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 24) & 0xFF);

    // frequency_start = detection->frequency
    *p++ = (uint8_t)(detection->frequency & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 8) & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 16) & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 24) & 0xFF);

    // frequency_end = detection->frequency
    *p++ = (uint8_t)(detection->frequency & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 8) & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 16) & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 24) & 0xFF);

    // detection_count = 1
    *p++ = 1;

    // Copy the single detection
    memcpy(p, detection, sizeof(FlockSubGhzDetection));
    p += sizeof(FlockSubGhzDetection);

    // Signal-type tail
    *p++ = signal_type;

    // Identity tail
    if (with_identity) {
        *p++ = FLOCK_SUBGHZ_IDENTITY_TAIL_VERSION;
        *p++ = identity->flags;
        for (uint8_t i = 0; i < 8; i++) {
            *p++ = (uint8_t)((identity->hash >> (8 * i)) & 0xFF);
        }
    }

    return total_size;
}

size_t flock_protocol_serialize_subghz_decoded(
    uint32_t timestamp,
    const FlockSubGhzDetection* detection,
    const char* decoded_text,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!detection || !decoded_text || !buffer) return 0;

    size_t text_len = strlen(decoded_text);
    if (text_len > FLOCK_SUBGHZ_DECODED_TEXT_MAX) {
        text_len = FLOCK_SUBGHZ_DECODED_TEXT_MAX;
    }

    size_t payload_size = sizeof(FlockSubGhzDecodedHeader) + text_len;
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeSubGhzDecoded, (uint16_t)payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    // Timestamp
    *p++ = (uint8_t)(timestamp & 0xFF);
    *p++ = (uint8_t)((timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 24) & 0xFF);

    // Frequency
    *p++ = (uint8_t)(detection->frequency & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 8) & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 16) & 0xFF);
    *p++ = (uint8_t)((detection->frequency >> 24) & 0xFF);

    *p++ = (uint8_t)detection->rssi;
    *p++ = detection->protocol_id;
    *p++ = (uint8_t)text_len;

    memcpy(p, detection->protocol_name, sizeof(detection->protocol_name));
    p += sizeof(detection->protocol_name);

    memcpy(p, decoded_text, text_len);

    return total_size;
}

size_t flock_protocol_serialize_single_ble(
    uint32_t timestamp,
    const FlockBleDevice* device,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!device || !buffer) return 0;

    // Payload: timestamp(4) + count(1) + device
    size_t payload_size = 5 + sizeof(FlockBleDevice);
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeBleScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    // Timestamp
    *p++ = (uint8_t)(timestamp & 0xFF);
    *p++ = (uint8_t)((timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 24) & 0xFF);

    // device_count = 1
    *p++ = 1;

    // Copy the single device
    memcpy(p, device, sizeof(FlockBleDevice));

    return total_size;
}

size_t flock_protocol_serialize_single_wifi(
    uint32_t timestamp,
    const FlockWifiNetwork* network,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!network || !buffer) return 0;

    // Payload: timestamp(4) + count(1) + network
    size_t payload_size = 5 + sizeof(FlockWifiNetwork);
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeWifiScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    // Timestamp
    *p++ = (uint8_t)(timestamp & 0xFF);
    *p++ = (uint8_t)((timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 24) & 0xFF);

    // network_count = 1
    *p++ = 1;

    // Copy the single network
    memcpy(p, network, sizeof(FlockWifiNetwork));

    return total_size;
}

size_t flock_protocol_serialize_single_ir(
    uint32_t timestamp,
    const FlockIrDetection* detection,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!detection || !buffer) return 0;

    // Payload: timestamp(4) + count(1) + detection
    size_t payload_size = 5 + sizeof(FlockIrDetection);
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeIrScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    // Timestamp
    *p++ = (uint8_t)(timestamp & 0xFF);
    *p++ = (uint8_t)((timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 24) & 0xFF);

    // detection_count = 1
    *p++ = 1;

    // Copy the single detection
    memcpy(p, detection, sizeof(FlockIrDetection));

    return total_size;
}

size_t flock_protocol_serialize_single_nfc(
    uint32_t timestamp,
    const FlockNfcDetection* detection,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!detection || !buffer) return 0;

    // Payload: timestamp(4) + count(1) + detection
    size_t payload_size = 5 + sizeof(FlockNfcDetection);
    size_t total_size = HEADER_SIZE + payload_size;

    if (buffer_size < total_size) return 0;

    write_header(buffer, FlockMsgTypeNfcScanResult, payload_size);

    uint8_t* p = buffer + HEADER_SIZE;

    // Timestamp
    *p++ = (uint8_t)(timestamp & 0xFF);
    *p++ = (uint8_t)((timestamp >> 8) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 16) & 0xFF);
    *p++ = (uint8_t)((timestamp >> 24) & 0xFF);

    // detection_count = 1
    *p++ = 1;

    // Copy the single detection
    memcpy(p, detection, sizeof(FlockNfcDetection));

    return total_size;
}

// ============================================================================
// Passive Listener Messages (0x45-0x48)
// ============================================================================
// Written field by field, little-endian, so the wire layout does not depend on
// struct packing.

static uint8_t* put_u16(uint8_t* p, uint16_t v) {
    *p++ = (uint8_t)(v & 0xFF);
    *p++ = (uint8_t)((v >> 8) & 0xFF);
    return p;
}

static uint8_t* put_u32(uint8_t* p, uint32_t v) {
    *p++ = (uint8_t)(v & 0xFF);
    *p++ = (uint8_t)((v >> 8) & 0xFF);
    *p++ = (uint8_t)((v >> 16) & 0xFF);
    *p++ = (uint8_t)((v >> 24) & 0xFF);
    return p;
}

#define SUBGHZ_ACTIVITY_PAYLOAD  16
#define NRF24_DEVICE_PAYLOAD     11
#define LOOP_MEASUREMENT_PAYLOAD 11
#define PASSIVE_STATUS_PAYLOAD   3

size_t flock_protocol_serialize_subghz_activity(
    const FlockSubGhzActivity* activity,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!activity || !buffer || buffer_size < HEADER_SIZE + SUBGHZ_ACTIVITY_PAYLOAD) return 0;

    write_header(buffer, FlockMsgTypeSubGhzActivity, SUBGHZ_ACTIVITY_PAYLOAD);
    uint8_t* p = buffer + HEADER_SIZE;
    *p++ = activity->probe_type;
    p = put_u32(p, activity->frequency);
    *p++ = (uint8_t)activity->rssi_avg;
    *p++ = (uint8_t)activity->rssi_peak;
    *p++ = activity->duty_pct > 100 ? 100 : activity->duty_pct;
    p = put_u16(p, activity->burst_count);
    p = put_u16(p, activity->burst_mean_ms);
    p = put_u16(p, activity->burst_period_ms);
    p = put_u16(p, activity->window_ms);
    return (size_t)(p - buffer);
}

size_t flock_protocol_serialize_nrf24_device(
    const FlockNrf24Device* device,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!device || !buffer || buffer_size < HEADER_SIZE + NRF24_DEVICE_PAYLOAD) return 0;

    write_header(buffer, FlockMsgTypeNrf24Device, NRF24_DEVICE_PAYLOAD);
    uint8_t* p = buffer + HEADER_SIZE;
    memcpy(p, device->address, sizeof(device->address));
    p += sizeof(device->address);
    *p++ = device->address_len > 5 ? 5 : device->address_len;
    *p++ = device->channel;
    p = put_u16(p, device->packet_count);
    *p++ = device->device_type;
    *p++ = device->flags;
    return (size_t)(p - buffer);
}

size_t flock_protocol_serialize_loop_measurement(
    const FlockLoopMeasurement* measurement,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!measurement || !buffer || buffer_size < HEADER_SIZE + LOOP_MEASUREMENT_PAYLOAD) return 0;

    write_header(buffer, FlockMsgTypeLoopMeasurement, LOOP_MEASUREMENT_PAYLOAD);
    uint8_t* p = buffer + HEADER_SIZE;
    p = put_u32(p, measurement->frequency_hz);
    p = put_u32(p, measurement->edge_count);
    p = put_u16(p, measurement->window_ms);
    *p++ = measurement->stable ? 1 : 0;
    return (size_t)(p - buffer);
}

size_t flock_protocol_serialize_passive_status(
    const FlockPassiveStatus* status,
    uint8_t* buffer,
    size_t buffer_size) {

    if (!status || !buffer || buffer_size < HEADER_SIZE + PASSIVE_STATUS_PAYLOAD) return 0;

    write_header(buffer, FlockMsgTypePassiveStatus, PASSIVE_STATUS_PAYLOAD);
    uint8_t* p = buffer + HEADER_SIZE;
    *p++ = status->config_msg_type;
    *p++ = status->probe_type;
    *p++ = status->status;
    return (size_t)(p - buffer);
}
