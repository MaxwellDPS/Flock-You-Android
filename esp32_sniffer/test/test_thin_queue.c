/* Thinning tables and the record queue. */
#include "sp_recq.h"
#include "sp_thin.h"
#include "t.h"

static void thin_basic(void)
{
    static sp_thin_slot_t slots[16 * SP_THIN_WAYS];
    sp_thin_t t;
    uint8_t held = 99;
    uint64_t a = sp_hash64(SP_HASH_INIT, "aaaaaa", 6);
    uint64_t b = sp_hash64(SP_HASH_INIT, "bbbbbb", 6);
    CHECK(a != b);
    sp_thin_init(&t, slots, 16);

    /* First sighting is forwarded; repeats inside the interval are held. */
    CHECK(sp_thin_check(&t, a, 1000, 1000, &held));
    CHECK_EQ(held, 0);
    CHECK(!sp_thin_check(&t, a, 1100, 1000, &held));
    CHECK(!sp_thin_check(&t, a, 1500, 1000, &held));
    CHECK(!sp_thin_check(&t, a, 1999, 1000, &held));
    /* Another key is independent. */
    CHECK(sp_thin_check(&t, b, 1200, 1000, &held));
    CHECK_EQ(held, 0);
    /* At the interval it is forwarded again, with the count held back. */
    CHECK(sp_thin_check(&t, a, 2000, 1000, &held));
    CHECK_EQ(held, 3);
    /* ... and the count restarts. */
    CHECK(!sp_thin_check(&t, a, 2500, 1000, &held));
    CHECK(sp_thin_check(&t, a, 3000, 1000, &held));
    CHECK_EQ(held, 1);
    /* A quiet key reports 0 held. */
    CHECK(sp_thin_check(&t, b, 9000, 1000, &held));
    CHECK_EQ(held, 0);
}

static void thin_zero_interval_and_saturation(void)
{
    static sp_thin_slot_t slots[4 * SP_THIN_WAYS];
    sp_thin_t t;
    uint8_t held;
    sp_thin_init(&t, slots, 4);

    /* interval 0 = forward everything, held always 0 */
    for (int i = 0; i < 10; i++) {
        CHECK(sp_thin_check(&t, 42, 5, 0, &held));
        CHECK_EQ(held, 0);
    }
    /* the count stops at 255 */
    CHECK(sp_thin_check(&t, 42, 0, 100000, &held));
    for (int i = 0; i < 1000; i++) {
        CHECK(!sp_thin_check(&t, 42, 1 + (uint32_t)i, 100000, &held));
    }
    CHECK(sp_thin_check(&t, 42, 100000, 100000, &held));
    CHECK_EQ(held, 255);
}

static void thin_timestamp_wrap(void)
{
    static sp_thin_slot_t slots[4 * SP_THIN_WAYS];
    sp_thin_t t;
    uint8_t held;
    sp_thin_init(&t, slots, 4);
    CHECK(sp_thin_check(&t, 7, 0xFFFFFF00u, 1000, &held));
    CHECK(!sp_thin_check(&t, 7, 0xFFFFFFF0u, 1000, &held));
    CHECK(!sp_thin_check(&t, 7, 0x00000010u, 1000, &held)); /* 272 ms later, across the wrap */
    CHECK(sp_thin_check(&t, 7, 0x000002E8u, 1000, &held));  /* exactly 1000 ms later */
    CHECK_EQ(held, 2);
}

