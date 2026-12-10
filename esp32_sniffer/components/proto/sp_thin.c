#include "sp_thin.h"

#include <string.h>

void sp_thin_init(sp_thin_t *t, sp_thin_slot_t *slots, uint32_t n_sets)
{
    t->slots = slots;
    t->n_sets = n_sets;
    sp_thin_clear(t);
}

void sp_thin_clear(sp_thin_t *t)
{
    memset(t->slots, 0, sizeof(sp_thin_slot_t) * t->n_sets * SP_THIN_WAYS);
}

uint64_t sp_hash64(uint64_t seed, const void *data, size_t len)
{
    const uint8_t *p = data;
    uint64_t h = seed;
    for (size_t i = 0; i < len; i++) {
        h ^= p[i];
        h *= 0x100000001B3ull;
    }
    return h ? h : 1;
}

bool sp_thin_check(sp_thin_t *t, uint64_t key, uint32_t now_ms, uint32_t interval_ms, uint8_t *held)
{
    *held = 0;
    if (interval_ms == 0) {
        return true;
    }
    if (key == 0) {
        key = 1;
    }
    /* The low bits pick the set; fold the high half in so they are well mixed. */
    uint32_t set = (uint32_t)(key ^ (key >> 32)) & (t->n_sets - 1);
    sp_thin_slot_t *s = &t->slots[set * SP_THIN_WAYS];
    sp_thin_slot_t *victim = &s[0];

    for (int i = 0; i < SP_THIN_WAYS; i++) {
        if (s[i].key == key) {
            if ((uint32_t)(now_ms - s[i].ts) >= interval_ms) {
                *held = s[i].held;
                s[i].ts = now_ms;
                s[i].held = 0;
                return true;
            }
            if (s[i].held < 255) {
                s[i].held++;
            }
            return false;
        }
        if (victim->key != 0 &&
            (s[i].key == 0 || (uint32_t)(now_ms - s[i].ts) > (uint32_t)(now_ms - victim->ts))) {
            victim = &s[i];
        }
    }
    victim->key = key;
    victim->ts = now_ms;
    victim->held = 0;
    return true;
}
