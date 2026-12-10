/* Record queue between the radio callbacks and the USB writer.
 *
 * Two byte rings: one for ordinary records, a small one for priority records
 * (deauthentication, disassociation, ACK, HELLO_RSP, STATS). The writer takes
 * priority records first. When the ordinary ring is full the NEW record is
 * dropped and counted. When the priority ring is full, a priority record goes
 * into the ordinary ring instead, pushing out the newest ordinary records to
 * make room; it is only dropped when no ordinary record is left to push out.
 *
 * Not thread safe: the caller holds a lock. No ESP-IDF dependencies. */
#ifndef SP_RECQ_H
#define SP_RECQ_H

#include "sp_proto.h"

/* Drop accounting classes (STATS has one counter for each). */
#define SP_CLS_WIFI 0
#define SP_CLS_BLE 1
#define SP_CLS_OTHER 2
#define SP_CLS_NONE 3 /* not counted (LOG) */
#define SP_CLS_COUNT 4

typedef struct {
    uint8_t *buf;
    size_t cap;
    size_t head; /* read position */
    size_t used;
} sp_ring_t;

typedef struct {
    sp_ring_t norm;
    sp_ring_t prio;
    uint32_t dropped[SP_CLS_COUNT];
} sp_recq_t;

void sp_recq_init(sp_recq_t *q, uint8_t *norm_buf, size_t norm_cap, uint8_t *prio_buf, size_t prio_cap);
/* Empties the queue; the drop counters are kept. */
void sp_recq_flush(sp_recq_t *q);
void sp_recq_reset_counters(sp_recq_t *q);

/* Returns false if the record was dropped. */
bool sp_recq_push(sp_recq_t *q, uint8_t type, uint8_t cls, bool priority,
                  const uint8_t *payload, size_t len);

/* Pops the next record (priority first) into `out` (SP_MAX_PAYLOAD bytes).
 * Returns the payload length, or -1 if the queue is empty. */
int sp_recq_pop(sp_recq_t *q, uint8_t *type, uint8_t *cls, uint8_t *out);

bool sp_recq_empty(const sp_recq_t *q);

#endif
