/** Exact-length correlated active-probe envelope parsing and serialization. */
#include "flock_protocol.h"
#include <string.h>

static uint16_t read_u16(const uint8_t* p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static uint32_t read_u32(const uint8_t* p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
           ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void write_u16(uint8_t* p, uint16_t value) {
    p[0] = value & 0xff;
    p[1] = (value >> 8) & 0xff;
}

static void write_u32(uint8_t* p, uint32_t value) {
    p[0] = value & 0xff;
    p[1] = (value >> 8) & 0xff;
    p[2] = (value >> 16) & 0xff;
    p[3] = (value >> 24) & 0xff;
}

static bool inner_type_valid(uint8_t type) {
    return type >= FlockMsgTypeLfProbeTx && type <= FlockMsgTypeNrf24InjectTx;
}

bool flock_protocol_parse_probe_request(
    const uint8_t* buffer, size_t length, FlockProbeRequest* request) {
    if (!buffer || !request) return false;
    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header) ||
        header.type != FlockMsgTypeProbeRequest || header.payload_length < 10 ||
        header.payload_length > FLOCK_MAX_PAYLOAD_SIZE ||
        length != FLOCK_HEADER_SIZE + (size_t)header.payload_length) return false;
    const uint8_t* p = buffer + FLOCK_HEADER_SIZE;
    request->op_id = (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
                     ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
    request->schema = p[4];
    request->inner_type = p[5];
    request->total_param_len = read_u16(p + 6);
    request->chunk_count = read_u16(p + 8);
    const uint16_t fragment_len = header.payload_length - 10;
    if (request->op_id == 0 || !flock_protocol_probe_schema_supported(request->schema) ||
        !inner_type_valid(request->inner_type) ||
        request->total_param_len > FLOCK_PROBE_MAX_PARAM_SIZE ||
        request->chunk_count == 0 || request->chunk_count > FLOCK_PROBE_MAX_CHUNKS ||
        fragment_len > 490 || fragment_len > request->total_param_len) return false;
    if (request->chunk_count == 1) return fragment_len == request->total_param_len;
    return fragment_len > 0 && request->total_param_len > fragment_len;
}

bool flock_protocol_parse_probe_chunk(
    const uint8_t* buffer, size_t length, FlockProbeChunk* chunk) {
    if (!buffer || !chunk) return false;
    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header) ||
        header.type != FlockMsgTypeProbeChunk || header.payload_length < 6 ||
        header.payload_length > FLOCK_MAX_PAYLOAD_SIZE ||
        length != FLOCK_HEADER_SIZE + (size_t)header.payload_length) return false;
    const uint8_t* p = buffer + FLOCK_HEADER_SIZE;
    chunk->op_id = (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
                   ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
    chunk->chunk_index = read_u16(p + 4);
    return chunk->op_id != 0 && chunk->chunk_index > 0 &&
           chunk->chunk_index < FLOCK_PROBE_MAX_CHUNKS;
}

bool flock_protocol_parse_probe_cancel(const uint8_t* buffer, size_t length, uint32_t* op_id) {
    if (!buffer || !op_id) return false;
    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header) ||
        header.type != FlockMsgTypeProbeCancel || header.payload_length != 4 ||
        length != FLOCK_HEADER_SIZE + 4) return false;
    const uint8_t* p = buffer + FLOCK_HEADER_SIZE;
    *op_id = (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
             ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
    return *op_id != 0;
}

bool flock_protocol_probe_observation_fits(
    uint16_t emitted_count, uint32_t aggregate_bytes, uint16_t data_len) {
    return emitted_count < FLOCK_PROBE_MAX_OBSERVATIONS &&
           data_len <= FLOCK_PROBE_OBSERVATION_DATA_MAX &&
           aggregate_bytes <= FLOCK_PROBE_MAX_OBSERVATION_BYTES &&
           data_len <= FLOCK_PROBE_MAX_OBSERVATION_BYTES - aggregate_bytes;
}

static void write_header(uint8_t* buffer, uint8_t type, uint16_t payload_length) {
    buffer[0] = FLOCK_PROTOCOL_VERSION;
    buffer[1] = type;
    write_u16(buffer + 2, payload_length);
}

size_t flock_protocol_create_probe_result(
    uint32_t op_id, uint8_t schema, uint8_t inner_type, FlockProbeResult result,
    uint8_t error_code, uint32_t firmware_uptime_ms, const char* detail,
    uint8_t* buffer, size_t buffer_size) {
    if (!buffer || op_id == 0 || !flock_protocol_probe_schema_supported(schema) ||
        !inner_type_valid(inner_type) || result > FlockProbeResultInterrupted) return 0;
    size_t detail_len = 0;
    if (detail) {
        while (detail_len < FLOCK_PROBE_RESULT_DETAIL_MAX && detail[detail_len] != '\0') detail_len++;
    }
    const size_t payload_len = 13 + detail_len;
    if (buffer_size < FLOCK_HEADER_SIZE + payload_len) return 0;
    write_header(buffer, FlockMsgTypeProbeResult, payload_len);
    uint8_t* p = buffer + FLOCK_HEADER_SIZE;
    write_u32(p, op_id);
    p[4] = schema;
    p[5] = inner_type;
    p[6] = result;
    p[7] = error_code;
    write_u32(p + 8, firmware_uptime_ms);
    p[12] = detail_len;
    if (detail_len) memcpy(p + 13, detail, detail_len);
    return FLOCK_HEADER_SIZE + payload_len;
}