static void thin_full_table_forwards(void)
{
    /* One set of four: a fifth key pushes out the oldest, which is then
     * forwarded again when it returns. Nothing is ever held for a key that
     * was not forwarded within the interval. */
    static sp_thin_slot_t slots[1 * SP_THIN_WAYS];
    sp_thin_t t;
    uint8_t held;
    sp_thin_init(&t, slots, 1);
    for (uint32_t k = 1; k <= 4; k++) {
        CHECK(sp_thin_check(&t, k, 100 * k, 10000, &held));
    }
    for (uint32_t k = 1; k <= 4; k++) {
        CHECK(!sp_thin_check(&t, k, 500, 10000, &held));
    }
    CHECK(sp_thin_check(&t, 5, 600, 10000, &held));  /* replaces key 1, the oldest */
    CHECK(!sp_thin_check(&t, 2, 700, 10000, &held)); /* others still known */
    CHECK(sp_thin_check(&t, 1, 800, 10000, &held));  /* key 1 was pushed out: forwarded */
    CHECK_EQ(held, 0);

    /* Many keys through a small table: every key is forwarded at least once. */
    static sp_thin_slot_t slots2[8 * SP_THIN_WAYS];
    sp_thin_init(&t, slots2, 8);
    int forwarded = 0;
    for (uint32_t k = 0; k < 1000; k++) {
        uint64_t key = sp_hash64(SP_HASH_INIT, &k, sizeof(k));
        forwarded += sp_thin_check(&t, key, k, 1000000, &held);
    }
    CHECK_EQ(forwarded, 1000);
}

static void queue_fifo_and_priority(void)
{
    static uint8_t nb[256], pb[64], out[SP_MAX_PAYLOAD];
    sp_recq_t q;
    uint8_t type, cls;
    sp_recq_init(&q, nb, sizeof(nb), pb, sizeof(pb));
    CHECK(sp_recq_empty(&q));
    CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), -1);

    CHECK(sp_recq_push(&q, 0x10, SP_CLS_WIFI, false, (const uint8_t *)"one", 3));
    CHECK(sp_recq_push(&q, 0x11, SP_CLS_BLE, false, (const uint8_t *)"two2", 4));
    CHECK(sp_recq_push(&q, 0x02, SP_CLS_OTHER, true, (const uint8_t *)"ack", 3));
    CHECK(sp_recq_push(&q, 0x12, SP_CLS_OTHER, false, NULL, 0));
    CHECK(!sp_recq_empty(&q));

    /* priority first, then the others in order */
    CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), 3);
    CHECK_EQ(type, 0x02);
    CHECK_MEM(out, "ack", 3);
    CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), 3);
    CHECK_EQ(type, 0x10);
    CHECK_EQ(cls, SP_CLS_WIFI);
    CHECK_MEM(out, "one", 3);
    CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), 4);
    CHECK_EQ(type, 0x11);
    CHECK_EQ(cls, SP_CLS_BLE);
    CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), 0);
    CHECK_EQ(type, 0x12);
    CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), -1);
}

static void queue_drops_newest_and_counts(void)
{
    static uint8_t nb[100], pb[32], out[SP_MAX_PAYLOAD];
    uint8_t rec[14];
    sp_recq_t q;
    uint8_t type, cls;
    sp_recq_init(&q, nb, sizeof(nb), pb, sizeof(pb));

    /* Each record takes 14 + 6 = 20 bytes: five fit in 100. */
    for (uint8_t i = 0; i < 5; i++) {
        memset(rec, i, sizeof(rec));
        CHECK(sp_recq_push(&q, 0x10, SP_CLS_WIFI, false, rec, sizeof(rec)));
    }
    memset(rec, 0xEE, sizeof(rec));
    CHECK(!sp_recq_push(&q, 0x10, SP_CLS_WIFI, false, rec, sizeof(rec))); /* the new one is dropped */
    CHECK(!sp_recq_push(&q, 0x11, SP_CLS_BLE, false, rec, sizeof(rec)));
    CHECK(!sp_recq_push(&q, 0x12, SP_CLS_OTHER, false, rec, sizeof(rec)));
    CHECK(!sp_recq_push(&q, 0x03, SP_CLS_NONE, false, rec, sizeof(rec)));
    CHECK_EQ(q.dropped[SP_CLS_WIFI], 1);
    CHECK_EQ(q.dropped[SP_CLS_BLE], 1);
    CHECK_EQ(q.dropped[SP_CLS_OTHER], 1);

    /* the five old ones are intact and in order */
    for (uint8_t i = 0; i < 5; i++) {
        CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), 14);
        CHECK_EQ(out[0], i);
        CHECK_EQ(out[13], i);
    }
    CHECK(sp_recq_empty(&q));

    /* Wrap-around: many push/pop cycles through a small ring. */
    for (int i = 0; i < 1000; i++) {
        uint8_t len = (uint8_t)(i % 14);
        memset(rec, i, sizeof(rec));
        CHECK(sp_recq_push(&q, (uint8_t)i, SP_CLS_WIFI, false, rec, len));
        if (i % 3 == 2) {
            for (int k = 2; k >= 0; k--) {
                CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), (i - k) % 14);
                CHECK_EQ(type, (uint8_t)(i - k));
                if ((i - k) % 14) {
                    CHECK_EQ(out[0], (uint8_t)(i - k));
                }
            }
        }
    }
    sp_recq_reset_counters(&q);
    CHECK_EQ(q.dropped[SP_CLS_WIFI], 0);
}

