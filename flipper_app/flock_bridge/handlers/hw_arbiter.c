/**
 * Hardware arbiter - see hw_arbiter.h. No Flipper SDK dependency.
 */

#include "hw_arbiter.h"

#include <string.h>

static bool valid(FlockHwResource resource) {
    return resource >= 0 && resource < FlockHwCount;
}

void flock_hw_arbiter_init(FlockHwArbiter* arbiter) {
    memset(arbiter, 0, sizeof(*arbiter));
    arbiter->probe_resource = FlockHwNone;
}

FlockHwVerdict flock_hw_arbiter_probe_begin(FlockHwArbiter* arbiter, FlockHwResource resource) {
    if(valid(resource)) {
        if(arbiter->listener_changing[resource]) return FlockHwRefusedChanging;
        if(arbiter->listener_on[resource]) return FlockHwRefusedListenerOn;
    }
    // Probes are serialised by the worker: there is never a second one
    arbiter->probe_running = true;
    arbiter->probe_resource = (int8_t)(valid(resource) ? resource : FlockHwNone);
    return FlockHwGranted;
}

void flock_hw_arbiter_probe_end(FlockHwArbiter* arbiter) {
    arbiter->probe_running = false;
    arbiter->probe_resource = FlockHwNone;
}

FlockHwVerdict flock_hw_arbiter_listener_begin(FlockHwArbiter* arbiter, FlockHwResource resource) {
    if(!valid(resource)) return FlockHwGranted;
    if(arbiter->probe_running && arbiter->probe_resource == (int8_t)resource) {
        return FlockHwRefusedProbeRunning;
    }
    arbiter->listener_changing[resource] = true;
    return FlockHwGranted;
}

void flock_hw_arbiter_listener_end(FlockHwArbiter* arbiter, FlockHwResource resource, int8_t state) {
    if(!valid(resource)) return;
    if(state >= 0) arbiter->listener_on[resource] = state > 0;
    arbiter->listener_changing[resource] = false;
}

FlockHwVerdict flock_hw_arbiter_stop_all_begin(FlockHwArbiter* arbiter) {
    if(arbiter->probe_running) return FlockHwRefusedProbeRunning;
    for(int i = 0; i < FlockHwCount; i++) arbiter->listener_changing[i] = true;
    return FlockHwGranted;
}

void flock_hw_arbiter_stop_all_end(FlockHwArbiter* arbiter) {
    for(int i = 0; i < FlockHwCount; i++) {
        arbiter->listener_on[i] = false;
        arbiter->listener_changing[i] = false;
    }
}
