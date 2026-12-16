/**
 * Extra Sub-GHz protocol registry - see flock_subghz_protocols.h.
 *
 * The decoders listed here are documented in flock_subghz_decoders.h.
 */

#include "flock_subghz_protocols.h"
#include "flock_subghz_decoders.h"
#include <lib/subghz/subghz_protocol_registry.h>
#include <furi.h>
#include <stdlib.h>
#include <string.h>

#define TAG "FlockSubGhzProto"

// NULL-terminated (ISO C has no empty array initialiser)
static const SubGhzProtocol* const flock_subghz_protocol_items[] = {
    &flock_protocol_pocsag,
    &flock_protocol_ert_scm,
    &flock_protocol_acurite_592txr,
    &flock_protocol_acurite_606tx,
    &flock_protocol_lacrosse_tx141thbv2,
    &flock_protocol_honeywell5800,
    &flock_protocol_tpms_ford,
    &flock_protocol_tpms_toyota,
    NULL,
};

size_t flock_subghz_protocols_count(void) {
    size_t count = 0;
    while (flock_subghz_protocol_items[count] != NULL) count++;
    return count;
}

const SubGhzProtocolRegistry* flock_subghz_registry_acquire(void) {
    size_t extra = flock_subghz_protocols_count();
    if (extra == 0) return &subghz_protocol_registry;

    size_t sdk = subghz_protocol_registry.size;
    size_t total = sdk + extra;

    // One block: the registry struct followed by its item pointers
    size_t bytes = sizeof(SubGhzProtocolRegistry) + total * sizeof(const SubGhzProtocol*);
    uint8_t* block = malloc(bytes);
    if (!block) {
        FURI_LOG_E(TAG, "No memory for merged registry: extra decoders disabled");
        return &subghz_protocol_registry;
    }

    const SubGhzProtocol** items = (const SubGhzProtocol**)(block + sizeof(SubGhzProtocolRegistry));
    memcpy(items, subghz_protocol_registry.items, sdk * sizeof(const SubGhzProtocol*));
    memcpy(items + sdk, flock_subghz_protocol_items, extra * sizeof(const SubGhzProtocol*));

    // The struct's members are const: initialise it through a copy
    const SubGhzProtocolRegistry merged = {.items = items, .size = total};
    memcpy(block, &merged, sizeof(merged));

    FURI_LOG_I(TAG, "Merged registry: %u SDK + %u extra decoders", (unsigned)sdk, (unsigned)extra);
    return (const SubGhzProtocolRegistry*)block;
}

void flock_subghz_registry_release(const SubGhzProtocolRegistry* registry) {
    if (!registry || registry == &subghz_protocol_registry) return;
    free((void*)registry);
}