static void queue_priority_survives_full_queue(void)
{
    static uint8_t nb[100], pb[40], out[SP_MAX_PAYLOAD];
    uint8_t rec[14];
    sp_recq_t q;
    uint8_t type, cls;
    sp_recq_init(&q, nb, sizeof(nb), pb, sizeof(pb));

    /* Fill the ordinary ring with BLE records. */
    for (uint8_t i = 0; i < 5; i++) {
        memset(rec, i, sizeof(rec));
        CHECK(sp_recq_push(&q, 0x11, SP_CLS_BLE, false, rec, sizeof(rec)));
    }
    /* Two deauths fit in the priority ring (40 bytes)... */
    memset(rec, 0xD0, sizeof(rec));
    CHECK(sp_recq_push(&q, 0x10, SP_CLS_WIFI, true, rec, sizeof(rec)));
    CHECK(sp_recq_push(&q, 0x10, SP_CLS_WIFI, true, rec, sizeof(rec)));
    CHECK_EQ(q.dropped[SP_CLS_BLE], 0);
    /* ...the third pushes out the NEWEST ordinary record instead of being lost. */
    memset(rec, 0xD3, sizeof(rec));
    CHECK(sp_recq_push(&q, 0x10, SP_CLS_WIFI, true, rec, sizeof(rec)));
    CHECK_EQ(q.dropped[SP_CLS_BLE], 1);
    CHECK_EQ(q.dropped[SP_CLS_WIFI], 0);

    /* Keep going: priority records are lost only when nothing else is left. */
    int accepted = 3;
    for (int i = 0; i < 10; i++) {
        accepted += sp_recq_push(&q, 0x10, SP_CLS_WIFI, true, rec, sizeof(rec));
    }
    CHECK_EQ(accepted, 2 + 5);              /* priority ring + the whole ordinary ring */
    CHECK_EQ(q.dropped[SP_CLS_BLE], 5);     /* every ordinary record gave way */
    CHECK_EQ(q.dropped[SP_CLS_WIFI], 6);    /* and only then were deauths lost */

    int popped = 0;
    while (sp_recq_pop(&q, &type, &cls, out) >= 0) {
        CHECK_EQ(type, 0x10);
        popped++;
    }
    CHECK_EQ(popped, 7);

    /* The oldest ordinary records are the ones that survive a single eviction. */
    for (uint8_t i = 0; i < 5; i++) {
        memset(rec, i, sizeof(rec));
        sp_recq_push(&q, 0x11, SP_CLS_BLE, false, rec, sizeof(rec));
    }
    for (int i = 0; i < 3; i++) {
        sp_recq_push(&q, 0x10, SP_CLS_WIFI, true, rec, sizeof(rec));
    }
    for (int i = 0; i < 2; i++) {
        CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), 14);
        CHECK_EQ(type, 0x10);
    }
    for (uint8_t i = 0; i < 4; i++) {
        CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), 14);
        CHECK_EQ(type, 0x11);
        CHECK_EQ(out[0], i);
    }
    CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), 14); /* the overflowed deauth */
    CHECK_EQ(type, 0x10);
    CHECK(sp_recq_empty(&q));

    /* Oversized payload is refused. */
    static uint8_t big[SP_MAX_PAYLOAD + 1];
    static uint8_t nb2[4096], pb2[64];
    sp_recq_init(&q, nb2, sizeof(nb2), pb2, sizeof(pb2));
    CHECK(!sp_recq_push(&q, 0x10, SP_CLS_WIFI, false, big, sizeof(big)));
    CHECK(sp_recq_push(&q, 0x10, SP_CLS_WIFI, false, big, SP_MAX_PAYLOAD));
    CHECK_EQ(sp_recq_pop(&q, &type, &cls, out), SP_MAX_PAYLOAD);
}


