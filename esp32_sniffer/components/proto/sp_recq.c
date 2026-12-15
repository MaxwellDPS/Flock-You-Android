#include "sp_recq.h"

#include <string.h>

/* Stored record: len(2) type(1) flags(1) payload(len) len(2).
 * The trailing length lets the newest record be removed from the tail. */
#define REC_OVERHEAD 6
#define FLAG_PRIO 0x80
#define FLAG_CLS 0x03

static void ring_write(sp_ring_t *r, size_t pos, const uint8_t *src, size_t n)
{
    if (n == 0) {
        return; /* an empty payload may come with a NULL pointer */
    }
    pos %= r->cap;
    size_t first = r->cap - pos;
    if (first > n) {
        first = n;
    }
    memcpy(r->buf + pos, src, first);
    memcpy(r->buf, src + first, n - first);
}

static void ring_read(const sp_ring_t *r, size_t pos, uint8_t *dst, size_t n)
{
    if (n == 0) {
        return;
    }
    pos %= r->cap;
    size_t first = r->cap - pos;
    if (first > n) {
        first = n;
    }
    memcpy(dst, r->buf + pos, first);
    memcpy(dst + first, r->buf, n - first);
}

static bool ring_push(sp_ring_t *r, uint8_t type, uint8_t flags, const uint8_t *payload, size_t len)
{
    if (len + REC_OVERHEAD > r->cap - r->used) {
        return false;
    }
    uint8_t hdr[4] = {(uint8_t)len, (uint8_t)(len >> 8), type, flags};
    size_t tail = r->head + r->used;
    ring_write(r, tail, hdr, 4);
    ring_write(r, tail + 4, payload, len);
    ring_write(r, tail + 4 + len, hdr, 2);
    r->used += len + REC_OVERHEAD;
    return true;
}

static int ring_pop(sp_ring_t *r, uint8_t *type, uint8_t *cls, uint8_t *out)
{
    if (r->used == 0) {
        return -1;
    }
    uint8_t hdr[4];
    ring_read(r, r->head, hdr, 4);
    size_t len = (size_t)hdr[0] | ((size_t)hdr[1] << 8);
    ring_read(r, r->head + 4, out, len);
    *type = hdr[2];
    *cls = hdr[3] & FLAG_CLS;
    r->head = (r->head + len + REC_OVERHEAD) % r->cap;
    r->used -= len + REC_OVERHEAD;
    return (int)len;
}

/* Removes the newest record that is not a priority record, closing the gap
 * if priority records were queued after it. Returns its class, or -1 if the
 * ring holds no such record. */
static int ring_drop_newest(sp_ring_t *r)
{
    size_t end = r->used; /* offsets are relative to head */
    while (end > 0) {
        uint8_t b[2], hdr[4];
        ring_read(r, r->head + end - 2, b, 2);
        size_t total = ((size_t)b[0] | ((size_t)b[1] << 8)) + REC_OVERHEAD;
        size_t start = end - total;
        ring_read(r, r->head + start, hdr, 4);
        if (!(hdr[3] & FLAG_PRIO)) {
            /* Close the gap: move [end, used) down by `total`, in pieces
             * that wrap neither at the source nor at the destination. The
             * caller holds a spinlock, so this is memmove, not a byte loop
             * with a modulo per byte. Moving down is safe front to back. */
            size_t src = end, left = r->used - end;
            while (left > 0) {
                size_t s = (r->head + src) % r->cap;
                size_t d = (r->head + src - total) % r->cap;
                size_t n = left;
                if (n > r->cap - s) {
                    n = r->cap - s;
                }
                if (n > r->cap - d) {
                    n = r->cap - d;
                }
                memmove(r->buf + d, r->buf + s, n);
                src += n;
                left -= n;
            }
            r->used -= total;
            return hdr[3] & FLAG_CLS;
        }
        end = start;
    }
    return -1;
}

void sp_recq_init(sp_recq_t *q, uint8_t *norm_buf, size_t norm_cap, uint8_t *prio_buf, size_t prio_cap)
{
    memset(q, 0, sizeof(*q));
    q->norm.buf = norm_buf;
    q->norm.cap = norm_cap;
    q->prio.buf = prio_buf;
    q->prio.cap = prio_cap;
}

void sp_recq_flush(sp_recq_t *q)
{
    q->norm.head = q->norm.used = 0;
    q->prio.head = q->prio.used = 0;
}

void sp_recq_reset_counters(sp_recq_t *q)
{
    memset(q->dropped, 0, sizeof(q->dropped));
}

bool sp_recq_push(sp_recq_t *q, uint8_t type, uint8_t cls, bool priority,
                  const uint8_t *payload, size_t len)
{
    uint8_t flags = (uint8_t)(cls & FLAG_CLS);

    if (len > SP_MAX_PAYLOAD) {
        q->dropped[cls & FLAG_CLS]++;
        return false;
    }
    if (!priority) {
        if (ring_push(&q->norm, type, flags, payload, len)) {
            return true;
        }
        q->dropped[cls & FLAG_CLS]++;
        return false;
    }

    flags |= FLAG_PRIO;
    if (ring_push(&q->prio, type, flags, payload, len)) {
        return true;
    }
    /* Priority ring full: take room from the newest ordinary records. */
    while (!ring_push(&q->norm, type, flags, payload, len)) {
        int victim = ring_drop_newest(&q->norm);
        if (victim < 0) {
            q->dropped[cls & FLAG_CLS]++;
            return false;
        }
        q->dropped[victim]++;
    }
    return true;
}

int sp_recq_pop(sp_recq_t *q, uint8_t *type, uint8_t *cls, uint8_t *out)
{
    int n = ring_pop(&q->prio, type, cls, out);
    if (n < 0) {
        n = ring_pop(&q->norm, type, cls, out);
    }
    return n;
}

bool sp_recq_empty(const sp_recq_t *q)
{
    return q->norm.used == 0 && q->prio.used == 0;
}
