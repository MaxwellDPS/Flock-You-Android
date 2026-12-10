/* Thinning tables: "forward at most one per key per interval", and count what
 * was held back. Fixed memory, no allocation. No ESP-IDF dependencies. */
#ifndef SP_THIN_H
#define SP_THIN_H

#include "sp_proto.h"

#define SP_THIN_WAYS 4

typedef struct {
    uint64_t key;  /* 64-bit hash of the identity; 0 = slot empty */
    uint32_t ts;   /* when the last one was forwarded */
    uint8_t held;  /* held back since then, stops at 255 */
} sp_thin_slot_t;

typedef struct {
    sp_thin_slot_t *slots;
    uint32_t n_sets; /* power of two; slots holds n_sets * SP_THIN_WAYS */
} sp_thin_t;

/* `slots` must hold n_sets * SP_THIN_WAYS entries; n_sets a power of two. */
void sp_thin_init(sp_thin_t *t, sp_thin_slot_t *slots, uint32_t n_sets);
void sp_thin_clear(sp_thin_t *t);

/* Returns true if the record should be forwarded; `*held` is then the number
 * held back since the previous forwarded one (0..255). Returns false if it is
 * to be held back. interval_ms == 0 forwards everything. Timestamps may wrap.
 *
 * When a set of SP_THIN_WAYS keys is full, the key forwarded longest ago is
 * replaced; its key is then forwarded again on its next sighting (so a full
 * table forwards more, never less) and its held count restarts at 0. */
bool sp_thin_check(sp_thin_t *t, uint64_t key, uint32_t now_ms, uint32_t interval_ms, uint8_t *held);

/* FNV-1a 64-bit. Chain calls by passing the previous result as `seed`;
 * start with SP_HASH_INIT. Never returns 0. */
#define SP_HASH_INIT 0xCBF29CE484222325ull
uint64_t sp_hash64(uint64_t seed, const void *data, size_t len);

#endif