/* Reference model of the queue (see sp_recq.h) for the randomised test. */
typedef struct {
    uint8_t type, cls, prio, len, fill;
} model_rec_t;

typedef struct {
    model_rec_t r[256];
    int n;
    size_t used, cap;
} model_ring_t;

static void model_push(model_ring_t *m, model_rec_t rec)
{
    m->r[m->n++] = rec;
    m->used += rec.len + 6u;
}

static void model_remove(model_ring_t *m, int i)
{
    m->used -= m->r[i].len + 6u;
    memmove(&m->r[i], &m->r[i + 1], (size_t)(m->n - i - 1) * sizeof(m->r[0]));
    m->n--;
}

/* Random pushes (ordinary and priority, mixed sizes) and pops on small rings,
 * so records wrap and priority overflow closes gaps across the wrap point:
 * every pop must match the model. */
static void queue_randomised_against_model(void)
{
    static uint8_t nb[97], pb[41], out[SP_MAX_PAYLOAD];
    uint8_t rec[40];
    sp_recq_t q;
    model_ring_t mn = {.cap = sizeof(nb)}, mp = {.cap = sizeof(pb)};
    uint32_t seed = 12345;
    int mismatches = 0;

    sp_recq_init(&q, nb, sizeof(nb), pb, sizeof(pb));
    for (int step = 0; step < 20000; step++) {
        seed = seed * 1103515245u + 12345u;
        uint32_t r = seed >> 8;
        if (r % 3 != 0) {
            model_rec_t m = {.type = (uint8_t)(0x10 + r % 4), .cls = (uint8_t)(r % 3),
                             .prio = (uint8_t)((r >> 4) % 3 == 0), .len = (uint8_t)((r >> 6) % 30),
                             .fill = (uint8_t)(r >> 12)};
            memset(rec, m.fill, sizeof(rec));
            bool ok = sp_recq_push(&q, m.type, m.cls, m.prio, rec, m.len);
            bool want;
            if (!m.prio) {
                want = mn.used + m.len + 6u <= mn.cap;
                if (want) model_push(&mn, m);
            } else if (mp.used + m.len + 6u <= mp.cap) {
                want = true;
                model_push(&mp, m);
            } else {
                want = true;
                while (mn.used + m.len + 6u > mn.cap) {
                    int v = -1;
                    for (int i = mn.n - 1; i >= 0; i--) {
                        if (!mn.r[i].prio) { v = i; break; }
                    }
                    if (v < 0) { want = false; break; }
                    model_remove(&mn, v);
                }
                if (want) model_push(&mn, m);
            }
            if (ok != want) mismatches++;
        } else {
            uint8_t type = 0, cls = 0;
            int n = sp_recq_pop(&q, &type, &cls, out);
            model_ring_t *m = mp.n ? &mp : (mn.n ? &mn : NULL);
            if (!m) {
                if (n != -1) mismatches++;
                continue;
            }
            model_rec_t want = m->r[0];
            model_remove(m, 0);
            if (n != want.len || type != want.type || cls != want.cls) {
                mismatches++;
                continue;
            }
            for (int i = 0; i < n; i++) {
                if (out[i] != want.fill) { mismatches++; break; }
            }
        }
    }
    CHECK_EQ(mismatches, 0);
}

void run_thin_tests(void)
{
    RUN(thin_basic);
    RUN(thin_zero_interval_and_saturation);
    RUN(thin_timestamp_wrap);
    RUN(thin_full_table_forwards);
}

void run_queue_tests(void)
{
    RUN(queue_fifo_and_priority);
    RUN(queue_drops_newest_and_counts);
    RUN(queue_priority_survives_full_queue);
    RUN(queue_randomised_against_model);
}
