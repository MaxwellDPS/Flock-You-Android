#pragma once

/**
 * Extra Sub-GHz protocol decoders of Flock Bridge.
 *
 * The SDK receiver takes exactly one registry
 * (subghz_environment_set_protocol_registry() replaces the previous one), so
 * the scanner cannot load this registry "in addition": at start it builds one
 * merged registry - the SDK's subghz_protocol_registry items followed by the
 * items listed in flock_subghz_protocols.c - and gives the receiver that.
 * With no extra decoders nothing is allocated and the SDK registry is used
 * directly.
 *
 * Adding a decoder: put it in this directory (one .c/.h pair per protocol,
 * exporting a `const SubGhzProtocol`), add the .c to application.fam and the
 * Makefile, and list the protocol in flock_subghz_protocol_items[]. A frame it
 * decodes reaches the phone like any SDK decoder's: FlockMsgTypeSubGhzScanResult
 * with the protocol name (protocol_id 0), plus FlockMsgTypeSubGhzDecoded with
 * the text of the decoder's get_string().
 */

#include <lib/subghz/registry.h>
#include <lib/subghz/types.h>

/** Number of extra decoders (0 while the list is empty). */
size_t flock_subghz_protocols_count(void);

/**
 * Registry for the receiver: the SDK registry itself when there are no extra
 * decoders, otherwise a heap-allocated merge (SDK items first). Returns the
 * SDK registry if the merge cannot be allocated, so decoding never stops
 * working for lack of memory. Must outlive the SubGhzEnvironment it is set on.
 */
const SubGhzProtocolRegistry* flock_subghz_registry_acquire(void);

/** Release a registry from flock_subghz_registry_acquire() (after the environment is freed). */
void flock_subghz_registry_release(const SubGhzProtocolRegistry* registry);