size_t flock_protocol_create_probe_observation(
    uint32_t op_id, uint8_t schema, uint8_t inner_type, FlockProbeObservationType observation_type,
    uint8_t flags, uint32_t observed_uptime_ms, const uint8_t* data, uint16_t data_len,
    uint8_t* buffer, size_t buffer_size) {
    if (!buffer || op_id == 0 || !flock_protocol_probe_schema_supported(schema) ||
        !inner_type_valid(inner_type) || data_len > FLOCK_PROBE_OBSERVATION_DATA_MAX ||
        (data_len > 0 && !data) || buffer_size < FLOCK_HEADER_SIZE + 14 + (size_t)data_len) return 0;
    write_header(buffer, FlockMsgTypeProbeObservation, 14 + data_len);
    uint8_t* p = buffer + FLOCK_HEADER_SIZE;
    write_u32(p, op_id);
    p[4] = schema;
    p[5] = inner_type;
    p[6] = observation_type;
    p[7] = flags;
    write_u32(p + 8, observed_uptime_ms);
    write_u16(p + 12, data_len);
    if (data_len) memcpy(p + 14, data, data_len);
    return FLOCK_HEADER_SIZE + 14 + data_len;
}

size_t flock_protocol_create_rf_output_event_data(
    uint8_t event, uint32_t frequency_hz, uint16_t planned_duration_ms, uint8_t stop_reason,
    uint8_t* data, size_t data_size) {
    if (!data || data_size < 8 ||
        (event != FlockProbeRfOutputStart && event != FlockProbeRfOutputStop) ||
        stop_reason > FlockProbeRfStopHardwareError) return 0;
    data[0] = event;
    write_u32(data + 1, frequency_hz);
    write_u16(data + 5, planned_duration_ms);
    data[7] = stop_reason;
    return 8;
}

bool flock_protocol_parse_rf_output_event_data(
    const uint8_t* data, size_t data_size, uint8_t* event, uint32_t* frequency_hz,
    uint16_t* planned_duration_ms, uint8_t* stop_reason) {
    if (!data || data_size != 8 || !event || !frequency_hz || !planned_duration_ms || !stop_reason) {
        return false;
    }
    if ((data[0] != FlockProbeRfOutputStart && data[0] != FlockProbeRfOutputStop) ||
        data[7] > FlockProbeRfStopHardwareError) return false;
    *event = data[0];
    *frequency_hz = read_u32(data + 1);
    *planned_duration_ms = read_u16(data + 5);
    *stop_reason = data[7];
    return true;
}

size_t flock_protocol_create_tpms_listen_window_data(
    uint8_t phase, uint8_t window_status, uint32_t frequency_hz, uint16_t actual_duration_ms,
    uint8_t emitted_decoder_frames, uint16_t preset_mask, uint8_t* data, size_t data_size) {
    if (!data || data_size < 11 ||
        (phase != FlockProbeTpmsPhasePre && phase != FlockProbeTpmsPhasePost) ||
        window_status < FlockProbeTpmsWindowComplete ||
        window_status > FlockProbeTpmsWindowCoverageUnknown) return 0;
    data[0] = phase;
    data[1] = window_status;
    write_u32(data + 2, frequency_hz);
    write_u16(data + 6, actual_duration_ms);
    data[8] = emitted_decoder_frames;
    write_u16(data + 9, preset_mask);
    return 11;
}

bool flock_protocol_parse_tpms_listen_window_data(
    const uint8_t* data, size_t data_size, uint8_t* phase, uint8_t* window_status,
    uint32_t* frequency_hz, uint16_t* actual_duration_ms, uint8_t* emitted_decoder_frames,
    uint16_t* preset_mask) {
    if (!data || data_size != 11 || !phase || !window_status || !frequency_hz ||
        !actual_duration_ms || !emitted_decoder_frames || !preset_mask) return false;
    if ((data[0] != FlockProbeTpmsPhasePre && data[0] != FlockProbeTpmsPhasePost) ||
        data[1] < FlockProbeTpmsWindowComplete ||
        data[1] > FlockProbeTpmsWindowCoverageUnknown) return false;
    *phase = data[0];
    *window_status = data[1];
    *frequency_hz = read_u32(data + 2);
    *actual_duration_ms = read_u16(data + 6);
    *emitted_decoder_frames = data[8];
    *preset_mask = read_u16(data + 9);
    return true;
}
