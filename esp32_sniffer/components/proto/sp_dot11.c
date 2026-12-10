#include "sp_dot11.h"

#include "sp_thin.h"

/* Frame control: byte 0 = version (bits 0-1), type (2-3), subtype (4-7);
 * byte 1 = flags: ToDS 0x01, FromDS 0x02, ... Order/+HTC 0x80.
 * (IEEE 802.11-2020, 9.2.4.1) */
#define FC_TYPE_MGMT 0
#define FC_TYPE_CTRL 1
#define FC_TYPE_DATA 2

#define MGMT_BEACON 8
#define MGMT_DISASSOC 10
#define MGMT_DEAUTH 12
#define CTRL_RTS 11
#define CTRL_CTS 12

uint16_t sp_dot11_data_hdr_len(const uint8_t *frame)
{
    uint16_t n = 24;
    bool qos = (frame[0] & 0x80) != 0; /* data subtypes 8..15 carry QoS Control */
    if ((frame[1] & 0x03) == 0x03) {
        n += 6; /* address 4 */
    }
    if (qos) {
        n += 2;
        if (frame[1] & 0x80) {
            n += 4; /* HT Control */
        }
    }
    return n;
}

void sp_dot11_classify(const uint8_t *frame, size_t len, uint16_t snaplen, sp_w_verdict_t *v)
{
    v->kind = SP_W_DROP;
    v->keep_len = 0;
    v->truncated = false;
    v->has_key = false;
    v->thin_key = 0;

    if (len < 10 || (frame[0] & 0x03) != 0) {
        return; /* shorter than the shortest frame (CTS), or not protocol version 0 */
    }
    uint8_t type = (frame[0] >> 2) & 0x03;
    uint8_t subtype = frame[0] >> 4;
    size_t keep = len;

    switch (type) {
    case FC_TYPE_MGMT:
        if (subtype == MGMT_DEAUTH || subtype == MGMT_DISASSOC) {
            v->kind = SP_W_PRIORITY;
        } else if (subtype == MGMT_BEACON) {
            v->kind = SP_W_BEACON;
            if (len >= 22) { /* address 3 = BSSID at offset 16 */
                v->thin_key = sp_hash64(SP_HASH_INIT, frame + 16, 6);
                v->has_key = true;
            }
        } else {
            v->kind = SP_W_MGMT;
        }
        if (keep > snaplen) {
            keep = snaplen;
        }
        break;
    case FC_TYPE_CTRL:
        if (subtype == CTRL_RTS) {
            keep = 16; /* FC, duration, RA, TA */
        } else if (subtype == CTRL_CTS) {
            keep = 10; /* FC, duration, RA */
        } else {
            return;
        }
        if (keep > len) {
            keep = len;
        }
        v->kind = SP_W_CTRL;
        break;
    case FC_TYPE_DATA:
        v->kind = SP_W_DATA;
        keep = sp_dot11_data_hdr_len(frame);
        if (keep > len) {
            keep = len;
        }
        if (len >= 16) { /* address 2 (transmitter) then address 1 (receiver) */
            v->thin_key = sp_hash64(sp_hash64(SP_HASH_INIT, frame + 10, 6), frame + 4, 6);
            v->has_key = true;
        }
        break;
    default:
        return;
    }
    v->keep_len = (uint16_t)keep;
    v->truncated = keep < len;
}
