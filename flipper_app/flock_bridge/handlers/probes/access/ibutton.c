/**
 * iButton Emulation Probe
 *
 * Dallas 1-Wire iButton emulation for access control research.
 */

#include "../probes.h"
#include <furi.h>
#include <string.h>

#define TAG "ProbeIButton"

void handle_ibutton_emulate(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockIButtonPayload ibutton_payload;
    if (!flock_protocol_parse_ibutton(buffer, length, &ibutton_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid iButton parameters");
        return;
    }

    FURI_LOG_I(TAG, "iButton Emulate: %02X:%02X:%02X:%02X:%02X:%02X:%02X:%02X",
        ibutton_payload.key_id[0], ibutton_payload.key_id[1], ibutton_payload.key_id[2],
        ibutton_payload.key_id[3], ibutton_payload.key_id[4], ibutton_payload.key_id[5],
        ibutton_payload.key_id[6], ibutton_payload.key_id[7]);

    // Validate family code
    uint8_t family_code = ibutton_payload.key_id[0];
    if (family_code != 0x01 && family_code != 0x02 && family_code != 0x08) {
        FURI_LOG_W(TAG, "iButton: unusual family code 0x%02X", family_code);
    }

    // Calculate and validate CRC8 (Dallas 1-Wire CRC)
    uint8_t crc = 0;
    for (int i = 0; i < 7; i++) {
        uint8_t byte = ibutton_payload.key_id[i];
        for (int j = 0; j < 8; j++) {
            uint8_t mix = (crc ^ byte) & 0x01;
            crc >>= 1;
            if (mix) crc ^= 0x8C;
            byte >>= 1;
        }
    }
    if (crc != ibutton_payload.key_id[7]) {
        FURI_LOG_W(TAG, "iButton: CRC mismatch (calc=0x%02X, provided=0x%02X)",
            crc, ibutton_payload.key_id[7]);
    }

    // Not implemented: a real DS1990A emulation must act as a 1-Wire slave
    // (wait for the reader's reset pulse, answer with presence, then serve the
    // ROM on a Read/Search ROM command with microsecond timing). The previous
    // code just clocked the ROM out on a timer and reported success. Until it
    // is built on the firmware's 1-Wire slave / iButton worker, refuse.
    FURI_LOG_W(TAG, "iButton emulation not implemented");
    flock_probe_send_error(app, FLOCK_ERR_NOT_IMPLEMENTED, "iButton emulation not implemented");
}
