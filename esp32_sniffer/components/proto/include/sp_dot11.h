/* Decides what to do with a received 802.11 frame. No ESP-IDF dependencies. */
#ifndef SP_DOT11_H
#define SP_DOT11_H

#include "sp_proto.h"

typedef enum {
    SP_W_DROP = 0,  /* not forwarded (other control frames, malformed) */
    SP_W_MGMT,      /* management frame, forwarded up to snaplen */
    SP_W_BEACON,    /* management, thinned per BSSID */
    SP_W_PRIORITY,  /* deauthentication / disassociation: never thinned, priority queue */
    SP_W_CTRL,      /* RTS or CTS */
    SP_W_DATA,      /* data frame: header only, thinned per (transmitter, receiver) */
} sp_w_kind_t;

typedef struct {
    sp_w_kind_t kind;
    uint16_t keep_len; /* bytes of the frame to forward */
    bool truncated;    /* keep_len < len */
    bool has_key;      /* thin_key valid (frame long enough to hold the addresses) */
    uint64_t thin_key; /* SP_W_BEACON: hash of BSSID; SP_W_DATA: hash of TA + RA */
} sp_w_verdict_t;

/* `frame` starts at the frame control field; `len` excludes the FCS. */
void sp_dot11_classify(const uint8_t *frame, size_t len, uint16_t snaplen, sp_w_verdict_t *v);

/* Length of the 802.11 header of a data frame: 24, +6 with four addresses,
 * +2 for QoS, +4 for an HT Control field. */
uint16_t sp_dot11_data_hdr_len(const uint8_t *frame);

#endif
